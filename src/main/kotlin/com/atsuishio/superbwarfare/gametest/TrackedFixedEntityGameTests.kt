package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/** Whole production entity, including the turret/barrel mass and VehicleBody callbacks. */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedFixedEntityGameTests {
    private data class BodyObservation(
        val body: PhysicsRigidBody,
        var origin: org.joml.Vector3f? = null,
        var peak: Double = 0.0,
        var maxSpeed: Double = 0.0,
        var activeSamples: Int = 0,
        var samples: Int = 0,
        var finalState: String = "",
    )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_entity_park", batch = "fixed-entity-park", timeoutTicks = 30000)
    fun wholeEntityParksForThirtyPhysicsSeconds(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        for (x in -10..10) for (z in -10..10) {
            level.setBlock(origin.offset(x, 0, z), Blocks.STONE.defaultBlockState(), 3)
            for (y in 1..8) level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
        }
        val vehicle = ModEntities.ZTZ_99A.get().create(level) ?: error("99A could not be created")
        vehicle.setPos(origin.x + 0.5, origin.y + 4.0, origin.z + 0.5)
        level.addFreshEntity(vehicle)
        TrackedGameTestFixtures.onFinished(helper) { if (!vehicle.isRemoved) vehicle.discard() }
        val setup = AtomicReference<java.util.concurrent.CompletableFuture<Void>?>(null)
        val elapsed = AtomicReference(0.0)
        val peak = AtomicReference(0.0)
        val sleeping = AtomicReference(0)
        val bodyObservations = ConcurrentHashMap<String, BodyObservation>()
        helper.startSequence()
            .thenWaitUntil { helper.assertTrue(VehiclePhysics.hasBody(vehicle), "whole entity must assemble") }
            .thenExecute {
                setup.set(physics.submitTask("whole entity parking observation") {
                    val host = SparkPhysics.host(vehicle)
                    val hull = host.allPhysicsBodies["sbw_chassis"] as? PhysicsRigidBody ?: error("chassis missing")
                    val trackedBodies = host.allPhysicsBodies.entries.mapNotNull { (name, value) ->
                        (value as? PhysicsRigidBody)?.let { name to BodyObservation(it) }
                    }.toMap()
                    bodyObservations.putAll(trackedBodies)
                    var seconds = 0.0
                    var baseline = hull.getPhysicsLocation(null)
                    hull.onPostPhysicsTick {
                        val before = seconds
                        seconds += physics.stepSeconds
                        if (before < 20.0) baseline = hull.getPhysicsLocation(null)
                        if (seconds >= 20.0 && seconds <= 50.0) {
                            val p = hull.getPhysicsLocation(null)
                            val dx = p.x - baseline.x
                            val dz = p.z - baseline.z
                            peak.set(max(peak.get(), kotlin.math.sqrt((dx * dx + dz * dz).toDouble())))
                            sleeping.set(trackedBodies.values.count { !it.body.isActive })
                            trackedBodies.forEach { (name, observation) ->
                                val body = observation.body
                                val current = body.getPhysicsLocation(null)
                                if (seconds < 20.0 + physics.stepSeconds) observation.origin = org.joml.Vector3f(current.x, current.y, current.z)
                                val start = observation.origin ?: org.joml.Vector3f(current.x, current.y, current.z)
                                observation.peak = max(observation.peak, kotlin.math.sqrt(
                                    ((current.x - start.x) * (current.x - start.x) +
                                        (current.y - start.y) * (current.y - start.y) +
                                        (current.z - start.z) * (current.z - start.z)).toDouble(),
                                ))
                                observation.maxSpeed = max(observation.maxSpeed, body.getLinearVelocity(null).length().toDouble())
                                observation.samples++
                                if (body.isActive) observation.activeSamples++
                                observation.finalState = "active=${body.isActive} activation=${body.activationState} " +
                                    "sleep=${body.deactivationTime} velocity=${body.getLinearVelocity(null)} angular=${body.getAngularVelocity(null)}"
                            }
                        }
                        elapsed.set(seconds)
                    }
                }.thenApply<Void> { null })
            }
            .thenWaitUntil {
                helper.assertTrue(setup.get()?.isDone == true, "whole entity observation must start")
                setup.get()!!.join()
                helper.assertTrue(elapsed.get() >= 50.0, "whole entity requires 20 s settling and 30 s actual physics observation; elapsed=${elapsed.get()}")
            }
            .thenExecute {
                Mod.LOGGER.info("[whole-entity-park] seconds={} peakMm={} sleepingBodies={} bodies={} support={}",
                    elapsed.get(), peak.get() * 1000, sleeping.get(),
                    bodyObservations.entries.sortedByDescending { it.value.peak }.joinToString(" | ") { (name, value) ->
                        "$name peakMm=${value.peak * 1000} maxSpeed=${value.maxSpeed} active=${value.activeSamples}/${value.samples} ${value.finalState}"
                    }, VehiclePhysics.trackedRuntime(vehicle)?.lastSupportContacts())
                helper.assertTrue(peak.get() <= 0.005, "whole entity parked peak ${peak.get() * 1000} mm/30 physical seconds")
                vehicle.discard()
            }
            .thenWaitUntil { helper.assertTrue(VehiclePhysics.closeFuture(vehicle)?.isDone == true, "whole entity must release native bodies") }
            .thenSucceed()
    }
}
