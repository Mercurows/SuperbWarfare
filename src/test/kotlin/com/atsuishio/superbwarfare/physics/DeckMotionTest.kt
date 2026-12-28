package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DeckMotionTest {
    private val center = Vec3(6500.0, 60.0, -8200.0)
    private val up = Vec3(0.0, 1.0, 0.0)
    private val deck = DeckMotion(center, Vec3(8.0, 0.5, 3.0), up.scale(0.25))

    @Test fun movingPlatformAcceptanceVectors() {
        val forward = Vec3(0.0, 0.0, 1.0)
        val translating = DeckMotion(center, forward.scale(20.0), Vec3.ZERO)
        assertEquals(5.0, forward.scale(25.0).subtract(translating.velocityAt(center)).dot(forward))

        val rotating = DeckMotion(center, Vec3.ZERO, up)
        assertEquals(Vec3(0.0, 0.0, -10.0), rotating.velocityAt(center.add(10.0, 0.0, 0.0)))

        val mixed = ContactSum()
        mixed.add(up, 3.0, center, null)
        mixed.add(up, 1.0, center, DeckMotion(center, forward.scale(10.0), Vec3.ZERO))
        assertEquals(2.5, mixed.weightedVelocity(center).dot(forward) / mixed.impulseNs)
    }

    @Test fun parkedAxlesFollowYawAndDrivingAddsRelativeSpeed() {
        val pending = ContactSum()
        val contact = ContactSum()
        for (z in listOf(-2.0, 2.0)) {
            val axle = center.add(4.0, 1.0, z)
            pending.add(up, 42.0, axle, deck)
            contact.take(pending)
            val surface = contact.weightedVelocity(axle).scale(1.0 / contact.impulseNs)
            assertEquals(Vec3(8.0 + z * 0.25, 0.5, 2.0), surface)
            val driving = Vec3(8.0 + z * 0.25, 0.5, 7.0)
            assertEquals(Vec3(0.0, 0.0, 5.0), driving.subtract(surface))
            assertEquals(deck.velocity, contact.weightedVelocity(center).scale(1.0 / contact.impulseNs))
        }
    }

    @Test fun rampContactBlendsByLoadAndClearsOnSeparation() {
        val pending = ContactSum()
        val contact = ContactSum()
        pending.add(up, 3.0, center, null)
        pending.add(up, 1.0, center, deck)
        contact.take(pending)
        assertEquals(deck.velocity.scale(0.25), contact.weightedVelocity(center).scale(1.0 / contact.impulseNs))
        assertEquals(0.25, contact.deckImpulseNs / contact.impulseNs)
        contact.take(pending)
        assertNull(contact.normal())
        assertNull(contact.origin)
        assertEquals(0.0, contact.deckImpulseNs)
        assertEquals(Vec3.ZERO, contact.weightedVelocity(center))
        assertEquals(Vec3.ZERO, contact.omegaSum)
    }

    @Test fun supportGripDoesNotChangeTerrainOrWeakenHighGripTyres() {
        assertEquals(false, DeckMotion.isSupport(0f))
        assertEquals(false, DeckMotion.isSupport(-1f))
        assertEquals(true, DeckMotion.isSupport(0.9f))
        assertEquals(3.5f, DeckMotion.supportFriction(0.15f * 0.7f))
        assertEquals(4f, DeckMotion.supportFriction(4f))
    }

    @Test fun turningCarrierChangesDriveReferenceAndParkingBrakeOnlyWhileSupported() {
        val support = VehicleDeckSupport()
        val axle = center.add(4.0, 0.0, 2.0)
        support.add(3.0, null)
        support.add(1.0, deck)
        support.finishStep()
        assertEquals(Vec3(8.5, 0.5, 2.0).scale(0.25), support.velocityAt(axle))
        assertEquals(2.1125, support.parkingGrip, 1e-9)
        support.add(4.0, deck)
        support.finishStep()
        assertEquals(Vec3(8.5, 0.5, 2.0), support.velocityAt(axle))
        assertEquals(3.5, support.parkingGrip)
        support.finishStep()
        assertEquals(Vec3.ZERO, support.velocityAt(axle))
        assertEquals(1.65, support.parkingGrip)
    }
}
