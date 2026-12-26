package com.wirelessalien.zipxtract

import com.wirelessalien.zipxtract.nativeui.TransferSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferSelectionTest {
    @Test fun batchClearsOriginalMarksOnly() {
        val selected = TransferSelection()
        selected.addAll(listOf("a", "b", "c"))
        val delivered = requireNotNull(selected.receipt(selected))
        selected.remove("b")
        selected.addAll(listOf("b", "d"))
        assertEquals(listOf("a", "c", "b", "d"), selected.toList())
        delivered()
        assertEquals(listOf("b", "d"), selected.toList())
        selected.add("a")
        delivered()
        assertEquals(listOf("b", "d", "a"), selected.toList())
    }

    @Test fun directoryChangeAndIndependentSearchPreserveNewChoices() {
        val browser = TransferSelection()
        val search = TransferSelection()
        browser.add("one/a")
        search.add("one/a")
        val delivered = requireNotNull(browser.receipt(browser))
        browser.clear()
        browser.add("two/a")
        browser.add("one/a")
        delivered()
        assertEquals(listOf("two/a", "one/a"), browser.toList())
        assertEquals(listOf("one/a"), search.toList())
    }

    @Test fun menuAndExternalSharesDoNotClearUnrelatedItems() {
        val selected = TransferSelection()
        selected.addAll(listOf("a", "b"))
        assertNull(selected.receipt(emptyList()))
        assertNull(selected.receipt(listOf("c")))
        val one = requireNotNull(selected.receipt(listOf("b")))
        selected.add("c")
        one()
        assertEquals(listOf("a", "c"), selected.toList())
    }
}
