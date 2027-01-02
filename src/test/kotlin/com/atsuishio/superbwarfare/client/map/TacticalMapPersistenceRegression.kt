package com.atsuishio.superbwarfare.client.map

import com.atsuishio.superbwarfare.client.map.context.MarkerPersistence
import com.atsuishio.superbwarfare.client.map.context.MarkerRecord
import java.io.IOException
import java.nio.file.Files
import java.util.*

/** Standalone persistence checks without launching Minecraft. */
fun main() {
    val link = UUID.randomUUID().toString()
    val legacy = MarkerRecord(2, "基地|北门", -1, 2, 3, 4, emptyList())
    val text = "基地|北门|-1|2|3|4"
    check(MarkerRecord.decode(text) == legacy)
    check(MarkerRecord.decode("$text|") == legacy)
    check(MarkerRecord.decode("$text|$link") == legacy.copy(connections = listOf(link)))
    check(runCatching { MarkerRecord.decode("bad|1|2") }.isFailure)

    val dir = Files.createTempDirectory("sbw-markers").toFile()
    try {
        val file = dir.resolve("marker.txt")
        file.writeText(text)
        val edited = legacy.copy(name = "A|B\n\"北门\"", connections = listOf(link))
        MarkerPersistence.writeMarker(file, edited)
        check(MarkerRecord.decode(file.readText()) == edited)
        val blocked = dir.resolve("blocked.txt")
        check(blocked.mkdir())
        val original = blocked.resolve("original")
        original.writeText(text)
        check(runCatching { MarkerPersistence.writeMarker(blocked, edited) }.exceptionOrNull() is IOException)
        check(original.readText() == text)
        check(dir.listFiles()!!.toSet() == setOf(file, blocked))
    } finally {
        dir.deleteRecursively()
    }

    val a = chunkPosKey(0, 0)
    val b = chunkPosKey(1, 0)
    val c = chunkPosKey(20, 0)
    val tile = RegionPos.of(a)
    val other = RegionPos.of(c)
    val writes = mutableListOf<RegionPos>()
    val stored = mutableMapOf<Long, ByteArray>()
    val writer = TileWriter { pos, changes ->
        writes.add(pos)
        if (pos == tile && writes.size <= 3) throw IOException("Simulated write failure")
        stored.putAll(changes)
    }
    writer.write(linkedMapOf(
        tile to mutableMapOf(a to byteArrayOf(1), b to byteArrayOf(2)),
        other to mutableMapOf(c to byteArrayOf(3))
    ))
    check(writer.retryCount == 2)
    writer.write(linkedMapOf(tile to mutableMapOf(a to byteArrayOf(4))))
    check(writer.retryCount == 2)
    writer.write(linkedMapOf())
    check(writer.retryCount == 0)
    check(writes == listOf(tile, other, tile, tile))
    check(stored[a].contentEquals(byteArrayOf(4)))
    check(stored[b].contentEquals(byteArrayOf(2)))
    check(stored[c].contentEquals(byteArrayOf(3)))
}
