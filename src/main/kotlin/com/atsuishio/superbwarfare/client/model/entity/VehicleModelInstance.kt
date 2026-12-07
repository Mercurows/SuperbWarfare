package com.atsuishio.superbwarfare.client.model.entity

import com.atsuishio.superbwarfare.entity.vehicle.model.isVehicleObbBoneName
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BoneState

/**
 * A [com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance] subclass that pre-computes bone groups at construction time,
 * so the renderer can access them without any cache or per-frame regex matching.
 */
open class VehicleModelInstance(base: BakedBedrockModel) : BakedModelInstance(base) {
    val boneGroups: VehicleModelBoneGroups = VehicleModelBoneGroups.compute(this)

    /**
     * `obb_` 前缀骨骼只用于数据（如命中判定 OBB 几何），其 cube 与子树绝不渲染。
     *
     * 这些骨骼由 [com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener] 的保留规则
     * 烘焙为独立运行时骨骼，因此可以通过 [BoneState.visible] 屏蔽；而 [BoneState.reset] 会把
     * visible 复位为 true，所以创建时与每次 [resetPose] 后都要重新隐藏。
     */
    private val hiddenObBones: List<BoneState> = boneIndexes.filter { isVehicleObbBoneName(it.name()) }

    private val numberedMountBones = mutableMapOf<String, List<BoneState>>()

    init {
        hideObBones()
    }

    override fun resetPose() {
        super.resetPose()
        hideObBones()
    }

    private fun hideObBones() {
        for (bone in hiddenObBones) {
            bone.visible = false
        }
    }

    open fun getMountBones(name: String, multiple: Boolean): List<BoneState> {
        val base = getBone(name)
        if (!multiple && base != null) return listOf(base)

        val numbered = numberedMountBones.getOrPut(name) {
            boneIndexes.asSequence()
                .filter { it.name().startsWith(name) }
                .mapNotNull { bone ->
                    val index = bone.name().substring(name.length).toIntOrNull() ?: return@mapNotNull null
                    if (index > 0) index to bone else null
                }
                .sortedBy { it.first }
                .map { it.second }
                .toList()
        }

        if (numbered.isEmpty()) return listOfNotNull(base)
        return if (multiple) numbered else numbered.take(1)
    }
}
