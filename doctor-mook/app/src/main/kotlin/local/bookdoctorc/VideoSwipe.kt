package local.bookdoctorc

import android.media.AudioManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal object SwipeScale {
    enum class Mode { WAIT, SEEK, LIGHT, VOLUME }
    fun direction(dx:Float, dy:Float, start:Float, width:Int, slop:Int):Mode = when {
        maxOf(abs(dx),abs(dy)) <= slop -> Mode.WAIT
        abs(dx) > abs(dy) -> Mode.SEEK
        start < width / 2f -> Mode.LIGHT
        else -> Mode.VOLUME
    }
    fun time(start:Long, duration:Long, fraction:Float):Long =
        (start + (fraction * minOf(120000L,duration)).roundToLong()).coerceIn(0L,duration)
    fun level(start:Float, dy:Float, height:Int) =
        (start - dy / (.78f * height.coerceAtLeast(1))).coerceIn(0f,1f)
}

/** Stage-local coordinates follow rotation. The parent owns both back edges. */
internal class VideoSwipe(
    private val activity: MainActivity, private val window:Window,
    private val player:ClmPlayback, private val hint:TextView,
    private val available:()->Boolean
) {
    private val audio=activity.getSystemService(AudioManager::class.java)!!
    private val slop=ViewConfiguration.get(activity).scaledTouchSlop
    private val edge=18*activity.resources.displayMetrics.density
    private val stream=AudioManager.STREAM_MUSIC
    private var x=0f
    private var y=0f
    private var initial=0f
    private var start=0L
    private var target=0L
    private var chapter=-1
    private var item:Any?=null
    private var mode=SwipeScale.Mode.WAIT
    private var armed=false
    private val hide=Runnable { hint.visibility=View.GONE }

    private fun finish(commit:Boolean):Boolean {
        val consumed=mode!=SwipeScale.Mode.WAIT
        if(commit && mode==SwipeScale.Mode.SEEK && player.canSeek &&
            item==player.currentItem() && chapter==player.selected) player.seekTo(target)
        armed=false
        mode=SwipeScale.Mode.WAIT
        if(consumed)hint.postDelayed(hide,if(commit) 520L else 0L)
        return consumed
    }

    fun handle(view:View,event:MotionEvent):Boolean {
        when(event.actionMasked){
            MotionEvent.ACTION_DOWN -> {
                x=event.x; y=event.y
                armed=available() && x>edge && x<view.width-edge
                return false
            }
            MotionEvent.ACTION_CANCEL,MotionEvent.ACTION_POINTER_DOWN -> return finish(false)
            MotionEvent.ACTION_UP -> return finish(available())
            MotionEvent.ACTION_MOVE -> if(!armed || !available())return finish(false)
            else -> return false
        }
        val dx=event.x-x
        val dy=event.y-y
        if(mode==SwipeScale.Mode.WAIT){
            mode=SwipeScale.direction(dx,dy,x,view.width,slop)
            if(mode==SwipeScale.Mode.WAIT)return false
            hint.removeCallbacks(hide)
            start=player.position
            target=start
            chapter=player.selected
            item=player.currentItem()
            initial=when(mode){
                SwipeScale.Mode.LIGHT -> window.attributes.screenBrightness.takeIf { it>=0f }
                    ?: (Settings.System.getInt(activity.contentResolver,Settings.System.SCREEN_BRIGHTNESS,128)/255f)
                SwipeScale.Mode.VOLUME -> audio.getStreamVolume(stream).toFloat()/audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                else -> 0f
            }
        }
        val value=SwipeScale.level(initial,dy,view.height)
        hint.text=when(mode){
            SwipeScale.Mode.LIGHT -> {
                val light=value.coerceAtLeast(.02f)
                window.attributes=window.attributes.apply { screenBrightness=light }
                "亮度  ${(light*100).roundToInt()}%"
            }
            SwipeScale.Mode.VOLUME -> {
                val max=audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                val desired=(value*max).roundToInt()
                if(!audio.isVolumeFixed && audio.getStreamVolume(stream)!=desired){
                    try { audio.setStreamVolume(stream,desired,0) } catch(_: SecurityException) { /* system policy */ }
                }
                "音量  ${(audio.getStreamVolume(stream)*100f/max).roundToInt()}%"
            }
            SwipeScale.Mode.SEEK -> if(player.canSeek){
                target=SwipeScale.time(start,player.duration,dx/view.width.coerceAtLeast(1))
                val label=if(target>=start)"快进" else "快退"
                "$label  ${AudiobookPage.timestamp(target/1000)} / ${AudiobookPage.timestamp(player.duration/1000)}"
            } else "当前无法跳转"
            else -> return false
        }
        hint.visibility=View.VISIBLE
        return true
    }
}
