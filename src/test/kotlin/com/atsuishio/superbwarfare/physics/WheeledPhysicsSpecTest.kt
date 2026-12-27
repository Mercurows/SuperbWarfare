package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.ground.GroundDriveConfig
import com.atsuishio.superbwarfare.physics.ground.WheelDrive
import com.atsuishio.superbwarfare.physics.ground.canJump
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WheeledPhysicsSpecTest {
    private fun engineInfo(id: String): JsonObject {
        val text = checkNotNull(javaClass.getResource("/data/superbwarfare/sbw/vehicles/$id.json")).readText()
        val vehicle = Json.parseToJsonElement(text).jsonObject
        assertFalse("Transmission" in vehicle.getValue("Physics").jsonObject)
        return vehicle.getValue("EngineInfo").jsonObject
    }

    @Test
    fun `drive derives reverse and water acceleration without tying flotation to propulsion`() {
        fun resolve(text: String) = GroundDriveConfig.resolve(Json.parseToJsonElement(text).jsonObject, 850.0, 7.5, false)
        val floating = resolve("""{"MaxForwardSpeed":18,"Buoyancy":1.7,"WadingDepth":-1}""")
        assertEquals(9.0, floating.maxReverseSpeedMps)
        assertEquals(1.7, floating.buoyancy)
        assertEquals(-1.0, floating.wadingDepth)
        assertEquals(0.0, floating.maxWaterSpeed)
        assertEquals(0.0, floating.waterAcceleration)
        val swimming = resolve("""{"Acceleration":4,"MaxWaterSpeed":3,"Buoyancy":2.1}""")
        assertEquals(1.2, swimming.waterAcceleration, 1e-6)
        val custom = resolve("""{"MaxWaterSpeed":3,"WaterAcceleration":2,"Traction":1.2,"Buoyancy":0}""")
        assertEquals(2.0, custom.waterAcceleration)
        assertEquals(0.0, custom.buoyancy)
        assertEquals(1.2, custom.traction)
        assertEquals(7.5, custom.gravity)
        val invalid = resolve("""{"MaxForwardSpeed":{},"Acceleration":-1,"Buoyancy":"NaN","WadingDepth":-2}""")
        assertEquals(resolve("{}"), invalid)
    }

    @Test
    fun `LAVs use amphibious engine controls`() {
        for (id in listOf("lav_150", "lav_25", "lav_ad")) {
            val drive = GroundDriveConfig.resolve(engineInfo(id), 16_000.0, 9.81, false)
            assertTrue(drive.buoyancy > 1.0 && drive.waterAcceleration > 0.0)
            assertEquals(-1.0, drive.wadingDepth)
            assertEquals(if (id == "lav_150") 7.2 else 7.79, drive.maxWaterSpeed, 1e-6)
        }
    }

    @Test
    fun `policy admits all built-in wheeled vehicles and rejects unmigrated vehicles`() {
        val admitted = listOf(
            "superbwarfare:sodayo_pick_up",
            "superbwarfare:sodayo_pick_up_hmg",
            "superbwarfare:sodayo_pick_up_rocket",
            "superbwarfare:sodayo_pick_up_tow",
            "superbwarfare:lav_150",
            "superbwarfare:lav_25",
            "superbwarfare:lav_ad",
            "superbwarfare:truck",
            "superbwarfare:fh_77bw",
            "superbwarfare:wheel_chair",
            "superbwarfare:vehicle_assembling_table",
        )
        assertEquals(admitted.toSet(), WheeledPhysicsPolicy.admittedIds())
        for (id in admitted) {
            assertTrue(WheeledPhysicsPolicy.admits(id), "预期应准入内置轮式载具：$id")
            val isCompactJump = id == "superbwarfare:wheel_chair" ||
                id == "superbwarfare:vehicle_assembling_table"
            val authoredTonnes = when (id) {
                "superbwarfare:wheel_chair" -> 0.03f
                "superbwarfare:vehicle_assembling_table" -> 1.0f
                else -> 3f
            }
            val profile = WheeledPhysicsPolicy.profileFor(id, authoredTonnes)
            assertNotNull(profile)
            assertEquals(authoredTonnes * 1000f, profile!!.massKg, 1e-2f)
            val expectedStep = if (isCompactJump) 1.05f else 2.05f
            assertEquals(expectedStep, profile.stepHeightM, 1e-4f)
            if (isCompactJump) assertTrue(engineInfo(id.substringAfter(':')).canJump())
        }
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:bradley"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:m_1a_2"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:a_10a"))
        assertFalse(WheeledPhysicsPolicy.admits("superbwarfare:mk_42"))
        assertFalse(WheeledPhysicsPolicy.admits(null))
        assertNull(WheeledPhysicsPolicy.profileFor("superbwarfare:bradley", 25f))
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
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(2760.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(wheelDrive = WheelDrive.All),
            engineInfo = engineInfo("sodayo_pick_up"),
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
        assertTrue(plan.hull.massCenter.y in 1.05..1.65)
        assertTrue(plan.hull.massCenter.z in 0.8..1.2)

        // 前轮转向非驱动，后轮驱动不转向
        val front = plan.wheels.filter { it.index == 0 }
        val rear = plan.wheels.filter { it.index == 1 }
        assertEquals(2, front.size)
        assertEquals(2, rear.size)
        assertTrue(front.all { it.steerable && !it.driven })
        assertTrue(rear.all { !it.steerable && it.driven })

        // 四轮静载守恒于整车重力
        val totalStaticLoad = plan.wheels.sumOf { it.staticLoadN }
        assertEquals(2_760.0 * 9.81, totalStaticLoad, 1.0)
        assertTrue(plan.wheels.all { it.suspension.stiffnessNPerM > 10_000.0 && it.suspension.restPositionM < 0.0 })

        assertFalse(plan.driveConfig.tracked)
        assertEquals(33.334, plan.driveConfig.maxForwardSpeedMps, 1e-6)
        assertEquals(15.0, plan.driveConfig.maxReverseSpeedMps, 1e-6)
        assertEquals(13.5, plan.driveConfig.brakePower, 1e-6)
        assertEquals(0.14, plan.driveConfig.steeringResponseSeconds, 1e-6)
        assertEquals(0.8, plan.driveConfig.wadingDepth, 1e-6)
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

        val unarmed = NativeWheeledPlan.build(profile, hullBoxes.withMassKg(2760.0), stations, referenceRoot, List(4) { 60f })!!
        val turretMassKg = profile.massKg * 0.04f
        val barrelMassKg = profile.massKg * 0.02f
        val turretPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.0, -1.3), Vector3d(0.35, 0.30, 0.35), Quaterniond())).withMassKg(turretMassKg.toDouble()),
        )!!
        val barrelPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.5, -1.5), Vector3d(0.35, 0.25, 0.55), Quaterniond())).withMassKg(barrelMassKg.toDouble()),
        )!!

        val armed = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(2580.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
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
        assertEquals((profile.massKg - armed.wheels.sumOf { it.massKg.toDouble() }) * 9.81, armed.wheels.sumOf { it.staticLoadN }, 1.0)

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
    fun `unmannedLock false computes passive joint damping and preserves barrel mass center`() {
        val hull = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 0.9, 0.0), Vector3d(1.0, 0.5, 2.4), Quaterniond())).withMassKg(2_580f.toDouble()),
        )!!
        val turret = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.426, -1.198), Vector3d(0.28, 0.10, 0.28), Quaterniond())).withMassKg(120f.toDouble()),
        )!!
        val barrel = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.604, -1.205), Vector3d(0.18, 0.14, 0.80), Quaterniond())).withMassKg(60f.toDouble()),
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
        assertEquals(barrel.massCenter, free.barrel.massCenter)
        assertEquals(barrel.boxes, free.barrel.boxes)
    }

    @Test
    fun `lav_25 8x8 plan steers front two axles drives all 8 wheels and conserves 16t mass`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:lav_25", 16f)!!
        val referenceRoot = Vector3d(0.0, 2.35 * 0.5 - 0.376, 0.25)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.55, 0.0), Vector3d(1.1, 0.75, 2.9), Quaterniond()),
        )
        val axleZ = listOf(2.21, 0.843, -0.85, -2.27)
        val stations = buildList {
            axleZ.forEachIndexed { idx, z ->
                for (side in listOf(WheelSide.LEFT, WheelSide.RIGHT)) {
                    val x = if (side == WheelSide.LEFT) 1.367 else -1.367
                    val rootPos = Vec3(x, 0.625, z)
                    add(
                        WheelStationSpec(
                            index = idx,
                            side = side,
                            role = WheelRole.SUPPORT,
                            center = rootPos.subtract(referenceRoot.x, referenceRoot.y, referenceRoot.z),
                            radius = 0.625,
                            halfWidth = 0.273,
                            halfLength = 0.625,
                            contactRadius = 0.625,
                            driven = null,
                        )
                    )
                }
            }
        }
        val turretMassKg = profile.massKg * 0.04f
        val barrelMassKg = profile.massKg * 0.02f
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(13760.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(wheelDrive = WheelDrive.All),
            additionalMassPoints = listOf(
                Vector3d(0.0, 2.8, -1.1) to turretMassKg,
                Vector3d(0.0, 2.9, -0.2) to barrelMassKg,
            ),
        )!!
        assertEquals(9, plan.bodyCount)
        assertEquals(8, plan.jointCount)
        assertEquals(16_000f, plan.totalMassKg + turretMassKg + barrelMassKg, 1e-1f)
        // 8x8 四轴布局：前两轴（index 0, 1）共 4 轮转向，后两轴（index 2, 3）固定，全 8 轮驱动
        assertEquals(4, plan.wheels.count { it.steerable })
        assertTrue(plan.wheels.filter { it.index <= 1 }.all { it.steerable })
        assertTrue(plan.wheels.filter { it.index >= 2 }.none { it.steerable })
        assertTrue(plan.wheels.all { it.driven })
        assertEquals((profile.massKg - plan.wheels.sumOf { it.massKg.toDouble() }) * 9.81, plan.wheels.sumOf { it.staticLoadN }, 2.0)
    }

    @Test
    fun `truck 6x4 100t plan conserves heavy mass and resolves drive limits`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:truck", 100f)!!
        val referenceRoot = Vector3d(0.0, 1.5 - 0.525, 0.71875)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.6, 0.5), Vector3d(1.25, 0.85, 4.4), Quaterniond()),
        )
        val axleSpecs = listOf(
            Triple(0, 3.20, false),
            Triple(1, -1.06, null),
            Triple(2, -2.26, null),
        )
        val stations = buildList {
            for ((idx, z, driven) in axleSpecs) {
                for (side in listOf(WheelSide.LEFT, WheelSide.RIGHT)) {
                    val x = if (side == WheelSide.LEFT) 1.02 else -1.02
                    val rootPos = Vec3(x, 0.54, z)
                    add(
                        WheelStationSpec(
                            index = idx,
                            side = side,
                            role = WheelRole.SUPPORT,
                            center = rootPos.subtract(referenceRoot.x, referenceRoot.y, referenceRoot.z),
                            radius = 0.551,
                            halfWidth = 0.27,
                            halfLength = 0.551,
                            contactRadius = 0.551,
                            driven = driven,
                        )
                    )
                }
            }
        }
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(92000.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(wheelDrive = WheelDrive.All),
            engineInfo = engineInfo("truck"),
        )!!
        assertEquals(7, plan.bodyCount)
        assertEquals(6, plan.jointCount)
        assertEquals(100_000f, plan.totalMassKg, 1e-1f)
        assertEquals(2, plan.wheels.count { it.steerable })
        assertEquals(4, plan.wheels.count { it.driven })
        assertTrue(plan.wheels.filter { it.index == 0 }.all { it.steerable && !it.driven })
        assertTrue(plan.wheels.filter { it.index > 0 }.all { !it.steerable && it.driven })
        assertEquals(25.0, plan.driveConfig.maxForwardSpeedMps)
        assertEquals(100_000.0, plan.driveConfig.massKg)
        assertEquals((profile.massKg - plan.wheels.sumOf { it.massKg.toDouble() }) * 9.81, plan.wheels.sumOf { it.staticLoadN }, 5.0)
        assertTrue(plan.wheels.all { it.suspension.stiffnessNPerM in 500_000.0..5_000_000.0 })
    }

    @Test
    fun `fh_77bw dual-turret 6x6 conserves 26t mass and treats body parent as hull`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:fh_77bw", 26f)!!
        val mainDef = com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo().apply {
            id = "main"
            parent = ""
        }
        val hmgDef = com.atsuishio.superbwarfare.data.vehicle.subdata.TurretInfo().apply {
            id = "hmg"
            parent = "body"
        }
        val dummyGeom = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretGeometry(Vec3.ZERO, Vec3(0.0, 0.5, 0.0), 0f, 0f)
        val ordered = VehiclePhysics.orderTurretsForAssembly(
            listOf(
                com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime(mainDef) { dummyGeom },
                com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime(hmgDef) { dummyGeom },
            )
        )
        assertEquals(2, ordered.size)
        assertEquals("main", ordered[0].first.def.id)
        assertNull(ordered[0].second)
        assertEquals("hmg", ordered[1].first.def.id)
        assertNull(ordered[1].second, "parent='body' 应解析为车体挂载（null），而非不存在的炮塔 Id")

        val referenceRoot = Vector3d(0.0, 2.0 - 0.7625, 1.0)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.9, 0.0), Vector3d(1.8, 0.85, 5.5), Quaterniond()),
        )
        val stations = buildList {
            for ((idx, z) in listOf(0 to 5.725, 1 to -2.572, 2 to -4.634)) {
                for (side in listOf(WheelSide.LEFT, WheelSide.RIGHT)) {
                    val x = if (side == WheelSide.LEFT) 1.81 else -1.81
                    val rootPos = Vec3(x, 0.96875, z)
                    add(
                        WheelStationSpec(
                            index = idx,
                            side = side,
                            role = WheelRole.SUPPORT,
                            center = rootPos.subtract(referenceRoot.x, referenceRoot.y, referenceRoot.z),
                            radius = 0.96875,
                            halfWidth = 0.5,
                            halfLength = 0.96875,
                            contactRadius = 0.96875,
                            driven = null,
                        )
                    )
                }
            }
        }
        val mainTMass = profile.massKg * 0.04f
        val mainBMass = profile.massKg * 0.02f
        val hmgTMass = profile.massKg * 0.01f
        val hmgBMass = profile.massKg * 0.005f
        val totalTurretMass = mainTMass + mainBMass + hmgTMass + hmgBMass
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(21970.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(wheelDrive = WheelDrive.All),
            additionalMassPoints = listOf(
                Vector3d(0.0, 2.5, -6.38) to mainTMass,
                Vector3d(0.0, 3.0, -4.5) to mainBMass,
                Vector3d(-0.74, 4.7, 4.65) to hmgTMass,
                Vector3d(-0.55, 5.0, 4.67) to hmgBMass,
            ),
        )!!
        assertEquals(7, plan.bodyCount)
        assertEquals(6, plan.jointCount)
        assertEquals(26_000f, plan.totalMassKg + totalTurretMass, 1e-1f)
        assertEquals(2, plan.wheels.count { it.steerable })
        assertEquals(6, plan.wheels.count { it.driven })
        assertEquals((profile.massKg - plan.wheels.sumOf { it.massKg.toDouble() }) * 9.81, plan.wheels.sumOf { it.staticLoadN }, 3.0)
    }

    @Test
    fun `wheel_chair 30kg rigid electric plan conserves mass and enables wheelChair mode`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:wheel_chair", 0.03f)!!
        assertTrue(engineInfo("wheel_chair").canJump())
        assertEquals(1.05f, profile.stepHeightM, 1e-4f)
        val referenceRoot = Vector3d(0.0, 0.5, 0.0)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 0.67, 0.08), Vector3d(0.45, 0.25, 0.49), Quaterniond()),
        )
        val stations = listOf(
            WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(0.431, 0.173 - 0.5, 0.5875), 0.1645, 0.12, 0.1645, contactRadius = 0.1645, driven = false),
            WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-0.431, 0.173 - 0.5, 0.5875), 0.1645, 0.12, 0.1645, contactRadius = 0.1645, driven = false),
            WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(0.51, 0.5656 - 0.5, -0.3125), 0.5656, 0.08, 0.5656, contactRadius = 0.5656, driven = true),
            WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-0.51, 0.5656 - 0.5, -0.3125), 0.5656, 0.08, 0.5656, contactRadius = 0.5656, driven = true),
        )
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(27.6),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(rigidSuspension = true),
            engineInfo = engineInfo("wheel_chair"),
        )!!
        assertTrue(plan.wheelChair)
        assertEquals(5, plan.bodyCount)
        assertEquals(4, plan.jointCount)
        assertEquals(30f, plan.totalMassKg, 1e-2f)
        assertEquals(19.0, plan.driveConfig.maxForwardSpeedMps)
        assertEquals(10.5, plan.driveConfig.maxReverseSpeedMps)
        assertEquals(0.4, plan.driveConfig.wadingDepth)
        assertEquals(0.15, plan.driveConfig.buoyancy)
        assertTrue(plan.wheels.all { it.suspension.rigid && !it.suspension.adjustable })
        assertTrue(plan.wheels.filter { it.index == 0 }.all { it.steerable && !it.driven })
        assertTrue(plan.wheels.filter { it.index == 1 }.all { !it.steerable && it.driven })
        assertEquals((profile.massKg - plan.wheels.sumOf { it.massKg.toDouble() }) * 9.81, plan.wheels.sumOf { it.staticLoadN }, 0.5)
    }

    @Test
    fun `vehicle_assembling_table 1t rigid jumping cart conserves mass and all 43 built-in vehicles are admitted`() {
        val profile = WheeledPhysicsPolicy.profileFor("superbwarfare:vehicle_assembling_table", 1.0f)!!
        assertTrue(engineInfo("vehicle_assembling_table").canJump())
        assertEquals(1.05f, profile.stepHeightM, 1e-4f)
        val referenceRoot = Vector3d(0.0, 0.9375, 0.0)
        val hullBoxes = listOf(
            NativeHullBox(Vector3d(0.0, 1.0, 0.0), Vector3d(1.0, 0.875, 1.0), Quaterniond()),
        )
        val stations = listOf(
            WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(0.84, 0.22 - referenceRoot.y, 0.76), 0.22, 0.12, 0.22, contactRadius = 0.22),
            WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-0.84, 0.22 - referenceRoot.y, 0.76), 0.22, 0.12, 0.22, contactRadius = 0.22),
            WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(0.84, 0.22 - referenceRoot.y, -0.76), 0.22, 0.12, 0.22, contactRadius = 0.22),
            WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-0.84, 0.22 - referenceRoot.y, -0.76), 0.22, 0.12, 0.22, contactRadius = 0.22),
        )
        val plan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes.withMassKg(920.0),
            wheelMasses = List(stations.size) { profile.massKg * 0.08f / stations.size },
            wheelStations = stations,
            referenceRoot = referenceRoot,
            settings = VehiclePhysicsSettings(rigidSuspension = true),
            engineInfo = engineInfo("vehicle_assembling_table"),
        )!!
        assertTrue(plan.wheelChair)
        assertEquals(5, plan.bodyCount)
        assertEquals(4, plan.jointCount)
        assertEquals(1_000f, plan.totalMassKg, 1e-2f)
        assertEquals(10.0, plan.driveConfig.maxForwardSpeedMps, 1e-2)
        assertEquals(4.0, plan.driveConfig.maxReverseSpeedMps, 1e-2)
        assertTrue(plan.wheels.all { it.suspension.rigid && !it.suspension.adjustable && it.driven })
        assertEquals(2, plan.wheels.count { it.steerable })
        assertEquals((profile.massKg - plan.wheels.sumOf { it.massKg.toDouble() }) * 9.81, plan.wheels.sumOf { it.staticLoadN }, 1.0)

        // 回归门禁：仓库内全部 43 个内置载具 JSON 均归属五条原生策略之一且互不重叠。
        val vehicleFiles = java.io.File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/vehicles")
            .listFiles { f -> f.isFile && f.extension == "json" }
            ?.map { "superbwarfare:${it.nameWithoutExtension}" }
            ?.sorted()
            ?: error("missing built-in vehicle json directory")
        assertEquals(43, vehicleFiles.size)
        for (id in vehicleFiles) {
            val matches = listOf(
                StaticTurretPhysicsPolicy.admits(id),
                WheeledPhysicsPolicy.admits(id),
                TrackedPhysicsPolicy.admits(id),
                ShipPhysicsPolicy.admits(id),
                AirPhysicsPolicy.admits(id),
            ).count { it }
            assertEquals(1, matches, "内置载具 $id 应且仅应命中一条原生策略")
        }
    }
}
