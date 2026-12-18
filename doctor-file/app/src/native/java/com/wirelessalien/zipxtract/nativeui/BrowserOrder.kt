package com.wirelessalien.zipxtract.nativeui

import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import java.util.Locale

/** A separate ICU collator per sort. Never share mutable collation state across workers. */
internal fun browserOrder(): Comparator<String> {
    val names = Collator.getInstance(Locale.SIMPLIFIED_CHINESE) as RuleBasedCollator
    names.setNumericCollation(true)
    names.strength = Collator.SECONDARY
    return Comparator { a, b -> names.compare(a, b).takeIf { it != 0 } ?: a.compareTo(b) }
}
