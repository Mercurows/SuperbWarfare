package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.AABB
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class JumpPadContactTest {
    private val pad = AABB(0.0, 0.0, 0.0, 1.0, 0.25, 1.0)

    @Test fun edgeContactAppliesImpulseAwayFromCenter() {
        val body = OBB(Vector3d(2.8, 0.7, 0.5), Vector3d(2.0, 0.5, 0.4), Quaterniond(), OBB.Part.BODY)
        val point = requireNotNull(jumpPadContact(body, pad))
        assertEquals(0.8, point.x, 1e-6)
        assertEquals(0.2, point.y, 1e-6)
        assertEquals(0.5, point.z, 1e-6)
        assertNull(jumpPadContact(body, pad.move(0.0, -0.1, 0.0)))
    }

    @Test fun rotatedBodyMissesPadInsideBroadBounds() {
        val body = OBB(Vector3d(1.5, 0.2, 1.5), Vector3d(3.0, 0.2, 0.1),
            Quaterniond().rotateY(Math.PI / 4), OBB.Part.BODY)
        assertTrue(OBB.getWorldAABB(body).intersects(pad))
        assertNull(jumpPadContact(body, pad))
        assertNotNull(jumpPadContact(body, pad.move(2.0, 0.0, 0.0)))
    }
}
