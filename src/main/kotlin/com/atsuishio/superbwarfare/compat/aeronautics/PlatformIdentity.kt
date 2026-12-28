package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.movingplatform.PlatformKey
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** Server-owned. A replacement or discontinuity gets a fresh key even with the same UUID. */
internal class PlatformIdentity(private val dimension: String) {
    private class Life(val instance: Any, val key: PlatformKey)
    private val lives = HashMap<UUID, Life>()
    private val owners = HashMap<PlatformKey, UUID>()

    fun key(uuid: UUID, instance: Any): PlatformKey {
        val previous = lives[uuid]
        if (previous?.instance === instance) return previous.key
        remove(uuid)
        val key = PlatformKey(dimension, ids.incrementAndGet(), 1)
        lives[uuid] = Life(instance, key)
        owners[key] = uuid
        return key
    }

    fun owner(key: PlatformKey) = owners[key]
    fun matches(key: PlatformKey, instance: Any) = lives[owners[key]]?.instance === instance

    fun remove(uuid: UUID) {
        lives.remove(uuid)?.let { owners.remove(it.key) }
    }

    fun retain(keys: Set<PlatformKey>) {
        lives.entries.removeIf { it.value.key !in keys }
        owners.keys.retainAll(keys)
    }

    private companion object {
        val ids = AtomicLong()
    }
}
