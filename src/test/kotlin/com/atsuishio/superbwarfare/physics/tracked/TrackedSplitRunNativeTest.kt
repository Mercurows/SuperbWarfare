package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.track.TrackRunAssembly
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.SolverMode
import com.jme3.bullet.StepFlag
import com.jme3.bullet.collision.ContactPointFlag
import com.jme3.bullet.collision.ManifoldPoints
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.PersistentManifolds
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** Actual production split geometry and adapters on a native triangle floor.
 * Minecraft terrain installation and the full hull are covered separately by GameTest. */
class TrackedSplitRunNativeTest {
    init { NativePhysicsLoader.load() }

    @Test fun forward() = verify(.4f, 0f)
    @Test fun reverse() = verify(-.4f, 0f)
    @Test fun rightSteer() = verify(.4f, 1f)
    @Test fun leftSteer() = verify(.4f, -1f)
    @Test fun rightPivot() = verify(0f, 1f)
    @Test fun leftPivot() = verify(0f, -1f)

    private fun verify(throttle: Float, steer: Float) {
        Rig().use { r ->
            r.step(20.0)
            val start = r.hull.getPhysicsLocation(null)
            r.step(5.0, throttle, steer)
            val delta = r.hull.getPhysicsLocation(null).subtract(start)
            val evidence = "split throttle=$throttle steer=$steer delta=$delta yaw=${r.turned} contacts=${r.contacts.contentToString()}"
            println(evidence)
            assertEquals(24, r.links.size)
            assertTrue(delta.x.isFinite() && delta.y.isFinite() && delta.z.isFinite(), evidence)
            assertTrue(r.contacts.all { it > 0 }, evidence)
            assertTrue(r.hull.getPhysicsLocation(null).y > 1.0f, evidence)
            if (steer == 0f) assertTrue(abs(r.turned) < .1, evidence)
            else assertTrue(r.turned * steer < -.1, evidence)
            if (throttle != 0f) assertTrue(delta.z * throttle > .25, evidence)
        }
    }

    @Test fun brakingReducesSpeedAndCoastClearsBothRows() {
        for (brake in listOf(false, true)) Rig().use { r ->
            r.step(20.0)
            r.step(3.0, .4f)
            val before = r.hull.getLinearVelocity(null).z
            r.step(1.0, brake = brake)
            val after = r.hull.getLinearVelocity(null).z
            println("split stop brake=$brake before=$before after=$after cleared=${r.cleared}")
            assertTrue(before > .6f)
            assertTrue(abs(after) < before - .02f)
            if (!brake) assertTrue(r.cleared > 0)
        }
    }

    @Test fun productionSpeedBrakeAndReversalKeepEveryPhysicalJointClosed() {
        Rig().use { r ->
            r.step(5.0)
            var gap = 0.0
            var worst = ""
            var peakSpeed = 0.0
            var lateral = 0.0
            fun sample(seconds: Double, throttle: Float, brake: Boolean = false) {
                repeat(kotlin.math.ceil(seconds / r.dt).toInt()) {
                    r.step(r.dt.toDouble(), throttle, brake = brake)
                    peakSpeed = maxOf(peakSpeed, r.hull.getLinearVelocity(null).z.toDouble())
                    for ((s, belt) in r.continuous) {
                        lateral = maxOf(lateral, belt.lateralM(r.hull))
                        if (belt.worstGapM() > gap) {
                            gap = belt.worstGapM(); worst = "$s throttle=$throttle brake=$brake gaps=${belt.jointGapsM()} inclines=${belt.inclineDiagnostics()}"
                        }
                    }
                }
            }
            sample(6.0, 1f)
            sample(2.0, 1f, brake = true)
            val stopped = r.hull.getLinearVelocity(null).z
            sample(5.0, -1f)
            val reverse = r.hull.getLinearVelocity(null).z
            println("continuous speed=$peakSpeed stopped=$stopped reverse=$reverse lateral=$lateral gap=$gap $worst")
            assertTrue(peakSpeed > 8.0)
            assertTrue(abs(stopped) < 1.0 && reverse < -.5)
            assertTrue(gap < .02, "20 mm physical closure: $gap $worst")
            assertTrue(lateral < .03, "30 mm physical lateral displacement: $lateral")
        }
    }

    @Test fun wheelImpulseUsesIndependentTravelWithFixedEndWheels() {
        Rig(fixedHull = true).use { r ->
            r.step(2.0)
            val side = r.spec.side(TrackedSide.LEFT)
            val supports = side.wheels.filter { it.isSuspended }
            println("anchored initial wheelTravel=${supports.map { r.travel(TrackedSide.LEFT, it.index) }} tangents=${r.continuous.getValue(TrackedSide.LEFT).tangentErrorsM()} gaps=${r.continuous.getValue(TrackedSide.LEFT).jointGapsM()}")
            for (station in supports.indices) {
                val initial = supports.map { r.travel(TrackedSide.LEFT, it.index) }
                val wheel = r.wheels.getValue(TrackedSide.LEFT to supports[station].index)
                wheel.applyCentralImpulse(Vector3f(0f, wheel.mass * 2f, 0f))
                wheel.activate(true)
                r.step(r.dt.toDouble())
                val change = supports.mapIndexed { i, w -> r.travel(TrackedSide.LEFT, w.index) - initial[i] }
                println("continuous suspension station=$station changes=$change")
                assertTrue(change[station] > 0.0, "wheel impulse station=$station changes=$change ${r.continuous.getValue(TrackedSide.LEFT).inclineDiagnostics()}")
                val neighbor = if (station == supports.lastIndex) station - 1 else station + 1
                assertTrue(change[station] > abs(change[neighbor]), "each wheel must retain independent travel")
                r.step(.5)
            }
            for (s in TrackedSide.entries) for (w in r.spec.side(s).wheels.filter { !it.isSuspended }) {
                val body = r.wheels.getValue(s to w.index)
                val expected = r.hull.getPhysicsLocation(null).add(w.bindCenter.x.toFloat(), w.bindCenter.y.toFloat(), w.bindCenter.z.toFloat())
                assertTrue(body.getPhysicsLocation(null).distance(expected) < .005f,
                    "fixed end wheel ${w.bone}: actual=${body.getPhysicsLocation(null)} expected=$expected")
            }
        }
    }

