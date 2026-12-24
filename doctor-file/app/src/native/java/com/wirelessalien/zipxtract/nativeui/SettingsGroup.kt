package com.wirelessalien.zipxtract.nativeui

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import com.wirelessalien.zipxtract.R

internal data class SettingRow(
    val title: String,
    val icon: String,
    val detail: String = "",
    val checked: Boolean? = null,
    val path: Boolean = false,
    val rowId: Int = View.NO_ID,
    val onClick: (View) -> Unit
)

internal class SettingsGroup(context: Context, heading: String, entries: List<SettingRow>) : LinearLayout(context) {
    private val palette = Palette(context)

    init {
        orientation = VERTICAL
        setPadding(dp(16), 0, dp(16), dp(15))
        addView(context.label(heading, 14f, palette.secondary, true).apply {
            setPadding(dp(12), dp(6), dp(12), dp(9))
            ViewCompat.setAccessibilityHeading(this, true)
        })
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = palette.background(palette.page, dp(23).toFloat())
            clipToOutline = true
        }
        entries.forEachIndexed { index, entry ->
            if (index > 0) card.addView(View(context).apply { setBackgroundColor(palette.line) },
                LayoutParams(-1, 1).apply { marginStart = dp(60); marginEnd = dp(18) })
            card.addView(setting(entry), LayoutParams(-1, -2))
        }
        addView(card, LayoutParams(-1, -2))
    }

    private fun dp(value: Int) = context.dp(value)

    private fun setting(entry: SettingRow) = LinearLayout(context).apply {
        id = entry.rowId
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(62)
        setPadding(dp(18), dp(7), dp(14), dp(7))
        background = palette.pressable(Color.TRANSPARENT, 0f)
        addView(ImageView(context).apply {
            setImageDrawable(Art.drawable(context, entry.icon))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(dp(28), dp(28)))
        val words = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(0, dp(5), 0, dp(5))
            addView(context.label(entry.title, 16f, palette.text))
            if (entry.detail.isNotEmpty()) addView(context.label(entry.detail, 13f, palette.secondary).apply {
                setPadding(0, dp(4), 0, 0)
                if (!entry.path) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            })
        }
        addView(words, LayoutParams(0, -2, 1f).apply { marginStart = dp(14); marginEnd = dp(8) })
        if (entry.checked != null) {
            val toggle = NativeToggle(context).apply {
                isChecked = entry.checked
                accessible(entry.title)
                setOnClickListener(entry.onClick)
            }
            addView(toggle, LayoutParams(dp(60), dp(48)))
            setOnClickListener { toggle.performClick() }
        } else {
            val chevron = ImageView(context).apply {
                setImageDrawable(Art.drawable(context, "chevron"))
                imageAlpha = 145
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(chevron, LayoutParams(dp(16), dp(16)))
            setTag(R.id.native_menu_origin, chevron)
            isFocusable = true
            setOnClickListener(entry.onClick)
        }
    }
}
