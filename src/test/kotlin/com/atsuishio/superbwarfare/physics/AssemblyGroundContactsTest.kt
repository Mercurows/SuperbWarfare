package com.atsuishio.superbwarfare.physics

import com.jme3.math.Vector3f
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AssemblyGroundContactsTest {
    private val contacts = AssemblyGroundContacts(4)
    private fun step(sleeping: Int = -1, disabled: Int = -1, deck: Int = -1) =
        contacts.finishStep({ it != sleeping }, { it != disabled }, { it == deck })

    @Test
    fun anySingleBodyCanSupportTheAssembly() {
        for (i in 0..3) {
            contacts.observe(i, Vector3f.UNIT_Y, 0f)
            contacts.observe(i, Vector3f.UNIT_X, -0.01f)
            assertTrue(step())
            assertFalse(step())
        }
        assertTrue(step(deck = 3))
        assertFalse(step())
    }

    @Test
    fun wallsCeilingsSeparationAndSleepAloneDoNotCount() {
        contacts.observe(0, Vector3f.UNIT_X, -0.01f)
        contacts.observe(1, Vector3f(0f, -1f, 0f), 0f)
        contacts.observe(2, Vector3f.UNIT_Y, 0.5f)
        assertFalse(step(sleeping = 3))
    }

    @Test
    fun sleepPreservesContactUntilWakeOrGearRetraction() {
        contacts.observe(2, Vector3f.UNIT_Y, 0f)
        assertTrue(step())
        assertTrue(step(sleeping = 2))
        assertFalse(step(sleeping = 2, disabled = 2))
        assertFalse(step(sleeping = 2))
    }
}
