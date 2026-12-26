package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.Mod
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One client-side mailbox per world session. Never hand a Level or a NativeImage to the worker. */
internal class TacticalMapIo(private val store: TacticalMapStore) {
    private val index = CompletableFuture.supplyAsync({
        try {
            store.index()
        } catch (e: Exception) {
            Mod.LOGGER.warn("Cannot index tactical map: {}", e.message)
            emptySet()
        }
    }, worker)

    private val reads = linkedMapOf<RegionPos, CompletableFuture<Map<Long, ByteArray>>>()
    private var pending = linkedMapOf<RegionPos, MutableMap<Long, ByteArray>>()
    private var count = 0
    private var writing: CompletableFuture<Unit>? = null
    private var lastFlush = System.nanoTime()
    private val saved = hashSetOf<RegionPos>()

    val ready get() = index.isDone
    val saturated get() = count >= 1024
    fun exists(pos: RegionPos) = pos in saved || pos in index.getNow(emptySet())
    fun busy(pos: RegionPos) = pos in reads || pos in pending

    fun request(pos: RegionPos): Boolean {
        if (pos in reads) return true
        if (reads.size >= 4) return false
        reads[pos] = CompletableFuture.supplyAsync({
            try {
                store.read(pos)
            } catch (e: Exception) {
                Mod.LOGGER.warn("Skipping unreadable tactical map tile {}: {}", pos, e.message)
                emptyMap()
            }
        }, worker)
        return true
    }

    fun poll(): Pair<RegionPos, Map<Long, ByteArray>>? {
        val entry = reads.entries.firstOrNull() ?: return null
        val result = entry.value.getNow(null) ?: return null
        reads.remove(entry.key)
        return entry.key to result
    }

    // Arrays are immutable after publication. Repeated edits replace older snapshots.
    fun save(key: Long, data: ByteArray) {
        val pos = RegionPos.of(key)
        saved.add(pos)
        if (pending.getOrPut(pos) { linkedMapOf() }.put(key, data) == null) count++
    }

    fun flush(force: Boolean = false) {
        if (count == 0) return
        val now = System.nanoTime()
        if (!force && (writing?.isDone == false || (count < 512 && now - lastFlush < 5_000_000_000L))) return
        val batch = pending
        pending = linkedMapOf()
        lastFlush = now
        count = 0
        writing = CompletableFuture.supplyAsync({
            for ((pos, changes) in batch) {
                try {
                    store.merge(pos, changes)
                } catch (e: Exception) {
                    Mod.LOGGER.warn("Cannot save tactical map tile {}, keeping original: {}", pos, e.message)
                }
            }
        }, worker)
    }

    fun close() {
        reads.values.forEach { it.cancel(false) }
        index.cancel(false)
        flush(force = true)
    }

    companion object {
        // FIFO across sessions: reopening the same save cannot overtake its last write.
        // An idle worker exits automatically, while submitted writes can finish on normal exit.
        private val worker = ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS, LinkedBlockingQueue()) {
            Thread(it, "SBW tactical map IO").apply { isDaemon = false }
        }
    }
}
