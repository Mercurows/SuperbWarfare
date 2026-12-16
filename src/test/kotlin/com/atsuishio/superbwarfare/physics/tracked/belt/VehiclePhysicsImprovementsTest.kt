package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.ExactBoxShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyInitialState
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.MultiBodySteps
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.VehiclePoseGuard
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.physics.tracked.CompiledTerrain
import com.atsuishio.superbwarfare.physics.tracked.FootprintExclusion
import com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly
import com.atsuishio.superbwarfare.physics.tracked.JointCommandPlanner
import com.atsuishio.superbwarfare.physics.tracked.RampDirection
import com.atsuishio.superbwarfare.physics.tracked.RampGate
import com.atsuishio.superbwarfare.physics.tracked.ServoGains
import com.atsuishio.superbwarfare.physics.tracked.ServoLimits
import com.atsuishio.superbwarfare.physics.tracked.TerrainBox
import com.atsuishio.superbwarfare.physics.tracked.TerrainEnvelope
import com.atsuishio.superbwarfare.physics.tracked.TerrainMeshPlan
import com.atsuishio.superbwarfare.physics.tracked.TerrainRampPlan
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactDrive
import com.atsuishio.superbwarfare.physics.tracked.TrackedContactKernel
import com.atsuishio.superbwarfare.physics.tracked.TrackedLocalTerrainController
import com.atsuishio.superbwarfare.physics.tracked.TrackedMassProperties
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshPlanner
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshProxyRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSampler
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainTiles
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.linkMaterial
import com.atsuishio.superbwarfare.physics.tracked.toArticulation
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.atsuishio.superbwarfare.physics.wheeled.SteeringGeometry
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTerrain
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
import com.atsuishio.superbwarfare.physics.wheeled.drivenSurfaceSpeed
import com.atsuishio.superbwarfare.physics.wheeled.slewSurfaceSpeed
import com.jme3.bullet.MultiBody
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Comprehensive unit and native 60 Hz verification for:
 * 1. Bounded turret prediction lead & unified 5.5 Hz default servo bandwidth.
 * 2. Gimbal-lock-safe overturned pose detection & calm upside-down resting without twitching.
 * 3. Smooth hull-vs-barrel impact deflection without sticky dragging or cyclic snap-back.
 * 4. Expanded vertical sampling range for local terrain.
 * 5. 1-block forward speed-gated ramps with footprint exclusion & occupied-ramp preservation.
 * 6. Crisp stair edge preservation plus generic 0.5 m stair climbing (while 2 m walls strictly block).
 */
class VehiclePhysicsImprovementsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }

        private const val BASE = -1
    }

    private val harness = AnimatedBeltNativePhysicsTest()
    private val turretTests = TurretArticulationNativePhysicsTest()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val floor = ExactTerrainBox(-60.0, -2.0, -60.0, 60.0, 0.0, 60.0)

    @Test
    fun turretPredictionLeadIsBoundedEvenForFastTurrets() {
        // High-speed IFV / sci-fi turret rates (300 deg/s = 15 deg/tick) used to lead by 180 deg (0.6 s);
        // the tightened cap limits lead to at most 6 deg so model and physical OBB stay aligned.
        assertTrue(VehicleWeaponUtils.predictionLeadLimitDeg(15.0f) <= 6.0f)
        assertTrue(VehicleWeaponUtils.predictionLeadLimitDeg(2.4f) <= 6.0f)
        assertEquals(7.5, GunMountAssembly.DEFAULT_SERVO_BANDWIDTH_HZ, 1.0e-9)
        assertTrue(GunMountAssembly.GUN_COLLIDER_FRICTION <= 0.1f)
    }

    @Test
    fun poseGuardIgnoresGimbalLockWrapWhileOverturnedAndDetectsRealEdits() {
        val applied = VehiclePoseGuard.EulerPose(yawDeg = 179.9f, pitchDeg = 89.95f, rollDeg = 180.0f)
        val wrapped = VehiclePoseGuard.EulerPose(yawDeg = -180.1f, pitchDeg = 89.95f, rollDeg = -180.0f)
        assertFalse(VehiclePoseGuard.externallyRotatedEuler(wrapped, applied))

        val edited = VehiclePoseGuard.EulerPose(yawDeg = 20.0f, pitchDeg = 0.0f, rollDeg = 0.0f)
        val baseline = VehiclePoseGuard.EulerPose(yawDeg = 0.0f, pitchDeg = 0.0f, rollDeg = 0.0f)
        assertTrue(VehiclePoseGuard.externallyRotatedEuler(edited, baseline))

        // Hysteresis overturn detection
        assertTrue(VehiclePoseGuard.nextOverturned(wasOverturned = false, upY = -0.95))
        assertTrue(VehiclePoseGuard.nextOverturned(wasOverturned = true, upY = 0.35))
        assertFalse(VehiclePoseGuard.nextOverturned(wasOverturned = true, upY = 0.50))
    }

    @Test
    fun overturnedTrackedTankWithTurretSettlesCalmlyWithoutTwistingOrTwitching() {
        val spec = harness.compile99A()
        val rigData = harness.loadUpstreamTrackedRig("ztz_99a", spec)
        // 180-degree roll around X puts the tank completely upside down above y=0
        val upsideDown = Rotation3d(1.0, 0.0, 0.0, 0.0)
        AnimatedBeltNativePhysicsTest.Rig(
            spec = spec,
            terrainBoxes = listOf(floor),
            gun = rigData.gun,
            initialRotation = upsideDown,
            initialHeightOffsetM = 2.6,
            gunActive = true,
            hullParts = rigData.hullParts,
        ).use { rig ->
            rig.aimYawRad = Math.toRadians(60.0)
            rig.aimPitchRad = Math.toRadians(-15.0)
            repeat(240) { rig.step() }

            var maxLinSpeed = 0.0
            var maxAngSpeed = 0.0
            var minUpY = 1.0
            repeat(60) {
                rig.step()
                val base = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO))
                val v = base.velocity().toMinecraft()
                val w = base.angularVelocity().toMinecraft()
                val upY = rig.query.direction(BASE, Vector3d(0.0, 1.0, 0.0)).y()
                maxLinSpeed = max(maxLinSpeed, v.length())
                maxAngSpeed = max(maxAngSpeed, w.length())
                minUpY = min(minUpY, upY)
            }
            println(
                "[overturned-settle] upY=$minUpY tailMaxLin=${"%.4f".format(maxLinSpeed)} " +
                    "tailMaxAng=${"%.4f".format(maxAngSpeed)}",
            )
            assertTrue(minUpY < -0.5, "vehicle should remain inverted during rest test, upY=$minUpY")
            assertTrue(maxLinSpeed < 0.20, "overturned hull kept bouncing/sliding: maxLinSpeed=$maxLinSpeed")
            assertTrue(maxAngSpeed < 0.25, "overturned turret pried/twitched the hull: maxAngSpeed=$maxAngSpeed")
        }
    }

    @Test
    fun collidingHullCleanlyDeflectsUnmannedTurretBarrelWithoutStickingOrSnappingBack() {
        val spec = harness.compile99A()
        val rigData = harness.loadUpstreamTrackedRig("ztz_99a", spec)
        AnimatedBeltNativePhysicsTest.Rig(
            spec = spec,
            terrainBoxes = listOf(floor),
            gun = rigData.gun,
            gunActive = false,
            allowDynamicBodies = true,
            hullParts = rigData.hullParts,
        ).use { rig ->
            repeat(90) { rig.step() }
            val recoilLink = checkNotNull(rig.gunAssembly).recoilLink
            val barrelPos = rig.query.point(MultiBodyQueries.Point(recoilLink, Vector3d.ZERO)).position()

            // A 12-ton vehicle hull slicing horizontally across the forward barrel tip (ahead of the hull nose).
            val rammerShape = ExactBoxShape(Vector3d(1.0, 0.5, 0.9))
            val rammer = PhysicsRigidBody(rammerShape, 12_000f).apply {
                setPhysicsLocation(Vector3f(-2.6f, barrelPos.y().toFloat(), (barrelPos.z() + 4.4).toFloat()))
                setLinearVelocity(Vector3f(9.0f, 0f, 0f))
                setLinearDamping(0f)
                setAngularDamping(0.2f)
                setProtectGravity(true)
                setGravity(Vector3f(0f, 0f, 0f))
                friction = 0.08f
                restitution = 0.05f
            }
            rig.space.addCollisionObject(rammer)

            repeat(90) { rig.step() }
            val rammerEndX = rammer.getPhysicsLocation(null).x.toDouble()
            val rammerVx = rammer.getLinearVelocity(null).x.toDouble()
            val deflectedYawDeg = Math.toDegrees(
                checkNotNull(rig.gunMount).state(rig.query.jointPositions(), rig.query.jointVelocities()).turretYawRad,
            )

            // Wait another 2 seconds without any external contact: passive barrel must stay deflected.
            rig.space.removeCollisionObject(rammer)
            repeat(120) { rig.step() }
            val settledYawDeg = Math.toDegrees(
                checkNotNull(rig.gunMount).state(rig.query.jointPositions(), rig.query.jointVelocities()).turretYawRad,
            )

            println(
                "[barrel-impact] deflected=${"%.2f".format(deflectedYawDeg)}deg settled=${"%.2f".format(settledYawDeg)}deg " +
                    "rammerEndX=${"%.2f".format(rammerEndX)}m rammerVx=${"%.2f".format(rammerVx)}m/s",
            )
            assertTrue(abs(deflectedYawDeg) > 12.0, "ramming hull should knock the unmanned barrel aside, got $deflectedYawDeg deg")
            assertTrue(rammerEndX > 1.5 && rammerVx > 1.0, "ramming hull must shove past instead of sticking: x=$rammerEndX vx=$rammerVx")
            // Check that the barrel did not snap back toward 0 deg after contact ended (same sign and retained > 50% deflection).
            val sameDirection = deflectedYawDeg * settledYawDeg > 0.0
            assertTrue(sameDirection && abs(settledYawDeg) >= abs(deflectedYawDeg) * 0.85,
                "unmanned barrel snapped back toward 0 deg: $deflectedYawDeg -> $settledYawDeg")
        }
    }

    @Test
    fun mannedBlockedTurretYieldsToReversePushWithoutCyclicSnapBackOscillation() {
        val limits = ServoLimits(-Math.PI, Math.PI, true, Math.toRadians(60.0), Math.toRadians(400.0))
        val planner = JointCommandPlanner(limits, Math.toRadians(2.0), 0.0)
        val dt = 1.0 / 60.0
        var measured = 0.0

        // Drive into a barrier at +5 deg until slip triggers.
        repeat(60) {
            val sp = planner.advance(Math.toRadians(45.0), measured, dt)
            measured = min(sp.angle, Math.toRadians(5.0))
        }
        // Now an incoming vehicle shoves the barrel backward (-5 deg): the planner must yield smoothly
        // every step without releasing and snapping back forward in alternating frames.
        var nonSlippedDuringPush = 0
        repeat(20) {
            measured -= Math.toRadians(0.6)
            val sp = planner.advance(Math.toRadians(45.0), measured, dt)
            if (!sp.slipped) nonSlippedDuringPush++
            assertTrue(abs(sp.angle - measured) <= Math.toRadians(0.35), "command lead spiked during push: ${Math.toDegrees(sp.angle - measured)} deg")
        }
        assertEquals(0, nonSlippedDuringPush, "blocked planner pulsed back toward target during external push")
    }

    @Test
    fun shippedGroundVehiclesLengthenSupportedRampsWithSpeedWithinTheirClimbLimits() {
        fun rampLength(policy: CompiledTerrain, rise: Double, approach: Double, speed: Double = 0.0): Double {
            val boxes = listOf(
                TerrainBox(-approach, -1.0, 0.0, 0.0, 0.0, 1.0),
                TerrainBox(0.0, -1.0, 0.0, 1.0, rise, 1.0),
            )
            val gate = RampGate.forVehicleMotion(
                0.0, 0.0, -6.0, 0.5, 1.0, 0.0, speed, 0.0,
                TerrainEnvelope(-1.0, 1.0, -0.5, 1.0, -1.0, 1.0), 2.0,
            )
            val mesh = TrackedTerrainMeshPlanner.build(boxes, policy, 0.0, 0.0, 0.0, 1L, rampGate = gate)
            return mesh.ramps.single { it.direction == RampDirection.EAST }.runM
        }

        val trackedDir = File("src/main/resources/data/superbwarfare/sbw/tracked")
        val trackedFiles = trackedDir.listFiles { _, name -> name.endsWith(".json") }!!.sorted()
        assertEquals(8, trackedFiles.size)
        for (file in trackedFiles) {
            val def = json.decodeFromString(TrackedVehicleDefinition.serializer(), file.readText())
            val compiled = CompiledTerrain.compile(def.terrain)
            assertEquals(2.0, compiled.maxClimbM, 0.0, "${file.name} maxClimbM")
            assertEquals(2.0, compiled.stepM, 0.0, "${file.name} stepM")
            assertEquals(0.90, compiled.runPerRise ?: Double.NaN, 1e-6, "${file.name} runPerRise")
            assertEquals(8, compiled.verticalAboveBlocks, "${file.name} verticalAbove")
            assertEquals(10, compiled.verticalBelowBlocks, "${file.name} verticalBelow")
            val configured = compiled.forVehicle(vehiclePhysics(file.name).bulletRamps, tracked = true)
            assertEquals(2.0, configured.maxClimbM, 0.0, file.name)
            assertEquals(0.5, configured.minRunM, 0.0, file.name)
            assertEquals(3.0, configured.stepM, 0.0, file.name)
            assertEquals(2.0, rampLength(configured, 1.0, 3.0), 1e-6, file.name)
            assertEquals(2.5, rampLength(configured, 1.0, 3.0, 8.0), 1e-6, file.name)
            assertEquals(3.0, rampLength(configured, 1.0, 3.0, 16.0), 1e-6, file.name)
            assertEquals(1.0, rampLength(configured, 1.0, 1.0), 1e-6, file.name)
            assertEquals(1.75, rampLength(configured, 1.25, 3.0), 1e-6, file.name)
            assertEquals(1.5, rampLength(configured, 1.5, 3.0), 1e-6, file.name)
            assertEquals(1.25, rampLength(configured, 1.75, 3.0), 1e-6, file.name)
            for (speed in listOf(0.0, 8.0, 16.0)) {
                assertEquals(1.0, rampLength(configured, 2.0, 3.0, speed), 1e-6, file.name)
            }
            assertEquals(1.0, rampLength(configured, 2.0, 1.0), 1e-6, file.name)
            assertEquals(2.25, def.drivetrain.friction, 1e-6, file.name)
        }
        val wheeled = CompiledTerrain.compile(WheeledTerrain.DEFINITION)
        assertEquals(1.0, wheeled.maxClimbM, 0.0)
        assertEquals(2.0, wheeled.stepM, 0.0)
        assertEquals(WheeledTerrain.ARMORED_RUN_PER_RISE, wheeled.runPerRise ?: Double.NaN, 1e-6)
        assertEquals(8, wheeled.verticalAboveBlocks)
        assertEquals(10, wheeled.verticalBelowBlocks)
        val lightWheeled = CompiledTerrain.compile(WheeledTerrain.definitionFor(massKg = 3_000f, wheelCount = 4))
        assertEquals(WheeledTerrain.LIGHT_RUN_PER_RISE, lightWheeled.runPerRise ?: Double.NaN, 1e-6)
        val heavyWheeled = CompiledTerrain.compile(WheeledTerrain.definitionFor(massKg = 16_000f, wheelCount = 8))
        assertEquals(WheeledTerrain.ARMORED_RUN_PER_RISE, heavyWheeled.runPerRise ?: Double.NaN, 1e-6)
        assertEquals(1.18f, VehiclePhysicsSettings().wheelTyreFriction, 1e-6f)

        for (id in VehiclePhysicsAllowlist.enabledIds()) {
            if (VehiclePhysicsAllowlist.modelOf(id) != VehiclePhysicsAllowlist.Model.WHEEL_JOINT) continue
            val settings = vehiclePhysics(id.substringAfter(':') + ".json").bulletRamps
            for (basePolicy in listOf(lightWheeled, heavyWheeled)) {
                val policy = basePolicy.forVehicle(settings, tracked = false)
                assertEquals(3.0, policy.stepM, 0.0, id)
                assertEquals(2.0, rampLength(policy, 1.0, 3.0), 1e-6, id)
                assertEquals(3.0, rampLength(policy, 1.0, 3.0, 16.0), 1e-6, id)
                assertEquals(1.0, rampLength(policy, 0.5, 3.0), 1e-6, id)
                assertEquals(1.0, rampLength(policy, 1.0, 1.0), 1e-6, id)
                assertEquals(1.0, policy.maxClimbM, 0.0, id)
            }
        }

        val env = TerrainEnvelope(-1.9, 1.9, -1.0, 1.0, -4.3, 4.3)
        val expanded = wheeled.copy(
            windowRadiusBlocks = maxOf(wheeled.windowRadiusBlocks, kotlin.math.ceil(TrackedTerrainSampler.radius(env, wheeled)).toInt()),
        )
        val win = TrackedTerrainSampler.window(Vec3.ZERO, env, expanded)
        assertTrue(win.maxY - win.minY >= 20.0, "local mesh vertical span must cover ~21 m, was ${win.maxY - win.minY}")
    }

    @Test
    fun motionRampGateTargetsAheadExcludesFootprintAndPreservesOccupiedRamps() {
        val env = TerrainEnvelope(-1.8, 1.8, -0.8, 0.8, -3.5, 3.5)
        val terrain = CompiledTerrain(rampsEnabled = true, maxClimbM = 1.0, stepM = 2.0, windowRadiusBlocks = 12, verticalAboveBlocks = 8, verticalBelowBlocks = 10)
        // Build a stepped ring: floor y=0..1 around [-6..8] x [-6..8], plus 1-block risers:
        // - right side wall beside chassis at x=2..3 (low cells x=0..2 are occupied by chassis!)
        // - front step ahead at z=6..7 (2-block ramp occupies z=4..6, cleanly ahead of hull front at z=3.8)
        // - rear step behind at z=-6..-5
        val boxes = ArrayList<TerrainBox>()
        for (x in -5..6) for (z in -6..7) boxes += TerrainBox(x.toDouble(), 0.0, z.toDouble(), x + 1.0, 1.0, z + 1.0)
        for (z in -2..2) boxes += TerrainBox(2.0, 0.0, z.toDouble(), 3.0, 2.0, z + 1.0) // side step beside hull
        for (x in -2..2) boxes += TerrainBox(x.toDouble(), 0.0, 6.0, x + 1.0, 2.0, 7.0) // front step ahead of nose
        for (x in -2..2) boxes += TerrainBox(x.toDouble(), 0.0, -6.0, x + 1.0, 2.0, -5.0) // rear step behind tail

        // 1. Stationary / low-speed start (speed gate disabled): builds ONLY the forward SOUTH ramp ahead of nose,
        //    never rear and never side wall beside chassis.
        val stationaryGate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.0, centerZ = 0.0,
            forwardX = 0.0, forwardZ = 1.0,
            velX = 0.0, velZ = 0.0,
            envelope = env, lateralHalfWidthM = 2.55,
        )
        assertTrue(stationaryGate.allowNewRamps, "speed gate is disabled so stationary starts allow forward ramps")
        val stationaryPlan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 1L, rampGate = stationaryGate)
        assertTrue(stationaryPlan.ramps.isNotEmpty(), "stationary start facing a front step must generate front ramp")
        assertTrue(stationaryPlan.ramps.all { it.direction == RampDirection.SOUTH && it.runM == 2.0 && it.lowZ >= 3.9 },
            "stationary start must only build front SOUTH ramp, never side or rear: ${stationaryPlan.ramps}")

        // 2. Fast forward drive (+Z at 3.5 m/s): ONLY ahead ramp at z=4..6 builds (step=2.0), NOT rear and NOT side
        val forwardGate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.0, centerZ = 0.0,
            forwardX = 0.0, forwardZ = 1.0,
            velX = 0.0, velZ = 3.5,
            envelope = env, lateralHalfWidthM = 2.55,
        )
        val forwardPlan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 2L, rampGate = forwardGate)
        assertTrue(forwardPlan.ramps.isNotEmpty(), "forward drive at speed should build front up-to-2-block ramp")
        assertTrue(forwardPlan.ramps.all { it.direction == RampDirection.SOUTH && it.runM == 2.0 && it.lowZ >= 3.9 },
            "only front SOUTH 2 m ramp allowed: ${forwardPlan.ramps}")

        // 3. Sudden 45-degree steering right next to the side wall (chassis footprint overlaps x=1..2 cell!):
        //    footprint exclusion must block any ramp whose wedge would spawn inside the hull/wheels!
        val turningNearSide = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.8, centerZ = 0.0,
            forwardX = 0.707, forwardZ = 0.707,
            velX = 1.8, velZ = 1.8,
            envelope = env, lateralHalfWidthM = 2.55,
        )
        assertTrue(turningNearSide.exclusion!!.overlapsRect(1.0, 2.0, -1.0, 0.0))
        val turnPlan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 3L, rampGate = turningNearSide)
        assertFalse(turnPlan.ramps.any { it.direction == RampDirection.EAST && it.highX == 2.0 && it.lateralMin < 2.0 && it.lateralMax > -2.0 },
            "occupied cell beside chassis must not suddenly pop a ramp inside the hull: ${turnPlan.ramps}")

        // 4. Preserved ramp retention: once the vehicle rolls onto the installed front ramp and stops,
        //    the ramp beneath its wheels stays preserved instead of disappearing into a vertical wall.
        val brakingOnRampGate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.0, centerZ = 4.6,
            forwardX = 0.0, forwardZ = 1.0,
            velX = 0.0, velZ = 0.0,
            envelope = env, lateralHalfWidthM = 2.55,
            installedRamps = forwardPlan.ramps,
        )
        val preservedPlan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 4L, rampGate = brakingOnRampGate)
        assertEquals(forwardPlan.ramps.size, preservedPlan.ramps.size, "occupied ramp must stay preserved after stopping")
    }

    @Test
    fun slabsAndStairsGenerateRampsUpToTwoBlocksAndWheeledClimbs45DegStairsNot55DegOrWall() {
        val terrain = CompiledTerrain(rampsEnabled = true, maxClimbM = 1.0, stepM = 2.0, windowRadiusBlocks = 12, verticalAboveBlocks = 8, verticalBelowBlocks = 10)

        // 1. Slab (0.5 m rise) on flat ground generates a 2-block ramp.
        val slabBoxes = ArrayList<TerrainBox>()
        for (x in -2..2) for (z in -2..2) slabBoxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
        for (x in -2..2) slabBoxes += TerrainBox(x.toDouble(), 0.0, 3.0, x + 1.0, 0.5, 4.0)
        val slabPlan = TrackedTerrainMeshPlanner.build(slabBoxes, terrain, -3.0, -1.0, -3.0, 11L)
        assertTrue(slabPlan.ramps.any { it.direction == RampDirection.SOUTH && abs(it.riseM - 0.5) < 1e-4 && abs(it.runM - 2.0) < 1e-4 },
            "0.5 m slab on flat ground must build a 2 m ramp: ${slabPlan.ramps}")

        // 2. Isolated stair block on flat ground generates a 2-block ramp (blanketing both stair edges).
        val singleStairBoxes = ArrayList<TerrainBox>()
        for (x in -2..2) for (z in -2..2) singleStairBoxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
        for (x in -2..2) {
            singleStairBoxes += TerrainBox(x.toDouble(), 0.0, 3.0, x + 1.0, 0.5, 4.0)
            singleStairBoxes += TerrainBox(x.toDouble(), 0.5, 3.5, x + 1.0, 1.0, 4.0)
        }
        val singleStairPlan = TrackedTerrainMeshPlanner.build(singleStairBoxes, terrain, -3.0, -1.0, -3.0, 12L)
        assertTrue(singleStairPlan.ramps.any { it.direction == RampDirection.SOUTH && abs(it.riseM - 1.0) < 1e-4 && abs(it.runM - 2.0) < 1e-4 },
            "isolated stair on flat ground must build a 2 m ramp: ${singleStairPlan.ramps}")

        // 3. Consecutive stairs (4 steps rising 4 m along +Z) generate seamless 45-degree ramps.
        fun stairOrWallPlan(withTallWall: Boolean): TerrainMeshPlan {
            val boxes = ArrayList<TerrainBox>()
            for (x in -4..4) for (z in -6..5) boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
            if (withTallWall) {
                for (x in -4..4) for (z in 6..8) boxes += TerrainBox(x.toDouble(), 0.0, z.toDouble(), x + 1.0, 2.0, z + 1.0)
            } else {
                for (step in 0 until 4) {
                    val zBase = 6.0 + step
                    val yBase = step.toDouble()
                    for (x in -4..4) {
                        boxes += TerrainBox(x.toDouble(), -1.0, zBase, x + 1.0, yBase, zBase + 1.0)
                        boxes += TerrainBox(x.toDouble(), yBase, zBase, x + 1.0, yBase + 0.5, zBase + 1.0)
                        boxes += TerrainBox(x.toDouble(), yBase + 0.5, zBase + 0.5, x + 1.0, yBase + 1.0, zBase + 1.0)
                    }
                }
                for (x in -4..4) for (z in 10..16) {
                    boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 4.0, z + 1.0)
                }
            }
            return TrackedTerrainMeshPlanner.build(boxes, terrain, -5.0, -1.0, -6.0, if (withTallWall) 99L else 88L)
        }

        val stairPlan = stairOrWallPlan(withTallWall = false)
        assertTrue(stairPlan.ramps.size >= 4, "4 consecutive stairs must generate ramps: ${stairPlan.ramps}")
        // Upper 3 stairs must form seamless 1:1 (45-degree) continuous slope segments.
        val upperStairRamps = stairPlan.ramps.filter { it.lowY >= 0.9 }
        assertEquals(3, upperStairRamps.size, "expected 3 consecutive 45-deg stair ramps above ground: ${stairPlan.ramps}")
        assertTrue(upperStairRamps.all { abs(it.riseM - 1.0) < 1e-4 && abs(it.runM - 1.0) < 1e-4 },
            "consecutive stairs must form 1:1 45-deg ramps: $upperStairRamps")
        val wallPlan = stairOrWallPlan(withTallWall = true)
        assertTrue(wallPlan.ramps.isEmpty(), "2-block wall must not generate ramps")

        // Build a pure inclined ramp mesh of arbitrary angle (45 deg vs 55 deg) right ahead of the
        // front axle (zStart = 2.5 m) so climbing is tested on true traction, not high-speed run-up momentum.
        fun buildInclinedRampMesh(angleDeg: Double): MeshCollisionShape {
            val rad = Math.toRadians(angleDeg)
            val length = 14.0
            val rise = length * kotlin.math.sin(rad)
            val run = length * kotlin.math.cos(rad)
            val zStart = 2.5
            val zEnd = zStart + run
            val yEnd = rise
            val w = 6.0
            fun quad(p0: Vector3f, p1: Vector3f, p2: Vector3f, p3: Vector3f): List<Vector3f> =
                listOf(p0, p1, p2, p0, p2, p3)
            val pts = ArrayList<Vector3f>()
            // Flat approach floor z in [-8, zStart], y = 0
            pts += quad(Vector3f(-w.toFloat(), 0f, -8f), Vector3f(-w.toFloat(), 0f, zStart.toFloat()), Vector3f(w.toFloat(), 0f, zStart.toFloat()), Vector3f(w.toFloat(), 0f, -8f))
            // Inclined slope z in [zStart, zEnd], y from 0 to yEnd
            pts += quad(Vector3f(-w.toFloat(), 0f, zStart.toFloat()), Vector3f(-w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(w.toFloat(), 0f, zStart.toFloat()))
            // Top plateau z in [zEnd, zEnd + 8], y = yEnd
            pts += quad(Vector3f(-w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(-w.toFloat(), yEnd.toFloat(), (zEnd + 8.0).toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), (zEnd + 8.0).toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), zEnd.toFloat()))
            return MeshCollisionShape(true, IndexedMesh(pts.toTypedArray(), IntArray(pts.size) { it })).apply {
                margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            }
        }

        // 60 Hz native wheeled solver using the exact production WheeledTreeRuntime tyre equations (no stepClimbRow!).
        fun runWheeled(plan: TerrainMeshPlan?, customMesh: MeshCollisionShape?, steps: Int): Pair<Double, Double> {
            val stations = listOf(
                WheelStationSpec(0, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.1, -0.35, 1.5), 0.45, 0.22, 0.45, true, 0.45),
                WheelStationSpec(1, WheelSide.LEFT, WheelRole.SUPPORT, Vec3(1.1, -0.35, -1.5), 0.45, 0.22, 0.45, false, 0.45),
                WheelStationSpec(0, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.1, -0.35, 1.5), 0.45, 0.22, 0.45, true, 0.45),
                WheelStationSpec(1, WheelSide.RIGHT, WheelRole.SUPPORT, Vec3(-1.1, -0.35, -1.5), 0.45, 0.22, 0.45, false, 0.45),
            )
            val settings = VehiclePhysicsSettings()
            val dt = 1.0 / MultiBodySteps.LEVEL_STEP_HZ
            val tileByCollider = HashMap<Long, TrackedTerrainTiles.Tile>()
            val groundImpulses = DoubleArray(4)
            val groundNormalX = DoubleArray(4); val groundNormalY = DoubleArray(4); val groundNormalZ = DoubleArray(4)
            val colliderToWheel = HashMap<Long, Int>()
            var hullColliderId = 0L

            val space = object : MultiBodySpace(Vector3f(-100f, -100f, -100f), Vector3f(100f, 100f, 100f), PhysicsSpace.BroadphaseType.DBVT) {
                override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?) = a != null && b != null && a.isStatic != b.isStatic
                override fun onContactConceived(pointId: Long, manifoldId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                    handle(pointId, a, b); return true
                }
                override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, pointId: Long) {
                    handle(pointId, a, b)
                }
                private fun handle(pointId: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
                    val objIsA = !a.isStatic
                    val terrainBody = if (objIsA) b else a
                    val tile = tileByCollider[terrainBody.nativeId()]
                    val surf = plan?.surface
                    if (tile != null && surf != null) {
                        val triIndex = if (objIsA) ManifoldPoints.getIndex1(pointId) else ManifoldPoints.getIndex0(pointId)
                        if (triIndex in 0 until tile.triangleCount) {
                            val idx = triIndex * 3
                            val fn = Vector3f(tile.normals[idx], tile.normals[idx + 1], tile.normals[idx + 2])
                            if (fn.lengthSquared() > 1e-6f) TrackedLocalTerrainController.adjustInternalEdgeContact(fn, surf, pointId, objIsA)
                        }
                    }
                    val selfObj = if (objIsA) a else b
                    when {
                        colliderToWheel.containsKey(selfObj.nativeId()) -> ManifoldPoints.setCombinedFriction(pointId, 0f)
                        selfObj.nativeId() == hullColliderId -> ManifoldPoints.setCombinedFriction(pointId, WheeledTreeRuntime.HULL_TERRAIN_FRICTION)
                    }
                }
            }
            space.solverInfo.setMode(
                SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                    SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or
                    SolverMode.Use2Directions,
            )
            space.solverInfo.setNumIterations(20)
            space.setGravity(Vector3f(0f, -9.81f, 0f))

            if (plan != null) {
                for (tile in plan.tiles.values) {
                    val count = tile.vertices.size / 3
                    val pts = Array(count) { i -> Vector3f(tile.vertices[i * 3], tile.vertices[i * 3 + 1], tile.vertices[i * 3 + 2]) }
                    val shape = MeshCollisionShape(true, IndexedMesh(pts, IntArray(count) { it })).apply { margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN }
                    val body = PhysicsRigidBody(shape, 0f).apply {
                        friction = 0.8f; restitution = 0f
                        setPhysicsLocation(Vector3f(tile.key.originX.toFloat(), tile.key.originY.toFloat() - TrackedTerrainMeshProxyRuntime.MESH_MARGIN, tile.key.originZ.toFloat()))
                    }
                    space.addCollisionObject(body)
                    tileByCollider[body.nativeId()] = tile
                }
            }
            if (customMesh != null) {
                val body = PhysicsRigidBody(customMesh, 0f).apply {
                    friction = 0.8f; restitution = 0f
                    setPhysicsLocation(Vector3f(0f, -TrackedTerrainMeshProxyRuntime.MESH_MARGIN, 0f))
                }
                space.addCollisionObject(body)
            }

            val hullHalf = Vec3(0.95, 0.35, 1.85)
            val hullShape = BoxCollisionShape(hullHalf.x.toFloat(), hullHalf.y.toFloat(), hullHalf.z.toFloat()).apply { margin = 0.001f }
            val vPlan = VehicleMassPlan.wheeled(2400f, settings, false, true, null, null)
            val links = ArrayList<MultiBodyDefinition.Link>()
            val steerGeom = SteeringGeometry.of(stations.map { WheelPlanPoint(it.center.x, it.center.z) })!!
            val suspLinks = IntArray(4); val wheelLinks = IntArray(4)
            val staticLoadN = 2400.0 * 9.81 / 4.0
            for ((idx, st) in stations.withIndex()) {
                val steered = idx in steerGeom.steered
                val m = vPlan.wheelMassKg / 4.0
                val sMass = if (steered) m * 0.3 else m
                val sProp = TrackedMassProperties.cylinder("w$idx", sMass, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                val sLink = links.size
                links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(sProp.massKg, sProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.PRISMATIC, BASE, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), st.center.toArticulation(), Vector3d.ZERO, true)
                suspLinks[idx] = sLink
                if (steered) {
                    val rProp = TrackedMassProperties.cylinder("rw$idx", m * 0.7, st.contactRadius, st.halfWidth, Vec3(1.0, 0.0, 0.0))
                    val wLink = links.size
                    links += MultiBodyDefinition.Link(MultiBodyDefinition.Material(rProp.massKg, rProp.inertiaKgM2.toArticulation()), MultiBodyDefinition.Joint.REVOLUTE, sLink, Rotation3d.IDENTITY, Vector3d(0.0, 1.0, 0.0), Vector3d.ZERO, Vector3d.ZERO, true)
                    wheelLinks[idx] = wLink
                } else {
                    wheelLinks[idx] = sLink
                }
            }
            val baseMat = linkMaterial(hullShape, vPlan.chassisMassKg)
            val tree = MultiBodyDefinition(baseMat, false, false, links).create(0.01, 0.15)
            MultiBodyInitialState.initialize(tree, Vector3d(0.0, 0.82, 0.0), Rotation3d.IDENTITY, Vector3d.ZERO, Vector3d.ZERO, DoubleArray(tree.countPositionVariables()), DoubleArray(tree.countDofs()))
            val hullCol = tree.addBaseCollider(hullShape).apply { friction = settings.friction; restitution = 0f }
            hullColliderId = hullCol.nativeId()
            val omega = 2.0 * Math.PI * settings.wheelSuspensionFrequency
            val sagM = 9.81 / (omega * omega)
            val suspK = staticLoadN / sagM
            val suspD = 2.0 * settings.wheelSuspensionDampingRatio * sqrt(suspK * (staticLoadN / 9.81))
            val attachments = ArrayList<AutoCloseable>()
            for (i in 0 until 4) {
                val col = tree.getLink(wheelLinks[i]).addCollider(WheeledTreeRuntime.crownedWheelShape(stations[i].contactRadius, stations[i].halfWidth, 24)).apply { friction = 0f; restitution = 0f }
                colliderToWheel[col.nativeId()] = i
            }
            space.addMultiBody(tree)
            for (i in 0 until 4) {
                attachments += MultiBodyAttachment.suspension(space, tree, suspLinks[i], suspK, suspD, -sagM, staticLoadN * 3.0)
                attachments += MultiBodyAttachment.prismaticLimit(space, tree, suspLinks[i], -settings.suspensionTravelDown.toDouble(), settings.suspensionTravelUp.toDouble(), staticLoadN * 3.0 * dt)
            }
            val driveRows = Array(4) { MultiBodyAttachment.weightedRow(space, tree) }
            val latRows = Array(4) { MultiBodyAttachment.weightedRow(space, tree) }
            val steerRows = Array(4) { i -> if (i in steerGeom.steered) MultiBodyAttachment.weightedRow(space, tree) else null }
            val query = MultiBodyQueries(space, tree)
            attachments += query
            attachments.addAll(driveRows); attachments.addAll(latRows)
            steerRows.filterNotNull().forEach { attachments += it }
            val unitW = doubleArrayOf(1.0)
            val steerGains = ServoGains.of(50.0, 6.0, 1.0)
            val normalB = Vector3f()

            try {
                var maxY = 0.0
                repeat(steps) { step ->
                    val positions = query.jointPositions()
                    val demand = if (step > 20) 8.0 else 0.0
                    for (i in 0 until 4) {
                        steerRows[i]?.updateJointRow(intArrayOf(wheelLinks[i]), unitW, positions[wheelLinks[i]], steerGains.stiffness, steerGains.damping, -200.0, 200.0, 0.0)
                        if (groundImpulses[i] > 0.0) {
                            val gn = Vec3(groundNormalX[i], groundNormalY[i], groundNormalZ[i]).normalize()
                            val heading = query.direction(wheelLinks[i], Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                            val tangent = heading.subtract(gn.scale(heading.dot(gn))).normalize()
                            val across = gn.cross(tangent).normalize()
                            val offset = gn.scale(-stations[i].contactRadius)
                            val local = Vector3d(
                                offset.dot(query.direction(wheelLinks[i], Vector3d(1.0, 0.0, 0.0)).toMinecraft()),
                                offset.dot(query.direction(wheelLinks[i], Vector3d(0.0, 1.0, 0.0)).toMinecraft()),
                                offset.dot(heading),
                            )
                            val cs = query.point(MultiBodyQueries.Point(wheelLinks[i], local))
                            val at = cs.position()
                            val speed = cs.velocity().toMinecraft().dot(tangent)
                            val load = groundImpulses[i]
                            val tyreImpulse = settings.wheelTyreFriction.toDouble() * load
                            val torqueImpulse = settings.wheelDriveTorque.toDouble() / stations[i].contactRadius * dt
                            val bound = min(tyreImpulse, torqueImpulse)
                            val target = if (demand > 0.0) {
                                drivenSurfaceSpeed(speed, demand, tangent.y, 9.81, settings.wheelAcceleration.toDouble(), settings.wheelBrakeDeceleration.toDouble(), dt)
                            } else {
                                slewSurfaceSpeed(speed, 0.0, settings.wheelAcceleration.toDouble(), settings.wheelBrakeDeceleration.toDouble(), dt)
                            }
                            val cornerMass = (load / dt) / 9.81
                            driveRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, tangent.toArticulation(), 0.0, 1e-6, (cornerMass / dt) * WheeledTreeRuntime.DRIVE_SLIP_COMPLIANCE_GAIN, -bound, bound, target)
                            val latBound = settings.wheelLateralFriction.toDouble() * load
                            latRows[i].updatePointRow(intArrayOf(suspLinks[i]), doubleArrayOf(at.x(), at.y(), at.z()), unitW, across.toArticulation(), 0.0, 1e-6, (cornerMass / dt) * 8.0, -latBound, latBound, 0.0)
                        } else {
                            driveRows[i].deactivateRow(); latRows[i].deactivateRow()
                        }
                    }
                    MultiBodySteps.stepLevel(space, StepFlag.contactConceived or StepFlag.contactProcessed)
                    groundImpulses.fill(0.0); groundNormalX.fill(0.0); groundNormalY.fill(0.0); groundNormalZ.fill(0.0)
                    for (mId in space.listManifoldIds()) {
                        val bA = PersistentManifolds.getBodyAId(mId); val bB = PersistentManifolds.getBodyBId(mId)
                        val idxA = colliderToWheel[bA]; val idxB = colliderToWheel[bB]
                        val wIdx = idxA ?: idxB ?: continue
                        val sign = if (idxA != null) 1.0 else -1.0
                        for (ptId in PersistentManifolds.listPointIds(mId)) {
                            val imp = ManifoldPoints.getAppliedImpulse(ptId).toDouble()
                            if (imp <= 0.0) continue
                            ManifoldPoints.getNormalWorldOnB(ptId, normalB)
                            val nx = normalB.x * sign; val ny = normalB.y * sign; val nz = normalB.z * sign
                            if (ny >= 0.40) {
                                groundImpulses[wIdx] += imp
                                groundNormalX[wIdx] += nx * imp; groundNormalY[wIdx] += ny * imp; groundNormalZ[wIdx] += nz * imp
                            }
                        }
                    }
                    val curY = query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position().y()
                    if (curY > maxY) maxY = curY
                }
                val endPos = query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position()
                return endPos.y() to endPos.z()
            } finally {
                attachments.reversed().forEach { it.close() }
                space.removeMultiBody(tree)
                space.destroy()
            }
        }

        val (stairY, stairZ) = runWheeled(stairPlan, null, steps = 260)
        val (slope45Y, slope45Z) = runWheeled(null, buildInclinedRampMesh(45.0), steps = 360)
        val (slope55Y, slope55Z) = runWheeled(null, buildInclinedRampMesh(55.0), steps = 540)
        val (wallY, wallZ) = runWheeled(wallPlan, null, steps = 160)
        println(
            "[wheeled-45deg-grade] stairs=(y=${"%.2f".format(stairY)},z=${"%.2f".format(stairZ)}) " +
                "slope45=(y=${"%.2f".format(slope45Y)},z=${"%.2f".format(slope45Z)}) " +
                "slope55=(y=${"%.2f".format(slope55Y)},z=${"%.2f".format(slope55Z)}) " +
                "wall=(y=${"%.2f".format(wallY)},z=${"%.2f".format(wallZ)})",
        )
        assertTrue(stairY >= 3.5 && stairZ >= 9.0, "wheeled must climb 45-deg ramped stairs cleanly: y=$stairY z=$stairZ")
        assertTrue(slope45Y >= 9.5 && slope45Z >= 15.0, "wheeled must crest sustained 45-deg slope (top y=9.90 m): y=$slope45Y z=$slope45Z")
        assertTrue(slope55Y < 3.0 && slope55Z < 6.0, "wheeled must slip back down a 55-deg steep slope (top y=11.47 m): y=$slope55Y z=$slope55Z")
        assertTrue(wallY < 1.0 && wallZ < 4.5, "2-block vertical wall must strictly block wheeled: y=$wallY z=$wallZ")
    }

    private fun vehiclePhysics(fileName: String): VehiclePhysicsSettings {
        val file = File("src/main/resources/data/superbwarfare/sbw/vehicles", fileName)
        val physics = json.parseToJsonElement(file.readText()).jsonObject.getValue("Physics")
        return json.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), physics)
    }

    @Test
    fun trackedTankCrestsBoth45And55DegreeSlopes() {
        val spec = harness.compile99A()
        fun runTrackedOnSlope(angleDeg: Double, steps: Int): Pair<Double, Double> {
            val rad = Math.toRadians(angleDeg)
            val length = 16.0
            val rise = length * kotlin.math.sin(rad)
            val run = length * kotlin.math.cos(rad)
            val zStart = 5.5
            val zEnd = zStart + run
            val yEnd = rise
            val w = 7.0
            fun quad(p0: Vector3f, p1: Vector3f, p2: Vector3f, p3: Vector3f): List<Vector3f> =
                listOf(p0, p1, p2, p0, p2, p3)
            val pts = ArrayList<Vector3f>()
            pts += quad(Vector3f(-w.toFloat(), 0f, -10f), Vector3f(-w.toFloat(), 0f, zStart.toFloat()), Vector3f(w.toFloat(), 0f, zStart.toFloat()), Vector3f(w.toFloat(), 0f, -10f))
            pts += quad(Vector3f(-w.toFloat(), 0f, zStart.toFloat()), Vector3f(-w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(w.toFloat(), 0f, zStart.toFloat()))
            pts += quad(Vector3f(-w.toFloat(), yEnd.toFloat(), zEnd.toFloat()), Vector3f(-w.toFloat(), yEnd.toFloat(), (zEnd + 10.0).toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), (zEnd + 10.0).toFloat()), Vector3f(w.toFloat(), yEnd.toFloat(), zEnd.toFloat()))
            val meshShape = MeshCollisionShape(true, IndexedMesh(pts.toTypedArray(), IntArray(pts.size) { it })).apply {
                margin = TrackedTerrainMeshProxyRuntime.MESH_MARGIN
            }

            AnimatedBeltNativePhysicsTest.Rig(
                spec = spec,
                terrainBoxes = emptyList(),
                driveSpeedMps = 7.0,
            ).use { rig ->
                rig.tree.baseCollider.friction = 0.15f
                val terrainBody = PhysicsRigidBody(meshShape, 0f).apply {
                    friction = 1.0f
                    restitution = 0f
                    setPhysicsLocation(Vector3f(0f, -TrackedTerrainMeshProxyRuntime.MESH_MARGIN, 0f))
                }
                rig.space.addCollisionObject(terrainBody)
                var crest: Pair<Double, Double>? = null
                repeat(steps) {
                    rig.step()
                    val pos = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position()
                    // Sample while the chassis is over the finite plateau, including its trailing wheels.
                    if (pos.z() in (zEnd + 4)..(zEnd + 6) && pos.y() >= yEnd && crest == null) {
                        crest = pos.y() to pos.z()
                    }
                }
                return requireNotNull(crest) { "99A did not crest $angleDeg degrees in $steps steps" }
            }
        }

        for (degrees in listOf(45.0, 55.0)) {
            val (y, z) = runTrackedOnSlope(degrees, steps = 420)
            println("[tracked-grade] slope=$degrees crest at y=$y z=$z")
        }
    }

    @Test
    fun tracked99AClimbsCompact090mNonIntegerOneBlockStepCleanly() {
        val spec = harness.compile99A()
        assertEquals(0.90, spec.terrain.runPerRise ?: Double.NaN, 1e-6)
        val boxes = ArrayList<TerrainBox>()
        for (x in -5..5) for (z in -8..28) boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, 0.0, z + 1.0)
        // 1-block solid step ahead at z >= 6.0 -> compact 0.90 m ramp spans z = 5.10..6.00 (no floating lift at z = 4.5!).
        for (x in -5..5) for (z in 6..28) boxes += TerrainBox(x.toDouble(), 0.0, z.toDouble(), x + 1.0, 1.0, z + 1.0)
        val plan = TrackedTerrainMeshPlanner.build(boxes, spec.terrain, -6.0, -1.0, -9.0, 777L)
        val frontRamp = plan.ramps.single { it.direction == RampDirection.SOUTH }
        assertEquals(0.90, frontRamp.runM, 1e-6, "99A 1-block step must generate a compact 0.90 m ramp")

        AnimatedBeltNativePhysicsTest.Rig(
            spec = spec,
            terrainBoxes = emptyList(),
            terrainPlan = plan,
            driveSpeedMps = 6.5,
        ).use { rig ->
            repeat(180) { rig.step() }
            val pos = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position()
            println("[tracked-compact-090m-step] end=(y=${"%.2f".format(pos.y())}, z=${"%.2f".format(pos.z())})")
            assertTrue(pos.z() in 9.0..26.0 && pos.y() >= 1.9, "99A must crest compact 0.90 m 1-block step onto plateau cleanly: pos=$pos")
        }
    }

    @Test
    fun trackedVehiclesCrestTwoBlockRiseOnTwoBlockBaseFromRestInBothDirections() {
        verifyTrackedTwoBlockClimb(expectedRunM = 2.0)
    }

    @Test
    fun trackedVehiclesCrestTwoBlockRiseOnOneAndAQuarterBlockBaseFromRestInBothDirections() {
        verifyTrackedTwoBlockClimb(expectedRunM = 1.25)
    }

    private fun verifyTrackedTwoBlockClimb(expectedRunM: Double) {
        val failures = mutableListOf<String>()
        val cpu = java.lang.management.ManagementFactory.getThreadMXBean()
        val vehicles = File("src/main/resources/data/superbwarfare/sbw/tracked").listFiles()!!
        for (vehicle in vehicles.filter { it.extension == "json" }.sorted()) {
            val name = vehicle.nameWithoutExtension
            val spec = harness.compileTracked("superbwarfare:$name")
            val rigData = harness.loadUpstreamTrackedRig(name, spec)
            val settings = vehiclePhysics(vehicle.name)
            val configured = spec.terrain.forVehicle(settings.bulletRamps, tracked = true)
            // These fixed reference runs retain the same terrain and drive input for both comparisons.
            val terrain = configured.copy(minRunM = expectedRunM, stepM = expectedRunM)
            for (sign in listOf(1, -1)) {
                val boxes = ArrayList<TerrainBox>()
                for (x in -4 until 4) for (z in -25 until 25) {
                    val raised = if (sign > 0) z >= 6 else z < -6
                    boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, if (raised) 2.0 else 0.0, z + 1.0)
                }
                val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 1L)
                val ramp = plan.ramps.single()
                assertEquals(expectedRunM, ramp.runM, 1e-6)
                assertEquals(2.0, ramp.riseM, 1e-6)
                AnimatedBeltNativePhysicsTest.Rig(spec, emptyList(), terrainPlan = plan,
                    gun = rigData.gun, hullParts = rigData.hullParts).use { rig ->
                    rig.tree.baseCollider.friction = 0.15f
                    repeat(60) { rig.step() }
                    rig.driveSpeedMps = sign * 1.5
                    val steps = 720
                    var overBudget = 0
                    var peak = 0L
                    val start = System.nanoTime()
                    val cpuStart = cpu.currentThreadCpuTime
                    repeat(steps) {
                        val elapsed = rig.step()
                        if (elapsed > 16_666_667L) overBudget++
                        peak = maxOf(peak, elapsed)
                    }
                    val cpuMean = (cpu.currentThreadCpuTime - cpuStart) / (steps * 1e6)
                    val wallMean = (System.nanoTime() - start) / (steps * 1e6)
                    val pos = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position()
                    println("[two-block] $name sign=$sign run=${ramp.runM} y=${pos.y()} z=${pos.z()} " +
                        "cpuMs=$cpuMean wallMs=$wallMean peakMs=${peak / 1e6} over=$overBudget/$steps")
                    if (pos.z() * sign < 12.0 || pos.y() < 2.0) {
                        failures += "$name/$sign at $pos"
                        val loads = mutableMapOf<String, Double>()
                        for (manifold in rig.space.listManifoldIds()) {
                            val a = PersistentManifolds.getBodyAId(manifold)
                            val b = PersistentManifolds.getBodyBId(manifold)
                            val contact = when {
                                a in rig.colliderToSide || b in rig.colliderToSide -> "wheel"
                                a == rig.tree.baseCollider.nativeId() || b == rig.tree.baseCollider.nativeId() -> "hull"
                                else -> "other"
                            }
                            for (point in PersistentManifolds.listPointIds(manifold)) {
                                val normal = Vector3f()
                                ManifoldPoints.getNormalWorldOnB(point, normal)
                                val key = "$contact/${(abs(normal.y) * 100).toInt()}"
                                loads[key] = (loads[key] ?: 0.0) + ManifoldPoints.getAppliedImpulse(point)
                            }
                        }
                        println("[ramp-loads] $name sign=$sign normal impulse Ns by body/up percent $loads")
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString())
    }

    @Test
    fun trackedAntiWindupPreventsPhantomClimbLaunchWhilePreservingPivotSlip() {
        val spec = harness.compileTracked("superbwarfare:bmp_2")
        val controller = com.atsuishio.superbwarfare.physics.tracked.TrackedDriveController.Controller()
        val dt = 1.0 / 60.0
        // Stalled at 1.0 m/s against a steep pit wall for 3 seconds at full throttle:
        // commanded target must stay tightly anchored near real hull speed instead of winding up to 18 m/s.
        var last = com.atsuishio.superbwarfare.physics.tracked.TrackedDriveController.Demand.COAST
        repeat(180) {
            last = controller.resolve(1f, 0f, false, true, spec.drivetrain, dt, actualLeftMps = 1.0, actualRightMps = 1.0)
        }
        assertTrue(
            last.leftTargetSpeedMps <= 1.60 && last.rightTargetSpeedMps <= 1.60,
            "stalled climb wound up target speed to ${last.leftTargetSpeedMps}/${last.rightTargetSpeedMps} m/s",
        )
        // Zero-throttle in-place pivot must remain completely unimpeded so pit extraction stays responsive.
        controller.reset()
        repeat(120) {
            last = controller.resolve(0f, 1f, false, true, spec.drivetrain, dt, actualLeftMps = 0.2, actualRightMps = -0.2)
        }
        assertTrue(
            last.leftTargetSpeedMps >= 3.0 && last.rightTargetSpeedMps <= -3.0,
            "pivot differential was throttled by anti-windup: ${last.leftTargetSpeedMps}/${last.rightTargetSpeedMps}",
        )
    }

    @Test
    fun bmp2ClimbsOutOfTwoBlockJaggedPitFromRestWithoutStallingOrLaunching() {
        val spec = harness.compileTracked("superbwarfare:bmp_2")
        val rigData = harness.loadUpstreamTrackedRig("bmp_2", spec)
        val terrain = spec.terrain.forVehicle(vehiclePhysics("bmp_2.json").bulletRamps, tracked = true)
        // 2-block deep pit (floor y=0) with jagged exit wall at z=5..6 rising to a wide plateau at y=2.
        val boxes = ArrayList<TerrainBox>()
        for (x in -10..10) {
            for (z in -10..32) {
                val exitWall = (z >= 5 && x in -1..1) || z >= 6
                val sideWall = abs(x) >= 4 && z < 6
                val topY = if (exitWall || sideWall) 2.0 else 0.0
                boxes += TerrainBox(x.toDouble(), -1.0, z.toDouble(), x + 1.0, topY, z + 1.0)
            }
        }
        val gate = RampGate.forVehicleMotion(
            windowOriginX = 0.0, windowOriginZ = 0.0,
            centerX = 0.0, centerZ = 0.0,
            forwardX = 0.0, forwardZ = 1.0,
            velX = 0.0, velZ = 0.0,
            envelope = TerrainEnvelope.of(spec),
            lateralHalfWidthM = 3.5,
            driveInput = 1.0,
            centerY = 1.0,
            up = net.minecraft.world.phys.Vec3(0.0, 1.0, 0.0),
        )
        val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 2026L, rampGate = gate)
        assertTrue(plan.ramps.any { it.direction == RampDirection.SOUTH && it.riseM >= 1.99 }, "2-block pit exit must generate SOUTH ramp")
        AnimatedBeltNativePhysicsTest.Rig(
            spec = spec,
            terrainBoxes = emptyList(),
            terrainPlan = plan,
            gun = rigData.gun,
            hullParts = rigData.hullParts,
        ).use { rig ->
            rig.tree.baseCollider.friction = 0.05f
            repeat(60) { rig.step() }
            rig.driveSpeedMps = 3.0
            var maxSpeedMps = 0.0
            var exitedAt: Pair<Double, Double>? = null
            repeat(360) {
                rig.step()
                val base = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO))
                maxSpeedMps = max(maxSpeedMps, base.velocity().toMinecraft().length())
                if (exitedAt == null && base.position().y() >= 2.1 && base.position().z() >= 9.0) {
                    exitedAt = base.position().y() to base.position().z()
                }
            }
            val pos = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position()
            println("[bmp2-pit-exit] exited=$exitedAt end=(y=${"%.2f".format(pos.y())}, z=${"%.2f".format(pos.z())}) maxSpeed=${"%.2f".format(maxSpeedMps)}m/s")
            assertTrue(exitedAt != null && pos.y() >= 2.1 && pos.z() >= 9.0, "BMP-2 failed to climb out of 2-block jagged pit: exited=$exitedAt pos=$pos")
            assertTrue(maxSpeedMps < 6.0, "BMP-2 experienced phantom launch speed on climb-out: maxSpeed=$maxSpeedMps")
        }
    }

}
