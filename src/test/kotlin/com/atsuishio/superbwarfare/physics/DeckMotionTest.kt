package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeckMotionTest {
    private val center = Vec3(6500.0, 60.0, -8200.0)
    private val up = Vec3(0.0, 1.0, 0.0)
    private val deck = DeckMotion().set(center, Vec3(8.0, 0.5, 3.0), up.scale(0.25))

    private fun Vec3.dp() = Vec3d(x, y, z)
    private fun Vec3d.mc() = Vec3(x, y, z)

    @Test fun movingPlatformAcceptanceVectors() {
        val forward = Vec3(0.0, 0.0, 1.0)
        val translating = DeckMotion().set(center, forward.scale(20.0), Vec3.ZERO)
        val rotating = DeckMotion().set(center, Vec3.ZERO, up)
        val contacts = ContactSum()
        contacts.add(1.0, translating)
        assertEquals(5.0, forward.scale(25.0).subtract(contacts.velocityAt(center.dp()).mc()).dot(forward))
        contacts.clear()
        contacts.add(1.0, rotating)
        assertEquals(Vec3(0.0, 0.0, -10.0), contacts.velocityAt(center.add(10.0, 0.0, 0.0).dp()).mc())
        contacts.clear()
        contacts.add(3.0, null)
        contacts.add(1.0, translating.set(center, forward.scale(10.0), Vec3.ZERO))
        assertEquals(2.5, contacts.velocityAt(center.dp()).mc().dot(forward))
    }

    @Test fun independentDeckPivotsAndStaticGroundShareLoadAtTheWheel() {
        val other = DeckMotion().set(center.add(0.0, 3.0, -5.0), Vec3(-2.0, 1.0, 6.0), Vec3(-0.125, 0.5, 0.25))
        val axle = center.add(5.0, 2.0, 3.0).dp()
        val contacts = ContactSum()
        contacts.add(3.0, null)
        contacts.add(1.0, deck)
        contacts.add(4.0, other)
        val expected = deck.velocityAt(axle, Vec3d()).mc()
            .add(other.velocityAt(axle, Vec3d()).mc().scale(4.0)).scale(1.0 / 8.0)
        assertEquals(expected, contacts.velocityAt(axle).mc())
        val omega = deck.omega.mc().add(other.omega.mc().scale(4.0)).scale(1.0 / 8.0)
        assertEquals(0.0, contacts.subtractAngular(omega.dp()).mc().lengthSqr(), 1e-12)
    }

    @Test fun parkedAxlesFollowYawAndDrivingAddsRelativeSpeed() {
        val contact = ContactSum()
        for (z in listOf(-2.0, 2.0)) {
            val axle = center.add(4.0, 1.0, z)
            contact.clear()
            contact.add(42.0, deck)
            val surface = contact.velocityAt(axle.dp()).mc()
            assertEquals(Vec3(8.0 + z * 0.25, 0.5, 2.0), surface)
            val driving = Vec3(8.0 + z * 0.25, 0.5, 7.0)
            assertEquals(Vec3(0.0, 0.0, 5.0), driving.subtract(surface))
            assertEquals(deck.velocity, contact.velocityAt(center.dp()))
        }
    }

    @Test fun rampContactBlendsByLoadAndClearsOnSeparation() {
        val contact = ContactSum()
        contact.add(3.0, null)
        contact.add(1.0, deck)
        assertEquals(deck.velocity.mc().scale(0.25), contact.velocityAt(center.dp()).mc())
        assertEquals(0.25, contact.deckImpulseNs / contact.impulseNs)
        assertEquals(1.65, contact.parkingGrip)
        contact.clear()
        assertEquals(0.0, contact.impulseNs)
        assertEquals(0.0, contact.deckImpulseNs)
        assertEquals(Vec3.ZERO, contact.velocityAt(center.dp()).mc())
        assertEquals(Vec3.ZERO, contact.subtractAngular(Vec3d()).mc())
    }

    @Test fun supportGripDoesNotChangeTerrainOrWeakenHighGripTyres() {
        assertEquals(false, DeckMotion.isSupport(0f))
        assertEquals(false, DeckMotion.isSupport(-1f))
        assertEquals(true, DeckMotion.isSupport(0.9f))
        assertEquals(3.5f, DeckMotion.supportFriction(0.15f * 0.7f))
        assertEquals(4f, DeckMotion.supportFriction(4f))
    }
}
