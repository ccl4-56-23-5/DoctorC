package com.wirelessalien.zipxtract
import com.wirelessalien.zipxtract.lan.*
import org.junit.Assert.*
import org.junit.Test

class LanModelTest {
    @Test fun aliasesAndFallback() {
        assertEquals("REDMI K Pad",DeviceModels.pretty("25079RPDCC"))
        assertEquals("Xiaomi 14 Ultra",DeviceModels.pretty("24031PN0DC"))
        assertEquals("Leica 17 Ultra",DeviceModels.pretty("25128PNA1C"))
        assertEquals("Xiaomi 17 Ultra",DeviceModels.pretty("2512BPNDAC"))
        assertEquals(1, DeviceModels.slot("aurora"))
        assertEquals(-1, DeviceModels.slot("some new model"))
    }
    @Test fun onlyLeica17UltraUsesTheBlackAndSilverBack() {
        val models = mapOf(
            "Xiaomi 17 Ultra" to listOf("2512BPNDAC", "2512BPNDAG", "2512BPNDAI", "Xiaomi 17 Ultra",
                "小米17 Ultra", "17 Ultra", "17U", "Xiaomi 17U", "小米17u"),
            "Leica 17 Ultra" to listOf("25128PNA1C", "Xiaomi 17 Ultra Leica", "Xiaomi 17 Ultra Leica Edition",
                "Xiaomi 17 Ultra by Leica", "Xiaomi 17 Ultra 徕卡版", "Leica 17 Ultra", "小米17 Ultra徕卡版",
                "17 Ultra Leica Edition", "17 Ultra by Leica", "17 Ultra 徕卡版", "Leica 17u",
                "17U徕卡版", "小米17u徕卡版", "Xiaomi 17U徕卡版", "Xiaomi 25128PNA1C", "Xiaomi 17 Ultra (25128PNA1C)")
        )
        for ((name, aliases) in models) for (alias in aliases) {
            val reported = DeviceModels.pretty(alias)
            assertEquals(alias, name, reported)
            val leica = name == "Leica 17 Ultra"
            assertEquals(alias, if (leica) 2 else -1, DeviceModels.slot(alias))
            assertEquals(alias, if (leica) 2 else -1, DeviceModels.slot(reported))
            assertEquals(alias, if (leica) LanShape.PHONE else LanShape.TABLET, DeviceModels.shape(reported, LanShape.TABLET))
        }
        for (other in listOf("Xiaomi 17", "17 Pro Max", "17 Ultra Plus", "2512BPNDAX",
            "25128PNA1G", "Galaxy S17 Ultra", "17U PC", "My Xiaomi 17 Ultra")) {
            assertEquals(other, DeviceModels.pretty(other))
            assertEquals(other, -1, DeviceModels.slot(other))
            assertEquals(other, LanShape.PC, DeviceModels.shape(other, LanShape.PC))
        }
    }
    @Test fun localEditionNeedsPositiveEvidenceAndDoesNotAdvertiseHints() {
        for (model in listOf("2512BPNDAC", "Xiaomi 17 Ultra", "17U")) {
            for (hint in listOf("25128PNA1C", "Xiaomi 17 Ultra 徕卡版", "Xiaomi 17 Ultra by Leica")) {
                val reported = DeviceModels.localName(model) { listOf("unknown", hint, "17 Ultra") }
                assertEquals("Leica 17 Ultra", reported)
                assertEquals(2, DeviceModels.slot(reported))
            }
            for (hint in listOf("", "unknown", "2512BPNDAC", "25128PNA1G", "Leica", "17 Ultra", "private sku")) {
                val reported = DeviceModels.localName(model) { listOf(hint) }
                assertEquals("Xiaomi 17 Ultra", reported)
                assertEquals(-1, DeviceModels.slot(reported))
            }
        }
        for (model in listOf("25128PNA1C", "24031PN0DC", "Xiaomi 17", "other")) {
            assertEquals(DeviceModels.pretty(model), DeviceModels.localName(model) { error("unnecessary query") })
        }
    }
    @Test fun onlyClearThisSuccess() {
        val a = LanTask("a","", LanProgress("transfer",99))
        assertSame(a,a.afterGracePeriod("a"))
        val ok=a.finish(LanBatchResult())
        assertNull(ok.afterGracePeriod("a"))
        assertSame(ok,ok.afterGracePeriod("b"))
        val failed=a.finish(LanBatchResult(error="failed"))
        assertSame(failed,failed.afterGracePeriod("a"))
    }
}
