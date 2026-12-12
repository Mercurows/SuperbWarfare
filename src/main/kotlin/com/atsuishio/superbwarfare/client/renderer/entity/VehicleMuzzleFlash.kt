package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.renderer.gun.MuzzleFlashRenderer
import com.atsuishio.superbwarfare.client.renderer.gun.MuzzleParticles
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.resource.gun.DefaultGunResource
import com.atsuishio.superbwarfare.resource.gun.pojo.MuzzleFxInfo
import com.atsuishio.superbwarfare.tools.mc
import com.google.common.collect.MapMaker
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.random.Random

/**
 * 载具武器的枪口火光。
 *
 * 播放逻辑与手持枪械一致：[MuzzleFlashRenderer] 的闪光贴图 / 寿命 / 淡出曲线，
 * [MuzzleParticles] 的烟与火星；特效定位点使用武器 `ShootPos` 配置的射击骨骼（出膛点）。
 *
 * 播放由武器数据控制：
 * - `HasMuzzleFlash`：是否播放枪口火光；
 * - `MuzzleFlashSize`：火光大小倍率（1.0 约等于手持枪械的 `FlareSize = 1`）。
 *
 * 定位不使用实体渲染的 PoseStack（不同摄像机/透视下的父级姿态难以复用），
 * 而是直接取游戏骨架里骨骼的**世界坐标**，再按摄像机基向量转到视图空间绘制，
 * 保证火光/粒子始终贴在炮口上。
 *
 * 炮塔被 `HideTurretsInFirstPerson` / `HideTurretsInAiming` 隐藏时，挂在该炮塔上的武器
 * 也不再播放火光，和车体模型的隐藏逻辑保持一致。
 */
object VehicleMuzzleFlash {
    /** 一次开火记录保留的时长（tick），超出即丢弃。 */
    private const val SHOT_LIFETIME_TICKS = 2.0

    /** 和手持枪械一样的闪光可见时长（秒）。 */
    private const val FLASH_DURATION = 0.045f

    /** 载具武器只暴露"是否有火光 / 大小"两个开关，烟和火星沿用枪械默认配置。 */
    private val FX_RESOURCE: DefaultGunResource = DefaultGunResource().apply {
        hasSmoke = true
        muzzleFx = MuzzleFxInfo()
    }

    private class Shot(val start: Double, val weaponName: String, val index: Int) {
        val variant = Random.nextInt(8)
        val angle = Random.nextFloat() * 6.283185f
        val size = 0.8f + Random.nextFloat() * 0.4f
        var presented = false
    }

    private val shots = MapMaker().weakKeys().makeMap<VehicleEntity, ArrayDeque<Shot>>()

    private fun shotTime(vehicle: VehicleEntity, partialTick: Float): Double =
        vehicle.level().gameTime.toDouble() + partialTick

    /** 记录一次载具武器真实开火（装填动画会走 `animationOnly`，不会调用到这里）。 */
    fun recordShot(vehicle: VehicleEntity, weaponName: String, index: Int) {
        if (!vehicle.level().isClientSide) return
        val queue = shots.getOrPut(vehicle) { ArrayDeque() }
        val now = shotTime(vehicle, 0f)
        if (queue.isNotEmpty() && now < queue.last().start) queue.clear()
        while (queue.isNotEmpty() && (now - queue.first().start > SHOT_LIFETIME_TICKS || queue.size >= 16)) {
            queue.removeFirst()
        }
        queue.addLast(Shot(now, weaponName, index))
    }

    fun clear(vehicle: VehicleEntity) {
        shots.remove(vehicle)
    }

    fun clear() {
        shots.clear()
    }

