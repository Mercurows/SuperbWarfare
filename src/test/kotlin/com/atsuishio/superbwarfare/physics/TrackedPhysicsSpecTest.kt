package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.tracked.*
import com.atsuishio.superbwarfare.physics.tracked.belt.*
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.physics.ground.GroundSuspensionResolver
import net.minecraft.world.phys.Vec3
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.abs

class TrackedPhysicsSpecTest {

    private data class BuiltinTrackedExpectation(
        val id: String,
        val massTonnes: Float,
        val totalWheels: Int,
        val roadWheels: Int,
        val guideWheels: Int,
        val linkCount: Int,
        val physicalTurretCount: Int,
        val expectedReturnSupportsPerSide: Int = 0,
    )

    private val allBuiltinTracked = listOf(
        BuiltinTrackedExpectation("superbwarfare:bradley", 15.53f, 16, 12, 4, 57, 1),
        BuiltinTrackedExpectation("superbwarfare:bmp_2", 16.15f, 16, 12, 4, 70, 1),
        BuiltinTrackedExpectation("superbwarfare:prism_tank", 25f, 14, 10, 4, 79, 1),
        BuiltinTrackedExpectation("superbwarfare:t_90a", 47f, 16, 12, 4, 49, 2),
        BuiltinTrackedExpectation("superbwarfare:m_1a_2", 70f, 18, 14, 4, 52, 3),
        BuiltinTrackedExpectation("superbwarfare:plz_05", 45f, 16, 12, 4, 73, 2),
        BuiltinTrackedExpectation("superbwarfare:ztz_99a", 55f, 16, 12, 4, 79, 2, expectedReturnSupportsPerSide = 4),
        BuiltinTrackedExpectation("superbwarfare:yx_100", 100f, 18, 14, 4, 46, 4),
    )

    @Test
    fun `policy admits all 8 built-in tracked vehicles and rejects unmigrated types`() {
        assertEquals(8, TrackedPhysicsPolicy.admittedIds().size)
        for (spec in allBuiltinTracked) {
            assertTrue(TrackedPhysicsPolicy.admits(spec.id), "${spec.id} should be admitted")
            val profile = TrackedPhysicsPolicy.profileFor(spec.id, spec.massTonnes)
            assertNotNull(profile, "${spec.id} should resolve a profile")
            assertEquals(spec.massTonnes * 1000f, profile!!.massKg, 1e-2f)
            assertEquals(2.05f, profile.stepHeightM, 1e-4f)
            assertNull(TrackedPhysicsPolicy.profileFor(spec.id, 0f))
        }

        // 非履带与未迁移载具必须维持拒绝
        val rejected = listOf(
            "superbwarfare:sodayo_pick_up",
            "superbwarfare:mk_42",
            "superbwarfare:a_10a",
            "superbwarfare:ah_6",
            "superbwarfare:drone",
            "superbwarfare:kirov",
            "superbwarfare:speedboat",
            "superbwarfare:turret_wreck",
            "superbwarfare:vehicle_assembling_table",
            "superbwarfare:custom_tank",
        )
        for (id in rejected) {
            assertFalse(TrackedPhysicsPolicy.admits(id), "$id must not be admitted as tracked")
            assertNull(TrackedPhysicsPolicy.profileFor(id, 30f))
        }
    }

    @Test
    fun `paired wheels respect shared tuning and reject ambiguous or duplicate bones`() {
        val source = requireNotNull(TrackedVehicleDefinitions.resolveResource(
            TrackedVehicleDefinitions.definitionPath("superbwarfare:bradley")))
        val tracked = JsonParser.parseString(source).asJsonObject.getAsJsonObject("Physics").getAsJsonObject("Tracked")
        val layout = tracked.getAsJsonObject("Wheels")
        layout.getAsJsonObject("Suspension").addProperty("Frequency", 2.4)
        val decoded = requireNotNull(TrackedVehicleDefinitions.decodeDefinition(tracked.toString()))
        assertEquals(2.4, decoded.left.suspension.frequency)
        assertEquals(2.4, decoded.right.suspension.frequency)
        assertNotSame(decoded.left.suspension, decoded.right.suspension)
        val expanded = JsonParser.parseString(Json.encodeToString(TrackedVehicleDefinition.serializer(), decoded)).asJsonObject
        expanded.add("Wheels", layout)
        assertThrows(IllegalArgumentException::class.java) { TrackedVehicleDefinitions.decodeDefinition(expanded.toString()) }
        val pair = layout.getAsJsonArray("Pairs")[0].asJsonObject
        pair.addProperty("Right", pair.get("Left").asString)
        assertThrows(IllegalArgumentException::class.java) { TrackedVehicleDefinitions.decodeDefinition(tracked.toString()) }
    }

