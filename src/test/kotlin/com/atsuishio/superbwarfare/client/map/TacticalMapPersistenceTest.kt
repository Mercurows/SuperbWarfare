package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.client.map.context.MarkerPersistence
import com.atsuishio.superbwarfare.client.map.context.MarkerRecord
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.util.UUID

class TacticalMapPersistenceTest {
    @Test
    fun legacyNamesWithPipesAndConnectionsSurviveReplacement(@TempDir directory: File) {
        val link = UUID.randomUUID().toString()
        val file = File(directory, "marker.txt")
        file.writeText("基地|北门|-1|2|3|4|$link")
        val record = MarkerRecord.decode(file.readText())
        assertEquals(MarkerRecord(2, "基地|北门", -1, 2, 3, 4, listOf(link)), record)
        val edited = record.copy(name = "A|B\n\"北门\"")
        MarkerPersistence.writeMarker(file, edited)
        assertEquals(edited, MarkerRecord.decode(file.readText()))
        assertEquals(listOf(file), directory.listFiles()!!.toList())
    }

    @Test
    fun legacyMarkersWithoutConnections() {
        val expected = MarkerRecord(2, "A|B", 1, -2, 3, 4, emptyList())
        assertEquals(expected, MarkerRecord.decode("A|B|1|-2|3|4|"))
        assertEquals(expected, MarkerRecord.decode("A|B|1|-2|3|4"))
        assertThrows(IllegalArgumentException::class.java) { MarkerRecord.decode("bad|1|2") }
    }

    @Test
    fun retryOnlyFailedTilesAndPreferNewerChunks() {
        val a = chunkPosKey(0, 0)
        val b = chunkPosKey(1, 0)
        val c = chunkPosKey(20, 0)
        val tile = RegionPos.of(a)
        val other = RegionPos.of(c)
        val writes = mutableListOf<RegionPos>()
        val stored = mutableMapOf<Long, ByteArray>()
        val writer = TileWriter { pos, changes ->
            writes.add(pos)
            if (writes.size == 1) throw IOException("Simulated write failure")
            stored.putAll(changes)
        }
        writer.write(linkedMapOf(
            tile to mutableMapOf(a to byteArrayOf(1), b to byteArrayOf(2)),
            other to mutableMapOf(c to byteArrayOf(3))
        ))
        assertEquals(2, writer.retryCount)
        writer.write(linkedMapOf(tile to mutableMapOf(a to byteArrayOf(4))))
        assertEquals(0, writer.retryCount)
        assertEquals(listOf(tile, other, tile), writes)
        assertArrayEquals(byteArrayOf(4), stored[a])
        assertArrayEquals(byteArrayOf(2), stored[b])
        assertArrayEquals(byteArrayOf(3), stored[c])
    }

    @Test
    fun retryWithoutNewEdits() {
        var attempts = 0
        val writer = TileWriter { _, _ -> if (++attempts == 1) throw IOException("Simulated write failure") }
        writer.write(linkedMapOf(RegionPos(0, 0) to mutableMapOf(0L to byteArrayOf(1))))
        writer.write(linkedMapOf())
        assertEquals(2, attempts)
        assertEquals(0, writer.retryCount)
    }
}
