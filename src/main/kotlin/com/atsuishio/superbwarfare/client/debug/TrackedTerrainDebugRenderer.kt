package com.atsuishio.superbwarfare.client.debug

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.ClientPlayerNetworkEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import kotlin.math.sqrt

/** Draws collision-shape debug edges; the old terrain mesh view has been removed. */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(
    modid = Mod.MODID,
    bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.FORGE,
    value = [Dist.CLIENT],
)
object TrackedTerrainDebugRenderer {
    @SubscribeEvent
    fun onLogout(event: ClientPlayerNetworkEvent.LoggingOut) {
        TrackedTerrainDebugClient.clearAll()
    }

    /**
     * 渲染单个多体载具的真实 Bullet 物理碰撞箱线框（供履带及轮式/船舰/空中/炮台共用）：
     * 黄色 = 车体/机身/船体/底座 OBB，白色 = 轮子/起落架/牵引轮圆柱，绿色 = 履带段，蓝色 = 可动炮塔/炮管 OBB。
     */
    internal fun drawShapeSegments(
        poseStack: PoseStack,
        lines: VertexConsumer,
        renderScale: Double,
        shape: TrackedTerrainDebugClient.ShapeView,
    ) {
        val width = TrackedCollisionDebug.FLOATS_PER_SEGMENT
        val values = shape.segments
        var cursor = 0
        while (cursor + width <= values.size) {
            val kind = values[cursor + 6]
            val color = when {
                kind > 3.5f -> floatArrayOf(0.35f, 0.6f, 1f)
                kind > 2.5f -> floatArrayOf(0.2f, 0.95f, 0.35f)
                kind > 1.5f -> floatArrayOf(0.92f, 0.92f, 0.95f)
                else -> floatArrayOf(1f, 0.86f, 0.15f)
            }
            val a = VehicleRenderTransform.toBakedModel(
                shape.origin[0].toDouble() + values[cursor],
                shape.origin[1].toDouble() + values[cursor + 1],
                shape.origin[2].toDouble() + values[cursor + 2], renderScale,
            )
            val b = VehicleRenderTransform.toBakedModel(
                shape.origin[0].toDouble() + values[cursor + 3],
                shape.origin[1].toDouble() + values[cursor + 4],
                shape.origin[2].toDouble() + values[cursor + 5], renderScale,
            )
            edge(
                poseStack, lines,
                a.x.toFloat(), a.y.toFloat(), a.z.toFloat(),
                b.x.toFloat(), b.y.toFloat(), b.z.toFloat(),
                color,
            )
            cursor += width
        }
    }

    /**
     * Hull boxes are yellow, wheel cylinders white, run boxes green, turret and
     * barrel blue.
     *
     * Called inside the model renderer using its already selected snapshot and
     * PoseStack. No second snapshot sample or entity/world transform is applied.
     * These are Bullet shapes, not the gameplay hurtbox.
     */
    internal fun drawShapes(
        poseStack: PoseStack,
        lines: VertexConsumer,
        tracked: TrackedRenderState,
        shape: TrackedTerrainDebugClient.ShapeView,
    ) {
        if (shape.update != tracked.update) return
        drawShapeSegments(poseStack, lines, tracked.renderScale, shape)
        if (tracked.collision != null) {
            val dynamic = ArrayList<Float>()
            for (side in listOf(tracked.left, tracked.right)) {
                if (side.segments.isEmpty() || !side.segments.all { it.id.startsWith("material_") }) continue
                for (wheel in side.wheels) TrackedCollisionDebug.appendCylinder(dynamic,
                    com.jme3.math.Vector3f(wheel.x.toFloat(), wheel.y.toFloat(), wheel.z.toFloat()),
                    com.jme3.math.Quaternion(wheel.qx.toFloat(), wheel.qy.toFloat(), wheel.qz.toFloat(), wheel.qw.toFloat()),
                    wheel.halfWidth.toFloat(), wheel.radius.toFloat(),
                    TrackedCollisionDebug.KIND_WHEEL)
                for (segment in side.segments) TrackedCollisionDebug.appendBox(dynamic,
                    com.jme3.math.Vector3f(segment.x.toFloat(), segment.y.toFloat(), segment.z.toFloat()),
                    com.jme3.math.Quaternion(segment.qx.toFloat(), segment.qy.toFloat(), segment.qz.toFloat(), segment.qw.toFloat()),
                    com.jme3.math.Vector3f((side.widthM / 2).toFloat(), (side.thickness / 2).toFloat(), (segment.length / 2).toFloat()),
                    TrackedCollisionDebug.KIND_RUN)
            }
            // Recursion is bounded to one edge-only pass; no additional pose is sampled.
            drawShapes(poseStack, lines, tracked.copy(collision = null), TrackedTerrainDebugClient.ShapeView(
                shape.epoch, tracked.update, false, dynamic.toFloatArray(), shape.entityId, shape.origin))
        }
    }

    private fun edge(
        poseStack: PoseStack,
        buffer: VertexConsumer,
        x0: Float,
        y0: Float,
        z0: Float,
        x1: Float,
        y1: Float,
        z1: Float,
        color: FloatArray,
    ) {
        val dx = x1 - x0
        val dy = y1 - y0
        val dz = z1 - z0
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length < 1.0e-5f) return
        val pose = poseStack.last()
        buffer.vertex(pose.pose(), x0, y0, z0)
            .color(color[0], color[1], color[2], 1f)
            .normal(pose.normal(), dx / length, dy / length, dz / length)
            .endVertex()
        buffer.vertex(pose.pose(), x1, y1, z1)
            .color(color[0], color[1], color[2], 1f)
            .normal(pose.normal(), dx / length, dy / length, dz / length)
            .endVertex()
    }
}
