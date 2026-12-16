package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyAttachment
import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import cn.solarmoon.spark_core.physics.articulation.Rotation3d
import cn.solarmoon.spark_core.physics.articulation.Vector3d
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/**
 * Maps the compiled belt of one side to links of a single chassis-rooted tree.
 *
 * Every road wheel carries the belt at the centre of its authored reference cube
 * ([CompiledTrackSide.wheelReferences]). That point is fixed in the wheel frame, so it
 * follows the wheel's suspension travel. Between two road wheels the belt is two
 * variable-length straight hulls that meet at one interpolated crease (user decision D7,
 * 2026-11-24): the crease has no link and no mass, Core places it between the interval's
 * two reference points from the owner's crease coordinates. Each incline runs from the
 * guide wheel's rest tangent point to the neighbouring road wheel's rest tangent point.
 * Two rigid wrap chords then join that tangent point, over the midpoint of the wrap arc,
 * to the road wheel's reference point (user decision D5, 2026-11-24).
 *
 * Every carrying point is a FIXED child of its wheel, so the belt ends need no capture
 * rows and the belt adds no degree of freedom. Core distributes a material contact to the
 * links of the span's points, so incline loads are shared by the guide wheel and the road
 * wheel, and a load on an interval, the crease included, by its two road wheels.
 *
 * Mass: the compiled belt mass is spread over the straight pieces in proportion to their
 * lengths. An incline's mass is lumped half at each end, a wrap chord's at its midpoint,
 * and an interval half's at its outer reference point (user decision D3, 2026-11-24), so
 * moving the crease moves no mass. Each carrying link sits at the centroid of the lumps it
 * carries, so the lumped first mass moment is exact.
 *
 * Lengths are in metres and masses in kilograms, in the chassis frame.
 */
