package com.atsuishio.superbwarfare.entity.projectile

import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level

open class BasicProjectileEntity(type: EntityType<out BasicProjectileEntity>, level: Level) :
    FastThrowableProjectile(type, level), BasicGeoProjectileEntity {
    override fun getDefaultItem(): Item = Items.STICK
}
