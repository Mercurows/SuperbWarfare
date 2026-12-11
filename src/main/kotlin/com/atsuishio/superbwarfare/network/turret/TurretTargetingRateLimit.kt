package com.atsuishio.superbwarfare.network.turret

object TurretTargetingRateLimit {
    @JvmStatic
    fun allows(now: Long, last: Long?, cooldown: Long): Boolean {
        if (last == null) return true
        return now - last >= cooldown
    }

    @JvmStatic
    fun remaining(now: Long, last: Long?, cooldown: Long): Long {
        if (last == null) return 0L
        val elapsed = now - last
        return if (elapsed < 0L) 0L else (cooldown - elapsed).coerceAtLeast(0L)
    }
}