internal class TrackedArticulationLayout private constructor(
    val wheels: List<Wheel>,
    val spans: List<Span>,
    val halfWidth: Double,
    val halfThickness: Double,
) {
    data class Wheel(
        val spec: CompiledWheel,
        val mount: CompiledWheelMount,
        val restCenter: Vec3,
        val circle: MultiBodyAttachment.Circle,
    )

    /**
     * One material surface from [start] to [end]. An interval is a fold pair: a first hull held
     * by [firstCarrier] from [start] to the crease and a second hull held by [secondCarrier]
     * from the crease to [end], starting at [initialCrease]. A carrier only holds a collision
     * shape; the surface follows [start] and [end], which may belong to other links.
     */
    data class Span(
        val id: String,
        val start: MultiBodyQueries.Point,
        val end: MultiBodyQueries.Point,
        val firstCarrier: Int,
        val secondCarrier: Int? = null,
        val initialCrease: Crease? = null,
    ) {
        init {
            require((secondCarrier == null) == (initialCrease == null)) { "A fold pair needs two carriers and a crease" }
        }

        val isFoldPair: Boolean get() = secondCarrier != null
    }

    /**
     * Interpolated crease of a fold pair: the crease is (1 - [fraction]) start + [fraction] end
     * + [heightM] n, with n the chord normal Core's material frame uses (towards the wheels for
     * the 99A bottom run). A zero height lays the two hulls straight. Dimensionless fraction,
     * height in metres.
     */
    data class Crease(val fraction: Double, val heightM: Double) {
        init {
            require(fraction > 0.0 && fraction < 1.0 && heightM.isFinite()) {
                "A crease needs a fraction inside (0, 1) and a finite height"
            }
        }
    }

    /** A point mass of belt, in kilograms at a chassis-frame position in metres. */
    private data class Lump(val at: Vec3, val massKg: Double)

    /** A FIXED belt link whose centre of mass is [center] in the chassis frame. */
    private data class Carrier(val link: Int, val center: Vec3) {
        fun at(point: Vec3) = MultiBodyQueries.Point(link, point.subtract(center).toArticulation())
    }

    companion object {
        const val CHASSIS_LINK = -1
        val AXLE = Vector3d(1.0, 0.0, 0.0)

        /** A crease at the middle of the chord with zero height: the straight rest lay. */
        val STRAIGHT_MIDDLE = Crease(0.5, 0.0)

        /**
         * Largest distance, in the belt plane, between a road wheel's rest centre and the line
         * through its authored pivot along its mount axis.
         */
        private const val PIVOT_TOLERANCE_M = 1e-6

        /**
         * Shortest half of an interval, in metres (decision D1). It is the smallest incline plate
         * of the earlier split-run layout (`TrackedSplitRunGeometry.compile`), about half the
         * 99A belt thickness. A positive length keeps Core's fold pair out of its collapse
         * branch, which rejects a loaded span of zero length. The crease owner keeps the
         * fraction inside [MIN_HALF_LENGTH_M / L, 1 - MIN_HALF_LENGTH_M / L] for the chord L.
         */
        const val MIN_HALF_LENGTH_M = 0.05

        /**
         * Smallest length of the sum of the two unit directions that bound a wrap arc. The
         * sum is 2 cos(θ/2) for an arc of θ; this bound rejects arcs within about 1e-4° of
         * half a turn, where the midpoint direction would lose its precision.
         */
        private const val ARC_BISECTOR_MIN_LENGTH = 1e-6

        /**
         * Append a side to the caller's chassis tree. Spans run from the front guide wheel
         * to the rear guide wheel, and consecutive spans meet at the same chassis-frame point.
         */
        fun append(side: CompiledTrackSide, links: MutableList<MultiBodyDefinition.Link>): TrackedArticulationLayout {
            require(side.segmentedEnvelopeRuns) { "Expected two material spans between consecutive road wheels" }
            val envelope = requireNotNull(side.envelope)
            val order = TrackedSplitRunGeometry.wheelOrder(envelope)
            val halfWidth = envelope.widthM * 0.5
            val halfThickness = envelope.thicknessM * 0.5
            val wheelSpecs = side.wheels.associateBy { it.index }
            val mounts = side.mounts.associateBy { it.wheelIndex }
            require(order.size == wheelSpecs.size && order.toSet() == wheelSpecs.keys)
            require(order.size >= 4) { "Expected two guide wheels and at least two road wheels" }
            val wheels = order.map { index ->
                val wheel = wheelSpecs.getValue(index)
                val mount = mounts.getValue(index)
                val center = envelope.wheelCenters.getValue(index)
                val mass = TrackedMassProperties.cylinder(
                    wheel.bone, wheel.massKg, wheel.radius, wheel.halfWidth, wheel.axleDirection,
                )
                val joint = when (mount.kind) {
                    WheelMountKind.FIXED -> MultiBodyDefinition.Joint.FIXED
                    WheelMountKind.PRISMATIC -> MultiBodyDefinition.Joint.PRISMATIC
                }
                val link = links.size
                links.add(chassisLink(mass.toMaterial(), joint, mount.axis.toArticulation(), center.toArticulation()))
                Wheel(wheel, mount, center, MultiBodyAttachment.Circle(link, wheel.radius + halfThickness))
            }
            val frontGuide = wheels.first()
            val rearGuide = wheels.last()
            val roads = wheels.subList(1, wheels.lastIndex)

            // Rest positions of the fixed belt points, on the belt centreline circle of each wheel.
            val references = side.wheelReferences.associateBy { it.bone }
            val referencePoints = roads.map { wheel -> wheel.restCenter.add(referenceOffset(wheel, references)) }
            fun circle(wheel: Wheel) =
                TrackedTangentGeometry.Circle(wheel.restCenter, wheel.spec.radius + halfThickness)
            val frontIncline = TrackedTangentGeometry.tangent(circle(frontGuide), circle(roads.first()))
            val rearIncline = TrackedTangentGeometry.tangent(circle(roads.last()), circle(rearGuide))
            val frontMiddle = arcMidpoint(circle(roads.first()), frontIncline.end, referencePoints.first())
            val rearMiddle = arcMidpoint(circle(roads.last()), referencePoints.last(), rearIncline.start)

            // Keep the belt mass of the compiled plates, spread at a uniform mass per metre.
            // The order of the lengths is the order in which the masses are consumed below.
            val beltMassKg = side.physicalRuns.flatMap { it.links }.sumOf { it.massKg }
            val lengths = ArrayList<Double>()
            lengths += frontIncline.start.distanceTo(frontIncline.end)
            lengths += frontIncline.end.distanceTo(frontMiddle)
            lengths += frontMiddle.distanceTo(referencePoints.first())
            for (interval in 0 until referencePoints.lastIndex) {
                val half = referencePoints[interval].distanceTo(referencePoints[interval + 1]) / 2.0
                lengths += half
                lengths += half
            }
            lengths += referencePoints.last().distanceTo(rearMiddle)
            lengths += rearMiddle.distanceTo(rearIncline.start)
            lengths += rearIncline.start.distanceTo(rearIncline.end)
            val masses = TrackedMassProperties.lengthWeighted(beltMassKg, lengths)
            var piece = 0
            fun nextMass() = masses[piece++]

            fun sectionMaterial(massKg: Double): MultiBodyDefinition.Material =
                TrackedMassProperties.box(
                    "belt cross section", massKg, Vec3(halfWidth, halfThickness, 0.0),
                ).toMaterial()

            // A rigid part of the belt that moves with its wheel, at the centroid of its lumps.
            fun fixedOn(wheel: Wheel, vararg lumps: Lump): Carrier {
                val massKg = lumps.sumOf { it.massKg }
                val moment = lumps.fold(Vec3.ZERO) { sum, lump -> sum.add(lump.at.scale(lump.massKg)) }
                val center = moment.scale(1.0 / massKg)
                val link = links.size
                links.add(
                    MultiBodyDefinition.Link(
                        sectionMaterial(massKg), MultiBodyDefinition.Joint.FIXED, wheel.circle.link(),
                        Rotation3d.IDENTITY, AXLE, center.subtract(wheel.restCenter).toArticulation(), Vector3d.ZERO,
                        true,
                    ),
                )
                return Carrier(link, center)
            }

            val spans = ArrayList<Span>()

            // Front incline and the two wrap chords on the first road wheel. Each chord lies
            // on its own carrier; the chord that meets the incline also carries its half.
            val frontInclineKg = nextMass()
            val frontFirstChordKg = nextMass()
            val frontSecondChordKg = nextMass()
            val frontUpper = fixedOn(frontGuide, Lump(frontIncline.start, frontInclineKg / 2.0))
            val frontWrapFirst = fixedOn(
                roads.first(),
                Lump(frontIncline.end, frontInclineKg / 2.0),
                Lump(midpoint(frontIncline.end, frontMiddle), frontFirstChordKg),
            )
            val frontWrapSecond = fixedOn(
                roads.first(),
                Lump(midpoint(frontMiddle, referencePoints.first()), frontSecondChordKg),
            )
            spans += Span("front_incline", frontUpper.at(frontIncline.start), frontWrapFirst.at(frontIncline.end),
                frontUpper.link)
            spans += Span("front_wrap_1", frontWrapFirst.at(frontIncline.end), frontWrapFirst.at(frontMiddle),
                frontWrapFirst.link)
            spans += Span("front_wrap_2", frontWrapSecond.at(frontMiddle), frontWrapSecond.at(referencePoints.first()),
                frontWrapSecond.link)

            // Two straight halves between consecutive road wheels, meeting at an interpolated
            // crease. Each half's mass rides on its outer reference point.
            for (interval in 0 until roads.lastIndex) {
                val firstHalfKg = nextMass()
                val secondHalfKg = nextMass()
                val from = referencePoints[interval]
                val to = referencePoints[interval + 1]
                require(from.distanceTo(to) > 2.0 * MIN_HALF_LENGTH_M) { "Interval ${interval + 1} is too short" }
                val start = fixedOn(roads[interval], Lump(from, firstHalfKg))
                val end = fixedOn(roads[interval + 1], Lump(to, secondHalfKg))
                spans += Span("interval_${interval + 1}", start.at(from), end.at(to), start.link, end.link,
                    STRAIGHT_MIDDLE)
            }

            // The two wrap chords on the last road wheel and the rear incline.
            val rearFirstChordKg = nextMass()
            val rearSecondChordKg = nextMass()
            val rearInclineKg = nextMass()
            check(piece == masses.size)
            val rearWrapFirst = fixedOn(
                roads.last(),
                Lump(midpoint(referencePoints.last(), rearMiddle), rearFirstChordKg),
            )
            val rearWrapSecond = fixedOn(
                roads.last(),
                Lump(midpoint(rearMiddle, rearIncline.start), rearSecondChordKg),
                Lump(rearIncline.start, rearInclineKg / 2.0),
            )
            val rearUpper = fixedOn(rearGuide, Lump(rearIncline.end, rearInclineKg / 2.0))
            spans += Span("rear_wrap_1", rearWrapFirst.at(referencePoints.last()), rearWrapFirst.at(rearMiddle),
                rearWrapFirst.link)
            spans += Span("rear_wrap_2", rearWrapSecond.at(rearMiddle), rearWrapSecond.at(rearIncline.start),
                rearWrapSecond.link)
            spans += Span("rear_incline", rearWrapSecond.at(rearIncline.start), rearUpper.at(rearIncline.end),
                rearUpper.link)
            return TrackedArticulationLayout(wheels, spans, halfWidth, halfThickness)
        }

        /**
         * Offset from a road wheel's centre to its reference cube centre, in the wheel frame.
         * The cube is a child of the wheel bone, so the offset is measured from the authored
         * wheel pivot. Height and length are authored values; the lateral coordinate stays on
         * the wheel's belt plane.
         *
         * The layout's rest centre is the settled pose: the compiler raises each road wheel
         * from its pivot by the static sag along its suspension axis
         * ([CompiledEnvelopeBelt.wheelCenters]). The reference point rides with the wheel, so
         * the same offset applies there. Any other separation between the two would move
         * the endpoint off the authored cube, so it is rejected.
         */
        private fun referenceOffset(wheel: Wheel, references: Map<String, TrackedWheelCubeReference>): Vec3 {
            val reference = requireNotNull(references[wheel.spec.bone]) {
                "Road wheel ${wheel.spec.bone} has no WheelReferenceBones datum"
            }
            val pivot = reference.wheelPivot
            // Compare in the belt plane; the lateral shift to the belt plane is intended.
            val axis = wheel.mount.axis.normalize()
            val separation = Vec3(0.0, wheel.restCenter.y - pivot.y, wheel.restCenter.z - pivot.z)
            val across = separation.subtract(axis.scale(separation.dot(axis)))
            require(abs(across.y) <= PIVOT_TOLERANCE_M && abs(across.z) <= PIVOT_TOLERANCE_M) {
                "Wheel ${wheel.spec.bone} centre ${wheel.restCenter} is off the mount axis ${wheel.mount.axis} " +
                    "through its authored pivot $pivot"
            }
            return Vec3(0.0, reference.center.y - pivot.y, reference.center.z - pivot.z)
        }

        /**
         * Midpoint of the shorter arc of [circle] between the directions of [from] and [to]
         * from its centre. Both points stay in the wheel's belt plane, so the midpoint does too.
         */
        private fun arcMidpoint(circle: TrackedTangentGeometry.Circle, from: Vec3, to: Vec3): Vec3 {
            val bisector = from.subtract(circle.center).normalize().add(to.subtract(circle.center).normalize())
            require(bisector.length() > ARC_BISECTOR_MIN_LENGTH) {
                "The wrap arc from $from to $to around ${circle.center} is half a turn and has no unique midpoint"
            }
            return circle.center.add(bisector.normalize().scale(circle.radius))
        }

        private fun midpoint(a: Vec3, b: Vec3): Vec3 = a.add(b).scale(0.5)

        private fun chassisLink(
            material: MultiBodyDefinition.Material,
            joint: MultiBodyDefinition.Joint,
            axis: Vector3d,
            center: Vector3d,
        ) = MultiBodyDefinition.Link(material, joint, CHASSIS_LINK, Rotation3d.IDENTITY, axis, center, Vector3d.ZERO, true)

        private fun CompiledBodyMass.toMaterial() = MultiBodyDefinition.Material(massKg, inertiaKgM2.toArticulation())
    }
}

internal fun Vec3.toArticulation() = Vector3d(x, y, z)

internal fun Vector3d.toMinecraft() = Vec3(x(), y(), z())
