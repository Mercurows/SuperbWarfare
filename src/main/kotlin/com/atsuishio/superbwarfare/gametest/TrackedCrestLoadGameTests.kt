package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.articulation.MaterialSpanShape
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.physics.terrain.ExactTerrainBox
import cn.solarmoon.spark_core.physics.terrain.TerrainRevisionToken
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationLayout
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationRuntime.CreaseObservation
import com.atsuishio.superbwarfare.physics.tracked.TrackedArticulationRuntime.CreaseOutcome
import com.atsuishio.superbwarfare.physics.tracked.TrackedBoxTerrainCorners.BoxEdgeId
import com.atsuishio.superbwarfare.physics.tracked.TrackedCreasePolicy
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.toMinecraft
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Plan K4 level evidence: real terrain crests under the 99A's interval creases with a static load only (no
 * driver or operation command; exchanges 0264, 0265).
 *
 * Minimal-scene limit: the vehicle stands at yaw 0, so a block edge along world x is perpendicular to both
 * belt centre planes. The original oblique 41.8-degree placement (an edge crossing the belt width obliquely)
 * is a separate scene and is not replaced by these tests.
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedCrestLoadGameTests {
    /** Required distance of a terrain crest from either interval end, in metres (scene premise, 0264). */
    private const val END_CLEARANCE_M = 0.05

    /** Collision height of a carpet, in metres (1/16 block, exact in binary). */
    private const val CARPET_HEIGHT_M = 0.0625

    /**
     * Allowed distance, in metres, between the installed lower miter seam and the owned box edge. Both come
     * from the same solved pose in one callback; only double roundoff over world coordinates of order 10 m
     * separates them.
     */
    private const val MITER_TOLERANCE_M = 1e-9

    /** Consecutive solved steps that must satisfy the loaded-crest contract. */
    private const val LOADED_STEPS = 6

    /** Where the crest and the carpet strip go, fixed from the assembled vehicle before it lands. */
    private data class CrestPlan(
        /** World z of the carpet's rear edge (an integer block boundary). */
        val edgeZ: Double,
        /** +1 when the interval's front end has the larger world z, else -1. */
        val frontSign: Int,
        /** Inclusive block x range of the strip. */
        val minBlockX: Int,
        val maxBlockX: Int,
        /** Inclusive block z range of the strip. */
        val minBlockZ: Int,
        val maxBlockZ: Int,
        /** World y of the stone top; the carpet top is CARPET_HEIGHT_M above it. */
        val groundY: Double,
        /** The middle interval's span id on each side. */
        val spans: Map<TrackedSide, String>,
    ) {
        val crestY: Double get() = groundY + CARPET_HEIGHT_M
    }

    /**
     * L1: one carpet crest inside the middle interval of both tracks, under the static load.
     *
     * Contract, for six consecutive solved steps with both tracks carrying load:
     *  - ownership of each middle interval is the carpet's rear crest (exact box-edge identity), supported, and that
 *    interval has a solved terrain witness with positive normal impulse on the crest itself (0272);
     *  - the installed crease is the decision's target (installed or kept, never rejected or unreachable), and
     *    the installed collision pair's lower miter seam meets the crest within roundoff;
     *  - both half segments respect the layout's minimum half length;
     *  - the two road wheels carrying the interval's ends have loaded suspension springs;
     *  - belt endpoints stay on the road wheels' reference points (original fixed-endpoint gate).
     * Then the strip is recoloured (same collision shape): the installed terrain token changes while the box
     * union stays equal, and ownership must be retained with the same identity and sequence.
     */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_multibody", batch = "multibody-crest-load", timeoutTicks = 1200)
    fun aCarpetCrestCarriesTheMiddleIntervalsOfBothTracks(helper: GameTestHelper) {
        val physics = SparkPhysics.get(helper.getLevel())
        val vehicle = TrackedStaticContactGameTests.placeStatic99A(helper, yaw = 0f)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val groundY = origin.y + 1.0
        val plan = CompletableFuture<CrestPlan>()
        val placed = AtomicBoolean(false)
        val recoloured = AtomicBoolean(false)
        val loaded = CompletableFuture<Map<TrackedSide, CreaseObservation>>()
        val retained = CompletableFuture<Void>()
        var setup: CompletableFuture<List<Subscription>>? = null
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            setup?.thenAccept { subscriptions -> subscriptions.forEach(Subscription::dispose) }
            if (!vehicle.isRemoved) vehicle.discard()
        }
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "static 99A must assemble through VehiclePhysics")
            }
            .thenExecute {
                val host = SparkPhysics.host(vehicle)
                setup = physics.submitTask("observe 99A crest load") {
                    val hull = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                    val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                    val trackedSpec = checkNotNull(body.spec.trackedSpec)
                    checkNotNull(body.trackedArticulation) { "the articulated runtime is installed" }
                        .recordCreaseObservations(true)
                    val upwardImpulse = DoubleArray(TrackedSide.entries.size)
                    var loadedSteps = 0
                    var retainedSteps = 0
                    var loadedState: Map<TrackedSide, CreaseObservation>? = null
                    // Installed terrain of the strip at the last loaded step, before the recolour.
                    var loadedToken: TerrainRevisionToken? = null
                    var loadedBoxes: Set<ExactTerrainBox>? = null
                    val subscriptions = ArrayList<Subscription>()
                    for (carrier in hull.multiBody.listColliders()) {
                        if (carrier.collisionShape !is MaterialSpanShape) continue
                        val side = TrackedSide.entries.single { "_${it.name.lowercase()}_span_" in carrier.name }
                        subscriptions.add(carrier.onResolvedContact { event ->
                            if (event.other.collisionGroup and CollisionGroups.TERRAIN != 0) {
                                upwardImpulse[side.ordinal] += event.snapshot.impulse.y
                            }
                        })
                    }
                    subscriptions.add(hull.onPostPhysicsTick {
                        try {
                            val runtime = checkNotNull(body.trackedArticulation) { "the articulated runtime is installed" }
                            val observations = runtime.creaseObservations()
                            if (!plan.isDone && observations.isNotEmpty()) {
                                plan.complete(planCrest(runtime, observations, origin, groundY))
                            }
                            val crest = if (plan.isDone && placed.get()) plan.join() else null
                            if (crest != null && !loaded.isDone) {
                                val middle = middleObservations(observations, crest)
                                val owned = middle.values.all { ownsCrest(it, crest) && crestWitnesses(it, crest).isNotEmpty() }
                                if (upwardImpulse.all { it > 0.0 } && owned) {
                                    loadedSteps++
                                    for (observation in middle.values) {
                                        val onCrest = crestWitnesses(observation, crest)
                                        Mod.LOGGER.info("[k4-l1-step] side={} stamp={} intervalWitnesses={} intervalNs={} " +
                                            "crestWitnesses={} crestNs={} sideUpwardNs={}", observation.side,
                                            observation.stamp, observation.witnessList.size,
                                            observation.witnessList.sumOf { it.normalImpulseNs }, onCrest.size,
                                            onCrest.sumOf { it.normalImpulseNs }, upwardImpulse[observation.side.ordinal])
                                    }
                                    if (loadedSteps == LOADED_STEPS) {
                                        val render = checkNotNull(VehiclePhysics.renderState(vehicle).tracked)
                                        verifyLoadedCrest(runtime, middle, crest, upwardImpulse,
                                            TrackedStaticContactGameTests.fixedEndpointError(render, trackedSpec))
                                        val installed = physics.terrainManager.installedBoxes(crest.bounds())
                                        loadedToken = installed.revision
                                        loadedBoxes = installed.boxes.toSet()
                                        loadedState = middle
                                        loaded.complete(middle)
                                    }
                                } else {
                                    loadedSteps = 0
                                }
                            }
                            val before = loadedState
                            if (crest != null && before != null && recoloured.get() && !retained.isDone) {
                                val installed = physics.terrainManager.installedBoxes(crest.bounds())
                                val previousToken = checkNotNull(loadedToken)
                                // The recolour is installed once every strip section's revision has advanced.
                                val reinstalled = crest.sections().all { section ->
                                    val now = installed.revision.sectionRevisions[section]
                                    val then = previousToken.sectionRevisions[section]
                                    now != null && then != null && now > then
                                }
                                if (reinstalled) {
                                    check(installed.boxes.toSet() == loadedBoxes) {
                                        "a recolour keeps the installed box union: ${installed.boxes}"
                                    }
                                    val middle = middleObservations(observations, crest)
                                    for ((side, observation) in middle) {
                                        val previous = before.getValue(side)
                                        check(observation.edge == previous.edge && observation.sequence == previous.sequence) {
                                            "$side ownership must survive an equal-geometry reinstall: $previous -> $observation"
                                        }
                                        check(observation.supported && observation.outcome in ACCEPTED_OUTCOMES) {
                                            "$side crease after the reinstall: $observation"
                                        }
                                    }
                                    if (++retainedSteps == LOADED_STEPS) retained.complete(null)
                                }
                            }
                        } catch (failure: Throwable) {
                            if (!loaded.isDone) loaded.completeExceptionally(failure)
                            if (!retained.isDone) retained.completeExceptionally(failure)
                            if (!plan.isDone) plan.completeExceptionally(failure)
                        }
                        upwardImpulse.fill(0.0)
                    })
                    subscriptions
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(setup)
                helper.assertTrue(check.isDone, "crest observation must install")
                check.join()
                helper.assertTrue(plan.isDone, "the crest plan needs the assembled interval endpoints")
            }
            .thenExecute {
                val crest = plan.join()
                placeStrip(helper, crest, Blocks.WHITE_CARPET.defaultBlockState())
                placed.set(true)
            }
            .thenWaitUntil {
                helper.assertTrue(physics.isRunning, "Level worker must survive the crest load")
                helper.assertTrue(loaded.isDone, "observe $LOADED_STEPS loaded steps owning the carpet crest")
                loaded.join()
            }
            .thenExecute {
                placeStrip(helper, plan.join(), Blocks.BLACK_CARPET.defaultBlockState())
                recoloured.set(true)
            }
            .thenWaitUntil {
                helper.assertTrue(physics.isRunning, "Level worker must survive the reinstall")
                helper.assertTrue(retained.isDone, "ownership must be retained across the equal-geometry reinstall")
                retained.join()
            }
            .thenSucceed()
    }

    private val ACCEPTED_OUTCOMES = setOf(CreaseOutcome.INSTALLED, CreaseOutcome.KEPT)

    /**
     * Fixes the crest from the assembled middle intervals. The edge is the block boundary z = k inside both
     * middle intervals, at least END_CLEARANCE_M from every end; the strip covers both belts from it towards
     * the intervals' front ends. Fails, rather than adapting, when the yaw-0 premise does not hold.
     */
    private fun planCrest(
        runtime: TrackedArticulationRuntime,
        observations: List<CreaseObservation>,
        origin: BlockPos,
        groundY: Double,
    ): CrestPlan {
        val base = runtime.baseMotion().position().toMinecraft()
        val middle = TrackedSide.entries.associateWith { side ->
            observations.filter { it.side == side }.minBy { observation ->
                val forward = observation.start.subtract(observation.end).normalize()
                abs(observation.start.add(observation.end).scale(0.5).subtract(base).dot(forward))
            }
        }
        val frontSigns = middle.values.map { observation ->
            val forward = observation.start.subtract(observation.end).normalize()
            check(abs(forward.x) < 1e-3 && abs(forward.z) > 0.999) { "yaw-0 premise: interval along world z, $forward" }
            if (forward.z > 0.0) 1 else -1
        }.toSet()
        val frontSign = frontSigns.single()
        val lowest = middle.values.maxOf { minOf(it.start.z, it.end.z) } + END_CLEARANCE_M
        val highest = middle.values.minOf { maxOf(it.start.z, it.end.z) } - END_CLEARANCE_M
        val centre = (lowest + highest) / 2.0
        val candidates = (ceil(lowest).toInt()..floor(highest).toInt()).toList()
        check(candidates.isNotEmpty()) { "no block boundary inside both middle intervals: [$lowest, $highest]" }
        val edgeZ = candidates.minBy { abs(it - centre) }
        // Five blocks reach past the front end of the 99A from a crest near its middle.
        val stripZ = if (frontSign > 0) edgeZ..edgeZ + 4 else edgeZ - 5..edgeZ - 1
        val beltX = middle.values.map { it.start.x }
        val minBlockX = floor(beltX.min() - 1.0).toInt()
        val maxBlockX = floor(beltX.max() + 1.0).toInt()
        check(minBlockX >= origin.x - 8 && maxBlockX <= origin.x + 8 &&
            stripZ.first >= origin.z - 9 && stripZ.last <= origin.z + 9) { "the strip must lie on the prepared stone" }
        val crest = CrestPlan(edgeZ.toDouble(), frontSign, minBlockX, maxBlockX, stripZ.first, stripZ.last, groundY,
            middle.mapValues { it.value.spanId })
        Mod.LOGGER.info("[k4-l1-plan] {} intervals={}", crest, middle.values.map { "${it.side} ${it.start}->${it.end}" })
        return crest
    }

    private fun CrestPlan.bounds() = net.minecraft.world.phys.AABB(
        minBlockX.toDouble(), groundY - 1.0, minBlockZ.toDouble(), maxBlockX + 1.0, crestY, maxBlockZ + 1.0,
    )

    /** Sections holding the strip's blocks. */
    private fun CrestPlan.sections(): Set<SectionPos> {
        val y = floor(groundY).toInt()
        val sections = HashSet<SectionPos>()
        for (x in minBlockX..maxBlockX) {
            for (z in minBlockZ..maxBlockZ) {
                sections.add(SectionPos.of(BlockPos(x, y, z)))
            }
        }
        return sections
    }

    private fun placeStrip(helper: GameTestHelper, crest: CrestPlan, block: net.minecraft.world.level.block.state.BlockState) {
        val level = helper.getLevel()
        val y = floor(crest.groundY).toInt()
        for (x in crest.minBlockX..crest.maxBlockX) {
            for (z in crest.minBlockZ..crest.maxBlockZ) {
                level.setBlock(BlockPos(x, y, z), block, 3)
            }
        }
    }

    private fun middleObservations(observations: List<CreaseObservation>, crest: CrestPlan) =
        crest.spans.mapValues { (side, span) -> observations.single { it.side == side && it.spanId == span } }

    /** The carpet's rear crest: an edge along x on the carpet top at z = k, exposed upwards and rearwards. */
    private fun ownsCrest(observation: CreaseObservation, crest: CrestPlan): Boolean {
        val edge = observation.edge as? BoxEdgeId ?: return false
        return observation.supported && edge.axis == 0 && edge.convex &&
            edge.first == crest.crestY && edge.second == crest.edgeZ &&
            edge.firstSide == 1 && edge.secondSide == -crest.frontSign
    }

    /**
     * This step's solved witnesses of the interval that lie on the carpet's rear crest: the contact's installed
     * box is the carpet box whose top and rear face form the edge (exact bounds), its terrain point is on
     * the edge line within world-double roundoff, and its normal impulse is positive.
     */
    private fun crestWitnesses(observation: CreaseObservation, crest: CrestPlan): List<TrackedCreasePolicy.Support> =
        observation.witnessList.filter { witness ->
            val rear = if (crest.frontSign > 0) witness.box.minZ else witness.box.maxZ
            witness.box.maxY == crest.crestY && rear == crest.edgeZ && witness.normalImpulseNs > 0.0 &&
                abs(witness.point.y - crest.crestY) <= roundoff(crest.crestY) &&
                abs(witness.point.z - crest.edgeZ) <= roundoff(crest.edgeZ)
        }

    /** World-double roundoff allowance at a coordinate, the same scale the crease policy uses (32 ulp). */
    private fun roundoff(value: Double) = 32.0 * Math.ulp(maxOf(1.0, abs(value)))

    private fun verifyLoadedCrest(
        runtime: TrackedArticulationRuntime,
        middle: Map<TrackedSide, CreaseObservation>,
        crest: CrestPlan,
        upwardImpulse: DoubleArray,
        endpointError: Double,
    ) {
        val springs = runtime.suspensionObservations()
        for ((side, observation) in middle) {
            check(observation.outcome in ACCEPTED_OUTCOMES && observation.installedAfter == observation.target) {
                "$side installed crease must be the decision's target: $observation"
            }
            val normal = planeNormal(observation.start, observation.end, observation.director)
            val point = observation.installedCreasePoint
            val expected = crestOnPlane(observation.start, normal, crest.crestY, crest.edgeZ)
            val miter = lowerMiter(observation.start, point, observation.end, normal, observation.halfHeight)
            val miss = miter.distanceTo(expected)
            val first = point.distanceTo(observation.start)
            val second = observation.end.distanceTo(point)
            val wheelLinks = setOf(observation.startWheelLink, observation.endWheelLink)
            val loads = springs.filter { it.side == side && it.link in wheelLinks }
            Mod.LOGGER.info(
                "[k4-l1] side={} span={} stamp={} change={} sequence={} outcome={} crease={} miter={} crest={} " +
                    "missM={} halvesM=({}, {}) springs={} upwardNs={} endpointErrorM={}",
                side, observation.spanId, observation.stamp, observation.change, observation.sequence,
                observation.outcome, observation.installedAfter, miter, expected, miss, first, second,
                loads.map { "${it.wheelIndex}:${it.impulseNs}Ns/${it.storedEnergyJ}J" }, upwardImpulse.toList(),
                endpointError,
            )
            check(miss <= MITER_TOLERANCE_M) { "$side lower miter must meet the crest: $miss m" }
            check(minOf(first, second) >= TrackedArticulationLayout.MIN_HALF_LENGTH_M) {
                "$side half segments must keep the minimum length: $first, $second m"
            }
            check(loads.size == 2 && loads.all { abs(it.impulseNs) > 0.0 && it.storedEnergyJ > 0.0 }) {
                "$side both road wheels of the interval must carry spring load: $loads"
            }
        }
        check(endpointError <= TrackedStaticContactGameTests.FIXED_ENDPOINT_TOLERANCE_M) {
            "belt endpoints must stay on the wheel reference points: $endpointError m"
        }
    }

    /** Unit normal of the belt centre plane: the axle's component orthogonal to the chord (exchange 0234). */
    private fun planeNormal(start: Vec3, end: Vec3, axle: Vec3): Vec3 {
        val chord = end.subtract(start).normalize()
        val axis = axle.normalize()
        return axis.subtract(chord.scale(chord.dot(axis))).normalize()
    }

    /** The x-directed edge line y = edgeY, z = edgeZ met by the centre plane through [start] with [normal]. */
    private fun crestOnPlane(start: Vec3, normal: Vec3, edgeY: Double, edgeZ: Double): Vec3 {
        check(abs(normal.x) > 0.5) { "yaw-0 premise: the edge must cross the centre plane, normal $normal" }
        val x = start.x - (normal.y * (edgeY - start.y) + normal.z * (edgeZ - start.z)) / normal.x
        return Vec3(x, edgeY, edgeZ)
    }

    /**
     * Lower miter point of the installed pair: each hull's lower face is its centre segment offset by
     * [halfHeight] downwards inside the centre plane; the seam is where the two lower lines meet (closest
     * points of the two lines, which intersect within roundoff because both lie in the plane).
     */
    private fun lowerMiter(start: Vec3, crease: Vec3, end: Vec3, normal: Vec3, halfHeight: Double): Vec3 {
        val firstDirection = crease.subtract(start).normalize()
        val secondDirection = end.subtract(crease).normalize()
        fun down(direction: Vec3): Vec3 {
            val offset = normal.cross(direction).normalize()
            return if (offset.y < 0.0) offset else offset.scale(-1.0)
        }
        val firstPoint = start.add(down(firstDirection).scale(halfHeight))
        val secondPoint = crease.add(down(secondDirection).scale(halfHeight))
        // Minimise |firstPoint + a u - secondPoint - b v|: [u.u, -u.v; u.v, -v.v] [a; b] = [u.w; v.w].
        val w = secondPoint.subtract(firstPoint)
        val uu = firstDirection.dot(firstDirection)
        val uv = firstDirection.dot(secondDirection)
        val vv = secondDirection.dot(secondDirection)
        val uw = firstDirection.dot(w)
        val vw = secondDirection.dot(w)
        val determinant = -uu * vv + uv * uv
        check(abs(determinant) > 1e-12) { "an owned crest needs a bent pair" }
        val a = (-uw * vv + uv * vw) / determinant
        return firstPoint.add(firstDirection.scale(a))
    }
}
