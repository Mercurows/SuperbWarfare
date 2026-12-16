package com.atsuishio.superbwarfare.physics.tracked

import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class TrackedEqualBottomTest {
    private fun compile(): TrackedVehicleSpec {
        val definition = Json { ignoreUnknownKeys = true }.decodeFromString<TrackedVehicleDefinition>(
            File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText()).legacyEnvelopeFixture()
        definition.track.envelope.bottomLayout = TrackBottomLayout.EQUAL_WHEEL_PLATES
        return TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition,
            File("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).requireSpec()
    }

    @Test
    fun elevenEqualPlatesPreserveEndpointsOwnershipAndMass() {
        val spec = compile()
        assertEquals(0, spec.totalPhysicalLinkCount)
        assertEquals(28, spec.mass.envelopeBodies.size)
        assertEquals(11376.0, spec.mass.envelopeBodies.sumOf { it.massKg }, 1e-8)
        for (side in TrackedSide.entries) {
            val belt = spec.side(side).envelope!!
            val plates = belt.bottomPlates
            assertEquals(11, plates.size)
            assertEquals(belt.bottom.start, plates.first().start)
            assertEquals(belt.bottom.end, plates.last().end)
            plates.zipWithNext().forEach { (a, b) -> assertEquals(a.end, b.start) }
            for ((index, plate) in plates.withIndex()) {
                assertEquals(belt.bottom.lengthM / 11, plate.lengthM, 1e-12)
                assertEquals(plate.lengthM * belt.massPerMetreKg, plate.massKg, 1e-6)
                assertEquals(if (index % 2 == 0) belt.roadFeet[index / 2].wheelIndex else null, plate.wheelIndex)
            }
            assertEquals(5688.0, plates.sumOf { it.massKg } +
                (belt.front.lengthM + belt.rear.lengthM + belt.top.lengthM) * belt.massPerMetreKg, 1e-8)
        }
        assertEquals(55000.0, spec.sprungAssemblyMassKg + TrackedSide.entries.sumOf { spec.side(it).runningGearMassKg }, 1e-8)
    }

    @Test
    fun twoWheelsProduceThreePlatesAndInvalidOwnershipFails() {
        val bottom = EnvelopeSpan(BeltSegmentKind.BOTTOM, Vec3.ZERO, Vec3(0.0, 0.0, 3.0), -1, -1)
        val feet = listOf(EnvelopeRoadFoot(7, Vec3(0.0, 0.0, 0.3)), EnvelopeRoadFoot(4, Vec3(0.0, 0.0, 2.8)))
        val plates = TrackedEnvelopeBeltCompiler.equalBottomPlates(bottom, feet, 10.0)
        assertEquals(listOf(7, null, 4), plates.map { it.wheelIndex })
        assertTrue(plates.all { it.lengthM == 1.0 && it.massKg == 10.0 })
        assertThrows(IllegalArgumentException::class.java) {
            TrackedEnvelopeBeltCompiler.equalBottomPlates(bottom, feet.reversed(), 10.0)
        }
    }
}
