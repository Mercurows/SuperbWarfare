package com.atsuishio.superbwarfare.tools

import com.atsuishio.superbwarfare.Mod.Companion.queueServerWork
import com.atsuishio.superbwarfare.client.particle.CannonMuzzleFlareOption
import com.atsuishio.superbwarfare.client.particle.CustomCloudOption
import com.atsuishio.superbwarfare.client.renderer.special.LumenExplosionFx
import com.atsuishio.superbwarfare.client.renderer.special.ExplosionParticleRenderer
import com.atsuishio.superbwarfare.init.ModParticleTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.network.message.receive.ExplosionParticleMessage
import com.atsuishio.superbwarfare.network.message.receive.ShakeClientMessage
import com.atsuishio.superbwarfare.tools.SoundTool.playDistantSound
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

object ParticleTool {
    @JvmStatic
    fun <T : ParticleOptions> sendParticle(
        level: ServerLevel, particle: T, x: Double, y: Double, z: Double, count: Int,
        xOffset: Double, yOffset: Double, zOffset: Double, speed: Double, force: Boolean
    ) {
        for (serverPlayer in level.players()) {
            sendParticle(level, particle, x, y, z, count, xOffset, yOffset, zOffset, speed, force, serverPlayer)
        }
    }

    @JvmStatic
    fun <T : ParticleOptions> sendParticle(
        level: ServerLevel, particle: T, x: Double, y: Double, z: Double, count: Int,
        xOffset: Double, yOffset: Double, zOffset: Double, speed: Double, force: Boolean, viewer: ServerPlayer
    ) {
        level.sendParticles(viewer, particle, force, x, y, z, count, xOffset, yOffset, zOffset, speed)
    }

    @JvmStatic
    fun spawnExplosionParticles(type: ParticleType?, level: Level, pos: Vec3) {
        var type = type
        if (type == null) {
            type = ParticleType.MINI
        }

        if (level is ServerLevel) {
            // Server side: play sounds and send a single packet to clients for local rendering
            playExplosionSounds(type, level, pos)
            playExplosionShake(type, level, pos)
            ExplosionParticleMessage.sendToNearbyPlayers(level, type, pos)
        } else {
            // Client side: spawn particles directly (called from ExplosionParticleMessage handler)
            spawnExplosionParticlesClient(type, level, pos)
        }
    }

    @JvmStatic
    fun spawnExplosionParticlesClient(type: ParticleType, level: Level, pos: Vec3) {
        LumenExplosionFx.enqueue(level, pos, type)
    }

    private fun playExplosionSounds(type: ParticleType, level: ServerLevel, pos: Vec3) {
        when (type) {
            ParticleType.MINI -> {
                level.playSound(
                    null,
                    BlockPos.containing(pos.x, pos.y + 1, pos.z),
                    ModSounds.MINI_EXPLOSION.get(),
                    SoundSource.BLOCKS,
                    4f,
                    1f
                )
            }

            ParticleType.SMALL -> {
                playDistantSound(level, ModSounds.EXPLOSION_CLOSE.get(), pos, 2f, 1f, null)
                playDistantSound(level, ModSounds.EXPLOSION_FAR.get(), pos, 8f, 1f, null)
                playDistantSound(level, ModSounds.EXPLOSION_VERY_FAR.get(), pos, 32f, 1f, null)
            }

            ParticleType.MEDIUM -> {
                playDistantSound(level, ModSounds.EXPLOSION_CLOSE.get(), pos, 4f, 1f, null)
                playDistantSound(level, ModSounds.EXPLOSION_FAR.get(), pos, 16f, 1f, null)
                playDistantSound(level, ModSounds.EXPLOSION_VERY_FAR.get(), pos, 32f, 1f, null)
            }

            ParticleType.LARGE -> {
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_CLOSE.get(), pos, 6f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_FAR.get(), pos, 20f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_VERY_FAR.get(), pos, 64f, 1f, null)
            }

            ParticleType.HUGE -> {
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_CLOSE.get(), pos, 8f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_FAR.get(), pos, 24f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_VERY_FAR.get(), pos, 128f, 1f, null)
            }

