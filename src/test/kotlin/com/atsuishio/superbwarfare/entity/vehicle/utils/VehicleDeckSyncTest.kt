package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.network.decodeFrom
import com.atsuishio.superbwarfare.network.encodeTo
import com.atsuishio.superbwarfare.network.message.receive.DeckAnchor
import com.atsuishio.superbwarfare.network.message.receive.DeckContactsMessage
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf
import org.joml.Matrix4d
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VehicleDeckSyncTest {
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

    @Test fun contactBatchAndDetachRoundTrip() {
        val contacts = listOf(DeckAnchor(52, -0.5f, 1.875f, 0f), DeckAnchor(23, 0.1f, 1.875f, -2f))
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
