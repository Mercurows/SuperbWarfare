package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.animation.entity.BasicProjectileAnimationInstance
import com.atsuishio.superbwarfare.resource.model.ProjectileModelReloadListener
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BakedModelInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType

interface BasicGeoProjectileEntity {
    fun getAnimationInstance(): BasicProjectileAnimationInstance<*>? = null

    fun getEmissiveTexture(): ResourceLocation? = null

    fun getHiddenTicks(): Int = 0

    fun getFlareHiddenTicks(): Int = 3

    fun getModelInstance(): BakedModelInstance? {
        val id = EntityType.getKey((this as Entity).type)
        return ProjectileModelReloadListener.getModel(
            Mod.rl(id.namespace, "models/bedrock/projectile/${id.path}.geo.json")
        )?.createInstance()
    }
}
