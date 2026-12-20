package com.wirelessalien.zipxtract.lan

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.view.Gravity
import com.wirelessalien.zipxtract.R
import com.wirelessalien.zipxtract.nativeui.dp
import kotlin.math.*

/** Pixel coordinates in the device sheet. Padding between silhouettes is excluded. */
private object Backs {
    private var sheet: Bitmap? = null
    val clips = arrayOf(Rect(105,33,594,846), Rect(718,33,1094,846), Rect(1251,33,1654,846))
    fun sheet(context: Context) = sheet ?: BitmapFactory.decodeResource(context.resources, R.drawable.device_backs,
        BitmapFactory.Options().apply { inSampleSize = 4 }).also { sheet = it }
}

internal class ProductBack(context: Context, slot: Int) : View(context) {
    private val sheet = Backs.sheet(context)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Backs.clips[slot].let { Rect(it.left/4,it.top/4,it.right/4,it.bottom/4) }
    private val target = RectF()
    private val edge = Path()
    private val aspect = floatArrayOf(132.03f/205.13f,75.3f/161.4f,77.6f/162.9f)[slot]
    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        val sw = min(w.toFloat(),h*aspect)
        val sh = sw/aspect
        target.set((w-sw)/2,(h-sh)/2,(w+sw)/2,(h+sh)/2)
        edge.reset()
        edge.addRoundRect(target,sw*.10f,sw*.10f,Path.Direction.CW)
    }
    override fun onDraw(c:Canvas) {
        c.save()
        c.clipPath(edge)
        c.drawBitmap(sheet,clip,target,paint)
        c.restore()
    }
}

internal fun deviceArt(context:Context, device:LanDevice, tint:Int):View {
    val slot = DeviceModels.slot(device.model)
    return if(slot>=0) ProductBack(context,slot) else DeviceGlyph(context,device.shape,tint)
}

