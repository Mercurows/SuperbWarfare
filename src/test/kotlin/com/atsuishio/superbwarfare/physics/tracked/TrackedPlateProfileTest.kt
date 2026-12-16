package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.*

class TrackedPlateProfileTest {
    @Test fun bothSidesOfAnAngledJoinHaveTheSameThicknessEdges() {
        val thickness = .05
        for (bend in listOf(-.65, -.2, 0.0, .35, .65)) {
            val a = Vec3(0.0, 0.0, 1.0)
            val b = Vec3(0.0, sin(bend), cos(bend))
            val sa = TrackedPlateProfile.shear(a, b)
            val sb = TrackedPlateProfile.shear(b, a)
            for (side in listOf(-1, 1)) {
                val pa = a.scale(sa * thickness * side).add(0.0, side * thickness, 0.0)
                val normalB = Vec3(0.0, b.z, -b.y)
                val pb = b.scale(sb * thickness * side).add(normalB.scale(side * thickness))
                assertTrue(pa.distanceTo(pb) < 1e-10, "both plate faces meet without crossing or a wedge gap")
            }
        }
    }

    @Test fun distancesUseTheClippedProfileRatherThanItsBoundingBox() {
        val v = TrackedPlateProfile.vertices(.4, .05, .7, .3, -.2)
        assertEquals(.5, TrackedPlateProfile.distance(Vec3(0.0, .55, 0.0), v), 1e-9)
        assertEquals(0.0, TrackedPlateProfile.distance(Vec3.ZERO, v), 1e-9)
        assertTrue(TrackedPlateProfile.distance(Vec3(0.0, .05, .35), v) > 0.0)
    }
}
