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
        private val shell = Path()
        private val field = LinearGradient(-42f,0f,50f,0f,
            intArrayOf(0xFF1757DE.toInt(),0xFF408FFF.toInt(),0xFF693AE6.toInt(),0xFF4430B2.toInt()),
            null,Shader.TileMode.CLAMP)
        private val glow = LinearGradient(0f,-20f,0f,20f,
            intArrayOf(0xA8AAFFFF.toInt(),0x002488FF,0x887254FF.toInt()),null,Shader.TileMode.CLAMP)
        override fun onDraw(canvas:Canvas) {
            if(!running || width==0)return
            val now=SystemClock.uptimeMillis()
            val active=done==0L
            val seconds=if(motion<=0)0f else ((if(active)now else done)-start)/1000f/motion
            val t=if(active)0f else if(motion<=0)1f else ((now-done)/980f/motion).coerceIn(0f,1f)
            val drift=seconds+t*.72f
            val pulse=sin(seconds*5f)
            val end=width/(2*density)-50f
            val scale=min(1f,(end-22f)/87f).coerceAtLeast(.1f)
            val half=min(78f,(end-22f)/scale*.51f)
            val left=5f-half
            val right=5f+half
            val fade=(1f-t*t*t)
            canvas.save()
            canvas.translate(width/2f,height/2f)
            canvas.scale(density*scale,density*scale)
            // Flared mouths, a narrow waist and moving cross-sections.
            val r=19f+.7f*sin(drift*4f)
            shell.rewind()
            shell.moveTo(left,-r)
            shell.cubicTo(left+half*.5f,-5f,right-half*.5f,-5f,right,-r)
            shell.lineTo(right,r)
            shell.cubicTo(right-half*.5f,5f,left+half*.5f,5f,left,r)
            shell.close()
            pen.style=Paint.Style.FILL
            pen.shader=field
            pen.alpha=(220*fade).toInt()
            canvas.drawPath(shell,pen)
            pen.shader=glow
            canvas.drawPath(shell,pen)
            pen.shader=null
            pen.style=Paint.Style.STROKE
            pen.strokeWidth=.75f
            for(i in 0..9) {
                val u=(i+drift*3.6f)%10f/10f
                val x=left+2*half*u
                val h=r-3f*(r-5f)*u*(1-u)
                rect.set(x-h*.29f,-h,x+h*.29f,h)
                pen.color=Color.WHITE
                pen.alpha=(fade*(43+65*abs(2*u-1))).toInt()
                canvas.drawOval(rect,pen)
            }
            for(i in 0..1) {
                val x=if(i==0)left else right
                val ink=if(i==0)0xFF209BFF.toInt() else 0xFF945AFF.toInt()
                rect.set(x-7f,-r,x+7f,r)
                pen.style=Paint.Style.FILL
                pen.color=0xFF232383.toInt()
                pen.alpha=(245*fade).toInt()
                canvas.drawOval(rect,pen)
                pen.style=Paint.Style.STROKE
                for(j in 3 downTo 0) {
                    pen.color=if(j==0)0xFF98FBFF.toInt() else ink
                    pen.alpha=(fade*when(j){3->25;2->64;else->240}).toInt()
                    pen.strokeWidth=when(j){3->10f;2->6f;1->3f;else->1.25f}
                    canvas.drawOval(rect,pen)
                }
                pen.color=Color.WHITE
                pen.alpha=(250*fade).toInt()
                canvas.drawArc(rect,drift*220+i*135,78f,false,pen)
            }
            pen.style=Paint.Style.FILL
            for(i in 0..34){
                val u=(i*.618f+drift*(.42f+.12f*(i%3)))%1f
                val x=left+2*half*u
                val y=(r-3f*(r-5f)*u*(1-u))*sin(i*7.7f+5f*u+drift*2f)
                pen.color=if(i%3==0)Color.WHITE else 0xFF90F8FF.toInt()
                pen.alpha=(200*fade).toInt()
                rect.set(x-1.4f,y-.46f,x+1.4f,y+.46f)
                canvas.drawOval(rect,pen)
            }
            for(i in 2 downTo 0) {
                val f=(t*1.28f-i*.14f).coerceIn(0f,1f)
                val k=f*f*(3f-2f*f)
                val x0=left-6f-i*10f+(3f+i)*pulse
                val x=x0+(end/scale-x0)*k
                val y=(i-1)*(5f+1.5f*pulse)*(1-k)
                val size=(1f-.52f*sin(k*PI).toFloat())*(1f-k.pow(5))
                canvas.save()
                canvas.translate(x,y)
                canvas.rotate((i-1)*11f*(1-k))
                canvas.scale(size*(.9f-.1f*pulse),size)
                pen.color=if(i==1)0xFFF4A62C.toInt() else 0xFF2673EF.toInt()
                rect.set(-9f,-9f,0f,-4f);canvas.drawRoundRect(rect,2f,2f,pen)
                rect.set(-9f,-7f,9f,8f);canvas.drawRoundRect(rect,2f,2f,pen)
                pen.color=Color.WHITE
                rect.set(-7f,-5f,7f,6f);canvas.drawRoundRect(rect,1f,1f,pen)
                pen.color=if(i==1)0xFFFFC450.toInt() else 0xFF75BCFF.toInt()
                rect.set(-9f,-2f,9f,8f);canvas.drawRoundRect(rect,2f,2f,pen)
                canvas.restore()
            }
            canvas.restore()
            if(motion>0 && (active || t<1f) && isShown) postInvalidateOnAnimation()
        }
    }
}