internal class TransferScene(context:Context, private val outgoing:Boolean, private val tint:Int):FrameLayout(context) {
    private val portal = Portal(context)
    private var taskId = ""
    init { addView(portal, LayoutParams(-1,context.dp(60))); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    fun render(task:LanTask?) {
        if(task == null || task.cancelling || (!task.active && task.progress.percent!=100)) {
            visibility = GONE
            portal.running = false
            return
        }
        visibility = VISIBLE
        if(task.id!=taskId) {
            taskId=task.id
            while(childCount>1) removeViewAt(1)
            val local = LanDevice(DeviceModels.pretty(android.os.Build.MODEL),"",if(resources.configuration.smallestScreenWidthDp>=600) LanShape.TABLET else LanShape.PHONE)
            val remote = task.peer ?: LanDevice("","",LanShape.PHONE)
            val devices = if(outgoing) listOf(local,remote) else listOf(remote,local)
            devices.forEachIndexed { i, device ->
                val align = Gravity.TOP or (if(i==0) Gravity.LEFT else Gravity.RIGHT)
                val width = context.dp(100)
                addView(deviceArt(context,device,tint), LayoutParams(context.dp(46),context.dp(50),align).apply {
                    topMargin=context.dp(5)
                    leftMargin=context.dp(27)
                    rightMargin=context.dp(27)
                })
                val caption = android.widget.TextView(context).apply {
                    text=device.model
                    gravity=Gravity.CENTER_HORIZONTAL
                    textSize=11f
                    setTextColor(tint)
                    includeFontPadding=false
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                }
                addView(caption, LayoutParams(width,-2,align).apply { topMargin=context.dp(60) })
            }
            portal.done = 0L
            portal.start = SystemClock.uptimeMillis()
        }
        if(!task.active && portal.done==0L) portal.done=SystemClock.uptimeMillis()
        portal.running=true
        portal.invalidate()
    }

    private class Portal(context:Context):View(context) {
        var running=false
        var start=0L
        var done=0L

        private val rect=RectF()
        private val density=resources.displayMetrics.density
        private val motion=android.provider.Settings.Global.getFloat(context.contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f)
        private val glow=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE }
        private val sprites=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tunnel=Effects.load(context,true)
        private val folder=Effects.load(context,false)
        private fun smooth(v:Float):Float {
            val u=v.coerceIn(0f,1f)
            return u*u*(3f-2f*u)
        }

        override fun onDraw(canvas:Canvas) {
            if(!running || width==0)return
            val now=SystemClock.uptimeMillis()
            val active=done==0L
            val t=if(active)0f else if(motion<=0)1f else ((now-done)/(1080f*motion)).coerceIn(0f,1f)
            if(t>=1f)return
            val clock=if(motion<=0)0f else ((if(active)now else done)-start)/1000f/motion
            val phase=clock+t*1.1f
            val end=width/(2*density)-50f
            val span=min(126f,(end-23f)*1.44f)
            if(span<1)return
            val shift=span*.045f
            val mouth=span*.34f
            val fade=1f-smooth((t-.68f)/.32f)
            canvas.save()
            canvas.translate(width/2f+shift*density,height/2f)
            canvas.scale(density,density)
            rect.set(-span/2,-span*.238f,span/2,span*.238f)
            sprites.alpha=(255*fade).toInt()
            canvas.drawBitmap(tunnel,null,rect,sprites)
            // Project sparks at different depths as they spiral into the two funnels.
            for(i in 0 until 54){
                val side=if(i%2==0) -1 else 1
                val u=(i*.618034f+phase*(.46f+.07f*(i%4)))%1f
                val a=side*(phase*3.2f+i*2.4f+u*4.8f)
                val radius=span*(.215f-.187f*u)
                val z=cos(a)
                val px=side*(mouth-.035f*span*u)+radius*.20f*z
                val py=radius*sin(a)
                glow.alpha=(fade*(146+95*z)*sin(PI*u)).toInt().coerceIn(0,255)
                canvas.drawCircle(px,py,span*(.0048f+.0022f*z),glow)
            }
            for(i in 0..6){
                val u=(i*.143f+phase*.82f)%1f
                val x=(u-.5f)*span*.54f
                val y=span*.011f*sin(phase*5+i*2f+u*7)
                glow.alpha=(192f*fade*sin(u*PI)).toInt()
                rect.set(x-span*.025f,y-.52f,x+span*.025f,y+.52f)
                canvas.drawOval(rect,glow)
            }
            sprites.alpha=255
            for(i in 2 downTo 0){
                val u=(t*1.32f-i*.16f).coerceIn(0f,1f)
                val approach=smooth(u/.26f)
                val traverse=smooth((u-.22f)/.48f)
                val depart=smooth((u-.66f)/.34f)
                val pulse=sin(clock*4.6f-i*.85f)
                val x0=-mouth+span*(-.095f-i*.078f+.035f*pulse)
                val x=x0+(-mouth-x0)*approach+2*mouth*traverse+(end-shift-mouth)*depart
                val y=span*(.046f*(i-1)+.026f*sin(clock*4+i*3f))*(1-approach)
                val size=span*.245f*(1f-.73f*approach+.45f*smooth((u-.54f)/.16f))*(1-depart)
                canvas.save()
                canvas.translate(x,y)
                canvas.rotate((i*17f-22f+6f*pulse)*(1-approach)+18f*sin(traverse*PI).toFloat())
                rect.set(-size/2,-size/2,size/2,size/2)
                canvas.drawBitmap(folder,null,rect,sprites)
                canvas.restore()
            }
            canvas.restore()
            if(motion>0 && isShown)postInvalidateOnAnimation()
        }
    }
}

private object Effects {
    private var field:Bitmap?=null
    private var icon:Bitmap?=null
    fun load(context:Context, isField:Boolean):Bitmap {
        (if(isField)field else icon)?.let { return it }
        val opts=BitmapFactory.Options().apply { inSampleSize=if(isField)2 else 8 }
        return BitmapFactory.decodeResource(context.resources,if(isField) R.drawable.transfer_tunnel else R.drawable.transfer_folder,opts).also {
            if(isField)field=it else icon=it
        }
    }
}
