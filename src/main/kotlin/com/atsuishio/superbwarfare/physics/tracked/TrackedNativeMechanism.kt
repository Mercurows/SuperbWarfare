package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.constraint.WorldConstraintRows
import cn.solarmoon.spark_core.physics.constraint.NativeConstraintRows
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import com.jme3.bullet.PhysicsSoftSpace
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Transform
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** One vehicle's two running gears in the same native solve. Body origins,
 * velocities and material inertias are never changed by geometry preparation. */
internal class TrackedNativeMechanism(
    private var space: PhysicsSoftSpace,
    private val hull: PhysicsRigidBody,
    spec: TrackedVehicleSpec,
    wheelBodies: Map<TrackedSide, List<PhysicsRigidBody>>,
    runBodies: Map<TrackedSide, List<PhysicsRigidBody>>,
    private val views: Map<TrackedSide, TrackedContinuousBelt>,
    replacedJoints: List<New6Dof>,
    private val corners: (Vector3f, Vector3f, Vector3f, Vector3f, Float, Float) -> List<TrackedTerrainSurface.Corner>,
    private val additionalBodies: List<PhysicsRigidBody> = emptyList(),
    private val materialCornerCuts: Boolean = true,
) : AutoCloseable {
    private val bodies = arrayListOf(hull)
    private var native: WorldConstraintRows? = null
    private var solveCoefficients = floatArrayOf()
    private var closed = false
    /** Test fault boundary after removing a child, before installing its replacement. */
    internal var surfaceInstallationObservation: ((TrackedSide, Int) -> Unit)? = null
    private val sides = TrackedSide.entries.map { side ->
        Side(spec.side(side), wheelBodies.getValue(side), runBodies.getValue(side))
    }
    private val participants: List<PhysicsRigidBody>
    private val participantIds: Map<PhysicsRigidBody, Int>
    private val nativeIndices: IntArray
    // One preparation never integrates or moves a rigid body. Reuse its exact
    // native pose for all geometry/row reads, then discard before the solve.
    private var preparationPoses: Map<PhysicsRigidBody, Pair<Vector3f, Quaternion>>? = null
    private fun position(body: PhysicsRigidBody) = preparationPoses?.get(body)?.first?.clone()
        ?: body.getPhysicsLocation(null)
    private fun rotation(body: PhysicsRigidBody) = preparationPoses?.get(body)?.second?.clone()
        ?: body.getPhysicsRotation(null)

    init {
        bodies += additionalBodies.filter { it !== hull && it !in bodies }
        participants = bodies.filter { it.isDynamic }
        participantIds = participants.withIndex().associate { it.value to it.index }
        nativeIndices = bodies.map { participants.indexOf(it) }.toIntArray()
        replacedJoints.forEach { it.isEnabled = false }
    }

    private inner class Side(val compiled: CompiledTrackSide, wheelInput: List<PhysicsRigidBody>, plateInput: List<PhysicsRigidBody>) {
        val wheels = compiled.wheels.indices.sortedBy { compiled.wheels[it].bindCenter.z }.map { compiled.wheels[it] to wheelInput[it] }
        val run = compiled.physicalRuns.single()
        val originalIndices = run.links.indices.sortedBy { i ->
            val p = run.links[i]
            p.center.z + p.rotation.toQuaternion().transform(org.joml.Vector3f(p.shapeCenter.x.toFloat(), p.shapeCenter.y.toFloat(), p.shapeCenter.z.toFloat())).z
        }
        val plates = originalIndices.map { plateInput[it] }
        val wheelIds = wheels.map { (_, body) -> bodies.add(body); bodies.lastIndex }
        val plateIds = plates.map { body -> bodies.add(body); bodies.lastIndex }
        val count = wheels.size - 2
        val width = (compiled.belt.widthM / 2).toFloat()
        val thickness = compiled.belt.halfThicknessM.toFloat()
        val shapes = plates.mapIndexed { index, body ->
            val material = run.links[originalIndices[index]]
            val h = material.halfExtents; val c = material.shapeCenter
            val mass = material.massKg * run.inertiaScale
            val inertia = Vector3f((1 / (mass * ((h.y*h.y+h.z*h.z)/3+c.y*c.y+c.z*c.z))).toFloat(),
                (1 / (mass * ((h.x*h.x+h.z*h.z)/3+c.x*c.x+c.z*c.z))).toFloat(),
                (1 / (mass * ((h.x*h.x+h.y*h.y)/3+c.x*c.x+c.y*c.y))).toFloat())
            CompoundCollisionShape(1).also {
                it.addChildShape(EmptyShape(false)); body.collisionShape = it; body.setInverseInertiaLocal(inertia)
            }
        }
        private val installedSurfaces = arrayOfNulls<SurfaceInstall>(plates.size)
        private var preparedSurfaces: List<SurfaceInstall> = emptyList()
        private var preparedFolds: List<Pair<TrackedFoldEngagement.Decision, TrackedFoldGeometry.Result>> = emptyList()
        val localAxes = plates.map { body ->
            val d = body.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f())
            val forward = hull.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f())
            if (d.dot(forward) < 0) Vector3f(0f, 0f, -1f) else Vector3f.UNIT_Z.clone()
        }.toMutableList()
        val localPivots = Array(plates.size) { Vector3f() }
        val localNormals = plates.indices.map { i ->
            val basis = plates[i].getPhysicsRotation(null).toRotationMatrix()
            val d = basis.mult(localAxes[i], Vector3f())
            val x = hull.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X, Vector3f())
            x.subtractLocal(d.mult(x.dot(d))); x.divideLocal(x.length())
            basis.invert(null).mult(d.cross(x), Vector3f())
        }.toMutableList()
        private val authoredAxes = localAxes.map { it.clone() }
        private val authoredNormals = localNormals.map { it.clone() }
        val decisions = Array(count) { TrackedFoldEngagement() }
        val supported = BooleanArray(count)
        val selected = arrayOfNulls<TrackedFoldEngagement.Decision>(count)
        val sources = IntArray(plates.size) { -1 }
        val outerPin = IntArray(plates.size) { i -> if (i == 0) 0 else if (i == plates.lastIndex) count + 1 else (i + 1) / 2 + if (i % 2 == 0) 1 else 0 }
        val endBody = IntArray(plates.size) { -1 }
        val lengths = FloatArray(plates.size)
        val extensionActive = BooleanArray(plates.size)
        val captureRows = IntArray(plates.size)
        val signs = FloatArray(plates.size) { if (it == 0 || it % 2 == 1 && it != plates.lastIndex) 1f else -1f }
        val directions = Array(plates.size) { Vector3f() }
        val normals = Array(plates.size) { Vector3f.UNIT_Z.clone() }
        val outerNormals = Array(plates.size) { Vector3f.UNIT_Z.clone() }
        val outerLeft = IntArray(plates.size)
        val outerRight = IntArray(plates.size)
        val endLeft = IntArray(plates.size)
        val endRight = IntArray(plates.size)
        var pins = emptyList<TrackedWheelTangency.Junction>()
        var forward = true
        var previousForward = true
        var restLength: Float? = null
        private var chartUpdates = 0L
        private val lastLengths = FloatArray(plates.size)
        private val lastDirections = Array(plates.size) { Vector3f() }
        private val lastNormals = Array(plates.size) { Vector3f() }
        private val lastPositions = Array(plates.size) { Vector3f() }

        /** A failed candidate must not consume ownership, change material
         * charts or leak a new diagnostic/render fold into the committed state.
         * Bodies and installed child shapes are deliberately absent: evaluation
         * never writes them.
         */
        fun checkpoint(): () -> Unit {
            val vectors = listOf(localAxes, localNormals).map { list -> list.map { it.clone() } }
            val arrays = listOf(localPivots, directions, normals, outerNormals, lastDirections, lastNormals, lastPositions)
            val vectorArrays = arrays.map { a -> a.map { it.clone() } }
            val ints = listOf(sources, endBody, outerLeft, outerRight, endLeft, endRight)
            val savedInts = ints.map { it.copyOf() }
            val floats = listOf(lengths, lastLengths); val savedFloats = floats.map { it.copyOf() }
            val savedSupported = supported.copyOf(); val savedActive = extensionActive.copyOf()
            val savedSelected = selected.copyOf(); val savedEngagements = decisions.map { it.snapshot() }
            val savedPins = pins; val savedForward = forward; val savedPrevious = previousForward
            val savedRest = restLength; val savedUpdates = chartUpdates
            val savedSurfaces = preparedSurfaces; val savedFolds = preparedFolds
            return {
                for ((i, list) in listOf(localAxes, localNormals).withIndex())
                    vectors[i].forEachIndexed { j, value -> list[j] = value.clone() }
                arrays.forEachIndexed { i, array -> vectorArrays[i].forEachIndexed { j, value -> array[j].set(value) } }
                ints.forEachIndexed { i, array -> savedInts[i].copyInto(array) }
                floats.forEachIndexed { i, array -> savedFloats[i].copyInto(array) }
                savedSupported.copyInto(supported); savedActive.copyInto(extensionActive); savedSelected.copyInto(selected)
                savedEngagements.forEachIndexed { i, state -> decisions[i].restore(state) }
                pins = savedPins; forward = savedForward; previousForward = savedPrevious
                restLength = savedRest; chartUpdates = savedUpdates
                preparedSurfaces = savedSurfaces; preparedFolds = savedFolds
            }
        }

        fun installationCheckpoint(): () -> Unit {
            val surfaces = installedSurfaces.copyOf()
            val children = shapes.map { it.listChildren().single().shape }
            return {
                shapes.forEachIndexed { i, shape ->
                    val current = shape.listChildren()
                    if (current.size != 1 || current.single().shape !== children[i]) {
                        current.forEach { shape.removeChildShape(it.shape) }
                        val old = surfaces[i]
                        shape.addChildShape(children[i], if (old == null) Transform() else Transform(old.offset, old.rotation))
                    }
                }
                surfaces.copyInto(installedSurfaces)
            }
        }

        private fun chartDiagnostic(i: Int, target: Vector3f, denominator: Float): String {
            val decision = selected.getOrNull((i + 1) / 2)
            return "side=${compiled.side} plate=$i authored=${originalIndices[i]} denominator=$denominator " +
                "previousLength=${lengths[i]} source=${sources[i]} forward=$forward supported=${supported.contentToString()} " +
                "direction=${directions[i]} station=${normals[i]} outerNormal=${outerNormals[i]} " +
                "outer=${outerPoint(i)} target=$target pivot=${localPivots[i]} " +
                "body=${plates[i].getPhysicsLocation(null)} rotation=${plates[i].getPhysicsRotation(null)} " +
                "velocity=${plates[i].getLinearVelocity(null)} spin=${plates[i].getAngularVelocity(null)} " +
                "corner=$decision validUpdates=$chartUpdates lastLength=${lastLengths[i]} " +
                "lastDirection=${lastDirections[i]} lastNormal=${lastNormals[i]} lastPosition=${lastPositions[i]}"
        }

        init {
            require(count == 6 && plates.size == 12)
            wheels.forEach { (wheel, body) -> TrackedEnvelopeCollision.continuousWheel(wheel.role).applyTo(body) }
            plates.forEach { it.collideWithOwnerGroups = TrackedTerrainCollision.TERRAIN_MESH }
            views.getValue(compiled.side).useNativeJunctions {
                val actual = currentPins()
                wheels.mapIndexed { i, (wheel, _) -> wheel.index to actual[i].point.bullet() }.toMap()
            }
        }

        fun currentPins(): List<TrackedWheelTangency.Junction> = wheels.mapIndexed { pin, (wheel, body) ->
            TrackedWheelTangency.between(position(body).vec(), wheel.radius + thickness + TrackedNativePlateShape.MARGIN,
                normal(left(pin)).vec(), normal(right(pin)).vec())
        }

        fun reset() {
            for (i in plates.indices) {
                localAxes[i] = authoredAxes[i].clone(); localNormals[i] = authoredNormals[i].clone()
                localPivots[i].set(0f, 0f, 0f)
            }
            for (i in decisions.indices) decisions[i] = TrackedFoldEngagement()
            supported.fill(false); selected.fill(null); sources.fill(-1); lengths.fill(0f)
            forward = true; previousForward = true; restLength = null
        }

        fun direction(i: Int) = rotation(plates[i]).toRotationMatrix().mult(localAxes[i], Vector3f())
        fun normal(i: Int) = rotation(plates[i]).toRotationMatrix().mult(localNormals[i], Vector3f())
        fun outerLever(i: Int) = rotation(plates[i]).toRotationMatrix().mult(localPivots[i], Vector3f())
        fun outerPoint(i: Int) = position(plates[i]).add(outerLever(i))
        fun endpoint(i: Int) = outerPoint(i).add(directions[i].mult(lengths[i]))
        /** Subtract world origins before adding metre-scale extensions. Adding
         * an extension to a far-away float origin loses the endpoint-plane
         * precision even when its installed local length is exact. */
        fun endpointSeparation(first: Int, second: Int, fold: Boolean = false): Vector3f =
            outerPoint(first).subtract(outerPoint(second)).addLocal(directions[first].mult(lengths[first])).also {
                if (fold) it.subtractLocal(directions[second].mult(lengths[second]))
            }

        /** The opposite wheel cut can terminate the installed material before
         * the terrain station. Tension measures that same bounded centre line;
         * it cannot store energy in the extension clipped out of the collider. */
        fun pathSection(i: Int): PathSection {
            val d = direction(i)
            var source = sources[i]
            var left = endLeft[i]; var right = endRight[i]
            if (source == i) return PathSection(0f, normals[i], source, left, right)
            if (source < 0 && materialCornerCuts) { left = (i + 1) / 2 * 2 - 1; right = left + 1 }
            var n = if (source >= 0 || materialCornerCuts) sharedLive(left, right) else normals[i]
            var target = if (source >= 0) outerPoint(source) else selected[(i + 1) / 2]!!.corner!!.point
            var length = if (source == i) 0f else target.subtract(outerPoint(i)).dot(n) / d.dot(n) * signs[i]
            if (i > 0 && i < plates.lastIndex) {
                val other = if (i % 2 == 1) i + 1 else i - 1
                val capNormal = sharedLive(outerLeft[other], outerRight[other])
                val capLength = outerPoint(other).subtract(outerPoint(i)).dot(capNormal) / d.dot(capNormal) * signs[i]
                if (capLength < length) {
                    source = other; left = outerLeft[other]; right = outerRight[other]
                    n = capNormal; target = outerPoint(other); length = capLength
                }
            }
            return PathSection(length.coerceAtLeast(0f), n, source, left, right)
        }
        fun sharedLive(a: Int, b: Int) = TrackedJunctionPlane.between(direction(a).vec(), direction(b).vec()).direction.bullet()
        fun left(pin: Int): Int = when {
            pin <= 1 -> 0
            pin == count + 1 -> plates.lastIndex
            supported[pin - 1] || !forward -> 2 * (pin - 1)
            else -> 2 * (pin - 1) - 1
        }
        fun right(pin: Int): Int = when {
            pin == 0 -> 0
            pin >= count -> plates.lastIndex
            supported[pin] || forward -> 2 * pin - 1
            else -> 2 * pin
        }
        fun shared(a: Int, b: Int) = TrackedJunctionPlane.between(directions[a].vec(), directions[b].vec()).direction.bullet()
        fun inheritSurface(destination: Int, source: Int) {
            val inverse = rotation(plates[destination]).inverse().toRotationMatrix()
            localAxes[destination] = inverse.mult(direction(source), Vector3f())
            localNormals[destination] = inverse.mult(normal(source), Vector3f())
        }
        fun setSurface(i: Int, target: Vector3f, first: Boolean) {
            val delta = if (first) target.subtract(outerPoint(i)) else outerPoint(i).subtract(target)
            if (delta.lengthSquared() < 1e-12f) {
                delta.set(pins[count].point.subtract(pins[1].point).bullet())
            }
            delta.divideLocal(delta.length())
            val x = rotation(hull).toRotationMatrix().mult(Vector3f.UNIT_X, Vector3f())
            x.subtractLocal(delta.mult(x.dot(delta))); x.divideLocal(x.length())
            val inverse = rotation(plates[i]).inverse().toRotationMatrix()
            localAxes[i] = inverse.mult(delta, Vector3f()); localNormals[i] = inverse.mult(delta.cross(x), Vector3f())
        }

        fun setTangentSurface(i: Int, target: Vector3f) {
            val pin = outerPin[i]; val (wheel, body) = wheels[pin]
            val axle = rotation(hull).toRotationMatrix().mult(Vector3f.UNIT_X, Vector3f())
            val relative = position(body).subtract(target)
            relative.subtractLocal(axle.mult(relative.dot(axle)))
            val distance = relative.length().toDouble()
            val radius = wheel.radius + thickness + TrackedNativePlateShape.MARGIN
            // A point inside the wheel has no real tangent; retain the live
            // material direction until contact restores a feasible circle.
            if (distance <= radius) return
            val u = relative.mult((1 / distance).toFloat()); val v = axle.cross(u)
            val k = radius / distance; val c = sqrt(1 - k * k)
            val a = u.mult(k.toFloat()).add(v.mult(c.toFloat()))
            val b = u.mult(k.toFloat()).subtract(v.mult(c.toFloat()))
            val n = if (a.dot(normal(i)) >= b.dot(normal(i))) a else b
            val d = axle.cross(n).normalize()
            val inverse = rotation(plates[i]).inverse().toRotationMatrix()
            localAxes[i] = inverse.mult(d, Vector3f()); localNormals[i] = inverse.mult(n, Vector3f())
        }

        fun geometry(speed: Double) {
            if (abs(speed) > .02) forward = speed > 0
            val q = rotation(hull)
            val frame = q.toRotationMatrix(); val up = space.getGravity(null).negate().normalize(); val axle = frame.mult(Vector3f.UNIT_X, Vector3f())
            pins = currentPins()
            val captureErrors = plates.indices.map { i -> pins[outerPin[i]].point.bullet().subtract(outerPoint(i)) }
            var reparameterized = false
            val retarget = arrayOfNulls<Vector3f>(count)
            val initialDecisions = selected.toList()
            val committedOwners = decisions.map { it.snapshot() }
            val candidates = committedOwners.map { state -> TrackedFoldEngagement().also { it.restore(state) } }
            fun selectIntervals(initial: Boolean): Boolean {
              var changed = false
              for (interval in 1 until count) {
                val a = pins[interval].point.bullet(); val b = pins[interval + 1].point.bullet()
                val supportNormal = b.subtract(a).cross(axle).normalize()
                if (supportNormal.dot(up) < 0) supportNormal.negateLocal()
                val decision = candidates[interval].advance(corners(a, b, supportNormal, axle, width, thickness).filter { it.convex }, forward, -.003f, -.009f)
                val was = supported[interval]; supported[interval] = decision.supported
                val old = selected[interval]
                if (old?.corner?.edgeId != decision.corner?.edgeId || old?.supported != decision.supported) changed = true
                selected[interval] = decision
                val target = decision.corner?.point?.takeIf { decision.supported } ?: if (forward) b else a
                val first = 2 * interval - 1; val second = first + 1
                if (!was && decision.supported && restLength != null && forward == previousForward) {
                    // Partition the installed live surface. A dormant material
                    // frame may have drifted, but acquiring a station must not
                    // rotate the loaded surface or move its wheel tangencies.
                    // Actual terrain contacts subsequently bend the two bodies.
                    val source = if (forward) first else second
                    inheritSurface(if (source == first) second else first, source)
                    reparameterized = true
                } else if (was != decision.supported || decision.change == TrackedFoldEngagement.Change.ACQUIRED ||
                    decision.change == TrackedFoldEngagement.Change.HANDED_OFF ||
                    initial && (restLength == null || forward != previousForward)) {
                    if (decision.supported) {
                        if (restLength == null) { setSurface(first, target, true); setSurface(second, target, false) }
                        else { setTangentSurface(first, target); setTangentSurface(second, target) }
                    } else {
                        // On a legal trailing-corner exit preserve the remaining
                        // live half. Near-coincident endpoints cannot define the
                        // dormant frame without amplifying capture residuals.
                        if (was && restLength != null && forward == previousForward)
                            inheritSurface(if (forward) first else second, if (forward) second else first)
                        else {
                            setSurface(first, outerPoint(second), true); inheritSurface(second, first)
                        }
                    }
                    retarget[interval] = target.takeIf { decision.supported && restLength != null }
                    reparameterized = true
                }
              }
              return changed
            }
            selectIntervals(true)
            repeat(if (retarget.any { it != null }) 8 else 1) {
                pins = currentPins()
                if (reparameterized && restLength != null) for (i in plates.indices) {
                    // A material chart's captured point need not be its COM.
                    // Preserve its capture residual, with the actual offset
                    // torque present in both closure and contact derivatives.
                    val point = pins[outerPin[i]].point.bullet().subtract(captureErrors[i])
                    localPivots[i].set(rotation(plates[i]).inverse().toRotationMatrix()
                        .mult(point.subtract(position(plates[i])), Vector3f()))
                }
                for (interval in 1 until count) retarget[interval]?.let { target ->
                    setTangentSurface(2 * interval - 1, target); setTangentSurface(2 * interval, target)
                }
            }
            pins = currentPins()
            // Material reorientation can move a wheel-tangent junction across
            // an edge. Resolve that edge's exit and successor before installing
            // this substep, rather than leaving a zero half aimed outside it.
            var converged = false
            for (pass in 0 until count * 2) {
                if (!selectIntervals(false)) { converged = true; break }
                pins = currentPins()
            }
            check(converged) {
                "Corner ownership and wheel tangencies did not converge in one substep: " +
                    "side=${compiled.side} forward=$forward updates=$chartUpdates " +
                    "committed=$committedOwners candidates=${candidates.map { it.snapshot() }} " +
                    "selected=${selected.toList()} pins=$pins axes=$localAxes normals=$localNormals " +
                    "pivots=${localPivots.toList()} poses=${plates.map { position(it) to rotation(it) }}"
            }
            if (reparameterized && restLength != null) for (i in plates.indices) {
                val point = pins[outerPin[i]].point.bullet().subtract(captureErrors[i])
                localPivots[i].set(rotation(plates[i]).inverse().toRotationMatrix()
                    .mult(point.subtract(position(plates[i])), Vector3f()))
            }
            preparedFolds = (1 until count).map { interval ->
                val decision = selected[interval]!!; val previous = initialDecisions[interval]
                val oldEdge = previous?.corner?.edgeId; val newEdge = decision.corner?.edgeId
                val change = when {
                    oldEdge == null && newEdge == null -> TrackedFoldEngagement.Change.NONE
                    oldEdge == null -> TrackedFoldEngagement.Change.ACQUIRED
                    newEdge == null -> TrackedFoldEngagement.Change.RELEASED
                    oldEdge == newEdge || oldEdge.continues(newEdge) -> TrackedFoldEngagement.Change.RETAINED
                    else -> TrackedFoldEngagement.Change.HANDED_OFF
                }
                val previousOwner = committedOwners[interval]
                val sameOwner = previousOwner.edge == newEdge || previousOwner.edge?.let { edge -> newEdge?.let(edge::continues) } == true
                val sequence = previousOwner.sequence + if (sameOwner) 0 else 1
                selected[interval] = decision.copy(change = change, sequence = sequence)
                decisions[interval].restore(TrackedFoldEngagement.State(newEdge, sequence, decision.supported))
                val first = 2 * interval - 1; val second = first + 1
                val geometry = TrackedFoldGeometry.solve(pins[interval].point, pins[interval + 1].point,
                        decision.corner?.point?.vec()?.takeIf { decision.supported }, axle.vec(), forward,
                        run.links[originalIndices[first]].maxLengthM, run.links[originalIndices[second]].maxLengthM, 1.5)
                selected[interval]!! to geometry
            }
            plates.indices.forEach { directions[it] = direction(it) }
            for (i in plates.indices) {
                outerLeft[i] = left(outerPin[i]); outerRight[i] = right(outerPin[i])
                outerNormals[i] = shared(outerLeft[i], outerRight[i])
                sources[i] = -1; endBody[i] = -1
                if (i == 0 || i == plates.lastIndex) {
                    val pin = if (i == 0) 1 else count
                    // The station translates with the body captured to this
                    // exact pin. The live surface farther along the interval
                    // supplies only its cut direction, not its origin.
                    endBody[i] = if (i == 0) 1 else plates.lastIndex - 1
                    endLeft[i] = left(pin); endRight[i] = right(pin)
                    normals[i] = shared(endLeft[i], endRight[i]); sources[i] = endBody[i]
                } else {
                    val interval = (i + 1) / 2
                    val other = if (i % 2 == 1) i + 1 else i - 1
                    val decision = selected[interval]!!
                    if (supported[interval]) normals[i] = if (materialCornerCuts) shared(2 * interval - 1, 2 * interval)
                        else decision.corner!!.stationPlane(up)!!.normal
                    else {
                        val leading = if (forward) 2 * interval else 2 * interval - 1
                        val pin = outerPin[leading]
                        normals[i] = shared(left(pin), right(pin)); endLeft[i] = left(pin); endRight[i] = right(pin)
                        sources[i] = leading
                    }
                    endBody[i] = other
                }
                val target = if (sources[i] >= 0) outerPoint(sources[i])
                    else selected[(i + 1) / 2]!!.corner!!.point
                val denominator = directions[i].dot(normals[i])
                // This bound has an exact zero coordinate, not a ray/plane
                // intersection. Its dormant direction cannot make it singular.
                if (sources[i] == i) {
                    extensionActive[i] = false; lengths[i] = 0f
                    continue
                }
                check(denominator.isFinite() && abs(denominator) >= .2f) {
                    "Plate left its endpoint chart: ${chartDiagnostic(i, target, denominator)}"
                }
                var length = target.subtract(outerPoint(i)).dot(normals[i]) / denominator
                extensionActive[i] = length * signs[i] >= 0f && sources[i] != i
                length = if (signs[i] > 0) max(0f, length) else min(0f, length)
                if (sources[i] == i) length = 0f
                lengths[i] = length
            }
            preparedSurfaces = plates.indices.map { i ->
                val d = directions[i]; val n = normal(i); val axleWorld = n.cross(d).normalize()
                val zero = lengths[i] == 0f
                val os = if (zero) 0f else n.dot(outerNormals[i]) / d.dot(outerNormals[i])
                val ow = if (zero) 0f else axleWorld.dot(outerNormals[i]) / d.dot(outerNormals[i])
                val fs = if (zero) 0f else n.dot(normals[i]) / d.dot(normals[i])
                val fw = if (zero) 0f else axleWorld.dot(normals[i]) / d.dot(normals[i])
                val center = outerPoint(i).add(d.mult(lengths[i] / 2))
                val half = i > 0 && i < plates.lastIndex
                val other = if (i % 2 == 1) i + 1 else i - 1
                val cap = if (half) outerNormals[other].mult(signs[i]) else null
                val capLocal = cap?.let { Vector3f(axleWorld.dot(it), n.dot(it), d.dot(it)) }
                val capOffset = cap?.dot(outerPoint(other).subtract(center)) ?: 0f
                val localX = localNormals[i].cross(localAxes[i]).normalize()
                val rotation = Quaternion().fromAxes(localX, localNormals[i], localAxes[i])
                val offset = localPivots[i].add(localAxes[i].mult(lengths[i] / 2))
                val start = localPivots[i].add(if (lengths[i] >= 0) Vector3f() else localAxes[i].mult(lengths[i]))
                val end = localPivots[i].add(if (lengths[i] >= 0) localAxes[i].mult(lengths[i]) else Vector3f())
                // The authored loop runs from the nose to the rear; native rows
                // use increasing chassis Z. Publish the original loop direction.
                val reverse = run.links[originalIndices[i]].rotation.toQuaternion().transform(org.joml.Vector3f(0f, 0f, 1f)).z < 0
                val visible = if (reverse) rotation.mult(Quaternion().fromAngleNormalAxis(PI.toFloat(), Vector3f.UNIT_Y)) else rotation
                val startShear = if (lengths[i] >= 0) os else fs
                val endShear = if (lengths[i] >= 0) fs else os
                SurfaceInstall(abs(lengths[i]), if (lengths[i] >= 0) os else fs, if (lengths[i] >= 0) ow else fw,
                    if (lengths[i] >= 0) fs else os, if (lengths[i] >= 0) fw else ow, capLocal, capOffset,
                    offset, rotation, visible, (if (reverse) end else start).vec(), (if (reverse) start else end).vec(),
                    (if (reverse) -endShear else startShear).toDouble(), (if (reverse) -startShear else endShear).toDouble(),
                    (if (half) localPivots[i] else localPivots[i].add(localAxes[i].mult(lengths[i]))).vec())
            }
            if (restLength == null) restLength = plates.indices.sumOf { pathSection(it).length.toDouble() }.toFloat() - 20_000f / PATH_K
            previousForward = forward
            chartUpdates++
            for (i in plates.indices) {
                lastLengths[i] = lengths[i]; lastDirections[i].set(directions[i]); lastNormals[i].set(normals[i])
                plates[i].getPhysicsLocation(lastPositions[i])
            }
        }

        /** Build both sides' candidate hulls before replacing any installed child. */
        fun buildSurfaces() = preparedSurfaces.mapIndexed { i, p ->
            if (p == installedSurfaces[i]) null else TrackedNativePlateShape.create(p.length, p.startSlope, p.startWidth,
                p.endSlope, p.endWidth, p.cap, p.capOffset, width, thickness)
        }

        fun installSurfaces(skins: List<com.jme3.bullet.collision.shapes.CollisionShape?>) {
            preparedSurfaces.forEachIndexed { i, p ->
                skins[i]?.let { skin ->
                    val shape = shapes[i]
                    shape.removeChildShape(shape.listChildren()[0].shape)
                    surfaceInstallationObservation?.invoke(compiled.side, i)
                    shape.addChildShape(skin, Transform(p.offset, p.rotation))
                    installedSurfaces[i] = p
                }
            }
        }

        fun publishSurfaces() {
            preparedSurfaces.forEachIndexed { i, p ->
                views.getValue(compiled.side).publishNativeSurface(originalIndices[i], p.length.toDouble(), p.offset.vec(),
                    p.visible, p.start, p.end, p.startShear, p.endShear, p.fold)
            }
            preparedFolds.forEachIndexed { index, (decision, geometry) ->
                views.getValue(compiled.side).publishNativeFold(originalIndices[2 * (index + 1) - 1], decision, geometry)
            }
        }

        fun rows(out: Rows, dt: Float) {
            val frame = rotation(hull).toRotationMatrix()
            for ((index, pair) in wheels.withIndex()) {
                val (wheel, body) = pair; val lever = position(body).subtract(position(hull))
                val error = position(body).subtract(position(hull).add(frame.mult(wheel.bindCenter.bullet(), Vector3f())))
                for (axis in 0..2) {
                    val d = frame.mult(unit(axis), Vector3f()); val row = out.row()
                    out.add(row, 0, d.negate(), d.cross(lever)); out.add(row, wheelIds[index], d)
                    if (axis == 1 && wheel.isSuspended) {
                        val rate = body.getLinearVelocity(null).subtract(hull.getLinearVelocity(null)).subtractLocal(hull.getAngularVelocity(null).cross(lever)).dot(d)
                        val travel = error.dot(d)
                        val spring = TrackedImplicitSuspension.row(wheel.suspension, travel.toDouble(), rate.toDouble(), dt.toDouble())
                        out.target(row, spring.targetMps, spring.compliance)
                        out.limit(row, -spring.maxImpulseNs, spring.maxImpulseNs)
                        // Speculative unilateral constraints prevent crossing
                        // either real travel boundary in this same native step.
                        // Their impulses are not the actuator's force cap.
                        val lower = out.row(); val upper = out.row()
                        for (stop in listOf(lower, upper)) {
                            out.add(stop, 0, d.negate(), d.cross(lever)); out.add(stop, wheelIds[index], d)
                        }
                        out.target(lower, ((-wheel.suspension.travelDown - travel) / dt).toFloat())
                        out.limit(lower, 0f, Float.MAX_VALUE)
                        out.target(upper, ((wheel.suspension.travelUp - travel) / dt).toFloat())
                        out.limit(upper, -Float.MAX_VALUE, 0f)
                    } else out.target(row, bias(error.dot(d), dt))
                }
                for (axis in 0..2) {
                    val a = frame.mult(unit(axis), Vector3f()); val b = rotation(body).toRotationMatrix().mult(unit((axis + 1) % 3), Vector3f())
                    val gradient = b.cross(a); val row = out.row()
                    out.add(row, wheelIds[index], angular = gradient); out.add(row, 0, angular = gradient.negate()); out.target(row, bias(a.dot(b), dt))
                }
            }
            for (i in plates.indices) for (axis in 0..2) {
                val d = unit(axis); val pinIndex = outerPin[i]; val pin = pins[pinIndex]; val row = out.row()
                if (axis == 0) captureRows[i] = row
                val reaction = pin.reaction(d.vec())
                out.add(row, wheelIds[pinIndex], d)
                out.add(row, plateIds[left(pinIndex)], angular = reaction.first.bullet())
                out.add(row, plateIds[right(pinIndex)], angular = reaction.second.bullet())
                out.add(row, plateIds[i], d.negate(), outerLever(i).cross(d).negate())
                val error = pin.point.bullet().subtract(outerPoint(i))[axis]
                val denominator = CAPTURE_C + dt * CAPTURE_K
                out.target(row, (-CAPTURE_K * error / denominator).coerceIn(-.2f, .2f), 1 / (dt * denominator))
            }
            fun closure(first: Int, second: Int, fold: Boolean) {
                val n = normals[first]; val across = frame.mult(Vector3f.UNIT_X, Vector3f())
                across.subtractLocal(n.mult(across.dot(n))); across.divideLocal(across.length())
                val clamped = fold && (!extensionActive[first] || !extensionActive[second])
                val axes = if (clamped) listOf(unit(0), unit(1), unit(2)) else listOf(across, n.cross(across).normalize())
                for (d in axes) {
                    val row = out.row()
                    if (fold) for (half in listOf(first, second)) {
                        // A half held at the exact zero bound has no extension
                        // derivative. Its real outer pivot must close in all
                        // three dimensions until the common station is inside.
                        val g = (if (extensionActive[half]) d.subtract(n.mult(d.dot(directions[half]) / directions[half].dot(n))) else d.clone())
                            .mult(if (half == first) 1f else -1f)
                        out.add(row, plateIds[half], g, outerLever(half).add(directions[half].mult(lengths[half])).cross(g))
                        if (materialCornerCuts && extensionActive[half]) {
                            val target = selected[(half + 1) / 2]!!.corner!!.point
                            val torque = endpoint(half).subtract(target).cross(n)
                                .mult(d.dot(directions[half]) / directions[half].dot(n) * if (half == first) 1f else -1f)
                            sharedTorque(out, row, first, second, torque)
                        }
                    } else {
                        val factor = d.dot(directions[first]) / directions[first].dot(n)
                        val g = d.subtract(n.mult(factor)); val lever = outerLever(first).add(directions[first].mult(lengths[first]))
                        out.add(row, plateIds[first], g, lever.cross(g)); out.add(row, plateIds[second], g.negate(), outerLever(second).cross(g).negate())
                        val torque = endpoint(first).subtract(outerPoint(second)).cross(n).mult(factor)
                        sharedTorque(out, row, endLeft[first], endRight[first], torque)
                    }
                    // Validate the algebraic plane identity before rounding the
                    // endpoints back into world floats. The solver still uses
                    // the actual installed endpoint separation below.
                    if (!clamped) check(abs(endpointSeparation(first, second, fold).dot(n)) < 2e-6f) {
                        "Closed endpoints must share their installed plane: side=${compiled.side} first=$first second=$second fold=$fold " +
                            "residual=${endpointSeparation(first, second, fold).dot(n)} lengths=${lengths[first]},${lengths[second]} " +
                            "firstState=${chartDiagnostic(first, endpoint(second), directions[first].dot(n))} " +
                            "secondState=${chartDiagnostic(second, endpoint(first), directions[second].dot(n))}"
                    }
                    val error = endpoint(first).subtract(if (fold) endpoint(second) else outerPoint(second))
                    out.target(row, bias(error.dot(d), dt))
                }
            }
            closure(0, endBody[0], false); closure(plates.lastIndex, endBody.last(), false)
            for (interval in 1 until count) {
                val first = 2 * interval - 1; val second = first + 1
                if (supported[interval]) closure(first, second, true)
                else closure(if (forward) first else second, if (forward) second else first, false)
            }
            for (i in plates.indices) for (axis in 1..2) {
                val transverse = frame.mult(unit(axis), Vector3f()); val axle = normal(i).cross(directions[i]).normalize()
                val gradient = axle.cross(transverse); val row = out.row()
                out.add(row, plateIds[i], angular = gradient); out.add(row, 0, angular = gradient.negate()); out.target(row, bias(axle.dot(transverse), dt))
            }
            for (interval in 1 until count) {
                val first = 2 * interval - 1; val second = first + 1; val row = out.row()
                if (!supported[interval]) {
                    val n = normal(second); val gradient = directions[first].cross(n)
                    out.add(row, plateIds[first], angular = gradient); out.add(row, plateIds[second], angular = gradient.negate())
                    out.target(row, bias(directions[first].dot(n), dt))
                } else {
                    val u = directions[first]; val v = directions[second]; val axle = frame.mult(Vector3f.UNIT_X, Vector3f())
                    val cross = u.cross(v); val sine = axle.dot(cross); val cosine = u.dot(v); val den = sine * sine + cosine * cosine
                    val ga = u.cross(v.cross(axle)).mult(cosine).subtractLocal(cross.mult(sine)).divideLocal(den)
                    val gb = v.cross(axle.cross(u)).mult(cosine).addLocal(cross.mult(sine)).divideLocal(den)
                    out.add(row, 0, angular = axle.cross(cross).mult(cosine / den)); out.add(row, plateIds[first], angular = ga); out.add(row, plateIds[second], angular = gb)
                    // The authored mechanism carries tonnes per side; the old
                    // small-fixture100Nms/rad damper was severely underdamped.
                    // Use the actual row's rotational inverse effective mass.
                    fun response(body: PhysicsRigidBody, gradient: Vector3f): Double =
                        gradient.dot(body.getInverseInertiaWorld(null).mult(gradient, Vector3f())).toDouble()
                    val inverseMass = response(hull, axle.cross(cross).mult(cosine / den)) +
                        response(plates[first], ga) + response(plates[second], gb)
                    val damping = max(BEND_C, (2 * sqrt(BEND_K / inverseMass)).toFloat())
                    val denominator = damping + dt * BEND_K
                    out.target(row, -BEND_K * atan2(sine, cosine) / denominator, 1 / (dt * denominator))
                }
            }
            val path = out.row()
            val pathSections = plates.indices.map { pathSection(it) }
            for ((i, section) in pathSections.withIndex()) if (section.length > 0f) {
                val n = section.normal; val d = directions[i]; val g = n.mult(-signs[i] / d.dot(n))
                val end = outerPoint(i).add(d.mult(signs[i] * section.length))
                out.add(path, plateIds[i], g, outerLever(i).add(d.mult(signs[i] * section.length)).cross(g))
                if (section.source >= 0) {
                    out.add(path, plateIds[section.source], g.negate(), outerLever(section.source).cross(g).negate())
                    val torque = end.subtract(outerPoint(section.source)).cross(n).mult(signs[i] / d.dot(n))
                    sharedTorque(out, path, section.left, section.right, torque)
                } else if (materialCornerCuts) {
                    val target = selected[(i + 1) / 2]!!.corner!!.point
                    sharedTorque(out, path, section.left, section.right,
                        end.subtract(target).cross(n).mult(signs[i] / d.dot(n)))
                }
            }
            out.target(path, -PATH_K * (pathSections.sumOf { it.length.toDouble() }.toFloat() - restLength!!) / (PATH_C + dt * PATH_K), 1 / (dt * (PATH_C + dt * PATH_K)))
            // The path gradient points toward increasing length. A belt can
            // carry tension, but cannot push its captured ends apart when
            // suspension travel makes the current path shorter than its rest.
            out.limit(path, -Float.MAX_VALUE, 0f)
        }

        fun sharedTorque(out: Rows, row: Int, left: Int, right: Int, torque: Vector3f) {
            val reaction = TrackedJunctionPlane.between(directions[left].vec(), directions[right].vec()).reaction(torque.vec())
            out.add(row, plateIds[left], angular = reaction.first.bullet()); out.add(row, plateIds[right], angular = reaction.second.bullet())
        }
    }

    private data class PathSection(val length: Float, val normal: Vector3f, val source: Int, val left: Int, val right: Int)
    private data class SurfaceInstall(val length: Float, val startSlope: Float, val startWidth: Float,
        val endSlope: Float, val endWidth: Float, val cap: Vector3f?, val capOffset: Float,
        val offset: Vector3f, val rotation: Quaternion, val visible: Quaternion,
        val start: Vec3, val end: Vec3, val startShear: Double, val endShear: Double, val fold: Vec3)

    private class Rows(val count: Int, capacity: Int) {
        val coefficients = FloatArray(capacity * count * 6)
        val bounds = FloatArray(capacity * 3)
        val compliance = FloatArray(capacity)
        var size = 0
        fun clear() { coefficients.fill(0f); bounds.fill(0f); compliance.fill(0f); size = 0 }
        fun row(): Int = size++.also { bounds[it * 3 + 1] = -Float.MAX_VALUE; bounds[it * 3 + 2] = Float.MAX_VALUE }
        fun add(row: Int, body: Int, linear: Vector3f = Vector3f(), angular: Vector3f = Vector3f()) {
            val at = (row * count + body) * 6
            for (axis in 0..2) { coefficients[at + axis] += linear[axis]; coefficients[at + axis + 3] += angular[axis] }
        }
        fun target(row: Int, velocity: Float, softness: Float = 0f) { bounds[row * 3] = velocity; compliance[row] = softness }
        fun limit(row: Int, lower: Float, upper: Float) { bounds[row * 3 + 1] = lower; bounds[row * 3 + 2] = upper }
    }

    private val rowBuffer by lazy { Rows(bodies.size, 290) }
    private val pathRows = IntArray(sides.size)
    private var coefficientBuffer = floatArrayOf()
    private var boundsBuffer = floatArrayOf()
    private var complianceBuffer = floatArrayOf()

    fun prepare(dt: Float, speeds: Pair<Double, Double>) {
        check(!closed) { "Tracked mechanism is closed" }
        preparationPoses = bodies.associateWith { it.getPhysicsLocation(null) to it.getPhysicsRotation(null) }
        val rollback = sides.map { it.checkpoint() }
        try { prepareGeometry(dt, speeds) }
        catch (failure: Throwable) {
            rollback.forEach { it() }
            // No failed row/chart may reach the next native solve. Detach while
            // the world and participants are still alive, before quarantine.
            suspend()
            if (failure is IllegalArgumentException || failure is IllegalStateException)
                throw PreparationFailure(failure)
            throw failure
        }
        finally { preparationPoses = null }
    }

    private fun prepareGeometry(dt: Float, speeds: Pair<Double, Double>) {
        if (native == null) {
            native = WorldConstraintRows.attach(space, participants)
            val sections = FloatArray(participants.size * 2)
            for (i in participants.indices) { sections[i * 2] = sides.first().width; sections[i * 2 + 1] = sides.first().thickness }
            native!!.setSectionHalfExtents(sections)
        }
        sides.forEach { it.geometry(if (it.compiled.side == TrackedSide.LEFT) speeds.first else speeds.second) }
        val skins = sides.map { it.buildSurfaces() }
        val out = rowBuffer; out.clear()
        sides.forEachIndexed { i, side -> side.rows(out, dt); pathRows[i] = out.size - 1 }
        check(out.size in 280..290)
        val rows = native!!
        val coefficientCount = out.size * participants.size * 6
        if (coefficientBuffer.size != coefficientCount) coefficientBuffer = FloatArray(coefficientCount)
        if (boundsBuffer.size != out.size * 3) boundsBuffer = FloatArray(out.size * 3)
        if (complianceBuffer.size != out.size) complianceBuffer = FloatArray(out.size)
        val coefficients = coefficientBuffer
        if (participants.size == bodies.size) out.coefficients.copyInto(coefficients, endIndex = coefficientCount)
        else coefficients.also { data ->
            for (row in 0 until out.size) for (body in bodies.indices) if (nativeIndices[body] >= 0)
                out.coefficients.copyInto(data, (row * participants.size + nativeIndices[body]) * 6,
                    (row * bodies.size + body) * 6, (row * bodies.size + body + 1) * 6)
        }
        out.bounds.copyInto(boundsBuffer, endIndex = boundsBuffer.size)
        out.compliance.copyInto(complianceBuffer, endIndex = complianceBuffer.size)
        rows.update(coefficients, boundsBuffer); rows.setCompliance(complianceBuffer)
        solveCoefficients = coefficients
        val count = participants.size
        val geometry = FloatArray(count * 11); val normals = FloatArray(count * 3); val outer = FloatArray(count * 3)
        val sources = IntArray(count) { -1 }; val previous = IntArray(count * 3) { -1 }; val next = IntArray(count * 3) { -1 }
        val previousAxes = FloatArray(count * 9); val nextAxes = FloatArray(count * 9)
        val caps = IntArray(count) { -1 }; val capFrames = IntArray(count) { -1 }; val capNormals = FloatArray(count * 3)
        val stationPivots = FloatArray(count * 3); val capPivots = FloatArray(count * 3)
        val staticPivots = FloatArray(count * 3)
        for (i in 0 until count) { normals[i * 3 + 2] = 1f; outer[i * 3 + 2] = 1f }
        for (side in sides) for (i in side.plates.indices) {
            fun id(half: Int) = nativeIndices[side.plateIds[half]]
            val body = id(i); val at = body * 11
            for (axis in 0..2) { geometry[at + axis] = side.localPivots[i][axis]; geometry[at + 3 + axis] = side.localAxes[i][axis]; geometry[at + 6 + axis] = side.localNormals[i][axis]; normals[body * 3 + axis] = side.normals[i][axis]; outer[body * 3 + axis] = side.outerNormals[i][axis] }
            geometry[at + 9] = side.lengths[i]; geometry[at + 10] = 1f
            if (side.lengths[i] != 0f) check(abs(side.localAxes[i].lengthSquared() - 1) < 1e-4f &&
                abs(side.localNormals[i].lengthSquared() - 1) < 1e-4f && abs(side.localAxes[i].dot(side.localNormals[i])) < 1e-4f &&
                abs(side.directions[i].dot(side.outerNormals[i])) >= .2f) {
                "Invalid installed plate ${side.compiled.side}:$i length=${side.lengths[i]} axis=${side.localAxes[i]} normal=${side.localNormals[i]} outer=${side.outerNormals[i]}"
            }
            if (side.sources[i] >= 0 && side.sources[i] != i) {
                sources[body] = id(side.sources[i])
                for (axis in 0..2) stationPivots[body * 3 + axis] = side.localPivots[side.sources[i]][axis]
            }
            if (materialCornerCuts && side.sources[i] < 0) {
                val point = side.selected[(i + 1) / 2]!!.corner!!.point
                for (axis in 0..2) staticPivots[body * 3 + axis] = point[axis]
            }
            val half = i > 0 && i < side.plates.lastIndex
            if (half) {
                val other = if (i % 2 == 1) i + 1 else i - 1
                caps[body] = id(other)
                for (axis in 0..2) capPivots[body * 3 + axis] = side.localPivots[other][axis]
                val n = side.outerNormals[other].mult(side.signs[i])
                for (axis in 0..2) capNormals[body * 3 + axis] = n[axis]
            }
            for (cut in 0..2) {
                if (cut == 1 && half && side.supported[(i + 1) / 2] && !materialCornerCuts || cut == 2 && !half) continue
                val other = if (i % 2 == 1) i + 1 else i - 1
                val left = when (cut) { 0 -> side.outerLeft[i]; 1 -> if (half && side.supported[(i + 1) / 2]) (i + 1) / 2 * 2 - 1 else side.endLeft[i]; else -> side.outerLeft[other] }
                val right = when (cut) { 0 -> side.outerRight[i]; 1 -> if (half && side.supported[(i + 1) / 2]) (i + 1) / 2 * 2 else side.endRight[i]; else -> side.outerRight[other] }
                val slot = body * 3 + cut; previous[slot] = id(left); next[slot] = id(right)
                for (axis in 0..2) { previousAxes[slot * 3 + axis] = side.localAxes[left][axis]; nextAxes[slot * 3 + axis] = side.localAxes[right][axis] }
            }
        }
        // These setters validate against the currently installed extension.
        // Retire the previous chart before installing the new normals/axes;
        // no solve or contact-cache update occurs between these calls. The new
        // geometry is still validated against both new endpoint planes.
        rows.setExtensibleContacts(floatArrayOf())
        rows.setStationNormals(normals); rows.setOuterNormals(outer); rows.setExtensibleContacts(geometry)
        rows.setMovingStations(sources, stationPivots); rows.setSharedCutNormals(previous, previousAxes, next, nextAxes)
        if (materialCornerCuts) rows.setStationFrames(IntArray(count) { -1 }, FloatArray(count * 3), staticPivots)
        rows.setIntervalCaps(caps, capPivots, capFrames, capNormals)
        rows.commit()
        val restoreInstalled = sides.map { it.installationCheckpoint() }
        try { sides.forEachIndexed { i, side -> side.installSurfaces(skins[i]) } }
        catch (failure: Throwable) { restoreInstalled.forEach { it() }; throw failure }
        sides.forEach { it.publishSurfaces() }
    }

    fun suspend() { native?.close(); native = null }
    /** The same installed-surface derivative used by normal/friction reactions;
     * querying it never integrates or changes material body velocity. */
    fun surfaceVelocity(body: PhysicsRigidBody, point: Vector3f): Vector3f {
        check(!closed)
        val participant = participantIds[body] ?: error("Surface body belongs to another mechanism")
        return checkNotNull(native) { "Surface query requires a prepared native mechanism" }.surfaceVelocity(participant, point)
    }
    /** Called only after the old session closed and before the new world steps. */
    fun rebind(space: PhysicsSoftSpace) { check(!closed && native == null); this.space = space }
    class PreparationFailure(cause: Throwable) : IllegalStateException("Tracked preparation rejected: ${cause.message}", cause)
    fun reset() { check(!closed); suspend(); sides.forEach { it.reset() } }
    override fun close() { if (!closed) { suspend(); closed = true } }
    fun mechanicalEnergy(): Double = energyComponents().sum()
    internal data class SolveEvidence(val participants: List<PhysicsRigidBody>, val coefficients: FloatArray,
                                      val rowImpulses: DoubleArray, val contactImpulses: DoubleArray,
                                      val pathRows: IntArray)
    /** Read-only copies for independent test-side work reconstruction. */
    internal fun solveEvidence(): SolveEvidence {
        val rows = native ?: error("No native solve prepared")
        return SolveEvidence(participants.toList(), solveCoefficients.copyOf(), rows.impulsesDouble(), rows.contactImpulsesDouble(), pathRows.copyOf())
    }
    internal fun pathState(): List<String> = sides.map { side ->
            "${side.compiled.side} rest=${side.restLength} path=${side.plates.indices.sumOf { side.pathSection(it).length.toDouble() }} lengths=${side.lengths.contentToString()} " +
            "caps=${side.plates.indices.map { i -> if (i == 0 || i == side.plates.lastIndex) abs(side.lengths[i]) else { val other = if (i % 2 == 1) i + 1 else i - 1; min(abs(side.lengths[i]), abs(side.outerPoint(other).subtract(side.outerPoint(i)).dot(side.outerNormals[other]) / side.directions[i].dot(side.outerNormals[other]))) } }} " +
            "supported=${side.supported.contentToString()} sources=${side.sources.contentToString()}"
    }
    fun energyComponents(): DoubleArray {
        val gravity = space.getGravity(null)
        val result = DoubleArray(5)
        result[0] = bodies.sumOf { body ->
            val s = NativeConstraintRows.bodyState(body)
            val x=s[3]; val y=s[4]; val z=s[5]; val w=s[6]
            val scale=2.0/(x*x+y*y+z*z+w*w)
            val columns = arrayOf(
                doubleArrayOf(1-scale*(y*y+z*z),scale*(x*y+z*w),scale*(x*z-y*w)),
                doubleArrayOf(scale*(x*y-z*w),1-scale*(x*x+z*z),scale*(y*z+x*w)),
                doubleArrayOf(scale*(x*z+y*w),scale*(y*z-x*w),1-scale*(x*x+y*y)))
            val translation=(0..2).sumOf { .5*s[7+it]*s[7+it]/s[13] }
            val spin=(0..2).sumOf { local ->
                val omega=(0..2).sumOf { axis -> columns[local][axis]*s[10+axis] }
                .5*omega*omega/s[14+local]
            }
            translation+spin-(0..2).sumOf { gravity[it].toDouble()*s[it]/s[13] }
        }
        for (side in sides) {
            val frame = hull.getPhysicsRotation(null).toRotationMatrix()
            for ((wheel, body) in side.wheels) if (wheel.isSuspended) {
                val target = hull.getPhysicsLocation(null).add(frame.mult(wheel.bindCenter.bullet(), Vector3f()))
                val travel = body.getPhysicsLocation(null).subtract(target).dot(frame.mult(Vector3f.UNIT_Y, Vector3f())).toDouble()
                result[1] += TrackedImplicitSuspension.energy(wheel.suspension, travel)
            }
            val pins = side.currentPins()
            for (half in side.plates.indices) {
                val error = pins[side.outerPin[half]].point.subtract(side.outerPoint(half).vec())
                result[2] += .5 * CAPTURE_K * error.lengthSqr()
            }
            val directions = side.plates.indices.map { side.direction(it) }
            val path = side.plates.indices.sumOf { side.pathSection(it).length.toDouble() }
            val stretch = max(0.0, path - (side.restLength ?: path.toFloat()))
            result[3] += .5 * PATH_K * stretch * stretch
            for (interval in 1 until side.count) if (side.supported[interval]) {
                val u = directions[2 * interval - 1]; val v = directions[2 * interval]
                val angle = atan2(frame.mult(Vector3f.UNIT_X, Vector3f()).dot(u.cross(v)), u.dot(v)).toDouble()
                result[4] += .5 * BEND_K * angle * angle
            }
        }
        return result
    }

    data class Audit(val workErrorJ: Double, val linearImpulseErrorNs: Double, val angularImpulseErrorNms: Double,
                     val legacyFloatWorkErrorJ: Double)
    fun audit(): Audit {
        val rows = native ?: error("No native solve prepared")
        val work = rows.solveWork(); val physical = rows.physicalWork(); val impulse = rows.momentumAudit()
        return Audit(abs(rows.preciseWork()[4]), impulse[0], impulse[1],
            abs(physical[0].toDouble() + physical[1] + physical[2] - work[3]))
    }
    internal fun contactRows(): FloatArray = native?.contactRows() ?: floatArrayOf()
    internal fun physicalWork(): FloatArray = checkNotNull(native).physicalWork()
    internal fun contactSolveState(): DoubleArray = checkNotNull(native).contactSolveState()
    internal fun rowEquations(): List<DoubleArray> {
        val evidence=solveEvidence()
        val states=participants.map(NativeConstraintRows::bodyState)
        return (0 until evidence.coefficients.size/(participants.size*6)).map { row ->
            var speed=0.0
            for (i in participants.indices) for (axis in 0..5)
                speed+=evidence.coefficients[(row*participants.size+i)*6+axis]*states[i][7+axis]
            doubleArrayOf(speed,evidence.rowImpulses[participants.size*6+row],
                boundsBuffer[row*3].toDouble(),complianceBuffer[row].toDouble())
        }
    }
    internal data class SuspensionObservation(val body: PhysicsRigidBody, val travel: Double, val rate: Double,
        val stiffness: Double, val compressionDamping: Double, val reboundDamping: Double)
    internal fun suspensionObservations(): List<SuspensionObservation> {
        val frame = hull.getPhysicsRotation(null).toRotationMatrix()
        val axis = frame.mult(Vector3f.UNIT_Y,Vector3f())
        return sides.flatMap { side -> side.wheels.filter { it.first.isSuspended }.map { (wheel,body) ->
            val lever=body.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null))
            val target=frame.mult(wheel.bindCenter.bullet(),Vector3f())
            val rate=body.getLinearVelocity(null).subtract(hull.getLinearVelocity(null))
                .subtractLocal(hull.getAngularVelocity(null).cross(lever)).dot(axis)
            SuspensionObservation(body,lever.subtract(target).dot(axis).toDouble(),rate.toDouble(),
                wheel.suspension.stiffnessNPerM,wheel.suspension.compressionDampingNsPerM,wheel.suspension.reboundDampingNsPerM)
        } }
    }
    internal data class CaptureObservation(val side: TrackedSide, val first: Int, val error: Vector3f,
        val rate: Vector3f)
    /** True live tangent residual and the installed row's velocity derivative. */
    internal fun captureObservations(): List<CaptureObservation> {
        val velocities = participants.map { it.getLinearVelocity(null) to it.getAngularVelocity(null) }
        return sides.flatMap { side ->
            val pins = side.currentPins()
            side.plates.indices.map { half ->
                val rate = Vector3f()
                for (axis in 0..2) {
                    val row = side.captureRows[half] + axis
                    var speed = 0.0
                    for ((i, motion) in velocities.withIndex()) {
                        val at = (row * participants.size + i) * 6
                        for (component in 0..2) speed += solveCoefficients[at + component].toDouble() * motion.first[component] +
                            solveCoefficients[at + component + 3].toDouble() * motion.second[component]
                    }
                    rate[axis] = speed.toFloat()
                }
                CaptureObservation(side.compiled.side, side.originalIndices[half],
                    pins[side.outerPin[half]].point.bullet().subtract(side.outerPoint(half)), rate)
            }
        }
    }
    internal data class SupportObservation(val side: TrackedSide, val first: Int, val sequence: Long,
        val supported: Boolean, val chordClearanceM: Float, val firstSeparationM: Float,
        val secondSeparationM: Float, val firstCaptureErrorM: Float, val secondCaptureErrorM: Float)
    /** Installed-shape evidence is separate from the desired fold or chord.
     * No candidate geometry, support state or rigid-body data is changed. */
    internal fun supportObservations(): List<SupportObservation> {
        val rows = checkNotNull(native)
        return sides.flatMap { side -> (1 until side.count).mapNotNull { interval ->
            val decision = side.selected[interval] ?: return@mapNotNull null
            val corner = decision.corner ?: return@mapNotNull null
            val first = 2 * interval - 1; val second = first + 1
            val pins = side.currentPins()
            SupportObservation(side.compiled.side, side.originalIndices[first], decision.sequence, decision.supported,
                corner.clearance,
                rows.pointSeparation(nativeIndices[side.plateIds[first]], corner.terrainPoint, corner.collisionRadius),
                rows.pointSeparation(nativeIndices[side.plateIds[second]], corner.terrainPoint, corner.collisionRadius),
                side.outerPoint(first).distance(pins[side.outerPin[first]].point.bullet()),
                side.outerPoint(second).distance(pins[side.outerPin[second]].point.bullet()))
        } }
    }
    companion object {
        private const val PATH_K = 10_000_000f
        private const val PATH_C = 5_000f
        private const val BEND_K = 10_000f
        private const val BEND_C = 100f
        // Finite attachment stiffness resolves the pressure split between the
        // captured tangent and its coincident unilateral wheel contact. Keep
        // the actual endpoint error under the same geometric acceptance gate.
        private const val CAPTURE_K = 1_152_000_000f
        private const val CAPTURE_C = 19_200_000f
        private fun unit(axis: Int) = Vector3f().also { it[axis] = 1f }
        private fun bias(error: Float, dt: Float) = (-.2f * error / dt).coerceIn(-.2f, .2f)
        private fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
        private fun Vec3.bullet() = Vector3f(x.toFloat(), y.toFloat(), z.toFloat())
    }
}
