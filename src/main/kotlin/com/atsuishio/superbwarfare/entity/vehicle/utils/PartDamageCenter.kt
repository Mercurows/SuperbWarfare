package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

/** One accumulator per damaged part. Positions are already in world space. */
internal class PartDamageCenter {
    private val weighted = Vector3d()
    private var total = 0.0
    private var usingMass = false

    fun add(boxes: List<OBB>, mass: Double, engineId: String? = null) {
        val hasMass = mass.isFinite() && mass > 0.0
        if (usingMass && !hasMass) return
        // Match the physics hull: Mass belongs to the entire entry, including sibling engines.
        val volume = if (hasMass) boxes.sumOf { volumeOf(it) } else 1.0
        if (volume <= 0.0) return
        val density = if (hasMass) mass / volume else 1.0
        for (box in boxes) {
            if (engineId != null && box.engineId != engineId) continue
            val weight = density * volumeOf(box)
            if (weight <= 0.0 || !weight.isFinite()) continue
            // Hit-only boxes provide a volume centroid only if no physical mass is available.
            if (hasMass && !usingMass) {
                weighted.zero()
                total = 0.0
                usingMass = true
            }
            weighted.fma(weight, box.center)
            total += weight
        }
    }

    fun position(): Vec3? = if (total > 0.0)
        Vec3(weighted.x / total, weighted.y / total, weighted.z / total) else null

    private fun volumeOf(box: OBB): Double {
        val e = box.extents
        if (!box.center.isFinite || !e.isFinite || minOf(e.x, e.y, e.z) <= 0.0) return 0.0
        return e.x * e.y * e.z // The common factor of eight cancels out.
    }
}
