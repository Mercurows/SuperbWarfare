package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayAnchors
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayRenderer
import com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity
import com.atsuishio.superbwarfare.entity.projectile.BounceProjectile
import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.github.mcmodderanchor.simplebedrockmodel.v1.client.renderer.BedrockModelRenderTypes
import com.maydaymemory.mae.basic.ArrayPoseBuilder
import com.maydaymemory.mae.basic.ZYXBoneTransformFactory
import com.maydaymemory.mae.blend.EulerAdditiveBlender
import com.maydaymemory.mae.blend.SimpleEulerAdditiveBlender
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType

open class BasicProjectileRenderer<T>(manager: EntityRendererProvider.Context, private val modelScale: Float = 1f) :
    EntityRenderer<T>(manager), MountDisplayRenderer where T : Entity, T : BasicGeoProjectileEntity {
    private var bouncePose: BounceModelPose? = null

    override fun getTextureLocation(entity: T): ResourceLocation {
        val id = EntityType.getKey(entity.type)
        return Mod.rl(id.namespace, "textures/bedrock/projectile/${id.path}.png")
    }

    override fun shouldShowName(pEntity: T): Boolean {
        return false
    }

    override fun shouldRender(
        pLivingEntity: T,
        pCamera: Frustum,
        pCamX: Double,
        pCamY: Double,
        pCamZ: Double
    ): Boolean {
        return true
    }

    override fun render(
        entity: T,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        renderProjectile(entity, yaw, partialTick, poseStack, buffer, packedLight, null, false)
    }

    override fun renderWithMountAnchor(
        entity: Entity,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        anchorBone: String
    ) {
        val projectile = entity as? T ?: return
        renderProjectile(projectile, yaw, partialTick, poseStack, buffer, packedLight, anchorBone, true)
    }

    private fun renderProjectile(
        entity: T,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
        anchorBone: String?,
        mountDisplay: Boolean
    ) {
        if (entity is FastThrowableProjectile) {
            if (entity.syncedTick <= entity.getHiddenTicks()) return
        } else {
            if (entity.tickCount <= entity.getHiddenTicks()) return
        }

        val instance = entity.getModelInstance() ?: return

        // 挂载显示使用的是 EntityType.create 出来的临时假实体，它并没有真正加入 level。
        // 只有真正存在于世界中的弹体才推进/应用动画，否则挂载在载具上的弹体会反复播放自身动画。
        val existsInWorld = entity.level().getEntity(entity.id) === entity

        // 先应用动画，这样 mounted_pos 之类的定位骨骼也能拿到动画后的姿态
        val animation = entity.getAnimationInstance()
        if (animation != null && existsInWorld) {
            animation.context.partialTick = partialTick
            animation.tick()
            instance.applyPose(BLENDER.blend(instance.bindPose, animation.getPose()))
        }

        poseStack.pushPose()

        val hasMountAnchor = mountDisplay && anchorBone != null && instance.getBone(anchorBone) != null
        if (entity is BounceProjectile && existsInWorld && !mountDisplay) {
            val model = instance.baseModel()
            val pose = bouncePose?.takeIf { it.model === model } ?: BounceModelPose(model).also { bouncePose = it }
            pose.apply(poseStack, entity, partialTick, modelScale)
        } else {
            val lookYawDeg = VehicleVecUtils.getYRotFromVector(entity.lookAngle).toFloat()
            val lookPitchDeg = -VehicleVecUtils.getXRotFromVector(entity.lookAngle).toFloat() + 180f

            val mountYawDeg = if (mountDisplay) 180f else 0f

            // 有挂载定位骨骼时，定位矩阵自己会把模型中心移到挂载点，不再额外做 bbHeight/2 居中
            if (!hasMountAnchor) {
                poseStack.translate(0f, entity.bbHeight / 2, 0f)
            }
            poseStack.scale(modelScale, modelScale, modelScale)

            // 十分鬼畜而神秘的写法，直接用yaw的话会导致弹体在+-180°偏航时抽搐，遂采用这种脱裤子放屁的写法
            poseStack.mulPose(Axis.YP.rotationDegrees(lookYawDeg + mountYawDeg))
            poseStack.mulPose(Axis.XP.rotationDegrees(lookPitchDeg))
            poseStack.mulPose(Axis.ZP.rotationDegrees(180f))
        }

        // 把 mounted_pos 骨骼的“位置 + 角度”一起吸收进模型变换：
        // 最终挂载模型以该骨骼的局部坐标系为原点/朝向，所以骨骼的旋转会直接带动挂载物旋转。
        if (hasMountAnchor) {
            MountDisplayAnchors.apply(poseStack, instance, anchorBone!!)
        }

        val flare = instance.getBone("flare")
        val flag = flare != null
        if (flag) {
            flare.visible = false
        }

        // dummy 和挂载模型随父骨骼变换，不能用独立实体的视角做法线剔除。
        val skipNormalVisibilityCull = mountDisplay || !existsInWorld
        instance.renderToBuffer(
            poseStack,
            buffer,
            RenderType.entityCutout(getTextureLocation(entity)),
            BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
            packedLight,
            OverlayTexture.NO_OVERLAY,
            1f, 1f, 1f, 1f,
            skipNormalVisibilityCull
        )

        val texture = entity.getEmissiveTexture()
        if (texture != null) {
            instance.renderToBuffer(
                poseStack,
                buffer,
                RenderType.entityCutout(getTextureLocation(entity)),
                BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                skipNormalVisibilityCull
            )
        }

        val flag2 = if (entity is FastThrowableProjectile) {
            entity.syncedTick > entity.getFlareHiddenTicks()
        } else {
            entity.tickCount > entity.getFlareHiddenTicks()
        }

        if (flag && flag2) {
            flare.visible = true
            flare.rotation.mul(Axis.ZP.rotationDegrees(2.5f * (Math.random().toFloat() - 0.5f)))
            flare.xScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            flare.yScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            flare.zScale = ((2 * Math.random() - 1) * 0.4f + 1.6).toFloat()
            instance.renderSingleBonePass(
                poseStack,
                instance.getIndex("flare"),
                buffer.getBuffer(RenderType.eyes(FLARE_TEXTURE)),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                true,
                false
            )
        }

        poseStack.popPose()
    }

    companion object {
        val BLENDER: EulerAdditiveBlender = SimpleEulerAdditiveBlender(ZYXBoneTransformFactory()) { ArrayPoseBuilder() }
        val FLARE_TEXTURE = loc("textures/bedrock/projectile/flare.png")
    }
}
