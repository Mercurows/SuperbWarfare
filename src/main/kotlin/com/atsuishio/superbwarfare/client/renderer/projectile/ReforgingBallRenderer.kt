package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.ClientRenderHandler
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.client.renderer.special.LightningArcRenderer.lightning
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.entity.projectile.ReforgingGravityBallEntity
import com.atsuishio.superbwarfare.entity.projectile.ReforgingLightningBallEntity
import com.kltyton.lumenfx.api.client.EffectHandle
import com.kltyton.lumenfx.api.client.VfxEffects
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.phys.Vec3
import java.util.function.Consumer

abstract class ReforgingBallRenderer<T : Projectile>(
    context: EntityRendererProvider.Context, protected val effect: ResourceLocation,
) : EntityRenderer<T>(context) {

    // Include the whole field and any outgoing arcs, even when the center is off screen.
    override fun shouldRender(entity: T, frustum: Frustum, x: Double, y: Double, z: Double): Boolean {
        if (!super.shouldRender(entity, frustum, x, y, z)) return false
        if (entity is ReforgingLightningBallEntity && entity.lightningArcs.isNotEmpty()) return true
        val radius = if (entity is ReforgingGravityBallEntity && entity.anchored) entity.attackRadius else 2.0
        return frustum.isVisible(entity.boundingBox.expandTowards(entity.xOld - entity.x, entity.yOld - entity.y,
            entity.zOld - entity.z).inflate(maxOf(2.0, radius)))
    }

    /** Returns the scale of the attached particles, or zero to stop emission. */
    protected abstract fun drawBall(entity: T, partialTicks: Float, pose: PoseStack, buffers: MultiBufferSource): Float

    override fun render(
        entity: T, entityYaw: Float, partialTicks: Float,
        pose: PoseStack, buffers: MultiBufferSource, packedLight: Int,
    ) {
        if (ShaderCompat.isRenderingShadowPass()) return
        val offset = ClientRenderHandler.virtualRenderOffset(entity, partialTicks)
        pose.pushPose()
        pose.translate(offset.x, offset.y, offset.z)
        val scale = drawBall(entity, partialTicks, pose, buffers)
        pose.popPose()
        if (scale > 0f && DisplayConfig.ENABLE_SPECIAL_PROJECTILE_EFFECTS.get()) {
            val position = entity.getPosition(partialTicks).add(offset)
            val aura = active[entity]?.takeIf { it.handle.isAlive } ?: spawn(entity, effect, position)?.let {
                it.trackRenderSamples()
                Aura(it).also { aura -> active[entity] = aura }
            }
            if (aura != null) {
                aura.visible = true
                if (entity is ReforgingGravityBallEntity) {
                    // Two clocks keep ignition and overload independent of the hold duration.
                    val elapsed = (entity.level().gameTime - entity.anchorTime + partialTicks).coerceAtLeast(0f)
                    val life = entity.getLife().coerceAtLeast(1).toFloat()
                    val speed = maxOf(0.05f, 3f / life)
                    // World radius is independent of the oversized raster bounds.
                    aura.handle.setMaterialParameters(elapsed * speed, (life - elapsed) * speed, 1.2f * scale, 0f)
                }
                aura.handle.setPose(EffectHandle.Pose(position, 0f, 0f, 0f, 1f, scale))
            }
        }
        super.render(entity, entityYaw, partialTicks, pose, buffers, packedLight)
    }

    companion object {
        private class Aura(val handle: EffectHandle, var visible: Boolean = false) {
            fun stop(entity: Projectile) {
                // close() drains live particles, which would leave the long-lived lens on screen.
                if (entity is ReforgingGravityBallEntity) handle.invalidate() else handle.close()
            }
        }
        private val active = mutableMapOf<Projectile, Aura>()
        private val collapse = loc("reforging/collapse")

        private fun spawn(entity: Projectile, id: ResourceLocation, position: Vec3): EffectHandle? {
            val level = Minecraft.getInstance().level ?: return null
            if (entity.level() !== level || !VfxEffects.hasEffect(id)) return null
            return VfxEffects.spawn(level, id, position, entity.id.toLong())
        }

        fun playCollapse(entity: ReforgingGravityBallEntity) {
            active.remove(entity)?.stop(entity)
            if (!DisplayConfig.ENABLE_SPECIAL_PROJECTILE_EFFECTS.get()) return
            val scale = entity.attackRadius.toFloat().coerceAtLeast(0.32f)
            spawn(entity, collapse, entity.position())?.setPose(EffectHandle.Pose(entity.position(), 0f, 0f, 0f, 1f, scale))
        }

        // Rendering can stop before removal (frustum culling, dimension change).
        fun endFrame(level: ClientLevel?) {
            active.entries.removeIf { (entity, aura) ->
                val expired = !aura.visible || entity.isRemoved || entity.level() !== level
                if (expired) aura.stop(entity)
                aura.visible = false
                expired
            }
        }
    }
}

