package com.wirelessalien.zipxtract.lan

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.wirelessalien.zipxtract.R
import com.wirelessalien.zipxtract.nativeui.Palette
import com.wirelessalien.zipxtract.nativeui.accessible
import com.wirelessalien.zipxtract.nativeui.dp
import com.wirelessalien.zipxtract.nativeui.label


internal fun lanDeviceButton(context: Context, device: LanDevice, link: LanLink, directUsb: Boolean = false, click: () -> Unit): View = with(context) {
    val palette = Palette(this)
    val wired = link == LanLink.WIRED
    val button = object : FrameLayout(this) {
        override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"
    }.apply {
        background = palette.pressable(palette.surface, dp(20).toFloat())
        isFocusable = true
        accessible(listOf(device.shape.label, device.brand, device.model, if (directUsb) "USB 有线" else if (wired) "有线连接" else "无线连接")
            .filter { it.isNotBlank() }.joinToString(" "))
        setOnClickListener { click() }
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(18), dp(8), dp(14))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    val graphic = FrameLayout(this)
    graphic.addView(deviceArt(this, device), FrameLayout.LayoutParams(dp(70), dp(72), Gravity.CENTER))
    val model = label(device.model, 14f, palette.text, true).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    val transport = if (directUsb) "USB 有线" else if (wired) "有线网络" else "无线"
    val type = label("${device.shape.label} · $transport",
        12f, palette.secondary).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    listOf(graphic, model, type).forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    content.addView(graphic, LinearLayout.LayoutParams(dp(82), dp(78)))
    content.addView(model, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    content.addView(type, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
    button.addView(content, FrameLayout.LayoutParams(-1, -2))
    button.addView(ImageView(this).apply {
        setImageResource(when {
            directUsb -> R.drawable.ic_usb_link
            wired -> R.drawable.ic_wired_link
            else -> R.drawable.ic_wireless_link
        })
        setColorFilter(when {
            !wired -> palette.blue
            palette.dark -> 0xff73e4d3.toInt()
            else -> 0xff007a71.toInt()
        })
        val fill = when {
            !wired -> palette.selected
            palette.dark -> 0xff163b3b.toInt()
            else -> 0xffddf5f0.toInt()
        }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = palette.background(fill, dp(13).toFloat())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply {
        topMargin = dp(6)
        marginEnd = dp(6)
    })
    button
}

/** The picker and both roles of the transfer scene share the same aspect-preserving artwork. */
internal fun genericDeviceArt(context: Context, shape: LanShape): ImageView = ImageView(context).apply {
    scaleType = ImageView.ScaleType.FIT_CENTER
    setImageResource(when (shape) {
        LanShape.PHONE -> R.drawable.ic_device_phone
        LanShape.TABLET -> R.drawable.ic_device_tablet
        LanShape.PC -> R.drawable.ic_device_computer
        LanShape.FOLDABLE -> R.drawable.ic_device_foldable
    })
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}