    @Test
    fun `all 8 built-in tracked vehicles conserve mass distribute loads and calibrate belts from real assets`() {
        for (spec in allBuiltinTracked) {
            val jsonText = TrackedVehicleDefinitions.resolveResource(TrackedVehicleDefinitions.definitionPath(spec.id))
            assertNotNull(jsonText, "${spec.id} vehicle json must exist on test classpath")
            val rootObj = JsonParser.parseString(jsonText!!).asJsonObject
            val entries = rootObj.getAsJsonArray("OBB").map { it.asJsonObject }
            assertEquals(spec.massTonnes, entries.sumOf { it.get("Mass").asDouble }.toFloat(), 1e-3f)

            val physics = rootObj.getAsJsonObject("Physics")
            val settings = Json.decodeFromString(VehiclePhysicsSettings.serializer(), physics.toString())
            assertFalse(physics.has("Transmission"))
            val engine = rootObj.getAsJsonObject("EngineInfo")
            val def = TrackedVehicleDefinitions.decodeDefinition(jsonText)
            assertNotNull(def, "${spec.id} Physics.Tracked definition must decode")
            val modelText = TrackedVehicleDefinitions.resolveResource(TrackedVehicleDefinitions.modelPath(def!!))
            assertNotNull(modelText, "${spec.id} geo model must exist")
            val geo = BedrockModelGeometry.parse(modelText!!)
            assertFalse(rootObj.has("Wheels"), spec.id)
            assertEquals(def, settings.tracked)
            val expanded = Json.encodeToString(TrackedVehicleDefinition.serializer(), def)
            val legacy = Json.parseToJsonElement(expanded).jsonObject
            assertFalse("Wheels" in legacy)
            assertTrue("Wheels" in legacy.getValue("Left").jsonObject)
            assertEquals(def, TrackedVehicleDefinitions.decodeDefinition(expanded))
            val stations = def.layoutWheels()
            assertEquals(spec.totalWheels, stations.size)
            assertEquals((def.left.wheels + def.right.wheels).map { it.bone }, stations.map { it.position.string })
            TrackedModelMarkers.prepareRenderModel(JsonParser.parseString(modelText).asJsonObject, def)

            val profile = TrackedPhysicsPolicy.profileFor(spec.id, spec.massTonnes)!!
            val leftBones = extractSideBonesFromGeo(def, def.left, geo)
            val rightBones = extractSideBonesFromGeo(def, def.right, geo)
            val resolved = GroundVehicleLayouts.resolve(EngineType.TRACK, Vec3.ZERO, emptyList(), stations,
                bonePosition = { name ->
                    val p = geo.toPhysicsLocal(geo.worldPivot(name), def.renderScale)
                    Vec3(p.x, p.y, p.z)
                })
            val generic = requireNotNull(resolved.layout) { "${spec.id} ${resolved.reason}" }
            assertEquals(leftBones.wheelPivots + rightBones.wheelPivots,
                generic.stations.map { Vector3d(it.center.x, it.center.y, it.center.z) })

            // 确认可见轮骨不会被误列入隐藏骨骼列表（尤其是 ZTZ-99A 的 WheelReferenceBones）
            val leftWheelBoneSet = def.left.wheels.mapTo(HashSet()) { it.bone }
            val rightWheelBoneSet = def.right.wheels.mapTo(HashSet()) { it.bone }
            assertTrue(leftBones.hiddenBones.none { it in leftWheelBoneSet }, "${spec.id} left hiddenBones must not hide wheel bones")
            assertTrue(rightBones.hiddenBones.none { it in rightWheelBoneSet }, "${spec.id} right hiddenBones must not hide wheel bones")
            assertEquals(spec.expectedReturnSupportsPerSide, leftBones.returnSupportTopYZ.size, "${spec.id} left return support count")
            assertEquals(spec.expectedReturnSupportsPerSide, rightBones.returnSupportTopYZ.size, "${spec.id} right return support count")

            fun massOf(prefix: String) = entries.filter { it.get("MassBody")?.asString?.startsWith(prefix) == true }
            val wheelMasses = massOf("Wheel:").map { it.get("Mass").asFloat * 1000f }
            val massPoints = (massOf("Turret:") + massOf("Barrel:")).map {
                Vector3d(0.0, 2.2, 0.0) to it.get("Mass").asFloat * 1000f
            }
            val reservedMass = massPoints.sumOf { it.second.toDouble() }.toFloat()
            val hullBoxes = listOf(
                NativeHullBox(Vector3d(0.0, 1.30, 0.0), Vector3d(1.40, 0.55, 3.20), Quaterniond()),
            )

            val plan = NativeTrackedPlan.build(
                profile = profile,
                trackedDef = def,
                settings = settings,
                engineInfo = Json.parseToJsonElement(engine.toString()).jsonObject,
                hullBoxes = hullBoxes.withMassKg(massOf("Hull").sumOf { it.get("Mass").asDouble * 1000 }),
                leftBones = leftBones,
                rightBones = rightBones,
                wheelMasses = wheelMasses,
                additionalMassPoints = massPoints,
            )
            assertNotNull(plan, "${spec.id} NativeTrackedPlan must build")
            val p = plan!!
            assertTrue(p.driveConfig.tracked)
            assertEquals(profile.massKg.toDouble(), p.driveConfig.massKg)
            assertEquals(engine.get("MaxForwardSpeed").asDouble, p.driveConfig.maxForwardSpeedMps, 1e-6)
            assertEquals(engine.get("MaxReverseSpeed").asDouble, p.driveConfig.maxReverseSpeedMps, 1e-6)
            assertEquals(engine.get("Acceleration").asDouble, p.driveConfig.acceleration, 1e-6)
            assertEquals(engine.get("PivotSpeed").asDouble, p.pivotSpeedMps, 1e-6)
            val amphibious = spec.id in setOf("superbwarfare:bmp_2", "superbwarfare:bradley")
            assertEquals(amphibious, p.driveConfig.buoyancy > 1.0)
            assertEquals(amphibious, p.driveConfig.wadingDepth == -1.0)
            assertEquals(amphibious, p.driveConfig.maxWaterSpeed > 0.0)
            assertEquals(if (amphibious) engine.get("MaxWaterSpeed").asDouble else 0.0,
                p.driveConfig.maxWaterSpeed, 1e-6)

            assertEquals(spec.totalWheels, p.allWheels.size, "${spec.id} total wheels")
            assertEquals(1 + spec.totalWheels, p.bodyCount, "${spec.id} drive+hull bodyCount")
            assertEquals(spec.totalWheels, p.jointCount, "${spec.id} wheel jointCount")
            assertEquals(profile.massKg, p.totalMassKg + reservedMass, 1e-1f, "${spec.id} total mass conservation")
            assertTrue(p.hull.massKg > profile.massKg * 0.45f, "${spec.id} hull mass share too small: ${p.hull.massKg}")

            val guides = p.allWheels.filter { it.role != TrackWheelRole.SUPPORT }
            val roads = p.allWheels.filter { it.role == TrackWheelRole.SUPPORT }
            assertEquals(spec.guideWheels, guides.size, "${spec.id} guide wheel count")
            assertEquals(spec.roadWheels, roads.size, "${spec.id} road wheel count")
            assertTrue(guides.all { !it.isSprung && it.suspension == null })
            assertTrue(roads.all { it.isSprung && it.suspension != null })
            assertEquals((profile.massKg - wheelMasses.sum()) * p.gravity, roads.sumOf { it.staticLoadN }, 10.0)

            // 所有负重轮绑定态不埋入地下，且与 y=0 贴合误差在合理范围内（YX-100 绑定态自带 ~5.4 cm 离地余量）
            for (r in roads) {
                val suspension = requireNotNull(r.suspension)
                val cornerKg = r.staticLoadN / p.gravity
                val frequency = kotlin.math.sqrt(suspension.stiffnessNPerM /
                    (cornerKg * GroundSuspensionResolver.BASE_STIFFNESS_SCALE)) / (2 * PI)
                val averageKg = (profile.massKg - wheelMasses.sum()) / roads.size
                val expectedHz = 1.9 - 0.1 * ((averageKg - 1000.0) / 2000.0).coerceIn(0.0, 1.0)
                assertEquals(expectedHz, frequency, 1e-5, spec.id)
                assertEquals(r.staticLoadN * 7.5, suspension.maxForceN, 1e-3)
                val bottomY = r.hubLocal.y - r.contactRadiusM
                assertTrue(bottomY >= -0.002, "${spec.id} ${r.name} embedded below ground: bottomY=$bottomY")
                assertTrue(bottomY <= 0.065, "${spec.id} ${r.name} floating too high: bottomY=$bottomY")
            }

            // 履带可视化标定与客户端 BeltLoopSpec 闭环重构均必须成功且无 NaN
            for ((sideName, visual, sideWheels) in listOf(
                Triple("left", p.leftVisual, p.leftWheels),
                Triple("right", p.rightVisual, p.rightWheels),
            )) {
                assertEquals(spec.linkCount, visual.visibleCount, "${spec.id} $sideName linkCount")
                assertTrue(visual.beltLengthM.isFinite() && visual.beltLengthM > 8.0, "${spec.id} $sideName beltLengthM")
                assertTrue(visual.restPitchM.isFinite() && visual.restPitchM > 0.05, "${spec.id} $sideName restPitchM")
                assertTrue(visual.seatAlong.isFinite() && visual.seatNormal.isFinite() && visual.seatAngle.isFinite(), "${spec.id} $sideName seat finite")
                assertEquals(spec.roadWheels / 2, visual.anchorOffsetY.size, "${spec.id} $sideName anchor count")

                val sideGuides = sideWheels.filter { !it.isSprung }
                val sideRoads = sideWheels.filter { it.isSprung }.sortedByDescending { it.hubLocal.z }
                val front = sideGuides.maxBy { it.hubLocal.z }
                val rear = sideGuides.minBy { it.hubLocal.z }
                val halfT = visual.thicknessM * 0.5
                if (spec.id == "superbwarfare:bmp_2") {
                    val wheel = sideRoads.first()
                    val sample = com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath.Sample(
                        wheel.hubLocal.y - wheel.visualRadiusM - halfT, wheel.hubLocal.z, 0.0, -1.0)
                    val pose = com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath.linkPose(
                        sample, visual.seatAlong, visual.seatNormal, visual.seatAngle)
                    // BMP-2 shoe centre sits 0.125 model pixels below the pivot before rotation.
                    val innerY = pose.y - 0.125 / 16 * kotlin.math.cos(pose.rotationX.toDouble()) + halfT
                    assertEquals(wheel.hubLocal.y - wheel.visualRadiusM, innerY, 1e-4, sideName)
                }
                val anchors = sideRoads.indices.map { i ->
                    BeltPoint(sideRoads[i].hubLocal.y + visual.anchorOffsetY[i], sideRoads[i].hubLocal.z + visual.anchorOffsetZ[i])
                }
                val supports = buildList {
                    for (i in 0 until visual.supportYZ.size - 1 step 2) {
                        add(BeltPoint(visual.supportYZ[i], visual.supportYZ[i + 1]))
                    }
                }
                val loopSpec = BeltLoopSpec(
                    frontGuide = BeltCircle(BeltPoint(front.hubLocal.y, front.hubLocal.z), front.visualRadiusM.toDouble() + halfT),
                    rearGuide = BeltCircle(BeltPoint(rear.hubLocal.y, rear.hubLocal.z), rear.visualRadiusM.toDouble() + halfT),
                    anchors = anchors,
                    anchorWrapRadius = sideRoads.first().visualRadiusM.toDouble() + halfT,
                    supports = supports,
                    linkCount = visual.visibleCount,
                    restSagM = visual.restSagM,
                    maxSagM = visual.maxSagM,
                    fixedBeltLengthM = visual.beltLengthM,
                )
                val taut = BeltLoopSolver.taut(loopSpec, DoubleArray(anchors.size), BeltObstacles.NONE)
                val builtVisual = BeltVisualBuilder.build(taut)
                assertNotNull(builtVisual, "${spec.id} $sideName BeltVisualBuilder must succeed")
                assertTrue(builtVisual!!.path.length.isFinite() && builtVisual.path.length > 8.0)
            }
        }
    }