    @Test fun completeContinuousAssemblyFallsAtNormalGravity() {
        Rig(height = 20f).use { r ->
            val bodies = r.sideBodies.values.flatten() + r.wheels.values + r.hull
            val mass = bodies.sumOf { it.mass.toDouble() }
            assertEquals(r.spec.massKg, mass, .01)
            fun velocity() = bodies.sumOf { it.mass * it.getLinearVelocity(null).y.toDouble() } / mass
            val before = velocity()
            val seconds = .4
            r.step(seconds)
            val acceleration = (velocity() - before) / (kotlin.math.ceil(seconds / r.dt) * r.dt)
            println("continuous freefall acceleration=$acceleration")
            assertTrue(abs(acceleration + 9.81) < .5, "complete assembly gravity: $acceleration")
        }
    }

    @Test fun roadWheelsCarryTheHullThroughBeltContactWithoutPenetrating() {
        Rig().use { r ->
            r.step(5.0)
            val impulses = r.wheels.filterKeys { (s, index) -> r.spec.side(s).wheels.single { it.index == index }.isSuspended }
                .mapValues { 0.0 }.toMutableMap()
            var penetration = 0.0
            val window = 2.0
            repeat(kotlin.math.ceil(window / r.dt).toInt()) {
                r.step(r.dt.toDouble())
                for (manifold in r.listManifoldIds()) {
                    val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(manifold))
                    val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(manifold))
                    val wheel = r.wheels.entries.firstOrNull { (key, body) -> key in impulses &&
                        ((body === a && b in r.links) || (body === b && a in r.links)) } ?: continue
                    for (p in PersistentManifolds.listPointIds(manifold)) {
                        val normal = Vector3f()
                        ManifoldPoints.getNormalWorldOnB(p, normal)
                        // A receives +normal, B receives -normal: count upward support only.
                        val upward = if (wheel.value === a) normal.y else -normal.y
                        impulses[wheel.key] = impulses.getValue(wheel.key) +
                            ManifoldPoints.getAppliedImpulse(p).coerceAtLeast(0f) * upward.coerceAtLeast(0f)
                    }
                }
                for ((key, body) in r.wheels.filterKeys { it in impulses }) {
                    val side = r.spec.side(key.first)
                    val wheel = side.wheels.single { it.index == key.second }
                    val center = body.getPhysicsLocation(null)
                    // Independent geometry check also detects pairs suppressed before manifolds exist.
                    for (i in 1 until side.physicalRuns.single().links.lastIndex) {
                        val plate = r.sideBodies.getValue(key.first)[i]
                        val at = plate.getPhysicsRotation(null).inverse().toRotationMatrix()
                            .mult(center.subtract(plate.getPhysicsLocation(null)), Vector3f())
                        val shape = plate.collisionShape as com.jme3.bullet.collision.shapes.CompoundCollisionShape
                        for (child in shape.listChildren()) {
                            val local = child.copyRotationMatrix(null).invert(null).mult(
                                at.subtract(child.copyOffset(null)), Vector3f())
                            val v = TrackedPlateProfile.vertices(child.shape)
                            if (v.isEmpty()) continue
                            if (abs(local.x) > v.maxOf { abs(it.x) } + wheel.halfWidth) continue
                            penetration = maxOf(penetration, wheel.radius - TrackedPlateProfile.distance(
                                Vec3(local.x.toDouble(), local.y.toDouble(), local.z.toDouble()), v))
                        }
                    }
                }
            }
            println("continuous wheel-belt load impulses=$impulses penetration=$penetration hull=${r.hull.getPhysicsLocation(null)}")
            assertTrue(impulses.values.all { it > 0.0 }, "all twelve road wheels must have resolved upward belt contacts: $impulses")
            assertTrue(impulses.values.sum() > r.spec.sprungAssemblyMassKg * 9.81 * window * .5,
                "contact must carry chassis load, not just the wheel's own weight: $impulses")
            assertTrue(impulses.values.sum() < r.spec.massKg * 9.81 * window * 1.5,
                "wheel contacts must not amplify static load by wedging an incline: $impulses")
            assertTrue(penetration < .005, "wheel/belt geometric penetration must stay below 5 mm: $penetration")
        }
    }

    @Test fun liftingAWheelCarriesBothOuterPinsWhileTheMidpointRemainsPhysical() {
        Rig().use { r ->
            r.step(5.0)
            val side = r.spec.side(TrackedSide.LEFT)
            val foot = side.envelope!!.roadFeet[2]
            val body = r.wheels.getValue(TrackedSide.LEFT to foot.wheelIndex)
            val belt = r.continuous.getValue(TrackedSide.LEFT)
            val run = side.physicalRuns.single()
            val anchors = run.externals.filter { it.tangentWheel == foot.wheelIndex }
            assertEquals(2, anchors.size)
            fun pinY() = anchors.map { a -> belt.point(a.link, belt.capturedEnd(a.link)).y }.average()
            val wheelY = body.getPhysicsLocation(null).y
            val beltY = pinY()
            body.applyCentralImpulse(Vector3f(0f, body.mass * 4f, 0f))
            body.activate(true)
            var rise = 0.0
            var error = 0.0
            repeat(24) {
                r.step(r.dt.toDouble())
                val wheelRise = body.getPhysicsLocation(null).y - wheelY
                val beltRise = pinY() - beltY
                rise = maxOf(rise, wheelRise.toDouble())
                error = maxOf(error, abs(wheelRise - beltRise))
                assertTrue(belt.tangentErrorsM().values.all { it < .005 }, "5 mm wheel-bottom anchoring")
            }
            println("anchored wheel lift rise=$rise endpointError=$error")
            assertTrue(rise > .01, "wheel must respond to an upward impulse")
            assertTrue(error < .005, "both interval outer pins must move with the wheel bottom: $error")
        }
    }


    @Test fun inclinedBodiesStayWholeAndConnectedWhileSuspensionMoves() {
        Rig(fixedHull = true).use { r ->
            r.step(3.0)
            val s = TrackedSide.LEFT
            val run = r.spec.side(s).physicalRuns.single()
            val belt = r.continuous.getValue(s)
            val initial = run.links.indices.map { belt.length(it) }
            val bodyIds = r.links.keys.map { it.nativeId() }
            var gap = 0.0
            var frontChange = 0.0
            var rearChange = 0.0
            var tangent = 0.0
            var seamFace = 0.0
            val roads = r.spec.side(s).envelope!!.roadFeet
            for (road in listOf(roads.first(), roads.last())) {
                val link = run.externals.first {
                    it.plan.bodyB.kind == CompiledBodyKind.WHEEL && it.plan.bodyB.ordinal == road.wheelIndex
                }.link
                // A wheel motion carries its fixed outer tangency; the fold
                // and each half-length must respond in the same solver step.
                val body = r.wheels.getValue(s to road.wheelIndex)
                body.applyCentralImpulse(Vector3f(0f, body.mass * 4f, 0f))
                body.activate(true)
                repeat(120) {
                    r.step(r.dt.toDouble())
                    gap = maxOf(gap, belt.worstGapM())
                    assertTrue(belt.renderSegments(r.hull).all { span -> span.finite() },
                        "zero-span production snapshot must remain finite")
                    tangent = maxOf(tangent, belt.tangentErrorsM().values.max())
                    frontChange = maxOf(frontChange, abs(belt.length(0) - initial[0]))
                    rearChange = maxOf(rearChange, abs(belt.length(run.links.lastIndex) - initial[run.links.lastIndex]))
                    val top = belt.renderSegments(r.hull).single { it.id == "top" }
                    val rest = r.spec.side(s).envelope!!.top
                    assertEquals((rest.start.y + rest.end.y) / 2, top.y, 1e-9)
                    assertEquals((rest.start.z + rest.end.z) / 2, top.z, 1e-9)
                    assertEquals(rest.start.distanceTo(rest.end), top.length, 1e-9)
                    val shapes = r.sideBodies.getValue(s)
                    for (i in run.links.indices.filter { run.links[it].stretchDirection != 0 }) {
                        val compound = shapes[i].collisionShape as com.jme3.bullet.collision.shapes.CompoundCollisionShape
                        assertEquals(1, compound.countChildren(), "each half is one straight plate or its explicit empty state")
                        assertTrue(compound.listChildren().all { it.shape.getScale(null).z > 0f })
                    }
                    val segments = belt.renderSegments(r.hull)
                    // A zero span has no thickness face. Compare the actual
                    // neighbouring material faces, retaining raw pin checks below.
                    for ((a, b) in segments.take(12).filter { it.length > 0.0 }.zipWithNext()) {
                        fun face(span: TrackedBeltRenderSegment, end: Boolean, y: Double): org.joml.Vector3d {
                            val shear = if (end) span.endShear else span.startShear
                            return span.rotation().transform(org.joml.Vector3d(0.0, y,
                                (if (end) .5 else -.5) * span.length + y * shear)).add(span.x, span.y, span.z)
                        }
                        for (y in listOf(-r.spec.side(s).belt.halfThicknessM, r.spec.side(s).belt.halfThicknessM))
                            seamFace = maxOf(seamFace, face(a, true, y).distance(face(b, false, y)))
                    }
                    for ((a, b) in segments.zipWithNext() + listOf(segments.last() to segments.first())) {
                        assertTrue(a.point(a.length / 2).distance(b.point(-b.length / 2)) < .02,
                            "native-pose render endpoints must stay closed: ${a.id} -> ${b.id}")
                    }
                }
            }
            println("continuous suspension frontChange=$frontChange rearChange=$rearChange gap=$gap tangent=$tangent seamFace=$seamFace ${belt.inclineDiagnostics()}")
            assertTrue(frontChange > .001 && rearChange > .001, "both single-body inclines must respond to suspension")
            assertTrue(gap < .02, "all physical joins must stay within 20 mm: $gap")
            assertTrue(tangent < .005, "impact must preserve 5 mm tangent capture: $tangent")
            assertTrue(seamFace < .02, "plate thickness edges must remain joined under impact: $seamFace")
            assertEquals(bodyIds, r.links.keys.map { it.nativeId() }, "extension must not replace the bodies")
            assertEquals(12, run.links.count { it.stretchDirection != 0 })
            assertEquals(12, run.links.size)
        }
    }

    @Test fun aLocalTerrainRiseChangesBottomLengthsWithoutMidpointBuckling() {
        Rig(raisedTerrain = true).use { r ->
            r.step(5.0)
            val side = r.spec.side(TrackedSide.LEFT)
            val belt = r.continuous.getValue(TrackedSide.LEFT)
            val run = side.physicalRuns.single()
            val changed = (1 until run.links.lastIndex).map {
                abs(belt.length(it) - run.links[it].halfExtents.z * 2)
            }
            val feet = side.envelope!!.roadFeet.map { foot ->
                val anchor = run.externals.first { it.tangentWheel == foot.wheelIndex }
                belt.point(anchor.link, belt.capturedEnd(anchor.link)).y.toDouble()
            }
            println("continuous terrain bottomChanges=$changed heights=$feet gap=${belt.worstGapM()} tangents=${belt.tangentErrorsM()}")
            assertTrue(changed.max() > .005, "terrain contact must change a bottom collider's length: $changed")
            assertTrue(feet.max() - feet.min() > .05, "the bottom must follow the local terrain rise: $feet")
            assertTrue(belt.worstGapM() < .02, "terrain deformation must keep actual collider endpoints closed")
            assertEquals((side.envelope.roadFeet.size - 1) * 2, run.links.size - 2,
                "each wheel interval retains two extensible bodies and its midpoint")
            assertTrue(belt.tangentErrorsM().values.all { it < .005 }, "terrain must preserve 5 mm wheel-bottom anchoring")
        }
    }

    @Test fun aShortContactTractionPulseDoesNotLiftUnsupportedIntervalFolds() {
        Rig(fixedHull = true, height = 1.04f).use { r ->
            r.step(5.0)
            val initialWheelTravel = r.wheels.filterKeys { (s, i) -> r.spec.side(s).wheels.single { it.index == i }.isSuspended }
                .mapValues { (key, _) -> r.travel(key.first, key.second) }
            var inward = 0.0
            var gap = 0.0
            repeat(60) {
                // A quarter-second local force-path regression, not an entity driving scenario.
                r.step(r.dt.toDouble(), .2f)
                for ((s, belt) in r.continuous) {
                    val run = r.spec.side(s).physicalRuns.single()
                    val inverse = r.hull.getPhysicsRotation(null).inverse().toRotationMatrix()
                    for (i in 1..9 step 2) {
                        val a = belt.point(i, belt.localStart(i))
                        val b = belt.point(i + 1, belt.localEnd(i + 1))
                        val fold = belt.point(i, belt.localEnd(i))
                        val delta = b.subtract(a)
                        val u = fold.subtract(a).dot(delta) / delta.lengthSquared()
                        val at = a.add(delta.mult(u))
                        inward = maxOf(inward, inverse.mult(fold.subtract(at), Vector3f()).y.toDouble())
                        assertEquals(1, (r.sideBodies.getValue(s)[i].collisionShape as com.jme3.bullet.collision.shapes.CompoundCollisionShape).countChildren())
                    }
                    gap = maxOf(gap, belt.worstGapM())
                    assertEquals(12, belt.renderSegments(r.hull).count { it.id.startsWith("span_") })
                    assertEquals(12, run.links.size)
                }
            }
            val compression = initialWheelTravel.maxOf { (key, value) -> r.travel(key.first, key.second) - value }
            println("short traction inwardFold=$inward compression=$compression gap=$gap")
            assertTrue(inward < .005, "a flat contact cannot lift a fold above its overall straight chord: $inward")
            assertTrue(gap < .02, "traction must keep physical joins closed: $gap")
            assertTrue(compression < .01, "a short traction pulse must not jack the suspension: $compression")
        }
    }

    @Test fun anOffCentreTerrainCornerProducesTwoUnequalPhysicalLengths() {
        // Start above the wedge: spawning inside it selects the underside
        // contact and cannot test an ordinary terrain-corner response.
        Rig(cornerTerrain = true).use { r ->
            val s = TrackedSide.LEFT
            val belt = r.continuous.getValue(s)
            val first = 5
            var landingGap = 0.0
            var cornerSamples = 0
            var unequalCornerSamples = 0
            repeat(300) {
                r.step(r.dt.toDouble())
                landingGap = maxOf(landingGap, belt.worstGapM())
                val fold = belt.point(first, belt.localEnd(first))
                if (fold.y in .11f.. .20f && abs(fold.z - r.cornerZ!!) < .02f) {
                    cornerSamples++
                    if (abs(belt.length(first) - belt.length(first + 1)) > .02) unequalCornerSamples++
                }
            }
            assertTrue(cornerSamples >= 4, "landing fold must reach the actual terrain apex, samples=$cornerSamples")
            assertTrue(unequalCornerSamples >= 4, "off-centre supported corner must allow unequal halves, samples=$unequalCornerSamples")
            assertTrue(landingGap < .02, "impact must preserve 20 mm closure: $landingGap")
            r.step(3.75)
            val a = belt.point(first, belt.localStart(first))
            val b = belt.point(first + 1, belt.localEnd(first + 1))
            val z = r.cornerZ!!
            val left = belt.length(first); val right = belt.length(first + 1)
            val fold = belt.point(first, belt.localEnd(first))
            println("off-centre corner lengths=$left/$right fold=$fold cornerZ=$z landingSamples=$cornerSamples landingGap=$landingGap gap=${belt.worstGapM()} tangents=${belt.tangentErrorsM()}")
            assertTrue(abs(left - right) > .02, "corner response must not force equal halves")
            assertTrue(fold.y > .11, "physical fold must respond to the terrain corner")
            assertTrue(abs(fold.z - z) < .005f,
                "settled physical fold must remain within 5 mm of the actual world corner, not a drifting interval ratio: fold=$fold corner=$z")
            var heldCornerError = 0.0
            var heldGap = 0.0
            var foldStep = 0.0
            var previousFold = fold
            repeat(120) {
                r.step(r.dt.toDouble())
                val current = belt.point(first, belt.localEnd(first))
                heldCornerError = maxOf(heldCornerError, abs(current.z - z).toDouble())
                foldStep = maxOf(foldStep, current.distance(previousFold).toDouble())
                heldGap = maxOf(heldGap, belt.worstGapM())
                previousFold = current
            }
            println("corner hold error=$heldCornerError gap=$heldGap foldStep=$foldStep unequalLandingSamples=$unequalCornerSamples")
            assertTrue(heldCornerError < .005, "supported fold must stay at the terrain corner: $heldCornerError")
            assertTrue(foldStep < .005, "settled corner cannot twitch more than 5 mm in a substep: $foldStep")
            assertTrue(heldGap < .02, "corner hold preserves physical closure: $heldGap")
            assertTrue(belt.worstGapM() < .02, "off-centre corner preserves physical joins")
            assertTrue(belt.tangentErrorsM().values.all { it < .005 }, "off-centre corner preserves captured tangent junctions")
        }
    }

    @Test fun unsupportedFoldsRemainStraightUnderLoadAndContactTraction() {
        for (pulse in listOf(-.8f, .8f)) Rig().use { r ->
            r.step(5.0)
            var inward = 0.0
            var bend = 0.0
            var gap = 0.0
            repeat(60) {
                // Local contact/constraint check on the freely supported rig.
                // This is not an entity operation or high-speed driving test.
                r.step(r.dt.toDouble(), pulse)
                for ((s, belt) in r.continuous) {
                    val shapes = r.sideBodies.getValue(s)
                    for (i in 1..9 step 2) {
                        val a = belt.point(i, belt.localStart(i))
                        val b = belt.point(i + 1, belt.localEnd(i + 1))
                        val fold = belt.point(i, belt.localEnd(i))
                        val delta = b.subtract(a)
                        val axle = r.hull.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X, Vector3f())
                        val normal = delta.cross(axle, Vector3f()).normalize()
                        val up = r.hull.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
                        if (normal.dot(up) < 0f) normal.negateLocal()
                        inward = maxOf(inward, fold.subtract(a).dot(normal).toDouble())
                        val u = shapes[i].getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f())
                        val v = shapes[i + 1].getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f())
                        bend = maxOf(bend, kotlin.math.atan2(u.cross(v, Vector3f()).length(), u.dot(v)).toDouble())
                    }
                    gap = maxOf(gap, belt.worstGapM())
                }
            }
            println("unsupported load pulse=$pulse inward=$inward bend=$bend gap=$gap")
            assertTrue(inward < .005, "flat terrain cannot support an inward fold: $inward")
            assertTrue(bend < .01, "unobstructed halves must stay collinear: $bend")
            assertTrue(gap < .02, "free-hull contact pulse closure: $gap")
        }
    }

    @Test fun aSupportedCornerRemainsContinuousDuringShortContactPulses() {
        for (plateau in listOf(false, true)) for (pulse in listOf(-.2f, .2f))
            Rig(cornerTerrain = true, raisedTerrain = plateau).use { r ->
                r.step(5.0)
                val belt = r.continuous.getValue(TrackedSide.LEFT)
                var previous = belt.point(5, belt.localEnd(5))
                var gap = 0.0
                var tangent = 0.0
                var foldStep = 0.0
                val contactsBefore = r.cornerDriveContacts
                repeat(60) {
                    // Quarter-second native contact/constraint check; no entity operation.
                    r.step(r.dt.toDouble(), pulse)
                    val fold = belt.point(5, belt.localEnd(5))
                    foldStep = maxOf(foldStep, fold.distance(previous).toDouble())
                    previous = fold
                    gap = maxOf(gap, belt.worstGapM())
                    tangent = maxOf(tangent, belt.tangentErrorsM().values.max())
                }
                println("corner contact plateau=$plateau pulse=$pulse gap=$gap tangent=$tangent foldStep=$foldStep obstacleContacts=${r.cornerDriveContacts - contactsBefore}")
                assertTrue(r.cornerDriveContacts > contactsBefore, "pulse must actually reach obstacle contacts")
                assertTrue(gap < .02, "supported contact pulse preserves 20 mm closure: $gap")
                assertTrue(tangent < .005, "supported contact pulse preserves 5 mm tangent capture: $tangent")
                assertTrue(foldStep < .005, "supported fold cannot twitch over 5 mm/substep: $foldStep")
            }
    }

    @Test fun directionalFoldRetractionHasNoLaunchOrDegenerateCollider() {
        Rig().use { r ->
            r.step(5.0)
            val belt = r.continuous.getValue(TrackedSide.LEFT)
            val beforeY = r.hull.getPhysicsLocation(null).y
            var upSpeed = 0f
            var rise = 0f
            var gap = 0.0
            val masses = r.sideBodies.values.flatten().map { it.mass }
            val inertias = r.sideBodies.values.flatten().map { it.getInverseInertiaLocal(null) }
            // Change only the fold's placement request; contact drive stays in
            // coast. This isolates energy injected by shape/constraint updates.
            for (direction in listOf(1.0, -1.0)) {
                repeat(360) {
                    r.foldDirectionOverride = direction
                    r.step(r.dt.toDouble())
                    upSpeed = maxOf(upSpeed, r.hull.getLinearVelocity(null).y)
                    rise = maxOf(rise, r.hull.getPhysicsLocation(null).y - beforeY)
                    gap = maxOf(gap, belt.worstGapM())
                }
                for (i in 1..9 step 2) {
                    val a = belt.point(i, belt.localStart(i))
                    val b = belt.point(i + 1, belt.localEnd(i + 1))
                    val fold = belt.point(i, belt.localEnd(i))
                    val expected = if ((b.z - a.z) * direction > 0) b else a
                    assertTrue(fold.distance(expected) < .005f, "fold must retract to leading tangent: $fold expected=$expected")
                    assertEquals(0.0, minOf(belt.length(i), belt.length(i + 1)), 1e-9)
                }
            }
            println("directional retraction upSpeed=$upSpeed rise=$rise gap=$gap")
            assertTrue(upSpeed < .25f, "geometry relocation cannot launch the chassis: $upSpeed")
            assertTrue(rise < .02f, "geometry relocation cannot lift the chassis: $rise")
            assertTrue(gap < .02, "retraction must preserve physical endpoints: $gap")
            assertEquals(masses, r.sideBodies.values.flatten().map { it.mass })
            assertEquals(inertias, r.sideBodies.values.flatten().map { it.getInverseInertiaLocal(null) })
            for ((side, bodies) in r.sideBodies) {
                val installed = r.continuous.getValue(side)
                for (i in 1 until bodies.lastIndex) {
                    val inverse = bodies[i].getInverseInertiaLocal(null)
                    assertTrue(listOf(inverse.x, inverse.y, inverse.z).all { it.isFinite() && it > 0f })
                    val compound = bodies[i].collisionShape as com.jme3.bullet.collision.shapes.CompoundCollisionShape
                    assertEquals(1, compound.countChildren())
                    assertEquals(installed.length(i) == 0.0,
                        compound.listChildren().single().shape is com.jme3.bullet.collision.shapes.EmptyShape)
                }
            }
        }
    }

    @Test fun privateFoldPinsAreReleasedBeforeBodiesAndCloseIsRepeatable() {
        Rig().use { r ->
            val pins = r.jointList.filterIsInstance<com.jme3.bullet.joints.Point2PointJoint>()
            assertEquals(10, pins.size, "five real fold pins per side")
            r.continuous.values.forEach { it.close() }
            assertTrue(r.jointList.none { it in pins }, "private fold joints must leave the space before run teardown")
            // Libbulletjme destroy() detaches body references; native storage
            // is reclaimed by its NpoTracker after Java references disappear.
            // Holding pins here intentionally prevents that GC-only step.
            assertTrue(r.sideBodies.values.flatten().none { body -> body.listJoints().any { it in pins } },
                "private fold joints must detach from both native bodies")
            r.continuous.values.forEach { it.close() }
        }
    }

    @Test fun aFailedFoldConstructionDetachesItsPrivatePins() {
        Rig().use { r ->
            val side = TrackedSide.LEFT
            val count = r.jointList.size
            val ends = r.sideBodies.getValue(side).map { it.countJoints() }
            val erp = r.solverInfo.jointErp()
            assertThrows(IllegalStateException::class.java) {
                TrackedContinuousBelt(r.spec.side(side), r.sideBodies.getValue(side),
                    r.wheels.filterKeys { it.first == side }.mapKeys { it.key.second }, r.hull) { _, _, _, _, _, _ ->
                    error("injected terrain-query failure after private fold-pin creation")
                }
            }
            assertEquals(count, r.jointList.size, "failed construction must not leak private joints into the world")
            assertEquals(ends, r.sideBodies.getValue(side).map { it.countJoints() },
                "failed construction must detach every new private pin from both bodies")
            assertEquals(erp, r.solverInfo.jointErp(), "failed construction cannot release the original belt's solver lease")
        }
    }

    @Test fun acquiringAnAlreadyLoadedCornerDoesNotLaunchTheChassis() {
        Rig(cornerTerrain = true).use { r ->
            // Same installed collision wedge throughout. Only the corner query
            // changes from unavailable to available after actual contact settles.
            r.suppressTerrainCorners = true
            r.step(5.0)
            val beforeY = r.hull.getPhysicsLocation(null).y
            val all = r.sideBodies.values.flatten() + r.wheels.values + r.hull
            val beforeEnergy = all.sumOf { it.kineticEnergy() }
            val beforeMechanical = r.mechanicalEnergy()
            r.suppressTerrainCorners = false
            var upSpeed = 0f
            var rise = 0f
            var maxEnergy = beforeEnergy
            var maxMechanical = beforeMechanical
            var gap = 0.0
            repeat(360) {
                r.step(r.dt.toDouble())
                upSpeed = maxOf(upSpeed, r.hull.getLinearVelocity(null).y)
                rise = maxOf(rise, r.hull.getPhysicsLocation(null).y - beforeY)
                maxEnergy = maxOf(maxEnergy, all.sumOf { it.kineticEnergy() })
                maxMechanical = maxOf(maxMechanical, r.mechanicalEnergy())
                gap = maxOf(gap, r.continuous.values.maxOf { it.worstGapM() })
            }
            println("loaded corner acquisition upSpeed=$upSpeed rise=$rise KE=$beforeEnergy/$maxEnergy mechanical=$beforeMechanical/$maxMechanical gap=$gap")
            assertTrue(upSpeed < .25f, "loaded corner correction cannot launch the chassis: $upSpeed")
            assertTrue(rise < .02f, "loaded corner correction cannot jack the hull: $rise")
            // Gravity and compressed suspension may release kinetic energy.
            // Bound additional total energy by one millimetre of vehicle lift.
            assertTrue(maxMechanical - beforeMechanical < r.spec.massKg * 9.81 * .001,
                "fold correction cannot add mechanical energy: $beforeMechanical/$maxMechanical")
            assertTrue(gap < .02, "loaded corner correction preserves endpoint closure: $gap")
        }
    }

    @Test fun releasingARealCornerRetractsWithoutAddingMechanicalEnergy() {
        Rig(cornerTerrain = true).use { r ->
            r.step(5.0)
            val beforeY = r.hull.getPhysicsLocation(null).y
            val beforeEnergy = r.mechanicalEnergy()
            // Remove the actual obstacle as well as its query representation.
            // The floor remains and receives the full mechanism's load.
            val obstacle = r.rigidBodyList.single { it.isStatic && it !== r.ground }
            r.removeCollisionObject(obstacle)
            r.suppressTerrainCorners = true
            var upSpeed = 0f
            var rise = 0f
            var energy = beforeEnergy
            var gap = 0.0
            repeat(360) {
                r.step(r.dt.toDouble())
                upSpeed = maxOf(upSpeed, r.hull.getLinearVelocity(null).y)
                rise = maxOf(rise, r.hull.getPhysicsLocation(null).y - beforeY)
                energy = maxOf(energy, r.mechanicalEnergy())
                gap = maxOf(gap, r.continuous.values.maxOf { it.worstGapM() })
            }
            println("corner release upSpeed=$upSpeed rise=$rise mechanical=$beforeEnergy/$energy gap=$gap")
            assertTrue(upSpeed < .25f && rise < .02f, "corner release cannot launch or jack the chassis")
            assertTrue(energy - beforeEnergy < r.spec.massKg * 9.81 * .001,
                "straightening cannot add mechanical energy: $beforeEnergy/$energy")
            assertTrue(gap < .02, "corner release must retain closure: $gap")
            for (belt in r.continuous.values) for (i in 1..9 step 2)
                assertEquals(0.0, minOf(belt.length(i), belt.length(i + 1)), 1e-9,
                    "after real support is removed one half must retract completely")
        }
    }

    private class Rig(private val fixedHull: Boolean = false, height: Float = 3f,
                       raisedTerrain: Boolean = false, cornerTerrain: Boolean = false) : PhysicsSpace(BroadphaseType.DBVT), AutoCloseable {
        val spec = TrackedClosedBeltTest.compile()
        val dt = 1f / 60f / spec.solverSubsteps
        val host = object : PhysicsHost {
            override val physicsLevel: cn.solarmoon.spark_core.physics.level.PhysicsLevel get() = error("native fixture")
            override val allPhysicsBodies = java.util.concurrent.ConcurrentHashMap<String, PhysicsCollisionObject>()
        }
        val hull: PhysicsRigidBody
        val ground: PhysicsRigidBody
        val cornerZ: Float?
        val wheels = linkedMapOf<Pair<TrackedSide, Int>, PhysicsRigidBody>()
        val links = linkedMapOf<PhysicsCollisionObject, TrackedSide>()
        val mounts = linkedMapOf<Pair<TrackedSide, Int>, New6Dof>()
        val continuous = linkedMapOf<TrackedSide, TrackedContinuousBelt>()
        val sideBodies = linkedMapOf<TrackedSide, List<PhysicsRigidBody>>()
        val controller = TrackedDriveController.Controller()
        var demand = TrackedDriveController.Demand.COAST
        val contacts = longArrayOf(0, 0)
        var cleared = 0L
        var turned = 0.0
        var cornerDriveContacts = 0L
        var foldDirectionOverride: Double? = null
        var suppressTerrainCorners = false
        private var feedback = TrackedSide.entries.associateWith { TrackedContactKernel.Feedback() }
        private val contactWindows = TrackedSide.entries.associateWith { TrackedContactKernel.Accumulator() }
        private var substeps = 0L
        private var stamp: cn.solarmoon.spark_core.physics.level.SubstepStamp? = null
        private val substepKernel = TrackedSubstepKernel()
        private var driveCommand = TrackedVehicleRuntime.DriveCommand.COAST
        private val substepOperations = object : TrackedSubstepKernel.Operations {
            override fun beginContactWindow() {
                contactWindows.values.forEach { it.begin(dt.toDouble(), stamp) }
            }
            override fun suspension() {
                for (s in TrackedSide.entries) for (m in spec.side(s).mounts) {
                    val row = m.springRow ?: continue
                    val body = wheels.getValue(s to m.wheelIndex)
                    val sample = TrackedSuspensionSprings.sample(hull, body, m.joint!!.frameInA)
                    TrackedSuspensionSprings.update(mounts.getValue(s to m.wheelIndex), row, sample.travelM, sample.velocityMps)
                }
            }
            override fun drive() {
                val speeds = TrackedContactKernel.travelSpeed(hull, spec.side(TrackedSide.LEFT)) to
                    TrackedContactKernel.travelSpeed(hull, spec.side(TrackedSide.RIGHT))
                demand = TrackedContactKernel.resolve(controller, driveCommand, spec.drivetrain, dt.toDouble(), speeds)
                if (demand.state != TrackedDriveController.DriveState.COAST) {
                    (listOf(hull) + wheels.values + links.keys).forEach { if (!it.isActive) it.activate(true) }
                }
            }
            override fun geometry() {
                continuous.forEach { (s, belt) -> belt.update(stepSeconds = dt,
                    requestedSpeed = foldDirectionOverride ?: if (s == TrackedSide.LEFT) demand.leftTargetSpeedMps else demand.rightTargetSpeedMps) }
            }
        }

        init {
            setGravity(Vector3f(0f, -9.81f, 0f))
            solverInfo.setNumIterations(spec.solverIterations)
            solverInfo.setMode(SolverMode.SIMD or SolverMode.WarmStart or SolverMode.CacheFriendly or
                SolverMode.CacheDirection or SolverMode.ArticulatedWarmStart or SolverMode.Interleave or SolverMode.Use2Directions)
            ground = PhysicsRigidBody(MeshCollisionShape(true, IndexedMesh(arrayOf(
                Vector3f(-100f, 0f, -100f), Vector3f(-100f, 0f, 100f),
                Vector3f(100f, 0f, 100f), Vector3f(100f, 0f, -100f)),
                intArrayOf(0, 1, 2, 0, 2, 3))).apply { margin = .02f }, 0f)
            ground.setPhysicsLocation(Vector3f(0f, -.02f, 0f))
            ground.owner = host
            TrackedEnvelopeCollision.terrain(false).applyTo(ground)
            addCollisionObject(ground)
            cornerZ = if (cornerTerrain) {
                val side = spec.side(TrackedSide.LEFT)
                val run = side.physicalRuns.single()
                val a = run.links[5].let { it.center.add(it.rotation.toQuaternion().transform(
                    org.joml.Vector3d(it.startPin.x, it.startPin.y, it.startPin.z)).let { v -> Vec3(v.x, v.y, v.z) }) }
                val b = run.links[6].let { it.center.add(it.rotation.toQuaternion().transform(
                    org.joml.Vector3d(it.endPin.x, it.endPin.y, it.endPin.z)).let { v -> Vec3(v.x, v.y, v.z) }) }
                val z = (a.z + (b.z - a.z) * .3).toFloat()
                val x = side.belt.centerPlaneX.toFloat()
                // Closed convex terrain wedge, present before the mechanism falls onto it.
                val plateau = if (raisedTerrain) .16f else 0f
                val shape = com.jme3.bullet.collision.shapes.HullCollisionShape(listOf(
                    Vector3f(x - .45f, 0f, z - .13f), Vector3f(x + .45f, 0f, z - .13f),
                    Vector3f(x - .45f, .13f, z), Vector3f(x + .45f, .13f, z),
                    Vector3f(x - .45f, .13f, z + plateau), Vector3f(x + .45f, .13f, z + plateau),
                    Vector3f(x - .45f, 0f, z + plateau + .13f), Vector3f(x + .45f, 0f, z + plateau + .13f))).apply { margin = .001f }
                val corner = PhysicsRigidBody(shape, 0f)
                corner.owner = host
                TrackedEnvelopeCollision.terrain(false).applyTo(corner)
                addCollisionObject(corner)
                z
            } else null
            if (raisedTerrain && !cornerTerrain) {
                val side = spec.side(TrackedSide.LEFT)
                val foot = side.envelope!!.roadFeet[2].foot
                val block = PhysicsRigidBody(BoxCollisionShape(Vector3f(.5f, .075f, .45f)).apply { margin = .001f }, 0f)
                block.owner = host
                TrackedEnvelopeCollision.terrain(false).applyTo(block)
                block.setPhysicsLocation(Vector3f(side.belt.centerPlaneX.toFloat(), .075f, foot.z.toFloat()))
                addCollisionObject(block)
            }
            val terrainVertices = arrayListOf<Vector3f>()
            val terrainIndices = arrayListOf<Int>()
            for (terrain in pcoList.filter { it.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0 }) {
                val shape = terrain.collisionShape
                val meshes = if (shape is MeshCollisionShape) (0 until shape.countSubmeshes()).map { shape.getSubmesh(it) }
                    else listOf(IndexedMesh(shape, 0))
                for (mesh in meshes) {
                    val triangle = com.jme3.math.Triangle()
                    for (i in 0 until mesh.countTriangles()) {
                        mesh.copyTriangle(i, triangle)
                        for (j in 0..2) {
                            terrainIndices += terrainVertices.size
                            terrainVertices += terrain.getPhysicsRotation(null).toRotationMatrix()
                                .mult(triangle.get(j).mult(shape.getScale(null)), Vector3f()).addLocal(terrain.getPhysicsLocation(null))
                        }
                    }
                }
            }
            val surface = TrackedTerrainSurface(terrainVertices, terrainIndices.toIntArray())
            val origin = Vector3f(0f, height, 0f)
            hull = PhysicsRigidBody(BoxCollisionShape(.9f, .4f, 1.6f), spec.sprungAssemblyMassKg.toFloat())
            hull.owner = host
            hull.collisionGroup = CollisionGroups.CHASSIS
            hull.setCollideWithGroups(CollisionGroups.NONE)
            hull.setPhysicsLocation(origin)
            hull.setSleepingThresholds(.05f, .05f)
            hull.isKinematic = fixedHull
            addCollisionObject(hull)
            for (s in TrackedSide.entries) {
                val side = spec.side(s)
                for (w in side.wheels) {
                    val shape = TrackedDynamicBelt.wheelShape(side, w)
                    require(shape is CylinderCollisionShape) { "split wheels cannot carry legacy belt wraps" }
                    val body = PhysicsRigidBody(shape, w.massKg.toFloat())
                    body.owner = host
                    TrackedEnvelopeCollision.continuousWheel(w.role).applyTo(body)
                    body.friction = TrackedEnvelopeCollision.CONTINUOUS_WHEEL_FRICTION
                    body.setInverseInertiaLocal(TrackedDynamicBelt.wheelInverseInertia(w))
                    body.setDamping(.05f, .1f)
                    body.setSleepingThresholds(.02f, .02f)
                    val at = side.envelope!!.wheelCenters.getValue(w.index)
                    body.setPhysicsLocation(origin.add(at.x.toFloat(), at.y.toFloat(), at.z.toFloat()))
                    wheels[s to w.index] = body
                    addCollisionObject(body)
                }
                for (m in side.mounts) {
                    val joint = TrackedJointFactory.create(m.joint!!, hull, wheels.getValue(s to m.wheelIndex))
                    m.springRow?.let { TrackedSuspensionSprings.configure(joint, it) }
                    mounts[s to m.wheelIndex] = joint
                    addJoint(joint)
                }
                val core = TrackedRunSpecs.compilePhysicalRuns(side, spec.vehicleId, spec.drivetrain.friction)
                side.physicalRuns.forEachIndexed { i, run ->
                    val bodies = TrackRunAssembly.createBodies(core[i], host)
                    sideBodies[s] = bodies
                    bodies.forEach { b ->
                        b.setPhysicsLocation(b.getPhysicsLocation(null).add(origin))
                        b.setInverseInertiaLocal(b.getInverseInertiaLocal(null).mult((1.0 / run.inertiaScale).toFloat()))
                        links[b] = s
                        addCollisionObject(b)
                    }
                    TrackRunAssembly.createJoints(core[i], bodies).forEach { addJoint(it) }
                    continuous[s] = TrackedContinuousBelt(side, bodies,
                        wheels.filterKeys { it.first == s }.mapKeys { it.key.second }, hull) { a, b, normal, axle, width, thickness ->
                        if (suppressTerrainCorners) emptyList() else surface.corners(a, b, normal, axle, width, thickness)
                    }
                    for (e in run.externals) {
                        fun resolve(ref: CompiledBodyRef): PhysicsRigidBody = when (ref.kind) {
                            CompiledBodyKind.WHEEL -> wheels.getValue(s to ref.ordinal)
                            CompiledBodyKind.RUN -> bodies[e.link]
                            CompiledBodyKind.CHASSIS -> hull
                        }
                        val joint = TrackedJointFactory.create(e.plan, resolve(e.plan.bodyA), resolve(e.plan.bodyB))
                        addJoint(joint)
                        if (e.tangentWheel != null) continuous.getValue(s).attachTangentJoint(e.link, joint)
                        if (e.tangentCaptureWheel != null) continuous.getValue(s).attachCaptureJoint(e.link, joint)
                    }
                }
            }
        }

        override fun needsCollision(a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
            if (a.isStatic && b.isStatic) return false
            if ((a.collisionGroup and b.collideWithGroups) == 0 && (b.collisionGroup and a.collideWithGroups) == 0) return false
            return a.owner == null || a.owner !== b.owner ||
                (a.collideWithOwnerGroups and b.collisionGroup) != 0 || (b.collideWithOwnerGroups and a.collisionGroup) != 0
        }

        fun travel(s: TrackedSide, index: Int): Double {
            val m = spec.side(s).mount(index)
            return TrackedSuspensionSprings.sample(hull, wheels.getValue(s to index), m.joint!!.frameInA).travelM.toDouble()
        }

        fun mechanicalEnergy(): Double {
            var total = (sideBodies.values.flatten() + wheels.values + hull).sumOf {
                it.kineticEnergy() + it.mass * 9.81 * it.getPhysicsLocation(null).y
            }
            for (s in TrackedSide.entries) for (mount in spec.side(s).mounts) {
                val row = mount.springRow ?: continue
                val travel = travel(s, mount.wheelIndex)
                // Integrate the actual capped spring curve, including bumpstop.
                val dx = travel / 128
                total += (0 until 128).sumOf { sample ->
                    TrackedSuspensionSprings.fullForce(row, ((sample + .5) * dx).toFloat(), 0f) * dx
                }
            }
            for (belt in continuous.values) total += belt.axialSpringEnergy()
            return total
        }

        fun step(seconds: Double, throttle: Float = 0f, steer: Float = 0f, brake: Boolean = false) {
            var previous = yaw()
            repeat(kotlin.math.ceil(seconds / dt).toInt()) {
                val n = spec.solverSubsteps
                stamp = cn.solarmoon.spark_core.physics.level.SubstepStamp(0, substeps / n + 1,
                    (substeps % n).toInt(), n, substeps + 1, dt.toDouble(), substeps * dt.toDouble())
                substeps++
                driveCommand = TrackedVehicleRuntime.DriveCommand(throttle, steer, brake, throttle != 0f || steer != 0f || brake)
                check(substepKernel.prepare(stamp!!, substepOperations))
                update(dt, 0, StepFlag.contactConceived or StepFlag.contactProcessed)
                readFeedback()
                continuous.values.forEach { it.update(solveFoldSupport = false) }
                val now = yaw()
                var delta = now - previous
                while (delta > Math.PI) delta -= 2 * Math.PI
                while (delta < -Math.PI) delta += 2 * Math.PI
                if (throttle != 0f || steer != 0f || brake) turned += delta
                previous = now
            }
        }

        private fun yaw(): Double {
            val q = hull.getPhysicsRotation(null)
            return kotlin.math.atan2(2.0 * (q.w * q.y + q.z * q.x), 1.0 - 2.0 * (q.y * q.y + q.x * q.x))
        }

        override fun onContactConceived(p: Long, m: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject): Boolean {
            contact(p, a, b); return true
        }
        override fun onContactProcessed(a: PhysicsCollisionObject, b: PhysicsCollisionObject, p: Long) = contact(p, a, b)
        private fun contact(p: Long, a: PhysicsCollisionObject, b: PhysicsCollisionObject) {
            val belt = if (a in links && b.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) a
                else if (b in links && a.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) b else return
            val s = links.getValue(belt)
            contacts[s.ordinal]++
            val result = TrackedContactKernel.apply(p, belt as PhysicsRigidBody, belt === a, hull, spec.side(s),
                spec.drivetrain, spec.massKg, demand, feedback.getValue(s))
            contactWindows.getValue(s).command(result.tangentSpeedMps, result.targetSpeedMps)
            if (demand.state == TrackedDriveController.DriveState.COAST) cleared++
            if (result.driven && a !== ground && b !== ground) cornerDriveContacts++
        }

        private fun readFeedback() {
            val forward = TrackedVehicleFrame.worldForward(hull.getPhysicsRotation(null).toRotationMatrix())
            val forwardVec = Vec3(forward.x.toDouble(), forward.y.toDouble(), forward.z.toDouble())
            for (manifold in listManifoldIds()) {
                val a = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyAId(manifold)) ?: continue
                val b = PhysicsCollisionObject.findInstance(PersistentManifolds.getBodyBId(manifold)) ?: continue
                val belt = if (a in links && b.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) a
                    else if (b in links && a.collisionGroup and TrackedTerrainCollision.TERRAIN_MESH != 0) b else continue
                val side = links.getValue(belt)
                val sign = if (belt === a) 1f else -1f
                for (p in PersistentManifolds.listPointIds(manifold)) {
                    val n = Vector3f().also { ManifoldPoints.getNormalWorldOnB(p, it) }.multLocal(sign)
                    val j = ManifoldPoints.getAppliedImpulse(p)
                    val impulse = n.mult(j)
                    val lateral = Vector3f()
                    ManifoldPoints.getLateralFrictionDir1(p, lateral)
                    impulse.addLocal(lateral.mult(sign * ManifoldPoints.getAppliedImpulseLateral1(p)))
                    ManifoldPoints.getLateralFrictionDir2(p, lateral)
                    impulse.addLocal(lateral.mult(sign * ManifoldPoints.getAppliedImpulseLateral2(p)))
                    contactWindows.getValue(side).resolved(j.toDouble(), Vec3(n.x.toDouble(), n.y.toDouble(), n.z.toDouble()),
                        Vec3(impulse.x.toDouble(), impulse.y.toDouble(), impulse.z.toDouble()), forwardVec, stamp)
                }
            }
            feedback = TrackedSide.entries.associateWith { s ->
                contactWindows.getValue(s).snapshot().feedback
            }
        }
        override fun close() {
            continuous.values.forEach { it.close() }
            destroy()
        }
    }
}
