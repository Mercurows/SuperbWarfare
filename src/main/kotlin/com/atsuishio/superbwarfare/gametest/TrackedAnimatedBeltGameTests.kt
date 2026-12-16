package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.articulation.MaterialSpanShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainMeshProxyRuntime
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.IronBarsBlock
import net.minecraft.world.phys.Vec3
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * End-to-end 60 Hz Forge GameTest verification of the 99A animated-belt + rigid-road-wheel
 * runtime (plan R1, 2026-11-30).
 *
 * Covers basic physical structure (assembly, mass closure, 60 Hz settling,
 * static penetration delta, independent suspension & ditch wheel-droop catch, terrain crest
 * load bearing, cannon recoil from a parked vehicle, teardown, and 60 Hz step performance). Driving/handling/slope/reverse tests
 * are reserved for manual user testing.
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedAnimatedBeltGameTests {
    private const val BUDGET_MS = 1000.0 / 60.0
    private const val EXPECTED_MASS_KG = 55_000.0
    private const val EXPECTED_WEIGHT_N = EXPECTED_MASS_KG * 9.81
    private const val GRAVITY = 9.81
    /** Steps observed after each shot, 2.5 s at 60 Hz. */
    private const val RECOIL_WINDOW_STEPS = 150

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-static", timeoutTicks = 400)
    fun animatedBelt99AAssemblesSettlesAt60HzMeasuresPenetrationAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.ZTZ_99A.get(), expectedMassKg = 55_000.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-bmp2", timeoutTicks = 400)
    fun animatedBeltBmp2AssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.BMP_2.get(), expectedMassKg = 14_600.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-bradley", timeoutTicks = 400)
    fun animatedBeltBradleyAssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.BRADLEY.get(), expectedMassKg = 14_600.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-m1a2", timeoutTicks = 400)
    fun animatedBeltM1A2AssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.M_1A_2.get(), expectedMassKg = 70_000.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-plz05", timeoutTicks = 400)
    fun animatedBeltPlz05AssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.PLZ_05.get(), expectedMassKg = 45_000.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-prism", timeoutTicks = 400)
    fun animatedBeltPrismTankAssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.PRISM_TANK.get(), expectedMassKg = 25_000.0, expectRecoilSlide = false,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-t90a", timeoutTicks = 400)
    fun animatedBeltT90AAssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.T_90A.get(), expectedMassKg = 47_000.0, expectRecoilSlide = true,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-yx100", timeoutTicks = 400)
    fun animatedBeltYx100AssemblesSettlesAt60HzAndReleasesCleanly(helper: GameTestHelper) =
        animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
            helper, ModEntities.YX_100.get(), expectedMassKg = 100_000.0, expectRecoilSlide = true,
        )

    /** Generic 60 Hz assembly, mass closure, settling, penetration and teardown check for any tracked vehicle. */
    private fun <T : com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity> animatedBeltVehicleAssemblesSettlesAt60HzAndReleasesCleanly(
        helper: GameTestHelper,
        type: net.minecraft.world.entity.EntityType<T>,
        expectedMassKg: Double,
        expectRecoilSlide: Boolean,
    ) {
        val label = type.descriptionId
        val expectedWeightN = expectedMassKg * GRAVITY
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val groundY = origin.y + 1.0
        val baseline = physics.submitTask("$label R1 multibody baseline") {
            (physics.physicsSpace() as MultiBodySpace).multiBodyList.toSet()
        }
        val vehicle = TrackedStaticContactGameTests.placeStaticTracked(helper, type, yaw = 41.8f)
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }

        val settled = CompletableFuture<String>()
        var subscription: Subscription? = null
        var verifyTeardown: CompletableFuture<*>? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscription?.dispose()
            if (!vehicle.isRemoved) vehicle.discard()
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "$label must assemble through VehiclePhysics")
                helper.assertTrue(baseline.isDone, "baseline must complete")
            }
            .thenExecute {
                physics.submitTask("observe $label R1 60 Hz static settling") {
                    try {
                        val space = physics.physicsSpace() as MultiBodySpace
                        val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                        val runtime = checkNotNull(body.animatedBelt) { "AnimatedBeltRuntime must be installed for $label" }
                        check(body.hasRecoilSlide == expectRecoilSlide) {
                            "$label hasRecoilSlide expected $expectRecoilSlide, got ${body.hasRecoilSlide}"
                        }
                        check(VehiclePhysics.trackedDebugTarget(vehicle) === runtime) {
                            "VehiclePhysics.trackedDebugTarget must expose AnimatedBeltRuntime for /sbwtest bt show"
                        }
                        check(runtime.terrainReady() && (runtime.terrainDebugMesh()?.triangleCount ?: 0) > 0) {
                            "AnimatedBeltRuntime must install a local Bullet triangle terrain mesh"
                        }
                        val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                        val tree = chassis.multiBody
                        check(space.multiBodyList.toSet() == baseline.join() + tree) { "$label must own one multibody tree" }
                        check(tree.listColliders().none { it.collisionShape is MaterialSpanShape }) {
                            "AnimatedBeltRuntime must create zero MaterialSpanShape hulls"
                        }
                        val expectedWheelColliders = runtime.spec.sides.values.sumOf { it.wheels.size }
                        val wheelColliders = tree.listColliders().count { it.collisionShape is HullCollisionShape }
                        check(wheelColliders == expectedWheelColliders) {
                            "$label expected $expectedWheelColliders rigid wheel prism colliders, got $wheelColliders"
                        }

                        val stamp0 = checkNotNull(physics.substepStamp)
                        check(abs(stamp0.dtSeconds - 1.0 / 60.0) < 1.0e-9 && stamp0.subdivisions == 1 &&
                            space.solverInfo.numIterations() == 20) {
                            "Expected 60 Hz, 1 substep, 20 iterations; got dt=${stamp0.dtSeconds} sub=${stamp0.subdivisions} iter=${space.solverInfo.numIterations()}"
                        }

                        MultiBodyQueries(space, tree).use { query ->
                            val massTotal = (-1 until tree.countConfiguredLinks()).sumOf { link ->
                                val state = query.point(MultiBodyQueries.Point(link, Vector3d.ZERO))
                                check(state.localInertia().x() > 0.0 && state.localInertia().y() > 0.0 && state.localInertia().z() > 0.0)
                                state.mass()
                            }
                            check(abs(massTotal - expectedMassKg) < 0.2) { "$label tree mass closure failed: $massTotal kg vs $expectedMassKg kg" }
                        }

                        val startEpoch = stamp0.epoch
                        val threadBean = java.lang.management.ManagementFactory.getThreadMXBean()
                        val cpuSupported = threadBean.isCurrentThreadCpuTimeSupported
                        val stepWallMs = ArrayList<Double>(200)
                        val stepCpuMs = ArrayList<Double>(200)
                        val batchWallMs = ArrayList<Double>(200)
                        val bulletMs = ArrayList<Double>(200)
                        val prepareUs = ArrayList<Double>(200)
                        val probeUs = ArrayList<Double>(200)
                        var overBudgetSteps = 0
                        var peakBacklog = 0
                        var observedSteps = 0
                        var lastCpuNanos = if (cpuSupported) threadBean.currentThreadCpuTime else 0L

                        subscription = chassis.onPostPhysicsTick {
                            if (settled.isDone) return@onPostPhysicsTick
                            try {
                                val stamp = checkNotNull(physics.substepStamp)
                                check(stamp.epoch == startEpoch) { "Physics world must not restart during settling" }
                                val obs = runtime.observe()
                                val frame = physics.latestFrame
                                val substeps = frame.metrics.substepCount.coerceAtLeast(1)
                                val totalBatchMs = frame.stepNanos / 1.0e6
                                val wallMs = totalBatchMs / substeps
                                val bMs = (frame.metrics.bulletUpdateNanos / 1.0e6) / substeps
                                val nowCpuNanos = if (cpuSupported) threadBean.currentThreadCpuTime else 0L
                                val cpuMs = if (cpuSupported && observedSteps > 0) (nowCpuNanos - lastCpuNanos) / 1.0e6 else wallMs
                                lastCpuNanos = nowCpuNanos
                                val pending = physics.stepProgress.pendingSteps
                                observedSteps++
                                if (observedSteps == 1) runtime.captureCollisionForDiagnostics = true
                                if (observedSteps == 5) {
                                    val debugSnap = runtime.collisionDebugSnapshot()
                                    check(debugSnap != null && debugSnap.finite() && debugSnap.segmentCount > 100) {
                                        "AnimatedBeltRuntime must publish finite collision debug wireframes when watched: $debugSnap"
                                    }
                                    val kinds = HashSet<Int>()
                                    var c = 0
                                    while (c + TrackedCollisionDebug.FLOATS_PER_SEGMENT <= debugSnap.segments.size) {
                                        kinds += debugSnap.segments[c + 6].toInt()
                                        c += TrackedCollisionDebug.FLOATS_PER_SEGMENT
                                    }
                                    check(1 in kinds && 2 in kinds && 4 in kinds && 3 !in kinds) {
                                        "Collision debug wireframe must include only real Bullet shapes hull(1), wheel(2), articulation(4) and zero fake plate boxes(3), got $kinds"
                                    }
                                    runtime.captureCollisionForDiagnostics = false
                                }
                                if (observedSteps > 60) {
                                    check(obs.left.activeCrestCount == 0 && obs.right.activeCrestCount == 0) {
                                        "$label flat tessellated stone mesh must produce zero phantom crests, got L=${obs.left.activeCrestCount} R=${obs.right.activeCrestCount}"
                                    }
                                    stepWallMs += wallMs
                                    stepCpuMs += cpuMs
                                    batchWallMs += totalBatchMs
                                    bulletMs += bMs
                                    prepareUs += obs.prepareNanos / 1000.0
                                    probeUs += obs.probeNanos / 1000.0
                                    if (wallMs > BUDGET_MS) overBudgetSteps++
                                    if (pending > peakBacklog) peakBacklog = pending
                                }
                                if (observedSteps < 240) return@onPostPhysicsTick

                                val dt = obs.stepSeconds
                                val leftForce = (obs.left.wheelNormalImpulsesNs.sum() + obs.left.crestNormalImpulsesNs.sum()) / dt
                                val rightForce = (obs.right.wheelNormalImpulsesNs.sum() + obs.right.crestNormalImpulsesNs.sum()) / dt
                                val totalForce = leftForce + rightForce
                                val weightErrPct = (totalForce - expectedWeightN) / expectedWeightN * 100.0

                                val render = checkNotNull(VehiclePhysics.renderState(vehicle).tracked)
                                check(render.finite()) { "Published TrackedRenderState must be finite" }
                                check(render.left.animated != null && render.right.animated != null) {
                                    "Published TrackedRenderState must include AnimatedBeltRenderData"
                                }
                                val expectedLeftWheels = runtime.spec.side(TrackedSide.LEFT).wheels.size
                                val expectedRightWheels = runtime.spec.side(TrackedSide.RIGHT).wheels.size
                                check(render.left.wheels.size == expectedLeftWheels && render.right.wheels.size == expectedRightWheels)

                                val spec = runtime.spec
                                var minOuterY = Double.POSITIVE_INFINITY
                                val rot = runtime.rotation()
                                val rotD = org.joml.Quaterniond(rot)
                                val basePos = obs.basePosition
                                val scratch = org.joml.Vector3d()
                                for (side in TrackedSide.entries) {
                                    val sideState = render.side(side)
                                    val anim = checkNotNull(sideState.animated)
                                    val halfT = spec.side(side).belt.halfThicknessM
                                    val roads = sideState.wheels.filter { it.suspended }.sortedByDescending { it.z }
                                    for (i in roads.indices) {
                                        val w = roads[i]
                                        scratch.set(sideState.planeX, w.y + anim.anchorOffsetY[i], w.z + anim.anchorOffsetZ[i])
                                        rotD.transform(scratch)
                                        val outerY = basePos.y + scratch.y - halfT
                                        if (outerY < minOuterY) minOuterY = outerY
                                    }
                                }
                                val staticPenMm = (groundY - minOuterY) * 1000.0

                                val sortedWall = stepWallMs.sorted()
                                val sortedCpu = stepCpuMs.sorted()
                                val sortedBatch = batchWallMs.sorted()
                                val sortedBullet = bulletMs.sorted()
                                val meanWall = sortedWall.average()
                                val p95Wall = sortedWall[(sortedWall.size * 0.95).toInt()]
                                val maxWall = sortedWall.last()
                                val meanCpu = sortedCpu.average()
                                val p95Cpu = sortedCpu[(sortedCpu.size * 0.95).toInt()]
                                val meanBatch = sortedBatch.average()
                                val meanBullet = sortedBullet.average()
                                val p95Bullet = sortedBullet[(sortedBullet.size * 0.95).toInt()]
                                val meanPrepareUs = prepareUs.average()
                                val meanProbeUs = probeUs.average()
                                val endBacklog = physics.stepProgress.pendingSteps

                                val summary = "vehicle=$label steps=${sortedWall.size} mass=${obs.totalTreeMassKg}kg " +
                                    "force=${"%.1f".format(totalForce)}N (L=${"%.1f".format(leftForce)} R=${"%.1f".format(rightForce)}, err=${"%.2f".format(weightErrPct)}%) " +
                                    "baseVy=${"%.5f".format(obs.baseVelocity.y)}m/s staticPenMm=${"%.3f".format(staticPenMm)} " +
                                    "stepWallMs(mean=${"%.3f".format(meanWall)},p95=${"%.3f".format(p95Wall)},max=${"%.3f".format(maxWall)}) " +
                                    "stepCpuMs(mean=${"%.3f".format(meanCpu)},p95=${"%.3f".format(p95Cpu)}) " +
                                    "tickBatchWallMs(mean=${"%.3f".format(meanBatch)}) " +
                                    "stepBulletMs(mean=${"%.3f".format(meanBullet)},p95=${"%.3f".format(p95Bullet)}) " +
                                    "prepareUs=${"%.1f".format(meanPrepareUs)} probeUs=${"%.1f".format(meanProbeUs)} " +
                                    "budgetMs=${"%.3f".format(BUDGET_MS)} overBudget=$overBudgetSteps/${sortedWall.size} " +
                                    "backlog(peak=$peakBacklog,end=$endBacklog)"
                                Mod.LOGGER.info("[r1-gametest-static] {}", summary)

                                check(abs(totalForce - expectedWeightN) <= expectedWeightN * 0.02) {
                                    "$label total wheel load must equal weight ±2%: $summary"
                                }
                                check(abs(obs.baseVelocity.y) < 0.02) { "$label chassis must settle vertically: $summary" }
                                check(abs(staticPenMm) <= 2.5) { "$label static penetration delta must stay <= 2.5 mm: $summary" }
                                check(meanCpu < BUDGET_MS && meanWall < BUDGET_MS * 1.25) { "$label 60 Hz mean step time must stay within budget: $summary" }
                                settled.complete(summary)
                            } catch (failure: Throwable) {
                                settled.completeExceptionally(failure)
                            }
                        }
                    } catch (failure: Throwable) {
                        settled.completeExceptionally(failure)
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(settled.isDone, "$label 60 Hz static settling observation must finish")
                awaitFuture(helper, settled)
            }
            .thenExecute {
                subscription?.dispose()
                subscription = null
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label vehicle close must finish")
                checkNotNull(close).join()
            }
            .thenExecute {
                verifyTeardown = physics.submitTask("verify $label R1 teardown") {
                    val space = physics.physicsSpace() as MultiBodySpace
                    check(space.multiBodyList.toSet() == baseline.join()) { "$label multibody tree must be removed on discard" }
                    check(host.allPhysicsBodies.isEmpty()) { "$label host must retain zero physics bodies after discard" }
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(verifyTeardown)
                helper.assertTrue(check.isDone, "$label teardown check must finish")
                check.join()
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-ditch", timeoutTicks = 400)
    fun animatedBelt99ACatchesMiddleWheelDroopOverRealBlockDitch(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        TrackedStaticContactGameTests.prepareSealedChamber(level, origin, halfX = 10, halfZ = 10, floorY = 0, ceilingY = 9)
        // Align road wheel 3 squarely over the centre of a single stone block row so a 1-block
        // (1.00 m) ditch clears the 0.629 m wheel collider vertically down to 0.248 m while
        // road wheels 2 and 4 stay solidly supported on adjacent stone blocks.
        val vehicle = checkNotNull(ModEntities.ZTZ_99A.get().create(level)).also { entity ->
            entity.setPos(origin.x + 0.5, origin.y + 3.0, origin.z + 0.5)
            entity.yRot = 0f
            level.addFreshEntity(entity)
        }
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }

        val ditchRange = CompletableFuture<IntRange>()
        val carved = AtomicBoolean(false)
        val done = CompletableFuture<String>()
        var subscription: Subscription? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscription?.dispose()
            if (!vehicle.isRemoved) vehicle.discard()
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "99A must assemble")
            }
            .thenExecute {
                physics.submitTask("observe 99A R1 ditch catch") {
                    val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                    val runtime = checkNotNull(body.animatedBelt)
                    val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                    val stepsAfterCarve = AtomicInteger(0)
                    var settleSteps = 0
                    subscription = chassis.onPostPhysicsTick {
                        if (done.isDone) return@onPostPhysicsTick
                        try {
                            val obs = runtime.observe()
                            if (!ditchRange.isDone) {
                                if (++settleSteps < 90) return@onPostPhysicsTick
                                // Carve under front road wheel (wheel 1) so the front wheel overhangs
                                // a real block cliff while wheels 2..6 stay supported on solid stone.
                                val render = checkNotNull(VehiclePhysics.renderState(vehicle).tracked)
                                val roads = render.left.wheels.filter { it.suspended }.sortedByDescending { it.z }
                                val w1WorldZ = obs.basePosition.z + roads[0].z
                                val w2WorldZ = obs.basePosition.z + roads[1].z
                                val startZ = floor(0.5 * (w1WorldZ + w2WorldZ)).toInt() + 1
                                val endZ = floor(w1WorldZ + 2.0).toInt()
                                ditchRange.complete(startZ..endZ)
                                return@onPostPhysicsTick
                            }
                            if (!carved.get()) return@onPostPhysicsTick
                            if (stepsAfterCarve.incrementAndGet() < 150) return@onPostPhysicsTick

                            val left = obs.left
                            val droop1 = left.droops[0]
                            val stretch = (left.tautLengthM - left.beltLengthM).coerceAtLeast(0.0)
                            val summary = "cliffZ=${ditchRange.join()} droop1=${"%.4f".format(droop1)}m " +
                                "softImpulse=${"%.2f".format(left.softBeltImpulseNs)}Ns " +
                                "stretch=${"%.4f".format(stretch)}m (${"%.3f".format(stretch / left.beltLengthM * 100)}% L0) " +
                                "droops=${left.droops.joinToString { "%.3f".format(it) }}"
                            Mod.LOGGER.info("[r1-gametest-ditch] {}", summary)

                            check(droop1 > 0.015 && droop1 < 0.090) {
                                "Front road wheel must droop over the cliff and be caught by the belt: $summary"
                            }
                            check(left.softBeltImpulseNs > 0.0) { "Belt-length WeightedRow must catch front wheel droop: $summary" }
                            check(stretch <= left.beltLengthM * 0.003) { "Belt stretch must stay <= 0.3% L0: $summary" }
                            done.complete(summary)
                        } catch (failure: Throwable) {
                            done.completeExceptionally(failure)
                        }
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(ditchRange.isDone, "99A must settle before carving the cliff")
            }
            .thenExecute {
                val range = ditchRange.join()
                for (x in -6..6) for (z in range) {
                    level.setBlock(BlockPos(origin.x + x, origin.y, z), Blocks.AIR.defaultBlockState(), 3)
                }
                carved.set(true)
            }
            .thenWaitUntil {
                helper.assertTrue(done.isDone, "99A must settle over the carved cliff")
                awaitFuture(helper, done)
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-ridge", timeoutTicks = 400)
    fun animatedBelt99ACarriesFullWeightOverGlassPaneRidgesWithoutClipping(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val ridgeTopY = origin.y + 1.0

        // Sunken floor at origin.y - 1 with two narrow (0.125 m wide) east-west glass-pane ridges
        // at origin.z + 1 (center +1.5) and origin.z - 1 (center -0.5), symmetrically straddling
        // the tank spawned at origin.z + 0.5 so road wheels hang free in air.
        TrackedStaticContactGameTests.prepareSealedChamber(level, origin, halfX = 10, halfZ = 10, floorY = -1, ceilingY = 9)
        val paneState = Blocks.GLASS_PANE.defaultBlockState()
            .setValue(IronBarsBlock.EAST, true)
            .setValue(IronBarsBlock.WEST, true)
            .setValue(IronBarsBlock.NORTH, false)
            .setValue(IronBarsBlock.SOUTH, false)
        for (x in -6..6) {
            level.setBlock(origin.offset(x, 0, 1), paneState, 3)
            level.setBlock(origin.offset(x, 0, -1), paneState, 3)
        }

        val vehicle = checkNotNull(ModEntities.ZTZ_99A.get().create(level)).also { entity ->
            // Place cleanly just above the glass-pane tops so the lower spans land directly on both ridges.
            entity.setPos(origin.x + 0.5, ridgeTopY + 0.15, origin.z + 0.5)
            entity.yRot = 0f
            level.addFreshEntity(entity)
        }
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }

        val done = CompletableFuture<String>()
        var subscription: Subscription? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscription?.dispose()
            if (!vehicle.isRemoved) vehicle.discard()
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "99A must assemble above glass-pane ridges")
            }
            .thenExecute {
                physics.submitTask("observe 99A R1 ridge load bearing") {
                    val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                    val runtime = checkNotNull(body.animatedBelt)
                    val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                    var steps = 0
                    subscription = chassis.onPostPhysicsTick {
                        if (done.isDone) return@onPostPhysicsTick
                        try {
                            if (++steps < 180) return@onPostPhysicsTick
                            val obs = runtime.observe()
                            val dt = obs.stepSeconds
                            val crestForceL = obs.left.crestNormalImpulsesNs.sum() / dt
                            val crestForceR = obs.right.crestNormalImpulsesNs.sum() / dt
                            val totalCrestForce = crestForceL + crestForceR
                            val totalWheelForce = (obs.left.wheelNormalImpulsesNs.sum() + obs.right.wheelNormalImpulsesNs.sum()) / dt
                            val render = checkNotNull(VehiclePhysics.renderState(vehicle).tracked)
                            val worldCrestCountL = render.left.animated!!.worldCrestXYZ.size / 3
                            val worldCrestCountR = render.right.animated!!.worldCrestXYZ.size / 3

                            val summary = "crests(L=${obs.left.activeCrestCount}/sync=$worldCrestCountL, " +
                                "R=${obs.right.activeCrestCount}/sync=$worldCrestCountR) " +
                                "crestForce=${"%.1f".format(totalCrestForce)}N (L=${"%.1f".format(crestForceL)} R=${"%.1f".format(crestForceR)}) " +
                                "wheelForce=${"%.1f".format(totalWheelForce)}N " +
                                "basePos=(${"%.3f".format(obs.basePosition.x)},${"%.3f".format(obs.basePosition.y)},${"%.3f".format(obs.basePosition.z)}) " +
                                "baseVy=${"%.4f".format(obs.baseVelocity.y)}m/s slackL=${"%.4f".format(obs.left.slackM)}m"
                            Mod.LOGGER.info("[r1-gametest-ridge] {}", summary)

                            check(obs.left.activeCrestCount >= 2 && obs.right.activeCrestCount >= 2) {
                                "Both glass-pane ridges must activate belt crests on both sides: $summary"
                            }
                            check(worldCrestCountL >= 2 && worldCrestCountR >= 2) {
                                "Active terrain crests must be synced to the client render state: $summary"
                            }
                            check(totalCrestForce > EXPECTED_WEIGHT_N * 0.70) {
                                "Terrain crest rows must carry major load over the glass-pane ridges: $summary"
                            }
                            check(obs.basePosition.y > ridgeTopY + 0.6) {
                                "99A must stay supported on top of the glass-pane ridges: $summary"
                            }
                            check(abs(obs.baseVelocity.y) < 0.05) { "99A must settle stably on the ridges: $summary" }
                            done.complete(summary)
                        } catch (failure: Throwable) {
                            done.completeExceptionally(failure)
                        }
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(done.isDone, "99A ridge support GameTest must finish")
                awaitFuture(helper, done)
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-ramps", timeoutTicks = 400)
    fun animatedBelt99AGeneratesRealBulletRampsAndExposesDebugMesh(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        TrackedStaticContactGameTests.prepareSealedChamber(level, origin, halfX = 10, halfZ = 13, floorY = 0, ceilingY = 8)
        for (x in -6..6) for (z in 8..11) {
            // Solid 1-block step directly ahead (+Z) of the tank so BulletRamps generates a 1:1 planar slope.
            level.setBlock(origin.offset(x, 1, z), Blocks.STONE.defaultBlockState(), 2)
        }
        val vehicle = checkNotNull(ModEntities.ZTZ_99A.get().create(level)).also { entity ->
            entity.setPos(origin.x + 0.5, origin.y + 1.05, origin.z + 0.5)
            entity.yRot = 0f
            level.addFreshEntity(entity)
        }
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }

        val staticVerified = CompletableFuture<Unit>()
        val done = CompletableFuture<String>()
        var verifyTeardown: CompletableFuture<*>? = null
        TrackedGameTestFixtures.onFinished(helper) {
            if (!vehicle.isRemoved) vehicle.discard()
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "99A must assemble before the 1-block step")
            }
            .thenIdle(10)
            .thenExecute {
                physics.submitTask("verify 99A builds forward ramps immediately without speed threshold") {
                    try {
                        val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                        val runtime = checkNotNull(body.animatedBelt)
                        val debugTarget = checkNotNull(VehiclePhysics.trackedDebugTarget(vehicle))
                        check(debugTarget.terrainReady()) { "local terrain ramp mesh must be ready" }
                        val ramps = debugTarget.terrainRampCount()
                        val mesh = debugTarget.terrainDebugMesh()
                        val rampTris = mesh?.rampTriangles?.count { it } ?: 0
                        check(ramps > 0 && mesh != null && mesh.finite() && mesh.triangleCount > 0 && rampTris > 0) {
                            "stationary 99A facing 1-block step must build real BulletRamps with speed gate disabled: ramps=$ramps rampTris=$rampTris"
                        }
                        runtime.captureCollisionForDiagnostics = true
                        val isolated = TrackedTerrainCollision.isolatedBodyCount()
                        val registered = TrackedTerrainCollision.isRegistered()
                        check(isolated > 0 && registered) {
                            "active ramp tiles must enable owner-isolated collision filtering: isolated=$isolated registered=$registered"
                        }
                        val summary = "ramps=$ramps rampTris=$rampTris totalTris=${mesh.triangleCount} isolatedTiles=$isolated hash=${debugTarget.terrainInstalledHash()}"
                        Mod.LOGGER.info("[r1-gametest-ramps] {}", summary)
                        staticVerified.complete(Unit)
                        done.complete(summary)
                    } catch (failure: Throwable) {
                        staticVerified.completeExceptionally(failure)
                        done.completeExceptionally(failure)
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(staticVerified.isDone && done.isDone, "stationary forward ramp check must finish")
                awaitFuture(helper, staticVerified)
                awaitFuture(helper, done)
            }
            .thenWaitUntil {
                val target = VehiclePhysics.trackedDebugTarget(vehicle)
                val snap = target?.collisionDebugSnapshot()
                helper.assertTrue(snap != null && snap.finite() && snap.segmentCount > 100, "collision debug wireframe must populate")
            }
            .thenExecute {
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "vehicle close must finish")
                checkNotNull(close).join()
            }
            .thenExecute {
                verifyTeardown = physics.submitTask("verify 99A R1 ramp mesh teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "Host must retain zero physics bodies (including terrain mesh tiles) after discard" }
                    check(TrackedTerrainCollision.isolatedBodyCount() == 0 && !TrackedTerrainCollision.isRegistered()) {
                        "all isolated ramp filters must unregister after discard: isolated=${TrackedTerrainCollision.isolatedBodyCount()} registered=${TrackedTerrainCollision.isRegistered()}"
                    }
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(verifyTeardown)
                helper.assertTrue(check.isDone, "ramp teardown check must finish")
                check.join()
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-inner-turn-edit", timeoutTicks = 400)
    fun animatedBelt99ARebuildsAnInnerTurnAfterBlockEdits(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        TrackedStaticContactGameTests.prepareSealedChamber(level, origin, halfX = 10, halfZ = 13, floorY = 0, ceilingY = 8)
        val vehicle = checkNotNull(ModEntities.ZTZ_99A.get().create(level)).also { entity ->
            entity.setPos(origin.x + 0.5, origin.y + 1.05, origin.z + 0.5)
            entity.yRot = 0f
            level.addFreshEntity(entity)
        }
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            if (!vehicle.isRemoved) vehicle.discard()
        }

        val raisedBlocks = listOf(origin.offset(1, 1, 8), origin.offset(0, 1, 8), origin.offset(1, 1, 7))
        val probeX = origin.x + 0.25f
        val probeZ = origin.z + 7.125f
        val rayTop = 2.25f
        val rayBottom = 0.75f
        var probe: CompletableFuture<Double>? = null
        var lastMeshHash = Long.MIN_VALUE

        fun readHeight(): CompletableFuture<Double> = physics.submitTask("ray cast against edited ground") {
            val from = Vector3f(probeX, origin.y + rayTop, probeZ)
            val to = Vector3f(probeX, origin.y + rayBottom, probeZ)
            val fraction = physics.physicsSpace().rayTest(from, to)
                .filter { it.collisionObject.collisionGroup == TrackedTerrainCollision.TERRAIN_MESH }
                .minOfOrNull { it.hitFraction }
            checkNotNull(fraction) { "The downward ray must hit the installed Bullet terrain mesh" }
            (rayTop + (rayBottom - rayTop) * fraction).toDouble()
        }

        fun waitForProbe() {
            helper.assertTrue(checkNotNull(probe).isDone, "terrain physics ray must finish")
        }

        fun verifyProbe(stage: String, heightAboveOrigin: Double) {
            val measured = awaitFuture(helper, checkNotNull(probe))
            // Bullet ray tests see the triangle before its narrowphase margin is applied.
            val expected = heightAboveOrigin
            lastMeshHash = checkNotNull(VehiclePhysics.trackedDebugTarget(vehicle)).terrainInstalledHash()
            Mod.LOGGER.info("[r1-gametest-ramp-edit] stage={} relativeY={} expected={} hash={}", stage, measured, expected, lastMeshHash)
            helper.assertTrue(abs(measured - expected) < 0.005, "$stage: Bullet terrain height $measured, expected $expected")
        }

        fun editCorner(block: Block) {
            for (pos in raisedBlocks) {
                level.setBlock(pos, block.defaultBlockState(), 2)
            }
            Mod.LOGGER.info("[r1-gametest-ramp-edit] block={} atNs={}", block, System.nanoTime())
        }

        fun waitForReplacement() {
            val target = VehiclePhysics.trackedDebugTarget(vehicle)
            helper.assertTrue(
                target != null && target.terrainReady() && target.terrainInstalledHash() != lastMeshHash,
                "block edit must replace the vehicle's installed mesh",
            )
        }

        helper.startSequence()
            .thenWaitUntil {
                val state = VehiclePhysics.renderSnapshot(vehicle)?.rigid
                helper.assertTrue(state != null && state.grounded && state.velocity.length() < 0.03, "99A must settle before the edit")
            }
            .thenExecute { probe = readHeight() }
            .thenWaitUntil { waitForProbe() }
            .thenExecute { verifyProbe("flat", 1.0) }
            .thenExecute { editCorner(Blocks.STONE) }
            .thenWaitUntil { waitForReplacement() }
            .thenExecute { probe = readHeight() }
            .thenWaitUntil { waitForProbe() }
            .thenExecute {
                // The point is 0.75 m and 0.875 m away from the inside corner.
                // A 1 m rise over 2 m per axis gives 1.5 - (0.75 + 0.875) / 2 m above the floor.
                verifyProbe("L corner", 1.6875)
            }
            .thenExecute { editCorner(Blocks.AIR) }
            .thenWaitUntil { waitForReplacement() }
            .thenExecute { probe = readHeight() }
            .thenWaitUntil { waitForProbe() }
            .thenExecute { verifyProbe("restored", 1.0) }
            .thenExecute { vehicle.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "vehicle close must finish")
                awaitFuture(helper, checkNotNull(close))
            }
            .thenSucceed()
    }

    /**
     * One parked 99A fires its cannon over the bow and then over the left side through the
     * production `afterShoot` path. Checks the slide stroke and return, the hull and suspension
     * response, the blue barrel wireframe following the slide, and 60 Hz step cost.
     *
     * The side-fire roll band is ruling 0497, set after 0.850 degrees had been measured; it
     * guards against regression and is not an independent prediction.
     */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_animated_belt", batch = "animated-belt-cannon-recoil", timeoutTicks = 600)
    fun animatedBelt99ACannonRecoilStrokesTheSlideAndLoadsTheSuspensionAt60Hz(helper: GameTestHelper) {
        val physics = SparkPhysics.get(helper.getLevel())
        val baseline = physics.submitTask("99A recoil multibody baseline") {
            (physics.physicsSpace() as MultiBodySpace).multiBodyList.toSet()
        }
        val vehicle = TrackedStaticContactGameTests.placeStatic99A(helper)
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }

        val installed = CompletableFuture<AnimatedBeltRecoilProbe>()
        var subscription: Subscription? = null
        var runtimeRef: AnimatedBeltRuntime? = null
        var verifyTeardown: CompletableFuture<*>? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscription?.dispose()
            if (!vehicle.isRemoved) vehicle.discard()
        }

        fun probe(): AnimatedBeltRecoilProbe {
            val value = installed.getNow(null)
            helper.assertTrue(value != null, "recoil probe must be installed")
            value!!.failure?.let { helper.fail("recoil probe failed: ${it.message}") }
            return value
        }

        fun fireCannon() {
            val cannon = checkNotNull(vehicle.getGunData("Cannon")) { "99A must have a Cannon" }
            vehicle.afterShoot(cannon, vehicle.getBarrelVector(1f))
        }

        var bowStart = 0
        var bowRest: AnimatedBeltRecoilProbe.Sample? = null
        var sideStart = 0
        var sideRest: AnimatedBeltRecoilProbe.Sample? = null

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "99A must assemble through VehiclePhysics")
                helper.assertTrue(baseline.isDone, "baseline must complete")
            }
            .thenExecute {
                physics.submitTask("install 99A recoil probe") {
                    try {
                        val space = physics.physicsSpace() as MultiBodySpace
                        val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                        val runtime = checkNotNull(body.animatedBelt) { "AnimatedBeltRuntime must be installed" }
                        val stamp = checkNotNull(physics.substepStamp)
                        check(abs(stamp.dtSeconds - 1.0 / 60.0) < 1.0e-9 && stamp.subdivisions == 1 &&
                            space.solverInfo.numIterations() == 20) { "Expected 60 Hz, 1 substep, 20 iterations" }
                        check(body.hasRecoilSlide) { "99A must be assembled with a recoil slide" }
                        check(VehiclePhysics.hasPhysicalBarrelRecoil(vehicle))
                        val mass = runtime.observe().totalTreeMassKg
                        check(abs(mass - EXPECTED_MASS_KG) < 0.1) { "Tree mass closure failed: $mass kg" }
                        val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                        val created = AnimatedBeltRecoilProbe(vehicle, runtime, physics, BUDGET_MS)
                        runtimeRef = runtime
                        subscription = chassis.onPostPhysicsTick { created.onStep() }
                        installed.complete(created)
                    } catch (failure: Throwable) {
                        installed.completeExceptionally(failure)
                    }
                }
            }
            .thenWaitUntil {
                if (installed.isCompletedExceptionally) awaitFuture(helper, installed)
                helper.assertTrue(probe().size() >= 300, "99A must settle for 5 s")
            }
            // The wireframe is only published while asked for; ask a few steps before the shot.
            .thenExecute { checkNotNull(runtimeRef).captureCollisionForDiagnostics = true }
            .thenIdle(2)
            .thenExecute {
                bowRest = probe().latest()
                bowStart = probe().size()
                fireCannon()
            }
            .thenWaitUntil {
                helper.assertTrue(probe().size() >= bowStart + RECOIL_WINDOW_STEPS, "bow shot must play out")
            }
            .thenExecute {
                checkNotNull(runtimeRef).captureCollisionForDiagnostics = false
                checkBowShot(helper, checkNotNull(bowRest), probe().window(bowStart, RECOIL_WINDOW_STEPS))
                vehicle.setTurretYaw(0, 90f)
            }
            .thenWaitUntil {
                val recent = probe().tail(120)
                helper.assertTrue(
                    recent.size == 120 && recent.all { abs(it.turretYawDeg - 90.0) < 1.0 },
                    "turret must hold 90 degrees, now ${probe().latest().turretYawDeg}",
                )
            }
            .thenExecute {
                sideRest = probe().latest()
                sideStart = probe().size()
                fireCannon()
            }
            .thenWaitUntil {
                helper.assertTrue(probe().size() >= sideStart + RECOIL_WINDOW_STEPS, "side shot must play out")
            }
            .thenExecute {
                checkSideShot(helper, checkNotNull(sideRest), probe().window(sideStart, RECOIL_WINDOW_STEPS))
                val performance = probe().performance(warmUpSteps = 60)
                Mod.LOGGER.info("[cannon-recoil-gametest-perf] {}", performance)
                helper.assertTrue(performance.overBudget == 0, "60 Hz budget exceeded: $performance")
                helper.assertTrue(performance.endBacklog == 0, "physics steps left queued: $performance")
                subscription?.dispose()
                subscription = null
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "vehicle close must finish")
                checkNotNull(close).join()
            }
            .thenExecute {
                verifyTeardown = physics.submitTask("verify 99A recoil teardown") {
                    val space = physics.physicsSpace() as MultiBodySpace
                    check(space.multiBodyList.toSet() == baseline.join()) { "Multibody tree must be removed on discard" }
                    check(host.allPhysicsBodies.isEmpty()) { "Host must retain zero physics bodies after discard" }
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(verifyTeardown)
                helper.assertTrue(check.isDone, "teardown check must finish")
                check.join()
            }
            .thenSucceed()
    }

    private fun checkBowShot(
        helper: GameTestHelper,
        rest: AnimatedBeltRecoilProbe.Sample,
        shot: List<AnimatedBeltRecoilProbe.Sample>,
    ) {
        val peak = shot.maxBy { it.recoilM }
        val minStroke = shot.minOf { it.recoilM }
        val firstStroke = shot.indexOfFirst { it.recoilM > 1.0e-4 }
        val lastAway = shot.indexOfLast { abs(it.recoilM) >= 0.015 }
        val returnSteps = lastAway + 1 - firstStroke
        val pitched = shot.maxBy { it.noseUpDeg }
        val noseUp = pitched.noseUpDeg - rest.noseUpDeg
        val left = compressionDelta(rest.leftCompressionM, pitched.leftCompressionM)
        val right = compressionDelta(rest.rightCompressionM, pitched.rightCompressionM)

        val restBoxes = articulationBoxCentres(helper, rest)
        val peakBoxes = articulationBoxCentres(helper, peak)
        helper.assertTrue(restBoxes.size == peakBoxes.size, "articulation boxes changed: ${restBoxes.size} -> ${peakBoxes.size}")
        val moves = restBoxes.indices.map { peakBoxes[it].subtract(restBoxes[it]) }
        val barrel = moves.maxBy { it.length() }
        // The turret is at zero yaw, so the barrel slides toward the chassis' -Z.
        val boxShift = -barrel.z
        val stroke = peak.recoilM - rest.recoilM

        val summary = "peakStroke=${"%.4f".format(peak.recoilM)}m minStroke=${"%.6f".format(minStroke)}m " +
            "returnSteps=$returnSteps noseUp=${"%.4f".format(noseUp)}deg " +
            "compressionDeltaL=[${millimetres(left)}]mm compressionDeltaR=[${millimetres(right)}]mm " +
            "boxShift=${"%.4f".format(boxShift)}m boxes=${restBoxes.size}"
        Mod.LOGGER.info("[cannon-recoil-gametest-bow] {}", summary)

        helper.assertTrue(peak.recoilM > 0.30 && peak.recoilM <= 0.55, "peak stroke out of (0.30, 0.55]: $summary")
        helper.assertTrue(minStroke > -1.0e-3, "slide overran battery: $summary")
        helper.assertTrue(firstStroke >= 0 && lastAway < shot.lastIndex && returnSteps <= 90, "not back within 1.5 s: $summary")
        helper.assertTrue(noseUp > 0.8, "nose must rise more than 0.8 degrees: $summary")
        for (side in listOf(left, right)) {
            helper.assertTrue(side.last() > 0.02 && side.first() < -0.02, "rear must compress and front extend: $summary")
        }
        helper.assertTrue(abs(boxShift - stroke) < 0.02, "barrel wireframe must follow the slide: $summary")
        helper.assertTrue(moves.count { it.length() > 0.1 } == 1, "only the barrel box may travel with the slide: $summary")
    }

    private fun checkSideShot(
        helper: GameTestHelper,
        rest: AnimatedBeltRecoilProbe.Sample,
        shot: List<AnimatedBeltRecoilProbe.Sample>,
    ) {
        val peakStroke = shot.maxOf { it.recoilM }
        // The muzzle points left, so recoil pushes right: the right side loads and the left rises.
        val rolled = shot.maxBy { it.leftUpDeg }
        val roll = rolled.leftUpDeg - rest.leftUpDeg
        val left = compressionDelta(rest.leftCompressionM, rolled.leftCompressionM)
        val right = compressionDelta(rest.rightCompressionM, rolled.rightCompressionM)

        val summary = "turretYaw=${"%.4f".format(rest.turretYawDeg)}deg peakStroke=${"%.4f".format(peakStroke)}m " +
            "roll=${"%.4f".format(roll)}deg compressionDeltaL=[${millimetres(left)}]mm " +
            "compressionDeltaR=[${millimetres(right)}]mm"
        Mod.LOGGER.info("[cannon-recoil-gametest-side] {}", summary)

        helper.assertTrue(abs(rest.turretYawDeg - 90.0) < 1.0, "turret must be at 90 degrees: $summary")
        helper.assertTrue(peakStroke > 0.30 && peakStroke <= 0.55, "peak stroke out of (0.30, 0.55]: $summary")
        helper.assertTrue(roll > 0.65 && roll < 2.0, "roll out of (0.65, 2.0) degrees: $summary")
        helper.assertTrue(right.all { it > 0.02 }, "every right wheel must compress over 20 mm: $summary")
        helper.assertTrue(left.all { it < -0.015 }, "every left wheel must extend over 15 mm: $summary")
        helper.assertTrue(right.average() - left.average() > 0.04, "sides must differ by over 40 mm: $summary")
    }

    /** Centres of the turret and barrel wireframe boxes (twelve edges each), in the chassis frame. */
    private fun articulationBoxCentres(helper: GameTestHelper, sample: AnimatedBeltRecoilProbe.Sample): List<Vec3> {
        val snapshot = sample.collision
        helper.assertTrue(snapshot != null && snapshot.finite(), "collision wireframe must be published")
        helper.assertTrue(snapshot!!.update == sample.renderUpdate, "wireframe must belong to the sampled step")
        val stride = TrackedCollisionDebug.FLOATS_PER_SEGMENT
        val edges = (0 until snapshot.segments.size / stride)
            .map { it * stride }
            .filter { snapshot.segments[it + 6] == TrackedCollisionDebug.KIND_ARTICULATION }
        helper.assertTrue(edges.isNotEmpty() && edges.size % 12 == 0, "expected whole articulation boxes, got ${edges.size} edges")
        return edges.chunked(12).map { box ->
            var x = 0.0
            var y = 0.0
            var z = 0.0
            for (at in box) {
                x += snapshot.segments[at] + snapshot.segments[at + 3]
                y += snapshot.segments[at + 1] + snapshot.segments[at + 4]
                z += snapshot.segments[at + 2] + snapshot.segments[at + 5]
            }
            Vec3(x / 24.0, y / 24.0, z / 24.0)
        }
    }

    private fun compressionDelta(rest: DoubleArray, now: DoubleArray) = List(rest.size) { now[it] - rest[it] }

    private fun millimetres(values: List<Double>) = values.joinToString { "%.1f".format(it * 1000.0) }

    internal fun <T> awaitFuture(helper: GameTestHelper, future: CompletableFuture<T>): T = try {
        future.join()
    } catch (error: java.util.concurrent.CompletionException) {
        helper.fail(error.cause?.message ?: error.message ?: "GameTest future failed")
        throw error
    }
}
