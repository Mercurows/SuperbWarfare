package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.client.lighting.ProjectileLightHelper
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.tools.ParticleTool
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.sendPacket
import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ThreadLocalRandom

/**
 * Clientbound network packet containing explosion metadata and spatial coordinates.
 *
 * Uses the supplied particle tier directly; only the client flash radius is randomized here.
 *
 * @author paralax034
 * @since 0.8.9.1
 */
@RegisterPacket
@Serializable
data class ExplosionParticleMessage(
    val type: ParticleTool.ParticleType,
    val x: Double,
    val y: Double,
    val z: Double
) : ClientPacketPayload() {

    override fun PayloadContext.handler() {
        val player = localPlayer ?: return
        val level = player.level()
        val pos = Vec3(x, y, z)

        // LumenFX emits its own moving light from the fireball animation clock.
        if (type != ParticleTool.ParticleType.LARGE && type != ParticleTool.ParticleType.HUGE) {
            val flashScale = 0.75f + ThreadLocalRandom.current().nextFloat() * 0.50f
            val flashRadius = (type.baseFlashRadius * flashScale).coerceAtLeast(1.5f)
            ProjectileLightHelper.emitExplosionFlashDirect(level, pos, flashRadius)
        }
        ParticleTool.spawnExplosionParticlesClient(type, level, pos)
    }

    companion object {

        /**
         * Sends the explosion particle message to all players in the same dimension.
         */
        @JvmStatic
        fun sendToNearbyPlayers(
            level: ServerLevel,
            type: ParticleTool.ParticleType,
            pos: Vec3
        ) {
            for (player in level.players()) {
                if (player.position().distanceToSqr(pos) < 4096 * 4096) {
                    player.sendPacket(ExplosionParticleMessage(type, pos.x, pos.y, pos.z))
                }
            }
        }
    }
}