            ParticleType.GIANT -> {
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_CLOSE.get(), pos, 12f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_FAR.get(), pos, 32f, 1f, null)
                playDistantSound(level, ModSounds.HUGE_EXPLOSION_VERY_FAR.get(), pos, 192f, 1f, null)
            }

            ParticleType.EPIC -> {
                playDistantSound(level, ModSounds.EPIC_EXPLOSION_CLOSE.get(), pos, 24f, 1f, null)
                playDistantSound(level, ModSounds.EPIC_EXPLOSION_FAR.get(), pos, 38f, 1f, null)
                playDistantSound(level, ModSounds.EPIC_EXPLOSION_VERY_FAR.get(), pos, 132f, 1f, null)
            }
        }
    }

    private fun playExplosionShake(type: ParticleType, level: ServerLevel, pos: Vec3) {
        when (type) {
            ParticleType.HUGE -> ShakeClientMessage.sendToNearbyPlayers(level, pos.x, pos.y, pos.z, 192.0, 30.0, 12.0)
            ParticleType.GIANT -> ShakeClientMessage.sendToNearbyPlayers(level, pos.x, pos.y, pos.z, 384.0, 30.0, 16.0)
            ParticleType.EPIC -> ShakeClientMessage.sendToNearbyPlayers(level, pos.x, pos.y, pos.z, 768.0, 54.0, 9.0)
            else -> {}
        }
    }

    //@formatter:off

    // ---- Public backward-compatible wrappers ----

    @JvmStatic
    fun spawnMiniExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.MINI, level, pos)
    }

    @JvmStatic
    fun spawnSmallExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.SMALL, level, pos)
    }

    @JvmStatic
    fun spawnMediumExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.MEDIUM, level, pos)
    }

    @JvmStatic
    fun spawnLargeExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.LARGE, level, pos)
    }

    @JvmStatic
    fun spawnHugeExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.HUGE, level, pos)
    }

    @JvmStatic
    fun spawnGiantExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.GIANT, level, pos)
    }

    @JvmStatic
    fun spawnEpicExplosionParticles(level: Level, pos: Vec3) {
        spawnExplosionParticles(ParticleType.EPIC, level, pos)
    }

    @JvmStatic
    fun spawnBulletHitWaterParticles(level: Level?, pos: Vec3) {
        val x = pos.x
        val y = pos.y
        val z = pos.z

        if (level is ServerLevel) {
            for (i in 0..59) {
                val v = Vec3(1.0, 0.0, 0.0).yRot((i * Math.random()).toFloat())
                sendParticle(
                    level, CustomCloudOption(1f, 1f, 1f, 20, 0.3f, 0f, cooldown = false, light = false), x, y, z,
                    0, v.x, v.y, v.z, 8.0, true
                )
            }
            queueServerWork(8) {
                for (i in 0..44) {
                    val v = Vec3(1.0, 0.0, 0.0).yRot((i * Math.random()).toFloat())
                    sendParticle(
                        level, CustomCloudOption(1f, 1f, 1f, 17, 0.3f, 0f, cooldown = false, light = false), x, y, z,
                        0, v.x, v.y, v.z, 8.0, true
                    )
                }
            }
            queueServerWork(14) {
                for (i in 0..29) {
                    val v = Vec3(1.0, 0.0, 0.0).yRot((i * Math.random()).toFloat())
                    sendParticle(
                        level, CustomCloudOption(1f, 1f, 1f, 15, 0.3f, 0f, cooldown = false, light = false), x, y, z,
                        0, v.x, v.y, v.z, 4.0, true
                    )
                }
            }
            sendParticle(level, ParticleTypes.CLOUD, x, y - 0.2, z, 3, 0.2, 0.0, 0.2, 0.002, false)
            sendParticle(level, ParticleTypes.BUBBLE_COLUMN_UP, x, y - 0.5, z, 5, 0.4, 0.2, 0.4, 0.005, false)
        }
    }

    @JvmStatic
    fun cannonHitParticles(serverLevel: ServerLevel, pos: Vec3) {
        sendParticle(serverLevel, ParticleTypes.EXPLOSION, pos.x, pos.y, pos.z, 2, 0.5, 0.5, 0.5, 1.0, true)
        sendParticle(serverLevel, ParticleTypes.FLASH, pos.x, pos.y, pos.z, 2, 0.2, 0.2, 0.2, 10.0, true)
        sendParticle(serverLevel, ModParticleTypes.FIRE_STAR.get(), pos.x, pos.y, pos.z, 15, 0.0, 0.0, 0.0, 1.5, true)
    }

    @JvmStatic
    fun spawnMediumCannonMuzzleParticles(direct: Vec3, pos: Vec3, serverLevel: ServerLevel, entity: Entity?) {
        ParticleTool.spawnDirectionalParticles(4, 0.1, serverLevel, CannonMuzzleFlareOption(1f, 1f, 1f, 8, 0.7f, 1, 0.2f), direct, pos, 0.3)
        ParticleTool.spawnDirectionalParticles(3, 0.06, serverLevel, CannonMuzzleFlareOption(1f, 1f, 1f, 8, 0.72f, 1, 0.15f), direct, pos, 0.2)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.4f, 0.4f, 0.4f, 45, 0.88f, 2, 0.05f), direct, pos, 0.15)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.45f, 0.45f, 0.45f, 47, 0.90f, 2, 0.03f), direct, pos, 0.125)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.5f, 0.5f, 0.5f, 48, 0.92f, 2, 0.01f), direct, pos, 0.1)
    }

    @JvmStatic
    fun spawnBigCannonMuzzleParticles(direct: Vec3, pos: Vec3, serverLevel: ServerLevel, entity: Entity?) {
        ParticleTool.spawnDirectionalParticles(10, 0.1, serverLevel, CannonMuzzleFlareOption(1f, 1f, 1f, 8, 0.7f, 1, 2.2f), direct, pos, 1.0)
        ParticleTool.spawnDirectionalParticles(8, 0.06, serverLevel, CannonMuzzleFlareOption(1f, 1f, 1f, 8, 0.72f, 1, 1.5f), direct, pos, 0.8)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.4f, 0.4f, 0.4f, 36, 0.84f, 2, 1.1f), direct, pos, 0.6)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.4f, 0.4f, 0.4f, 39, 0.87f, 2, 0.9f), direct, pos, 0.5)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.4f, 0.4f, 0.4f, 42, 0.87f, 2, 0.7f), direct, pos, 0.35)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.4f, 0.4f, 0.4f, 45, 0.88f, 2, 0.5f), direct, pos, 0.25)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.45f, 0.45f, 0.45f, 47, 0.90f, 2, 0.3f), direct, pos, 0.17)
        ParticleTool.spawnDirectionalParticles(1, 0.0, serverLevel, CannonMuzzleFlareOption(0.5f, 0.5f, 0.5f, 48, 0.92f, 2, 0.1f), direct, pos, 0.1)
    }

    @JvmStatic
    fun spawnDirectionalParticles(
        count: Int,
        radius: Double,
        level: ServerLevel,
        particle: ParticleOptions,
        direct: Vec3,
        pos: Vec3?,
        speed: Double
    ) {
        if (pos == null) return

        val direction = direct.normalize()
        val random = getRandomPerpendicular(direction)
        val u = random.normalize()
        val v = direction.cross(u).normalize()

        spawnCircularParticles(level, pos, u, v, count, radius, particle, direct, speed)
    }

    @JvmStatic
    fun spawnDirectionalParticles(
        count: Int,
        radius: Double,
        level: Level,
        particle: ParticleOptions,
        direct: Vec3,
        pos: Vec3?,
        speed: Double
    ) {
        if (pos == null) return

        val direction = direct.normalize()
        val random = getRandomPerpendicular(direction)
        val u = random.normalize()
        val v = direction.cross(u).normalize()

        spawnCircularParticles(level, pos, u, v, count, radius, particle, direct, speed)
    }

    private fun getRandomPerpendicular(dir: Vec3): Vec3 {
        val candidate1 = Vec3(dir.y, -dir.x, 0.0) // 在XY平面垂直
        if (candidate1.lengthSqr() > 1e-4) return candidate1
        return Vec3(0.0, dir.z, -dir.y) // 备用垂直向量
    }

    private fun spawnCircularParticles(
        level: ServerLevel,
        center: Vec3,
        u: Vec3,
        v: Vec3,
        count: Int,
        radius: Double,
        particle: ParticleOptions,
        direct: Vec3,
        speed: Double
    ) {
        for (i in 0..<count) {
            val theta = 2 * Math.PI * i / count
            val xOffset = radius * (cos(theta) * u.x + sin(theta) * v.x)
            val yOffset = radius * (cos(theta) * u.y + sin(theta) * v.y)
            val zOffset = radius * (cos(theta) * u.z + sin(theta) * v.z)

            val pos = center.add(xOffset, yOffset, zOffset)
            spawnParticle(level, pos, particle, direct, center, speed)
        }
    }

    private fun spawnCircularParticles(
        level: Level,
        center: Vec3,
        u: Vec3,
        v: Vec3,
        count: Int,
        radius: Double,
        particle: ParticleOptions,
        direct: Vec3,
        speed: Double
    ) {
        for (i in 0..<count) {
            val theta = 2 * Math.PI * i / count
            val xOffset = radius * (cos(theta) * u.x + sin(theta) * v.x)
            val yOffset = radius * (cos(theta) * u.y + sin(theta) * v.y)
            val zOffset = radius * (cos(theta) * u.z + sin(theta) * v.z)

            val pos = center.add(xOffset, yOffset, zOffset)
            spawnParticle(level, pos, particle, direct, center, speed)
        }
    }

    private fun spawnParticle(
        level: ServerLevel,
        pos: Vec3,
        particle: ParticleOptions,
        direct: Vec3,
        originPos: Vec3,
        speed: Double
    ) {
        val v0 = originPos.vectorTo(pos).normalize().add(direct.scale(6.0))
        sendParticle(
            level, particle, pos.x, pos.y, pos.z,
            0, v0.x, v0.y, v0.z, speed, true
        )
    }

    private fun spawnParticle(
        level: Level,
        pos: Vec3,
        particle: ParticleOptions,
        direct: Vec3,
        originPos: Vec3,
        speed: Double
    ) {
        val v0 = originPos.vectorTo(pos).normalize().add(direct.scale(6.0))
        sendParticle(level, particle, pos.x, pos.y, pos.z, v0.x, v0.y, v0.z, speed)
    }

    @JvmStatic
    fun sendParticle(
        level: Level,
        particle: ParticleOptions,
        x: Double,
        y: Double,
        z: Double,
        xOffset: Double,
        yOffset: Double,
        zOffset: Double,
        speed: Double
    ) {
        val vec3 = Vec3(xOffset, yOffset, zOffset).normalize().scale(speed * (0.75 + Math.random() * 0.5))
        level.addAlwaysVisibleParticle(particle, true, x, y, z, vec3.x, vec3.y, vec3.z)
    }

    @JvmStatic
    fun spawnBarrelSmoke(count: Int, level: ServerLevel, v0: Vec3, pos: Vec3) {
        repeat(count) {
            sendParticle(
                level, ModParticleTypes.RISING_SMOKE.get(), pos.x, pos.y, pos.z,
                0, v0.x, v0.y, v0.z, 0.22, true
            )
        }
    }
    //@formatter:on

    /**
     * Unified radius→particleType mapping. The single source of truth for
     * determining which explosion particle effect to use based on radius.
     */
    @JvmStatic
    fun particleTypeForRadius(radius: Float): ParticleType {
        return when {
            radius < 2.0 -> ParticleType.MINI
            radius < 4.0 -> ParticleType.SMALL
            radius < 7.0 -> ParticleType.MEDIUM
            radius < 10.0 -> ParticleType.LARGE
            radius < 20.0 -> ParticleType.HUGE
            radius < 30.0 -> ParticleType.GIANT
            else -> ParticleType.EPIC
        }
    }

    @Serializable
    enum class ParticleType {
        @SerialName("Mini")
        MINI,

        @SerialName("Small")
        SMALL,

        @SerialName("Medium")
        MEDIUM,

        @SerialName("Large")
        LARGE,

        @SerialName("Huge")
        HUGE,

        @SerialName("Giant")
        GIANT,

        @SerialName("Epic")
        EPIC
    }
}
