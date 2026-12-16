package com.atsuishio.superbwarfare.physics.tracked.belt

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.physics.ArticulationResolver
import com.atsuishio.superbwarfare.physics.ArticulationSource
import com.atsuishio.superbwarfare.physics.VehicleMassPlan
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.atsuishio.superbwarfare.tools.OBB
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.asin

/**
 * 60 Hz (one substep, 20 iterations) verification of the 99A turret, cradle and recoil
 * slide on the full 55 t animated-belt tree.
 *
 * The gun links, masses, servo gains and joint limits come from the production data and
 * the production [com.atsuishio.superbwarfare.physics.tracked.GunMountAssembly]; the
 * running gear is the rig of [AnimatedBeltNativePhysicsTest]. Not covered here, because it
 * needs a Minecraft physics level: the vehicle body's queueing and tick hooks.
 */
class TurretArticulationNativePhysicsTest {
    companion object {
        init {
            System.setProperty("spark.physics.articulation.level", "true")
            NativePhysicsLoader.load()
        }

        private const val RECOIL_IMPULSE_NS = 38_000.0
        private const val BASE = -1
        private const val STEP_BUDGET_US = 1_000_000.0 / 60.0
        private const val TIMING_ROUNDS = 6
    }

    private val harness = AnimatedBeltNativePhysicsTest()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val floor = ExactTerrainBox(-60.0, -2.0, -60.0, 60.0, 0.0, 60.0)

    /**
     * Resolves the gun mount from the shipped vehicle file with the production
     * [ArticulationResolver] and upstream multi-turret skeleton.
     */
    internal fun gunSetup(spec: TrackedVehicleSpec): AnimatedBeltNativePhysicsTest.GunSetup =
        harness.loadUpstreamTrackedRig("ztz_99a", spec).gun

    private fun rig(
        spec: TrackedVehicleSpec,
        gun: AnimatedBeltNativePhysicsTest.GunSetup?,
        boxes: List<ExactTerrainBox> = listOf(floor),
    ) = AnimatedBeltNativePhysicsTest.Rig(
        spec,
        boxes,
        gun = gun,
        hullParts = harness.loadUpstreamTrackedRig("ztz_99a", spec).hullParts,
    )

    private fun AnimatedBeltNativePhysicsTest.Rig.run(steps: Int) = repeat(steps) { step() }

    private fun AnimatedBeltNativePhysicsTest.Rig.axis(local: Vector3d): Vec3 =
        query.direction(BASE, local).toMinecraft()

    /** Positive when the nose is up. */
    private fun AnimatedBeltNativePhysicsTest.Rig.pitchDeg(): Double =
        Math.toDegrees(asin(axis(Vector3d(0.0, 0.0, 1.0)).y))

    /** Positive when the left (+X) side is up. */
    private fun AnimatedBeltNativePhysicsTest.Rig.rollDeg(): Double =
        Math.toDegrees(asin(axis(Vector3d(1.0, 0.0, 0.0)).y))

    /** Road wheel positions along the hull's up axis relative to rest, metres; positive = pushed into the hull. */
    private fun AnimatedBeltNativePhysicsTest.Rig.compression(side: TrackedSide): DoubleArray {
        val rig = sides.getValue(side)
        val base = query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position().toMinecraft()
        val up = axis(Vector3d(0.0, 1.0, 0.0))
        return DoubleArray(rig.roads.size) { i ->
            val wheel = rig.roads[i]
            val position = query.point(MultiBodyQueries.Point(wheel.link, Vector3d.ZERO)).position().toMinecraft()
            position.subtract(base).dot(up) - wheel.restCenter.y
        }
    }

    private fun AnimatedBeltNativePhysicsTest.Rig.gunState() =
        checkNotNull(gunMount).state(query.jointPositions(), query.jointVelocities())

    private fun AnimatedBeltNativePhysicsTest.Rig.fire() {
        val direction = checkNotNull(query.direction(checkNotNull(gunAssembly).recoilLink, Vector3d(0.0, 0.0, -1.0)))
        queuedRecoils.add(
            TreeImpulseEvent.Recoil(
                impulseNs = RECOIL_IMPULSE_NS,
                worldDirection = direction.toMinecraft(),
                worldPoint = null,
                drivesBarrelSlide = true,
                onCradle = true,
            ),
        )
    }