    /**
     * 在载具渲染阶段绘制所有仍处于可见窗口内的枪口火光。
     *
     * @param hiddenTurretIds 当前透视/瞄准模式下被隐藏的炮塔 Id（与车体骨骼隐藏使用同一份集合）
     */
    fun render(
        vehicle: VehicleEntity,
        buffers: MultiBufferSource,
        partialTick: Float,
        hiddenTurretIds: Set<String>,
    ) {
        val queue = shots[vehicle] ?: return
        if (ShaderCompat.isRenderingShadowPass()) return

        val camera = mc.gameRenderer.mainCamera
        val cameraPos = camera.position
        val left = camera.leftVector
        val up = camera.upVector
        val look = camera.lookVector
        val now = shotTime(vehicle, partialTick)
        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            val shot = iterator.next()
            val ageTicks = now - shot.start
            if (ageTicks > SHOT_LIFETIME_TICKS) {
                iterator.remove()
                continue
            }
            if (ageTicks < 0.0) continue

            val data = vehicle.getGunData(shot.weaponName) ?: continue
            if (!data.get(GunProp.HAS_MUZZLE_FLASH)) continue
            val flashSize = data.get(GunProp.MUZZLE_FLASH_SIZE)
            if (flashSize <= 0f) continue
            val boneName = data.get(GunProp.SHOOT_POS).positions.getOrNull(shot.index)?.trim().orEmpty()
            if (boneName.isEmpty()) continue
            // 炮塔被隐藏时（第一人称 / 瞄准），挂在该炮塔上的武器也不显示火光。
            val turretId = turretIdForBone(vehicle, boneName)
            if (turretId != null && turretId in hiddenTurretIds) continue

            val worldPos = vehicle.getBonePosition(boneName, partialTick) ?: continue
            val worldDir = vehicle.getBoneDirection(boneName, partialTick)
                ?: vehicle.getShootVec(shot.weaponName, partialTick)
            val center = worldToView(worldPos, cameraPos, left, up, look)
            val forward = directionToView(worldDir, left, up, look)

            val age = (ageTicks * 0.05).toFloat()
            if (age > FLASH_DURATION && (shot.presented || age > 0.065f)) continue
            val firstFrame = !shot.presented
            val matrix = Matrix4f()
                .translation(center.x, center.y, center.z)
                .rotate(Quaternionf().rotationTo(0f, 0f, -1f, forward.x, forward.y, forward.z))
            if (firstFrame) {
                shot.presented = true
                MuzzleParticles.spawnWorld(matrix, FX_RESOURCE, true, true)
            }
            val phase = if (firstFrame && age >= FLASH_DURATION) 0.45f else (age / FLASH_DURATION).coerceIn(0f, 1f)
            MuzzleFlashRenderer.drawVehicleFlash(
                buffers, matrix, flashSize * shot.size * (1f - 0.35f * phase),
                shot.variant, shot.angle, phase, firstFrame,
            )
        }
        if (queue.isEmpty()) shots.remove(vehicle)
    }

    /** 射击骨骼所属的炮塔 Id；车体武器或无法判断时返回 `null`。 */
    private fun turretIdForBone(vehicle: VehicleEntity, boneName: String): String? {
        val turrets = vehicle.turrets
        if (turrets.isEmpty()) return null
        val candidates = turrets.flatMap { listOf(it.def.yawBone, it.def.pitchBone) }.filter { it.isNotBlank() }
        if (candidates.isEmpty()) return null
        val ancestor = vehicle.boneRuntime.closestBoneAncestor(boneName, candidates) ?: return null
        return turrets.firstOrNull { it.def.yawBone == ancestor || it.def.pitchBone == ancestor }?.def?.id
    }

    /** 世界坐标 → 摄像机视图坐标（摄像机在原点、朝 -Z 看）。 */
    private fun worldToView(
        pos: Vec3,
        cameraPos: Vec3,
        left: Vector3f,
        up: Vector3f,
        look: Vector3f,
    ): Vector3f {
        val dx = (pos.x - cameraPos.x).toFloat()
        val dy = (pos.y - cameraPos.y).toFloat()
        val dz = (pos.z - cameraPos.z).toFloat()
        return Vector3f(
            -(dx * left.x + dy * left.y + dz * left.z),
            dx * up.x + dy * up.y + dz * up.z,
            -(dx * look.x + dy * look.y + dz * look.z),
        )
    }

    /** 世界方向 → 摄像机视图方向。 */
    private fun directionToView(
        dir: Vec3,
        left: Vector3f,
        up: Vector3f,
        look: Vector3f,
    ): Vector3f = Vector3f(
        -(dir.x.toFloat() * left.x + dir.y.toFloat() * left.y + dir.z.toFloat() * left.z),
        dir.x.toFloat() * up.x + dir.y.toFloat() * up.y + dir.z.toFloat() * up.z,
        -(dir.x.toFloat() * look.x + dir.y.toFloat() * look.y + dir.z.toFloat() * look.z),
    ).normalize()
}
