package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.tracked.CompiledTrackSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedRunSpecs
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import kotlinx.serialization.json.Json
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Blocks
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * S2 gate: the production [TrackedVehicleRuntime], not a fixture.
 *
 * The B2 fixtures prove the mechanism semantics; this proves the **runtime**
 * composes the same pieces for a whole vehicle and can be torn down cleanly.
 * It uses both sides, so the count assertions cover the real vehicle scale:
 * 8 wheel bodies and 8 runs per side, 16 external end constraints per side.
 *
 * The chassis is static here on purpose. This test asks whether assembly and
 * teardown are correct, not whether the vehicle is held up; load carrying is
 * B2.3/B2.4, and a moving hull would make anchor gaps unmeasurable.
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedVehicleRuntimeGameTests {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun resource(path: String): String {
        val stream = TrackedVehicleRuntimeGameTests::class.java.classLoader.getResourceAsStream(path)
            ?: error("missing classpath resource $path")
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun chassisSpace(chassis: PhysicsRigidBody): PhysicsSpace =
        checkNotNull(chassis.collisionSpace as? PhysicsSpace) { "The chassis must belong to the Level's physics space" }

    private fun compile(): TrackedVehicleSpec = TrackedVehicleCompiler.compile(
        "superbwarfare:ztz_99a",
        json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            resource("data/superbwarfare/sbw/tracked/ztz_99a.json"),
        ),
        resource("assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json"),
    ).requireSpec()

    @JvmStatic
    @GameTest(template = "empty", timeoutTicks = 800)
    fun theProductionRuntimeAssemblesAndTearsDownBothSides(helper: GameTestHelper) {
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        val physics = SparkPhysics.get(helper.getLevel())
        val anchor = helper.absolutePos(BlockPos.ZERO)
        for (x in -4..4) {
            for (z in -5..5) {
                for (y in 1..8) {
                    helper.getLevel().setBlock(anchor.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }

        val spec = compile()
        val left: CompiledTrackSide = spec.side(TrackedSide.LEFT)
        val right: CompiledTrackSide = spec.side(TrackedSide.RIGHT)
        helper.assertTrue(
            TrackedRunSpecs.compileRuns(spec, TrackedSide.LEFT).size == left.runs.size,
            "left runs must match the compiled side",
        )

        val host = object : PhysicsHost {
            override val physicsLevel: PhysicsLevel get() = physics
            override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()
        }

        val origin = Vector3f(anchor.x + 0.5f, anchor.y + 5f, anchor.z + 0.5f)
        val chassis = PhysicsRigidBody(BoxCollisionShape(0.9f, 0.4f, 1.6f), 0f)
        val closeFuture = java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>?>(null)
        val runtime = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val originalErp = java.util.concurrent.atomic.AtomicReference(0f)
        val solverCheck = java.util.concurrent.atomic.AtomicReference<CompletableFuture<*>?>(null)
        val resetCheck = java.util.concurrent.atomic.AtomicReference<CompletableFuture<*>?>(null)
        val rejected = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val rejectedCreate = java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>?>(null)
        val admissionCheck = java.util.concurrent.atomic.AtomicReference<CompletableFuture<*>?>(null)
        val bodyCount = java.util.concurrent.atomic.AtomicInteger()
        val jointCount = java.util.concurrent.atomic.AtomicInteger()
        val admissionBodies = java.util.concurrent.atomic.AtomicReference<Map<Long, String>>(emptyMap())
        val previousEpoch = java.util.concurrent.atomic.AtomicLong()
        val recoveryCheck = java.util.concurrent.atomic.AtomicReference<CompletableFuture<*>?>(null)
        val probe = java.util.concurrent.atomic.AtomicReference<PhysicsRigidBody?>(null)
        val probeY = java.util.concurrent.atomic.AtomicReference(0f)
        val secondChassis = PhysicsRigidBody(BoxCollisionShape(.9f, .4f, 1.6f), 0f)
        val secondHost = object : PhysicsHost {
            override val physicsLevel: PhysicsLevel get() = physics
            override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()
        }
        val secondRuntime = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val survivorPrepared = java.util.concurrent.atomic.AtomicLong()
        TrackedGameTestFixtures.onFinished(helper) {
            val cleanup = runtime.get()?.closeAsync() ?: CompletableFuture.completedFuture(null)
            cleanup.thenCompose { physics.removeBody(chassis) }.thenCompose {
                probe.get()?.let { physics.removeBody(it) } ?: CompletableFuture.completedFuture(null)
            }.thenCompose { secondRuntime.get()?.closeAsync() ?: CompletableFuture.completedFuture(null) }
                .thenCompose { physics.removeBody(secondChassis) }
        }

        val bodyStage = physics.submitTask("s2 runtime chassis") {
            chassis.isKinematic = true
            chassis.setPhysicsLocation(origin)
            // Inert group: the runs must not be ejected from inside the hull
            // box, and this test is about assembly, not contact.
            chassis.collisionGroup = CollisionGroups.PHYSICS_BODY
            chassis.setCollideWithGroups(CollisionGroups.NONE)
            chassis.owner = host
            physics.addBody(chassis)
            originalErp.set(chassisSpace(chassis).solverInfo.jointErp())
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(bodyStage.isDone, "the chassis task did not run")
                bodyStage.join().let { }
                helper.assertTrue(chassis.isInWorld, "the chassis must be in the world")
            }
            .thenExecute {
                val created = TrackedVehicleRuntime(physics, host, spec, chassis)
                runtime.set(created)
                closeFuture.set(created.create())
            }
            .thenWaitUntil {
                val created = runtime.get() ?: error("runtime was not created")
                helper.assertTrue(created.isCreated, "the runtime must report created")
                val expectedWheels = left.wheels.size + right.wheels.size
                // The runtime assembles the physical belt (anchor chain or wheel-pair
                // runs); count what it was compiled to build.
                // Three retained spans plus the compiled bottom plate count.
                fun bottomOf(side: CompiledTrackSide) = side.envelope!!.bottomPlates.size.coerceAtLeast(1)
                fun runsOf(side: CompiledTrackSide) = if (side.segmentedEnvelopeRuns) {
                    side.physicalRuns.size
                } else {
                    side.envelope?.let { it.closedChain?.links?.size ?: (3 + bottomOf(side)) }
                        ?: side.physicalRuns.size
                }
                fun endsOf(side: CompiledTrackSide) = if (side.segmentedEnvelopeRuns) {
                    side.physicalRuns.sumOf { it.externals.size }
                } else {
                    side.envelope?.let { it.closedChain?.links?.size ?:
                        (5 + bottomOf(side) + if (it.bottomPlates.isEmpty()) it.roadFeet.size else 0) }
                        ?: side.physicalRuns.sumOf { it.externals.size }
                }
                val expectedRuns = runsOf(left) + runsOf(right)
                val expectedEnds = endsOf(left) + endsOf(right)
                helper.assertTrue(
                    created.wheelCount == expectedWheels,
                    "expected $expectedWheels wheel bodies, got ${created.wheelCount}",
                )
                helper.assertTrue(
                    created.runCount == expectedRuns,
                    "expected $expectedRuns run runtimes, got ${created.runCount}",
                )
                helper.assertTrue(
                    created.endJointCount == expectedEnds,
                    "expected $expectedEnds external end joints, got ${created.endJointCount}",
                )
                val mounts = left.mounts.count { it.joint != null } + right.mounts.count { it.joint != null }
                helper.assertTrue(mounts > 0, "the compiled vehicle must declare wheel mounts")
                helper.assertTrue(created.physicalRunBodyCount == left.physicalRuns.sumOf { it.links.size } +
                    right.physicalRuns.sumOf { it.links.size }, "every compiled physical belt body must be installed")
            }
            .thenExecute {
                solverCheck.set(physics.submitTask("s2 installed solver check") {
                    check(chassisSpace(chassis).solverInfo.jointErp() == originalErp.get()) {
                        "native rows own their correction without changing the world's ordinary joint ERP"
                    }
                })
            }
            .thenWaitUntil {
                helper.assertTrue(solverCheck.get()?.isDone == true, "installed solver check must complete")
                solverCheck.get()!!.join()
            }
            .thenExecute {
                resetCheck.set(physics.submitTask("s2 native reset") {
                    val created = runtime.get() ?: error("runtime missing")
                    created.resetNow()
                    check(created.physicalRunBodyCount == left.physicalRuns.sumOf { it.links.size } +
                        right.physicalRuns.sumOf { it.links.size })
                })
            }
            .thenWaitUntil {
                helper.assertTrue(resetCheck.get()?.isDone == true, "reset must complete")
                resetCheck.get()!!.join()
            }
            .thenExecute {
                val duplicate = TrackedVehicleRuntime(physics, host, spec, chassis)
                // Terrain installation is asynchronous. Compare the entire
                // world immediately around admission on the same worker task,
                // retaining the global count and exact identity assertions.
                duplicate.nativeAdmissionObservation = { after ->
                    val space = chassisSpace(chassis)
                    val bodies = space.rigidBodyList
                    val joints = space.jointList
                    val actual = bodies.associate { it.nativeId() to "${it.name}:mass=${it.mass}:group=${it.collisionGroup}" }
                    if (!after) {
                        bodyCount.set(bodies.size)
                        admissionBodies.set(actual)
                        jointCount.set(joints.size)
                    } else {
                        check(bodies.size == bodyCount.get() && actual == admissionBodies.get()) {
                            "admission body change added=${actual.filterKeys { it !in admissionBodies.get() }} removed=${admissionBodies.get().filterKeys { it !in actual }}"
                        }
                        check(joints.size == jointCount.get())
                        admissionCheck.set(CompletableFuture.completedFuture(null))
                    }
                }
                rejected.set(duplicate)
                rejectedCreate.set(duplicate.create())
            }
            .thenWaitUntil {
                val failure = rejectedCreate.get() ?: error("duplicate creation not started")
                helper.assertTrue(failure.isDone, "duplicate admission must finish")
                helper.assertTrue(failure.isCompletedExceptionally, "duplicate native world must reject admission")
                helper.assertTrue(rejected.get()?.hasResidual == false, "rejected admission must leave no owned objects")
                helper.assertTrue(runtime.get()?.isCreated == true, "rejected admission must preserve the live runtime")
                helper.assertTrue(admissionCheck.get()?.isDone == true, "synchronous admission identity check must complete")
            }
            .thenExecute {
                admissionCheck.set(physics.submitTask("s2 rejected admission isolation") {
                    check(rejected.get()?.hasResidual == false)
                    runtime.get()!!.resetNow()
                })
            }
            .thenWaitUntil {
                helper.assertTrue(admissionCheck.get()?.isDone == true, "admission isolation check must complete")
                admissionCheck.get()!!.join()
            }
            .thenWaitUntil {
                helper.assertTrue(runtime.get()!!.terrainReady(), "recovery fixture needs a prepared terrain window")
                helper.assertTrue(runtime.get()!!.lastPreparedSubstep() != null, "native mechanism must prepare before recovery")
            }
            .thenExecute {
                recoveryCheck.set(physics.submitTask("s2 second chassis") {
                    secondChassis.isKinematic = true
                    secondChassis.setPhysicsLocation(origin.add(12f, 0f, 0f))
                    secondChassis.setCollideWithGroups(0); secondChassis.owner = secondHost
                    physics.addBody(secondChassis)
                }.thenCompose {
                    val created = TrackedVehicleRuntime(physics, secondHost, spec, secondChassis)
                    secondRuntime.set(created); created.create()
                })
            }
            .thenWaitUntil {
                helper.assertTrue(recoveryCheck.get()?.isDone == true, "second vehicle creation must complete")
                recoveryCheck.get()!!.join()
                helper.assertTrue(secondRuntime.get()!!.isCreated && secondRuntime.get()!!.terrainReady(), "both vehicles must be admitted")
                helper.assertTrue(secondRuntime.get()!!.lastPreparedSubstep() != null, "second vehicle must prepare in the same world")
            }
            .thenExecute {
                recoveryCheck.set(physics.submitTask("s2 inject one world rebuild") {
                    previousEpoch.set(physics.latestFrame.epoch)
                    val fired = java.util.concurrent.atomic.AtomicBoolean()
                    val subscription = java.util.concurrent.atomic.AtomicReference<cn.solarmoon.spark_core.util.Subscription?>()
                    subscription.set(chassis.onPrePhysicsTick {
                        if (fired.compareAndSet(false, true)) {
                            subscription.get()?.dispose()
                            error("injected one-shot world rebuild")
                        }
                    })
                })
            }
            .thenWaitUntil {
                helper.assertTrue(recoveryCheck.get()?.isDone == true, "rebuild injection must arm")
                recoveryCheck.get()!!.join()
                helper.assertTrue(physics.latestFrame.epoch == previousEpoch.get() + 1, "world must recover exactly once")
                helper.assertTrue(runtime.get()!!.lastPreparedSubstep()?.epoch == physics.latestFrame.epoch,
                    "native mechanism must prepare in the new world epoch")
                helper.assertTrue(runtime.get()!!.isCreated && physics.isRunning, "rebound mechanism and world must remain active")
                helper.assertTrue(secondRuntime.get()!!.lastPreparedSubstep()?.epoch == physics.latestFrame.epoch,
                    "both mechanisms must rebind to the recovered world")
            }
            .thenExecute {
                recoveryCheck.set(physics.submitTask("s2 inject mechanism preparation failure") {
                    val falling = PhysicsRigidBody(BoxCollisionShape(.1f), 10f)
                    falling.setCollideWithGroups(0); falling.setEnableSleep(false)
                    falling.setPhysicsLocation(origin.add(0f, 20f, 0f))
                    physics.addBody(falling); probe.set(falling); probeY.set(falling.getPhysicsLocation(null).y)
                    runtime.get()!!.rejectNextNativePreparation = true
                    survivorPrepared.set(secondRuntime.get()!!.lastPreparedSubstep()!!.substep)
                })
            }
            .thenWaitUntil {
                helper.assertTrue(recoveryCheck.get()?.isDone == true, "mechanism failure injection must arm")
                recoveryCheck.get()!!.join()
                helper.assertTrue(runtime.get()!!.isFailed, "rejected mechanism must report failed")
                helper.assertTrue(runtime.get()!!.lastError()?.contains("injected native preparation failure") == true,
                    "quarantine must retain its actual failure")
                helper.assertTrue(physics.isRunning && physics.latestFrame.epoch == previousEpoch.get() + 1,
                    "mechanism rejection must not rebuild or disable the world")
                val falling = probe.get() ?: error("missing independent body")
                val y = physics.latestFrame.bodies[falling]?.position?.y ?: probeY.get().toDouble()
                helper.assertTrue(y < probeY.get() - .02,
                    "unrelated body must continue falling after quarantine: initialY=${probeY.get()} y=$y frame=${physics.latestFrame.tick}")
                helper.assertTrue(secondRuntime.get()!!.isCreated && secondRuntime.get()!!.lastPreparedSubstep()!!.substep > survivorPrepared.get(),
                    "the other vehicle must continue solving after one mechanism is quarantined")
            }
            // Teardown: the runtime must remove every object it created and
            // leave the caller-owned chassis alone.
            .thenExecute {
                runtime.get()?.let { closeFuture.set(it.closeAsync()) }
            }
            .thenWaitUntil {
                val future = closeFuture.get() ?: error("close was not started")
                helper.assertTrue(future.isDone, "closeAsync must complete")
                helper.assertTrue(
                    !future.isCompletedExceptionally,
                    "closeAsync must complete without exception: ${future.getNow(null)}",
                )
                val created = runtime.get() ?: error("runtime was not created")
                helper.assertTrue(created.isClosed, "the runtime must report closed")
                helper.assertTrue(created.wheelCount == 0, "wheel bodies must be released, got ${created.wheelCount}")
                helper.assertTrue(created.runCount == 0, "run runtimes must be released, got ${created.runCount}")
                helper.assertTrue(created.endJointCount == 0, "end joints must be released, got ${created.endJointCount}")
                helper.assertTrue(chassis.isInWorld, "the caller-owned chassis must survive teardown")
                helper.assertTrue(!created.hasResidual, "teardown must release every owned native object")
                helper.assertTrue(created.resolvedContactSubscriptionCount() == 0,
                    "teardown must retire listeners on created bodies and the caller-owned chassis")
            }
            .thenExecute {
                val replacement = TrackedVehicleRuntime(physics, host, spec, chassis)
                runtime.set(replacement)
                closeFuture.set(replacement.create())
            }
            .thenWaitUntil {
                helper.assertTrue(closeFuture.get()?.isDone == true, "replacement admission must finish")
                closeFuture.get()!!.join()
                helper.assertTrue(runtime.get()?.isCreated == true, "closed owner must release native world admission")
                helper.assertTrue(runtime.get()!!.resolvedContactSubscriptionCount() == 41,
                    "replacement must register exactly one listener per chassis, wheel and run")
            }
            .thenExecute {
                closeFuture.set(runtime.get()!!.closeAsync().thenCompose { secondRuntime.get()!!.closeAsync() })
            }
            .thenWaitUntil {
                helper.assertTrue(closeFuture.get()?.isDone == true, "replacement teardown must finish")
                closeFuture.get()!!.join()
                helper.assertTrue(runtime.get()?.hasResidual == false, "replacement must release its owned objects")
            }
            .thenExecute {
                solverCheck.set(physics.submitTask("s2 runtime cleanup") {
                    check(chassisSpace(chassis).solverInfo.jointErp() == originalErp.get()) {
                        "the last continuous belt must restore the original world solver value"
                    }
                    physics.removeBody(chassis)
                    probe.get()?.let { physics.removeBody(it) }
                    physics.removeBody(secondChassis)
                })
            }
            .thenWaitUntil {
                helper.assertTrue(solverCheck.get()?.isDone == true, "solver restoration check must complete")
                solverCheck.get()!!.join()
                helper.assertTrue(!chassis.isInWorld, "the chassis must be removed after the test")
            }
            .thenSucceed()
    }

    /**
     * A closed runtime must not leak on a second close.
     *
     * Lifecycle bugs usually show up as a double teardown, so the second call is
     * checked explicitly rather than assumed.
     */
    @JvmStatic
    @GameTest(template = "empty", timeoutTicks = 800)
    fun closingTwiceIsIdempotent(helper: GameTestHelper) {
        val physics = SparkPhysics.get(helper.getLevel())
        val anchor = helper.absolutePos(BlockPos.ZERO)
        for (x in -4..4) {
            for (z in -5..5) {
                for (y in 1..8) {
                    helper.getLevel().setBlock(anchor.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
        val spec = compile()
        val host = object : PhysicsHost {
            override val physicsLevel: PhysicsLevel get() = physics
            override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()
        }
        val origin = Vector3f(anchor.x + 0.5f, anchor.y + 5f, anchor.z + 0.5f)
        val chassis = PhysicsRigidBody(BoxCollisionShape(0.9f, 0.4f, 1.6f), 0f)
        val runtime = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val first = java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>?>(null)
        val second = java.util.concurrent.atomic.AtomicReference<CompletableFuture<Void>?>(null)

        val bodyStage = physics.submitTask("s2 idempotent chassis") {
            chassis.isKinematic = true
            chassis.setPhysicsLocation(origin)
            chassis.collisionGroup = CollisionGroups.PHYSICS_BODY
            chassis.setCollideWithGroups(CollisionGroups.NONE)
            chassis.owner = host
            physics.addBody(chassis)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(bodyStage.isDone, "the chassis task did not run")
                bodyStage.join().let { }
                helper.assertTrue(chassis.isInWorld, "the chassis must be in the world")
            }
            .thenExecute {
                val created = TrackedVehicleRuntime(physics, host, spec, chassis)
                runtime.set(created)
                created.create()
            }
            .thenWaitUntil {
                helper.assertTrue(runtime.get()?.isCreated == true, "the runtime must be created")
            }
            .thenExecute {
                val created = runtime.get() ?: error("no runtime")
                first.set(created.closeAsync())
            }
            .thenWaitUntil {
                helper.assertTrue(first.get()?.isDone == true, "the first close must finish")
            }
            .thenExecute {
                second.set(runtime.get()?.closeAsync())
            }
            .thenWaitUntil {
                val future = second.get() ?: error("the second close was not started")
                helper.assertTrue(future.isDone, "a second close must complete immediately")
                helper.assertTrue(
                    !future.isCompletedExceptionally,
                    "a second close must not fail: ${future.getNow(null)}",
                )
                val created = runtime.get() ?: error("no runtime")
                helper.assertTrue(created.isClosed, "the runtime must stay closed")
                helper.assertTrue(created.wheelCount == 0 && created.runCount == 0, "nothing may be re-created")
                helper.assertTrue(created.resolvedContactSubscriptionCount() == 0, "repeated close must leave no contact subscriptions")
            }
            .thenExecute { physics.submitTask("s2 idempotent cleanup") { physics.removeBody(chassis) } }
            .thenWaitUntil { helper.assertTrue(!chassis.isInWorld, "cleanup must remove the chassis") }
            .thenSucceed()
    }

    /**
     * A failure after the wheels exist must roll those wheels and mounts back.
     * Clearing the published lists is not enough; the ledger must be empty.
     */
    @JvmStatic
    @GameTest(template = "empty", timeoutTicks = 800)
    fun aFailedCreateRollsBackTheWheels(helper: GameTestHelper) {
        val physics = SparkPhysics.get(helper.getLevel())
        val anchor = helper.absolutePos(BlockPos.ZERO)
        val spec = compile()
        val host = object : PhysicsHost {
            override val physicsLevel: PhysicsLevel get() = physics
            override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()
        }
        val chassis = PhysicsRigidBody(BoxCollisionShape(0.9f, 0.4f, 1.6f), 0f)
        val runtime = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val setup = physics.submitTask("s2 fail setup") {
            chassis.isKinematic = true
            chassis.setPhysicsLocation(Vector3f(anchor.x + 0.5f, anchor.y + 5f, anchor.z + 0.5f))
            chassis.collisionGroup = CollisionGroups.PHYSICS_BODY
            chassis.setCollideWithGroups(CollisionGroups.NONE)
            chassis.owner = host
            physics.addBody(chassis)
        }
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(setup.isDone, "setup did not run")
                setup.join().let { }
            }
            .thenExecute {
                val created = TrackedVehicleRuntime(physics, host, spec, chassis)
                created.failCreateAfterBodies = true
                runtime.set(created)
                created.create()
            }
            .thenWaitUntil {
                val created = runtime.get() ?: error("no runtime")
                helper.assertTrue(created.isFailed, "the injected failure must fail the create")
                helper.assertFalse(created.isCreated, "a failed create must not become active")
                helper.assertTrue(created.resolvedContactSubscriptionCount() == 0, "failed wheel creation must retire contact subscriptions")
                helper.assertFalse(
                    created.hasResidual,
                    "rollback must release wheels and mounts, joints=${created.residualJointCount} bodies=${created.residualBodyCount}",
                )
            }
            .thenExecute { physics.submitTask("s2 fail cleanup") { physics.removeBody(chassis) } }
            .thenWaitUntil { helper.assertTrue(!chassis.isInWorld, "cleanup must remove the chassis") }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", timeoutTicks = 800)
    fun aFailedCreateAfterRunsRollsBack(helper: GameTestHelper) =
        failedCreateRollsBack(helper, "runs") { it.failCreateAfterRuns = true }

    @JvmStatic
    @GameTest(template = "empty", timeoutTicks = 800)
    fun aFailedCreateBeforeEndJointsRollsBack(helper: GameTestHelper) =
        failedCreateRollsBack(helper, "ends") { it.failCreateAfterEnds = true }

    private fun failedCreateRollsBack(
        helper: GameTestHelper,
        label: String,
        inject: (TrackedVehicleRuntime) -> Unit,
    ) {
        val physics = SparkPhysics.get(helper.getLevel())
        val anchor = helper.absolutePos(BlockPos.ZERO)
        val spec = compile()
        val host = object : PhysicsHost {
            override val physicsLevel: PhysicsLevel get() = physics
            override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()
        }
        val chassis = PhysicsRigidBody(BoxCollisionShape(0.9f, 0.4f, 1.6f), 0f)
        val runtime = java.util.concurrent.atomic.AtomicReference<TrackedVehicleRuntime?>(null)
        val setup = physics.submitTask("s2 fail $label setup") {
            chassis.isKinematic = true
            chassis.setPhysicsLocation(Vector3f(anchor.x + 0.5f, anchor.y + 5f, anchor.z + 0.5f))
            chassis.collisionGroup = CollisionGroups.PHYSICS_BODY
            chassis.setCollideWithGroups(CollisionGroups.NONE)
            chassis.owner = host
            physics.addBody(chassis)
        }
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(setup.isDone, "setup did not run")
                setup.join().let { }
            }
            .thenExecute {
                val created = TrackedVehicleRuntime(physics, host, spec, chassis)
                inject(created)
                runtime.set(created)
                created.create()
            }
            .thenWaitUntil {
                val created = runtime.get() ?: error("no runtime")
                helper.assertTrue(created.isFailed, "the injected $label failure must fail the create")
                helper.assertFalse(created.isCreated, "a failed create must not become active")
                helper.assertTrue(created.resolvedContactSubscriptionCount() == 0, "failed $label creation must retire contact subscriptions")
                helper.assertFalse(
                    created.hasResidual,
                    "rollback must release the $label assembly, joints=${created.residualJointCount} " +
                        "bodies=${created.residualBodyCount} runs=${created.residualRuntimeCount}",
                )
            }
            .thenExecute { physics.submitTask("s2 fail $label cleanup") { physics.removeBody(chassis) } }
            .thenWaitUntil { helper.assertTrue(!chassis.isInWorld, "cleanup must remove the chassis") }
            .thenSucceed()
    }
}