class ReforgingGravityBallRenderer(context: EntityRendererProvider.Context) :
    ReforgingBallRenderer<ReforgingGravityBallEntity>(context, loc("reforging/gravity")) {

    private val horizon = loc("textures/vfx/reforging/horizon.png")

    init {
        ReforgingGravityBallEntity.playCollapseEffect = Consumer(::playCollapse)
    }

    override fun getTextureLocation(entity: ReforgingGravityBallEntity) = horizon

    override fun drawBall(
        entity: ReforgingGravityBallEntity, partialTicks: Float, pose: PoseStack, buffers: MultiBufferSource,
    ): Float {
        if (entity.collapseVisualPlayed) return 0f
        if (entity.anchored && DisplayConfig.ENABLE_SPECIAL_PROJECTILE_EFFECTS.get() && VfxEffects.hasEffect(effect)) {
            return maxOf(0.32f, entity.attackRadius.toFloat())
        }
        val radius = entity.attackRadius.toFloat() * entity.expansionProgress(partialTicks)
        // In flight, or without special effects, keep a small visible projectile.
        pose.mulPose(entityRenderDispatcher.cameraOrientation())
        quad(pose, buffers, RenderType.entityTranslucentEmissive(horizon), maxOf(0.12f, radius * 0.1f))
        return 0f
    }

    private fun quad(pose: PoseStack, buffers: MultiBufferSource, type: RenderType, radius: Float) {
        val buffer = buffers.getBuffer(type)
        val transform = pose.last()
        fun vertex(x: Float, y: Float, u: Float, v: Float) {
            buffer.vertex(transform.pose(), x, y, 0f).color(255, 255, 255, 255).uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(LightTexture.FULL_BRIGHT)
                .normal(transform.normal(), 0f, 0f, 1f).endVertex()
        }
        vertex(-radius, -radius, 0f, 1f)
        vertex(radius, -radius, 1f, 1f)
        vertex(radius, radius, 1f, 0f)
        vertex(-radius, radius, 0f, 0f)
    }
}

class ReforgingLightningBallRenderer(context: EntityRendererProvider.Context) :
    ReforgingBallRenderer<ReforgingLightningBallEntity>(context, loc("reforging/lightning")) {

    private val texture = loc("textures/bedrock/projectile/reforging_lightning_ball.png")

    override fun getTextureLocation(entity: ReforgingLightningBallEntity) = texture

    override fun drawBall(
        entity: ReforgingLightningBallEntity, partialTicks: Float, pose: PoseStack, buffers: MultiBufferSource,
    ): Float {
        val model = entity.getModelInstance()
        val animation = entity.getAnimationInstance()
        if (model != null && animation != null) {
            animation.context.partialTick = partialTicks
            animation.tick()
            model.applyPose(BasicProjectileRenderer.BLENDER.blend(model.bindPose, animation.getPose()))
            model.getBone("middle_frame")?.visible = false
            val outerFrame = model.getBone("outer_frame")
            val outerVisible = outerFrame?.visible ?: false
            val renderType = RenderType.eyes(texture)
            try {
                outerFrame?.visible = false
                model.renderToBuffer(
                    pose, buffers.getBuffer(renderType),
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY
                )
                if (outerVisible) {
                    outerFrame.visible = true
                    // Tint only the outer cage; keep the inner frame and bright core unchanged.
                    model.renderSingleBone(
                        pose, model.getIndex("outer_frame"), buffers, renderType, renderType,
                        LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY,
                        0.4f, 0.68f, 0.95f, 1f, true
                    )
                }
            } finally {
                outerFrame?.visible = outerVisible
            }
        }

        if (entity.lightningArcs.isEmpty()) return 1f
        val buffer = buffers.getBuffer(ModRenderTypes.REFORGING_GLOW)
        val position = entity.getPosition(partialTicks)
        for (arc in entity.lightningArcs) {
            val end = arc.end.subtract(position)
            lightning(buffer, pose.last().pose(), Vec3.ZERO, end, arc.seed, (arc.ticks - partialTicks) / 4f, maxSegments = 16)
        }
        return 1f
    }
}
