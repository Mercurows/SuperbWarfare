package com.atsuishio.superbwarfare.physics.tracked

import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.HullCollisionShape
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.EmptyShape
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.joints.Point2PointJoint
import com.jme3.bullet.joints.motors.MotorParam
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import kotlin.math.*

/** Native shape updates shared by production and the native regression.
 * Incline extension changes one body's collider, never its native pose or mass.
 * The slider and end hinges remain Bullet constraints throughout. */
internal class TrackedContinuousBelt(
    private val side: CompiledTrackSide,
    private val bodies: List<PhysicsRigidBody>,
    private val wheels: Map<Int, PhysicsRigidBody>,
    private val chassis: PhysicsRigidBody,
    private val nativeEndpoints: Boolean = false,
    private val terrainCorners: (Vector3f, Vector3f, Vector3f, Vector3f, Float, Float) -> List<TrackedTerrainSurface.Corner>,
) : AutoCloseable {
    private val space = bodies.first().collisionSpace as PhysicsSpace
    private val run = side.physicalRuns.single()
    private data class Surface(val center: Vec3, val rotation: Quaternion, val length: Double)
    private data class Incline(val index: Int, val shape: CompoundCollisionShape,
                               var skin: CollisionShape, var length: Double,
                               var skinLength: Double = Double.NaN,
                               var surfaces: List<Surface> = emptyList(),
                               var startShear: Double = Double.NaN, var endShear: Double = Double.NaN)
    private val inclines = arrayListOf<Incline>()
    private val lengths = run.links.map { it.halfExtents.z * 2 }.toMutableList()
    private val anchors = run.externals.filter { it.tangentWheel != null }
    private val anchorJoints = HashMap<Int, New6Dof>()
    private val captureJoints = HashMap<Int, New6Dof>()
    private val foldJoints = HashMap<Int, New6Dof>()
    private val foldPins = HashMap<Int, Point2PointJoint>()
    private var targetJunctions = emptyMap<Int, Vector3f>()
    private val supportedCorners = HashMap<Int, TrackedTerrainSurface.Corner>()
    private val engagements = HashMap<Int, TrackedFoldEngagement>()
    private val foldDecisions = HashMap<Int, TrackedFoldEngagement.Decision>()
    private val targetGeometry = HashMap<Int, TrackedFoldGeometry.Result>()
    private var travelDirection = 1
    private val emptySkin = EmptyShape(false)
    private val nativeStarts = HashMap<Int, Vec3>()
    private val nativeEnds = HashMap<Int, Vec3>()
    private val nativeCenters = HashMap<Int, Vec3>()
    private val nativeCaptures = HashMap<Int, Vec3>()
    private var nativeJunctions: (() -> Map<Int, Vector3f>)? = null

    private fun junctions(): Map<Int, Vector3f> {
        nativeJunctions?.let { return it() }
        val origin = chassis.getPhysicsLocation(null)
        val rotation = chassis.getPhysicsRotation(null).toRotationMatrix()
        val inverse = rotation.invert(null)
        val envelope = requireNotNull(side.envelope)
        val order = TrackedSplitRunGeometry.wheelOrder(envelope)
        val layout = TrackedTangentGeometry.lower(order.map { index ->
            val wheel = side.wheels.single { it.index == index }
            val c = inverse.mult(wheels.getValue(index).getPhysicsLocation(null).subtract(origin), Vector3f())
            TrackedTangentGeometry.Circle(Vec3(c.x.toDouble(), c.y.toDouble(), c.z.toDouble()),
                wheel.radius + side.belt.halfThicknessM)
        })
        val roads = order.subList(1, order.lastIndex)
        return roads.zip(layout.junctions.map { rotation.mult(it.bullet(), Vector3f()).addLocal(origin) }).toMap()
    }

    fun attachTangentJoint(link: Int, joint: New6Dof) {
        check(anchors.any { it.link == link })
        anchorJoints[link] = joint
        // Extensible material still transmits longitudinal force. An unresisted
        // slider lets the contact drive collapse the pair into its fold.
        val plate = run.links[link]
        if (link > 0 && link < run.links.lastIndex) {
            // The body origin is captured to its wheel tangent. Material
            // length changes at the fold, without an axial spring/slider row.
            joint.enableSpring(2, false)
            return
        }
        val stiffness = plate.massKg * 9.81 / (plate.halfExtents.z * 2) * 40
        joint.enableSpring(2, true)
        joint.setStiffness(2, stiffness.toFloat(), false)
        joint.setDamping(2, (2 * sqrt(stiffness * plate.massKg / 2)).toFloat(), false)
    }
    fun attachCaptureJoint(link: Int, joint: New6Dof) {
        check(anchors.any { it.link == link })
        captureJoints[link] = joint
        for (axis in 0..2) joint.set(MotorParam.StopErp, axis, .5f)
    }
    private data class FixedSpan(val id: String, val center: Vec3, val rotation: Quaternion, val length: Double)
    private val fixedReturn: List<FixedSpan> = buildList {
        fun wrap(index: Int) {
            val center = side.envelope!!.wheelCenters.getValue(index)
            side.envelope.wraps.getValue(index).forEachIndexed { i, chord ->
                val at = Vec3(side.belt.centerPlaneX, center.y + chord.center.y, center.z + chord.center.z)
                val half = chord.pitchRad * .5
                add(FixedSpan("wrap_${index}_$i", at,
                    Quaternion(sin(half).toFloat(), 0f, 0f, cos(half).toFloat()), chord.halfLengthM * 2))
            }
        }
        wrap(side.envelope!!.rear.endWheel)
        val top = side.envelope.top
        val delta = top.end.subtract(top.start)
        val angle = atan2(-delta.y, delta.z)
        add(FixedSpan("top", top.start.add(top.end).scale(.5),
            Quaternion(sin(angle / 2).toFloat(), 0f, 0f, cos(angle / 2).toFloat()), delta.length()))
        wrap(side.envelope.front.startWheel)
    }

    init {
        try {
            configureNativeBelt()
        } catch (failure: Throwable) {
            // The owner receives this object only after construction returns.
            // Roll back private fold pins even if a later shape/update fails.
            try { close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    private fun configureNativeBelt() {
        if (nativeEndpoints) {
            for ((i, link) in run.links.withIndex()) {
                val shape = CompoundCollisionShape(1).also { it.addChildShape(emptySkin) }
                inclines += Incline(i, shape, emptySkin, lengths[i], surfaces = listOf(Surface(link.shapeCenter, Quaternion(), lengths[i])))
            }
            return
        }
        // Native velocity constraints close the pins; no pose projection.
        val internal = (bodies.first().collisionSpace as PhysicsSpace).jointList
            .filter { it.bodyA in bodies && it.bodyB in bodies }
            .filterIsInstance<New6Dof>()
        check(internal.size == run.hinges.size) { "continuous belt must configure every physical pin: ${internal.size}/${run.hinges.size}" }
        for (h in run.hinges.filter { it.variableEnds }) {
            val joint = internal.single { it.bodyA === bodies[h.previous] && it.bodyB === bodies[h.next] }
            // Both changing ends follow the same wheel tangent. Origin-based
            // duplicate rows have the wrong lever arms for those endpoints.
            for (axis in 0..2) {
                joint.set(MotorParam.LowerLimit, axis, 1f)
                joint.set(MotorParam.UpperLimit, axis, -1f)
            }
        }
        for (h in run.hinges.filter { !it.variableEnds && it.previous > 0 &&
            it.previous < run.links.lastIndex && it.next == it.previous + 1 })
            foldJoints[h.previous] = internal.single { it.bodyA === bodies[h.previous] && it.bodyB === bodies[h.next] }
        for ((i, joint) in foldJoints) {
            for (axis in 0..2) {
                joint.set(MotorParam.LowerLimit, axis, 1f)
                joint.set(MotorParam.UpperLimit, axis, -1f)
            }
            // Spring2 23.2.0 cannot safely move both pivots. The physical fold
            // uses a native point joint with working A/B setters and bounded
            // impulse; the existing joint retains only planar angular rows.
            val pin = Point2PointJoint(bodies[i], bodies[i + 1], localEnd(i).bullet(), localStart(i + 1).bullet())
            foldPins[i] = pin
            pin.setCollisionBetweenLinkedBodies(false)
            pin.tau = .2f
            pin.impulseClamp = ((run.links[i].massKg + run.links[i + 1].massKg) * 9.81 / 240).toFloat()
            space.addJoint(pin)
        }
        for (joint in internal) for (axis in 0..2) {
            joint.set(MotorParam.StopErp, axis, .5f)
            joint.set(MotorParam.StopCfm, axis, 0f)
        }
        run.links.forEachIndexed { i, link ->
            if (link.stretchDirection != 0) {
                val skin = HullCollisionShape(TrackedPlateProfile.vertices(link.halfExtents.x,
                    link.halfExtents.y, lengths[i], 0.0, 0.0).map { it.bullet() }).apply { margin = .0001f }
                val compound = CompoundCollisionShape(1)
                compound.addChildShape(skin, link.shapeCenter.bullet())
                bodies[i].collisionShape = compound
                inclines += Incline(i, compound, skin, lengths[i])
                updateInertia(i, lengths[i])
            }
        }
        TrackedBeltSolver.acquire(space, this)
        update()
    }

    override fun close() {
        for (pin in foldPins.values) {
            if (pin.physicsSpace != null) space.removeJoint(pin)
            pin.destroy()
        }
        foldPins.clear()
        TrackedBeltSolver.release(space, this)
    }

    fun update(solveFoldSupport: Boolean = true, stepSeconds: Float = 1f / 240f, requestedSpeed: Double = 0.0) {
        if (nativeEndpoints) return
        // Only the pre-solver hook may alter physics. Snapshot/post-solve calls
        // publish the installed collider, never a new un-solved shape or row.
        if (!solveFoldSupport) return
        targetJunctions = junctions()
        updateFoldLimits(stepSeconds, requestedSpeed)
        for (incline in inclines) {
            val i = incline.index
            val link = run.links[i]
            val anchor = anchors.single { it.link == i }
            val wheel = side.wheels.single { it.index == anchor.tangentWheel }
            val center = wheels.getValue(wheel.index).getPhysicsLocation(null)
            val world = targetJunctions.getValue(wheel.index)
            val inverse = bodies[i].getPhysicsRotation(null).inverse().toRotationMatrix()
            val local = inverse.mult(
                world.subtract(bodies[i].getPhysicsLocation(null)), Vector3f())
            anchorJoints[i]?.takeIf { i == 0 || i == run.links.lastIndex }?.let { joint ->
                // The axial row retains a zero wheel-spin lever. The separate
                // capture joint follows the current plate endpoint below.
                val radial = inverse.mult(center.subtract(world), Vector3f())
                joint.setEquilibriumPoint(2, radial.z)
                val rest = link.halfExtents.z * 2
                val lower = link.stretchDirection * (link.minLengthM - rest)
                val upper = link.stretchDirection * (link.maxLengthM - rest)
                joint.set(MotorParam.LowerLimit, 2, radial.z + min(lower, upper).toFloat())
                joint.set(MotorParam.UpperLimit, 2, radial.z + max(lower, upper).toFloat())
            }
            val bottom = i > 0 && i < run.links.lastIndex
            // Collider extents are installed before the native solve. Predict
            // the incline's free axial travel at the same physical endpoint;
            // otherwise a fast landing leaves a whole-substep material gap.
            val relative = if (bottom) 0f else {
                val at = world.subtract(bodies[i].getPhysicsLocation(null))
                val velocity = wheels.getValue(wheel.index).getLinearVelocity(null)
                    .subtract(bodies[i].getLinearVelocity(null))
                    .subtractLocal(bodies[i].getAngularVelocity(null).cross(at, Vector3f()))
                inverse.mult(velocity, Vector3f()).z * stepSeconds
            }
            val projected = ((local.z + relative) * link.stretchDirection).toDouble().coerceIn(link.minLengthM, link.maxLengthM)
            val length = if (bottom) lengths[i] else projected
            if (!bottom) lengths[i] = length
            captureJoints[i]?.let { joint ->
                // Libbulletjme 23.2.0's setPivotInB really changes frame B.
                // Frame A stays at the locked-spin wheel centre, so changing
                // length cannot leave an obsolete plate-side moment arm.
                joint.setPivotInB(if (bottom) Vector3f() else Vector3f(0f, 0f, (link.stretchDirection * length).toFloat()))
                val offset = wheels.getValue(wheel.index).getPhysicsRotation(null).inverse().toRotationMatrix()
                    .mult(world.subtract(center), Vector3f())
                for (axis in 0..if (bottom) 2 else 1) {
                    val value = when (axis) { 0 -> offset.x; 1 -> offset.y; else -> offset.z }
                    // Spring2's exactly locked row assumes zero displacement.
                    // A nonzero wheel-tangent offset needs distinct bounds.
                    val fold = if (i % 2 == 1) i else i - 1
                    val tolerance = if (axis == 0) 0f else if (fold in supportedCorners) .00005f else .0005f
                    joint.set(MotorParam.LowerLimit, axis, value - tolerance)
                    joint.set(MotorParam.UpperLimit, axis, value + tolerance)
                }
            }
            // The bodies carry fixed material mass and material inertia. A
            // vanishing collision span must not create infinite inverse inertia
            // or change angular kinetic energy on every geometry refresh.
        }
        // Read every solved direction before building any skin; each joint uses
        // the same bisector on both sides, without averaging physical endpoints.
        val directions = bodies.map { it.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f()) }
        for (plate in inclines) {
            val i = plate.index
            fun shear(neighbor: Int): Double {
                val inverse = chassis.getPhysicsRotation(null).inverse().toRotationMatrix()
                val a = inverse.mult(directions[i], Vector3f()); val b = inverse.mult(directions[neighbor], Vector3f())
                return TrackedPlateProfile.shear(a.vec(), b.vec())
            }
            // Fixed wrap chords keep their existing guide endpoint; road-wheel
            // joins and the actual interval fold receive matching mitred faces.
            val previous = (i - 1 downTo 0).firstOrNull { lengths[it] > 0.0 }
            val next = (i + 1..run.links.lastIndex).firstOrNull { lengths[it] > 0.0 }
            val start = previous?.let { shear(it) } ?: 0.0
            val end = next?.let { shear(it) } ?: 0.0
            updateSurface(plate, start, end)
            plate.length = lengths[i]
        }
    }

    /** A traction impulse is not evidence of an obstacle. Only terrain above
     * the straight interval's lower face may release its angular fold row. */
    private fun updateFoldLimits(stepSeconds: Float, requestedSpeed: Double) {
        val axle = chassis.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X, Vector3f())
        val up = chassis.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y, Vector3f())
        val forward = TrackedVehicleFrame.worldForward(chassis.getPhysicsRotation(null).toRotationMatrix())
        val measured = if (chassis.isDynamic) chassis.getLinearVelocity(null).dot(forward) else 0f
        val motion = if (abs(requestedSpeed) > .02) requestedSpeed else if (abs(measured) > .5f) measured.toDouble() else 0.0
        if (abs(motion) > .02) travelDirection = if (motion > 0) 1 else -1
        for ((i, joint) in foldJoints) {
            val a = targetJunctions.getValue(anchors.single { it.link == i }.tangentWheel!!)
            val b = targetJunctions.getValue(anchors.single { it.link == i + 1 }.tangentWheel!!)
            val delta = b.subtract(a)
            val normal = delta.cross(axle, Vector3f()).normalize()
            if (normal.dot(up) < 0f) normal.negateLocal()
            val velocity = min(bodies[i].getLinearVelocity(null).dot(normal), bodies[i + 1].getLinearVelocity(null).dot(normal))
            val anticipation = max(.003f, -velocity * stepSeconds + .003f)
            val candidates = terrainCorners(a, b, normal, axle, (side.belt.widthM / 2).toFloat(),
                side.belt.halfThicknessM.toFloat())
            val direction = delta.dot(forward) * travelDirection > 0
            val decision = engagements.getOrPut(i) { TrackedFoldEngagement() }.advance(
                candidates.filter { it.convex }, direction, -anticipation, -anticipation - .006f)
            foldDecisions[i] = decision
            val corner = decision.corner.takeIf { decision.supported }
            val blocked = corner != null
            if (blocked) supportedCorners[i] = corner!! else supportedCorners.remove(i)
            val target = if (blocked) corner!!.point else
                if ((b.subtract(a).dot(forward) * travelDirection) > 0) b else a
            targetGeometry[i] = TrackedFoldGeometry.solve(a.vec(), b.vec(), corner?.point?.vec(), axle.vec(),
                direction, run.links[i].maxLengthM, run.links[i + 1].maxLengthM,
                run.hinges.single { it.previous == i && it.next == i + 1 }.halfAngleRad)
            val collapsed = if (blocked) -1 else if (target === a) i else i + 1
            val collinear = abs(joint.getAngles(null).x) < .001f
            val current = point(i, localEnd(i)).subtract(a).dot(forward)
            val wanted = target.subtract(a).dot(forward)
            val longitudinal = if (collinear) wanted else current +
                (wanted - current).coerceIn(-2f * stepSeconds, 2f * stepSeconds)
            val desired = listOf(i, i + 1).map { index ->
                val direction = bodies[index].getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z, Vector3f())
                val denominator = direction.dot(forward) * run.links[index].stretchDirection
                val distance = a.subtract(bodies[index].getPhysicsLocation(null)).dot(forward) + longitudinal
                if (index == collapsed && abs(longitudinal - wanted) < .0005f) return@map 0.0
                if (abs(denominator) > .2f) (distance / denominator).toDouble().coerceIn(0.0, run.links[index].maxLengthM)
                else lengths[index]
            }
            // Limit the shared fold coordinate, never each length separately:
            // suspension motion changes the chord even during fold migration.
            // Both actual material endpoints must use the same current station.
            for ((index, length) in listOf(i, i + 1).zip(desired)) lengths[index] =
                if (length < .0005) 0.0 else length
            foldPins[i]?.let { pin ->
                pin.setPivotInA(localEnd(i).bullet())
                pin.setPivotInB(localStart(i + 1).bullet())
                // The fold also carries the two wheel/suspension loads. A cap
                // based only on plate weight lets a loaded pin separate.
                val support = listOf(i, i + 1).sumOf { index ->
                    side.wheels.single { it.index == anchors.single { anchor -> anchor.link == index }.tangentWheel }
                        .suspension.maxForceN
                }
                pin.impulseClamp = ((support + (run.links[i].massKg + run.links[i + 1].massKg) * 9.81) * stepSeconds).toFloat()
            }
            // Straightening uses a bounded motor until the solved halves are
            // nearly collinear. A sudden zero angular limit would launch a
            // loaded mechanism after it leaves a corner.
            val angle = joint.getAngles(null).x
            val straight = !blocked && abs(angle) < .001f
            val limit = if (straight) 0f else run.hinges.single { it.previous == i && it.next == i + 1 }.halfAngleRad.toFloat()
            joint.set(MotorParam.LowerLimit, 3, -limit)
            joint.set(MotorParam.UpperLimit, 3, limit)
            val motor = joint.getRotationMotor(0)
            motor.setMotorEnabled(!blocked && !straight)
            if (!blocked && !straight) {
                joint.set(MotorParam.MaxMotorForce, 3, ((run.links[i].massKg + run.links[i + 1].massKg) * 2).toFloat())
                joint.set(MotorParam.TargetVelocity, 3, (-angle * 8f).coerceIn(-1f, 1f))
            }
        }
    }

    /** Each native plate has exactly one straight collision surface. */
    private fun updateSurface(part: Incline, startShear: Double, endShear: Double) {
        val i = part.index
        val length = lengths[i]
        val link = run.links[i]
        if (length == 0.0) {
            if (part.skin !== emptySkin) {
                part.shape.removeChildShape(part.skin)
                part.shape.addChildShape(emptySkin)
                part.skin = emptySkin
            }
            part.surfaces = listOf(Surface(Vec3.ZERO, Quaternion(), 0.0))
            part.startShear = 0.0
            part.endShear = 0.0
            part.skinLength = Double.NaN
            return
        }
        // Preserve the same convex contact algorithm through flat and folded
        // poses. Switching shape classes at small bends discards manifolds.
        val tolerance = .00005
        val normalizedStart = startShear / length
        val normalizedEnd = endShear / length
        val rebuild = part.skin === emptySkin || !part.skinLength.isFinite() ||
            (abs(startShear - part.startShear * length / part.skinLength) * link.halfExtents.y >= tolerance ||
                abs(endShear - part.endShear * length / part.skinLength) * link.halfExtents.y >= tolerance)
        if (!rebuild && abs(length - part.skinLength) < tolerance) return
        if (rebuild) {
            val skin = HullCollisionShape(TrackedPlateProfile.vertices(link.halfExtents.x,
                link.halfExtents.y, 1.0, normalizedStart, normalizedEnd).map { it.bullet() }).apply { margin = .0001f }
            part.shape.removeChildShape(part.skin)
            part.shape.addChildShape(skin, localCenter(i).bullet())
            part.skin = skin
            part.startShear = startShear
            part.endShear = endShear
        } else {
            part.startShear *= length / part.skinLength
            part.endShear *= length / part.skinLength
        }
        part.skin.setScale(Vector3f(1f, 1f, length.toFloat()))
        part.shape.setChildTransform(part.skin, com.jme3.math.Transform(localCenter(i).bullet(), Quaternion()))
        part.surfaces = listOf(Surface(localCenter(i), Quaternion(), length))
        part.skinLength = length
    }

    private fun updateInertia(i: Int, length: Double) {
        val link = run.links[i]
        val offset = if (link.stretchDirection != 0) length / 2 else 0.0
        val x = link.halfExtents.x * 2; val y = link.halfExtents.y * 2
        val scale = run.inertiaScale
        bodies[i].setInverseInertiaLocal(Vector3f(
            (1 / (link.massKg * ((y*y + length*length) / 12 + offset*offset) * scale)).toFloat(),
            (1 / (link.massKg * ((x*x + length*length) / 12 + offset*offset) * scale)).toFloat(),
            (12 / (link.massKg * (x*x + y*y) * scale)).toFloat()))
    }

    fun length(index: Int): Double = lengths[index]
    fun useNativeJunctions(source: () -> Map<Int, Vector3f>) { check(nativeEndpoints); nativeJunctions = source }
    fun publishNativeSurface(index: Int, length: Double, center: Vec3, rotation: Quaternion,
                             start: Vec3, end: Vec3, startShear: Double, endShear: Double, capture: Vec3) {
        check(nativeEndpoints)
        lengths[index] = length
        nativeStarts[index] = start; nativeEnds[index] = end
        nativeCenters[index] = center
        nativeCaptures[index] = capture
        inclines.single { it.index == index }.apply {
            this.length = length; surfaces = listOf(Surface(center, rotation, length))
            this.startShear = startShear; this.endShear = endShear
        }
    }
    fun publishNativeFold(index: Int, decision: TrackedFoldEngagement.Decision,
                          geometry: TrackedFoldGeometry.Result) {
        check(nativeEndpoints)
        val fold = run.hinges.single { !it.variableEnds && (it.previous == index || it.next == index) }.previous
        foldDecisions[fold] = decision
        targetGeometry[fold] = geometry
    }
    fun foldDecisions(): Map<Int, TrackedFoldEngagement.Decision> = foldDecisions.toMap()
    fun targetGeometry(): Map<Int, TrackedFoldGeometry.Result> = targetGeometry.toMap()
    /** Detached values of installed endpoints and targets, only for bounded diagnostics. */
    data class FoldObservation(
        val first: Int, val sequence: Long, val change: TrackedFoldEngagement.Change,
        val edge: TrackedEdgeIdentity?, val supported: Boolean,
        val terrainCorner: Vec3?, val targetFold: Vec3?, val geometryFailure: TrackedFoldGeometry.Failure?,
        val firstLengthM: Double, val secondLengthM: Double,
        val firstOuter: Vec3, val firstFold: Vec3, val secondFold: Vec3, val secondOuter: Vec3,
        val jointGapM: Double, val firstTargetErrorM: Double?, val secondTargetErrorM: Double?,
        val kineticEnergyJ: Double,
    )

    fun observeFolds(): List<FoldObservation> = (if (nativeEndpoints) foldDecisions.keys else foldJoints.keys).sorted().map { i ->
        val decision = foldDecisions.getValue(i)
        val geometry = targetGeometry[i]
        val target = geometry?.span?.fold
        val p = point(i, localEnd(i)).vec()
        val q = point(i + 1, localStart(i + 1)).vec()
        FoldObservation(i, decision.sequence, decision.change, decision.corner?.edgeId, decision.supported,
            decision.corner?.terrainPoint?.vec(), target, geometry?.failure,
            lengths[i], lengths[i + 1], point(i, localStart(i)).vec(), p, q, point(i + 1, localEnd(i + 1)).vec(),
            p.distanceTo(q), target?.distanceTo(p), target?.distanceTo(q),
            bodies[i].kineticEnergy() + bodies[i + 1].kineticEnergy())
    }
    fun axialSpringEnergy(): Double = anchorJoints.values.filter { it.isSpringEnabled(2) }.sumOf { joint ->
        val displacement = joint.getPivotOffset(null).z - joint.get(MotorParam.Equilibrium, 2)
        .5 * joint.get(MotorParam.Stiffness, 2) * displacement * displacement
    }
    fun capturedEnd(index: Int): Vec3 = nativeCaptures[index] ?: if (index > 0 && index < run.links.lastIndex) Vec3.ZERO
        else if (run.links[index].stretchDirection > 0) localEnd(index) else localStart(index)
    fun maxInclineLengthChangeM(): Double = inclines.maxOf {
        if (it.index == 0 || it.index == run.links.lastIndex)
            abs(lengths[it.index] - run.links[it.index].halfExtents.z * 2) else 0.0
    }
    fun localCenter(index: Int): Vec3 = nativeCenters[index] ?: Vec3(0.0, 0.0, run.links[index].stretchDirection * lengths[index] / 2)
    fun localStart(index: Int): Vec3 = nativeStarts[index] ?: when (run.links[index].stretchDirection) {
        1 -> Vec3.ZERO
        -1 -> Vec3(0.0, 0.0, -lengths[index])
        else -> run.links[index].startPin
    }
    fun localEnd(index: Int): Vec3 = nativeEnds[index] ?: when (run.links[index].stretchDirection) {
        1 -> Vec3(0.0, 0.0, lengths[index])
        -1 -> Vec3.ZERO
        else -> run.links[index].endPin
    }
    fun point(index: Int, p: Vec3): Vector3f = bodies[index].getPhysicsLocation(null).add(
        bodies[index].getPhysicsRotation(null).toRotationMatrix().mult(p.bullet(), Vector3f()))

    /** Ordered physical spans, including the fixed guide arcs; endpoints are
     * not averaged so the renderer cannot conceal a disconnected joint. */
    fun renderSegments(hull: PhysicsRigidBody): List<TrackedBeltRenderSegment> {
        val inverse = hull.getPhysicsRotation(null).inverse()
        val matrix = inverse.toRotationMatrix()
        val origin = hull.getPhysicsLocation(null)
        val locations = bodies.map { it.getPhysicsLocation(null) }
        val rotations = bodies.map { it.getPhysicsRotation(null) }
        val matrices = rotations.map { it.toRotationMatrix() }
        val out = arrayListOf<TrackedBeltRenderSegment>()
        fun append(id: String, index: Int, local: Vec3, length: Double, turn: Quaternion = Quaternion(),
                   startShear: Double = 0.0, endShear: Double = 0.0) {
            val q = rotations[index]
            val center = matrix.mult(locations[index].add(
                matrices[index].mult(local.bullet(), Vector3f())).subtract(origin), Vector3f())
            val rotation = inverse.mult(q).mult(turn)
            out += TrackedBeltRenderSegment(id, center.x.toDouble(), center.y.toDouble(), center.z.toDouble(),
                rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble(), length,
                startShear = startShear, endShear = endShear)
        }
        for (part in inclines) for ((j, span) in part.surfaces.withIndex())
            append("span_${part.index}_$j", part.index, span.center, span.length, span.rotation, part.startShear, part.endShear)
        for (span in fixedReturn) out += TrackedBeltRenderSegment(span.id, span.center.x, span.center.y, span.center.z,
            span.rotation.x.toDouble(), span.rotation.y.toDouble(), span.rotation.z.toDouble(), span.rotation.w.toDouble(), span.length)
        return out
    }

    /** All joints, including inclined-body sliders, measured against actual
     * collider ends. The allowed slider travel is not subtracted from a hole. */
    fun jointGapsM(): List<Double> {
        val origins = bodies.map { it.getPhysicsLocation(null) }
        val rotations = bodies.map { it.getPhysicsRotation(null).toRotationMatrix() }
        fun currentPoint(i: Int, local: Vec3) = origins[i].add(rotations[i].mult(local.bullet(), Vector3f()))
        val joins = (0 until bodies.lastIndex).map { i ->
            currentPoint(i, localEnd(i)).distance(currentPoint(i + 1, localStart(i + 1))).toDouble()
        }
        val hullRotation = chassis.getPhysicsRotation(null).toRotationMatrix()
        val hullOrigin = chassis.getPhysicsLocation(null)
        return joins + listOf(0, bodies.lastIndex).map { i ->
            val plan = run.externals.single { it.link == i && it.plan.name.contains("fixed_guide") }.plan
            currentPoint(i, Vec3.ZERO).distance(hullRotation.mult(plan.frameInA.origin.bullet(), Vector3f()).addLocal(hullOrigin)).toDouble()
        }
    }
    fun worstGapM(): Double = jointGapsM().maxOrNull() ?: 0.0
    fun tangentErrorsM(): Map<Int, Double> {
        val targets = junctions()
        return anchors.associate { anchor ->
            val wheel = side.wheels.single { it.index == anchor.tangentWheel }
            val target = targets.getValue(wheel.index)
            val i = anchor.link
            i to point(i, capturedEnd(i))
                .distance(target).toDouble()
        }
    }
    fun inclineDiagnostics(): String = inclines.joinToString { incline ->
        val i = incline.index
        val link = run.links[i]
        "$i length=${lengths[i]} limits=${link.minLengthM}..${link.maxLengthM} anchor=${anchorJoints[i]?.getPivotOffset(null)}"
    }

    fun lateralM(hull: PhysicsRigidBody): Double {
        val inverse = hull.getPhysicsRotation(null).inverse().toRotationMatrix()
        val origin = hull.getPhysicsLocation(null)
        return bodies.indices.maxOf { i ->
            abs(inverse.mult(point(i, localCenter(i)).subtract(origin), Vector3f()).x - side.belt.centerPlaneX)
        }
    }

    private fun Vec3.bullet() = Vector3f(x.toFloat(), y.toFloat(), z.toFloat())
    private fun Vector3f.vec() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
}
