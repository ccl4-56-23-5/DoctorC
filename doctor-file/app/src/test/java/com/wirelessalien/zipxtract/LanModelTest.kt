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
