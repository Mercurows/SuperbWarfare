package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.*

open class FastRopeRenderer(context: EntityRendererProvider.Context) : EntityRenderer<FastRopeEntity>(context) {
    private val texture = ResourceLocation.fromNamespaceAndPath("minecraft", "textures/block/white_wool.png")
    override fun getTextureLocation(entity: FastRopeEntity) = texture

    override fun render(entity: FastRopeEntity, yaw: Float, partialTick: Float, pose: PoseStack,
                        buffer: MultiBufferSource, light: Int) {
        val vehicle = entity.source ?: return
        val anchor = vehicle.getFastRopeAnchor(entity.bone, partialTick) ?: return
        val origin = entity.getPosition(partialTick)
        val top = MovingPlatformCompat.toWorldPos(anchor, vehicle).subtract(origin)
        val length = Mth.lerp(partialTick, entity.previousLength, entity.length).toDouble()
        if (length < 0.01) return
        val bottom = top.subtract(0.0, length, 0.0)
        val swing = entity.previousSwing.lerp(entity.swing, partialTick.toDouble())
        val camera = mc.gameRenderer.mainCamera.position.subtract(origin)
        val far = camera.lengthSqr() > 1024
        val sides = if (far) 1 else 4
        val count = if (far) 6 else 18
        val out = buffer.getBuffer(RenderType.entityCutoutNoCull(getTextureLocation(entity)))
        val matrix = pose.last()
        val radius = if (far) 0.045 else 0.028
        val facing = atan2(camera.z - top.z, camera.x - top.x) + PI / 2
        val grip = entity.firstPassenger?.let {
            val front = Vec3.directionFromRotation(0f, it.yRot).scale(it.bbWidth * 0.48)
            Vec3(front.x, min(top.y, it.bbHeight * 0.66), front.z)
        } ?: top
        val pinned = entity.getPhase() == FastRopeEntity.Phase.READY || entity.isVehicle
        val amplitude = min(1.0, max(0.0, grip.y - bottom.y) / 3.0)
        for (side in 0 until sides) {
            val a = if (far) facing else side * PI / 2
            val b = a + if (far) PI else PI / 2
            val ax = cos(a) * radius
            val az = sin(a) * radius
            val bx = cos(b) * radius
            val bz = sin(b) * radius
            val shade = if (side % 2 == 0) 110 else 83
            fun vertex(p: Vec3, dx: Double, dz: Double, u: Float, v: Float, color: Int) {
                out.addVertex(matrix.pose(), (p.x + dx).toFloat(), p.y.toFloat(), (p.z + dz).toFloat())
                    .setColor(color, color * 9 / 10, color * 7 / 10, 255).setUv(u, v)
                    .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light)
                    .setNormal(matrix, 0f, 1f, 0f)
            }
            var last = top
            var v = 0f
            for (i in 0..count) {
                if (i == 0 && grip === top) continue
                val t = i.toDouble() / count
                val weight = if (pinned) 1.4 * t * (1 - t) else t * t * (3 - 2 * t)
                val point = grip.lerp(bottom, t).add(swing.scale(weight * amplitude))
                val end = v + last.distanceTo(point).toFloat() * 3f
                val color = if (i == count && !far) 157 else shade
                vertex(last, ax, az, 0f, v, color)
                vertex(point, ax, az, 0f, end, color)
                vertex(point, bx, bz, 1f, end, color)
                vertex(last, bx, bz, 1f, v, color)
                last = point
                v = end
            }
        }
    }
}
