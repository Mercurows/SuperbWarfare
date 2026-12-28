package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level
import kotlin.math.PI

open class Ju87Entity(type: EntityType<Ju87Entity>, world: Level) : VehicleEntity(type, world) {

    var smallPropellerO = 0f
    var smallPropeller = 0f

    override fun baseTick() {
        super.baseTick()
        if (level().isClientSide) {
            smallPropellerO = smallPropeller % (2 * PI).toFloat()
            smallPropeller = smallPropellerO + VehiclePhysics.worldMotion(this).dot(lookAngle).toFloat()
        }
    }
}
