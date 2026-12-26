package com.wirelessalien.zipxtract.lan

import java.util.Locale

internal object DeviceModels {
    private const val LEICA = "Leica 17 Ultra"
    private const val ULTRA = "Xiaomi 17 Ultra"

    fun pretty(value: String): String {
        val key = value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        return when (key) {
            "25079rpdcc", "turner", "redmikpad", "kpad" -> "REDMI K Pad"
            "24031pn0dc", "24030pn60g", "aurora", "aurorapro", "xiaomi14ultra", "14ultra" -> "Xiaomi 14 Ultra"
            "25128pna1c", "xiaomi25128pna1c", "xiaomi17ultra25128pna1c", "xiaomi17ultraleica",
            "xiaomi17ultraleicaedition", "xiaomi17ultrabyleica",
            "xiaomi17ultra徕卡版", "leica17ultra", "小米17ultra徕卡版",
            "17ultraleicaedition", "17ultrabyleica", "17ultra徕卡版", "leica17u",
            "17u徕卡版", "小米17u徕卡版", "xiaomi17u徕卡版" -> LEICA
            "2512bpndac", "2512bpndag", "2512bpndai", "xiaomi17ultra", "小米17ultra",
            "17ultra", "17u", "xiaomi17u", "小米17u" -> ULTRA
            else -> value
        }
    }
    // 2512BPNDAC alone does not establish the edition. Never advertise raw hardware hints.
    fun localName(model: String, hints: () -> List<String>): String {
        val name = pretty(model)
        return if (name == ULTRA && hints().any { pretty(it) == LEICA }) LEICA else name
    }

    fun slot(value: String) = when (pretty(value)) {
        "REDMI K Pad" -> 0
        "Xiaomi 14 Ultra" -> 1
        // The black-and-silver back belongs exclusively to the Leica edition.
        LEICA -> 2
        else -> -1
    }
    fun shape(value: String, fallback: LanShape) = when(slot(value)) {
        0 -> LanShape.TABLET
        1,2 -> LanShape.PHONE
        else -> fallback
    }
}
