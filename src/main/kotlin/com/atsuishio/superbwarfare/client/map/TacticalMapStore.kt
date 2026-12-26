package com.atsuishio.superbwarfare.client.map

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.Deflater
import java.util.zip.Inflater

// 与旧 .bin 文件一致。原版 ChunkPos.toLong() 的两个坐标顺序相反。
internal fun chunkPosKey(cx: Int, cz: Int) = (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)

internal data class RegionPos(val rx: Int, val rz: Int) {
    companion object {
        fun of(key: Long) = RegionPos((key shr 36).toInt(), key.toInt() shr 4)
    }
}

/** 仅在 IO 线程使用。目录不可变，退出世界后排队的写入仍指向原存档。 */
internal class TacticalMapStore(private val directory: File) {
    private fun file(pos: RegionPos) = File(directory, "${pos.rx}_${pos.rz}.bin")

    fun index(): Set<RegionPos> = directory.listFiles()?.mapNotNullTo(hashSetOf()) {
        if (it.extension != "bin") return@mapNotNullTo null
        val name = it.nameWithoutExtension
        RegionPos(name.substringBefore('_').toIntOrNull() ?: return@mapNotNullTo null,
            name.substringAfter('_', "").toIntOrNull() ?: return@mapNotNullTo null)
    } ?: emptySet()

    // LE: count, then (key, compressed length, zlib data). Bound every allocation
    // before reading untrusted files. Salvage complete records but never rewrite
    // a truncated, misplaced or unrecognised container.
    private fun records(pos: RegionPos, writing: Boolean): MutableMap<Long, ByteArray> {
        val path = file(pos).toPath()
        val result = linkedMapOf<Long, ByteArray>()
        if (Files.notExists(path)) return result
        val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_FILE + 1) }
        require(bytes.size in 4..MAX_FILE)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = buffer.int
        require(count in 0..256)
        for (i in 0 until count) {
            if (buffer.remaining() < 12) break
            val key = buffer.long
            val length = buffer.int
            if (length !in 1..buffer.remaining()) break
            if (length > MAX_RECORD || RegionPos.of(key) != pos) {
                buffer.position(buffer.position() + length)
                continue
            }
            result[key] = ByteArray(length).also { buffer.get(it) }
        }
        if (writing) require(result.size == count && !buffer.hasRemaining())
        return result
    }

    fun read(pos: RegionPos): Map<Long, ByteArray> {
        val chunks = records(pos, false)
        val inflater = Inflater()
        try {
            val output = ByteArray(RAW_BYTES + 1)
            val decoded = linkedMapOf<Long, ByteArray>()
            for ((key, data) in chunks) {
                inflater.reset()
                inflater.setInput(data)
                val size = try {
                    inflater.inflate(output)
                } catch (_: java.util.zip.DataFormatException) {
                    continue
                }
                if (inflater.finished() && (size == COLOR_BYTES || size == RAW_BYTES)) {
                    decoded[key] = output.copyOf(size)
                }
            }
            return decoded
        } finally {
            inflater.end()
        }
    }

    fun merge(pos: RegionPos, updates: Map<Long, ByteArray>) {
        Files.createDirectories(directory.toPath())
        val chunks = records(pos, true)
        val deflater = Deflater(Deflater.BEST_SPEED)
        var changed = false
        try {
            val tmp = ByteArray(MAX_RECORD)
            for ((key, raw) in updates) {
                require(RegionPos.of(key) == pos && raw.size == RAW_BYTES)
                deflater.reset()
                deflater.setInput(raw)
                deflater.finish()
                val size = deflater.deflate(tmp)
                check(deflater.finished())
                val compressed = tmp.copyOf(size)
                if (!compressed.contentEquals(chunks[key])) {
                    chunks[key] = compressed
                    changed = true
                }
            }
        } finally {
            deflater.end()
        }
        if (!changed) return
        val buffer = ByteBuffer.allocate(4 + chunks.values.sumOf { 12 + it.size }).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(chunks.size)
        chunks.forEach { (key, data) -> buffer.putLong(key).putInt(data.size).put(data) }
        val target = file(pos).toPath()
        val temp = Files.createTempFile(directory.toPath(), "map_", ".tmp")
        try {
            Files.write(temp, buffer.array())
            // Never delete the original before replacement, even on IO failure.
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        const val COLOR_BYTES = 1024
        const val RAW_BYTES = 1536
        private const val MAX_RECORD = 4096
        private const val MAX_FILE = 4 + 256 * (12 + MAX_RECORD)
    }
}
