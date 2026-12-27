package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleDeckSpace.Obstacle
import com.atsuishio.superbwarfare.tools.OBB
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.tan

class VehicleDeckSpaceTest {
    private val body = Vector3d(0.3, 0.9, 0.3)
    private val start = Vector3d(0.0, 0.9, 0.0)
    private val floor = part(0.0, -0.5, 10.0, 0.5)

    @Test fun highestWalkableContactKeepsItsOriginalBoxIndex() {
        val hull = floor.copy(index = 2)
        val turret = part(0.0, -0.49, 1.0, 0.5).copy(index = 7)
        for (boxes in listOf(listOf(hull, turret), listOf(turret, hull))) {
            assertEquals(7, VehicleDeckSpace.supportingObstacle(start, body, boxes, 0.025)?.index)
            assertEquals(2, VehicleDeckSpace.supportingObstacle(Vector3d(2.0, 0.9, 0.0), body, boxes, 0.025)?.index)
        }
    }

    @Test fun riderFollowsOnlyTheRecordedTurretCube() {
        val hull = OBB(Vector3d(), Vector3d(2.0), Quaterniond(), OBB.Part.BODY)
        val turret = OBB(Vector3d(3.0, 1.0, 0.0), Vector3d(1.0), Quaterniond(), OBB.Part.BODY)
        val boxes = listOf(hull, turret)
        val contact = VehicleDeckCarry.Contact(1, turret)
        hull.rotation.rotateY(0.75)
        assertEquals(contact.pose, contact.current(boxes))
        turret.center.add(1.0, 0.5, 0.0)
        turret.rotation.rotateY(Math.PI / 2)
        val delta = VehicleDeckCarry.relativePose(contact.pose, contact.current(boxes)!!)
        checkMove(delta.transformPosition(Vector3d(3.5, 2.0, 0.0)), 4.0, 2.5, -0.5)
        assertEquals(-90f, VehicleDeckCarry.yawChange(delta), 1e-5f)
        assertEquals(null, contact.current(listOf(turret, hull)))
        turret.extents.zero()
        assertEquals(null, contact.current(boxes))
    }

    private fun part(x: Double, y: Double, w: Double, h: Double) =
        Obstacle(Vector3d(x, y, 0.0), Vector3d(w, h, 10.0), Quaterniond())

    private fun walk(vararg obstacles: Obstacle) = VehicleDeckSpace.move(
        start, body, Vector3d(1.0, -0.08, 0.2), listOf(floor, *obstacles), 0.6, true
    )

    private fun checkMove(actual: Vector3d, x: Double, y: Double, z: Double) {
        assertEquals(x, actual.x, 1e-7)
        assertEquals(y, actual.y, 1e-7)
        assertEquals(z, actual.z, 1e-7)
    }

    @Test fun truckSideRailRemainsSolidAfterSmallPoseChanges() {
        // Truck bed and rail extents from the vehicle data. The upright player's footprint
        // can overlap the rail slightly after a tick of suspension or yaw movement.
        for (yaw in listOf(0.0, 0.43, -1.37)) for (side in listOf(-1.0, 1.0)) {
            val q = Quaterniond().rotateY(yaw)
            val bed = Obstacle(q.transform(Vector3d(0.0, 1.1875, 0.8438)), Vector3d(1.25, 0.6875, 4.2188), q)
            val rail = Obstacle(q.transform(Vector3d(side * 1.1563, 2.375, -0.6563)), Vector3d(0.15625, 0.5, 2.7188), q)
            val obstacles = listOf(bed, rail)
            val normal = q.transform(Vector3d(side, 0.0, 0.0))
            val limit = 1.1563 - 0.15625 - 0.3 * (abs(normal.x) + abs(normal.z))
            val pos = Vector3d(normal).mul(limit).add(0.0, 1.875 + body.y, 0.0)
            repeat(12) {
                pos.fma(0.00001, normal)
                val walk = q.transform(Vector3d(side * 0.23, -0.08, 0.1))
                pos.add(VehicleDeckSpace.move(pos, body, walk, obstacles, 0.6, true))
                assertEquals(limit, pos.dot(normal), 1e-7)
                assertEquals(1.875 + body.y, pos.y, 1e-7)
                assertEquals((it + 1) * 0.1, pos.dot(q.transform(Vector3d(0.0, 0.0, 1.0))), 1e-7)
            }
            val back = Vector3d(normal).mul(-0.2)
            checkMove(VehicleDeckSpace.move(pos, body, back, obstacles, 0.6, true), back.x, 0.0, back.z)
        }
    }

