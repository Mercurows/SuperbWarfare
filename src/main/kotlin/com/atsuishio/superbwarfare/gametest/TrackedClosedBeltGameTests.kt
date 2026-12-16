package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Blocks
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.atomic.AtomicReference

/** Full production entity, split intervals, real terrain, same-update snapshots and teardown. */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedClosedBeltGameTests {
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_closed_belt", timeoutTicks = 60000)
    fun fullEntitySupportsAndDrivesWithEqualClosedLoops(helper: GameTestHelper) = runScenario(helper, false)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_closed_belt_fast", timeoutTicks = 120000)
    fun highSpeedEntityKeepsItsHullTracksAndTerrainContacts(helper: GameTestHelper) = runScenario(helper, true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_closed_belt_maneuvers", timeoutTicks = 2400)
    fun fullEntityBrakesReversesAndFallsAtNormalGravity(helper: GameTestHelper) = runScenario(helper, false, true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_closed_belt_slope", timeoutTicks = 2400)
    fun fullEntityKeepsItsMaterialLoopsWhileClimbing(helper: GameTestHelper) = runScenario(helper, false, slope = true)

    private fun runScenario(helper: GameTestHelper, highSpeed: Boolean, maneuvers: Boolean = false, slope: Boolean = false) {
        val level = helper.getLevel()
        // This is an isolated mechanism/performance fixture. Natural mobs in
        // the fresh world's spawn chunks otherwise add hundreds of kinematic
        // proxies and terrain activation regions unrelated to the vehicle.
        level.gameRules.getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(false, level.server)
        level.allEntities.filterIsInstance<net.minecraft.world.entity.Mob>().toList().forEach { it.discard() }
        Mod.LOGGER.info("[continuous-fixture-entities] {}", level.allEntities.groupingBy { it.javaClass.simpleName }.eachCount())
        val physics = SparkPhysics.get(level)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        fun yieldToPhysics() = TrackedGameTestFixtures.pace(helper)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val endSeconds = if (maneuvers) 15.0 else if (highSpeed) 18.0 else if (slope) 12.0 else 8.0
        for (x in -12..12) for (z in (if (maneuvers) -80 else -12)..(if (highSpeed) 220 else if (slope) 80 else 30)) {
            level.setBlock(origin.offset(x, 0, z), Blocks.STONE.defaultBlockState(), 3)
            for (y in 1..8) level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
            if (slope && z >= 10) {
                val rise = minOf(3, 1 + (z - 10) / 4)
                for (y in 1..rise) level.setBlock(origin.offset(x, y, z), Blocks.STONE.defaultBlockState(), 3)
            }
        }
        val vehicle = ModEntities.ZTZ_99A.get().create(level) ?: error("99A could not be created")
        vehicle.setPos(origin.x + .5, origin.y + (if (maneuvers) 7.0 else 3.0), origin.z + .5)
        level.addFreshEntity(vehicle)
        TrackedGameTestFixtures.onFinished(helper) {
            Mod.LOGGER.info("[continuous-fixture-finish] removed={} reason={} health={} wreck={} runtime={} pose={}",
                vehicle.isRemoved, vehicle.removalReason, vehicle.health, vehicle.isWreck,
                VehiclePhysics.trackedRuntime(vehicle)?.let { "created=${it.isCreated} ${it.terrainDiagnostics()}" },
                vehicle.position())
            vehicle.getFirstPassenger()?.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
        }
        val setup = AtomicReference<java.util.concurrent.CompletableFuture<*>?>(null)
        val seconds = AtomicReference(0.0)
        val distance = AtomicReference(0.0)
        val worstGap = AtomicReference(0.0)
        val minHeight = AtomicReference(Double.POSITIVE_INFINITY)
        val maxHeight = AtomicReference(Double.NEGATIVE_INFINITY)
        val observedUpdates = AtomicReference(0)
        val peakSpeed = AtomicReference(0.0)
        val angularPeak = AtomicReference(0.0)
        val angularStep = AtomicReference(0.0)
        val geometryChanged = java.util.concurrent.atomic.AtomicBoolean(false)
        val terrainHolds = AtomicReference(0L)
        val sharedTerrain = AtomicReference(0)
        val brakeSpeed = AtomicReference(Double.NaN)
        val reverseSpeed = AtomicReference(Double.NaN)
        val freeFallAcceleration = AtomicReference(Double.NaN)
        val wallStarted = AtomicReference(0L)
        val lateralPeak = AtomicReference(0.0)
        val idlerPeak = AtomicReference(0.0)
        val extensionPeak = AtomicReference(0.0)
        var driver: net.minecraft.world.entity.player.Player? = null
        var inputSequence = 1L
        helper.startSequence()
            .thenWaitUntil {
                yieldToPhysics()
                helper.assertTrue(VehiclePhysics.trackedRuntime(vehicle)?.isCreated == true, "closed runtime must assemble")
            }
            .thenExecute {
                setup.set(physics.submitTask("closed material entity observation") {
                    val host = SparkPhysics.host(vehicle)
                    val hull = host.allPhysicsBodies["sbw_chassis"] as? PhysicsRigidBody ?: error("chassis missing")
                    val runtime = VehiclePhysics.trackedRuntime(vehicle) ?: error("tracked runtime missing")
                    require(hull.collideWithOwnerGroups and cn.solarmoon.spark_core.physics.body.CollisionGroups.TRACK_LINK == 0) {
                        "fixed top and wheel mounts must not fight same-owner hull/track contacts"
                    }
                    runtime.captureCollisionForDiagnostics = true
                    var elapsed = 0.0
                    var baselineZ = hull.getPhysicsLocation(null).z
                    var gap = 0.0
                    val bodyId = hull.nativeId()
                    var lastRevision: Long? = null
                    var lastAngular = hull.getAngularVelocity(null).clone()
                    var lastTerrain = emptySet<Long>()
                    var holdsAtStart = 0L
                    var airborneElapsed = 0.0
                    var airborneStartVy: Double? = null
                    var airborneHoldCount = runtime.terrainHoldCount
                    var terrainStarted = false
                    var nextCheckpoint = 1.0
                    val assembly = physics.world.rigidBodyList.filter { it.owner === host && it.isDynamic }
                    val totalMass = assembly.sumOf { it.mass.toDouble() }
                    require(kotlin.math.abs(totalMass - runtime.spec.massKg) < 1.0) {
                        "free-fall observation must include the complete assembly: $totalMass kg"
                    }
                    fun centerVelocityY() = assembly.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / totalMass
                    hull.onPostPhysicsTick {
                        if (!terrainStarted) {
                            if (!runtime.terrainReady()) return@onPostPhysicsTick
                            terrainStarted = true
                            wallStarted.set(System.nanoTime())
                        }
                        elapsed += physics.stepSeconds
                        val currentAngular = hull.getAngularVelocity(null)
                        val deltaAngular = currentAngular.distance(lastAngular).toDouble()
                        lastAngular.set(currentAngular)
                        val contacts = runtime.lastSupportContacts()
                        val airborne = runtime.terrainReady() && runtime.terrainHeldBodyCount() == 0 &&
                            contacts.left.runImpulseNs == 0.0 && contacts.right.runImpulseNs == 0.0 &&
                            contacts.chassisImpulseNs == 0.0
                        if (maneuvers && !airborne && freeFallAcceleration.get().isNaN()) {
                            airborneStartVy = null
                            airborneElapsed = 0.0
                        }
                        if (runtime.terrainHoldCount != airborneHoldCount && freeFallAcceleration.get().isNaN()) {
                            airborneStartVy = null
                            airborneElapsed = 0.0
                        }
                        airborneHoldCount = runtime.terrainHoldCount
                        if (maneuvers && airborne && elapsed < 1.0) {
                            val vy = centerVelocityY()
                            if (airborneStartVy == null) airborneStartVy = vy else {
                                airborneElapsed += physics.stepSeconds
                                if (airborneElapsed >= .2 && freeFallAcceleration.get().isNaN()) {
                                    freeFallAcceleration.set((vy - airborneStartVy!!) / airborneElapsed)
                                    Mod.LOGGER.info("[continuous-freefall] elapsed={} acceleration={} mass={} bodies={}",
                                        elapsed, freeFallAcceleration.get(), totalMass, assembly.map {
                                            "id=${it.nativeId()} mass=${it.mass} gravity=${it.getGravity(null)} velocity=${it.getLinearVelocity(null)} factors=${it.getLinearFactor(null)}"
                                        })
                                }
                            }
                        }
                        if (maneuvers && elapsed in 9.9..10.0) brakeSpeed.set(hull.getLinearVelocity(null).z.toDouble())
                        if (maneuvers && elapsed >= 14.5) reverseSpeed.set(hull.getLinearVelocity(null).z.toDouble())
                        if (elapsed < 5.0) baselineZ = hull.getPhysicsLocation(null).z
                        if (elapsed < 5.0) holdsAtStart = runtime.terrainHoldCount
                        if (elapsed >= 5.0 && elapsed < endSeconds) {
                            lateralPeak.set(maxOf(lateralPeak.get(), runtime.beltLateralOffsets().values.maxOrNull() ?: 0.0))
                            extensionPeak.set(maxOf(extensionPeak.get(), runtime.beltPinExtensions().values.maxOrNull() ?: 0.0))
                            peakSpeed.set(maxOf(peakSpeed.get(), hull.getLinearVelocity(null).z.toDouble()))
                            angularPeak.set(maxOf(angularPeak.get(), currentAngular.length().toDouble()))
                            angularStep.set(maxOf(angularStep.get(), deltaAngular))
                            val currentTerrain = runtime.terrainBodyIds()
                            if (lastTerrain.isNotEmpty() && currentTerrain != lastTerrain && currentTerrain.intersect(lastTerrain).isNotEmpty())
                                sharedTerrain.set(sharedTerrain.get() + 1)
                            lastTerrain = currentTerrain
                            terrainHolds.set(runtime.terrainHoldCount - holdsAtStart)
                            val y = hull.getPhysicsLocation(null).y.toDouble() - origin.y
                            minHeight.set(minOf(minHeight.get(), y))
                            maxHeight.set(maxOf(maxHeight.get(), y))
                            val state = runtime.latestRenderState()
                            if (state != null) {
                                require(state.collision?.finite() == true && state.collision.update == state.update &&
                                    state.collision.segmentCount > 0) { "collision OBBs must remain in the same snapshot as the moving vehicle" }
                                if (lastRevision == null) lastRevision = state.revision
                                if (hull.nativeId() != bodyId || lastRevision != state.revision) geometryChanged.set(true)
                                for ((sideIndex, side) in listOf(state.left, state.right).withIndex()) {
                                    val compiled = runtime.spec.side(com.atsuishio.superbwarfare.physics.tracked.TrackedSide.entries[sideIndex])
                                    idlerPeak.set(maxOf(idlerPeak.get(), side.wheels.maxOf { kotlin.math.abs(it.tension) }))
                                    require(compiled.segmentedEnvelopeRuns && compiled.physicalRuns.single().links.size == 12)
                                    require(side.segments.count { it.id == "top" } == 1 &&
                                        side.segments.count { it.id.startsWith("span_") } == 12) {
                                        "continuous belt must publish its animated fixed return, two single inclines and ten lower bodies"
                                    }
                                    require(side.finite()) { "split physical path snapshot must remain finite" }
                                    val observedGap = runtime.beltWorstPinGaps()[compiled.side] ?: error("continuous hinge diagnostic missing")
                                    if (observedGap > maxOf(.02, gap + .002)) Mod.LOGGER.info(
                                        "[continuous-gap] seconds={} side={} gaps={} lengths={}", elapsed, compiled.side,
                                        runtime.continuousJointGapsM()[compiled.side], side.segments.map { it.id to it.length })
                                    gap = maxOf(gap, observedGap)
                                }
                                observedUpdates.set(observedUpdates.get() + 1)
                            }
                            worstGap.set(gap)
                            distance.set((hull.getPhysicsLocation(null).z - baselineZ).toDouble())
                        }
                        seconds.set(elapsed)
                        if (elapsed >= nextCheckpoint) {
                            nextCheckpoint = kotlin.math.floor(elapsed) + 1.0
                            Mod.LOGGER.info("[closed-belt-checkpoint] simulation={} wall={} speed={} lateralPeak={} extensionPeak={} pinGap={} idlerPeak={} holds={} gravity={}",
                                elapsed, (System.nanoTime() - wallStarted.get()) / 1e9,
                                hull.getLinearVelocity(null).z, lateralPeak.get(), extensionPeak.get(), worstGap.get(),
                                idlerPeak.get(), runtime.terrainHoldCount, freeFallAcceleration.get())
                        }
                    }
                })
            }
            .thenWaitUntil {
                yieldToPhysics()
                helper.assertTrue(setup.get()?.isDone == true, "observation setup must complete")
                setup.get()!!.join()
                check(!vehicle.isRemoved) { "entity removed during settling: ${vehicle.removalReason} health=${vehicle.health} wreck=${vehicle.isWreck}" }
                helper.assertTrue(seconds.get() >= 5.0, "requires 5 settling physics seconds: ${seconds.get()}")
            }
            .thenExecute {
                vehicle.energy = vehicle.maxEnergy
                val player = helper.makeMockPlayer()
                driver = player
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                helper.assertTrue(vehicle.getFirstPassenger() === player, "mock driver must occupy the driver seat")
                VehiclePhysics.serverInput(vehicle, 0b00000100.toShort(), 1L, player)
                if (highSpeed) vehicle.power = 1f
            }
            .thenWaitUntil {
                yieldToPhysics()
                check(!vehicle.isRemoved) { "entity removed during drive: ${vehicle.removalReason} health=${vehicle.health} wreck=${vehicle.isWreck}" }
                vehicle.energy = vehicle.maxEnergy
                val input = when {
                    maneuvers && seconds.get() >= 10.0 -> 0b00001000
                    maneuvers && seconds.get() >= 8.0 -> 0b00010000
                    else -> 0b00000100
                }
                driver?.let { VehiclePhysics.serverInput(vehicle, input.toShort(), ++inputSequence, it) }
                helper.assertTrue(seconds.get() >= endSeconds, "requires actual $endSeconds physics seconds: ${seconds.get()}")
            }
            .thenExecute {
                val runtime = VehiclePhysics.trackedRuntime(vehicle) ?: error("runtime missing")
                Mod.LOGGER.info("[closed-belt-entity] seconds={} distance={} minHeight={} maxPinGap={} updates={} support={}",
                    seconds.get(), distance.get(), minHeight.get(), worstGap.get(), observedUpdates.get(), runtime.lastSupportContacts())
                Mod.LOGGER.info("[closed-belt-stability] fast={} peakSpeed={} omega={} deltaOmega={} reset={} holds={} retainedTerrain={} command={}",
                    highSpeed, peakSpeed.get(), angularPeak.get(), angularStep.get(), geometryChanged.get(), terrainHolds.get(),
                    sharedTerrain.get(), VehiclePhysics.driveCommand(vehicle))
                Mod.LOGGER.info("[closed-belt-guidance] lateralPeak={} idlerPeak={} extensionPeak={}",
                    lateralPeak.get(), idlerPeak.get(), extensionPeak.get())
                val wallSeconds = (System.nanoTime() - wallStarted.get()) / 1e9
                if (maneuvers) Mod.LOGGER.info("[closed-belt-maneuvers] gravity={} brake={} reverse={} simulated={} wall={} diagnostics={}",
                    freeFallAcceleration.get(), brakeSpeed.get(), reverseSpeed.get(), seconds.get(), wallSeconds, runtime.terrainDiagnostics())
                helper.assertTrue(observedUpdates.get() > 0, "material snapshots must be published")
                helper.assertTrue((if (maneuvers) peakSpeed.get() > .5 else distance.get() > .25),
                    "axle motors must move the full entity: ${distance.get()} m")
                helper.assertTrue(minHeight.get() > 1.0, "links must support the entity: ${minHeight.get()}")
                helper.assertTrue(worstGap.get() < .02, "20 mm closure diagnostic: ${worstGap.get()}")
                helper.assertTrue(runtime.runCount == runtime.spec.totalPhysicalRunCount &&
                    runtime.endJointCount == runtime.spec.sides.values.sumOf { s -> s.physicalRuns.sumOf { it.externals.size } } &&
                    runtime.physicalRunBodyCount == runtime.spec.totalPhysicalLinkCount,
                    "both continuous sides must install their compiled moving plates and external joints")
                helper.assertTrue(runtime.lastSupportContacts().left.wheelCount == 0 &&
                    runtime.lastSupportContacts().right.wheelCount == 0, "wheels must not bypass the track to support ground")
                helper.assertTrue(!geometryChanged.get(), "ordinary driving must not reset or recreate the hull/track assembly")
                helper.assertTrue(lateralPeak.get() < .03, "30 mm lateral diagnostic: ${lateralPeak.get()}")
                helper.assertTrue(idlerPeak.get() == 0.0, "production end wheels have no tensioner travel")
                if (highSpeed) {
                    helper.assertTrue(peakSpeed.get() >= 8.0 && distance.get() > 15.0, "must actually exercise high speed")
                    helper.assertTrue(angularPeak.get() < 1.0 && angularStep.get() < .15, "no violent flat-ground angular impulses")
                    helper.assertTrue(terrainHolds.get() == 0L, "loaded flat terrain must not repeatedly freeze the mechanism")
                    helper.assertTrue(sharedTerrain.get() > 0, "moving windows must retain native terrain support tiles")
                }
                if (maneuvers) {
                    helper.assertTrue(kotlin.math.abs(freeFallAcceleration.get() + 9.81) < .5,
                        "whole-assembly free fall must follow gravity: ${freeFallAcceleration.get()}")
                    helper.assertTrue(kotlin.math.abs(brakeSpeed.get()) < 1.0, "braking must stop forward motion")
                    helper.assertTrue(reverseSpeed.get() < -.5, "reverse must move the complete vehicle")
                    helper.assertTrue(terrainHolds.get() == 0L, "loaded terrain must not freeze the vehicle")
                    helper.assertTrue(seconds.get() / wallSeconds > .8, "physics must keep up with real time")
                }
                if (slope) {
                    Mod.LOGGER.info("[closed-belt-slope] distance={} minHeight={} maxHeight={} gap={}",
                        distance.get(), minHeight.get(), maxHeight.get(), worstGap.get())
                    helper.assertTrue(distance.get() > 12.0 && maxHeight.get() - minHeight.get() > 1.0,
                        "must actually climb the authored slope")
                    helper.assertTrue(terrainHolds.get() == 0L, "slope terrain must remain available")
                }
                vehicle.getFirstPassenger()?.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                yieldToPhysics()
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "entity must release native bodies")
                helper.assertTrue(close?.isCompletedExceptionally == false, "native teardown must succeed")
            }
            .thenSucceed()
    }


}
