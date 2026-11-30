package com.atsuishio.superbwarfare.client.renderer.projectile

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.client.renderer.entity.MountDisplayRenderer
import com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity
import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils
import com.github.mcmodderanchor.simplebedrockmodel.v1.client.renderer.BedrockModelRenderTypes
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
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
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import org.joml.Matrix4f
import org.joml.Vector3f

open class BasicProjectileRenderer<T>(manager: EntityRendererProvider.Context, private val modelScale: Float = 1f) :
    EntityRenderer<T>(manager), MountDisplayRenderer where T : Entity, T : BasicGeoProjectileEntity {
    override fun getTextureLocation(entity: T): ResourceLocation {
        val (_, namespace, id) = entity.type.descriptionId.split(".")
        return ResourceLocation.fromNamespaceAndPath(namespace, "textures/bedrock/projectile/$id.png")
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

        // 先应用动画，这样 mounted_pos 之类的定位骨骼也能拿到动画后的姿态
        val animation = entity.getAnimationInstance()
        if (animation != null) {
            animation.context.partialTick = partialTick
            animation.tick()
            instance.applyPose(BLENDER.blend(instance.bindPose, animation.getPose()))
        }

        poseStack.pushPose()

        val lookYawDeg = VehicleVecUtils.getYRotFromVector(entity.lookAngle).toFloat()
        val lookPitchDeg = -VehicleVecUtils.getXRotFromVector(entity.lookAngle).toFloat() + 180f

        // 载具挂载显示：
        // 1) 模型含 mounted_pos 定位骨骼时，把它对齐到载具挂载骨骼原点，省去手调 Display.Offset；
        // 2) 弹体渲染器原本是“模型前方(-Z) → 挂载坐标系 +Z”，挂到载具上会面向车尾，
        //    所以挂载显示时整体绕本地 Y 旋转 180°，让挂载物面向载具/挂载骨骼前方。
        val mountYawDeg = if (mountDisplay) 180f else 0f

        if (mountDisplay && anchorBone != null) {
            mountAnchorOffset(entity, instance, anchorBone, lookYawDeg + mountYawDeg)?.let { anchor ->
                poseStack.translate(-anchor.x, -anchor.y, -anchor.z)
            }
        }

        poseStack.translate(0f, entity.bbHeight / 2, 0f)
        poseStack.scale(modelScale, modelScale, modelScale)

        // 十分鬼畜而神秘的写法，直接用yaw的话会导致弹体在+-180°偏航时抽搐，遂采用这种脱裤子放屁的写法
        poseStack.mulPose(Axis.YP.rotationDegrees(lookYawDeg + mountYawDeg))
        poseStack.mulPose(Axis.XP.rotationDegrees(lookPitchDeg))
        poseStack.mulPose(Axis.ZP.rotationDegrees(180f))

        val flare = instance.getBone("flare")
        val flag = flare != null
        if (flag) {
            flare.visible = false
        }

        instance.renderToBuffer(
            poseStack,
            buffer,
            RenderType.entityCutout(getTextureLocation(entity)),
            BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
            packedLight,
            OverlayTexture.NO_OVERLAY
        )

        val texture = entity.getEmissiveTexture()
        if (texture != null) {
            instance.renderToBuffer(
                poseStack,
                buffer,
                RenderType.entityCutout(getTextureLocation(entity)),
                BedrockModelRenderTypes.polyMeshCutout(getTextureLocation(entity)),
                packedLight,
                OverlayTexture.NO_OVERLAY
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

    /**
     * 计算 [anchorBone] 在弹体渲染器本地坐标系中的位置（包含弹体渲染器自己的
     * `translate(0, bbHeight/2, 0) * scale(modelScale) * 朝向` 变换）。
     *
     * 调用方在应用这些基础变换**之前**把 poseStack 平移 `-该值`，
     * 就能让定位骨骼正好落在 poseStack 原点，也就是载具挂载骨骼的位置。
     */
    private fun mountAnchorOffset(
        entity: T,
        instance: BakedModelInstance,
        anchorBone: String,
        yawDeg: Float
    ): Vector3f? {
        val bone = instance.getBone(anchorBone) ?: return null
        val pivot = bone.definition()
        val bonePosition = bone.getGlobalTransform(instance)
            .transformPosition(Vector3f(pivot.pivotX(), pivot.pivotY(), pivot.pivotZ()))

        val transform = Matrix4f()
            .translate(0f, entity.bbHeight / 2, 0f)
            .scale(modelScale, modelScale, modelScale)
            .rotateY(yawDeg * Mth.DEG_TO_RAD)
            .rotateX((-VehicleVecUtils.getXRotFromVector(entity.lookAngle).toFloat() + 180f) * Mth.DEG_TO_RAD)
            .rotateZ(180f * Mth.DEG_TO_RAD)

        return transform.transformPosition(bonePosition)
    }

    companion object {
        val BLENDER: EulerAdditiveBlender = SimpleEulerAdditiveBlender(ZYXBoneTransformFactory()) { ArrayPoseBuilder() }
        val FLARE_TEXTURE = loc("textures/bedrock/projectile/flare.png")
    }
}
