package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.articulation.MaterialSpanShape
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.name
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onResolvedContact
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainCollision
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.jme3.bullet.MultiBodySpace
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Static contact/load only: no driver or operation command. */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedStaticContactGameTests {
    /** Material hulls of the 99A: per side two inclines, two chords on each of two wraps and five intervals of two. */
    private const val MATERIAL_HULLS = 32

    /** Belt ends are FIXED to their wheels; only floating-point roundoff may separate them, in metres. */
    internal const val FIXED_ENDPOINT_TOLERANCE_M = 1e-6

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-loaded-quarantine", timeoutTicks = 2400)
    fun loadedVehicleQuarantineRetiresContactsAndPreservesTheOtherVehicle(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        for (x in -8..24) for (z in -9..9) {
            level.setBlock(origin.offset(x, 0, z), Blocks.STONE.defaultBlockState(), 3)
            for (y in 1..8) level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
        }
        val vehicles = listOf(0, 16).map { offset ->
            (ModEntities.ZTZ_99A.get().create(level) ?: error("99A unavailable")).also {
                it.setPos(origin.x + offset + .5, origin.y + 3.0, origin.z + .5)
                level.addFreshEntity(it)
            }
        }
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        val done = CompletableFuture<String>()
        val setup = AtomicReference<CompletableFuture<*>?>()
        var disposeObservation: (() -> Unit)? = null
        TrackedGameTestFixtures.onFinished(helper) {
            disposeObservation?.invoke()
            vehicles.forEach { if (!it.isRemoved) it.discard() }
        }
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(vehicles.all { VehiclePhysics.trackedRuntime(it)?.isCreated == true }, "both loaded entities must assemble")
            }
            .thenExecute {
                setup.set(physics.submitTask("loaded vehicle quarantine observation") {
                    val runtimes = vehicles.map { VehiclePhysics.trackedRuntime(it) ?: error("runtime missing") }
                    val failed = runtimes[0]; val survivor = runtimes[1]
                    val hull = SparkPhysics.host(vehicles[1]).allPhysicsBodies.getValue("sbw_chassis") as PhysicsRigidBody
                    val failedRuns = failed.physicalRunBodyIds().values.toSet()
                    var elapsed = 0.0
                    var loadedSteps = 0
                    var isolatedSteps = 0
                    var armed = false
                    var epoch = -1L
                    var before = -1L
                    var retiredWindows: List<com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime.SideContactWindow>? = null
                    var retainedContacts = 0
                    var survivorImpulse = 0.0
                    val subscription = hull.onPostPhysicsTick {
                        if (done.isDone) return@onPostPhysicsTick
                        try {
                            elapsed += physics.stepSeconds
                            if (!armed) {
                                if (runtimes.any { !it.terrainReady() }) return@onPostPhysicsTick
                                val loaded = runtimes.all { runtime -> TrackedSide.entries.all { runtime.lastSideContact(it).normalImpulseNs > 0.0 } }
                                loadedSteps = if (loaded) loadedSteps + 1 else 0
                                if (elapsed < 3.0 || loadedSteps < 24) return@onPostPhysicsTick
                                check(runtimes.all { it.resolvedContactSubscriptionCount() == 41 }) { "one subscription per hull/wheel/run" }
                                epoch = physics.substepStamp!!.epoch
                                before = survivor.lastPreparedSubstep()!!.substep
                                failed.rejectNextNativePreparation = true
                                armed = true
                                return@onPostPhysicsTick
                            }
                            if (!failed.isFailed) return@onPostPhysicsTick
                            check(failed.lastError()?.contains("injected native preparation failure") == true)
                            check(failed.resolvedContactSubscriptionCount() == 0) { "quarantine must retire every body contact subscription" }
                            check(physics.isRunning && physics.substepStamp!!.epoch == epoch) { "loaded failure must not rebuild the world" }
                            check(survivor.isCreated && survivor.lastPreparedSubstep()!!.substep > before)
                            val windows = TrackedSide.entries.map { failed.lastSideContact(it) }
                            if (retiredWindows == null) retiredWindows = windows else check(retiredWindows == windows) { "retired feedback must remain unchanged" }
                            for (side in TrackedSide.entries) {
                                val window = survivor.lastSideContact(side)
                                check(window.stamp == physics.substepStamp) { "surviving feedback must match this solve" }
                                survivorImpulse += window.normalImpulseNs
                            }
                            for (m in physics.world.listManifoldIds()) {
                                if (PersistentManifolds.getBodyAId(m) in failedRuns || PersistentManifolds.getBodyBId(m) in failedRuns)
                                    retainedContacts += PersistentManifolds.listPointIds(m).size
                            }
                            if (++isolatedSteps >= 96) {
                                check(retainedContacts > 0) { "failed assembly must retain real manifold contacts during isolation" }
                                check(survivorImpulse > survivor.spec.massKg * 9.81 * 96 * physics.stepSeconds * .5) { "surviving vehicle must still carry load" }
                                val evidence = "loadedSteps=$loadedSteps isolatedSteps=$isolatedSteps contacts=$retainedContacts survivorImpulse=$survivorImpulse epoch=$epoch stamp=${physics.substepStamp} subscriptions=${failed.resolvedContactSubscriptionCount()}/${survivor.resolvedContactSubscriptionCount()}"
                                Mod.LOGGER.info("[loaded-vehicle-quarantine] {}", evidence)
                                done.complete(evidence)
                            }
                        } catch (failure: Throwable) { done.completeExceptionally(failure) }
                    }
                    disposeObservation = { subscription.dispose() }
                })
            }
            .thenWaitUntil {
                helper.assertTrue(setup.get()?.isDone == true, "loaded quarantine observation must install")
                setup.get()!!.join()
                helper.assertTrue(done.isDone, "both vehicles must carry load before observing 96 isolated substeps")
                done.join()
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-static-contact", timeoutTicks = 2400)
    fun fullEntityLoadsAllRoadWheelsThroughTheBelt(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val vehicle = placeStatic99A(helper)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        val done = CompletableFuture<String>()
        val setup = AtomicReference<CompletableFuture<*>?>()
        var disposeObservation: (() -> Unit)? = null
        TrackedGameTestFixtures.onFinished(helper) {
            disposeObservation?.invoke()
            if (!vehicle.isRemoved) vehicle.discard()
        }
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.trackedRuntime(vehicle)?.isCreated == true, "static entity must assemble")
            }
            .thenExecute {
                setup.set(physics.submitTask("static wheel-belt load observation") {
                    val runtime = VehiclePhysics.trackedRuntime(vehicle) ?: error("runtime missing")
                    val host = SparkPhysics.host(vehicle)
                    val hull = host.allPhysicsBodies["sbw_chassis"] as PhysicsRigidBody
                    val turret = host.allPhysicsBodies["sbw_turret"] as? PhysicsRigidBody
                        ?: error("99A must retain its authored independent turret")
                    check(host.allPhysicsBodies["sbw_barrel"] == null) { "99A has no separately authored barrel collision body" }
                    val turretJoint = physics.world.jointList.filterIsInstance<com.jme3.bullet.joints.New6Dof>()
                        .single { it.bodyA === hull && it.bodyB === turret }
                    val materialBodies = physics.world.rigidBodyList.filter { it.owner === host && it.isDynamic }
                    val totalMass = materialBodies.sumOf { it.mass.toDouble() }
                    check(abs(totalMass - runtime.spec.massKg) < .1) { "complete material mass: $totalMass" }
                    for (body in materialBodies) {
                        val inertia = body.getInverseInertiaLocal(null)
                        check((0..2).all { inertia[it].isFinite() && inertia[it] > 0 }) { "finite material inertia: ${body.name}" }
                    }
                    val ids = runtime.physicalRunBodyIds()
                    val links = ids.mapValues { PhysicsCollisionObject.findInstance(it.value) as PhysicsRigidBody }
                    val wheels = TrackedSide.entries.flatMap { side -> runtime.spec.side(side).wheels
                        .filter { it.isSuspended }.map { wheel ->
                            val body = physics.world.rigidBodyList.single {
                                it.name == "sbw_track_${runtime.spec.vehicleId}_${side.name.lowercase()}_wheel_${wheel.index}"
                            }
                            Triple(side, wheel, body)
                        } }
                    val impulses = wheels.associate { it.third.nativeId() to 0.0 }.toMutableMap()
                    val linkIds = ids.values.toSet()
                    var elapsed = 0.0
                    var observed = 0.0
                    var penetration = 0.0
                    var gap = 0.0
                    var directWheelTerrain = 0.0
                    var feedbackSamples = 0
                    var turretGap = 0f
                    val subscription = hull.onPostPhysicsTick {
                        if (done.isDone || !runtime.terrainReady()) return@onPostPhysicsTick
                        try {
                            elapsed += physics.stepSeconds
                            if (elapsed < 5.0) return@onPostPhysicsTick
                            observed += physics.stepSeconds
                            val stamp = physics.substepStamp ?: error("native solve stamp missing")
                             check(runtime.lastPreparedSubstep() == stamp) { "production kernel must prepare this native solve exactly once" }
                             val render = VehiclePhysics.renderState(vehicle).tracked ?: error("solved tracked snapshot must be published")
                             check(render.finite()) { "network must accept the complete tracked snapshot" }
                             for (side in listOf(render.left, render.right)) {
                                 check(side.visibleCount > 0 && side.restPitch > 0 && side.templateBone.isNotBlank()) {
                                     "published belt must have drawable templates and spacing"
                                 }
                                 check(side.wheels.size == 8 && side.segments.any { it.length > .1 }) {
                                     "published belt must contain actual solved wheels and material spans"
                                 }
                             }
                            for (side in TrackedSide.entries) {
                                val window = runtime.lastSideContact(side)
                                check(window.stamp == stamp) { "feedback must be published in the completed solve Post: $window vs $stamp" }
                                check(window.dtSeconds == stamp.dtSeconds) { "feedback dt must belong to its stamp" }
                                if (window.contactCount > 0) feedbackSamples++
                            }
                            val parentPivot = hull.getPhysicsLocation(null).add(hull.getPhysicsRotation(null)
                                .toRotationMatrix().mult(turretJoint.getPivotA(null), Vector3f()))
                            val childPivot = turret.getPhysicsLocation(null).add(turret.getPhysicsRotation(null)
                                .toRotationMatrix().mult(turretJoint.getPivotB(null), Vector3f()))
                            turretGap = maxOf(turretGap, parentPivot.distance(childPivot))
                            check(turretJoint.isEnabled && turretJoint.getRotationMotor(1).isServoEnabled) { "authored turret servo must remain active" }
                            check(turret.getPhysicsRotation(null).norm().isFinite() && turret.getAngularVelocity(null).lengthSquared().isFinite())
                            for (m in physics.world.listManifoldIds()) {
                                val a = PersistentManifolds.getBodyAId(m)
                                val b = PersistentManifolds.getBodyBId(m)
                                val wheel = if (a in impulses) a else if (b in impulses) b else continue
                                val other = if (wheel == a) b else a
                                val otherBody = PhysicsCollisionObject.findInstance(other) ?: continue
                                for (p in PersistentManifolds.listPointIds(m)) {
                                    val impulse = ManifoldPoints.getAppliedImpulse(p).coerceAtLeast(0f).toDouble()
                                    if (otherBody.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0)
                                        directWheelTerrain += impulse
                                    if (other !in linkIds) continue
                                    val normal = Vector3f()
                                    ManifoldPoints.getNormalWorldOnB(p, normal)
                                    val upward = if (wheel == a) normal.y else -normal.y
                                    impulses[wheel] = impulses.getValue(wheel) + impulse * upward.coerceAtLeast(0f)
                                }
                            }
                            for ((side, wheel, body) in wheels) {
                                val run = runtime.spec.side(side).physicalRuns.single()
                                for (i in 1 until run.links.lastIndex) {
                                    val plate = links.getValue("${side.name}:0:$i")
                                    val local = plate.getPhysicsRotation(null).inverse().toRotationMatrix().mult(
                                        body.getPhysicsLocation(null).subtract(plate.getPhysicsLocation(null)), Vector3f())
                                    val shape = plate.collisionShape as com.jme3.bullet.collision.shapes.CompoundCollisionShape
                                    for (child in shape.listChildren()) {
                                        val childLocal = child.copyRotationMatrix(null).invert(null).mult(
                                            local.subtract(child.copyOffset(null)), Vector3f())
                                         val vertices = com.atsuishio.superbwarfare.physics.tracked.TrackedPlateProfile.vertices(child.shape)
                                         if (vertices.isEmpty()) continue
                                        if (abs(childLocal.x) > vertices.maxOf { abs(it.x) } + wheel.halfWidth) continue
                                        penetration = maxOf(penetration, wheel.radius -
                                            com.atsuishio.superbwarfare.physics.tracked.TrackedPlateProfile.distance(
                                                net.minecraft.world.phys.Vec3(childLocal.x.toDouble(), childLocal.y.toDouble(), childLocal.z.toDouble()), vertices))
                                    }
                                }
                            }
                            gap = maxOf(gap, runtime.continuousJointGapsM().values.flatten().maxOrNull() ?: 0.0)
                            if (observed >= 2.0) {
                                val evidence = "impulses=$impulses penetration=$penetration gap=$gap directWheelTerrain=$directWheelTerrain feedbackSamples=$feedbackSamples totalMass=$totalMass turretMass=${turret.mass} turretGap=$turretGap stamp=$stamp"
                                Mod.LOGGER.info("[static-wheel-belt-contact] {}", evidence)
                                check(impulses.size == 12 && impulses.values.all { it > 0.0 }) { "twelve road-wheel contacts: $evidence" }
                                check(impulses.values.sum() > runtime.spec.sprungAssemblyMassKg * 9.81 * observed * .5) { "chassis contact load: $evidence" }
                                check(impulses.values.sum() < runtime.spec.massKg * 9.81 * observed * 1.5) { "no static incline wedging: $evidence" }
                                check(penetration < .005) { "5 mm wheel/belt penetration: $evidence" }
                                check(gap < .02) { "20 mm physical closure: $evidence" }
                                check(directWheelTerrain == 0.0) { "wheels must not bypass the belt: $evidence" }
                                check(feedbackSamples > 0) { "resolved belt support must reach shared feedback: $evidence" }
                                check(turretGap < .02f) { "20 mm actual turret capture: $evidence" }
                                done.complete(evidence)
                            }
                         } catch (failure: Throwable) {
                             Mod.LOGGER.error("[static-wheel-belt-failure] hull={} rotation={} velocity={} {}",
                                 hull.getPhysicsLocation(null), hull.getPhysicsRotation(null), hull.getLinearVelocity(null),
                                 runtime.nativeFailureDiagnostic())
                             done.completeExceptionally(failure)
                        }
                    }
                    disposeObservation = { subscription.dispose() }
                })
            }
            .thenWaitUntil {
                helper.assertTrue(setup.get()?.isDone == true, "static observation setup must complete")
                setup.get()!!.join()
                helper.assertTrue(done.isDone, "observe five settling and two load seconds")
                done.join()
            }
            .thenSucceed()
    }

    /**
     * The production entity entry must own its complete tree and retire it on discard.
     * The fixture uses the same flat terrain and placement as the static load gate.
     */
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_multibody", batch = "multibody-assembly", timeoutTicks = 240)
    fun normal99APlacementOwnsAndReleasesItsMultiBody(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val baseline = physics.submitTask("99A multibody baseline") {
            (physics.physicsSpace() as MultiBodySpace).multiBodyList.toSet()
        }
        val vehicle = placeStatic99A(helper)
        val host = SparkPhysics.host(vehicle)
        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            if (!vehicle.isRemoved) vehicle.discard()
        }
        var assembly: CompletableFuture<*>? = null
        var verifyTeardown: CompletableFuture<*>? = null
        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.hasBody(vehicle), "static 99A must assemble through VehiclePhysics")
                helper.assertTrue(baseline.isDone, "multibody baseline must be captured")
            }
            .thenExecute {
                assembly = physics.submitTask("check 99A multibody assembly") {
                    val space = physics.physicsSpace() as MultiBodySpace
                    val chassis = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                    val turret = host.allPhysicsBodies.getValue("sbw_turret") as MultiBodyCollider
                    val tree = chassis.multiBody
                    check(turret.multiBody === tree && host.allPhysicsBodies["sbw_barrel"] == null)
                    check(space.multiBodyList.toSet() == baseline.join() + tree)
                    // Per side: two inclines, two wrap chords on each end road wheel and five
                    // intervals of two hulls each (decision D5, 2026-11-24).
                    check(tree.listColliders().count { it.collisionShape is MaterialSpanShape } == MATERIAL_HULLS)
                    val stamp = checkNotNull(physics.substepStamp)
                    check(stamp.dtSeconds == 1.0 / 45.0 && stamp.subdivisions == 1 &&
                        physics.stepSeconds == 1f / 45f &&
                        space.solverInfo.numIterations() == 20)
                    MultiBodyQueries(space, tree).use { query ->
                        val total = (-1 until tree.countConfiguredLinks()).sumOf { link ->
                            val state = query.point(MultiBodyQueries.Point(link, Vector3d.ZERO))
                            check(state.localInertia().x() > 0.0 && state.localInertia().y() > 0.0 &&
                                state.localInertia().z() > 0.0)
                            state.mass()
                        }
                        check(abs(total - 55_000.0) < 0.1) { "complete material mass: $total" }
                    }
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(assembly)
                helper.assertTrue(check.isDone, "multibody assembly check must finish")
                check.join()
                val render = VehiclePhysics.renderState(vehicle).tracked
                helper.assertTrue(render?.finite() == true, "the solved tracked snapshot must be published")
                checkNotNull(render)
                for (side in TrackedSide.entries) {
                    helper.assertTrue(render.side(side).wheels.size == 8 &&
                        render.side(side).segments.size == MATERIAL_HULLS / TrackedSide.entries.size,
                        "the solved snapshot must contain a complete side")
                }
            }
            .thenExecute { vehicle.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "vehicle close must finish")
                checkNotNull(close).join()
            }
            .thenExecute {
                verifyTeardown = physics.submitTask("check 99A multibody teardown") {
                    val space = physics.physicsSpace() as MultiBodySpace
                    check(space.multiBodyList.toSet() == baseline.join())
                    check(host.allPhysicsBodies.isEmpty())
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(verifyTeardown)
                helper.assertTrue(check.isDone, "multibody teardown check must finish")
                check.join()
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_multibody", batch = "multibody-static-load", timeoutTicks = 240)
    fun normal99AContinuesToCarryLoadOnBothTracks(helper: GameTestHelper) {
        val physics = SparkPhysics.get(helper.getLevel())
        val vehicle = placeStatic99A(helper)
        val done = CompletableFuture<Void>()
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
                setup = physics.submitTask("observe both loaded multibody tracks") {
                    val hull = host.allPhysicsBodies.getValue("sbw_chassis") as MultiBodyCollider
                    val epoch = checkNotNull(physics.substepStamp).epoch
                    val trackedSpec = checkNotNull(checkNotNull(VehiclePhysics.bodies[vehicle]).spec.trackedSpec)
                    val upwardImpulse = DoubleArray(TrackedSide.entries.size)
                    var loadedSteps = 0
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
                        if (!done.isDone) {
                            try {
                                val stamp = checkNotNull(physics.substepStamp)
                                check(stamp.epoch == epoch) { "The original Level must sustain contact without recovery" }
                                // Read-only diagnostic at every step, including the free-fall steps.
                                VehiclePhysics.renderState(vehicle).tracked?.let { diagnosticRender ->
                                    Mod.LOGGER.info("[multibody-99a-endpoints] step={} upwardNs={} errorM={}",
                                        stamp.baseStep, upwardImpulse.toList(),
                                        fixedEndpointError(diagnosticRender, trackedSpec))
                                }
                                if (upwardImpulse.all { it > 0.0 }) {
                                    val render = checkNotNull(VehiclePhysics.renderState(vehicle).tracked)
                                    val error = fixedEndpointError(render, trackedSpec)
                                    Mod.LOGGER.info("[multibody-99a-load] stamp={} upwardNs={} endpointErrorM={}",
                                        stamp, upwardImpulse.toList(), error)
                                    check(error <= FIXED_ENDPOINT_TOLERANCE_M) {
                                        "belt endpoints must stay on the wheel reference points: $error m"
                                    }
                                    if (++loadedSteps == 6) done.complete(null)
                                } else {
                                    loadedSteps = 0
                                }
                            } catch (failure: Throwable) {
                                done.completeExceptionally(failure)
                            }
                        }
                        upwardImpulse.fill(0.0)
                    })
                    subscriptions
                }
            }
            .thenWaitUntil {
                val check = checkNotNull(setup)
                helper.assertTrue(check.isDone, "multibody contact observation must install")
                check.join()
                helper.assertTrue(physics.isRunning, "Level worker must survive the stationary load")
                helper.assertTrue(done.isDone, "observe six consecutive substeps with both tracks carrying load")
                done.join()
            }
            .thenSucceed()
    }

    /**
     * Largest error, in metres, of a published belt against the fixed-endpoint contract:
     * consecutive segments share their end and start points, and every road wheel's
     * reference cube centre (its published wheel centre plus the authored offset) is one
     * of those shared points. Both come from the same snapshot in the chassis frame.
     */
    internal fun fixedEndpointError(render: TrackedRenderState, spec: TrackedVehicleSpec): Double =
        TrackedSide.entries.maxOf { side ->
            val pose = render.side(side)
            val ends = pose.segments.map { segment ->
                val start = segment.point(-segment.length / 2.0)
                val end = segment.point(segment.length / 2.0)
                Vec3(start.x, start.y, start.z) to Vec3(end.x, end.y, end.z)
            }
            val joints = ends.zipWithNext()
            val continuity = joints.maxOf { (left, right) -> left.second.distanceTo(right.first) }
            val wheels = pose.wheels.associateBy { it.bone }
            val references = spec.side(side).wheelReferences
            check(references.size == wheels.values.count { it.suspended }) { "$side needs one datum per road wheel" }
            val reference = references.maxOf { datum ->
                val wheel = wheels.getValue(datum.bone)
                val expected = Vec3(
                    wheel.x,
                    wheel.y + datum.center.y - datum.wheelPivot.y,
                    wheel.z + datum.center.z - datum.wheelPivot.z,
                )
                joints.minOf { (left, _) -> left.second.distanceTo(expected) }
            }
            maxOf(continuity, reference)
        }

    /**
     * Carves an underground test chamber sealed by a stone roof and perimeter walls so Forge's
     * noise-overworld GameTestServer at y = -60 never drops gravel or leaks fluid into the arena.
     */
    internal fun prepareSealedChamber(
        level: net.minecraft.server.level.ServerLevel,
        origin: BlockPos,
        halfX: Int,
        halfZ: Int,
        floorY: Int = 0,
        ceilingY: Int = 9,
    ) {
        val stone = Blocks.STONE.defaultBlockState()
        val air = Blocks.AIR.defaultBlockState()
        // Seal roof and outer walls first (flag 2 = sync clients, skip neighbour cascade into rock).
        for (x in -(halfX + 1)..(halfX + 1)) for (z in -(halfZ + 1)..(halfZ + 1)) {
            level.setBlock(origin.offset(x, ceilingY, z), stone, 2)
            if (abs(x) == halfX + 1 || abs(z) == halfZ + 1) {
                for (y in floorY until ceilingY) {
                    level.setBlock(origin.offset(x, y, z), stone, 2)
                }
            }
        }
        for (x in -halfX..halfX) for (z in -halfZ..halfZ) {
            level.setBlock(origin.offset(x, floorY, z), stone, 2)
            for (y in (floorY + 1) until ceilingY) {
                level.setBlock(origin.offset(x, y, z), air, 2)
            }
        }
    }

    /**
     * Flat stone (x in [-11, 11], z in [-11, 11] blocks around the test origin, top 1 m above it,
     * sealed against falling gravel/fluids above y = 8) and a tracked vehicle dropped from 3 m at [yaw]
     * degrees (default: the original oblique 41.8 degrees).
     */
    internal fun <T : VehicleEntity> placeStaticTracked(
        helper: GameTestHelper,
        type: net.minecraft.world.entity.EntityType<T>,
        yaw: Float = 41.8f,
    ): VehicleEntity {
        val level = helper.getLevel()
        val origin = helper.absolutePos(BlockPos.ZERO)
        prepareSealedChamber(level, origin, halfX = 11, halfZ = 11, floorY = 0, ceilingY = 9)
        return checkNotNull(type.create(level)).also { vehicle ->
            vehicle.setPos(origin.x + .5, origin.y + 3.0, origin.z + .5)
            vehicle.yRot = yaw
            level.addFreshEntity(vehicle)
        }
    }

    internal fun placeStatic99A(helper: GameTestHelper, yaw: Float = 41.8f): VehicleEntity =
        placeStaticTracked(helper, ModEntities.ZTZ_99A.get(), yaw)
}