    @Test fun turningTruckKeepsWideMobInsideBothRailsAtTheRearCorner() {
        val half = Vector3d(0.45, 0.7, 0.45)
        for (side in listOf(-1.0, 1.0)) {
            val yaw = Quaterniond().rotateY(0.24)
            fun part(x: Double, y: Double, z: Double, w: Double, h: Double, d: Double) =
                Obstacle(yaw.transform(Vector3d(x, y, z)), Vector3d(w, h, d), yaw)
            val parts = listOf(part(0.0, 1.1875, 0.8438, 1.25, 0.6875, 4.2188),
                part(side * 1.1563, 2.375, -0.6563, 0.15625, 0.5, 2.7188),
                part(0.0, 2.5, -3.53125, 1.25, 0.625, 0.15625))
            val center = yaw.transform(Vector3d(side * (1.00005 - half.x), 1.875 + half.y, -3.375 + half.z))
            // At the old local point the wider projection now overlaps BOTH walls by > 0.025.
            val correction = VehicleDeckSpace.carryOffset(center, half, parts, 0.2)!!
            val local = yaw.transformInverse(Vector3d(center).add(correction))
            val width = half.x * (kotlin.math.sin(0.24) + kotlin.math.cos(0.24))
            assertEquals(1.00005 - width, side * local.x, 1e-7)
            assertEquals(-3.375 + width, local.z, 1e-7)
            assertEquals(1.875 + half.y, local.y, 1e-7)
        }
    }

    @Test fun blockedRecoveryStillAllowsEscapeAndSliding() {
        val rail = part(0.44, 0.5, 0.15, 0.5)
        val opposite = part(-0.45, 0.5, 0.15, 0.5)
        checkMove(walk(rail, opposite), 0.0, 0.0, 0.2)
        // Beyond the small correction budget: no forced ejection or deeper movement.
        val embedded = part(0.4, 0.5, 0.15, 0.5)
        checkMove(walk(embedded), 0.0, 0.0, 0.2)
        checkMove(VehicleDeckSpace.move(start, body, Vector3d(-0.2, -0.08, 0.0),
            listOf(floor, embedded), 0.6, true), -0.2, 0.0, 0.0)
    }

    @Test fun fullHeightAndSteps() {
        val curb = part(2.0, 0.25, 1.0, 0.25)
        checkMove(walk(), 1.0, 0.0, 0.2)
        checkMove(walk(curb), 1.0, 0.5, 0.2)
        checkMove(walk(part(2.0, 0.31, 1.0, 0.31)), 0.7, 0.0, 0.2)
        checkMove(walk(curb, part(2.0, 2.3, 1.0, 0.2)), 0.7, 0.0, 0.2)
        // A standing player cannot enter this 1.6 gap. A player already sneaking can.
        val roof = part(2.0, 1.8, 1.0, 0.2)
        checkMove(walk(roof), 0.7, 0.0, 0.2)
        checkMove(VehicleDeckSpace.move(Vector3d(0.0, 0.75, 0.0), Vector3d(0.3, 0.75, 0.3),
            Vector3d(1.0, -0.08, 0.2), listOf(floor, roof), 0.6, true), 1.0, 0.0, 0.2)
    }

    @Test fun slopesKeepHorizontalSpeed() {
        for (pitch in listOf(-45.0, -15.0, 15.0, 45.0)) for (yaw in listOf(0.0, 0.45, 1.8, 2.75)) {
            val angle = Math.toRadians(pitch)
            val q = Quaterniond().rotateY(yaw).rotateZ(angle)
            val normal = q.transform(Vector3d(0.0, 1.0, 0.0))
            val slope = Obstacle(Vector3d(), Vector3d(20.0, 0.2, 8.0), q)
            val y = (0.2 + 0.3 * (abs(normal.x) + abs(normal.z))) / normal.y
            val pos = Vector3d(start).add(0.0, y, 0.0)
            val delta = Quaterniond().rotateY(yaw).transform(Vector3d(0.32, -0.08, 0.15))
            repeat(20) {
                val move = VehicleDeckSpace.move(pos, body, delta, listOf(slope), 0.6, true)
                checkMove(move, delta.x, 0.32 * tan(angle), delta.z)
                pos.add(move)
                assertTrue(VehicleDeckSpace.supported(pos, body, listOf(slope), 0.001))
            }
        }
    }

