package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.tracked.CompiledBarrelRecoil
import com.atsuishio.superbwarfare.physics.tracked.CompiledTurretMechanism
import com.atsuishio.superbwarfare.physics.tracked.TrackedBarrelRecoilDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedTurretDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

/**
 * Mass option A must reach the bodies that actually exist.
 *
 * The compiler already proves the budget closes on paper. This test proves the
 * production plan consumes that budget instead of leaving the hull at the full
 * authored mass and then creating extra running-gear bodies on top.
 */
class VehicleMassPlanTest {

    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun spec() = TrackedVehicleCompiler.compile(
        "superbwarfare:ztz_99a",
        json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        ),
        File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
    ).requireSpec()

    @Test
    fun optionAClosesWithoutDoubleCountingRunningGear() {
        val compiled = spec()
        val plan = VehicleMassPlan.tracked(
            totalMassKg = 55_000f,
            spec = compiled,
            settings = VehiclePhysicsSettings(),
            anchored = false,
            turret = null,
            barrel = null,
        )
        assertTrue(plan.problems.isEmpty(), "plan problems: ${plan.problems}")
        assertTrue(plan.closes(), "allocated ${plan.allocatedMassKg} != authored ${plan.totalMassKg}")
        assertEquals(12_400f, plan.wheelMassKg, 1f, "wheel ends keep authored mass")
        assertEquals(11_376f, plan.runMassKg, 1f, "run budget: 5688 kg per side (belt units carry four times the old shoe budget)")
        assertEquals(31_224f, plan.chassisMassKg, 1f, "hull is the remaining sprung assembly")
        assertEquals(0f, plan.turretMassKg, 0f)
        assertEquals(0f, plan.barrelMassKg, 0f)
        assertTrue(abs(plan.allocatedMassKg - 55_000f) <= VehicleMassPlan.TOLERANCE_KG)
    }

    @Test
    fun articulationIsTakenFromTheSprungAssemblyNotAddedOnTop() {
        val compiled = spec()
        val turret = ArticulationSpec(
            pivot = Vec3.ZERO,
            parts = listOf(CollisionPart(Vec3(0.5, 0.5, 0.5), Vec3.ZERO, Quaternionf())),
            axis = 1,
            lowerLimit = 0.0,
            upperLimit = 0.0,
        )
        val plan = VehicleMassPlan.tracked(
            totalMassKg = 55_000f,
            spec = compiled,
            settings = VehiclePhysicsSettings(articulationMassFraction = 0.03f),
            anchored = false,
            turret = turret,
            barrel = null,
        )
        assertTrue(plan.valid, "plan problems: ${plan.problems}")
        assertTrue(plan.turretMassKg > 0f, "a turret must take a share of the sprung assembly")
        assertEquals(0f, plan.barrelMassKg, 0f)
        assertEquals(
            31_224f,
            plan.chassisMassKg + plan.turretMassKg,
            1f,
            "chassis + turret must still equal the sprung assembly",
        )
        assertTrue(abs(plan.allocatedMassKg - 55_000f) <= VehicleMassPlan.TOLERANCE_KG)
    }

    @Test
    fun aMismatchedAuthoredMassIsReported() {
        val compiled = spec()
        val plan = VehicleMassPlan.tracked(
            totalMassKg = 40_000f,
            spec = compiled,
            settings = VehiclePhysicsSettings(),
            anchored = false,
            turret = null,
            barrel = null,
        )
        assertTrue(plan.problems.any { it.contains("differs") }, "a 15 t mismatch must be reported")
    }

    private fun articulationPart() = ArticulationSpec(
        pivot = Vec3.ZERO,
        parts = listOf(CollisionPart(Vec3(0.5, 0.5, 0.5), Vec3.ZERO, Quaternionf())),
        axis = 1,
        lowerLimit = 0.0,
        upperLimit = 0.0,
    )

    @Test
    fun the99aAuthoredTurretCradleAndRecoilMassesCloseAtFiftyFiveTonnes() {
        val compiled = spec()
        assertEquals(10_500.0, compiled.turretMechanism!!.turretMassKg, 0.0)
        assertEquals(1_100.0, compiled.turretMechanism!!.cradleMassKg, 0.0)
        assertEquals(2_400.0, compiled.barrelRecoil!!.recoilMassKg, 0.0)
        val plan = VehicleMassPlan.tracked(
            totalMassKg = 55_000f,
            spec = compiled,
            settings = VehiclePhysicsSettings(),
            anchored = false,
            turret = articulationPart(),
            barrel = articulationPart().copy(axis = 0),
        )
        assertTrue(plan.valid, "plan problems: ${plan.problems}")
        assertEquals(10_500f, plan.turretMassKg, 0.01f)
        assertEquals(1_100f, plan.barrelCradleMassKg, 0.01f)
        assertEquals(2_400f, plan.barrelRecoilMassKg, 0.01f)
        assertEquals(3_500f, plan.barrelMassKg, 0.01f, "barrel share = cradle + recoil")
        // The sprung assembly (31224 kg) is unchanged: the hull gives up exactly what the gun mount takes.
        assertEquals(31_224f, plan.chassisMassKg + plan.turretMassKg + plan.barrelMassKg, 1f)
        assertTrue(
            abs(plan.allocatedMassKg - 55_000f) <= VehicleMassPlan.TOLERANCE_KG,
            "allocated ${plan.allocatedMassKg}",
        )
    }

    @Test
    fun withoutAnAuthoredBlockTheFractionSplitIsUsedAndTheCradleHoldsTheBarrel() {
        val compiled = spec()
        val stripped = TrackedVehicleCompiler.compile(
            "superbwarfare:ztz_99a",
            json.decodeFromString(
                TrackedVehicleDefinition.serializer(),
                File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
            ).also {
                it.turret = null
                it.barrelRecoil = null
            },
            File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
        ).requireSpec()
        val plan = VehicleMassPlan.tracked(
            totalMassKg = 55_000f,
            spec = stripped,
            settings = VehiclePhysicsSettings(articulationMassFraction = 0.03f),
            anchored = false,
            turret = articulationPart(),
            barrel = articulationPart().copy(axis = 0),
        )
        assertTrue(plan.valid, "plan problems: ${plan.problems}")
        assertEquals(0f, plan.barrelRecoilMassKg, 0f, "no slide authored")
        assertEquals(plan.barrelMassKg, plan.barrelCradleMassKg, 0.001f)
        assertTrue(abs(plan.allocatedMassKg - compiled.massKg.toFloat()) <= VehicleMassPlan.TOLERANCE_KG)
    }

    @Test
    fun anAuthoredGunMountHeavierThanTheSprungAssemblyIsRejectedAtCompileTime() {
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )
        definition.turret!!.turretMassKg = 40_000.0
        val compilation = TrackedVehicleCompiler.compile(
            "superbwarfare:ztz_99a",
            definition,
            File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
        )
        assertTrue(
            compilation.findings.any { it.code == "turret-mass" },
            "findings: ${compilation.findings.map { it.code }}",
        )
    }

    @Test
    fun invalidServoAndRecoilNumbersAreReportedNotClamped() {
        val (turret, turretProblems) = CompiledTurretMechanism.compile(
            TrackedTurretDefinition(turretMaxTorqueNm = 0.0, servoBandwidthHz = 20.0),
        )
        assertEquals(null, turret)
        assertTrue(turretProblems.any { it.contains("TurretMaxTorqueNm") })
        assertTrue(turretProblems.any { it.contains("ServoBandwidthHz") })
        val (recoil, recoilProblems) = CompiledBarrelRecoil.compile(TrackedBarrelRecoilDefinition(maxStrokeM = -0.1))
        assertEquals(null, recoil)
        assertTrue(recoilProblems.any { it.contains("MaxStrokeM") })
    }
}
