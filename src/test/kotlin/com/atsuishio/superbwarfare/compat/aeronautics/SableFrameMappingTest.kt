package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.movingplatform.PlatformKey
import dev.ryanhcode.sable.companion.math.Pose3d
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SableFrameMappingTest {
    private val key = PlatformKey("test", 1, 1)

    @Test
    fun oneBlockMatchesCompanionAtDistantNegativePlot() {
        val pose = Pose3d()
        val center = Vec3(-12000000.5, 65.5, 9000000.5)
        pose.rotationPoint().set(center.x, center.y, center.z)
        pose.position().set(4.0, 8.0, -72.0)
        val points = listOf(center, center.add(2.0, 0.0, 0.0), center.add(0.0, 0.0, 3.0)) +
            (0..7).map { center.add((it and 1) - .5, ((it shr 1) and 1) - .5, (it shr 2) - .5) }
        repeat(5) { step ->
            when (step) {
                1 -> pose.position().add(2.0, 3.0, -4.0)
                2 -> pose.orientation().rotateY(Math.PI / 2)
                3 -> pose.orientation().rotateZ(.43)
                4 -> pose.rotationPoint().add(.1, -.2, .5)
            }
            val frame = pose.frame(key, step.toLong(), step * .05, false, Vec3.ZERO, Vec3.ZERO)!!
            for (point in points) {
                val world = pose.transformPosition(point)
                assertEquals(0.0, world.distanceTo(frame.world(point)), 1e-5)
                assertEquals(0.0, pose.transformPositionInverse(world).distanceTo(frame.local(world)), 1e-5)
            }
            if (step == 2) assertEquals(-90.0, pose.heading()!!, 1e-6)
        }
        pose.orientation().identity().rotateX(Math.PI / 2)
        assertNull(pose.heading())
        pose.scale().x = 2.0
        assertNull(pose.frame(key, 0, .0, false, Vec3.ZERO, Vec3.ZERO))
    }
}
