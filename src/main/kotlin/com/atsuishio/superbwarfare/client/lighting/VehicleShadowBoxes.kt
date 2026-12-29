package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.client.Minecraft
import org.joml.Vector3d
import kotlin.math.abs

/** Three affine rows per box, from light-relative world space to a unit cube. */
internal object VehicleShadowBoxes {
    const val FLOATS_PER_BOX = 12
    private const val MAX_BOXES = 16

    fun collect(light: GunMuzzleLightHandler.Light): FloatArray? {
        val vehicle = light.holder as? VehicleEntity
            ?: (light.sourceKey as? VehicleLightingHandler.FlashKey)?.vehicle ?: return null
        // The flash follows interpolated translation, but OBB centers are current-tick values.
        val origin = light.position.subtract(vehicle.getPosition(Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(true))).add(vehicle.position())
        val axes = Array(3) { Vector3d() }
        val offset = Vector3d()
        val rows = FloatArray(MAX_BOXES * FLOATS_PER_BOX)
        var used = 0
        val rawBoxes = vehicle.getOBBs()
        if (rawBoxes.isEmpty()) return null
        val boxes = if (rawBoxes.size > MAX_BOXES) {
            rawBoxes.sortedByDescending { it.extents.x * it.extents.y * it.extents.z }
        } else {
            rawBoxes
        }
        for (box in boxes) {
            val size = box.extents
            if (minOf(size.x, size.y, size.z) < 0.025 || !size.isFinite) continue
            offset.set(origin.x, origin.y, origin.z).sub(box.center)
            if (offset.length() > light.radius + size.length()) continue
            box.getAxesInto(axes)
            var outside = false
            for (i in 0..2) {
                val axis = axes[i].div(size[i])
                val w = axis.dot(offset)
                if (abs(w) > 1.001) outside = true
                val base = used + 4 * i
                rows[base] = axis.x.toFloat()
                rows[base + 1] = axis.y.toFloat()
                rows[base + 2] = axis.z.toFloat()
                rows[base + 3] = w.toFloat()
            }
            // A proxy containing the emitter would shadow the entire scene.
            if (!outside) continue
            used += FLOATS_PER_BOX
            if (used == rows.size) break
        }
        return if (used == 0) null else rows.copyOf(used)
    }
}
