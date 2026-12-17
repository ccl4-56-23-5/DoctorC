package local.bookdoctorc

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordCloudTest {
    private val day=LocalDate.of(2026,12,17)
    @Test fun noAccount() = assertFalse(RecordCloud.due(false,"",day))
    @Test fun firstLaunchOrFailed() = assertTrue(RecordCloud.due(true,"",day))
    @Test fun skipSecondLaunch() = assertFalse(RecordCloud.due(true,day.toString(),day))
    @Test fun rollover() = assertTrue(RecordCloud.due(true,day.toString(),day.plusDays(1)))
}
