package com.atsuishio.superbwarfare.physics.wheeled

import com.atsuishio.superbwarfare.block.property.BlockPart
import com.atsuishio.superbwarfare.physics.ground.jumpSpeed
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.Vec3

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WheelChairJumpTest {
    @Test fun tablePivotsBothWaysOnlyAtLowSpeedWithoutThrottle() {
        for (dir in listOf(-1.0, 1.0)) {
            val full = WheelChairControl.tablePivotRate(dir, 0.0, 0.0)
            assertEquals(dir * Math.PI / 2, full, 1e-8)
            assertEquals(full / 2, WheelChairControl.tablePivotRate(dir, 0.0, .625), 1e-8)
            assertEquals(0.0, WheelChairControl.tablePivotRate(dir, 0.0, 1.0), 1e-8)
            assertEquals(0.0, WheelChairControl.tablePivotRate(dir, dir, 0.0), 1e-8)
        }
    }

    @Test fun airControlIsViewRelativeAndIndependentOfStepSize() {
        for (steps in listOf(20, 100, 200)) {
            val dt = 1.0 / steps
            var v = Vec3.ZERO
            repeat(steps) {
                v = v.add(WheelChairControl.airCorrection(90.0, 1, 1, v.x, v.z, dt))
            }
            assertEquals(4.5, v.horizontalDistance(), 1e-8)
            assertEquals(-v.x, v.z, 1e-8)
            assertTrue(v.z > 0.0)
            assertEquals(0.0, v.y)
        }
    }

    @Test fun airSteeringPreservesLaunchSpeedAndAllowsBraking() {
        val launch = Vec3(0.0, 5.0, 11.2)
        fun steer(forward: Int, left: Int) = launch.add(
            WheelChairControl.airCorrection(0.0, forward, left, launch.x, launch.z, .05))
        assertEquals(launch, steer(0, 0))
        assertEquals(launch.z, steer(1, 0).z, 1e-8)
        assertTrue(steer(-1, 0).z < launch.z)
        val side = steer(0, -1)
        assertTrue(side.x < 0)
        assertEquals(launch.z, side.horizontalDistance(), 1e-8)
        assertEquals(launch.y, side.y)
    }

    @Test fun tableRestoresTheSameEightBlocksAfterSettlingBelowFloor() {
        for (facing in listOf(Direction.WEST, Direction.NORTH, Direction.EAST, Direction.SOUTH)) {
            val origin = BlockPos(-15, -60, 17)
            val center = origin.offset(BlockPart.tableCenterOffset(facing))
            val feet = Vec3(center.x + .01, center.y - .003, center.z - .02)
            assertEquals(origin, BlockPart.tableOrigin(feet, facing))
            val blocks = BlockPart.entries.map { it.relative(origin, facing) }.toSet()
            assertEquals(8, blocks.size)
            assertTrue(blocks.all { it.x in center.x - 1..center.x && it.z in center.z - 1..center.z })
        }
    }

    @Test fun jumpHeightAndHorizontalSpeedAreIndependent() {
        val speed = Json.parseToJsonElement("""{"JumpHeight":5.0}""").jsonObject.jumpSpeed(10.0)
        assertEquals(10.0, speed, 1e-8)
        for (forward in -1..1) for (left in -1..1) {
            val jump = WheelChairControl.launch(speed, 8.0, 90.0, forward, left)
            assertEquals(if (forward == 0 && left == 0) 0.0 else 8.0, jump.horizontalDistance(), 1e-8)
            assertEquals(speed, jump.y)
            if (forward != 0) assertTrue(jump.x * forward < 0)
            if (left != 0) assertTrue(jump.z * left > 0)
        }
    }

    @Test fun airbornePitchStopsAtFortyFiveDegrees() {
        val chair = WheelChairControl()
        for (sign in listOf(-1.0, 1.0)) {
            val a = Math.toRadians(45.0 * sign)
            val torque = chair.balanceTorque(null, Vec3(1.0, 0.0, 0.0), kotlin.math.cos(a),
                Vec3(0.0, -kotlin.math.sin(a), kotlin.math.cos(a)), Vec3.ZERO, 1.0, 1.0, 90.0 * sign)
            assertEquals(0f, torque.x, 1e-5f)
        }
    }

    @Test fun landingRearmsRepeatedJumpsAfterGroundedServerTicks() {
        val chair = WheelChairControl()
        chair.afterSolve(true)
        repeat(3) {
            assertTrue(chair.requestJump(12.0))
            assertFalse(chair.requestJump(12.0))
            assertEquals(3, chair.tickJumpCooldown(3))
            assertEquals(12.0, chair.takeJump()!!.y)
            assertEquals(null, chair.takeJump())
            chair.afterSolve(false)
            assertFalse(chair.requestJump(12.0))
            assertEquals(3, chair.tickJumpCooldown(3))
            var remaining = 3
            repeat(3) {
                repeat(6) { chair.afterSolve(true) }
                remaining = chair.tickJumpCooldown(remaining)
            }
            assertEquals(0, remaining)
            assertEquals(0, chair.tickJumpCooldown(remaining))
        }
    }
}
