package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class TrackedClosedBeltTest {
    companion object {
        fun definition(): TrackedVehicleDefinition {
            val d = Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
                File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText())
            d.track.envelope.closedLoop = false
            d.track.envelope.splitWheelRuns = true
            d.track.envelope.bottomLayout = TrackBottomLayout.ADAPTIVE
            return d
        }

        fun compile(d: TrackedVehicleDefinition = definition()): TrackedVehicleSpec = TrackedVehicleCompiler.compile(
            "superbwarfare:ztz_99a", d,
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
    }

    @Test fun splitProductionBeltKeepsMassWithoutShortShoesOrTensioner() {
        val d = Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
            File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText())
        val spec = TrackedVehicleCompiler.compile(
            "superbwarfare:ztz_99a", d,
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
        ).requireSpec()
        for (side in spec.sides.values) {
            val e = side.envelope!!
            assertEquals(null, e.closedChain)
            assertTrue(side.segmentedEnvelopeRuns)
            assertEquals(1, side.physicalRuns.size)
            assertEquals(12, side.physicalRuns.sumOf { it.links.size })
            assertEquals(5688.0, side.physicalRuns.sumOf { it.massKg }, 1e-7)
            assertEquals(11, side.physicalRuns.single().hinges.size)
            assertEquals(12, side.physicalRuns.single().links.count { it.stretchDirection != 0 })
            assertEquals(0, side.physicalRuns.single().externals.count { it.plan.name.endsWith("fixed_top") })
            assertEquals(2, side.physicalRuns.single().externals.count { it.plan.name.contains("fixed_guide") })
            val supports = side.physicalRuns.single().externals.filter { it.plan.bodyB.kind == CompiledBodyKind.WHEEL }
            assertEquals(12, supports.size)
            val captures = side.physicalRuns.single().externals.filter { it.tangentCaptureWheel != null }
            assertEquals(12, captures.size)
            assertEquals(supports.map { it.link }.toSet(), captures.map { it.link }.toSet())
            assertTrue(supports.all { it.tangentWheel != null && it.plan.collisionEnabled },
                "both plates in each wheel interval must follow their outer wheel tangents")
            assertEquals(5, side.physicalRuns.single().hinges.count { !it.variableEnds &&
                it.previous in 1..10 && it.next in 1..10 }, "all five midpoint folds must remain")
            assertTrue(side.mounts.all { it.joint!!.freeAngularAxes.isEmpty() },
                "fixed-envelope carriers cannot freewheel; visible spin follows travel")
            assertTrue(side.mounts.first().joint!!.freeLinearAxes.isEmpty())
            println("continuous ${side.side}: physicalBodies=${side.physicalRuns.sumOf { it.links.size }}")
        }
        assertEquals(0.0, spec.mass.envelopeBodies.sumOf { it.massKg }, 1e-7)
        assertTrue(spec.mass.closes())
        assertEquals(55000.0, spec.mass.totalMassKg)
        assertEquals(24, spec.totalPhysicalLinkCount)
    }

    @Test fun preloadIsDefinedAtWorkingPositionAndDamperDissipatesEnergy() {
        val t = CompiledTensioner(.15, 60_000.0, 12_000.0, Vec3(0.0, 0.0, -1.0), 300_000.0)
        val work = .03
        assertEquals(60_000.0, TrackedTensionerSpring.outwardForce(t, work, work, 0.0), 1e-8)
        assertTrue(TrackedTensionerSpring.outwardForce(t, work, work + .02, 0.0) > t.preloadN)
        for (v in listOf(-2.0, -.01, .01, 2.0)) {
            val damper = TrackedTensionerSpring.outwardForce(t, work, work, v) - t.preloadN
            assertTrue(-damper * v <= 0.0)
        }
    }

    @Test fun invalidSplitComplianceIsRejected() {
        for (invalid in listOf(-0.01, 0.251, Double.NaN, Double.POSITIVE_INFINITY)) {
            val invalidDefinition = definition().apply { track.envelope.splitCompliance = invalid }
            assertThrows(TrackedGeometryException::class.java) { compile(invalidDefinition) }
        }
    }

    @Test fun materialSnapshotsInterpolateActualWheelSpinInsteadOfInventingItFromBeltTravel() {
        val segment = TrackedBeltRenderSegment(id = "material_0", length = .23307)
        fun state(spin: Double, travel: Double) = TrackedSideRenderState(visibleCount = 1, restPitch = .23307,
            wheels = listOf(TrackedWheelRenderPose(index = 0, radius = .35, spin = spin)),
            segments = listOf(segment), travelM = travel)
        val a = TrackedRenderState(left = state(.1, 0.0), right = state(.1, 0.0))
        val b = TrackedRenderState(left = state(.3, 10.0), right = state(.3, 10.0))
        assertEquals(.2, a.interpolate(b, .5f).left.wheels.single().spin, 1e-8)
        assertEquals(.23307, a.interpolate(b, .5f).left.segments.single().length)
    }

    @Test fun authoredUpperSupportsStayOnTheBeltPlaneWithoutAddingMass() {
        val spec = TrackedVehicleCompiler.compile("superbwarfare:ztz_99a",
            Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
                File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText()),
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
        assertEquals(listOf("SuppL"), spec.side(TrackedSide.LEFT).returnSupports.map { it.bone }.distinct())
        assertEquals(listOf("SuppL3"), spec.side(TrackedSide.RIGHT).returnSupports.map { it.bone }.distinct())
        for (side in spec.sides.values) {
            assertEquals(4, side.returnSupports.size)
            val road = side.wheels.filter { it.isSuspended }
            for (support in side.returnSupports) {
                assertEquals(side.belt.centerPlaneX, support.center.x, 1e-9)
                assertTrue(support.center.y > road.maxOf { it.bindCenter.y } + .4, "upper support must sit above the road wheels")
                assertEquals(.375, support.halfExtents.x, 1e-6)
                assertEquals(.0625, support.halfExtents.y, 1e-6)
            }
        }
        assertEquals(55000.0, spec.mass.totalMassKg, 1e-6)
        assertEquals(0.0, spec.mass.envelopeBodies.sumOf { it.massKg }, 1e-6)
    }

    @Test fun productionUsesSplitRunsAndTemplateCentreBinding() {
        val d = Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
            File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText())
        assertFalse(d.track.envelope.closedLoop)
        assertTrue(d.track.envelope.splitWheelRuns)
        val spec = compile(d)
        val geometry = BedrockModelGeometry.parse(
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText())
        for ((side, s) in spec.sides) {
            val render = spec.renders.getValue(side)
            assertEquals(8, s.runs.size)
            assertEquals(12, s.physicalRuns.sumOf { it.links.size })
            assertEquals(d.track.linkCount, render.visibleCount)
            assertEquals(s.envelope!!.restLengthM / render.visibleCount, render.restPitchM, 1e-12)
            val path = TrackedBeltPath.solve(s.beltWheels.map { wheel ->
                TrackedBeltPath.Wheel(wheel.bindCenter.y, wheel.bindCenter.z, wheel.radius,
                    wheel.wrap == TrackWrap.OUTSIDE)
            }, s.belt.thicknessM)!!
            val pivot = geometry.toPhysicsLocal(geometry.worldPivot(render.linkTemplateBone), d.renderScale)
            val pose = TrackedBeltPath.linkPose(path.at(render.initialPhase * path.length / render.visibleCount),
                render.seatAlongM, render.seatNormalM, render.seatAngleRad)
            assertEquals(pivot.y - d.chassisOrigin.y, pose.y, 2e-3, "$side authored template pivot Y")
            assertEquals(pivot.z - d.chassisOrigin.z, pose.z, 2e-3, "$side authored template pivot Z")
        }
    }

    @Test fun terrainEnvelopeIncludesMaterialBodiesAtTheEndWheels() {
        val spec = compile()
        val bounds = TerrainEnvelope.of(spec)
        for (side in spec.sides.values) {
            for (run in side.physicalRuns) for (link in run.links) {
                for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) for (z in listOf(-1, 1)) {
                    val corner = link.rotation.toQuaternion().transform(org.joml.Vector3f(
                        (link.shapeCenter.x + x * link.halfExtents.x).toFloat(),
                        (link.shapeCenter.y + y * link.halfExtents.y).toFloat(),
                        (link.shapeCenter.z + z * link.halfExtents.z).toFloat()))
                    assertTrue(link.center.x + corner.x >= bounds.minX - 1e-6)
                    assertTrue(link.center.x + corner.x <= bounds.maxX + 1e-6)
                    assertTrue(link.center.y + corner.y >= bounds.minY - 1e-6)
                    assertTrue(link.center.y + corner.y <= bounds.maxY + 1e-6)
                    assertTrue(link.center.z + corner.z >= bounds.minZ - 1e-6)
                    assertTrue(link.center.z + corner.z <= bounds.maxZ + 1e-6)
                }
            }
        }
    }

    @Test fun splitHingesHaveBoundedComplianceWithoutWheelTensioners() {
        val spec = compile()
        val side = spec.side(TrackedSide.LEFT)
        assertTrue(side.segmentedEnvelopeRuns)
        val run = side.physicalRuns.single()
        assertEquals(6, run.hinges.count { it.variableEnds })
        assertEquals(12, run.externals.count { it.tangentWheel != null })
        val travel = side.wheels.filter { it.isSuspended }.maxOf { it.suspension.travelUp + it.suspension.travelDown }
        for (i in 1 until run.links.lastIndex step 2) {
            val first = run.links[i]; val second = run.links[i + 1]
            assertEquals(0.0, first.minLengthM)
            assertEquals(0.0, second.minLengthM)
            assertEquals(first.center.distanceTo(second.center) + travel, first.maxLengthM, 1e-9)
            assertEquals(first.maxLengthM, second.maxLengthM, 1e-9)
        }
        assertTrue(side.wheels.filter { it.isSuspended }.all { it.tensioner == null })
    }
}
