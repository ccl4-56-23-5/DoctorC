package com.wirelessalien.zipxtract

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.wirelessalien.zipxtract.lan.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class SmallTreeDeviceTest {
    @Test fun manySmallFilesKeepBytesAndTimes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.getExternalFilesDir(null), "small-" + System.nanoTime()).canonicalFile
        val src = File(root, "source").apply { check(mkdirs()) }
        try {
            val files = List(320) { i ->
                File(src, "item-$i.bin").apply {
                    writeBytes(ByteArray((i % 9) * 512) { (it + i).toByte() })
                    check(setLastModified(1600000000123L + i))
                }
            }
            repeat(4) { pass ->
                val out = File(root, "out").apply { check(mkdir()) }
                val times = (files + src).associateWith(FileTimes::read)
                val wire = ByteArrayOutputStream()
                val start = System.nanoTime()
                val plan = LanTreePlan.scan(listOf(src)) {}
                plan.write(wire, {}, {})
                val sent = System.nanoTime()
                assertEquals(plan.offer.wireBytes, wire.size().toLong())
                wire.write(17)
                val stream = wire.toByteArray().inputStream()
                LanTreeDestination.receive(out, plan.offer, stream, LanCompleted(), {}, LanBatchProgress(321, plan.offer.contentBytes) {})
                val end = System.nanoTime()
                assertEquals(17, stream.read())
                val target = File(out, src.name)
                assertEquals(times[src], FileTimes.read(target))
                assertEquals(files.size, target.list()!!.size)
                for (file in files) {
                    val copy = File(target, file.name)
                    assertEquals(times[file], FileTimes.read(copy))
                    assertArrayEquals(file.readBytes(), copy.readBytes())
                }
                Log.i("FdcBench", "pass=$pass sendUs=${(sent-start)/1000} receiveUs=${(end-sent)/1000} totalUs=${(end-start)/1000}")
                check(out.deleteRecursively())
            }
        } finally { root.deleteRecursively() }
    }
}