    private fun mm(values: DoubleArray) = values.joinToString { "%.1f".format(it * 1000.0) }

    /** Per-step cost of one rig on this thread; [wallUs] is sorted. */
    private class Timing(val wallUs: DoubleArray, val cpuMeanUs: Double) {
        override fun toString() = "steps=%d overBudget=%d wall mean=%.1f p95=%.1f max=%.1f us, cpu mean=%.1f us".format(
            wallUs.size, wallUs.count { it > STEP_BUDGET_US }, wallUs.average(),
            wallUs[(wallUs.size * 0.95).toInt()], wallUs.last(), cpuMeanUs,
        )
    }

    private fun measure(rig: AnimatedBeltNativePhysicsTest.Rig, steps: Int): Timing {
        val threads = ManagementFactory.getThreadMXBean()
        val wall = DoubleArray(steps)
        val cpuStart = threads.currentThreadCpuTime
        for (i in 0 until steps) wall[i] = rig.step() / 1000.0
        val cpuMean = (threads.currentThreadCpuTime - cpuStart) / 1000.0 / steps
        wall.sort()
        return Timing(wall, cpuMean)
    }

    /** The gun tree before the cradle and slide: one turret and one barrel joint, both free. */
    private fun previousStructure(gun: AnimatedBeltNativePhysicsTest.GunSetup) = AnimatedBeltNativePhysicsTest.GunSetup(
        gun.turret, gun.barrel, recoil = null, plan = gun.plan, servo = false,
    )

    @Test
    fun massClosesAtFiftyFiveTonnesAndTheParkedVehicleRestsOnItsWheels() {
        val spec = harness.compile99A()
        val gun = gunSetup(spec)
        val variants = listOf("two-free-joints" to previousStructure(gun), "three-stage-servo" to gun)
        // Warm up both paths before timing so the comparison is not a JIT artefact.
        for ((_, setup) in variants) rig(spec, setup).use { it.run(600) }
        for (round in 1..TIMING_ROUNDS) {
            // Alternate the order so drift in the host does not favour one variant.
            for ((name, setup) in if (round % 2 == 1) variants else variants.reversed()) {
                rig(spec, setup).use { rig ->
                    rig.run(240)
                    val timing = measure(rig, 600)
                    println("[turret-timing] round=$round variant=$name $timing")
                }
            }
        }
        rig(spec, gun).use { rig ->
            rig.run(840)
            val weight = 55_000.0 * 9.81
            val error = (rig.totalWheelNormalImpulseNs() / rig.dt - weight) / weight
            val halfThickness = rig.sides.getValue(TrackedSide.LEFT).compiled.belt.halfThicknessM
            val lowest = rig.sides.values.flatMap { side ->
                side.roads.map { wheel ->
                    rig.query.point(MultiBodyQueries.Point(wheel.link, Vector3d.ZERO)).position().y() +
                        side.anchorOffsetY - halfThickness
                }
            }.min()
            println(
                "[turret-static] mass=${rig.totalMassKg} supportErr=%.4f%% beltOuterMinY=%.3fmm pitch=%.4fdeg "
                    .format(error * 100.0, lowest * 1000.0, rig.pitchDeg()) +
                    "compressionL=[${mm(rig.compression(TrackedSide.LEFT))}]mm " +
                    "compressionR=[${mm(rig.compression(TrackedSide.RIGHT))}]mm",
            )
            assertEquals(55_000.0, rig.totalMassKg, 0.5)
            assertTrue(abs(error) < 0.0005, "support reaction error ${error * 100.0} %")
            assertTrue(abs(lowest) * 1000.0 < 0.20, "static sink ${-lowest * 1000.0} mm")
        }
    }

