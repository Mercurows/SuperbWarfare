package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.tools.tag
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.item.misc.TowlineItem
import com.atsuishio.superbwarfare.network.message.receive.TowLinkMessage
import com.atsuishio.superbwarfare.physics.towing.TowAnchor
import com.atsuishio.superbwarfare.tools.clientLevel
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import org.joml.Matrix4f
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal object ClientTowManager {
    private val type = ModRenderTypes.TOW_RIBBON.apply(loc("textures/item/towline_chain.png"))
    private val links = linkedMapOf<String, Visual>()
    private val visible = arrayListOf<Visual>()
    private val nearest = compareBy<Visual> { it.distance }
    private val active = ArrayList<Visual>(8)
    private var nextPreviewTick = 0L
    private var frame = 0L
    private var previousTime = 0L
    private var terrainBudget = 0
    private var previewText = ""

    private class Visual(val msg: TowLinkMessage) {
        val a = TowAnchor(Vec3(msg.ax, msg.ay, msg.az))
        val b = TowAnchor(Vec3(msg.bx, msg.by, msg.bz))
        val curve = TowCurve(msg.length)
        var lastFrame = -1L
        var distance = 0.0
        var cursor = 0
        val contacts = Array(41) { Vector3d(Double.NaN) }
        var previous: Vec3? = null
        var current: Vec3? = null
        val block = BlockPos.MutableBlockPos()

        fun first(level: ClientLevel) = level.getEntity(msg.firstId)?.takeIf { it.stringUUID == msg.first }
        fun second(level: ClientLevel) = level.getEntity(msg.secondId)?.takeIf { it.stringUUID == msg.second }

        fun surface(level: ClientLevel) {
            val n = curve.segments
            if (n <= 1) return
            // 轮流刷新节点高度，约束迭代复用缓存
            repeat(minOf(4, n - 1, terrainBudget)) {
                cursor = cursor % (n - 1) + 1
                val i = cursor
                val p = curve.nodes[i]
                // 下垂曲线初始可能已穿进地面，从挂点高度向下找第一层支撑
                val y = min(curve.start.y, curve.end.y)
                val top = if (curve.floors[i].isFinite()) p.y + 0.35 else max(p.y + 0.25, y)
                contacts[i].set(p)
                block.set(p.x, top, p.z)
                var floor = Double.NEGATIVE_INFINITY
                for (dy in 0..3) {
                    if (terrainBudget == 0) return
                    terrainBudget--
                    if (!level.hasChunkAt(block)) break
                    val shape = level.getBlockState(block).getCollisionShape(level, block)
                    if (!shape.isEmpty) {
                        val height = shape.max(Direction.Axis.Y, p.x - block.x, p.z - block.z)
                        if (height.isFinite()) {
                            floor = block.y + height + 0.05
                            break
                        }
                    }
                    block.move(Direction.DOWN)
                }
                curve.floors[i] = floor
            }
        }
    }

    fun receive(msg: TowLinkMessage) {
        if (msg.dimension != clientLevel?.dimension()?.location()?.toString()) return
        if (msg.length <= 0.0) links.remove(msg.key)
        else if (links[msg.key]?.msg != msg) links[msg.key] = Visual(msg)
    }

    fun clear() {
        links.clear()
        visible.clear()
        active.clear()
        previousTime = 0
        nextPreviewTick = 0L
        previewText = ""
    }

    fun leave(entity: Entity) {
        if (links.isEmpty()) return
        val level = clientLevel ?: return
        links.values.removeIf {
            when (entity.stringUUID) {
                it.msg.first -> it.second(level) == null
                it.msg.second -> it.first(level) == null
                else -> false
            }
        }
    }

    fun tick(event: ClientTickEvent.Post) {
        if (mc.isPaused) return
        val level = clientLevel ?: return
        for (v in links.values) {
            val e = v.second(level) ?: continue
            if (e is VehicleEntity) continue
            val center = e.boundingBox.center
            v.previous = v.current?.takeIf { it.distanceToSqr(center) < 256.0 } ?: center
            v.current = center
        }
    }

    fun render(level: ClientLevel, event: RenderLevelStageEvent, buffers: MultiBufferSource.BufferSource) {
        preview(level, event, buffers)
        active.clear()
        visible.clear()
        if (links.isEmpty()) return
        val eye = event.camera.position
        val partial = event.partialTick.getGameTimeDeltaPartialTick(true)
        frame++
        val time = System.nanoTime()
        val seconds = if (mc.isPaused || previousTime == 0L) 0.0 else (time - previousTime) * 1e-9
        previousTime = time
        for (v in links.values) {
            val from = v.first(level) as? VehicleEntity ?: continue
            val to = v.second(level) ?: continue
            val a = MovingPlatformCompat.toWorldPos(v.a.world(from, partial), from)
            val center = if (to is VehicleEntity) v.b.world(to, partial)
                else v.previous?.lerp(v.current ?: to.boundingBox.center, partial.toDouble()) ?: to.boundingBox.center
            val b = MovingPlatformCompat.toWorldPos(center, to)
            val delta = b.subtract(a)
            val t = (eye.subtract(a).dot(delta) / max(1e-9, delta.lengthSqr())).coerceIn(0.0, 1.0)
            v.distance = a.add(delta.scale(t)).distanceToSqr(eye)
            if (v.distance > 96 * 96 || !event.frustum.isVisible(AABB(a, b).inflate(v.msg.length * 0.5 + 0.3))) continue
            v.curve.start.set(a.x, a.y, a.z)
            v.curve.end.set(b.x, b.y, b.z)
            visible.add(v)
        }
        if (visible.isEmpty()) return
        visible.sortWith(nearest)
        val consumer = buffers.getBuffer(type)
        val matrix = event.poseStack.last().pose()
        terrainBudget = 32
        for (v in visible) {
            if (v.lastFrame != frame - 1) v.curve.reset()
            v.lastFrame = frame
            val curve = v.curve
            val near = v.distance < 24 * 24 && active.size < 8 && curve.start.distance(curve.end) < curve.length
            if (near) {
                active.add(v)
                for (i in 1 until curve.segments) {
                    val cached = v.contacts[i]
                    val node = curve.nodes[i]
                    if (abs(node.x - cached.x) > 0.6 || abs(node.z - cached.z) > 0.6)
                        curve.floors[i] = Double.NEGATIVE_INFINITY
                }
            }
            curve.sample(seconds, near, if (v.distance > 64 * 64) 6 else 14)
            draw(curve, eye, matrix, consumer)
        }
        // 每帧换一条链优先采样地面
        if (!mc.isPaused && active.isNotEmpty()) {
            val count = active.size
            for (i in 0 until count) {
                active[(i + (frame % count).toInt()) % count].surface(level)
                if (terrainBudget == 0) break
            }
        }
        buffers.endBatch(type)
    }

    private val axis = Vector3d()
    private val side = Vector3d()
    private val up = Vector3d()
    private val lastSide = Vector3d()
    private val lastUp = Vector3d()

    private fun draw(c: TowCurve, eye: Vec3, pose: Matrix4f, out: VertexConsumer) {
        var u = 0f
        lastSide.zero()
        for (i in 1..c.segments) {
            val a = c.nodes[i - 1]
            val b = c.nodes[i]
            val size = b.sub(a, axis).length()
            if (size < 1e-6 || !size.isFinite()) continue
            axis.div(size)
            side.set(lastSide).fma(-lastSide.dot(axis), axis)
            if (side.lengthSquared() < 1e-8) {
                if (abs(axis.y) < 0.99) side.set(-axis.z, 0.0, axis.x)
                else side.set(0.0, axis.z, -axis.y)
            }
            side.normalize(0.25)
            axis.cross(side, up)
            if (u == 0f) {
                lastSide.set(side)
                lastUp.set(up)
            }
            val next = u + (size * 2).toFloat()
            quad(a, b, lastSide, side, eye, pose, out, u, next)
            quad(a, b, lastUp, up, eye, pose, out, u, next)
            lastSide.set(side)
            lastUp.set(up)
            u = next
        }
    }

    private fun quad(a: Vector3d, b: Vector3d, x: Vector3d, y: Vector3d,
                     eye: Vec3, pose: Matrix4f, out: VertexConsumer, u: Float, v: Float) {
        vertex(a, x, 1, u, eye, pose, out)
        vertex(a, x, -1, u, eye, pose, out)
        vertex(b, y, -1, v, eye, pose, out)
        vertex(b, y, 1, v, eye, pose, out)
    }

    private fun vertex(p: Vector3d, normal: Vector3d, sign: Int, u: Float,
                       eye: Vec3, pose: Matrix4f, out: VertexConsumer) {
        out.addVertex(pose, (p.x - eye.x + sign * normal.x).toFloat(), (p.y - eye.y + sign * normal.y).toFloat(),
            (p.z - eye.z + sign * normal.z).toFloat()).setColor(255, 255, 255, 255)
            .setUv(u, if (sign > 0) 1f else 0f)
    }

    private fun preview(level: ClientLevel, event: RenderLevelStageEvent, buffers: MultiBufferSource.BufferSource) {
        val player = mc.player ?: return
        val stack = player.mainHandItem
        if (stack.item !is TowlineItem || mc.options.hideGui) {
            previewText = ""
            return
        }
        val target = (mc.hitResult as? EntityHitResult)?.entity ?: return
        val anchor = TowAnchor.select(player, target, event.partialTick.getGameTimeDeltaPartialTick(true)) ?: return
        val end = anchor.world(target, event.partialTick.getGameTimeDeltaPartialTick(true))
        val tag = stack.tag
        val from = tag?.let { level.getEntity(it.getInt("TowEntityId")) as? VehicleEntity }
        val start = if (from != null && from.stringUUID == tag.getString("TowTarget"))
            TowAnchor.read(tag.getCompound("TowAnchor"))?.world(from, event.partialTick.getGameTimeDeltaPartialTick(true)) else null
        if (target !is VehicleEntity && start == null) return
        val eye = event.camera.position
        val size = if (anchor.preset.isEmpty()) 0.06 else 0.10
        val box = AABB.ofSize(end.subtract(eye), size * 2, size * 2, size * 2)
        val lines = RenderType.lines()
        val out = buffers.getBuffer(lines)
        val distance = start?.distanceTo(end) ?: 0.0
        val length = TowAnchor.length(distance)
        val breakDistance = VehicleConfig.TOW_BREAK_DISTANCE.get()
        val invalid = distance > length || target === from || breakDistance > 0 && distance > breakDistance
        val red = if (invalid) 1f else 0.15f
        val green = if (invalid) 0.15f else 1f
        LevelRenderer.renderLineBox(event.poseStack, out, box, red, green, 0.4f, 1f)
        if (start != null) {
            val a = start.subtract(eye)
            val b = end.subtract(eye)
            val dir = b.subtract(a).normalize()
            val pose = event.poseStack.last()
            for (p in listOf(a, b)) out.addVertex(pose.pose(), p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
                .setColor(red, green, 0.4f, 1f).setNormal(pose, dir.x.toFloat(), dir.y.toFloat(), dir.z.toFloat())
            if (level.gameTime >= nextPreviewTick || previewText.isEmpty()) {
                val text = "%.1f m / %.1f m".format(distance, length)
                nextPreviewTick = level.gameTime + 4
                player.displayClientMessage(Component.literal(text), true)
                previewText = text
            }
        }
        buffers.endBatch(lines)
    }
}
