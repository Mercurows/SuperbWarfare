package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.tools.deltaFrameTime
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn

/**
 * 通用的世界动态光源（炮弹曳光、爆炸闪光、载具开火/燃烧等）。
 *
 * 这些光源不再往客户端区块光照引擎里塞"假方块光"，而是直接生成 [GunMuzzleLightHandler.Light]，
 * 交给 [GunMuzzleLightRenderer] 用屏幕空间锥形光 pass 渲染，与枪口焰/手电走同一套管线。
 *
 * [put] 以 [key] 为单位刷新：同一颗炮弹/同一辆燃烧载具每 tick 用同一个 key 更新位置与亮度，
 * 持续时间到期后自动移除；也可以每发爆炸用一个新的 key 注册一次性的闪光。
 */
@OnlyIn(Dist.CLIENT)
object WorldLightHandler {
    private var world: net.minecraft.client.multiplayer.ClientLevel? = null

    private fun syncWorld() {
        val current = Minecraft.getInstance().level
        if (world !== current) {
            entries.clear()
            world = current
        }
    }

    private val WARM = Vec3(1.0, 0.64, 0.28)
    private val EXPLOSION = Vec3(1.0, 0.82, 0.55)

    private const val MAX_VISIBLE_WORLD_LIGHTS = 14

    private class Entry(
        var start: Double,
        var duration: Double,
        var strength: Float,
        var radius: Float,
        var position: Vec3,
        var direction: Vec3,
        var color: Vec3,
        var coneOuter: Float,
        var coneInner: Float,
        var shadowThickness: Float,
        var selfMask: Float,
        var muzzleFlash: Boolean = false,
        /** 非空时每个渲染帧用实体的插值位置（`getPosition(partialTick)`）替代 [position]，避免 20Hz tick 跳动。 */
        var follow: Entity? = null,
        var followOffset: Vec3 = Vec3.ZERO,
    )

    private var cleanupTick = Long.MIN_VALUE
    private val entries = LinkedHashMap<Any, Entry>()

    private fun time(): Double {
        val mc = Minecraft.getInstance()
        return (mc.level?.gameTime ?: 0L).toDouble() + mc.deltaFrameTime
    }

    /**
     * 注册/刷新一个动态光源。位置由调用方每 tick 更新；[durationTicks] 为这次注册的存活时间。
     * 圆锥光传入 cosine 值 [coneOuter]/[coneInner]（与 [GunMuzzleLightHandler.Light] 一致，点光两者都传 -2）。
     */
    @JvmStatic
    @JvmOverloads
    fun put(
        key: Any,
        position: Vec3,
        direction: Vec3 = Vec3.ZERO,
        strength: Float,
        radius: Float,
        durationTicks: Int,
        color: Vec3 = WARM,
        coneOuter: Float = -2f,
        coneInner: Float = -2f,
        /** 屏幕空间遮挡步进厚度，与枪口焰默认值一致；0 = 关闭遮挡。 */
        shadowThickness: Float = 0.9f,
        selfMask: Float = 0f,
        /** 非空时每帧按实体的插值位置跟随，避免只在客户端 tick 更新造成的跳变。 */
        follow: Entity? = null,
        followOffset: Vec3 = if (follow == null) Vec3.ZERO else position.subtract(follow.position()),
        /** 瞬态脉冲/动态点光标记：启用距离自适应快速光线步进通道，避免每像素 384 步全分辨率采样过载。 */
        muzzleFlash: Boolean = false,
    ) {
        if (!DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get() || strength <= 0f || radius <= 0f || durationTicks <= 0) return
        val dir = if (direction.lengthSqr() > 1e-8) direction.normalize() else Vec3.ZERO
        syncWorld()
        if (world == null || (follow != null && follow.level() !== world)) return
        // Expire old entries even when rendering is suspended (e.g. a missing depth texture).
        val tick = world!!.gameTime
        if (tick != cleanupTick) {
            cleanupTick = tick
            entries.values.removeIf { tick - it.start >= it.duration || it.follow?.isRemoved == true }
        }
        val now = time()
        val clampedStrength = strength.coerceIn(0f, 4f)
        val existing = entries[key]
        if (existing != null) {
            existing.start = now
            existing.duration = durationTicks.toDouble()
            existing.strength = clampedStrength
            existing.radius = radius
            existing.position = position
            existing.direction = dir
            existing.color = color
            existing.coneOuter = coneOuter
            existing.coneInner = coneInner
            existing.shadowThickness = shadowThickness
            existing.selfMask = selfMask
            existing.muzzleFlash = muzzleFlash
            existing.follow = follow
            existing.followOffset = followOffset
        } else {
            entries[key] = Entry(
                // Light 的 start/duration 都是 tick 单位（与 GunMuzzleLightHandler.envelope、gameTime 一致），
                // 不能把 durationTicks 换算成秒，否则光会在下一 tick 立刻过期，几乎完全看不见。
                now, durationTicks.toDouble(), clampedStrength, radius,
                position, dir, color, coneOuter, coneInner, shadowThickness, selfMask,
                muzzleFlash, follow, followOffset,
            )
        }
    }

    @JvmStatic
    fun remove(key: Any) {
        entries.remove(key)
    }

    @JvmStatic
    fun clear() {
        entries.clear()
        world = null
    }

    fun visibleLights(): List<GunMuzzleLightHandler.Light> {
        syncWorld()
        if (entries.isEmpty()) return emptyList()
        val mc = Minecraft.getInstance()
        val now = time()
        val partialTick = mc.deltaFrameTime
        entries.values.removeIf { entry ->
            entry.follow?.isRemoved == true || now - entry.start >= entry.duration
        }
        val holder = mc.player ?: return emptyList()
        val cameraPos = mc.gameRenderer.mainCamera.position
        val candidates = ArrayList<GunMuzzleLightHandler.Light>(entries.size)
        for ((key, entry) in entries) {
            val position = entry.follow?.getPosition(partialTick)?.add(entry.followOffset) ?: entry.position
            candidates.add(
                GunMuzzleLightHandler.Light(
                    holder,
                    entry.start,
                    entry.duration,
                    entry.strength,
                    entry.radius,
                    position,
                    entry.direction,
                    entry.color,
                    entry.coneOuter,
                    entry.coneInner,
                    steady = false,
                    shadowThickness = entry.shadowThickness,
                    selfMask = entry.selfMask,
                    muzzleFlash = entry.muzzleFlash,
                    sourceKey = key,
                )
            )
        }
        if (candidates.size <= MAX_VISIBLE_WORLD_LIGHTS) return candidates
        candidates.sortByDescending { light ->
            val distSqr = light.position.distanceToSqr(cameraPos)
            (light.strength * light.radius) / (distSqr.toFloat() + 4f)
        }
        return candidates.subList(0, MAX_VISIBLE_WORLD_LIGHTS)
    }

    /** 预置的爆炸闪光颜色。 */
    @JvmStatic
    fun explosionColor(): Vec3 = EXPLOSION

    /** 预置的燃烧/枪口暖色。 */
    @JvmStatic
    fun warmColor(): Vec3 = WARM
}
