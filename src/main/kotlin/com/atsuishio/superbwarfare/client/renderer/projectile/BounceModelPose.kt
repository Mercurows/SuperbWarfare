package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.entity.projectile.BounceProjectile
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

/** 每个烘焙模型只测量一次，包含骨骼变换和 poly_mesh，单位为方块 */
internal class BounceModelPose(val model: BakedBedrockModel) {
    private val center: Vec3
    private val basePitch: Float
    private val heights: FloatArray
    private val frontTilt: Int
    private val backTilt: Int

    init {
        val collector = PositionCollector()
        val instance = model.createInstance()
        val stack = PoseStack()
        model.renderBoneTree(instance, stack, collector, 0, 0, 1f, 1f, 1f, 1f, true, true)
        model.renderBoneTree(instance, stack, collector, 0, 0, 1f, 1f, 1f, 1f, false, true)
        val points = collector.points.ifEmpty { setOf(Vec3.ZERO) }
        val minY = points.minOf { it.y }
        val maxY = points.maxOf { it.y }
        val minZ = points.minOf { it.z }
        val maxZ = points.maxOf { it.z }
        center = Vec3(
            (points.minOf { it.x } + points.maxOf { it.x }) / 2,
            (minY + maxY) / 2, (minZ + maxZ) / 2
        )
        // 将沿 Y 或 Z 建模的弹体统一到长轴水平的姿态
        basePitch = if (maxY - minY > maxZ - minZ) 90f else 0f
        heights = FloatArray(360) { degree ->
            val angle = Math.toRadians((degree + basePitch).toDouble())
            val s = sin(angle)
            val c = cos(angle)
            points.maxOf { (it.z - center.z) * s - (it.y - center.y) * c }.toFloat()
        }
        // 柄部和头部粗细不同的弹体自然倾斜，取两侧中心高度最低的支撑角
        frontTilt = (-35..35).minBy { heights[(360 + it) % 360] }
        backTilt = (-35..35).minBy { heights[180 + it] }
    }

    fun apply(stack: PoseStack, entity: BounceProjectile, partialTick: Float, scale: Float) {
        val tumble = Mth.lerp(partialTick, entity.previousTumble, entity.tumble) % 360f
        val contact = Mth.lerp(partialTick, entity.previousGroundBlend, entity.groundBlend)
        val side = (1f - cos(tumble * Mth.DEG_TO_RAD)) / 2f
        val pitch = (360f + tumble + contact * Mth.lerp(side, frontTilt.toFloat(), backTilt.toFloat())) % 360f
        val index = pitch.toInt()
        val height = Mth.lerp(pitch - index, heights[index], heights[(index + 1) % 360])
        stack.translate(0f, Mth.lerp(contact, entity.bbHeight / 2, height * scale), 0f)
        stack.scale(scale, scale, scale)
        stack.mulPose(Axis.YP.rotationDegrees(-Mth.rotLerp(partialTick, entity.yRotO, entity.yRot)))
        stack.mulPose(Axis.XP.rotationDegrees(basePitch + pitch))
        stack.translate(-center.x, -center.y, -center.z)
    }

    private class PositionCollector : VertexConsumer {
        val points = mutableSetOf<Vec3>()
        override fun vertex(x: Double, y: Double, z: Double) = apply { points.add(Vec3(x, y, z)) }
        override fun color(r: Int, g: Int, b: Int, a: Int) = this
        override fun uv(u: Float, v: Float) = this
        override fun overlayCoords(u: Int, v: Int) = this
        override fun uv2(u: Int, v: Int) = this
        override fun normal(x: Float, y: Float, z: Float) = this
        override fun endVertex() = Unit
        override fun defaultColor(r: Int, g: Int, b: Int, a: Int) = Unit
        override fun unsetDefaultColor() = Unit
    }
}
