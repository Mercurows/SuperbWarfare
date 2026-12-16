package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyDefinition
import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/**
 * Rest contract of the 99A fixed-endpoint layout (user decisions D3, D5 and D7, 2026-11-24).
 *
 * This is a pure data test: it compiles the shipped model and track data and inspects the
 * link definitions, without creating a Bullet object or stepping a world. Positions are
 * rebuilt from the links' parent offsets at zero joint coordinates, so the checks do not
 * reuse the layout's own rest arithmetic. The expected wrap points were computed
 * independently from the same model. Lengths in metres, masses in kilograms.
 */
class TrackedArticulationLayoutTest {
    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun spec(): TrackedVehicleSpec {
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )
        val model = File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()
        return TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition, model).requireSpec()
    }

    /** One side appended alone to an empty tree, with the rest position of every link. */
    private class Side(val compiled: CompiledTrackSide) {
        val links = ArrayList<MultiBodyDefinition.Link>()
        val layout = TrackedArticulationLayout.append(compiled, links)
        private val positions = ArrayList<Vec3>()

        init {
            for (link in links) {
                val parent = if (link.parent() < 0) Vec3.ZERO else positions[link.parent()]
                val offset = link.parentOffset()
                val child = link.childOffset()
                positions += parent.add(offset.x(), offset.y(), offset.z()).add(child.x(), child.y(), child.z())
            }
        }

        fun position(link: Int): Vec3 = positions[link]

        fun rest(point: MultiBodyQueries.Point): Vec3 =
            position(point.link()).add(point.local().x(), point.local().y(), point.local().z())

        fun mass(link: Int): Double = links[link].material().mass()
    }

    private fun sides(): List<Side> {
        val spec = spec()
        return TrackedSide.entries.map { Side(spec.side(it)) }
    }

    @Test
    fun eachSideHasElevenSpansAndSixteenHullsInBeltOrder() {
        val expected = listOf("front_incline", "front_wrap_1", "front_wrap_2") +
            (1..5).map { "interval_$it" } + listOf("rear_wrap_1", "rear_wrap_2", "rear_incline")
        for (side in sides()) {
            assertEquals(expected, side.layout.spans.map { it.id })
            val hulls = side.layout.spans.sumOf { if (it.isFoldPair) 2L else 1L }
            assertEquals(16L, hulls)
            val carriers = side.layout.spans.flatMap { listOfNotNull(it.firstCarrier, it.secondCarrier) }
            assertEquals(carriers.size, carriers.toSet().size, "every hull needs its own carrier link")
        }
    }

    @Test
    fun consecutiveSpansMeetAndIntervalsEndOnTheReferenceCubeCentres() {
        // The shipped model puts every reference cube 9.28125 px (1/16 m) below its wheel pivot.
        val referenceOffset = Vec3(0.0, -9.28125 / 16.0, 0.0)
        for (side in sides()) {
            val spans = side.layout.spans
            for ((left, right) in spans.zipWithNext()) {
                val gap = side.rest(left.end).distanceTo(side.rest(right.start))
                assertTrue(gap <= 1e-12, "${left.id} and ${right.id} must meet at rest: $gap m")
            }
            val roads = side.layout.wheels.subList(1, side.layout.wheels.lastIndex)
            val intervals = spans.filter { it.isFoldPair }
            assertEquals(roads.size - 1, intervals.size)
            for ((index, interval) in intervals.withIndex()) {
                val from = side.position(roads[index].circle.link()).add(referenceOffset)
                val to = side.position(roads[index + 1].circle.link()).add(referenceOffset)
                assertTrue(side.rest(interval.start).distanceTo(from) <= 1e-12, "${interval.id} start")
                assertTrue(side.rest(interval.end).distanceTo(to) <= 1e-12, "${interval.id} end")
                // The crease starts midway and straight (zero height) between its ends.
                assertEquals(TrackedArticulationLayout.Crease(0.5, 0.0), interval.initialCrease)
            }
        }
    }

    @Test
    fun theBeltAddsNoDegreeOfFreedomAndCreasesHaveRoomForTheMinimumHalves() {
        // Decision D7: creases have no link. Only the six road wheels move (vertical PRISMATIC);
        // every belt link is FIXED to a wheel. Decision D1: each half keeps at least 0.05 m.
        val minimumHalfM = 0.05
        for (side in sides()) {
            val roadLinks = side.layout.wheels.subList(1, side.layout.wheels.lastIndex).map { it.circle.link() }.toSet()
            assertEquals(24, side.links.size, "8 wheels and 16 belt carriers per side")
            for ((index, link) in side.links.withIndex()) {
                val expected = if (index in roadLinks) MultiBodyDefinition.Joint.PRISMATIC else MultiBodyDefinition.Joint.FIXED
                assertEquals(expected, link.joint(), "link $index")
            }
            for (interval in side.layout.spans.filter { it.isFoldPair }) {
                val chord = side.rest(interval.start).distanceTo(side.rest(interval.end))
                assertTrue(chord > 2 * minimumHalfM, "${interval.id} chord $chord m")
            }
            assertTrue(side.layout.spans.filter { !it.isFoldPair }.all { it.initialCrease == null && it.secondCarrier == null })
        }
    }

    @Test
    fun wrapChordsMeetOnTheArcMidpointAndHalveTheWrapAngle() {
        // Independent recomputation (handoff record, section 2) from the exact compiled rest
        // centres: the lower tangent normal by bisection on its angle and the arc midpoint by
        // averaging polar angles. (y, z) from the wheel centre, rounded to 1e-9 m.
        val frontMiddle = Vec3(0.0, -0.554592897, 0.170051021)
        val rearMiddle = Vec3(0.0, -0.556252424, -0.164541399)
        // Largest cut of each chord into the belt centreline circle, rounded to 1e-9 m.
        val frontCutM = 6.406686e-3
        val rearCutM = 5.987325e-3
        for (side in sides()) {
            val spans = side.layout.spans.associateBy { it.id }
            val roads = side.layout.wheels.subList(1, side.layout.wheels.lastIndex)
            fun check(wheel: TrackedArticulationLayout.Wheel, first: String, second: String, middle: Vec3, cut: Double) {
                val center = side.position(wheel.circle.link())
                val radius = wheel.circle.radius()
                val chords = listOf(spans.getValue(first), spans.getValue(second))
                val shared = side.rest(chords[0].end)
                assertTrue(shared.subtract(center).distanceTo(middle) <= 1e-9, "$first: ${shared.subtract(center)}")
                assertTrue(abs(shared.distanceTo(center) - radius) <= 1e-12, "$first midpoint must lie on the circle")
                val lengths = chords.map { side.rest(it.start).distanceTo(side.rest(it.end)) }
                for ((chord, length) in chords.zip(lengths)) {
                    val sagitta = radius - side.rest(chord.start).add(side.rest(chord.end)).scale(0.5).distanceTo(center)
                    assertTrue(abs(sagitta - cut) <= 1e-9, "${chord.id} cut $sagitta m")
                    assertTrue(length > 0.15, "${chord.id} must not collapse: $length m")
                }
                assertTrue(abs(lengths[0] - lengths[1]) <= 1e-9, "both chords of a wrap subtend half its arc")
            }
            check(roads.first(), "front_wrap_1", "front_wrap_2", frontMiddle, frontCutM)
            check(roads.last(), "rear_wrap_1", "rear_wrap_2", rearMiddle, rearCutM)
        }
    }

    @Test
    fun beltMassIsUniformPerMetreAndIntervalHalvesRideOnTheirOuterEnds() {
        for (side in sides()) {
            val wheelLinks = side.layout.wheels.map { it.circle.link() }.toSet()
            val beltLinks = side.links.indices.filter { it !in wheelLinks }
            val compiledBeltKg = side.compiled.physicalRuns.flatMap { it.links }.sumOf { it.massKg }
            val beltKg = beltLinks.sumOf { side.mass(it) }
            assertTrue(abs(beltKg - compiledBeltKg) <= 1e-9 * compiledBeltKg, "belt mass $beltKg of $compiledBeltKg")
            for (link in side.links) {
                val inertia = link.material().inertia()
                assertTrue(link.material().mass() > 0.0 && inertia.x() > 0.0 && inertia.y() > 0.0 && inertia.z() > 0.0)
            }

            // Mass per metre from the rest spans themselves.
            val spans = side.layout.spans
            // At rest every crease is straight, so an interval's material length is its chord.
            fun length(span: TrackedArticulationLayout.Span): Double = side.rest(span.start).distanceTo(side.rest(span.end))
            val perMetre = compiledBeltKg / spans.sumOf { length(it) }

            for (interval in spans.filter { it.isFoldPair }) {
                val intervalKg = perMetre * length(interval)
                // Each half rides on its outer end, at the reference point itself; the crease has no mass.
                for (end in listOf(interval.start, interval.end)) {
                    assertTrue(abs(side.mass(end.link()) - intervalKg / 2.0) <= 1e-9 * intervalKg)
                    assertTrue(side.position(end.link()).distanceTo(side.rest(end)) <= 1e-12)
                }
            }

            // A wrap link carries its chord at the chord's midpoint, and the link that meets an
            // incline also carries half the incline at the tangent point.
            val byId = spans.associateBy { it.id }
            fun chordLump(id: String): Pair<Vec3, Double> {
                val span = byId.getValue(id)
                return side.rest(span.start).add(side.rest(span.end)).scale(0.5) to perMetre * length(span)
            }
            fun inclineHalf(id: String, at: MultiBodyQueries.Point) = side.rest(at) to perMetre * length(byId.getValue(id)) / 2.0
            val expectedCarriers = mapOf(
                byId.getValue("front_wrap_1").firstCarrier to
                    listOf(inclineHalf("front_incline", byId.getValue("front_incline").end), chordLump("front_wrap_1")),
                byId.getValue("front_wrap_2").firstCarrier to listOf(chordLump("front_wrap_2")),
                byId.getValue("rear_wrap_1").firstCarrier to listOf(chordLump("rear_wrap_1")),
                byId.getValue("rear_wrap_2").firstCarrier to
                    listOf(chordLump("rear_wrap_2"), inclineHalf("rear_incline", byId.getValue("rear_incline").start)),
                byId.getValue("front_incline").firstCarrier to
                    listOf(inclineHalf("front_incline", byId.getValue("front_incline").start)),
                byId.getValue("rear_incline").firstCarrier to
                    listOf(inclineHalf("rear_incline", byId.getValue("rear_incline").end)),
            )
            for ((link, lumps) in expectedCarriers) {
                val massKg = lumps.sumOf { it.second }
                val centroid = lumps.fold(Vec3.ZERO) { sum, (at, kg) -> sum.add(at.scale(kg)) }.scale(1.0 / massKg)
                assertTrue(abs(side.mass(link) - massKg) <= 1e-9 * massKg, "carrier $link mass ${side.mass(link)} of $massKg")
                assertTrue(side.position(link).distanceTo(centroid) <= 1e-12, "carrier $link centre")
                assertEquals(MultiBodyDefinition.Joint.FIXED, side.links[link].joint())
            }
        }
    }
}
