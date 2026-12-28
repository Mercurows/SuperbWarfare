package com.atsuishio.superbwarfare.client.map

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DeflaterOutputStream

class TacticalMapStoreTest {
    @TempDir
    lateinit var directory: File

    // Encode independently of the new store, including the old X-high/Z-low key.
    private fun legacyTile(raw: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        DeflaterOutputStream(bytes).use { it.write(raw) }
        return ByteBuffer.allocate(16 + bytes.size()).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1).putInt(34).putInt(-17).putInt(bytes.size()).put(bytes.toByteArray()).array()
    }

    @Test
    fun readsBothLegacyFormatsAndPreservesNeighboursOnMerge() {
        val store = TacticalMapStore(directory)
        val pos = RegionPos(-2, 2)
        val file = File(directory, "-2_2.bin")
        val key = chunkPosKey(-17, 34)
        val other = chunkPosKey(-18, 35)
        val update = ByteArray(1536) { (it * 13).toByte() }
        for (size in listOf(1024, 1536)) {
            val raw = ByteArray(size) { (it * 7).toByte() }
            file.writeBytes(legacyTile(raw))
            assertEquals(setOf(pos), store.index())
            assertArrayEquals(raw, store.read(pos)[key])
            store.merge(pos, mapOf(other to update))
            val restored = TacticalMapStore(directory).read(pos)
            assertArrayEquals(raw, restored[key])
            assertArrayEquals(update, restored[other])
        }
    }

    @Test
    fun salvagesCompleteRecordsWithoutOverwritingTruncatedTile() {
        val file = File(directory, "-2_2.bin")
        val raw = ByteArray(1024)
        val truncated = legacyTile(raw).also { it[0] = 2 }
        file.writeBytes(truncated)
        val store = TacticalMapStore(directory)
        val pos = RegionPos(-2, 2)
        assertArrayEquals(raw, store.read(pos)[chunkPosKey(-17, 34)])
        assertThrows(IllegalArgumentException::class.java) {
            store.merge(pos, mapOf(chunkPosKey(-18, 35) to ByteArray(1536)))
        }
        assertArrayEquals(truncated, file.readBytes())
    }
}
