package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.SeekTool
import com.atsuishio.superbwarfare.tools.forceHurt
import com.atsuishio.superbwarfare.tools.sendPacket
import net.minecraft.core.Holder
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3

internal fun VehicleEntity.arcImpact(vec: Vec3, gunData: GunData, shooter: Entity?) {
    val serverLevel = level() as? ServerLevel ?: return

    val aoeDamage = gunData.get(GunProp.EXPLOSION_DAMAGE)
    val range = gunData.get(GunProp.EXPLOSION_RADIUS)

    val entities = SeekTool.Builder(this)
        .withinRange(vec, range)
        .notItsVehicle()
        .baseFilter()
        .noVehicle()
        .notFriendly()
        .isNotMyOwner()
        .build()

    for (e in entities) {
        val dis = vec.distanceTo(e.eyePosition)
        var i = 0f
        while (i < dis) {
            val toVec = vec.vectorTo(e.eyePosition).normalize()
            val pos = vec.add(toVec.scale(i.toDouble()))
            ParticleTool.sendParticle(
                serverLevel,
                ParticleTypes.END_ROD,
                pos.x,
                pos.y,
                pos.z,
                1,
                0.0,
                0.0,
                0.0,
                0.0,
                true
            )
            i += 0.1f
        }

        ParticleTool.sendParticle(
            serverLevel,
            ParticleTypes.LAVA,
            e.x,
            e.eyeY,
            e.z,
            4,
            0.0,
            0.0,
            0.0,
            0.15,
            true
        )
        e.forceHurt(
            ModDamageTypes.causeLaserDamage(this.level().registryAccess(), this, shooter),
            (aoeDamage - Mth.clamp(dis / range, 0.0, 0.75) * aoeDamage).toFloat()
        )

        if (shooter is ServerPlayer) {
            val holder = Holder.direct(ModSounds.INDICATION.get())
            shooter.connection.send(
                ClientboundSoundPacket(
                    holder,
                    SoundSource.PLAYERS,
                    shooter.x,
                    shooter.y,
                    shooter.z,
                    1f,
                    1f,
                    shooter.level().random.nextLong()
                )
            )
            shooter.sendPacket(ClientIndicatorMessage(0, 5))
        }
    }
}
