package com.atsuishio.superbwarfare.client.animation.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.projectile.BasicGeoProjectileEntity
import com.maydaymemory.mae.basic.Pose
import com.maydaymemory.mae.control.statemachine.AnimationStateMachine
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity

open class BasicProjectileAnimationInstance<T>(
    entity: T,
    loop: Boolean = false,
    loopAnimation: String = "animation.projectile.idle"
) where T : Entity, T : BasicGeoProjectileEntity {
    val context = BasicProjectileContext(entity, getAnimationLocation(entity), loop, loopAnimation)
    private val stateMachine: AnimationStateMachine<BasicProjectileContext<*>> =
        AnimationStateMachine(BasicProjectileStates.INIT, context) { System.nanoTime() }

    fun tick() {
        context.tick()
        stateMachine.tick()
    }

    fun getPose(): Pose {
        return stateMachine.getPose()
    }

    open fun getAnimationLocation(entity: T): ResourceLocation {
        val (_,  namespace, id) = entity.type.descriptionId.split(".")
        return Mod.rl(namespace, "animations/bedrock/projectile/$id.animation.json")
    }
}
