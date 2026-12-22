package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.GroundDriveKind
import com.atsuishio.superbwarfare.physics.ground.GroundTransmissionConfig
import com.atsuishio.superbwarfare.physics.ground.WheelDrive
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WheeledPhysicsSpecTest {
    @Test
    fun `policy admits only sodayo_pick_up and rejects unmigrated vehicles`() {
        assertTrue(WheeledPhysicsPolicy.admits("superbwarfare:sodayo_pick_up"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:truck"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:wheel_chair"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:m_1a_2"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:mk_42"))
        assertFalse(WheeledPhysicsPolicy.admits(null))

        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:sodayo_pick_up", 3f)
        assertNotNull(profile)
        assertEquals(3_000f, profile!!.massKg, 1e-3f)
        assertNull(WheeledPhysicsPolicy.profileFor("superbwarfare:truck", 5f))
    }

    @Test
    fun `sodayo_pick_up wheeled plan conserves mass and maps front steer rear drive`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:sodayo_pick_up", 3f)!!
        // 模拟 sodayo_pick_up 车体与四轮几何（载具根坐标系，脚底 y=0）
        val referenceRoot = Vector3d(0.0, 1.0 - 0.481, 0.563)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.05, 0.8), Vector3d(0.95, 0.55, 2.4), Quaterniond()),
            NativeHullBox(Vector3d(0.0, 1.65, 1.2), Vector3d(0.85, 0.35, 0.9), Quaterniond()),
        )
        fun station(index: Int, side: WheelSide, rootPos: Vec3, steerable: Boolean, driven: Boolean?): WheelStationSpec =
            WheelStationSpec(
                index = index,
                side = side,
                role = WheelRole.SUPPORT,
                center = rootPos.subtract(referenceRoot.x, referenceRoot.y, referenceRoot.z),
                radius = 0.505,
                halfWidth = 0.161,
                halfLength = 0.505,
                steerable = steerable,
                contactRadius = 0.505,
                driven = driven,
            )

        val stations = listOf(
            station(0, WheelSide.LEFT, Vec3(0.87, 0.505, 2.85), steerable = true, driven = false),
            station(0, WheelSide.RIGHT, Vec3(-0.87, 0.505, 2.85), steerable = true, driven = false),
            station(1, WheelSide.LEFT, Vec3(1.00, 0.505, -1.27), steerable = false, driven = null),
            station(1, WheelSide.RIGHT, Vec3(-1.00, 0.505, -1.27), steerable = false, driven = null),
        )
        val txConfig = GroundTransmissionConfig(
            driveKind = GroundDriveKind.WHEELED,
            enginePowerKw = 280.0,
            idleRpm = 750.0,
            peakTorqueRpm = 2400.0,
            redlineRpm = 5400.0,
            forwardGears = listOf(4.2, 2.65, 1.8, 1.3, 1.0, 0.78),
            reverseGears = listOf(2.8, 1.15),
            efficiency = 0.9,
            torqueConverterRatio = 1.55,
            maxForwardSpeedMps = 33.0,
            maxReverseSpeedMps = 22.0,
            dragAreaM2 = 1.15,
            rollingResistance = 0.012,
            maxBrakeDecelMps2 = 10.5,
            steeringResponseSeconds = 0.14,
            lowSpeedAgilityBoost = 1.32,
        )

        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes,
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(
                wheelDrive = WheelDrive.All,
                transmission = txConfig,
            ),
        )
        assertNotNull(plan)
        plan!!

        assertEquals(5, plan.bodyCount)
        assertEquals(4, plan.jointCount)
        assertEquals(3_000f, plan.totalMassKg, 1e-2f)
        assertEquals(2_760f, plan.hull.massKg, 1e-2f)
        assertTrue(plan.wheels.all { kotlin.math.abs(it.massKg - 60f) < 1e-2f })
        assertEquals(0.7f, plan.hullFriction, 1e-4f)
        assertEquals(1.18f, plan.wheelFriction, 1e-4f)
        assertEquals(0.65f, plan.maxSteerRad, 1e-4f)

        // 低质心配置生效
        assertEquals(0.519, plan.hull.massCenter.y, 1e-3)
        assertEquals(0.563, plan.hull.massCenter.z, 1e-3)

        // 前轮转向非驱动，后轮驱动不转向
        val front = plan.wheels.filter { it.index == 0 }
        val rear = plan.wheels.filter { it.index == 1 }
        assertEquals(2, front.size)
        assertEquals(2, rear.size)
        assertTrue(front.all { it.steerable && !it.driven })
        assertTrue(rear.all { !it.steerable && it.driven })

        // 四轮静载守恒于整车重力
        val totalStaticLoad = plan.wheels.sumOf { it.staticLoadN }
        assertEquals(3_000.0 * 9.81, totalStaticLoad, 1.0)
        assertTrue(plan.wheels.all { it.suspension.stiffnessNPerM > 10_000.0 && it.suspension.restPositionM < 0.0 })

        // 变速箱解析匹配皮卡 6 前进 2 倒挡
        assertEquals(6, plan.transmissionSpec.forwardGears.size)
        assertEquals(2, plan.transmissionSpec.reverseGears.size)
        assertEquals(33.0, plan.transmissionSpec.maxForwardSpeedMps, 1e-6)
    }
}
