package com.wirelessalien.zipxtract.lan

internal fun retryDelay(failures: Int): Long = 1000L shl (failures - 1).coerceIn(0, 3)

/** A successful AOA request must be followed by re-enumeration; never send probes concurrently. */
internal class AccessoryProbe {
    private var attempt = 0
    private var next = 0L
    private var pending = false
    fun begin(now: Long): Boolean {
        if (pending || now < next) return false
        pending = true
        attempt++
        return true
    }
    fun finish(now: Long, accepted: Boolean) {
        pending = false
        next = now + when {
            accepted -> 6500L
            attempt >= 4 -> 15_000L // A locked phone may not answer until its user selects MTP.
            else -> retryDelay(attempt)
        }
    }
    fun retry() {
        if (!pending) { attempt = 0; next = 0 }
    }
    val delayed get() = !pending && attempt >= 4
}

/** One OS prompt per physical attachment. Only a real denial waits for explicit retry. */
internal class UsbGrant {
    private var serial = 0
    private var pending = false
    private var requestedAt = 0L
    private var retryAt = 0L
    private var failures = 0
    var denied = false
        private set

    fun request(now: Long): Int? {
        if (denied || pending || now < retryAt) return null
        pending = true
        requestedAt = now
        return ++serial
    }

    fun result(id: Int) {
        // The callback itself is not proof of access. hasPermission() is authoritative.
        if (pending && id == serial) {
            pending = false
            denied = true
        }
    }

    fun failed(now: Long) {
        pending = false
        retryAt = now + retryDelay(++failures)
    }

    fun retry(now: Long) {
        if (!pending || now - requestedAt >= 15_000L) clear()
    }

    fun clear() {
        denied = false
        pending = false
        failures = 0
        retryAt = 0L
    }
}

/** Called under the session lock. A late reply cannot validate a later probe. */
internal class UsbIdleProbe {
    enum class Step { WAIT, PROBE, EXPIRED }
    private var nextAt = 0L
    var outstanding: String? = null
        private set

    fun reset(now: Long) {
        outstanding = null
        nextAt = now + 4000L
    }

    fun tick(now: Long, force: Boolean): Step {
        if (outstanding != null) return if (now >= nextAt) Step.EXPIRED else Step.WAIT
        if (!force && now < nextAt) return Step.WAIT
        outstanding = java.util.UUID.randomUUID().toString()
        nextAt = now + if (force) 3000L else 6000L
        return Step.PROBE
    }

    fun acknowledge(id: String, now: Long): Boolean {
        if (id != outstanding) return false
        reset(now)
        return true
    }
}
