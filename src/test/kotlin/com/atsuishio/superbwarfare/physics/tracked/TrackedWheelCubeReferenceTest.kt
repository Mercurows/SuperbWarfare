package com.atsuishio.superbwarfare.physics.tracked

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackedWheelCubeReferenceTest {
    private fun geometry(wheelCubes: String, rootRotation: String = "[0,0,0]") = BedrockModelGeometry.parse("""
        {"minecraft:geometry":[{"bones":[
          {"name":"root","pivot":[0,0,0],"rotation":$rootRotation},
          {"name":"wheel","parent":"root","pivot":[32,9,-16],"cubes":[$wheelCubes]},
          {"name":"mesh","parent":"wheel","pivot":[32,9,-16],
           "cubes":[{"origin":[0,0,0],"size":[100,100,100]}]}
        ]}]}
    """.trimIndent())

    private val cube = """{"origin":[30.75,-1,-16.75],"size":[2,2,2]}"""

    @Test
    fun directCubeRetainsLateralAndLongitudinalOffsetsWithoutReadingChildMeshes() {
        val model = geometry(cube)
        val reference = TrackedWheelCubeReferences.read(model, listOf("wheel"), 1.0, Vec3(0.0, 1.0, 0.0)).single()
        assertEquals(listOf("root", "wheel"), reference.ancestry)
        assertEquals(Vec3(-0.015625, -0.5625, -0.015625), reference.offsetFromPivot)
        assertEquals(8, reference.corners.size)
        assertEquals(0.125, reference.max.x - reference.min.x, 1e-12)
        assertEquals(-1.0625, reference.min.y, 1e-12)
        assertEquals(1, model.bones.getValue("mesh").cubes.size, "reading a reference must not delete wheel geometry")
        assertTrue(reference.centerLineRadialError(0.53125, 0.09765625) < 0.0)
    }

    @Test
    fun parentAndCubeRotationsAreAppliedBeforeTheSinglePhysicsConversion() {
        val model = geometry("""{"origin":[31,-1,-17],"size":[2,2,2],"pivot":[32,9,-16],"rotation":[0,0,90]}""", "[0,90,0]")
        val reference = TrackedWheelCubeReferences.read(model, listOf("wheel"), 2.0).single()
        assertEquals(0.0, reference.offsetFromPivot.x, 1e-12)
        assertEquals(0.0, reference.offsetFromPivot.y, 1e-12)
        assertEquals(1.125, reference.offsetFromPivot.z, 1e-12)
        assertEquals(0.25, reference.max.y - reference.min.y, 1e-12)
    }

    @Test
    fun missingOrAmbiguousDirectCubesNeverFallBackToDescendants() {
        for (cubes in listOf("", "$cube,$cube")) {
            assertThrows(TrackedGeometryException::class.java) {
                TrackedWheelCubeReferences.read(geometry(cubes), listOf("wheel"), 1.0)
            }
        }
        assertThrows(TrackedGeometryException::class.java) {
            TrackedWheelCubeReferences.read(geometry(cube), listOf("PointL"), 1.0)
        }
    }

    @Test
    fun invalidScaleDuplicateSelectionAndDegenerateCubesAreRejected() {
        val model = geometry(cube)
        assertThrows(IllegalArgumentException::class.java) { TrackedWheelCubeReferences.read(model, listOf("wheel"), Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { TrackedWheelCubeReferences.read(model, listOf("wheel", "wheel"), 1.0) }
        assertThrows(TrackedGeometryException::class.java) {
            TrackedWheelCubeReferences.read(geometry("""{"origin":[0,0,0],"size":[2,0,2]}"""), listOf("wheel"), 1.0)
        }
    }
}