    @Test
    fun `nested turrets heavy tank torque scaling and side-mounted yaw frame offsets are well-conditioned`() {
        // 100t 重坦（YX-100）主炮塔与 3 座副炮塔/近防炮质量与力矩缩放校验
        val mainTurretMass = 12000f
        val mainBarrelMass = 2000f
        val secTurretMass = 350f
        val secBarrelMass = 150f
        assertEquals(12_000f, mainTurretMass, 1e-2f)
        assertEquals(2_000f, mainBarrelMass, 1e-2f)
        assertEquals(350f, secTurretMass, 1e-2f)
        assertEquals(150f, secBarrelMass, 1e-2f)

        val (mainYawNm, mainPitchNm) = TrackedPhysicsPolicy.resolveMountedTurretServoTorquesNm(mainTurretMass, mainBarrelMass, 3.0, 4.5)
        val (secYawNm, secPitchNm) = TrackedPhysicsPolicy.resolveMountedTurretServoTorquesNm(secTurretMass, secBarrelMass, 0.5, 0.5)
        assertTrue(mainYawNm > 1_000_000f, "100t main turret needs >1 MN*m yaw torque, was $mainYawNm")
        assertTrue(mainPitchNm > 1_000_000f, "100t main barrel needs >1 MN*m pitch torque, was $mainPitchNm")
        assertTrue(secYawNm in 1_500f..100_000f, "secondary turret torque should stay compact, was $secYawNm")
        assertTrue(secPitchNm in 1_200f..100_000f, "secondary barrel torque should stay compact, was $secPitchNm")

        // 验证炮塔叠炮塔（YX-100 laser_1: [-30°, +210°], initialYaw=+90°）关节零点偏置与初始位姿复合
        val hullPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 1.4, 0.0), Vector3d(2.0, 0.7, 4.0), Quaterniond())).withMassKg(60_000f.toDouble()),
        )!!
        val mainTurretPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.6, 0.0), Vector3d(2.0, 0.5, 2.0), Quaterniond())).withMassKg(mainTurretMass.toDouble()),
        )!!
        val mainBarrelPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(0.0, 2.6, 3.0), Vector3d(0.3, 0.3, 2.8), Quaterniond())).withMassKg(mainBarrelMass.toDouble()),
        )!!
        val laserTurretPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(2.13, 2.85, -1.08), Vector3d(0.16, 0.10, 0.16), Quaterniond())).withMassKg(secTurretMass.toDouble()),
        )!!
        val laserBarrelPlan = NativeHullPlan.fromBindBoxes(
            listOf(NativeHullBox(Vector3d(2.13, 3.14, -1.08), Vector3d(0.12, 0.12, 0.25), Quaterniond())).withMassKg(secBarrelMass.toDouble()),
        )!!

        val mainMount = NativeTurretMountPlan.fromResolvedParts(
            hull = hullPlan,
            turret = mainTurretPlan,
            barrel = mainBarrelPlan,
            yawPivot = Vector3d(0.0, 2.1, -0.4),
            pitchPivot = Vector3d(0.0, 2.6, 0.2),
            yawRangeDeg = null,
            pitchRangeDeg = -30f to 4f,
            initialYawDeg = 0f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 7f,
            pitchTurnDegPerTick = 6f,
            yawMaxTorqueNm = mainYawNm,
            pitchMaxTorqueNm = mainPitchNm,
            unmannedLock = true,
        )!!
        val laserMount = NativeTurretMountPlan.fromResolvedParts(
            hull = mainTurretPlan,
            turret = laserTurretPlan,
            barrel = laserBarrelPlan,
            yawPivot = Vector3d(2.13, 2.85, -1.08),
            pitchPivot = Vector3d(2.13, 3.14, -1.08),
            yawRangeDeg = -30f to 210f,
            pitchRangeDeg = -90f to 20f,
            initialYawDeg = 90f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 40f,
            pitchTurnDegPerTick = 40f,
            yawMaxTorqueNm = secYawNm,
            pitchMaxTorqueNm = secPitchNm,
            unmannedLock = true,
        )!!

        val tuning = VehicleBody.wheeledHullTuning(0.65f)
        val mainModule = TurretMountModule(mainMount, tuning, turretId = "main", parentModule = null)
        val laserModule = TurretMountModule(laserMount, tuning, turretId = "laser_1", parentModule = mainModule)
        assertEquals(0f, mainModule.yawFrameOffsetRad, 1e-5f)
        assertEquals((PI / 2.0).toFloat(), laserModule.yawFrameOffsetRad, 1e-4f)
        // 相对关节参考零点后的限位严格落在 (-π, +π) 内，避免跨越 ±180° 折返
        val relLo = laserMount.yawLowerRad!! - laserModule.yawFrameOffsetRad
        val relHi = laserMount.yawUpperRad!! - laserModule.yawFrameOffsetRad
        assertTrue(relLo > -PI.toFloat() && relHi < PI.toFloat())
        assertEquals(-Math.toRadians(120.0).toFloat(), relLo, 1e-4f)
        assertEquals(Math.toRadians(120.0).toFloat(), relHi, 1e-4f)

        // 验证无自锁嵌套机枪（如 M1A2 lmg / ZTZ-99A passenger / PLZ-05 passenger）自动平衡质心与生成正阻尼
        val freeMount = NativeTurretMountPlan.fromResolvedParts(
            hull = mainTurretPlan,
            turret = laserTurretPlan,
            barrel = laserBarrelPlan,
            yawPivot = Vector3d(0.61, 2.94, -0.78),
            pitchPivot = Vector3d(0.61, 3.41, -0.28),
            yawRangeDeg = -45f to 135f,
            pitchRangeDeg = -70f to 20f,
            initialYawDeg = 45f,
            initialPitchDeg = 0f,
            yawTurnDegPerTick = 15f,
            pitchTurnDegPerTick = 15f,
            yawMaxTorqueNm = secYawNm,
            pitchMaxTorqueNm = secPitchNm,
            unmannedLock = false,
        )!!
        assertFalse(freeMount.unmannedLock)
        assertTrue(freeMount.freeYawDampingNmsPerRad > 0f)
        assertTrue(freeMount.freePitchDampingNmsPerRad > 0f)
        assertEquals(laserBarrelPlan.massCenter, freeMount.barrel.massCenter)
        val freeModule = TurretMountModule(freeMount, tuning, turretId = "lmg", parentModule = mainModule)
        assertEquals(Math.toRadians(45.0).toFloat(), freeModule.yawFrameOffsetRad, 1e-4f)
        assertFalse(freeModule.isServoEngaged)

        val mainInit = computeInitialTurretMountPoses(mainMount)
        val childInit = computeInitialTurretMountPoses(laserMount, mainTurretPlan.massCenter, mainInit.turret)
        assertTrue(abs(childInit.turret.centerLocal.x - 2.13) < 1e-3)
    }

    private fun extractSideBonesFromGeo(
        def: TrackedVehicleDefinition,
        sideDef: TrackSideDefinition,
        geo: BedrockModelGeometry,
    ): TrackedSideBoneInputs {
        val scale = def.renderScale
        val pivots = sideDef.wheels.map { w ->
            geo.toPhysicsLocal(geo.worldPivot(w.bone), scale)
        }
        val tplBone = sideDef.linkTemplateBone.takeIf { it.isNotBlank() }
        val tplPivot = tplBone?.let { geo.toPhysicsLocal(geo.worldPivot(it), scale) }
        val tplSize = tplBone?.let { b ->
            geo.bones[b]?.cubes?.firstOrNull()?.size?.let { s ->
                Vector3d(s.x / 16.0 * scale, s.y / 16.0 * scale, s.z / 16.0 * scale)
            }
        }
        val supportTops = sideDef.returnSupportBones.flatMap { boneName ->
            val bone = geo.bones[boneName]
            if (bone != null && bone.cubes.isNotEmpty()) {
                val transform = geo.localTransform(boneName)
                bone.cubes.map { cube ->
                    val minX = cube.origin.x
                    val maxX = cube.origin.x + cube.size.x
                    val minY = cube.origin.y
                    val maxY = cube.origin.y + cube.size.y
                    val minZ = cube.origin.z
                    val maxZ = cube.origin.z + cube.size.z
                    val topCenter = transform.transformPosition(
                        Vector3d((minX + maxX) * 0.5, maxY, (minZ + maxZ) * 0.5),
                        Vector3d(),
                    )
                    val phys = geo.toPhysicsLocal(topCenter, scale)
                    phys.y to phys.z
                }
            } else emptyList()
        }
        val wheelBoneNames = sideDef.wheels.mapTo(HashSet()) { it.bone }
        return TrackedSideBoneInputs(
            wheelPivots = pivots,
            templatePivot = tplPivot,
            templateSize = tplSize,
            templateCenterY = tplBone?.let { name ->
                geo.bones[name]?.cubes?.firstOrNull()?.let { cube ->
                    val center = Vector3d(cube.size).mul(0.5).add(cube.origin)
                    geo.toPhysicsLocal(geo.localTransform(name).transformPosition(center), scale).y
                }
            },
            returnSupportTopYZ = supportTops,
            hiddenBones = sideDef.wheelReferenceBones.filter { it !in wheelBoneNames },
        )
    }
}
