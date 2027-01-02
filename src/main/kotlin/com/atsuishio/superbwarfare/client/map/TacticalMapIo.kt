package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.Mod
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

private typealias TileBatch = MutableMap<RegionPos, MutableMap<Long, ByteArray>>

// Only the FIFO worker touches failed snapshots. A later batch always wins per chunk.
internal class TileWriter(private val merge: (RegionPos, Map<Long, ByteArray>) -> Unit) {
    private val failed: TileBatch = linkedMapOf()
    @Volatile var retryCount = 0
        private set

    fun write(batch: TileBatch) {
        for ((pos, updates) in batch) {
            failed.getOrPut(pos) { linkedMapOf() }.putAll(updates)
        }
        val iterator = failed.iterator()
        while (iterator.hasNext()) {
            val (pos, updates) = iterator.next()
            try {
                merge(pos, updates)
                iterator.remove()
            } catch (e: Exception) {
                Mod.LOGGER.warn("Cannot save tactical map tile {}, keeping original", pos, e)
            }
        }
        retryCount = failed.values.sumOf { it.size }
    }
}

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
    private val writer = TileWriter(store::merge)
    private var pending: TileBatch = linkedMapOf()
    private var count = 0
    private var writing: CompletableFuture<Unit>? = null
    private var lastFlush = System.nanoTime()
    private val saved = hashSetOf<RegionPos>()

    val ready get() = index.isDone
    val saturated get() = count + writer.retryCount >= 1024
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
        if (count == 0 && writer.retryCount == 0) return
        val now = System.nanoTime()
        if (!force && (writing?.isDone == false ||
                ((count < 512 || writer.retryCount > 0) && now - lastFlush < 5_000_000_000L))) return
        val batch = pending
        pending = linkedMapOf()
        lastFlush = now
        count = 0
        writing = CompletableFuture.supplyAsync({ writer.write(batch) }, worker)
    }

    fun close() {
        reads.values.forEach { it.cancel(false) }
        index.cancel(false)
        flush(force = true)
        // Also cover an in-flight write whose failure is not visible at close time.
        worker.execute {
            if (writer.retryCount > 0) writer.write(linkedMapOf())
            if (writer.retryCount > 0) Mod.LOGGER.warn("Closing tactical map with {} unsaved chunks", writer.retryCount)
        }
    }

    companion object {
        // FIFO across sessions: reopening the same save cannot overtake its last write.
        // An idle worker exits automatically, while submitted writes can finish on normal exit.
        private val worker = ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS, LinkedBlockingQueue()) {
            Thread(it, "SBW tactical map IO").apply { isDaemon = false }
        }
    }
}