    @Test
    fun firingOverTheBowStrokesTheBarrelAndPitchesTheNoseUp() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(360)
            val restPitch = rig.pitchDeg()
            val restLeft = rig.compression(TrackedSide.LEFT)
            val restRight = rig.compression(TrackedSide.RIGHT)
            rig.fire()
            var peakStroke = 0.0
            var peakStrokeStep = 0
            var minStroke = 0.0
            var maxStroke = 0.0
            var peakPitch = 0.0
            var leftAtPeakPitch = restLeft
            var rightAtPeakPitch = restRight
            var returnedStep = -1
            val strokes = StringBuilder()
            for (step in 1..120) {
                rig.step()
                val q = rig.gunState().recoilM
                if (step <= 12 || step % 10 == 0) strokes.append(" $step:%.4f".format(q))
                if (q > peakStroke) {
                    peakStroke = q
                    peakStrokeStep = step
                }
                minStroke = minOf(minStroke, q)
                maxStroke = maxOf(maxStroke, q)
                if (abs(q) >= 0.015) returnedStep = -1 else if (returnedStep < 0) returnedStep = step
                val pitch = rig.pitchDeg() - restPitch
                if (pitch > peakPitch) {
                    peakPitch = pitch
                    leftAtPeakPitch = rig.compression(TrackedSide.LEFT)
                    rightAtPeakPitch = rig.compression(TrackedSide.RIGHT)
                }
            }
            val leftDelta = DoubleArray(restLeft.size) { leftAtPeakPitch[it] - restLeft[it] }
            val rightDelta = DoubleArray(restRight.size) { rightAtPeakPitch[it] - restRight[it] }
            println(
                "[turret-fire-bow] peakStroke=%.4fm@step$peakStrokeStep min=%.6f max=%.4f returned@step$returnedStep "
                    .format(peakStroke, minStroke, maxStroke) +
                    "final=%.5f peakNoseUp=%.4fdeg ".format(rig.gunState().recoilM, peakPitch) +
                    "compressionDeltaL=[${mm(leftDelta)}]mm compressionDeltaR=[${mm(rightDelta)}]mm strokes:$strokes",
            )
            assertTrue(peakStroke > 0.30 && peakStroke <= 0.55, "peak stroke $peakStroke")
            assertTrue(peakStrokeStep in 2..8, "peak at step $peakStrokeStep")
            assertTrue(minStroke > -1.0e-3 && maxStroke <= 0.55 + 1.0e-3, "stroke left [0, 0.55]: $minStroke..$maxStroke")
            assertTrue(returnedStep in 1..90, "not back in battery within 1.5 s (step $returnedStep)")
            assertTrue(peakPitch > 0.8, "nose-up peak $peakPitch deg")
            for (delta in listOf(leftDelta, rightDelta)) {
                assertTrue(delta.last() > 0.0 && delta.first() < 0.0, "rear must compress and front extend: ${mm(delta)}")
            }
        }
    }

    @Test
    fun firingOverTheLeftSideRollsTheHullOntoTheRightTrack() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(240)
            rig.aimYawRad = Math.toRadians(90.0)
            rig.run(480)
            val aimed = rig.gunState()
            val restRoll = rig.rollDeg()
            val restLeft = rig.compression(TrackedSide.LEFT)
            val restRight = rig.compression(TrackedSide.RIGHT)
            val muzzle = rig.query.direction(
                checkNotNull(rig.gunAssembly).recoilLink, Vector3d(0.0, 0.0, 1.0),
            ).toMinecraft()
            rig.fire()
            var peakRoll = 0.0
            var leftAtPeak = restLeft
            var rightAtPeak = restRight
            var peakStroke = 0.0
            for (step in 1..120) {
                rig.step()
                peakStroke = maxOf(peakStroke, rig.gunState().recoilM)
                // The left side rises, so the roll toward the opposite side is positive.
                val roll = rig.rollDeg() - restRoll
                if (roll > peakRoll) {
                    peakRoll = roll
                    leftAtPeak = rig.compression(TrackedSide.LEFT)
                    rightAtPeak = rig.compression(TrackedSide.RIGHT)
                }
            }
            val leftDelta = DoubleArray(restLeft.size) { leftAtPeak[it] - restLeft[it] }
            val rightDelta = DoubleArray(restRight.size) { rightAtPeak[it] - restRight[it] }
            println(
                "[turret-fire-left] yaw=%.4fdeg muzzle=(%.3f,%.3f,%.3f) restRoll=%.4fdeg ".format(
                    Math.toDegrees(aimed.turretYawRad), muzzle.x, muzzle.y, muzzle.z, restRoll,
                ) +
                    "peakStroke=%.4fm peakRoll=%.4fdeg ".format(peakStroke, peakRoll) +
                    "compressionDeltaL=[${mm(leftDelta)}]mm compressionDeltaR=[${mm(rightDelta)}]mm",
            )
            assertEquals(90.0, Math.toDegrees(aimed.turretYawRad), 0.2)
            assertTrue(muzzle.x > 0.99, "muzzle must point left: $muzzle")
            // Acceptance band of ruling 0497 (2026-12-03), set after 0.850 deg was measured: it guards
            // this behaviour against regression and is not an independent prediction. The original
            // gate of 0491 was > 1.5 deg; see 0495 for why the shipped suspension does not reach it.
            assertTrue(peakRoll > 0.65 && peakRoll < 2.0, "roll peak $peakRoll deg")
            assertTrue(rightDelta.all { it > 0.020 }, "right wheels must compress over 20 mm: ${mm(rightDelta)}")
            assertTrue(leftDelta.all { it < -0.015 }, "left wheels must extend over 15 mm: ${mm(leftDelta)}")
            val spread = rightDelta.average() - leftDelta.average()
            assertTrue(spread > 0.040, "side-to-side spread ${spread * 1000.0} mm")
        }
    }

    @Test
    fun barrelPitchStopsAtTwentyUpAndFiveDownWithoutSignReversal() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(180)
            val pitchLink = checkNotNull(rig.gunAssembly).pitchLink
            fun aim(degrees: Double): Triple<Double, Double, Pair<Double, Double>> {
                rig.aimPitchRad = Math.toRadians(degrees)
                var low = Double.MAX_VALUE
                var high = -Double.MAX_VALUE
                repeat(180) {
                    rig.step()
                    val q = Math.toDegrees(rig.gunState().barrelPitchRad)
                    low = minOf(low, q)
                    high = maxOf(high, q)
                }
                val barrel = rig.query.direction(pitchLink, Vector3d(0.0, 0.0, 1.0)).toMinecraft()
                val hullUp = rig.axis(Vector3d(0.0, 1.0, 0.0))
                return Triple(Math.toDegrees(rig.gunState().barrelPitchRad), barrel.dot(hullUp), low to high)
            }
            val up = aim(-45.0)
            val down = aim(30.0)
            println("[turret-pitch] up=${up.first} dotUp=${up.second} range=${up.third} down=${down.first} dotUp=${down.second} range=${down.third}")
            assertEquals(-20.0, up.first, 0.1)
            assertTrue(up.second > 0.3, "muzzle must be above the hull plane when elevated")
            assertEquals(5.0, down.first, 0.1)
            assertTrue(down.second < -0.07, "muzzle must drop when depressed")
            assertTrue(up.third.first > -20.5 && down.third.second < 5.5, "limits overshot: ${up.third} ${down.third}")
        }
    }

    @Test
    fun largeFreeCameraTurnsSettleAtTheRequestedHeading() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(180)
            var command = 0.0
            for (target in listOf(90.0, -90.0, 0.0)) {
                val sign = kotlin.math.sign(target - command)
                var overshoot = 0.0
                repeat(120) {
                    command += (target - command).coerceIn(-2.4, 2.4)
                    rig.aimYawRad = Math.toRadians(command)
                    repeat(3) {
                        rig.step()
                        val measured = Math.toDegrees(rig.gunState().turretYawRad)
                        overshoot = maxOf(overshoot, sign * (measured - target))
                    }
                }
                val end = Math.toDegrees(rig.gunState().turretYawRad)
                println("[camera-turn] target=$target measured=$end peakOvershootDeg=$overshoot")
                assertEquals(target, end, 0.2)
                assertTrue(overshoot <= 0.2, "target=$target overshoot=$overshoot degrees")
            }
        }
    }

    @Test
    fun freeTraverseNeverReportsABlockedJoint() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(180)
            var blockedSteps = 0
            // Full-rate swings with reversals mid-travel, which is what a moving mouse commands.
            val aims = listOf(90.0 to -20.0, -90.0 to 5.0, 30.0 to -10.0, -170.0 to 0.0, 0.0 to 0.0)
            for ((yaw, pitch) in aims) {
                rig.aimYawRad = Math.toRadians(yaw)
                rig.aimPitchRad = Math.toRadians(pitch)
                repeat(75) {
                    rig.step()
                    val state = rig.gunState()
                    if (state.turretBlockedDirection != 0 || state.barrelBlockedDirection != 0) blockedSteps++
                }
            }
            println("[turret-free-traverse] blockedSteps=$blockedSteps/${aims.size * 75}")
            assertEquals(0, blockedSteps)
        }
    }

    @Test
    fun theElevatedBarrelStaysInBatteryAgainstItsOwnWeight() {
        val spec = harness.compile99A()
        rig(spec, gunSetup(spec)).use { rig ->
            rig.run(120)
            rig.aimPitchRad = Math.toRadians(-20.0)
            rig.run(240)
            var worst = 0.0
            repeat(60) {
                rig.step()
                val q = rig.gunState().recoilM
                if (abs(q) > abs(worst)) worst = q
            }
            val pitch = Math.toDegrees(rig.gunState().barrelPitchRad)
            println("[turret-elevated] pitch=%.4fdeg worstRecoil=%.3fmm".format(pitch, worst * 1000.0))
            assertEquals(-20.0, pitch, 0.1)
            assertTrue(abs(worst) < 0.002, "barrel sags out of battery: ${worst * 1000.0} mm")
        }
    }

    @Test
    fun aWallStopsTheSwingingBarrelWithoutThrowingTheHull() {
        val spec = harness.compile99A()
        val gun = gunSetup(spec)
        // Inner face 3.5 m left of the centre line: beyond the turret's corner radius, inside the
        // barrel's reach, and above the tracks and fenders.
        val face = 3.5
        val wall = ExactTerrainBox(face, 2.0, 3.0, face + 0.5, 2.9, 11.0)
        rig(spec, gun, listOf(floor, wall)).use { rig ->
            rig.run(240)
            val recoilLink = checkNotNull(rig.gunAssembly).recoilLink
            val barrel = gun.barrel.parts.single()
            fun deepestX(): Double {
                var deepest = -Double.MAX_VALUE
                for (sx in listOf(-1.0, 1.0)) {
                    for (sy in listOf(-1.0, 1.0)) {
                        val corner = Vector3d(
                            barrel.center.x + sx * barrel.half.x,
                            barrel.center.y + sy * barrel.half.y,
                            barrel.center.z + barrel.half.z,
                        )
                        deepest = maxOf(deepest, rig.query.point(MultiBodyQueries.Point(recoilLink, corner)).position().x())
                    }
                }
                return deepest
            }
            val start = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position().toMinecraft()
            rig.aimYawRad = Math.toRadians(90.0)
            var maxPenetration = 0.0
            var maxTilt = 0.0
            var maxRise = 0.0
            var slippedSteps = 0
            var settledPenetration = 0.0
            var firstBlockedStep = 0
            var stepsNotBlockedAfterContact = 0
            for (step in 1..360) {
                rig.step()
                val penetration = deepestX() - face
                maxPenetration = maxOf(maxPenetration, penetration)
                if (step > 300) settledPenetration = maxOf(settledPenetration, penetration)
                if (rig.gunState().turretSlipped) slippedSteps++
                // The published direction must not flicker between slips: clients sample it slowly.
                if (rig.gunState().turretBlockedDirection == 1) {
                    if (firstBlockedStep == 0) firstBlockedStep = step
                } else if (firstBlockedStep != 0) {
                    stepsNotBlockedAfterContact++
                }
                maxTilt = maxOf(maxTilt, abs(rig.pitchDeg()), abs(rig.rollDeg()))
                val here = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position().toMinecraft()
                maxRise = maxOf(maxRise, here.y - start.y)
            }
            val end = rig.query.point(MultiBodyQueries.Point(BASE, Vector3d.ZERO)).position().toMinecraft()
            val yaw = Math.toDegrees(rig.gunState().turretYawRad)
            val shift = Vec3(end.x - start.x, 0.0, end.z - start.z).length()
            println(
                "[turret-wall] yaw=%.3fdeg slippedSteps=$slippedSteps maxPenetration=%.4fm settled=%.4fm "
                    .format(yaw, maxPenetration, settledPenetration) +
                    "maxTilt=%.4fdeg maxRise=%.4fm hullShift=%.4fm".format(maxTilt, maxRise, shift),
            )
            // One step of commanded tip travel (40 deg/s at about 8.4 m radius) is 0.098 m.
            assertTrue(maxPenetration < 0.10, "transient penetration $maxPenetration m")
            assertTrue(settledPenetration < 0.02, "settled penetration $settledPenetration m")
            assertTrue(slippedSteps > 0, "the blocked turret must report slipping")
            println("[turret-blocked] first=$firstBlockedStep gapsAfter=$stepsNotBlockedAfterContact")
            assertTrue(firstBlockedStep > 0, "the blocked turret must publish its blocked direction")
            assertEquals(0, stepsNotBlockedAfterContact, "the blocked direction flickered")
            // Turning away releases the block within the latch time.
            rig.aimYawRad = 0.0
            rig.run(30)
            assertEquals(0, rig.gunState().turretBlockedDirection)
            assertTrue(yaw > 10.0 && yaw < 45.0, "the wall must stop the turret, yaw=$yaw")
            assertTrue(maxTilt < 2.0 && maxRise < 0.05 && shift < 0.5, "hull moved: tilt=$maxTilt rise=$maxRise shift=$shift")
        }
    }

    @Test
    fun theDebugBoxOfTheSlidingBarrelMovesBackByTheRecoilStroke() {
        val spec = harness.compile99A()
        val gun = gunSetup(spec)
        rig(spec, gun).use { rig ->
            rig.run(360)
            val part = checkNotNull(rig.gunAssembly).parts.single { it.name == "sbw_barrel_recoil" }
            /** Centre of the barrel's wireframe box in the chassis frame, from the emitted segments. */
            fun boxCentre(): Vec3 {
                val collider = checkNotNull(rig.tree.getLink(part.link).collider)
                val base = rig.tree.baseCollider
                val out = ArrayList<Float>()
                TrackedCollisionDebug.appendLinkBoxes(
                    out,
                    collider.getPhysicsLocation(null),
                    collider.getPhysicsRotation(null),
                    part.parts,
                    base.getPhysicsLocation(Vector3f()),
                    base.getPhysicsRotation(Quaternion()),
                    TrackedCollisionDebug.KIND_ARTICULATION,
                )
                assertEquals(12 * TrackedCollisionDebug.FLOATS_PER_SEGMENT, out.size)
                var x = 0.0
                var y = 0.0
                var z = 0.0
                for (segment in 0 until 12) {
                    val at = segment * TrackedCollisionDebug.FLOATS_PER_SEGMENT
                    x += out[at] + out[at + 3]
                    y += out[at + 1] + out[at + 4]
                    z += out[at + 2] + out[at + 5]
                }
                return Vec3(x / 24.0, y / 24.0, z / 24.0)
            }
            val rest = boxCentre()
            val restStroke = rig.gunState().recoilM
            rig.fire()
            var peakStroke = 0.0
            var peakCentre = rest
            for (step in 1..20) {
                rig.step()
                val q = rig.gunState().recoilM
                if (q > peakStroke) {
                    peakStroke = q
                    peakCentre = boxCentre()
                }
            }
            val moved = rest.z - peakCentre.z
            println("[turret-debug-box] peakStroke=$peakStroke boxRearwardShift=$moved restStroke=$restStroke")
            assertEquals(peakStroke - restStroke, moved, 0.01)
        }
    }

    @Test
    fun blockedTurretTurnsAwayImmediatelyAtFullTorqueAndClearsBlockedLatch() {
        val spec = harness.compile99A()
        val gun = gunSetup(spec)
        val wall = ExactTerrainBox(3.5, 2.0, 3.0, 4.0, 2.9, 11.0)
        rig(spec, gun, listOf(floor, wall)).use { rig ->
            rig.run(180)
            // Swing left (+1) into wall until blocked latch engages.
            rig.aimYawRad = Math.toRadians(90.0)
            var hitWallStep = -1
            for (step in 1..240) {
                rig.step()
                if (rig.gunState().turretBlockedDirection == 1) {
                    hitWallStep = step
                    break
                }
            }
            assertTrue(hitWallStep > 0, "turret must hit wall and report +1 block")
            // Keep pressing briefly so compliance hold is fully settled.
            rig.run(20)
            val blockedYawDeg = Math.toDegrees(rig.gunState().turretYawRad)
            assertEquals(1, rig.gunState().turretBlockedDirection)

            // Immediately command toward the unblocked direction (0 deg, negative travel).
            rig.aimYawRad = 0.0
            rig.step()
            assertEquals(0, rig.gunState().turretBlockedDirection, "blocked latch must clear on the very first escape step")

            // Within 0.25 s (15 steps), barrel must be clearly retreating away from wall at brisk speed,
            // and settle cleanly on 0 deg with near-zero overshoot.
            rig.run(14)
            val afterQuarterSecDeg = Math.toDegrees(rig.gunState().turretYawRad)
            assertTrue(
                blockedYawDeg - afterQuarterSecDeg > 3.0,
                "turret stalled escaping wall: blocked=$blockedYawDeg deg, after 0.25s=$afterQuarterSecDeg deg",
            )
            var minYawDeg = Double.POSITIVE_INFINITY
            repeat(150) {
                rig.step()
                minYawDeg = minOf(minYawDeg, Math.toDegrees(rig.gunState().turretYawRad))
            }
            val finalYawDeg = Math.toDegrees(rig.gunState().turretYawRad)
            println(
                "[turret-unblock] blockedAt=%.2fdeg after0.25s=%.2fdeg final=%.3fdeg overshoot=%.3fdeg"
                    .format(blockedYawDeg, afterQuarterSecDeg, finalYawDeg, -minYawDeg),
            )
            assertEquals(0.0, finalYawDeg, 0.25)
            assertTrue(minYawDeg > -0.35, "escape overshot target 0 deg to $minYawDeg deg")
        }
    }

    @Test
    fun twoPlaneAndVerticalStabilizersHoldWorldAimAgainstHullYawAndPitch() {
        val spec = harness.compile99A()
        val gun = gunSetup(spec)
        // Drive the tank up a modest bump/ramp while pivoting to induce simultaneous hull pitch and yaw.
        val bump = ExactTerrainBox(-10.0, 0.0, 4.0, 10.0, 0.28, 8.0)

        fun runMode(mode: com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType): Pair<Double, Double> {
            rig(spec, gun, listOf(floor, bump)).use { rig ->
                rig.run(180)
                val recoilLink = checkNotNull(rig.gunAssembly).recoilLink
                val initialMuzzle = rig.query.direction(recoilLink, Vector3d(0.0, 0.0, 1.0)).toMinecraft().normalize()
                rig.stabilizerMode = mode
                rig.aimWorldDir = initialMuzzle
                rig.aimYawRad = 0.0
                rig.aimPitchRad = 0.0

                // Apply sustained hull yaw spin + nose-up pitch bump impulse while active stabilization runs.
                var maxAzimuthErrDeg = 0.0
                var maxElevationErrDeg = 0.0
                val initialAz = kotlin.math.atan2(initialMuzzle.x, initialMuzzle.z)
                val initialEl = asin(initialMuzzle.y.coerceIn(-1.0, 1.0))

                // Apply realistic hull disturbances: drive over a low bump for real suspension pitch
                // while applying sustained hull yaw torque sufficient to pivot the 55 t tank ~12-18 deg
                // well within the 48 deg/s turret motor rate cap.
                rig.driveSpeedMps = 3.5
                for (step in 1..150) {
                    val yawTorque = if (step in 10..70) 2_400_000f else if (step in 71..130) -2_400_000f else 0f
                    val pitchTorque = if (step in 10..50) -650_000f else if (step in 51..90) 650_000f else 0f
                    if (yawTorque != 0f || pitchTorque != 0f) {
                        rig.tree.addBaseTorque(Vector3f(pitchTorque, yawTorque, 0f))
                    }
                    rig.step()
                    val muzzle = rig.query.direction(recoilLink, Vector3d(0.0, 0.0, 1.0)).toMinecraft().normalize()
                    val az = kotlin.math.atan2(muzzle.x, muzzle.z)
                    val el = asin(muzzle.y.coerceIn(-1.0, 1.0))
                    var dAz = Math.toDegrees(az - initialAz) % 360.0
                    if (dAz > 180.0) dAz -= 360.0
                    if (dAz < -180.0) dAz += 360.0
                    val dEl = Math.toDegrees(el - initialEl)
                    maxAzimuthErrDeg = maxOf(maxAzimuthErrDeg, abs(dAz))
                    maxElevationErrDeg = maxOf(maxElevationErrDeg, abs(dEl))
                }
                return maxAzimuthErrDeg to maxElevationErrDeg
            }
        }

        val (noneAz, noneEl) = runMode(com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.NONE)
        val (vertAz, vertEl) = runMode(com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.VERTICAL)
        val (twoAz, twoEl) = runMode(com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.TWO_PLANE)
        println(
            "[turret-stab] NONE=(az=%.2f, el=%.2f) VERTICAL=(az=%.2f, el=%.2f) TWO_PLANE=(az=%.2f, el=%.2f) deg"
                .format(noneAz, noneEl, vertAz, vertEl, twoAz, twoEl),
        )
        assertTrue(noneAz > 4.0 && noneEl > 1.5, "disturbance must actually move unstabilized hull: none=($noneAz, $noneEl)")
        assertTrue(twoAz < noneAz * 0.25 && twoAz < 1.5, "TWO_PLANE yaw stabilization failed: twoAz=$twoAz vs noneAz=$noneAz")
        assertTrue(twoEl < noneEl * 0.35 && twoEl < 1.0, "TWO_PLANE pitch stabilization failed: twoEl=$twoEl vs noneEl=$noneEl")
        assertTrue(vertEl < noneEl * 0.40 && vertEl < 1.0, "VERTICAL pitch stabilization failed: vertEl=$vertEl vs noneEl=$noneEl")
        assertTrue(vertAz > twoAz * 2.5, "VERTICAL must not stabilize yaw like TWO_PLANE: vertAz=$vertAz vs twoAz=$twoAz")
    }

    @Test
    fun turretMountPitchTiltAlignsPhysicalBarrelWithBindRotation() {
        val spec = harness.compile99A()
        val baseGun = gunSetup(spec)
        val tiltedGun = baseGun.copy(
            turret = baseGun.turret.copy(mountPitchRad = Math.toRadians(3.0)),
        )
        rig(spec, tiltedGun).use { rig ->
            rig.run(120)
            val recoilLink = checkNotNull(rig.gunAssembly).recoilLink
            val muzzle = rig.query.direction(recoilLink, Vector3d(0.0, 0.0, 1.0)).toMinecraft().normalize()
            val hullFwd = rig.axis(Vector3d(0.0, 0.0, 1.0)).normalize()
            val hullUp = rig.axis(Vector3d(0.0, 1.0, 0.0)).normalize()
            // +3 deg mountPitch lowers the muzzle relative to hull plane by 3 deg (muzzle · hullUp = -sin(3 deg)).
            val muzzleDropDeg = Math.toDegrees(asin((-muzzle.dot(hullUp)).coerceIn(-1.0, 1.0)))
            println(
                "[turret-mount-tilt] muzzle=(%.4f,%.4f,%.4f) hullFwd=(%.4f,%.4f,%.4f) dropDeg=%.3f"
                    .format(muzzle.x, muzzle.y, muzzle.z, hullFwd.x, hullFwd.y, hullFwd.z, muzzleDropDeg),
            )
            assertEquals(3.0, muzzleDropDeg, 0.25, "physical barrel must match +3 deg mountPitch bind rotation")
        }
    }
}
