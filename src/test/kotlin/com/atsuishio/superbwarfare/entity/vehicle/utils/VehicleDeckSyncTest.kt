package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.network.decodeFrom
import com.atsuishio.superbwarfare.network.encodeTo
import com.atsuishio.superbwarfare.network.message.receive.DeckAnchor
import com.atsuishio.superbwarfare.network.message.receive.DeckContactsMessage
import com.atsuishio.superbwarfare.tools.OBB
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.entity.WalkAnimationState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VehicleDeckSyncTest {
    @Test fun localEyeAndYawStayOnTheRenderedCubeForEitherTickOrder() {
        fun pose(deg: Double) = Matrix4d().translation(4.0, 2.0, 3.0).rotateY(-Math.toRadians(deg))
        fun feet(deg: Double, x: Double): Vec3 {
            val point = pose(deg).transformPosition(Vector3d(x, 1.0, 0.0))
            return Vec3(point.x, point.y, point.z)
        }
        for (advance in listOf(0.0, 4.0)) {
            for (i in 0..10) {
                val t = i / 10.0
                val angle = 178.0 + advance + 4.0 * t
                val mouse = i * 1.25f
                val view = DeckPresentation.localViewAt(pose(178.0), pose(-178.0), pose(angle),
                    feet(178.0, 2.0), feet(-178.0, 2.3), 182f + mouse, t)!!
                assertEquals(0.0, view.feet.distanceTo(feet(angle, 2.0 + 0.3 * t)), 1e-9)
                assertEquals(angle.toFloat() + mouse, view.yaw, 1e-4f)
            }
        }
    }

    @Test fun deckStopsInterpolatedStrideAndAllowsWalkingAfterDetach() {
        val walk = WalkAnimationState()
        walk.update(1f, 1f)
        walk.update(0.5f, 1f)
        val phase = walk.position()
        repeat(3) { DeckPresentation.stopWalk(walk) }
        for (t in listOf(0f, 0.5f, 1f)) {
            assertEquals(0f, walk.speed(t))
            assertEquals(phase, walk.position(t))
        }
        walk.update(1f, 0.4f)
        assertEquals(0.4f, walk.speed())
    }

    @Test fun movingDeckKeepsTheSameRenderAnchorThroughAccelerationAndReversal() {
        val box = OBB(Vector3d(-2.0, 1.0, 0.0), Vector3d(1.0), Quaterniond(), OBB.Part.BODY)
        val boxes = listOf(box)
        val feet = Vector3d(-1.75, 2.0, 0.0)
        var anchor = Vector3d(feet)
        var x = 0.0
        for (step in listOf(0.2, 0.65, 0.65, 0.0, -0.4, 0.0)) {
            val previous = VehicleDeckCarry.Contact(0, box)
            x += step
            box.center.x = x - 2.0
            VehicleDeckCarry.relativePose(previous.pose, previous.current(boxes)!!).transformPosition(feet)
            val next = Matrix4d().translation(-x, 0.0, 0.0).transformPosition(Vector3d(feet))
            for (t in listOf(0.0, 0.5, 1.0)) {
                val renderedX = x - step * (1.0 - t)
                val hull = Matrix4d().translation(renderedX, 0.0, 0.0)
                val point = DeckPresentation.worldFeet(hull, anchor, next, t)
                assertEquals(-1.75, point.x - renderedX, 1e-9)
            }
            anchor = next
        }
    }

    @Test fun viewOnlyInterpolatesThisTicksDeckTurn() {
        for (sign in listOf(-1f, 1f)) {
            val before = Matrix4d().rotateY(Math.toRadians(-179.0 * sign))
            val after = Matrix4d().rotateY(Math.toRadians(179.0 * sign))
            val turn = VehicleDeckCarry.yawChange(VehicleDeckCarry.relativePose(before, after))
            val current = 179f * sign + turn
            for (i in 0..10) {
                val t = i / 10f
                val mouse = i * 1.5f
                assertEquals((179f + 2f * t) * sign + mouse,
                    DeckPresentation.interpolateTurn(current + mouse, turn, t, true), 0.0001f)
            }
            assertEquals(current, DeckPresentation.interpolateTurn(current, turn, 0f, false))
        }
    }

    @Test fun movementLockSurvivesTickOrderButNotRemovalOrTeleport() {
        val pose = Matrix4d().translation(100.0, 65.0, -100.0).rotateY(0.75)
        val local = Vector3d(0.5, 1.875, -2.5)
        val feet = pose.transformPosition(Vector3d(local))
        for (age in 0L..1L) assertEquals(true, VehicleDeckCarry.atRecordedFeet(age, pose, local, feet))
        assertEquals(false, VehicleDeckCarry.atRecordedFeet(2L, pose, local, feet))
        assertEquals(false, VehicleDeckCarry.atRecordedFeet(0L, pose, local, feet.add(1.0, 0.0, 0.0)))
    }

    @Test fun turningAndTranslationDoNotCountAsImpact() {
        val local = Vector3d(-0.6, 1.875, -2.6)
        val pose = Matrix4d().translation(103.0, 64.2, 201.0).rotateY(0.4).rotateZ(0.08)
        val carried = pose.transformPosition(Vector3d(local))
        assertEquals(0.0, VehicleDeckCarry.closingMotion(pose, local, carried).length(), 1e-9)
        val walking = pose.transformPosition(Vector3d(local).add(0.0, 0.0, 0.18))
        assertEquals(0.18, VehicleDeckCarry.closingMotion(pose, local, walking).length(), 1e-9)
        val blocked = Vector3d(carried).sub(0.8, 0.0, 0.0)
        assertEquals(0.8, VehicleDeckCarry.closingMotion(pose, local, blocked).x, 1e-9)
    }

    @Test fun localWalkingUsesThePresentedHullPose() {
        val from = Vector3d(0.0, 1.875, -2.0)
        val to = Vector3d(0.0, 1.875, -1.6)
        val pose = Matrix4d().translation(200.0, 64.0, 100.0).rotateY(Math.PI / 2)
        for (i in 0..10) {
            val t = i / 10.0
            val point = DeckPresentation.worldFeet(pose, from, to, t)
            assertEquals(198.0 + 0.4 * t, point.x, 1e-9)
            assertEquals(65.875, point.y, 1e-9)
            assertEquals(100.0, point.z, 1e-9)
        }
    }

    @Test fun rotatingCubeFollowsAnArcBetweenPacketsAndResetsOnTransfer() {
        val anchor = DeckAnchor(52, 0.5f, 1f, 0f, 7)
        val sample = DeckPresentation.nextSample(null, 12, 10L, anchor)
        for (i in 0..10) {
            val t = i / 10.0
            val angle = t * Math.PI / 2
            val pose = Matrix4d().translation(20.0 + t, 2.0, 3.0).rotateY(angle).translate(1.5, 0.0, 0.0)
            val point = DeckPresentation.worldFeet(pose, sample.from, sample.to, 1.0)
            assertEquals(20.0 + t + 2 * Math.cos(angle), point.x, 1e-9)
            assertEquals(3.0 - 2 * Math.sin(angle), point.z, 1e-9)
        }
        val walk = DeckPresentation.nextSample(sample, 12, 11L, anchor.copy(x = 0.75f))
        assertEquals(sample.to, walk.from)
        val transfer = DeckPresentation.nextSample(walk, 12, 12L, anchor.copy(x = -2f, obbIndex = 8))
        assertEquals(transfer.to, transfer.from)
    }

    @Test fun contactBatchAndDetachRoundTrip() {
        val contacts = listOf(DeckAnchor(52, -0.5f, 1.875f, 0f, 7), DeckAnchor(23, 0.1f, 1.875f, -2f, 0))
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            for (anchors in listOf(contacts, emptyList())) {
                val message = DeckContactsMessage(123, anchors)
                encodeTo(buffer, message)
                assertEquals(message, decodeFrom<DeckContactsMessage>(buffer))
                assertEquals(0, buffer.readableBytes())
            }
        } finally {
            buffer.release()
        }
    }
}
