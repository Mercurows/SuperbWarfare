package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.google.gson.JsonParser
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class AnimatedHullTest {
    private fun model(id: String): VehicleSkeleton {
        val root = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/assets/superbwarfare")
        fun read(path: String) = JsonParser.parseString(root.resolve(path).readText()).asJsonObject
        return VehicleSkeleton(read("models/bedrock/vehicle/$id.geo.json"),
            read("animations/bedrock/vehicle/$id.animation.json"))
    }

    private fun boxes(model: VehicleSkeleton, name: String) =
        model.posedCubesReadOnly(name)!!.map { AnimatedHull.posedBox(it)!! }

    @Test
    fun ghastTentaclesFollowServerLoop() {
        val model = model("happiest_ghast")
        val bones = (0..8).map { "tentacles_$it" }.toSet()
        fun sample(time: Float): List<NativeHullBox> {
            model.pose(time)
            model.poseSyncedBones("animation.happiest_ghast.loop", time, null, 0f, bones)
            return bones.flatMap {
                assertTrue(model.isDescendantOf("obb_$it", bones))
                boxes(model, "obb_$it").also { parts -> assertTrue(parts.isNotEmpty()) }
            }
        }
        val start = sample(0f)
        val later = sample(0.3333f)
        assertTrue(start.zip(later).any { (a, b) -> a.center.distance(b.center) > 0.01 })
        assertTrue(start.all { it.massKg == 0.0 })
    }

    @Test
    fun artillerySpadeMovesRelativeToOffsetHullAndReturns() {
        val model = model("fh_77bw")
        val center = Vector3d(0.0, 1.2375, 1.0)
        fun pose(weight: Float): List<NativeHullBox> {
            model.pose(0f)
            model.blendPose("animation.fh_77bw.hoe_up", weight, setOf("hoe"))
            return boxes(model, "obb_hoe")
        }
        val lowered = pose(0f)
        val raised = pose(1f)
        assertTrue(lowered.isNotEmpty())
        assertTrue(raised.zip(lowered).any { (a, b) -> a.center.y > b.center.y + 0.05 })
        for (box in raised) {
            val local = AnimatedHull.localTransform(box, center)
            assertEquals(box.center.y - center.y, local.translation.y.toDouble(), 1e-5)
            assertEquals(box.center.z - center.z, local.translation.z.toDouble(), 1e-5)
        }
        assertEquals(lowered, pose(0f))
    }
}
