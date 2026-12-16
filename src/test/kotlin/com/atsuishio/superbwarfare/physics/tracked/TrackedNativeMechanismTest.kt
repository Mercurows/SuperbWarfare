package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.track.TrackRunAssembly
import com.jme3.bullet.PhysicsSoftSpace
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.StepFlag
import com.jme3.bullet.SolverMode
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/** Full authored assembly using the shipped row API and production geometry.
 * Local suspension impulses exercise the mechanism without entity driving. */
class TrackedNativeMechanismTest {
    init { NativePhysicsLoader.load() }

    internal class Rig(height: Float? = null, val bent: Boolean = false, val plateau: Boolean = false,
                      val release: Boolean = false, val forward: Boolean = true,
                      val ridgeSkew: Float = 0f, val insertionVariant: Int = 0,
                      val materialCornerCuts: Boolean = true,
                      val sharedSpace: PhysicsSoftSpace? = null, val xOffset: Float = 0f,
                      val dt: Float = DT) : AutoCloseable {
        val spec = TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", Json.decodeFromString(
            TrackedVehicleDefinition.serializer(), File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText()),
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
        val space = sharedSpace ?: object : PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT) {
            override fun needsCollision(a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                if (a.isStatic && b.isStatic) return false
                if (a.collisionGroup and b.collideWithGroups == 0 && b.collisionGroup and a.collideWithGroups == 0) return false
                return a.owner == null || a.owner !== b.owner ||
                    a.collideWithOwnerGroups and b.collisionGroup != 0 || b.collideWithOwnerGroups and a.collisionGroup != 0
            }
            override fun onContactConceived(p: Long, m: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
                configureContact(p, a, b)
                return true
            }
            override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, p: Long) = configureContact(p, a, b)
        }
        val host = object : PhysicsHost {
            override val physicsLevel: cn.solarmoon.spark_core.physics.level.PhysicsLevel get() = error("native fixture")
            override val allPhysicsBodies = java.util.concurrent.ConcurrentHashMap<String, PhysicsCollisionObject>()
        }
        val origin = Vector3f(xOffset, height ?: (spec.side(TrackedSide.LEFT).belt.halfThicknessM - spec.side(TrackedSide.LEFT).envelope!!.bottom.start.y).toFloat(), 0f)
        val hull = PhysicsRigidBody(CompoundCollisionShape(spec.hullBoxes.size).also { shape ->
            for (box in spec.hullBoxes) shape.addChildShape(BoxCollisionShape(box.halfExtents.bullet()).apply { margin = .001f },
                box.center.bullet(), Quaternion(box.rotation.x, box.rotation.y, box.rotation.z, box.rotation.w).toRotationMatrix())
        }, spec.sprungAssemblyMassKg.toFloat())
        val wheels = linkedMapOf<TrackedSide, List<PhysicsRigidBody>>()
        val plates = linkedMapOf<TrackedSide, List<PhysicsRigidBody>>()
        val views = linkedMapOf<TrackedSide, TrackedContinuousBelt>()
        val surfaces = arrayListOf<TrackedTerrainSurface>()
        var suppressCorners = false
        var failRightCandidates = false
        /** Short contact-force reproductions use the production adapter and
         * mechanism. Existing passive fixtures leave this unset. */
        var contactDemand: TrackedDriveController.Demand? = null
        var contactCommands = 0
        lateinit var terrain: PhysicsRigidBody
        val mechanism: TrackedNativeMechanism
        val bodies get() = listOf(hull) + wheels.values.flatten() + plates.values.flatten()
        private var timedSteps = 0
        private var prepareNanos = 0L
        private var updateNanos = 0L
        private val costs = ArrayList<Long>()
        private var worstJump = 1.0

        init {
            require(dt.isFinite() && dt > 0f)
            space.solverInfo.setNumIterations(Integer.getInteger("sbw.physics.test.iterations", spec.solverIterations))
            space.solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
            space.solverInfo.setContactErp(.1f)
            hull.setPhysicsLocation(origin); hull.setCollideWithGroups(0); hull.setEnableSleep(false)
            space.addCollisionObject(hull)
            val vertices = arrayListOf<Vector3f>(); val triangles = arrayListOf<Int>()
            for (s in TrackedSide.entries) {
                val side = spec.side(s)
                wheels[s] = side.wheels.map { wheel ->
                    PhysicsRigidBody(TrackedDynamicBelt.wheelShape(side, wheel), wheel.massKg.toFloat()).also { body ->
                        body.owner = host
                        TrackedEnvelopeCollision.continuousWheel(wheel.role).applyTo(body)
                        body.friction = 0f; body.setDamping(0f, 0f); body.setEnableSleep(false)
                        body.setPhysicsLocation(side.envelope!!.wheelCenters.getValue(wheel.index).bullet().addLocal(origin))
                        body.setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(wheel)); space.addCollisionObject(body)
                    }
                }
                plates[s] = TrackRunAssembly.createBodies(TrackedRunSpecs.compilePhysicalRuns(side, spec.vehicleId, spec.drivetrain.friction).single(), host).onEach {
                    it.setPhysicsLocation(it.getPhysicsLocation(null).add(origin)); it.setDamping(0f, 0f); it.setEnableSleep(false)
                    space.addCollisionObject(it)
                }
                val ordered = side.wheels.sortedBy { it.bindCenter.z }
                val profile = arrayListOf(-6f to 0f)
                for (road in 1..6) {
                    profile += ordered[road].bindCenter.z.toFloat() to 0f
                    if (bent && road < 6) {
                        val start = ordered[road].bindCenter.z
                        val distance = ordered[road + 1].bindCenter.z - start
                        val fractions = when {
                            release -> if (forward) listOf(.08) else listOf(.92)
                            plateau -> if (forward) listOf(.08, .37) else listOf(.63, .92)
                            else -> listOf(.37)
                        }
                        for (fraction in fractions)
                            profile += (start + fraction * distance).toFloat() to (if (plateau) .01f else .04f)
                    }
                }
                profile += 6f to 0f
                val at = vertices.size; val x = side.belt.centerPlaneX.toFloat() + xOffset; val width = (side.belt.widthM / 2 + .2).toFloat()
                for ((z, y) in profile) {
                    vertices += Vector3f(x - width, y, z - ridgeSkew * width)
                    vertices += Vector3f(x + width, y, z + ridgeSkew * width)
                }
                for (strip in 0 until profile.lastIndex) for (v in listOf(0, 1, 3, 0, 3, 2)) triangles += at + 2 * strip + v
            }
            val indices = triangles.toIntArray()
            terrain = PhysicsRigidBody(MeshCollisionShape(true, IndexedMesh(vertices.toTypedArray(), indices)).apply { margin = .02f }, 0f)
            terrain.setPhysicsLocation(Vector3f(0f, -.02f, 0f)); TrackedEnvelopeCollision.terrain(false).applyTo(terrain); terrain.friction = .8f
            space.addCollisionObject(terrain)
            if (insertionVariant != 0) {
                val installed = bodies + terrain
                installed.forEach { space.removeCollisionObject(it) }
                installed.shuffled(kotlin.random.Random(insertionVariant)).forEach { space.addCollisionObject(it) }
            }
            val surface = TrackedTerrainSurface(vertices.map { it.add(0f, -.02f, 0f) }, indices, .02f)
            surfaces += surface
            for (s in TrackedSide.entries) views[s] = TrackedContinuousBelt(spec.side(s), plates.getValue(s),
                spec.side(s).wheels.mapIndexed { i, wheel -> wheel.index to wheels.getValue(s)[i] }.toMap(), hull,
                nativeEndpoints = true, terrainCorners = surface::corners)
            mechanism = TrackedNativeMechanism(space, hull, spec, wheels, plates, views, emptyList(),
                { a, b, n, x, w, t ->
                    check(!failRightCandidates || a.x < 0) { "injected right candidate failure" }
                    if (suppressCorners) emptyList() else surfaces.flatMap { it.corners(a, b, n, x, w, t) }
                },
                materialCornerCuts = materialCornerCuts)
        }

        val speeds get() = if (forward) 0.0 to 0.0 else -.6 to -.6
        fun step() {
            val before = if (ridgeSkew != 0f && timedSteps > 0) mechanism.energyComponents() else null
            val pathBefore = if (before != null) mechanism.pathState() else emptyList()
            val start = System.nanoTime()
            mechanism.prepare(dt, contactDemand?.let { it.leftTargetSpeedMps to it.rightTargetSpeedMps } ?: speeds)
            val prepared = System.nanoTime()
            val installed = if (ridgeSkew != 0f) mechanism.energyComponents() else null
            space.update(dt, 0, StepFlag.contactConceived or StepFlag.contactProcessed)
            val finished = System.nanoTime()
            if (installed != null) {
                val solved = mechanism.energyComponents()
                val jump = maxOf(installed.sum() - (before?.sum() ?: installed.sum()), solved.sum() - installed.sum())
                if (jump > worstJump && (timedSteps >= 240 || jump > 1000)) {
                    worstJump = jump
                    println("oblique_first_jump variant=$insertionVariant step=$timedSteps before=${before?.contentToString()} installed=${installed.contentToString()} solved=${solved.contentToString()} audit=${mechanism.audit()} " +
                        "pathBefore=$pathBefore pathAfter=${mechanism.pathState()} folds=${views.values.flatMap { it.observeFolds() }}")
                    println("oblique_contact_rows ${mechanism.contactRows().contentToString()}")
                }
            }
            if (++timedSteps > kotlin.math.round(1.0 / dt).toInt()) {
                prepareNanos += prepared - start; updateNanos += finished - prepared; costs += finished - start
            }
        }
        private fun configureContact(point: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
            val demand = contactDemand ?: return
            val side = TrackedSide.entries.firstOrNull { side ->
                a in plates.getValue(side) && b === terrain || b in plates.getValue(side) && a === terrain
            } ?: return
            val belt = (if (a === terrain) b else a) as PhysicsRigidBody
            val result = TrackedContactKernel.apply(point, belt, belt === a, hull, spec.side(side),
                spec.drivetrain, spec.massKg, demand, TrackedContactKernel.Feedback(), mechanism::surfaceVelocity,
                coupledFriction = true)
            if (result.driven) contactCommands++
        }
        override fun close() {
            if (costs.isNotEmpty()) {
                val sorted = costs.sorted()
                println("runtime_full_step hz=${kotlin.math.round(1.0 / dt).toInt()} samples=${costs.size} measuredSimulationSeconds=${costs.size * dt.toDouble()} prepareMs=${prepareNanos/1e6/costs.size} updateMs=${updateNanos/1e6/costs.size} " +
                    "meanMs=${(prepareNanos+updateNanos)/1e6/costs.size} p95Ms=${sorted[kotlin.math.ceil(sorted.lastIndex*.95).toInt()]/1e6} " +
                    "wallSecondsPerSimulationSecond=${(prepareNanos+updateNanos)/1e9/(costs.size * dt.toDouble())}")
            }
            mechanism.close(); views.values.forEach { it.close() }
            if (sharedSpace == null) space.destroy()
            else (bodies + terrain).forEach { if (it.isInWorld) space.removeCollisionObject(it) }
        }
    }

    @Test fun fullAuthoredAssemblyFallsWithFiniteMaterialInertiaAndResumesAfterTerrainWait() {
        Rig(height = 20f).use { rig ->
            val bodies = rig.bodies; val inertia = bodies.map { it.getInverseInertiaLocal(null) }
            assertEquals(55000.0, bodies.sumOf { it.mass.toDouble() }, .01)
            repeat(24) { rig.step() }
            val vy = bodies.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / 55000
            assertEquals(-9.81, vy / (24 * DT), .5)
            rig.mechanism.suspend(); assertTrue(rig.space.jointList.isEmpty())
            repeat(8) { rig.step() }
            assertEquals(40, rig.space.jointList.size)
            for ((i, body) in bodies.withIndex()) {
                assertEquals(inertia[i], body.getInverseInertiaLocal(null))
                assertTrue((0..2).all { body.getInverseInertiaLocal(null)[it].isFinite() && body.getInverseInertiaLocal(null)[it] > 0 })
            }
            for (view in rig.views.values) for (fold in view.observeFolds()) assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
            rig.mechanism.close(); rig.mechanism.close(); assertTrue(rig.space.jointList.isEmpty())
            assertThrows(IllegalStateException::class.java) { rig.step() }
        }
    }

    @Test fun actualWheelContactsAndCapturedEndpointsCarryTheCompleteVehicleOnFlatTerrain() = loaded(false)
    @Test fun actualTenCornerFoldsKeepTwoUnequalSegmentsAndIndependentSuspension() = loaded(true)

    @Test fun flatLoadedWheelJunctionsStayStraightUnderAProductionContactForcePulse() = contactForcePulse(false)
    @Test fun asymmetricSuspensionLoadRetainsFlatJunctionsUnderAProductionContactForcePulse() = contactForcePulse(true)

    private fun contactForcePulse(asymmetric: Boolean) {
        Rig().use { rig ->
            repeat(240) { rig.step() }
            if (asymmetric) rig.wheels.getValue(TrackedSide.LEFT)[3]
                .applyCentralImpulse(Vector3f(0f, 2 * 27500 * 9.81f * DT / 6, 0f))
            rig.contactDemand = TrackedDriveController.Demand(TrackedDriveController.DriveState.DRIVE,
                1.0, 1.0, .25, leftTargetSpeedMps = .25, rightTargetSpeedMps = .25)
            var gap = 0.0; var tangent = 0.0; var penetration = 0f; var arch = 0.0
            var work = 0.0; var independentWork = 0.0; var normalImpulse = 0.0; var tractionImpulse = 0.0
            repeat(48) {
                val independent = TrackedIndependentWork(rig.bodies)
                rig.step()
                work = maxOf(work, rig.mechanism.audit().workErrorJ)
                independentWork = maxOf(independentWork, independent.error(rig.mechanism.solveEvidence(), rig.space.getGravity(null), DT))
                for (view in rig.views.values) {
                    gap = maxOf(gap, view.worstGapM())
                    tangent = maxOf(tangent, view.tangentErrorsM().values.max())
                    for (fold in view.observeFolds()) {
                        assertFalse(fold.supported, "flat terrain cannot activate an artificial supporting fold")
                        assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
                        val chord = fold.secondOuter.subtract(fold.firstOuter)
                        for (point in listOf(fold.firstFold, fold.secondFold)) {
                            val fraction = point.subtract(fold.firstOuter).dot(chord) / chord.lengthSqr()
                            arch = maxOf(arch, point.y - fold.firstOuter.add(chord.scale(fraction)).y)
                        }
                    }
                }
                for (m in rig.space.listManifoldIds()) {
                    val terrainContact = PersistentManifolds.getBodyAId(m) == rig.terrain.nativeId() ||
                        PersistentManifolds.getBodyBId(m) == rig.terrain.nativeId()
                    for (p in PersistentManifolds.listPointIds(m)) {
                        penetration = maxOf(penetration, -ManifoldPoints.getDistance1(p))
                        if (terrainContact) {
                            normalImpulse += ManifoldPoints.getAppliedImpulse(p)
                            tractionImpulse += abs(ManifoldPoints.getAppliedImpulseLateral1(p).toDouble()) +
                                abs(ManifoldPoints.getAppliedImpulseLateral2(p).toDouble())
                        }
                    }
                }
            }
            println("runtime_contact_force asymmetric=$asymmetric commands=${rig.contactCommands} gap=$gap tangent=$tangent penetration=$penetration arch=$arch workJ=$work independentWorkJ=$independentWork normalNs=$normalImpulse frictionNs=$tractionImpulse")
            assertTrue(rig.contactCommands > 0 && tractionImpulse > 0.0, "production contacts must deliver a real tangential force")
            assertTrue(normalImpulse > rig.spec.massKg * 9.81 * 48 * DT * .5)
            assertTrue(gap < .02 && tangent < .005 && penetration < .005f && arch < .005)
            assertTrue(work < .001 && independentWork < .001, "retain original native and independent work reconciliation gates")
        }
    }
    @Test fun translatedObliqueAssemblyDropsOntoAFlatMeshAndLoadsEveryRoadWheel() {
        Rig(height = 3f).use { rig ->
            val turn = Quaternion().fromAngleNormalAxis(Math.toRadians(41.8).toFloat(), Vector3f.UNIT_Y)
            val offset = Vector3f(8.5f, 64f, 8.5f)
            for (body in rig.bodies) {
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null), Vector3f()).addLocal(offset))
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null), Quaternion()))
            }
            rig.space.removeCollisionObject(rig.terrain)
            val vertices = arrayOf(Vector3f(-12f, -.02f, -12f), Vector3f(-12f, -.02f, 12f),
                Vector3f(12f, -.02f, 12f), Vector3f(12f, -.02f, -12f)).map { it.add(offset) }
            val indices = intArrayOf(0, 1, 2, 0, 2, 3)
            rig.terrain = PhysicsRigidBody(MeshCollisionShape(true, IndexedMesh(vertices.toTypedArray(), indices))
                .apply { margin = .02f }, 0f).also {
                TrackedEnvelopeCollision.terrain(false).applyTo(it); it.friction = .8f
                rig.space.addCollisionObject(it)
            }
            rig.surfaces.clear(); rig.surfaces += TrackedTerrainSurface(vertices, indices, .02f)
            val wheelImpulses = TrackedSide.entries.flatMap { side -> rig.spec.side(side).wheels.mapIndexedNotNull { i, wheel ->
                rig.wheels.getValue(side)[i].takeIf { wheel.isSuspended }
            } }.associateWith { 0.0 }.toMutableMap()
            var gap = 0.0; var penetration = 0f
            repeat(1680) { step ->
                rig.step()
                if (step >= 1200) {
                    gap = maxOf(gap, rig.views.values.maxOf { it.worstGapM() })
                    for (m in rig.space.listManifoldIds()) {
                        val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(m))
                        val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(m))
                        for (p in PersistentManifolds.listPointIds(m)) {
                            penetration = maxOf(penetration, -ManifoldPoints.getDistance1(p))
                            val wheel = (a as? PhysicsRigidBody)?.takeIf { it in wheelImpulses }
                                ?: (b as? PhysicsRigidBody)?.takeIf { it in wheelImpulses } ?: continue
                            val normal = Vector3f(); ManifoldPoints.getNormalWorldOnB(p, normal)
                            wheelImpulses[wheel] = wheelImpulses.getValue(wheel) + ManifoldPoints.getAppliedImpulse(p) *
                                (if (wheel === a) normal.y else -normal.y).coerceAtLeast(0f)
                        }
                    }
                }
            }
            println("runtime_oblique_drop gap=$gap penetration=$penetration wheelImpulses=${wheelImpulses.values} path=${rig.mechanism.pathState()}")
            assertTrue(wheelImpulses.size == 12 && wheelImpulses.values.all { it > 0 }, "each station must carry real wheel/belt load after a basic drop")
            assertTrue(gap < .02 && penetration < .005f)
            assertTrue(rig.views.values.flatMap { it.observeFolds() }.none { it.supported }, "flat mesh has no internal terrain corner")
        }
    }
    @Test fun twoCompleteMechanismsShareOneWorldAndSurviveOneRejectedPreparation() = dualMechanismLifecycle(false)

    /** External-force integration is part of the original work gate; retain
     * this reproduction in the default matrix until its residual is resolved. */
    @Test
    fun fallingAssemblyRetainsTheOriginalWorkGateAfterAnotherMechanismDetaches() = dualMechanismLifecycle(true)

    private fun dualMechanismLifecycle(auditGravity: Boolean) {
        Rig(height = 20f).use { first ->
            Rig(height = 20f, sharedSpace = first.space, xOffset = 20f).use { second ->
                repeat(24) {
                    first.mechanism.prepare(DT, first.speeds); second.mechanism.prepare(DT, second.speeds)
                    first.space.update(DT, 0)
                }
                assertEquals(110000.0, (first.bodies + second.bodies).sumOf { it.mass.toDouble() }, .02)
                for (rig in listOf(first, second)) {
                    val vy = rig.bodies.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / 55000
                    assertEquals(-9.81, vy / (24 * DT), .5)
                    assertTrue(rig.views.values.all { view -> view.renderSegments(rig.hull).all { it.finite() } })
                }
                second.failRightCandidates = true
                assertThrows(TrackedNativeMechanism.PreparationFailure::class.java) { second.mechanism.prepare(DT, second.speeds) }
                second.mechanism.close()
                fun verticalSpeed() = first.bodies.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / 55000
                // Gravity was checked above for both complete mechanisms. With
                // the uniform acceleration disabled, retain the actual falling
                // velocities and audit the surviving constraints' work alone:
                // there is no float external-force addition in this phase.
                if (!auditGravity) first.space.setGravity(Vector3f())
                val before = verticalSpeed()
                var independentWork = 0.0
                var worstReconciliation: TrackedIndependentWork.Reconciliation? = null
                repeat(12) {
                    val independent = TrackedIndependentWork(first.bodies)
                    first.step()
                    val reconciliation = independent.reconcile(first.mechanism.solveEvidence(), first.space.getGravity(null), DT)
                    if (reconciliation.errorJ > independentWork) worstReconciliation = reconciliation
                    independentWork = maxOf(independentWork, reconciliation.errorJ)
                }
                assertEquals(before - if (auditGravity) 12 * DT * 9.81 else 0.0, verticalSpeed(), 1e-5)
                assertEquals(40, first.space.jointList.size)
                println("runtime_two_mechanisms audit=${first.mechanism.audit()} independentWork=$independentWork reconciliation=$worstReconciliation")
                assertTrue(first.mechanism.audit().workErrorJ < .001)
                assertTrue(independentWork < .001)
            }
        }
    }
    @Test fun laterallyObliqueRealRidgesCarryLoadWithOriginalImpulseAndWorkGates() {
        repeat(System.getProperty("sbw.physics.test.obliqueRepeats", "1").toInt()) { loaded(true, 3f, it) }
    }
    @Test fun materialCornerCutsCarryLoadAcrossObliqueRidges() {
        repeat(System.getProperty("sbw.physics.test.obliqueRepeats", "1").toInt()) { loaded(true, 6f, it, true) }
    }

    @Test fun obliqueRealRidgesReportTheirInstalledChartBeforeAnyNativeSolve() {
        for (skew in listOf(1f, 3f, 6f)) Rig(bent = true, ridgeSkew = skew, materialCornerCuts = false).use { rig ->
            if (skew == 6f) {
                val bodies = rig.plates.values.flatten()
                val children = bodies.map { (it.collisionShape as CompoundCollisionShape).listChildren()[0].shape.nativeId() }
                val failure = assertThrows(IllegalStateException::class.java) { rig.mechanism.prepare(DT, rig.speeds) }
                assertTrue(failure.message!!.contains("side=LEFT plate=1"))
                assertEquals(children, bodies.map { (it.collisionShape as CompoundCollisionShape).listChildren()[0].shape.nativeId() },
                    "out-of-domain chart must not install either side's candidate colliders")
            } else {
                rig.mechanism.prepare(DT, rig.speeds)
                assertTrue(rig.views.values.any { view -> view.observeFolds().any { it.supported } }, "real ridge skew=$skew")
            }
        }
    }

    @Test fun identicalGeometryRetainsTheExactInstalledChildShapes() {
        Rig(height = 20f).use { rig ->
            rig.mechanism.prepare(DT, rig.speeds)
            val bodies = rig.plates.values.flatten()
            fun children() = bodies.map { (it.collisionShape as CompoundCollisionShape).listChildren()[0].shape.nativeId() }
            val installed = children()
            rig.mechanism.prepare(DT, rig.speeds)
            assertEquals(installed, children())
        }
    }

    @Test fun failedSecondSideCandidatePreservesBothCommittedChartsOwnersAndInstalledBoundaries() {
        Rig(bent = true).use { rig ->
            rig.suppressCorners = true
            rig.mechanism.prepare(DT, rig.speeds)
            val plates = rig.plates.values.flatten()
            fun children() = plates.map { (it.collisionShape as CompoundCollisionShape).listChildren()[0].shape.nativeId() }
            val installed = children()
            val paths = rig.mechanism.pathState()
            val folds = rig.views.values.map { it.observeFolds() }
            val boundary = TrackedInstalledBoundary(plates)
            val energy = rig.mechanism.mechanicalEnergy()
            val poses = rig.bodies.map { it.getPhysicsLocation(null) to it.getPhysicsRotation(null) }
            val velocities = rig.bodies.map { it.getLinearVelocity(null) to it.getAngularVelocity(null) }
            rig.suppressCorners = false; rig.failRightCandidates = true
            repeat(2) {
                assertThrows(IllegalStateException::class.java) { rig.mechanism.prepare(DT, rig.speeds) }
                assertEquals(paths, rig.mechanism.pathState())
                assertEquals(folds, rig.views.values.map { it.observeFolds() })
                assertEquals(installed, children())
                assertEquals(0f, boundary.distanceTo(TrackedInstalledBoundary(plates)), 0f)
                assertEquals(energy, rig.mechanism.mechanicalEnergy(), 0.0)
            }
            rig.failRightCandidates = false
            rig.mechanism.prepare(DT, rig.speeds)
            assertTrue(rig.views.values.all { view -> view.observeFolds().all { it.supported && it.sequence == 1L } },
                "failed evaluations cannot consume corner acquisition sequences")
            assertEquals(poses, rig.bodies.map { it.getPhysicsLocation(null) to it.getPhysicsRotation(null) })
            assertEquals(velocities, rig.bodies.map { it.getLinearVelocity(null) to it.getAngularVelocity(null) })
        }
    }

    @Test fun failedSecondSideInstallationRestoresBothCollisionBoundariesAndThePublishedFolds() {
        Rig(bent = true).use { rig ->
            rig.suppressCorners = true
            rig.mechanism.prepare(DT, rig.speeds)
            val plates = rig.plates.values.flatten()
            fun children() = plates.map { (it.collisionShape as CompoundCollisionShape).listChildren().single().shape.nativeId() }
            val installed = children()
            val boundary = TrackedInstalledBoundary(plates)
            val paths = rig.mechanism.pathState()
            val folds = rig.views.values.map { it.observeFolds() }
            val energy = rig.mechanism.mechanicalEnergy()
            val motion = rig.bodies.map { listOf(it.getPhysicsLocation(null), it.getLinearVelocity(null),
                it.getAngularVelocity(null), it.getInverseInertiaLocal(null)) }
            var leftInstalled = 0
            rig.mechanism.surfaceInstallationObservation = { side, _ ->
                if (side == TrackedSide.LEFT) leftInstalled++
                else error("injected second-side child installation failure")
            }
            rig.suppressCorners = false
            val failure = assertThrows(TrackedNativeMechanism.PreparationFailure::class.java) {
                rig.mechanism.prepare(DT, rig.speeds)
            }
            assertTrue(failure.cause!!.message!!.contains("second-side child"))
            assertTrue(leftInstalled > 0, "failure must occur after changing the first side's installed shapes")
            assertEquals(installed, children())
            assertEquals(0f, boundary.distanceTo(TrackedInstalledBoundary(plates)), 0f)
            assertEquals(paths, rig.mechanism.pathState())
            assertEquals(folds, rig.views.values.map { it.observeFolds() })
            assertEquals(energy, rig.mechanism.mechanicalEnergy(), 0.0)
            assertEquals(motion, rig.bodies.map { listOf(it.getPhysicsLocation(null), it.getLinearVelocity(null),
                it.getAngularVelocity(null), it.getInverseInertiaLocal(null)) })
            assertTrue(rig.space.jointList.isEmpty(), "rejected native configuration must detach before another solve")
            rig.mechanism.surfaceInstallationObservation = null
            rig.mechanism.prepare(DT, rig.speeds)
            assertTrue(rig.views.values.all { view -> view.observeFolds().all { it.supported && it.sequence == 1L } })
            assertEquals(40, rig.space.jointList.size)
        }
    }

    @Test fun dormantZeroHalfDoesNotIntersectAnIrrelevantEndpointPlane() {
        Rig(height = 20f).use { rig ->
            rig.mechanism.prepare(DT, rig.speeds)
            val empty = rig.plates.values.flatten().first { body ->
                (body.collisionShape as CompoundCollisionShape).listChildren()[0].shape is EmptyShape
            }
            val rotation = empty.getPhysicsRotation(null)
            empty.setPhysicsRotation(Quaternion().fromAngleNormalAxis((Math.PI / 2).toFloat(), Vector3f.UNIT_X).mult(rotation))
            val position = empty.getPhysicsLocation(null); val inertia = empty.getInverseInertiaLocal(null)
            rig.mechanism.prepare(DT, rig.speeds)
            assertEquals(position, empty.getPhysicsLocation(null)); assertEquals(inertia, empty.getInverseInertiaLocal(null))
            assertTrue((empty.collisionShape as CompoundCollisionShape).listChildren()[0].shape is EmptyShape)
            assertTrue(rig.views.values.all { view -> view.renderSegments(rig.hull).all { it.finite() } })
        }
    }

    @Test fun translatedAndYawedAssemblyPreparesWithoutWorldCoordinateCancellation() {
        Rig(height = 20f).use { rig ->
            val turn = Quaternion().fromAngleNormalAxis(.73f, Vector3f.UNIT_Y)
            val translation = Vector3f(123.125f, 64f, -243.375f)
            for (body in rig.bodies) {
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null), Vector3f()).addLocal(translation))
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null), Quaternion()))
            }
            val positions = rig.bodies.map { it.getPhysicsLocation(null) }
            rig.mechanism.prepare(DT, rig.speeds)
            for ((i, body) in rig.bodies.withIndex()) assertEquals(positions[i], body.getPhysicsLocation(null))
            repeat(24) { rig.step() }
            val vy = rig.bodies.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / 55000
            assertEquals(-9.81, vy / (24 * DT), .5)
            for (view in rig.views.values) {
                assertTrue(view.renderSegments(rig.hull).all { it.finite() })
                for (fold in view.observeFolds()) assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
            }
        }
    }

    @Test fun acquiringLoadedTerrainKeepsTheInstalledMaterialBoundaryAndEnergyContinuous() {
        Rig(bent = true).use { rig ->
            rig.suppressCorners = true
            repeat(240) { rig.step() }
            val before = rig.mechanism.mechanicalEnergy()
            val beforeComponents = rig.mechanism.energyComponents()
            val poses = rig.bodies.map { it.getPhysicsLocation(null) }
            val velocities = rig.bodies.map { it.getLinearVelocity(null) }
            val inertia = rig.bodies.map { it.getInverseInertiaLocal(null) }
            val rotations = rig.bodies.map { it.getPhysicsRotation(null) }
            val spins = rig.bodies.map { it.getAngularVelocity(null) }
            val boundary = TrackedInstalledBoundary(rig.plates.values.flatten())
            rig.suppressCorners = false
            rig.mechanism.prepare(DT, 0.0 to 0.0)
            val installGain = rig.mechanism.mechanicalEnergy() - before
            val boundaryChange = boundary.distanceTo(TrackedInstalledBoundary(rig.plates.values.flatten()))
            println("runtime_acquire_install before=${beforeComponents.contentToString()} after=${rig.mechanism.energyComponents().contentToString()}")
            for (i in rig.bodies.indices) {
                assertEquals(poses[i], rig.bodies[i].getPhysicsLocation(null))
                assertEquals(velocities[i], rig.bodies[i].getLinearVelocity(null))
                assertEquals(inertia[i], rig.bodies[i].getInverseInertiaLocal(null))
                assertEquals(rotations[i], rig.bodies[i].getPhysicsRotation(null))
                assertEquals(spins[i], rig.bodies[i].getAngularVelocity(null))
            }
            var peak = before; var gain = 0.0; var target = 0.0
            var work = 0.0; var linearImpulse = 0.0; var angularImpulse = 0.0; var independentWork = 0.0
            repeat(96) {
                val independent = TrackedIndependentWork(rig.bodies)
                val previous = rig.mechanism.mechanicalEnergy(); rig.step()
                independentWork = maxOf(independentWork, independent.error(rig.mechanism.solveEvidence(), rig.space.getGravity(null), DT))
                val energy = rig.mechanism.mechanicalEnergy()
                peak = maxOf(peak, energy); gain = maxOf(gain, energy - previous)
                val audit = rig.mechanism.audit()
                work = maxOf(work, audit.workErrorJ)
                linearImpulse = maxOf(linearImpulse, audit.linearImpulseErrorNs)
                angularImpulse = maxOf(angularImpulse, audit.angularImpulseErrorNms)
                for (view in rig.views.values) for (fold in view.observeFolds()) if (fold.supported)
                    target = maxOf(target, fold.firstTargetErrorM ?: 0.0, fold.secondTargetErrorM ?: 0.0)
            }
            println("runtime_acquire installGain=$installGain boundary=$boundaryChange globalGain=${peak-before} stepGain=$gain target=$target workJ=$work independentWorkJ=$independentWork linearImpulseNs=$linearImpulse angularImpulseNms=$angularImpulse")
            assertTrue(boundaryChange < .005f, "installed native hull union must remain continuous")
            assertTrue(installGain <= 1 && peak - before <= 1 && gain <= 1)
            assertTrue(target < .005)
            assertTrue(work < .001 && linearImpulse < .001 && angularImpulse < .001)
            assertTrue(independentWork < .001, "independent material midpoint work")
        }
    }

    @Test fun resetDropsThePreviousCornerChartAndRestoresExactlyZeroFlatHalves() {
        Rig(bent = true).use { rig ->
            repeat(120) { rig.step() }
            assertTrue(rig.views.values.all { view -> view.observeFolds().all { it.supported } })
            rig.mechanism.reset()
            val translation = Vector3f(0f, 20f, 0f)
            for (body in rig.bodies) {
                body.setPhysicsLocation(body.getPhysicsLocation(null).add(translation))
                body.setLinearVelocity(Vector3f()); body.setAngularVelocity(Vector3f())
            }
            repeat(2) { rig.step() }
            for (view in rig.views.values) for (fold in view.observeFolds()) {
                assertFalse(fold.supported)
                assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
                assertTrue(fold.firstOuter.y > 10 && fold.secondOuter.y > 10)
            }
        }
    }

    @Test fun aShortPassivePlateauCoastHandsOffTheFirstActualCornerWithContinuousInstalledBoundaries() = passiveTransition(true, false)
    @Test fun reverseCornerHandoffRetainsBothCapturedOuterEndpoints() = passiveTransition(false, false)
    @Test fun theLastCornerExitRestoresExactlyZeroWithoutBoundaryOrEnergyJumps() = passiveTransition(true, true)
    @Test fun reverseLastCornerExitRestoresTheOtherExactlyZeroHalf() = passiveTransition(false, true)
    @Test fun loadedCornerHandoffWithMaterialFrictionPreservesInstalledBoundariesAndWork() = passiveTransition(true, false, true)
    @Test fun loadedLastCornerExitWithMaterialFrictionRestoresTheExactlyZeroHalf() = passiveTransition(true, true, true)

    private fun passiveTransition(forward: Boolean, release: Boolean, materialFriction: Boolean = false) {
        Rig(bent = true, plateau = true, release = release, forward = forward).use { rig ->
            repeat(240) { rig.step() }
            rig.bodies.forEach {
                if (!materialFriction) it.friction = 0f
                val initialSpeed = if (materialFriction) 1.2f else .6f
                it.setLinearVelocity(Vector3f(0f, 0f, if (forward) initialSpeed else -initialSpeed))
            }
            if (!materialFriction) rig.terrain.friction = 0f
            else rig.contactDemand = TrackedDriveController.Demand.COAST
            var transitions = 0; var boundary = 0f; var installGain = 0.0; var stepGain = 0.0; var target = 0.0
            var previous = rig.mechanism.mechanicalEnergy(); val baseline = previous; var peak = previous
            var gap = 0.0; var penetration = 0f; var work = 0.0; var linearImpulse = 0.0; var angularImpulse = 0.0; var independentWork = 0.0
            repeat(96) {
                val before = rig.mechanism.mechanicalEnergy()
                val beforeComponents = rig.mechanism.energyComponents()
                val beforePath = rig.mechanism.pathState()
                val installed = TrackedInstalledBoundary(rig.plates.values.flatten())
                rig.mechanism.prepare(DT, rig.speeds)
                val independent = TrackedIndependentWork(rig.bodies)
                val captures = rig.mechanism.captureObservations()
                val changed = rig.views.values.flatMap { it.observeFolds() }
                    .count { it.change == if (release) TrackedFoldEngagement.Change.RELEASED else TrackedFoldEngagement.Change.HANDED_OFF }
                if (changed > 0) {
                    if (release) println("runtime_release_install step=$it before=${beforeComponents.contentToString()} after=${rig.mechanism.energyComponents().contentToString()} pathBefore=$beforePath pathAfter=${rig.mechanism.pathState()}")
                    transitions += changed
                    boundary = maxOf(boundary, installed.distanceTo(TrackedInstalledBoundary(rig.plates.values.flatten())))
                    installGain = maxOf(installGain, rig.mechanism.mechanicalEnergy() - before)
                }
                rig.space.update(DT, 0, StepFlag.contactConceived or StepFlag.contactProcessed)
                val afterCaptures = rig.mechanism.captureObservations()
                val mismatch = captures.zip(afterCaptures).maxBy { (beforeCapture, afterCapture) ->
                    afterCapture.error.subtract(beforeCapture.error).subtractLocal(afterCapture.rate.mult(DT)).length()
                }
                val nonlinear = mismatch.second.error.subtract(mismatch.first.error).subtractLocal(mismatch.second.rate.mult(DT)).length()
                if (nonlinear > .0001f) println("runtime_capture_step step=$it nonlinear=$nonlinear before=${mismatch.first} after=${mismatch.second}")
                val evidence = rig.mechanism.solveEvidence()
                for (path in evidence.pathRows) assertTrue(evidence.rowImpulses[evidence.participants.size * 6 + path] <= 0f,
                    "the actual solved belt path can pull but cannot push a slack interval apart")
                independentWork = maxOf(independentWork, independent.error(evidence, rig.space.getGravity(null), DT))
                val energy = rig.mechanism.mechanicalEnergy()
                if (energy - previous > maxOf(1.0, stepGain)) println("runtime_transition_gain step=$it changed=$changed before=${beforeComponents.contentToString()} installed=${rig.mechanism.energyComponents().contentToString()} previous=$previous energy=$energy audit=${rig.mechanism.audit()} pathBefore=$beforePath pathAfter=${rig.mechanism.pathState()}")
                stepGain = maxOf(stepGain, energy - previous); previous = energy; peak = maxOf(peak, energy)
                val audit = rig.mechanism.audit(); work = maxOf(work, audit.workErrorJ)
                linearImpulse = maxOf(linearImpulse, audit.linearImpulseErrorNs)
                angularImpulse = maxOf(angularImpulse, audit.angularImpulseErrorNms)
                gap = maxOf(gap, rig.views.values.maxOf { it.worstGapM() })
                for (m in rig.space.listManifoldIds()) for (p in PersistentManifolds.listPointIds(m))
                    penetration = maxOf(penetration, -ManifoldPoints.getDistance1(p))
                for (fold in rig.views.values.flatMap { it.observeFolds() }) if (fold.supported) {
                    val error = maxOf(fold.firstTargetErrorM ?: 0.0, fold.secondTargetErrorM ?: 0.0)
                    if (error > .005 && error > target) {
                        println("runtime_transition_target step=$it fold=$fold")
                        println("runtime_transition_installed_support step=$it observations=${rig.mechanism.supportObservations()}")
                    }
                    target = maxOf(target, error)
                }
            }
            println("runtime_transition forward=$forward release=$release materialFriction=$materialFriction count=$transitions boundary=$boundary installGain=$installGain globalGain=${peak-baseline} stepGain=$stepGain target=$target gap=$gap penetration=$penetration workJ=$work independentWorkJ=$independentWork linearImpulseNs=$linearImpulse angularImpulseNms=$angularImpulse")
            assertTrue(transitions > 0, "fixture must actually exit the first real terrain edge")
            assertTrue(boundary < .005f && installGain <= 1 && stepGain <= 1 && target < .005)
            assertTrue(peak - baseline <= 1 && gap < .02 && penetration < .005f)
            assertTrue(work < .001 && linearImpulse < .001 && angularImpulse < .001)
            assertTrue(independentWork < .001, "independent material midpoint work")
            if (release) for (fold in rig.views.values.flatMap { it.observeFolds() }.filter { !it.supported })
                assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
        }
    }

    internal fun loaded(bent: Boolean, ridgeSkew: Float = 0f, insertionVariant: Int = 0,
                        materialCornerCuts: Boolean = true, hz: Int = 240) {
        require(hz == 60 || hz == 240)
        val dt = 1f / hz
        val observationSteps = hz * 2 / 5
        Rig(bent = bent, ridgeSkew = ridgeSkew, insertionVariant = insertionVariant,
            materialCornerCuts = materialCornerCuts, dt = dt).use { rig ->
            repeat(hz) { rig.step() }
            val wheelImpulses = rig.wheels.values.flatten().filterIndexed { index, _ -> rig.spec.side(if (index < 8) TrackedSide.LEFT else TrackedSide.RIGHT).wheels[index % 8].isSuspended }
                .associateWith { 0.0 }.toMutableMap()
            var penetration = 0f; var gap = 0.0; var tangent = 0.0; var support = 0.0
            val station = rig.spec.side(TrackedSide.LEFT).wheels.indexOfFirst { it.isSuspended && it.index == 3 }
            val pulseWheel = rig.wheels.getValue(TrackedSide.LEFT)[station]
            val before = pulseWheel.getPhysicsLocation(null).y
            val adjacent = rig.wheels.getValue(TrackedSide.LEFT)[station + 1]
            val adjacentBefore = adjacent.getPhysicsLocation(null).y
            // Identical physical impulse at both cadences, not four times larger at 60 Hz.
            pulseWheel.applyCentralImpulse(Vector3f(0f, 2 * 27500 * 9.81f * (1f / 240) / 6, 0f))
            var independent = 0f
            val baseline = rig.mechanism.mechanicalEnergy()
            var peak = baseline; var stepGain = 0.0; var work = 0.0; var linearImpulse = 0.0; var angularImpulse = 0.0; var independentWork = 0.0
            repeat(observationSteps) {
                val independentAudit = TrackedIndependentWork(rig.bodies)
                val energyBefore = rig.mechanism.mechanicalEnergy()
                val componentsBefore = rig.mechanism.energyComponents()
                val suspensionBefore=rig.mechanism.suspensionObservations()
                rig.step()
                independentWork = maxOf(independentWork, independentAudit.error(rig.mechanism.solveEvidence(), rig.space.getGravity(null), dt))
                val energy = rig.mechanism.mechanicalEnergy()
                if (energy-energyBefore>maxOf(1.0,stepGain)) {
                    println("runtime_load_gain hz=$hz bent=$bent step=$it before=${componentsBefore.contentToString()} after=${rig.mechanism.energyComponents().contentToString()} physicalWork=${rig.mechanism.physicalWork().contentToString()}")
                    println("runtime_load_contacts hz=$hz bent=$bent step=$it contacts=${rig.mechanism.contactRows().contentToString()}")
                    println("runtime_load_suspension hz=$hz step=$it motion=${suspensionBefore.zip(rig.mechanism.suspensionObservations()).map { (a,b) -> listOf(a.travel,b.travel,a.rate,b.rate,(b.travel-a.travel)-dt*b.rate,a.stiffness,a.compressionDamping,a.reboundDamping) }}")
                    println("runtime_load_equations hz=$hz step=$it rows=${rig.mechanism.rowEquations().map { it.toList() }}")
                    val evidence=rig.mechanism.solveEvidence()
                    val contactEndWork=evidence.participants.mapIndexed { index, body ->
                        val state=cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows.bodyState(body)
                        (0..5).sumOf { axis -> evidence.contactImpulses[index*6+axis]*state[7+axis] }
                    }.sum()
                    println("runtime_load_contact_end_work hz=$hz step=$it work=$contactEndWork")
                    println("runtime_load_contact_state hz=$hz step=$it state=${rig.mechanism.contactSolveState().contentToString()}")
                }
                peak = maxOf(peak, energy); stepGain = maxOf(stepGain, energy - energyBefore)
                val audit = rig.mechanism.audit(); work = maxOf(work, audit.workErrorJ)
                linearImpulse = maxOf(linearImpulse, audit.linearImpulseErrorNs)
                angularImpulse = maxOf(angularImpulse, audit.angularImpulseErrorNms)
                independent = maxOf(independent, abs((pulseWheel.getPhysicsLocation(null).y - before) - (adjacent.getPhysicsLocation(null).y - adjacentBefore)))
                for (m in rig.space.listManifoldIds()) {
                    val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(m))
                    val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(m))
                    for (p in PersistentManifolds.listPointIds(m)) {
                        val impulse = ManifoldPoints.getAppliedImpulse(p)
                        penetration = maxOf(penetration, -ManifoldPoints.getDistance1(p))
                        val wheel = (a as? PhysicsRigidBody)?.takeIf { it in wheelImpulses } ?: (b as? PhysicsRigidBody)?.takeIf { it in wheelImpulses }
                        if (wheel != null) {
                            val normal = Vector3f(); ManifoldPoints.getNormalWorldOnB(p, normal)
                            wheelImpulses[wheel] = wheelImpulses.getValue(wheel) + impulse * (if (wheel === a) normal.y else -normal.y).coerceAtLeast(0f)
                        }
                        if (a?.collisionGroup?.and(TrackedTerrainCollision.TERRAIN_MESH) != 0 || b?.collisionGroup?.and(TrackedTerrainCollision.TERRAIN_MESH) != 0) support += impulse
                    }
                }
                for (view in rig.views.values) {
                    gap = maxOf(gap, view.worstGapM()); tangent = maxOf(tangent, view.tangentErrorsM().values.max())
                    assertTrue(view.renderSegments(rig.hull).all { it.finite() })
                }
            }
            println("runtime_mechanism hz=$hz settleSeconds=1.0 observationSeconds=0.4 bent=$bent penetration=$penetration gap=$gap tangent=$tangent support=$support wheelImpulses=${wheelImpulses.values} independent=$independent globalGain=${peak-baseline} stepGain=$stepGain workJ=$work independentWorkJ=$independentWork linearImpulseNs=$linearImpulse angularImpulseNms=$angularImpulse")
            assertTrue(penetration < .005f && gap < .02 && tangent < .005)
            assertTrue(support > 55000 * 9.81 * observationSteps * dt * .5)
            assertTrue(wheelImpulses.size == 12 && wheelImpulses.values.all { it > 0 }, "real road-wheel/belt contacts carry each station")
            assertTrue(wheelImpulses.values.sum() < rig.spec.massKg * 9.81 * observationSteps * dt * 1.5, "wheel contacts cannot amplify static load")
            assertTrue(independent > 1e-6f)
            assertTrue(peak - baseline <= 1 && stepGain <= 1, "original +1 J transient and global gates")
            assertTrue(work < .001 && linearImpulse < .001 && angularImpulse < .001, "original impulse/work reconciliation gates, separate units")
            assertTrue(independentWork < .001, "independent material midpoint work")
            for (view in rig.views.values) for (fold in view.observeFolds()) {
                if (bent) {
                    assertTrue(fold.supported, "final real corner must remain supported skew=$ridgeSkew fold=$fold")
                    assertTrue(minOf(fold.firstLengthM, fold.secondLengthM) > .01, "two live lengths skew=$ridgeSkew fold=$fold")
                }
                else assertEquals(0.0, minOf(fold.firstLengthM, fold.secondLengthM), 0.0)
            }
            for (body in rig.plates.values.flatten()) assertEquals(1, (body.collisionShape as CompoundCollisionShape).countChildren())
        }
    }

    companion object {
        private const val DT = 1f / 240
        private fun Vec3.bullet() = Vector3f(x.toFloat(), y.toFloat(), z.toFloat())
    }
}
