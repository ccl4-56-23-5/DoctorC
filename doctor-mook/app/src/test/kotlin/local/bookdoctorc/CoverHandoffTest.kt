package local.bookdoctorc

import org.junit.Assert.assertEquals
import org.junit.Test

class CoverHandoffTest {
    @Test fun rapidSkipDoesNotClearOldFrameOrCommitLateResult() {
        var shown = "A"
        fun refresh(selected: String, cache: Map<String,String>, pending: Set<String>) {
            val image = cache[selected]
            when (CoverHandoff.resolve(true, image != null, selected in cache, selected in pending)) {
                CoverHandoff.HOLD -> Unit
                CoverHandoff.IMAGE -> shown = image!!
                else -> shown = "fallback"
            }
        }
        refresh("B", emptyMap(), setOf("B"))
        assertEquals("A",shown)
        refresh("C", mapOf("B" to "B"), setOf("C"))
        assertEquals("A",shown)
        refresh("C", mapOf("C" to "C"), emptySet())
        assertEquals("C",shown)
    }
    @Test fun pendingPreviewAndKnownMissingArtAreDistinct() {
        assertEquals(CoverHandoff.IMAGE,CoverHandoff.resolve(true,true,false,true))
        assertEquals(CoverHandoff.FALLBACK,CoverHandoff.resolve(true,false,true,false))
        assertEquals(CoverHandoff.FALLBACK,CoverHandoff.resolve(true,false,false,false))
        assertEquals(CoverHandoff.CLEAR,CoverHandoff.resolve(false,false,false,false))
    }
}
