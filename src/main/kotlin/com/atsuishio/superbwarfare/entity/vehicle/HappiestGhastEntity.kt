package com.atsuishio.superbwarfare.entity.vehicle

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.particle.CannonMuzzleFlareOption
import com.atsuishio.superbwarfare.entity.vehicle.base.ArtilleryEntity
import com.atsuishio.superbwarfare.item.misc.firingParameters
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.randomPos
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3

open class HappiestGhastEntity(type: EntityType<HappiestGhastEntity>, world: Level) : ArtilleryEntity(type, world) {

    /** 主驾驶用键盘驾驶飞艇，鼠标用于直接瞄准主/副炮塔。 */
    override val pilotCanControlTurrets: Boolean = true

    fun missileLaunchEffect(serverLevel: ServerLevel, pos: Vec3, direct: Vec3) {
        for (i in 0..10) {
            val s = 0 + 0.03 * i
            val position = pos.add(direct.scale(1.2 * i))
            Mod.queueServerWork(i) {
                ParticleTool.sendParticle(
                    serverLevel,
                    ParticleTypes.CLOUD,
                    position.x,
                    position.y,
                    position.z,
                    (1 + 1.3 * i).toInt(),
                    s,
                    s,
                    s,
                    0.002 * i,
                    true
                )
            }
        }

        ParticleTool.spawnDirectionalParticles(
            1,
            0.0,
            serverLevel,
            CannonMuzzleFlareOption(1f, 1f, 1f, 45, 0.88f, 2, 0.05f),
            direct,
            pos.add(direct.scale(3.5)),
            0.15
        )
        ParticleTool.spawnDirectionalParticles(
            1,
            0.0,
            serverLevel,
            CannonMuzzleFlareOption(1f, 1f, 1f, 47, 0.90f, 2, 0.03f),
            direct,
            pos.add(direct.scale(3.5)),
            0.125
        )
        ParticleTool.spawnDirectionalParticles(
            1,
            0.0,
            serverLevel,
            CannonMuzzleFlareOption(1f, 1f, 1f, 48, 0.92f, 2, 0.01f),
            direct,
            pos.add(direct.scale(3.5)),
            0.1
        )
    }

    override fun setTarget(stack: ItemStack, entity: Entity?, weaponName: String) {
        val parameters = stack.firingParameters
        radius = parameters.radius
        originPos = parameters.pos
        val randomPos = originPos.center.randomPos(radius).add(0.0, -1.0, 0.0)
        targetPos = BlockPos.containing(randomPos)
    }

    override fun resetTarget(weaponName: String) {
        if (this.isWreck) return
        val randomPos = originPos.center.randomPos(radius).add(0.0, -1.0, 0.0)
        targetPos = BlockPos.containing(randomPos)
    }

    override fun beforeShoot(living: LivingEntity?, weaponName: String?) {
        val serverLevel = level()
        if (serverLevel is ServerLevel) {
            if (weaponName == "Main" || weaponName == "AAMissile") {
                val pos = getShootPos(weaponName, 1f)
                val direct = getShootVec(weaponName, 1f)
                missileLaunchEffect(serverLevel, pos, direct)
            }
        }
    }

    override fun canBind() = true
}
