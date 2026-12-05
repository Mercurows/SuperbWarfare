package com.atsuishio.superbwarfare.client.renderer.entity

import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import com.mojang.blaze3d.vertex.PoseStack
import org.joml.Matrix3f
import org.joml.Matrix4f

/**
 * 载具挂载显示：把弹体/物品模型内部的定位骨骼（默认 `mounted_pos`）的**位置与旋转**
 * 一起对齐到挂载骨骼的局部坐标系。
 *
 * 调用时机：在渲染器自己的基础变换（缩放、朝向等）**之后**、真正绘制模型之前调用。
 * 骨骼没有旋转时等价于只做平移对齐；骨骼带旋转时（例如绕 Z 转 180°），挂载物会一起翻转。
 */
object MountDisplayAnchors {
    @JvmStatic
    fun apply(poseStack: PoseStack, instance: BakedModelInstance?, anchorBone: String): Boolean {
        val bone = instance?.getBone(anchorBone) ?: return false
        val pivot = bone.definition()
        val transform = Matrix4f()
            .translate(-pivot.pivotX(), -pivot.pivotY(), -pivot.pivotZ())
            .mul(Matrix4f(bone.getGlobalTransform(instance)).invert())
        poseStack.mulPoseMatrix(transform)
        // PoseStack.mulPoseMatrix 只更新 pose、不更新 normal，旋转后必须同步法线，否则会被剔除误判为缺面
        poseStack.last().normal().mul(Matrix3f(transform))
        return true
    }
}
