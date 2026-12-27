package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.debug.TrackedTerrainDebugClient
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import kotlinx.serialization.Serializable

/**
 * One chunk of collision-shape edges for a tracked vehicle.
 *
 * The edges are in the chassis body frame; [originX].. is that body's origin in
 * the vehicle data frame. They are the hull, articulation, wheel and run shapes
 * that were installed, not a second collision shape.
 */
@RegisterPacket
@Serializable
class TrackedCollisionDebugMessage(
    val entityId: Int,
    val clear: Boolean,
    val epoch: Long,
    val chunkIndex: Int,
    val chunkCount: Int,
    val truncated: Boolean,
    val segments: FloatArray,
    val update: Long = 0L,
    val originX: Float = 0f,
    val originY: Float = 0f,
    val originZ: Float = 0f,
) : ClientPacketPayload() {
    init {
        val width = TrackedCollisionDebug.FLOATS_PER_SEGMENT
        require(segments.size % width == 0 && segments.size / width <= TrackedCollisionDebug.CHUNK_SEGMENTS)
    }

    override fun PayloadContext.handler() {
        TrackedTerrainDebugClient.acceptShapes(this@TrackedCollisionDebugMessage)
    }

    companion object {
        fun clear(entityId: Int) = TrackedCollisionDebugMessage(
            entityId, true, 0L, 0, 1, false, FloatArray(0), 0L,
        )

        fun chunks(entityId: Int, snapshot: TrackedCollisionDebug.Snapshot): List<TrackedCollisionDebugMessage> {
            val width = TrackedCollisionDebug.FLOATS_PER_SEGMENT
            val count = snapshot.segmentCount
            if (count == 0) {
                return listOf(
                    TrackedCollisionDebugMessage(
                        entityId, false, snapshot.epoch, 0, 1, snapshot.truncated, FloatArray(0),
                        snapshot.update, snapshot.originX, snapshot.originY, snapshot.originZ,
                    ),
                )
            }
            val chunkSize = TrackedCollisionDebug.CHUNK_SEGMENTS
            val chunks = (count + chunkSize - 1) / chunkSize
            return (0 until chunks).map { chunk ->
                val start = chunk * chunkSize
                val end = minOf(count, start + chunkSize)
                TrackedCollisionDebugMessage(
                    entityId = entityId,
                    clear = false,
                    epoch = snapshot.epoch,
                    chunkIndex = chunk,
                    chunkCount = chunks,
                    truncated = snapshot.truncated,
                    segments = snapshot.segments.copyOfRange(start * width, end * width),
                    update = snapshot.update,
                    originX = snapshot.originX,
                    originY = snapshot.originY,
                    originZ = snapshot.originZ,
                )
            }
        }
    }
}
