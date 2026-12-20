package com.wirelessalien.zipxtract.lan

import java.util.Locale

internal object DeviceModels {
    fun pretty(value: String): String {
        val key = value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        return when (key) {
            "25079rpdcc", "turner", "redmikpad", "kpad" -> "REDMI K Pad"
            "24031pn0dc", "24030pn60g", "aurora", "aurorapro", "xiaomi14ultra", "14ultra" -> "Xiaomi 14 Ultra"
            "25128pna1c", "xiaomi17ultraleica", "xiaomi17ultraleicaedition", "xiaomi17ultrabyleica",
            "xiaomi17ultra徕卡版", "leica17ultra", "小米17ultra徕卡版" -> "Leica 17 Ultra"
            "2512bpndac", "2512bpndag", "2512bpndai" -> "Xiaomi 17 Ultra"
            else -> value
        }
    }
    fun slot(value: String) = when (pretty(value)) {
        "REDMI K Pad" -> 0
        "Xiaomi 14 Ultra" -> 1
        "Leica 17 Ultra" -> 2
        else -> -1
    }
    fun shape(value: String, fallback: LanShape) = when(slot(value)) {
        0 -> LanShape.TABLET
        1,2 -> LanShape.PHONE
        else -> fallback
    }
}
