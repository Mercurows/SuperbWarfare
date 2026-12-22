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
    fun `policy admits civilian and all three armed pickups and rejects unmigrated vehicles`() {
        val admitted = listOf(
            "superbwarfare:sodayo_pick_up",
            "superbwarfare:sodayo_pick_up_hmg",
            "superbwarfare:sodayo_pick_up_rocket",
            "superbwarfare:sodayo_pick_up_tow",
        )
        assertEquals(admitted.toSet(), WheeledPhysicsPolicy.admittedIds())
        for (id in admitted) {
            assertTrue(WheeledPhysicsPolicy.admits(id), "预期应准入皮卡系列：$id")
            val profile = WheeledPhysicsPolicy.profileFor(id, 3f)
            assertNotNull(profile)
            assertEquals(3_000f, profile!!.massKg, 1e-3f)
            assertEquals(2.05f, profile.stepHeightM, 1e-4f)
        }
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:truck"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:lav_150"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:wheel_chair"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:bradley"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:m_1a_2"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:mk_42"))
        assertFalse(WheeledPhysicsPolicy.admits(null))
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

    @Test
    fun `armed pickup conserves mass across hull wheels and turret and shifts rear static load`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:sodayo_pick_up_rocket", 3f)!!
        val referenceRoot = Vector3d(0.0, 1.0 - 0.481, 0.563)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.05, 0.8), Vector3d(0.95, 0.55, 2.4), Quaterniond()),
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

        val unarmed = NativeWheeledPlan.build(profile, hullBoxes, stations, referenceRoot)!!
        val turretMassKg = profile.massKg * WheeledPhysicsPolicy.MOUNTED_TURRET_MASS_FRACTION
        val barrelMassKg = profile.massKg * WheeledPhysicsPolicy.MOUNTED_BARREL_MASS_FRACTION
        val turretPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.0, -1.3), Vector3d(0.35, 0.30, 0.35), Quaterniond())),
            turretMassKg,
        )!!
        val barrelPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.5, -1.5), Vector3d(0.35, 0.25, 0.55), Quaterniond())),
            barrelMassKg,
        )!!

        val armed = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes,
            wheelStations = stations,
            referenceRoot = referenceRoot,
            reservedExtraMassKg = turretMassKg + barrelMassKg,
            additionalMassPoints = listOf(
                turretPlan.massCenter to turretPlan.massKg,
                barrelPlan.massCenter to barrelPlan.massKg,
            ),
        )!!

        // 车体 + 4 轮 + 炮塔座 + 炮械严格守恒于 3000 kg
        val combinedMass = armed.totalMassKg + turretPlan.massKg + barrelPlan.massKg
        assertEquals(3_000f, combinedMass, 1e-2f)
        assertEquals(2_580f, armed.hull.massKg, 1e-2f)
        assertEquals(120f, turretPlan.massKg, 1e-2f)
        assertEquals(60f, barrelPlan.massKg, 1e-2f)

        // 后斗挂载炮塔后，后轴静载大于无炮塔基线，且四轮总静载仍等于整车重力
        val unarmedRearLoad = unarmed.wheels.filter { it.index == 1 }.sumOf { it.staticLoadN }
        val armedRearLoad = armed.wheels.filter { it.index == 1 }.sumOf { it.staticLoadN }
        assertTrue(armedRearLoad > unarmedRearLoad + 100.0, "后斗炮塔应增加后轴静载: $armedRearLoad vs $unarmedRearLoad")
        assertEquals(3_000.0 * 9.81, armed.wheels.sumOf { it.staticLoadN }, 1.0)

        val (yawNm, pitchNm) = WheeledPhysicsPolicy.resolveMountedTurretServoTorquesNm(
            turretMassKg = turretPlan.massKg,
            barrelMassKg = barrelPlan.massKg,
            turretReachM = 0.8,
            barrelReachM = 1.0,
        )
        val mount = NativeTurretMountPlan.fromResolvedParts(
            hull = armed.hull,
            turret = turretPlan,
            barrel = barrelPlan,
            yawPivot = Vector3d(0.0, 1.85, -1.29),
            pitchPivot = Vector3d(0.0, 2.50, -1.49),
            yawRangeDeg = null,
            pitchRangeDeg = -10f to 60f,
            initialYawDeg = 0f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 6f,
            pitchTurnDegPerTick = 6f,
            yawMaxTorqueNm = yawNm,
            pitchMaxTorqueNm = pitchNm,
        )
        assertNotNull(mount)
        assertEquals(3, mount!!.bodyCount)
        assertEquals(2, mount.jointCount)
        assertEquals(armed.hull.massCenter, mount.hull.massCenter)
        assertTrue(yawNm in 3_000f..10_000f && pitchNm in 4_000f..12_000f)
    }

    @Test
    fun `resolveObbBox falls back from missing obb_wheel bone to modeled wheel bone`() {
        val info = com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo().apply {
            part = com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_LEFT
            bone = "obb_wheelL0Turn"
        }
        val wheelCube = com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton.BindCube(
            center = Vector3d(0.87, 0.505, 2.85),
            halfExtents = Vector3d(0.16, 0.505, 0.505),
            rotation = Quaterniond(),
        )
        val resolved = GroundVehicleLayouts.resolveObbBox(info) { boneName ->
            if (boneName == "wheelL0Turn") listOf(wheelCube) else null
        }
        assertNotNull(resolved)
        val (center, half) = resolved!!
        assertEquals(0.87, center.x, 1e-6)
        assertEquals(0.505, center.y, 1e-6)
        assertEquals(2.85, center.z, 1e-6)
        assertEquals(0.505, half.y, 1e-6)
    }

    @Test
    fun `equalizeSymmetricAxleRadii trims single-wheel bind rotation inflation`() {
        val stations = listOf(
            WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(0.87, 0.50, 2.85), 0.519, 0.16, 0.519, contactRadius = 0.519),
            WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-0.87, 0.50, 2.85), 0.504, 0.16, 0.504, contactRadius = 0.504),
            WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.00, 0.50, -1.27), 0.504, 0.16, 0.504, contactRadius = 0.504),
            WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.00, 0.50, -1.27), 0.504, 0.16, 0.504, contactRadius = 0.504),
        )
        val equalized = GroundVehicleLayouts.equalizeSymmetricAxleRadii(stations)
        assertTrue(equalized.all { kotlin.math.abs(it.contactRadius - 0.504) < 1e-6 })
    }

    @Test
    fun `unmannedLock false computes passive joint damping and balances barrel at pitch pivot`() {
        val hull = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 0.9, 0.0), Vector3d(1.0, 0.5, 2.4), Quaterniond())),
            2_580f,
        )!!
        val turret = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.426, -1.198), Vector3d(0.28, 0.10, 0.28), Quaterniond())),
            120f,
        )!!
        val barrel = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.604, -1.205), Vector3d(0.18, 0.14, 0.80), Quaterniond())),
            60f,
        )!!
        val pivot = Vector3d(0.0, 2.426, -1.198)

        val locked = NativeTurretMountPlan.fromResolvedParts(
            hull = hull,
            turret = turret,
            barrel = barrel,
            yawPivot = pivot,
            pitchPivot = pivot,
            yawRangeDeg = null,
            pitchRangeDeg = -85f to 45f,
            initialYawDeg = 0f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 12f,
            pitchTurnDegPerTick = 12f,
            yawMaxTorqueNm = 5_400f,
            pitchMaxTorqueNm = 7_200f,
            unmannedLock = true,
        )!!
        assertTrue(locked.unmannedLock)
        assertEquals(0f, locked.freeYawDampingNmsPerRad, 1e-6f)
        assertEquals(0f, locked.freePitchDampingNmsPerRad, 1e-6f)
        assertEquals(barrel.massCenter, locked.barrel.massCenter)

        val free = NativeTurretMountPlan.fromResolvedParts(
            hull = hull,
            turret = turret,
            barrel = barrel,
            yawPivot = pivot,
            pitchPivot = pivot,
            yawRangeDeg = null,
            pitchRangeDeg = -85f to 45f,
            initialYawDeg = 0f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 12f,
            pitchTurnDegPerTick = 12f,
            yawMaxTorqueNm = 5_400f,
            pitchMaxTorqueNm = 7_200f,
            unmannedLock = false,
        )!!
        assertFalse(free.unmannedLock)
        assertTrue(free.freeYawDampingNmsPerRad > 1f, "自由偏航阻尼应为正值: ${free.freeYawDampingNmsPerRad}")
        assertTrue(free.freePitchDampingNmsPerRad > 1f, "自由俯仰阻尼应为正值: ${free.freePitchDampingNmsPerRad}")
        assertEquals(pivot, free.barrel.massCenter)
        assertEquals(barrel.boxes, free.barrel.boxes)
    }
}
