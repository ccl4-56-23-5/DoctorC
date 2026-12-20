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
        private val pen=Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect=RectF()
        private val density=resources.displayMetrics.density
        private val motion=android.provider.Settings.Global.getFloat(context.contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f)
        override fun onDraw(canvas:Canvas) {
            if(!running)return
            val now=SystemClock.uptimeMillis()
            val active=done==0L
            val seconds=if(motion<=0)0f else ((if(active)now else done)-start)/1000f/motion
            val t=if(active)0f else if(motion<=0)1f else ((now-done)/760f/motion).coerceIn(0f,1f)
            val ease=t*t*(3f-2f*t)
            canvas.save()
            canvas.translate(width/2f,height/2f)
            canvas.scale(density,density)
            val end=width/(2*density)-50
            val breath=sin(seconds*5f)
            pen.style=Paint.Style.STROKE
            for(i in 0..4){
                val r=1f+i*.15f+breath*.04f
                rect.set(-9*r,-17*r,9*r,17*r)
                pen.strokeWidth=1.6f
                pen.color=if(i%2==0)0xFF2675F9.toInt() else 0xFF9262FF.toInt()
                pen.alpha=((215-i*36)*(1-ease)).toInt()
                canvas.drawOval(rect,pen)
                canvas.drawArc(rect,seconds*210+i*67,76f,false,pen)
            }
            pen.style=Paint.Style.FILL
            for(i in 2 downTo 0) {
                val f=(t*1.28f-i*.12f).coerceIn(0f,1f)
                val k=f*f*(3f-2f*f)
                val x0=-9f-i*13f+(4f+i)*breath
                val x=x0+(end-x0)*k
                val y=(i-1)*(4f+2f*sin(seconds*5f))*(1-k)
                val size=(1f-.57f*sin(k*PI).toFloat())*(1f-k.pow(5))
                canvas.save()
                canvas.translate(x,y)
                canvas.rotate((i-1)*9f*(1-k))
                canvas.scale(size*(.9f-.1f*breath),size)
                pen.color=if(i==1)0xFFF4A62C.toInt() else 0xFF3687FE.toInt()
                rect.set(-9f,-9f,9f,8f);canvas.drawRoundRect(rect,3f,3f,pen)
                pen.color=Color.WHITE
                rect.set(-7f,-5f,7f,6f);canvas.drawRoundRect(rect,2f,2f,pen)
                pen.color=if(i==1)0xFFFFC450.toInt() else 0xFF75BCFF.toInt()
                rect.set(-9f,-2f,9f,8f);canvas.drawRoundRect(rect,2f,2f,pen)
                canvas.restore()
            }
            canvas.restore()
            if(motion>0 && (active || t<1f) && isShown) postInvalidateOnAnimation()
        }
    }
}