    @Test fun gravitySlidesOnlyAbove45DegreesAndReleasesCarry() {
        for (pitch in listOf(-75.0, -46.0, -45.0, 44.99, 45.0, 45.01, 50.0, 60.0, 80.0)) {
            for (yaw in listOf(0.0, 0.45, 1.8)) {
                val q = Quaterniond().rotateY(yaw).rotateZ(Math.toRadians(pitch))
                val n = q.transform(Vector3d(0.0, 1.0, 0.0))
                val slope = listOf(Obstacle(Vector3d(), Vector3d(40.0, 0.2, 8.0), q))
                val pos = Vector3d(start).add(0.0, (0.2 + body.x * (abs(n.x) + abs(n.z))) / n.y, 0.0)
                val stable = abs(pitch) <= 45.0
                assertEquals(stable, VehicleDeckSpace.supported(pos, body, slope, 0.025))
                assertEquals(stable, VehicleDeckSpace.carryOffset(pos, body, slope, 0.025) != null)
                val gravity = Vector3d(0.0, -0.08, 0.0)
                val expected = if (stable) Vector3d() else Vector3d(gravity).fma(-gravity.dot(n), n)
                repeat(20) {
                    val move = VehicleDeckSpace.move(pos, body, gravity, slope, 0.6, it != 0)
                    checkMove(move, expected.x, expected.y, expected.z)
                    pos.add(move)
                }
            }
        }
    }

    @Test fun steepSlideStopsOnLandingAndCannotBeWalkedUphill() {
        val q = Quaterniond().rotateZ(Math.toRadians(60.0))
        val slope = Obstacle(Vector3d(), Vector3d(10.0, 0.2, 5.0), q)
        val parts = listOf(slope, floor)
        val pos = Vector3d(start).add(0.0, 0.4 + body.x * tan(Math.toRadians(60.0)), 0.0)
        val uphill = VehicleDeckSpace.move(pos, body, Vector3d(0.2, -0.08, 0.0), parts, 0.6, true)
        assertTrue(uphill.x < 0 && uphill.y < 0)
        val gravity = Vector3d(0.0, -0.08, 0.0)
        repeat(30) { pos.add(VehicleDeckSpace.move(pos, body, gravity, parts, 0.6, true)) }
        assertEquals(body.y, pos.y, 1e-7)
        checkMove(VehicleDeckSpace.move(pos, body, gravity, parts, 0.6, true), 0.0, 0.0, 0.0)
    }

    @Test fun turningDeckPreservesWalkingAndWrapsYaw() {
        val before = Matrix4d().translation(120.0, 70.0, 50.0).rotateY(Math.toRadians(-179.0)).rotateX(0.15)
        val after = Matrix4d().translation(120.5, 70.1, 49.0).rotateY(Math.toRadians(179.0)).rotateX(0.15)
        val delta = VehicleDeckCarry.relativePose(before, after)
        // The point includes the passenger's own walk, not just their original standing position.
        val local = Vector3d(2.0 + 0.32, 1.0, -3.0)
        val world = before.transformPosition(Vector3d(local))
        assertEquals(0.0, delta.transformPosition(world).distance(after.transformPosition(local)), 1e-8)
        assertEquals(2.0f, VehicleDeckCarry.yawChange(delta), 1e-5f)
        assertEquals(-2.0f, VehicleDeckCarry.yawChange(VehicleDeckCarry.relativePose(after, before)), 1e-5f)
    }

    @Test fun edgeAndVerticalContact() {
        val deck = listOf(floor)
        assertTrue(VehicleDeckSpace.supported(Vector3d(10.29, 1.5, 0.0), body, deck, 0.6))
        assertFalse(VehicleDeckSpace.supported(Vector3d(10.3, 1.5, 0.0), body, deck, 0.6))
        assertFalse(VehicleDeckSpace.supported(Vector3d(0.0, 1.51, 0.0), body, deck, 0.6))
        assertEquals(0.02, VehicleDeckSpace.supportOffset(Vector3d(0.0, 0.88, 0.0), body, deck, 0.025)!!, 1e-7)
        checkMove(VehicleDeckSpace.move(start, body, Vector3d(0.3, 0.42, 0.0), deck, 0.6, true), 0.3, 0.42, 0.0)
        checkMove(VehicleDeckSpace.move(Vector3d(0.0, 8.0, 0.0), body, Vector3d(0.3, -12.0, 0.4),
            deck, 0.6, false), 0.3, -7.1, 0.4)
    }
}
