package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.client.debug.TrackedTerrainDebugClient
import com.atsuishio.superbwarfare.network.message.receive.TrackedCollisionDebugMessage
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackedCollisionDebugTest {
    @Test fun mitredPlateEdgesKeepOneStraightSurfaceAndTheActualEndCut() {
        val out = ArrayList<Float>()
        TrackedCollisionDebug.appendBox(out, Vector3f(), Quaternion(), Vector3f(.4f, .05f, .3f),
            TrackedCollisionDebug.KIND_RUN, .2f, -.3f)
        assertEquals(12, out.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT)
        for (edge in out.chunked(TrackedCollisionDebug.FLOATS_PER_SEGMENT)) for (offset in listOf(0, 3)) {
            val y = edge[offset + 1]; val z = edge[offset + 2]
            val expected = if (z < 0) -.3f + y * .2f else .3f - y * .3f
            assertEquals(expected, z, 1e-7f)
        }
    }
    @Test fun collisionEdgesTravelWithThePoseAcrossIntermediateUpdates() {
        fun frame(update: Long, y: Float) = TrackedRenderState(update = update,
            collision = TrackedCollisionDebug.Snapshot(update,
                floatArrayOf(0f,y,0f,1f,y,0f,TrackedCollisionDebug.KIND_HULL,0f), false, update = update))
        val sample = frame(240, 0f).interpolate(frame(252, 1f), .5f)
        assertTrue(sample.finite())
        assertEquals(sample.update, sample.collision!!.update)
        assertEquals(.5f, sample.collision.segments[1])
        assertEquals(.5f, sample.collision.segments[4])
        assertEquals(TrackedCollisionDebug.KIND_HULL, sample.collision.segments[6])
    }

    @Test
    fun anIdentityBoxHasTwelveEdgesAtItsExtents() {
        val out = ArrayList<Float>()
        TrackedCollisionDebug.appendBox(
            out,
            Vector3f(1f, 2f, 3f),
            Quaternion(),
            Vector3f(0.5f, 0.25f, 0.125f),
            TrackedCollisionDebug.KIND_HULL,
        )
        assertEquals(12, out.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT)
        val xs = FloatArray(out.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT * 2)
        var cursor = 0
        var slot = 0
        while (cursor + 8 <= out.size) {
            xs[slot++] = out[cursor]
            xs[slot++] = out[cursor + 3]
            assertEquals(TrackedCollisionDebug.KIND_HULL, out[cursor + 6])
            cursor += 8
        }
        assertTrue(xs.any { kotlin.math.abs(it - 0.5f) < 1.0e-4f })
        assertTrue(xs.any { kotlin.math.abs(it - 1.5f) < 1.0e-4f })
    }

    @Test
    fun aWheelCylinderUsesTheLocalXAxis() {
        val out = ArrayList<Float>()
        TrackedCollisionDebug.appendCylinder(
            out,
            Vector3f(0f, 0f, 0f),
            Quaternion(),
            0.2f,
            0.4f,
            TrackedCollisionDebug.KIND_WHEEL,
        )
        assertTrue(out.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT >= 16)
        var sawWidth = false
        var cursor = 0
        while (cursor + 8 <= out.size) {
            val ax = out[cursor]
            val bx = out[cursor + 3]
            if (kotlin.math.abs(ax - bx) > 0.3f) sawWidth = true
            assertEquals(TrackedCollisionDebug.KIND_WHEEL, out[cursor + 6])
            cursor += 8
        }
        assertTrue(sawWidth, "the cylinder generators must span the wheel width")
    }

    @Test
    fun nonTrackedCollisionChunksUpdateClientLatestShapesAndClear() {
        val entityId = 90017
        TrackedTerrainDebugClient.clearAll()
        try {
            val out = ArrayList<Float>()
            val basePos = Vector3f(10f, 4f, -6f)
            val halfSin = kotlin.math.sin(Math.PI * 0.25).toFloat()
            val halfCos = kotlin.math.cos(Math.PI * 0.25).toFloat()
            val baseRot = Quaternion(0f, halfSin, 0f, halfCos)
            // 模拟世界空间中位于底座前方 +1.5m（绕 Y 转 90° 后世界坐标为 +1.5 X）的一只车轮
            val wheelWorldPos = basePos.add(baseRot.toRotationMatrix().mult(Vector3f(1.2f, -0.5f, 1.5f), Vector3f()))
            TrackedCollisionDebug.appendBox(
                out,
                Vector3f(0f, 0f, 0f),
                Quaternion(),
                Vector3f(1.1f, 0.7f, 2.4f),
                TrackedCollisionDebug.KIND_HULL,
            )
            TrackedCollisionDebug.appendLinkCylinder(
                out = out,
                linkLocation = wheelWorldPos,
                linkRotation = baseRot,
                halfWidth = 0.22f,
                radius = 0.45f,
                baseLocation = basePos,
                baseRotation = baseRot,
            )
            val snap1 = TrackedCollisionDebug.Snapshot(
                epoch = 1L,
                segments = FloatArray(out.size) { out[it] },
                truncated = false,
                originX = 0f,
                originY = 0.8f,
                originZ = 0f,
                update = 10L,
            )
            assertTrue(snap1.finite())
            assertTrue(snap1.segmentCount >= 12 + 24, "must contain both hull OBB and wheel cylinder segments")

            for (msg in TrackedCollisionDebugMessage.chunks(entityId, snap1)) {
                TrackedTerrainDebugClient.acceptShapes(msg)
            }
            val view1 = TrackedTerrainDebugClient.latestShapesFor(entityId)
            assertNotNull(view1, "non-tracked shape view must be exposed via latestShapesFor")
            assertEquals(snap1.segmentCount, view1!!.segmentCount)
            assertEquals(0.8f, view1.origin[1], 1e-6f)

            // 同 update 但更高 epoch 应允许刷新，而乱序更老的 update 必须被丢弃
            val snap2 = TrackedCollisionDebug.Snapshot(2L, snap1.segments, false, 0f, 0.85f, 0f, update = 10L)
            for (msg in TrackedCollisionDebugMessage.chunks(entityId, snap2)) {
                TrackedTerrainDebugClient.acceptShapes(msg)
            }
            assertEquals(2L, TrackedTerrainDebugClient.latestShapesFor(entityId)?.epoch)

            val stale = TrackedCollisionDebug.Snapshot(99L, snap1.segments, false, 0f, 0.1f, 0f, update = 5L)
            for (msg in TrackedCollisionDebugMessage.chunks(entityId, stale)) {
                TrackedTerrainDebugClient.acceptShapes(msg)
            }
            assertEquals(2L, TrackedTerrainDebugClient.latestShapesFor(entityId)?.epoch)

            // 收到 clear 包后必须立即清除
            TrackedTerrainDebugClient.acceptShapes(TrackedCollisionDebugMessage.clear(entityId))
            assertNull(TrackedTerrainDebugClient.latestShapesFor(entityId))
            assertFalse(TrackedTerrainDebugClient.shapesVisible(entityId))
        } finally {
            TrackedTerrainDebugClient.clearAll()
        }
    }
}
