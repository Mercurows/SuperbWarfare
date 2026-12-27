package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.AABB
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VehicleObbSpaceTest {
    @Test fun interactiveAndBodyPartsOccupyTheSameRotatedSpace() {
        for (part in listOf(OBB.Part.BODY, OBB.Part.INTERACTIVE)) {
            val boxes = listOf(OBB(Vector3d(), Vector3d(1.0, .25, .2),
                Quaterniond().rotateY(Math.PI / 4), part))
            val inside = AABB(.4, .1, -.6, .6, 1.9, -.4)
            val outside = AABB(.4, .1, .4, .6, 1.9, .6)
            assertTrue(VehicleObbSpace.intersectsPoseBlocker(boxes, inside, VehicleObbSpace.POSE_CLEARANCE))
            assertFalse(VehicleObbSpace.intersectsPoseBlocker(boxes, outside))
            assertFalse(VehicleObbSpace.intersectsPoseBlocker(boxes, inside.move(0.0, .14, 0.0),
                VehicleObbSpace.POSE_CLEARANCE))
        }
    }
}
