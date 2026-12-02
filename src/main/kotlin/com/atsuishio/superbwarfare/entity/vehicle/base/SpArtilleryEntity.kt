package com.atsuishio.superbwarfare.entity.vehicle.base

import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level

open class SpArtilleryEntity(type: EntityType<*>, world: Level) : ArtilleryEntity(type, world) {
    override fun canBind() = true

    /** FH-77BW / PLZ-05：第一人称直接控制时让 shootVec 同步当前炮塔世界朝向 */
    override fun controlledShootVec(controller: net.minecraft.world.entity.Entity): org.joml.Vector3f {
        return getShootVec("Main", 1f).toVector3f()
    }
}
