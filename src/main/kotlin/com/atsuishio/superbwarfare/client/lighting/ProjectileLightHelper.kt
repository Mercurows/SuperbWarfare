package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.entity.projectile.*
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn

/**
 * 炮弹曳光与爆炸闪光。
 *
 * 这些光源以前通过已删除的方块光注入链路往客户端区块光照引擎里写"假方块光"，
 * 现在统一走 [WorldLightHandler] → [GunMuzzleLightHandler.Light] → [GunMuzzleLightRenderer]
 * 的屏幕空间光 pass，与枪口焰/手电一致：
 * - 曳光：每 tick 用 projectile 实体作 key 刷新位置，光随弹丸移动；
 * - 爆炸：按爆炸半径注册一次性大半径点光。
 */
@OnlyIn(Dist.CLIENT)
object ProjectileLightHelper {
    /**
     * @param level     peak light level per trail point
     * @param minLevel  minimum before expiry（保留字段，屏幕空间光按 level 计算强度）
     * @param ttl       lifetime in client ticks
     * @param radial    emit ambient glow around the projectile (rocket engines)
     */
    data class TrailLight(
        val level: Int,
        val minLevel: Int,
        val ttl: Int,
        val radial: Boolean = false
    )

    // -----------------------------------------------------------------
    // Trail classification — only things that visibly glow in flight
    // -----------------------------------------------------------------

    /**
     * Returns trail parameters for projectiles with a visible light source
     * (rocket exhaust, superheated metal).  Returns null for bullets,
     * grenades, mines, and other non-luminous projectiles.
     */
    @JvmStatic
    fun getTrailLight(entity: Entity): TrailLight? = when (entity) {
        // Guided missiles — rocket engine, brightest
        is MissileProjectile -> TrailLight(15, 12, 10, radial = true)

        // Unguided rockets — strong engine glow
        is MediumRocketEntity,
        is RpgRocketStandardEntity,
        is RpgRocketTBGEntity -> TrailLight(15, 11, 9, radial = true)

        // Small rockets
        is SmallRocketEntity -> TrailLight(14, 9, 7, radial = true)

        // Large cannon shells — superheated metal
        is CannonShellEntity -> TrailLight(13, 9, 6)

        // Small cannon shells
        is SmallCannonShellEntity -> TrailLight(11, 7, 5)

        // Bullets, grenades, mines — no visible glow in flight
        else -> null
    }

    /**
     * Launch backblast parameters for rockets and large shells.
     */
    @JvmStatic
    fun getLaunchFlash(entity: Entity): MuzzleFlashHelper.FlashParams? = when (entity) {
        is MissileProjectile -> MuzzleFlashHelper.FlashParams(15, 12, 7)
        is MediumRocketEntity,
        is RpgRocketStandardEntity,
        is RpgRocketTBGEntity -> MuzzleFlashHelper.FlashParams(15, 11, 6)

        is SmallRocketEntity -> MuzzleFlashHelper.FlashParams(14, 9, 5)
        is CannonShellEntity -> MuzzleFlashHelper.FlashParams(15, 11, 5)
        is MortarShellEntity -> MuzzleFlashHelper.FlashParams(14, 9, 4)
        is GrapeshotEntity -> MuzzleFlashHelper.FlashParams(13, 10, 3)
        else -> null
    }

    // -----------------------------------------------------------------
    // Trail emission
    // -----------------------------------------------------------------

    private const val MAX_TRAIL_LIGHT_DISTANCE_SQR = 96.0 * 96.0

    /**
     * Emits a moving trail light attached to the projectile.
     * The light position is refreshed every client tick with the entity as key,
     * so it follows the projectile without touching the block light engine.
     */
    @JvmStatic
    fun emitTrailLight(entity: Entity) {
        val trail = getTrailLight(entity) ?: return
        val level = mc.level ?: return
        val player = mc.player ?: return

        val currentPos = entity.position()
        if (entity.level() !== level) return
        val cameraPos = mc.gameRenderer.mainCamera.position
        if (currentPos.distanceToSqr(cameraPos) > MAX_TRAIL_LIGHT_DISTANCE_SQR) {
            WorldLightHandler.remove(entity)
            return
        }

        val center = currentPos.add(0.0, entity.bbHeight * 0.5, 0.0)
        val movement = entity.deltaMovement
        val direction = if (movement.lengthSqr() > 1e-6) movement.normalize() else player.lookAngle.normalize()

        val baseStrength = (trail.level / 15f).coerceIn(0.08f, 1f)
        val strength = if (trail.radial) (baseStrength * 1.15f).coerceAtMost(1.25f) else baseStrength
        val radius = (5.5f + trail.level * 0.22f) * (if (trail.radial) 1.25f else 1f)
        // 跟随实体的插值位置（getPosition(partialTick)）：客户端 tick 只有 20Hz，直接每 tick 更新会一跳一跳的。
        // 空中高速飞行的弹丸曳光关闭屏幕空间光线步进阴影（shadowThickness = 0f），避免连射数十发机炮/火箭弹时单帧数十亿次深度采样卡顿。
        val centerOffset = if (trail.radial) {
            Vec3(0.0, entity.bbHeight * 0.5, 0.0).subtract(direction.scale(0.25))
        } else {
            Vec3(0.0, entity.bbHeight * 0.5, 0.0)
        }
        WorldLightHandler.put(
            entity, center, direction, strength, radius,
            // 短 TTL + 每 tick 刷新：弹丸消失后光会在 2 tick 内自然熄灭。
            durationTicks = 2,
            color = WorldLightHandler.warmColor(),
            shadowThickness = 0f,
            follow = entity,
            followOffset = centerOffset,
            muzzleFlash = true,
        )
    }

    // -----------------------------------------------------------------
    // Explosion flash — all explosive events
    // -----------------------------------------------------------------

    /**
     * 注册一次性的爆炸点光：半径按爆炸半径放大，持续 4~6 tick 后由 [WorldLightHandler] 自动过期。
     *
     * 以爆炸中心所在方块为 key 去重：同一次爆炸可能同时来自爆炸粒子包、弹丸移除和载具摧毁三条路径，
     * 用同一个 key 覆盖可以避免叠加成多个屏幕空间光。
     */
    @JvmStatic
    fun emitExplosionFlashDirect(level: Level, center: Vec3, radius: Float) {
        if (radius <= 0f) return
        if (level !== mc.level) return

        val lightRadius = (radius * 2.2f).coerceIn(5.5f, 36f)
        val duration = if (radius >= 5f) 6 else 4
        // 小口径高频爆炸（如 25mm/30mm 机炮高爆弹连射）关闭昂贵的全屏光线步进阴影；大口径爆炸启用瞬态闪光自适应步进阴影。
        val shadow = if (radius >= 3.0f) 0.7f else 0f
        WorldLightHandler.put(
            BlockPos.containing(center.x, center.y, center.z), center.add(0.0, 0.5, 0.0), Vec3.ZERO,
            strength = 1f,
            radius = lightRadius,
            durationTicks = duration,
            color = WorldLightHandler.explosionColor(),
            shadowThickness = shadow,
            muzzleFlash = true,
        )
    }

    @JvmStatic
    fun clear(entity: Entity) {
        WorldLightHandler.remove(entity)
    }
}
