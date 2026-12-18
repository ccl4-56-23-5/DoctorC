package com.wirelessalien.zipxtract.lan

internal fun retryDelay(failures: Int): Long = 1000L shl (failures - 1).coerceIn(0, 3)

/** A successful AOA request must be followed by re-enumeration; never send probes concurrently. */
internal class AccessoryProbe {
    private var attempt = 0
    private var next = 0L
    private var pending = false
    fun begin(now: Long): Boolean {
        if (pending || now < next || attempt >= 4) return false
        pending = true
        attempt++
        return true
    }
    fun finish(now: Long, accepted: Boolean) {
        pending = false
        next = now + if (accepted) 6500L else retryDelay(attempt)
    }
    fun retry() {
        if (!pending) { attempt = 0; next = 0 }
    }
    val exhausted get() = !pending && attempt >= 4
}
