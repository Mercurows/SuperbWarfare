package com.atsuishio.superbwarfare.physics.air

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.query.sweepBody
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.physics.CollisionPart
import com.google.gson.JsonParser
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.compoundBoxShape
import com.atsuishio.superbwarfare.physics.joml
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.atsuishio.superbwarfare.tools.OBB
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.PhysicsRayTestResult
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.SphereCollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.floatOrNull
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 通用空中多体规范解析、几何裁剪及 60 Hz 起落架/滑撬着陆物理契约测试。
 *
 * 供 Phase 1–4 共享 [NativeAirTestRig] 驱动真实生产级 [AirVehicleSpecResolver]、
 * [VehicleMassPlan.air]、[LandingGearAssembly] 与任意 [AirFlightDynamics]。
 */
class AirLandingGearNativePhysicsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }

        private val json = Json { ignoreUnknownKeys = true }

        internal data class ResolvedAirBundle(
            val vehicleId: String,
            val spec: AirPhysicsSpec,
            val hullParts: List<CollisionPart>,
            val massPlan: VehicleMassPlan,
            val settings: VehiclePhysicsSettings,
        )

        internal fun loadFromResources(vehicleName: String): ResolvedAirBundle {
            val file = findVehicleJson(vehicleName)
            val root = json.parseToJsonElement(file.readText()) as JsonObject
            val vehicleId = "superbwarfare:$vehicleName"
            val settings = VehiclePhysicsSettings()
            val obb = root["OBB"]?.let {
                json.decodeFromJsonElement(ListSerializer(OBBInfo.serializer()), it)
            } ?: emptyList()
            val collision = obb.firstOrNull { it.part == OBB.Part.COLLISION }
            val fallbackOriginY = when (vehicleName) {
                "tom_6" -> 0.55
                "drone", "fpv_drone" -> 0.15
                else -> 1.0
            }
            val reference = collision?.position ?: Vec3(0.0, fallbackOriginY, 0.0)
            val comRef = reference.add(settings.centerOfMassOffset)
            val skeleton: VehicleSkeleton? by lazy {
                val geoFile = findModelGeoJson(vehicleName) ?: return@lazy null
                VehicleSkeleton(JsonParser.parseString(geoFile.readText()).asJsonObject, null)
            }

            val detailed = obb.any {
                it.part != OBB.Part.COLLISION && it.part != OBB.Part.WHEEL_LEFT && it.part != OBB.Part.WHEEL_RIGHT &&
                    it.part != OBB.Part.TURRET && it.turretId.isNullOrBlank() &&
                    (it.transform == null || it.transform.equals("default", true))
            }
            val rawParts = ArrayList<CollisionPart>()
            for (info in obb) {
                if (detailed && info.part == OBB.Part.COLLISION) continue
                val tf = info.transform?.lowercase() ?: "default"
                val bone = info.bone
                if (tf.startsWith("turret") || tf.startsWith("barrel") || tf.contains("weapon") ||
                    info.part == OBB.Part.TURRET || !info.turretId.isNullOrBlank() ||
                    info.part == OBB.Part.WHEEL_LEFT || info.part == OBB.Part.WHEEL_RIGHT
                ) continue
                if (bone != null && bone.contains("gear", ignoreCase = true)) continue
                if (bone != null) {
                    val cubes = skeleton?.bindCubes(bone)
                    if (!cubes.isNullOrEmpty()) {
                        for (cube in cubes) {
                            val h = cube.halfExtents
                            val c = cube.center
                            if (h.x <= 0.001 || h.y <= 0.001 || h.z <= 0.001) continue
                            val rot = Quaternionf(
                                cube.rotation.x.toFloat(), cube.rotation.y.toFloat(),
                                cube.rotation.z.toFloat(), cube.rotation.w.toFloat(),
                            ).takeIf { it.isFinite && it.lengthSquared() > 1e-6f }?.normalize() ?: Quaternionf()
                            rawParts += CollisionPart(
                                half = Vec3(h.x, h.y, h.z),
                                center = Vec3(c.x, c.y, c.z).subtract(comRef),
                                rotation = rot,
                            )
                        }
                        continue
                    }
                }
                if (info.size.x <= 0.001 || info.size.y <= 0.001 || info.size.z <= 0.001) continue
                rawParts += CollisionPart(
                    half = info.size,
                    center = info.position.subtract(comRef),
                    rotation = Quaternionf()
                        .rotateY(Math.toRadians(info.customRotate.y).toFloat())
                        .rotateX(Math.toRadians(info.customRotate.x).toFloat())
                        .rotateZ(Math.toRadians(info.customRotate.z).toFloat()),
                )
            }

            val engineName = (root["EngineType"] as JsonPrimitive).content
            val engineType = when (engineName) {
                "Helicopter" -> EngineType.HELICOPTER
                "Aircraft" -> EngineType.AIRCRAFT
                "Tom6" -> EngineType.TOM6
                "Drone" -> EngineType.DRONE
                "FpvDrone" -> EngineType.FPV_DRONE
                else -> error("Unexpected engineType $engineName for $vehicleName")
            }
            val ei = (root["EngineInfo"] as? JsonObject) ?: JsonObject(emptyMap())
            fun eiDouble(k: String, default: Double): Double =
                (ei[k] as? JsonPrimitive)?.doubleOrNull ?: default
            fun eiBool(k: String, default: Boolean): Boolean =
                (ei[k] as? JsonPrimitive)?.booleanOrNull ?: default

            val compat = (root["TerrainCompat"] as? JsonArray)?.map { el ->
                val arr = el as JsonArray
                Vec3(
                    (arr[0] as JsonPrimitive).content.toDouble(),
                    (arr[1] as JsonPrimitive).content.toDouble(),
                    (arr[2] as JsonPrimitive).content.toDouble(),
                )
            } ?: emptyList()

            val rawMassKg = AirVehicleSpecResolver.massKg((root["Mass"] as JsonPrimitive).floatOrNull ?: 1f)
            val authoredMassKg = if (engineType == EngineType.DRONE || engineType == EngineType.FPV_DRONE) {
                kotlin.math.max(rawMassKg, 2.0f)
            } else rawMassKg

            val source = AirResolverSource(
                vehicleId = vehicleId,
                engineType = engineType,
                terrainCompat = compat,
                collisionInfo = collision,
                settings = settings,
                authoredMassKg = authoredMassKg,
                rawHullParts = rawParts,
                fallbackOriginY = fallbackOriginY,
                hasGear = eiBool("HasGear", true),
                gearRotateAngleDeg = 85.0,
                pitchSpeed = eiDouble("PitchSpeed", 1.0),
                yawSpeed = eiDouble("YawSpeed", 1.0),
                rollSpeed = eiDouble("RollSpeed", 1.0),
                liftSpeed = eiDouble("LiftSpeed", 1.0),
                speedRate = eiDouble("SpeedRate", eiDouble("Speed", 1.0)),
                resistance = eiDouble("Resistance", 1.0),
                clampPitchDeg = eiDouble("ClampPitch", if (engineType == EngineType.DRONE) 30.0 else 514.0),
                clampRollDeg = eiDouble("ClampRoll", if (engineType == EngineType.DRONE) 30.0 else 514.0),
                hasStukaSound = eiBool("HasStukaSound", false),
            )
            val airSpec = checkNotNull(AirVehicleSpecResolver.resolve(source)) {
                "Expected AirVehicleSpecResolver to resolve $vehicleId"
            }
            val finalParts = AirVehicleSpecResolver.finalizeAirHullParts(rawParts, airSpec)
            val massPlan = VehicleMassPlan.air(
                totalMassKg = authoredMassKg,
                anchored = false,
                gearStations = airSpec.gearStations.size,
                gearMassFraction = airSpec.gearMassFraction,
                turret = null,
                barrel = null,
                articulationEnabled = false,
                articulationMassFraction = 0f,
            )
            return ResolvedAirBundle(vehicleId, airSpec, finalParts, massPlan, settings)
        }

        private fun findModelGeoJson(name: String): File? {
            val candidates = listOf(
                File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$name.geo.json"),
                File("../src/main/resources/assets/superbwarfare/models/bedrock/vehicle/$name.geo.json"),
            )
            return candidates.firstOrNull { it.isFile }
        }

        private fun findVehicleJson(name: String): File {
            val candidates = listOf(
                File("src/main/resources/data/superbwarfare/sbw/vehicles/$name.json"),
                File("../src/main/resources/data/superbwarfare/sbw/vehicles/$name.json"),
            )
            return candidates.firstOrNull { it.isFile }
                ?: error("Cannot find $name.json from ${File(".").absolutePath}")
        }
    }

    /**
     * 60 Hz 真 MultiBodySpace 空中多体试验台：直接使用生产级 [LandingGearAssembly] 与 [AirFlightDynamics]。
     */
    internal class NativeAirTestRig(
        val bundle: ResolvedAirBundle,
        val dynamics: AirFlightDynamics = PassiveAirFlightDynamics(bundle.spec),
        spawnOriginY: Double = 1.0,
        initialVelocity: Vec3 = Vec3.ZERO,
        initialPitchRad: Float = 0f,
        initialRollRad: Float = 0f,
    ) : AutoCloseable {
        val dt = 1.0 / 60.0
        val space: MultiBodySpace
        val tree: MultiBody
        val chassis: MultiBodyCollider
        val landingGear: LandingGearAssembly
        val queries: MultiBodyQueries
        val floor: PhysicsRigidBody
        val attachments = ArrayDeque<AutoCloseable>()
        val colliderById = HashMap<Long, PhysicsCollisionObject>()

        val ctx = AirStepContext().apply {
            massKg = bundle.massPlan.totalMassKg.toDouble()
            gravity = bundle.settings.gravity
        }
        val out = AirWrenchOutput()

        private val sweepShape = SphereCollisionShape(
            min(
                0.75f,
                max(
                    0.22f,
                    min(
                        bundle.spec.chassisHalfExtents.x.toFloat(),
                        min(bundle.spec.chassisHalfExtents.y.toFloat(), bundle.spec.chassisHalfExtents.z.toFloat()),
                    ) * 0.6f,
                ),
            ),
        )
        private val tmpVel = Vector3f()
        private val tmpPos = Vector3f()
        private val tmpAngVel = Vector3f()
        private val tmpQuatJme = Quaternion()
        private val tmpQuatJoml = Quaternionf()
        private val tmpRayHits = ArrayList<PhysicsRayTestResult>(4)

        init {
            val spec = bundle.spec
            landingGear = LandingGearAssembly(
                nominalStepSeconds = dt,
                host = null,
                spec = spec,
                massPlan = bundle.massPlan,
                gravity = bundle.settings.gravity,
            )

            space = object : MultiBodySpace(
                Vector3f(-1200f, -200f, -1200f),
                Vector3f(1200f, 1200f, 1200f),
                PhysicsSpace.BroadphaseType.DBVT,
            ) {
                override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
                    if (a == null || b == null || (a.isStatic && b.isStatic)) return false
                    val maskOk = (a.collisionGroup and b.collideWithGroups) != 0 ||
                        (b.collisionGroup and a.collideWithGroups) != 0
                    if (!maskOk) return false
                    // 同一棵树上的部件之间不互撞
                    return !(colliderById.containsKey(a.nativeId()) && colliderById.containsKey(b.nativeId()))
                }

                override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                    landingGear.handlePreSolverContact(a, b, pointId)
                    return true
                }

                override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                    landingGear.handlePreSolverContact(a, b, pointId)
                }
            }
            space.setGravity(Vector3f(0f, -bundle.settings.gravity.toFloat(), 0f))
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)

            val floorShape = BoxCollisionShape(1000f, 1f, 1000f).apply { margin = 0.001f }
            floor = PhysicsRigidBody(floorShape, 0f).apply {
                collisionGroup = CollisionGroups.DRIVABLE
                setCollideWithGroups(CollisionGroups.NONE)
                friction = 0.6f
                restitution = 0f
                setPhysicsLocation(Vector3f(0f, -1f, 0f))
            }
            space.addCollisionObject(floor)

            val links = ArrayList<MultiBodyDefinition.Link>()
            landingGear.appendLinks(links, -1, spec.bodyLocalCenter)
            val hullShape = checkNotNull(compoundBoxShape(bundle.hullParts)) { "Hull compound shape null" }
            val rawMat = linkMaterial(hullShape, bundle.massPlan.chassisMassKg)
            val safeInertia = AirVehicleTreeRuntime.clampPositiveInertia(
                rawMat.inertia(),
                bundle.massPlan.chassisMassKg.toDouble(),
                spec.chassisHalfExtents,
            )
            ctx.inertiaLocal.set(safeInertia.x().toFloat(), safeInertia.y().toFloat(), safeInertia.z().toFloat())

            val def = MultiBodyDefinition(
                MultiBodyDefinition.Material(bundle.massPlan.chassisMassKg.toDouble(), safeInertia),
                false,
                false,
                links,
            )
            tree = def.create(0.0, 0.0)

            val spawnRot = Quaternionf().rotationYXZ(0f, initialPitchRad, initialRollRad).normalize()
            val center = Vec3(0.0, spawnOriginY, 0.0)
                .add(spec.bodyLocalCenter.let { spawnRot.rotate(it) })
            MultiBodyInitialState.initialize(
                tree,
                center.toArticulation(),
                Rotation3d(spawnRot.x.toDouble(), spawnRot.y.toDouble(), spawnRot.z.toDouble(), spawnRot.w.toDouble()),
                initialVelocity.toArticulation(),
                Vector3d.ZERO,
                DoubleArray(tree.countPositionVariables()),
                DoubleArray(tree.countDofs()),
            )

            chassis = tree.addBaseCollider(hullShape).apply {
                collisionGroup = CollisionGroups.CHASSIS
                setCollideWithGroups(AirVehicleTreeRuntime.AIR_BODY_MASK)
                friction = if (spec.gearLayout == LandingGearLayout.SKID) 0.22f else 0.45f
                restitution = 0f
            }
            colliderById[chassis.nativeId()] = chassis
            landingGear.attachColliders(tree, chassis)
            for (i in 0 until tree.countDofs()) {
                // 全部起落架关联 collider
            }
            for (linkIdx in 0 until links.size) {
                val c = tree.getLink(linkIdx).collider
                if (c != null) colliderById[c.nativeId()] = c
            }

            space.addMultiBody(tree)
            queries = MultiBodyQueries(space, tree)
            attachments.addLast(queries)
            landingGear.bind(space, tree, attachments)
            dynamics.reset()
        }

        fun step(input: AirControlInput = AirControlInput()) {
            tree.clearForcesAndTorques()
            chassis.activate(true)
            chassis.getPhysicsLocation(tmpPos)
            chassis.getPhysicsRotation(tmpQuatJme)
            tree.baseVelocity(tmpVel)
            tree.baseAngularVelocity(tmpAngVel)
            tmpQuatJoml.set(tmpQuatJme.x, tmpQuatJme.y, tmpQuatJme.z, tmpQuatJme.w).normalize()

            ctx.dtSeconds = dt
            ctx.worldPosition.set(tmpPos.x, tmpPos.y, tmpPos.z)
            ctx.worldRotation.set(tmpQuatJoml)
            ctx.worldVelocity.set(tmpVel.x, tmpVel.y, tmpVel.z)
            ctx.worldAngularVelocity.set(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)

            val localV = org.joml.Vector3f(tmpVel.x, tmpVel.y, tmpVel.z)
            tmpQuatJoml.transformInverse(localV)
            ctx.localVelocity.set(localV)

            val localW = org.joml.Vector3f(tmpAngVel.x, tmpAngVel.y, tmpAngVel.z)
            tmpQuatJoml.transformInverse(localW)
            ctx.localAngularVelocity.set(localW)

            ctx.grounded = landingGear.supported
            ctx.weightOnWheelsRatio = landingGear.weightOnWheelsRatio
            ctx.gearDeploy = landingGear.gearDeploy
            ctx.radarAltitudeM = measureRayAltitude(tmpPos)
            ctx.unloadedChunkAhead = false

            ctx.input.setFrom(input)

            dynamics.step(ctx, out)
            if (out.forceWorld.isFinite) tree.addBaseForce(Vector3f(out.forceWorld.x, out.forceWorld.y, out.forceWorld.z))
            if (out.torqueWorld.isFinite) tree.addBaseTorque(Vector3f(out.torqueWorld.x, out.torqueWorld.y, out.torqueWorld.z))

            val positions = queries.jointPositions()
            val velocities = queries.jointVelocities()
            val steerCmd = ctx.input.wheelSteering()
            landingGear.prepare(
                query = queries,
                positions = positions,
                velocities = velocities,
                dt = dt,
                forwardSpeedMps = ctx.localVelocity.z.toDouble(),
                steeringInput = steerCmd,
                brakeInput = ctx.input.brakeInput || !ctx.input.hasPilot,
                requestedGearUp = ctx.input.gearUpCommanded,
            )

            // Sweep tunnel guard
            val speed = tmpVel.length().toDouble()
            if (speed * dt > 0.65) {
                val from = Vector3f(tmpPos)
                val to = Vector3f(
                    tmpPos.x + (tmpVel.x * dt).toFloat(),
                    tmpPos.y + (tmpVel.y * dt).toFloat(),
                    tmpPos.z + (tmpVel.z * dt).toFloat(),
                )
                val hit = sweepBody(space, sweepShape, from, to, tmpQuatJme, chassis, CollisionGroups.DRIVABLE)
                if (hit != null && hit.hitFraction < 0.96f) {
                    val hn = Vector3f()
                    hit.getHitNormalLocal(hn)
                    val hnLen = hn.length()
                    if (hnLen > 1e-5f) {
                        hn.multLocal(1f / hnLen)
                        val closing = -tmpVel.dot(hn).toDouble()
                        val maxClosing = (hit.hitFraction * speed * dt + 0.08) / dt
                        if (closing > maxClosing) {
                            val diff = (closing - maxClosing).toFloat()
                            tmpVel.addLocal(hn.mult(diff))
                            tree.setBaseVelocity(tmpVel)
                        }
                    }
                }
            }

            MultiBodySteps.step60(space, StepFlag.contactConceived or StepFlag.contactProcessed)

            val normalVec = Vector3f()
            for (manifoldId in space.listManifoldIds()) {
                val bodyAId = PersistentManifolds.getBodyAId(manifoldId)
                val bodyBId = PersistentManifolds.getBodyBId(manifoldId)
                val colA = colliderById[bodyAId]
                val colB = colliderById[bodyBId]
                if (colA == null && colB == null) continue
                for (pointId in PersistentManifolds.listPointIds(manifoldId)) {
                    val imp = ManifoldPoints.getAppliedImpulse(pointId).toDouble()
                    if (imp <= 0.0) continue
                    ManifoldPoints.getNormalWorldOnB(pointId, normalVec)
                    if (colA != null) {
                        landingGear.handleResolvedContact(colA, Vec3(normalVec.x.toDouble(), normalVec.y.toDouble(), normalVec.z.toDouble()), imp)
                    }
                    if (colB != null) {
                        landingGear.handleResolvedContact(colB, Vec3(-normalVec.x.toDouble(), -normalVec.y.toDouble(), -normalVec.z.toDouble()), imp)
                    }
                }
            }
            landingGear.afterSolve(dt, queries)
        }

        private fun measureRayAltitude(pos: Vector3f): Double {
            tmpRayHits.clear()
            val bottom = bundle.spec.chassisHalfExtents.y.toFloat() * 0.5f
            space.rayTest(
                Vector3f(pos.x, pos.y - bottom, pos.z),
                Vector3f(pos.x, pos.y - bottom - 35f, pos.z),
                tmpRayHits,
            )
            var minF = 1f
            var hitAny = false
            for (h in tmpRayHits) {
                if (h.collisionObject === chassis || colliderById.containsKey(h.collisionObject.nativeId())) continue
                if (h.hitFraction < minF) {
                    minF = h.hitFraction
                    hitAny = true
                }
            }
            return if (hitAny) (minF * 35f).toDouble() else 35.0
        }

        fun position(): Vec3 {
            val base = queries.point(MultiBodyQueries.Point(-1, Vector3d.ZERO))
            val q = rotation()
            return base.position().toMinecraft().subtract(q.rotate(bundle.spec.bodyLocalCenter))
        }

        fun velocity(): Vec3 = queries.point(MultiBodyQueries.Point(-1, Vector3d.ZERO)).velocity().toMinecraft()

        fun angularVelocity(): Vec3 {
            val w = Vector3f()
            tree.baseAngularVelocity(w)
            return Vec3(w.x.toDouble(), w.y.toDouble(), w.z.toDouble())
        }

        fun rotation(): Quaternionf {
            val q = Quaternion()
            chassis.getPhysicsRotation(q)
            return q.joml().normalize()
        }

        override fun close() {
            while (attachments.isNotEmpty()) attachments.removeLast().close()
            landingGear.unbind()
            landingGear.closeColliders()
            space.removeMultiBody(tree)
            space.removeCollisionObject(floor)
            space.destroy()
        }
    }

    @Test
    fun allEightAirVehiclesParseCloseAndClipHullWithoutHardcodedExceptions() {
        val ids = listOf("ah_6", "mi_28", "a_10a", "ac_130h", "ju_87", "kv_16", "tom_6")
        val bundles = ids.associateWith { loadFromResources(it) }

        for ((name, bundle) in bundles) {
            assertTrue(bundle.massPlan.valid, "$name mass plan failed: ${bundle.massPlan.problems}")
            assertTrue(bundle.massPlan.closes(), "$name mass plan does not close")
            assertTrue(bundle.hullParts.isNotEmpty(), "$name hull parts must be non-empty")
            assertTrue(bundle.spec.aero.wingAreaM2 > 0.0, "$name wingArea must be positive")
        }

        // AH-6: 直升机 + 双滑撬
        val ah6 = bundles.getValue("ah_6")
        assertEquals(AirCraftKind.HELICOPTER, ah6.spec.kind)
        assertEquals(LandingGearLayout.SKID, ah6.spec.gearLayout)
        assertEquals(2, ah6.spec.skidFeet.size)
        assertEquals(0, ah6.spec.gearStations.size)

        // MI-28: 直升机 + 固定后三点（含尾轮）
        val mi28 = bundles.getValue("mi_28")
        assertEquals(AirCraftKind.HELICOPTER, mi28.spec.kind)
        assertEquals(LandingGearLayout.FIXED_WHEEL, mi28.spec.gearLayout)
        assertEquals(3, mi28.spec.gearStations.size)
        assertTrue(mi28.spec.gearStations.any { it.role == GearWheelRole.TAIL })

        // AC-130H / A-10A: 收放前三点
        for (jetName in listOf("a_10a", "ac_130h")) {
            val jet = bundles.getValue(jetName)
            assertEquals(AirCraftKind.FIXED_WING, jet.spec.kind)
            assertEquals(LandingGearLayout.RETRACTABLE_WHEEL, jet.spec.gearLayout)
            assertEquals(3, jet.spec.gearStations.size)
            assertTrue(jet.spec.gearStations.any { it.role == GearWheelRole.NOSE })
        }
        assertTrue(bundles.getValue("ac_130h").spec.aero.wingSpanM > 50.0, "AC-130H full span ~56m")

        // Ju-87: 后三点固定轮，原本下垂到 -0.5 的轮兜 OBB 已被自动上抬至轮毂上方
        val ju87 = bundles.getValue("ju_87")
        assertEquals(LandingGearLayout.FIXED_WHEEL, ju87.spec.gearLayout)
        assertTrue(ju87.spec.gearStations.any { it.role == GearWheelRole.TAIL })
        val ju87FootMinY = ju87.hullParts.minOf { part ->
            (part.center.y - part.half.y) + ju87.spec.bodyLocalCenter.y
        }
        assertTrue(ju87FootMinY >= 0.25, "Ju-87 clipped wheel-pant minY=$ju87FootMinY must clear wheel bottoms")

        // TOM-6: 迷你超轻机 + 视线跟随 + 唯一碰撞盒底抬升留足起落架行程
        val tom6 = bundles.getValue("tom_6")
        assertEquals(FlightControlScheme.FOLLOW_LOOK, tom6.spec.controlScheme)
        assertEquals(LandingGearLayout.FIXED_WHEEL, tom6.spec.gearLayout)
        assertEquals(4, tom6.spec.gearStations.size)
        val tom6FootMinY = tom6.hullParts.minOf { part ->
            (part.center.y - part.half.y) + tom6.spec.bodyLocalCenter.y
        }
        assertTrue(tom6FootMinY >= 0.08, "TOM-6 minY=$tom6FootMinY must leave clearance for landing wheels")
    }

    @Test
    fun allEightAirVehiclesDropAndSettleCleanlyOnLandingGearAndSkidsAt60Hz() {
        val ids = listOf("ah_6", "mi_28", "a_10a", "ac_130h", "ju_87", "kv_16", "tom_6")
        for (name in ids) {
            val bundle = loadFromResources(name)
            NativeAirTestRig(bundle, spawnOriginY = 0.8).use { rig ->
                repeat(240) { rig.step() }

                val pos = rig.position()
                val vel = rig.velocity()
                val ang = rig.angularVelocity()
                val att = AttitudeIndicators.fromQuaternion(rig.rotation())

                val hasElevatedTailWheel = bundle.spec.gearStations.any { it.role == GearWheelRole.TAIL }
                val minOriginY = if (hasElevatedTailWheel) -0.55 else -0.35
                assertTrue(rig.landingGear.supported, "$name must rest supported on floor")
                assertTrue(pos.y > minOriginY && pos.y < 0.45, "$name vertical rest origin y=${pos.y} drifted abnormally")
                assertTrue(abs(vel.y) < 0.12, "$name residual vertical velocity ${vel.y} too large")
                assertTrue(vel.horizontalDistance() < 0.25, "$name residual horizontal creep ${vel.horizontalDistance()} too large")
                assertTrue(ang.length() < 0.12, "$name residual angular spin ${ang.length()} too large")
                assertTrue(att.uprightness > 0.90f, "$name tipped over during drop: uprightness=${att.uprightness}")

                // 后三点构型应呈现真实的机头上扬静停倾角，滑撬与前三点构型必须水平停稳
                if (name == "ju_87" || name == "mi_28") {
                    assertTrue(att.pitchDeg in -14.0f..-2.0f, "$name tail-dragger should sit nose-up (pitchDeg=${att.pitchDeg})")
                } else {
                    assertTrue(abs(att.pitchDeg) < 3.5f, "$name should settle nearly level, got pitchDeg=${att.pitchDeg}")
                }
            }
        }
    }

    @Test
    fun retractableGearTucksWheelsInFlightBlocksRetractOnGroundAndRestoresWhenExtended() {
        val bundle = loadFromResources("a_10a")
        // 高空落下过程先验证 WOW 拒收保护与空中收放切换：在 32 m 上空有 > 2.5 s 坠落窗口足够收轮完毕
        NativeAirTestRig(bundle, spawnOriginY = 32.0).use { rig ->
            val gearUp = AirControlInput(hasPilot = true, engineActive = true, gearUpCommanded = true)
            repeat(150) { rig.step(gearUp) }

            assertTrue(rig.landingGear.gearDeploy < 0.05, "Gear must finish retracting while airborne: ${rig.landingGear.gearDeploy}")
            assertFalse(rig.landingGear.supported, "Retracted wheel colliders must not count as gear WOW")

            // 继续下落后以机腹直接落到地板上
            repeat(120) { rig.step(gearUp) }
            val bellyPos = rig.position()
            // A-10A 机腹净高 ~1.17 m，收轮落回地面时机身原点会比轮停姿低 ~1.0 m
            assertTrue(bellyPos.y < -0.5, "With retracted gear A-10A belly rests directly on floor (originY=${bellyPos.y})")

            // 地面放回起落架，缓冲支柱重新把机腹顶起并进入地面 WOW 保护状态
            val gearDown = AirControlInput(hasPilot = true, engineActive = true, gearUpCommanded = false)
            repeat(180) { rig.step(gearDown) }
            assertTrue(rig.landingGear.gearDeploy > 0.95, "Gear must re-extend")
            assertTrue(rig.landingGear.supported, "Extended gear must support A-10A on ground")

            // 停在地面时再次试图收起起落架，应被 WOW 安全联锁拦截拒收
            repeat(30) { rig.step(gearUp) }
            assertTrue(rig.landingGear.gearDeploy > 0.95, "WOW interlock must block retracting gear on ground")
        }
    }
}

private fun Quaternionf.rotate(v: Vec3): Vec3 {
    val out = org.joml.Vector3f(v.x.toFloat(), v.y.toFloat(), v.z.toFloat())
    transform(out)
    return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
}
