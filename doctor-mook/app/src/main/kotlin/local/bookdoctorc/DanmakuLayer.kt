package local.bookdoctorc

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import kotlin.math.ceil

/** Geometry is reconstructed from the media clock on a seek, never from elapsed wall time. */
internal class DanmakuLayer(context:Context,private val playback:ClmPlayback):View(context),
    SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs=context.getSharedPreferences("embedded_comments",0)
    private val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        strokeJoin=Paint.Join.ROUND
    }
    private data class Visible(val line:DanmakuLine,val y:Float,val width:Float,val until:Long)
    private val active=ArrayList<Visible>()
    private var free=LongArray(0)
    private var direction=IntArray(0)
    private var lines:List<DanmakuLine> = emptyList()
    private var previous=-1L
    private var cursor=0
    private var level=0
    private var opacity=255
    private var enabledByUser=false
    private var pitch=0f
    private var baseline=0f
    private val observer=Runnable {
        if(lines!==playback.comments){lines=playback.comments;previous=-1}
        if(enabledByUser)invalidate()
    }
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onAttachedToWindow(){
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(this)
        playback.addObserver(observer)
        configure()
        observer.run()
    }
    override fun onDetachedFromWindow(){
        playback.removeObserver(observer)
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        active.clear()
        lines=emptyList()
        super.onDetachedFromWindow()
    }
    override fun onSharedPreferenceChanged(p:SharedPreferences,key:String?)=configure()
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int)=configure()
    private fun configure(){
        enabledByUser=prefs.getBoolean("enabled",false)
        level=prefs.getInt("level",0)
        opacity=(255*(100-prefs.getInt("transparency",20))/100).coerceIn(0,255)
        ink.textSize=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,
            prefs.getInt("size",18).toFloat(),resources.displayMetrics)
        ink.strokeWidth=ink.textSize*.115f
        pitch=ink.descent()-ink.ascent()+ink.textSize*.24f
        baseline=-ink.ascent()+ink.textSize*.12f
        val rows=(height*prefs.getInt("area",50)/100f/pitch).toInt().coerceIn(1,100)
        free=LongArray(rows);direction=IntArray(rows)
        previous=-1
        active.clear()
        invalidate()
    }
    private fun reset(now:Long){
        active.clear();free.fill(0);direction.fill(0)
        var lo=0;var hi=lines.size
        while(lo<hi){
            val mid=(lo+hi) ushr 1
            if(lines[mid].at<now-14000)lo=mid+1 else hi=mid
        }
        cursor=lo
    }
    private fun schedule(line:DanmakuLine,velocity:Float){
        if(line.weight<level)return
        val fixed=line.mode==4 || line.mode==5
        val dir=if(fixed)0 else if(line.mode==6)1 else -1
        val span=ink.measureText(line.text)
        val life=if(fixed)3800L else ceil((width+span)/velocity).toLong()
        for(index in free.indices){
            val lane=if(line.mode==4)free.lastIndex-index else index
            if(free[lane]>line.at)continue
            if(direction[lane]!=dir && active.any{it.y==baseline+lane*pitch && it.until>line.at})continue
            direction[lane]=dir
            free[lane]=line.at+if(fixed)life else ceil((span+ink.textSize)/velocity).toLong()
            active.add(Visible(line,baseline+lane*pitch,span,line.at+life))
            return
        }
    }
    override fun onDraw(canvas:Canvas){
        if(!enabledByUser || lines.isEmpty() || opacity==0 || width<=0 || playback.openingTitle!=null ||
            playback.videoRatio<=0 || playback.duration<=0 || playback.error!=null)return
        val now=playback.commentClock()
        if(previous<0 || now<previous || now-previous>650)reset(now)
        previous=now
        val velocity=maxOf(width/6500f,ink.textSize/550f)
        while(cursor<lines.size && lines[cursor].at<=now)schedule(lines[cursor++],velocity)
        for(i in active.indices.reversed()){
            val item=active[i]
            if(item.until<=now){active.removeAt(i);continue}
            val line=item.line
            val dx=(now-line.at)*velocity
            val x=when(line.mode){
                4,5->(width-item.width)*.5f
                6->dx-item.width
                else->width-dx
            }
            ink.style=Paint.Style.STROKE
            ink.color=if((line.color and 0xffffff)<0x101010)0xffffffff.toInt() else 0xff101010.toInt()
            ink.alpha=opacity
            canvas.drawText(line.text,x,item.y,ink)
            ink.style=Paint.Style.FILL
            ink.color=line.color
            ink.alpha=opacity
            canvas.drawText(line.text,x,item.y,ink)
        }
        if(playback.playing && isShown)postInvalidateOnAnimation()
    }
}
