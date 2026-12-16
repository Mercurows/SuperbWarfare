package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.physics.WheelStationSpec
import com.atsuishio.superbwarfare.physics.wheeled.WheeledTreeRuntime
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SnowLayerBlock
import net.minecraft.world.phys.Vec3
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.lang.management.ManagementFactory
import java.util.concurrent.CompletableFuture
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.tan

/**
 * Basic physics of the multibody wheeled vehicles: static support on every wheel,
 * independent suspension, steering geometry, the parking grip, the ramp terrain,
 * 60 Hz step time and teardown. Driving and handling are checked by the user in game.
 *
 * Needs the articulation Core (`-ParticulationLevel=true`), as the 99A tests do.
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object WheeledSuspensionGameTests {
    private const val NAMESPACE = "sbw_physics_wheeled"
    private const val DT = 1.0 / 60.0
    private const val BUDGET_MS = 1000.0 / 60.0

    /** Steps before the rest window starts (5 s), and the window (1 s). */
    private const val SETTLE_STEPS = 300
    private const val WINDOW_STEPS = 60

    private const val MAX_REST_SPEED_MPS = 0.05
    private const val MAX_REST_SPIN_RADPS = 0.05
    private const val MAX_WINDOW_DRIFT_M = 0.02
    private const val MAX_TILT_DEG = 2.0

    /** A wheel resting on the floor has its bottom this close to the floor top. */
    private const val MAX_WHEEL_HEIGHT_ERROR_M = 0.03

    /** A resting suspension keeps at least this distance to both of its stops. */
    private const val STOP_MARGIN_M = 0.01

    /** The wheels together carry the whole weight at rest, within this fraction. */
    private const val MAX_WEIGHT_ERROR = 0.03

    /** Two snow layers: a 0.125 m rise under one wheel. */
    private const val PATCH_HEIGHT_M = 0.125
    private const val MAX_WARP_ERROR_M = 0.02

    private const val PUSH_SPEED_MPS = 2.0

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-lav150", timeoutTicks = 500)
    fun lav150RestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.LAV_150.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-lav25", timeoutTicks = 500)
    fun lav25RestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.LAV_25.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-lavad", timeoutTicks = 500)
    fun lavAdRestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.LAV_AD.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-pickup", timeoutTicks = 500)
    fun pickUpRestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.SODAYO_PICK_UP.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-pickup-hmg", timeoutTicks = 500)
    fun pickUpHmgRestsOnItsWheels(helper: GameTestHelper) =
        restsOnItsWheels(helper, ModEntities.SODAYO_PICK_UP_HMG.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-pickup-tow", timeoutTicks = 500)
    fun pickUpTowRestsOnItsWheels(helper: GameTestHelper) =
        restsOnItsWheels(helper, ModEntities.SODAYO_PICK_UP_TOW.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-pickup-rocket", timeoutTicks = 500)
    fun pickUpRocketRestsOnItsWheels(helper: GameTestHelper) =
        restsOnItsWheels(helper, ModEntities.SODAYO_PICK_UP_ROCKET.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-truck", timeoutTicks = 500)
    fun truckRestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.TRUCK.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-fh77bw", timeoutTicks = 500)
    fun fh77bwRestsOnItsWheels(helper: GameTestHelper) = restsOnItsWheels(helper, ModEntities.FH_77BW.get())

    /** Released 2 m above a flat floor, every wheel ends up carrying its share, off its stops. */
    private fun <T : VehicleEntity> restsOnItsWheels(helper: GameTestHelper, type: EntityType<T>) {
        val window = RestWindow()
        wheeledCase(helper, type) { case ->
            window.time(case)
            if (case.step <= SETTLE_STEPS) return@wheeledCase null
            window.sample(case.runtime)
            if (case.step < SETTLE_STEPS + WINDOW_STEPS) return@wheeledCase null

            val observation = case.runtime.observe()
            val heights = observation.wheels.map { case.wheelBottomAboveFloor(it.side, it.index, it.travelM) }
            val weight = observation.totalTreeMassKg * case.settings.gravity
            val carried = observation.wheels.sumOf { it.groundImpulseNs } / DT
            val up = case.up()
            val tiltDeg = Math.toDegrees(kotlin.math.acos(up.y.coerceIn(-1.0, 1.0)))
            val summary = "${case.label} wheels=${observation.wheels.size} " +
                "grounded=${observation.wheels.count { it.groundImpulseNs > 0.0 }} " +
                "travel=[${observation.wheels.joinToString { "%.3f".format(it.travelM) }}] " +
                "loadN=[${observation.wheels.joinToString { "%.0f".format(it.groundImpulseNs / DT) }}] " +
                "staticLoadN=[${observation.wheels.joinToString { "%.0f".format(it.staticLoadN) }}] " +
                "carried/weight=${"%.4f".format(carried / weight)} " +
                "wheelHeight=[${heights.joinToString { "%.3f".format(it) }}] " +
                "speed=${"%.4f".format(window.maxSpeed)} spin=${"%.4f".format(window.maxSpin)} " +
                "drift=${"%.4f".format(window.drift)} tiltDeg=${"%.2f".format(tiltDeg)} ${window.timing(case)}"

            val violations = ArrayList<String>()
            if (observation.wheels.size != case.stations.size) violations += "one link per wheel station"
            if (observation.wheels.any { it.groundImpulseNs <= 0.0 }) violations += "every wheel grounded"
            if (abs(carried / weight - 1.0) > MAX_WEIGHT_ERROR) violations += "wheels carry the weight"
            if (heights.any { abs(it) > MAX_WHEEL_HEIGHT_ERROR_M }) violations += "wheels on the floor"
            if (observation.wheels.any {
                    it.travelM >= case.settings.suspensionTravelUp - STOP_MARGIN_M ||
                        it.travelM <= -case.settings.suspensionTravelDown + STOP_MARGIN_M
                }
            ) violations += "suspension off its stops"
            if (window.maxSpeed > MAX_REST_SPEED_MPS) violations += "linear rest"
            if (window.maxSpin > MAX_REST_SPIN_RADPS) violations += "angular rest"
            if (window.drift > MAX_WINDOW_DRIFT_M) violations += "no creep"
            if (tiltDeg > MAX_TILT_DEG) violations += "level hull"
            check(violations.isEmpty()) { "failed $violations: $summary" }
            summary
        }
    }

    /**
     * One wheel stands on a raised patch. On a rigid hull the twist of the four wheel
     * travels equals the twist of the ground, whatever the springs and masses are.
     */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-warp", timeoutTicks = 500)
    fun pickUpWheelsFollowUnevenGround(helper: GameTestHelper) {
        // Entity yaw 0: forward +Z, left +X. The front-left wheel stands near (1.5, 3.4).
        val patch: (ServerLevel, BlockPos) -> Unit = { level, origin ->
            val snow = Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 2)
            for (z in 2..4) level.setBlock(origin.offset(1, 1, z), snow, 2)
        }
        wheeledCase(helper, ModEntities.SODAYO_PICK_UP.get(), patch) { case ->
            if (case.step < SETTLE_STEPS) return@wheeledCase null
            val wheels = case.runtime.observe().wheels
            fun travel(side: WheelSide, index: Int) = wheels.single { it.side == side && it.index == index }.travelM
            val warp = (travel(WheelSide.LEFT, 0) - travel(WheelSide.RIGHT, 0)) -
                (travel(WheelSide.LEFT, 1) - travel(WheelSide.RIGHT, 1))
            val summary = "${case.label} warp=${"%.4f".format(warp)} expected=$PATCH_HEIGHT_M " +
                "travel=[${wheels.joinToString { "${it.side}${it.index}=%.3f".format(it.travelM) }}]"
            check(wheels.all { it.groundImpulseNs > 0.0 }) { "every wheel stays on the ground: $summary" }
            check(abs(warp - PATCH_HEIGHT_M) <= MAX_WARP_ERROR_M) { "independent travel: $summary" }
            summary
        }
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-steer-pickup", timeoutTicks = 500)
    fun pickUpFrontWheelsSteerAboutOneCentre(helper: GameTestHelper) =
        steersAboutOneCentre(helper, ModEntities.SODAYO_PICK_UP.get(), expectedSteered = 2)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-steer-lav25", timeoutTicks = 500)
    fun lav25FourFrontWheelsSteerAboutOneCentre(helper: GameTestHelper) =
        steersAboutOneCentre(helper, ModEntities.LAV_25.get(), expectedSteered = 4)

    /** Holding "right" while parked: every steered wheel points square to one turn centre. */
    private fun <T : VehicleEntity> steersAboutOneCentre(
        helper: GameTestHelper,
        type: EntityType<T>,
        expectedSteered: Int,
    ) {
        wheeledCase(helper, type, holdRight = true) { case ->
            if (case.step < SETTLE_STEPS) return@wheeledCase null
            val observation = case.runtime.observe()
            val steered = observation.wheels.filter { it.steered }
            val fixed = observation.wheels.filterNot { it.steered }
            val pivotZ = fixed.map { case.station(it.side, it.index).center.z }.average()
            // Where each wheel's axle line crosses the line of the fixed axles.
            val centresX = steered.map {
                val station = case.station(it.side, it.index)
                station.center.x + (station.center.z - pivotZ) / tan(it.steerRad)
            }
            val summary = "${case.label} lead=${"%.3f".format(observation.leadSteerRad)} " +
                "angles=[${steered.joinToString { "${it.side}${it.index}=%.3f".format(it.steerRad) }}] " +
                "turnCentreX=[${centresX.joinToString { "%.3f".format(it) }}]"
            check(steered.size == expectedSteered) { "steered wheel count: $summary" }
            check(steered.all { it.steerRad < -0.1 }) { "a right turn points the wheels right: $summary" }
            check(fixed.all { it.steerRad == 0.0 }) { "rear wheels stay straight: $summary" }
            check(centresX.max() - centresX.min() <= 0.05) { "one common turn centre: $summary" }
            check(centresX.all { it < 0.0 }) { "turn centre on the right: $summary" }
            summary
        }
    }

    /** A shove at the centre of mass is stopped by the parked tyres, along and across. */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-push", timeoutTicks = 700)
    fun parkedPickUpStopsAfterAShove(helper: GameTestHelper) {
        val settings = VehiclePhysicsSettings()
        val phase = SETTLE_STEPS
        var start = Vec3.ZERO
        var axis = Vec3.ZERO
        val results = ArrayList<String>()
        wheeledCase(helper, ModEntities.SODAYO_PICK_UP.get()) { case ->
            val alongStep = phase
            val acrossStep = phase * 2
            when (case.step) {
                alongStep, acrossStep -> {
                    axis = if (case.step == alongStep) case.direction(Vec3(0.0, 0.0, 1.0))
                    else case.direction(Vec3(1.0, 0.0, 0.0))
                    start = case.position()
                    val mass = case.runtime.observe().totalTreeMassKg
                    case.body.impulse(axis.scale(mass * PUSH_SPEED_MPS))
                }
                alongStep + 90, acrossStep + 90 -> {
                    val along = case.step < acrossStep
                    // Stopping distance v^2 / (2 a) with the brake limit, or the sideways grip.
                    val deceleration = if (along) settings.wheelBrakeDeceleration.toDouble()
                    else settings.wheelLateralFriction * settings.gravity
                    val expected = PUSH_SPEED_MPS * PUSH_SPEED_MPS / (2.0 * deceleration)
                    val moved = case.position().subtract(start).dot(axis)
                    val speed = case.velocity().length()
                    val summary = "${if (along) "along" else "across"} moved=${"%.3f".format(moved)} " +
                        "expected=${"%.3f".format(expected)} speed=${"%.4f".format(speed)} " +
                        "upY=${"%.4f".format(case.up().y)}"
                    check(moved > expected * 0.5 && moved < expected * 2.5) { "stopping distance: $summary" }
                    check(speed <= MAX_REST_SPEED_MPS) { "back at rest: $summary" }
                    results += summary
                }
            }
            if (case.step < acrossStep + 90) null else "${case.label} $results"
        }
    }

    /** A one block step ahead becomes the same planar ramp the 99A drives on. */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "wheeled-ramp", timeoutTicks = 500)
    fun pickUpGetsRampTerrainAtAStep(helper: GameTestHelper) {
        val step: (ServerLevel, BlockPos) -> Unit = { level, origin ->
            for (x in -4..4) level.setBlock(origin.offset(x, 1, 8), Blocks.STONE.defaultBlockState(), 2)
        }
        wheeledCase(helper, ModEntities.SODAYO_PICK_UP.get(), step) { case ->
            if (case.step < 120) return@wheeledCase null
            val ramps = case.runtime.terrainRampCount()
            val mesh = case.runtime.terrainDebugMesh()
            val rampTriangles = mesh?.rampTriangles?.count { it } ?: 0
            if (ramps > 0 && mesh != null && rampTriangles > 0) {
                return@wheeledCase "${case.label} ramps=$ramps rampTriangles=$rampTriangles triangles=${mesh.triangleCount}"
            }
            if (case.step < 200) return@wheeledCase null
            val summary = "${case.label} ramps=$ramps rampTriangles=$rampTriangles triangles=${mesh?.triangleCount ?: 0}"
            error("stationary pickup facing 1-block step must build ramp with speed gate disabled: $summary")
        }
    }

    /** One placed vehicle seen from the physics thread. */
    private class Case(
        val label: String,
        val body: VehicleBody,
        val runtime: WheeledTreeRuntime,
        val stations: List<WheelStationSpec>,
        val settings: VehiclePhysicsSettings,
        val floorY: Double,
        val physicsStepNanos: () -> Long,
        val backlog: () -> Int,
    ) {
        var step = 0
        var stepCpuNanos = 0L

        fun position(): Vec3 = runtime.baseMotion().position().let { Vec3(it.x(), it.y(), it.z()) }

        fun velocity(): Vec3 = runtime.baseMotion().velocity().let { Vec3(it.x(), it.y(), it.z()) }

        /** A chassis-local direction in world coordinates. */
        fun direction(local: Vec3): Vec3 {
            val v = runtime.rotation().transform(org.joml.Vector3f(local.x.toFloat(), local.y.toFloat(), local.z.toFloat()))
            return Vec3(v.x.toDouble(), v.y.toDouble(), v.z.toDouble())
        }

        fun up(): Vec3 = direction(Vec3(0.0, 1.0, 0.0))

        fun station(side: WheelSide, index: Int): WheelStationSpec =
            stations.single { it.side == side && it.index == index }

        fun wheelBottomAboveFloor(side: WheelSide, index: Int, travelM: Double): Double {
            val station = station(side, index)
            val centre = position().add(direction(station.center.add(0.0, travelM, 0.0)))
            return centre.y - station.contactRadius - floorY
        }
    }

    /**
     * Spawns [type] in the 99A's sealed flat chamber, calls [onStep] after every solved step
     * until it returns a summary, then removes the vehicle and checks nothing is left.
     */
    private fun <T : VehicleEntity> wheeledCase(
        helper: GameTestHelper,
        type: EntityType<T>,
        build: (ServerLevel, BlockPos) -> Unit = { _, _ -> },
        holdRight: Boolean = false,
        onStep: (Case) -> String?,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val floorY = origin.y + 1.0
        TrackedStaticContactGameTests.prepareSealedChamber(level, origin, halfX = 11, halfZ = 11)
        build(level, origin)
        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + .5, origin.y + 3.0, origin.z + .5)
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick {
            TrackedGameTestFixtures.pace(helper)
            if (holdRight && !vehicle.isRemoved) vehicle.rightInputDown = true
        }

        val finished = CompletableFuture<String>()
        val subscriptions = ArrayList<Subscription>()
        var teardown: CompletableFuture<*>? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscriptions.forEach { it.dispose() }
            if (!vehicle.isRemoved) vehicle.discard()
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[vehicle]?.let { it.ready && it.wheeledTree != null } == true,
                    "$label must assemble as a wheeled multibody",
                )
            }
            .thenExecute {
                val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                val layout = checkNotNull(VehiclePhysics.groundLayout(vehicle).layout) { "$label has no wheel layout" }
                val settings = vehicle.computed().physics
                physics.submitTask("observe $label") {
                    try {
                        val case = Case(
                            label, body, checkNotNull(body.wheeledTree), layout.stations, settings, floorY,
                            { physics.latestFrame.stepNanos / physics.latestFrame.metrics.substepCount.coerceAtLeast(1) },
                            { physics.stepProgress.pendingSteps.toInt() },
                        )
                        val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                        val threads = ManagementFactory.getThreadMXBean()
                        var cpuStart = 0L
                        subscriptions += chassis.onPrePhysicsTick { cpuStart = threads.currentThreadCpuTime }
                        subscriptions += chassis.onPostPhysicsTick {
                            if (finished.isDone) return@onPostPhysicsTick
                            try {
                                case.step++
                                case.stepCpuNanos = threads.currentThreadCpuTime - cpuStart
                                onStep(case)?.let { summary ->
                                    Mod.LOGGER.info("[wheeled-gametest] {}", summary)
                                    finished.complete(summary)
                                }
                            } catch (failure: Throwable) {
                                Mod.LOGGER.info("[wheeled-gametest] FAILED {}", failure.message)
                                finished.completeExceptionally(failure)
                            }
                        }
                    } catch (failure: Throwable) {
                        finished.completeExceptionally(failure)
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(finished.isDone, "$label observation must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, finished)
            }
            .thenExecute {
                subscriptions.forEach { it.dispose() }
                subscriptions.clear()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardown = physics.submitTask("verify $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label left bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardown)
                helper.assertTrue(verified.isDone, "$label teardown check must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    /** Extremes of the chassis motion and the step times of a rest case; physics thread only. */
    private class RestWindow {
        private val wallMs = ArrayList<Double>(SETTLE_STEPS + WINDOW_STEPS)
        private val cpuMs = ArrayList<Double>(SETTLE_STEPS + WINDOW_STEPS)
        var maxSpeed = 0.0
        var maxSpin = 0.0
        var drift = 0.0
        private var start: Vec3? = null

        fun time(case: Case) {
            wallMs += case.physicsStepNanos() / 1.0e6
            cpuMs += case.stepCpuNanos / 1.0e6
        }

        fun sample(runtime: WheeledTreeRuntime) {
            val motion = runtime.baseMotion()
            val position = Vec3(motion.position().x(), motion.position().y(), motion.position().z())
            val first = start ?: position.also { start = it }
            val velocity = motion.velocity()
            val spin = motion.angularVelocity()
            maxSpeed = max(maxSpeed, hypot(hypot(velocity.x(), velocity.y()), velocity.z()))
            maxSpin = max(maxSpin, hypot(hypot(spin.x(), spin.y()), spin.z()))
            drift = max(drift, hypot(position.x - first.x, position.z - first.z))
        }

        /** Timing without the first second, which includes first-contact class loading. */
        fun timing(case: Case): String {
            fun describe(name: String, samples: List<Double>): String {
                val sorted = samples.drop(60).sorted()
                return "$name(mean=${"%.3f".format(sorted.average())}," +
                    "p95=${"%.3f".format(sorted[(sorted.size * 0.95).toInt()])}," +
                    "max=${"%.3f".format(sorted.last())},over=${sorted.count { it > BUDGET_MS }}/${sorted.size})"
            }
            return "${describe("levelStepWallMs", wallMs)} ${describe("chassisTickCpuMs", cpuMs)} " +
                "backlogEnd=${case.backlog()}"
        }
    }
}
