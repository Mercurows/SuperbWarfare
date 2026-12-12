package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.tools.EntityFindUtil
import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import java.util.UUID

/**
 * 单个骨骼的**局部姿态**（相对绑定姿态）：动画/程序化产生的平移增量（方块）、绝对局部旋转、缩放。
 *
 * 与发送渲染模型全局矩阵相比，局部姿态不依赖 SBM 与无头骨架之间的坐标系/枢轴换算，两端只要
 * 把同一组局部数值应用到各自骨骼上即可得到一致的姿态。
 */
@Serializable
data class SyncedBonePose(
    val name: String,
    /** 相对绑定姿态的局部平移增量（方块，模型空间）。 */
    val tx: Double,
    val ty: Double,
    val tz: Double,
    /** 绝对局部旋转（单位四元数）。 */
    val qx: Double,
    val qy: Double,
    val qz: Double,
    val qw: Double,
    val sx: Double,
    val sy: Double,
    val sz: Double,
) {
    fun isValid(): Boolean {
        if (!tx.isFinite() || !ty.isFinite() || !tz.isFinite()) return false
        if (!qx.isFinite() || !qy.isFinite() || !qz.isFinite() || !qw.isFinite()) return false
        if (!sx.isFinite() || !sy.isFinite() || !sz.isFinite()) return false
        val qLengthSquared = qx * qx + qy * qy + qz * qz + qw * qw
        return qLengthSquared > 1.0e-6 && sx != 0.0 && sy != 0.0 && sz != 0.0
    }
}

/**
 * 客户端 → 服务端的骨骼姿态同步。
 *
 * 客户端把 `Car Data.SyncedBones` 中列出的骨骼**局部姿态**（相对绑定姿态的平移增量 + 绝对局部旋转 +
 * 缩放）发送到服务端，服务端在每 tick 求完骨架姿态后把这些数值覆盖到对应骨骼上，使服务端 OBB / 挂点等
 * 与客户端看到的一致（典型用途：车轮滚动/转向等纯客户端程序化动画）。
 *
 * 安全约束：
 * - 只接受载具数据 `SyncedBones` 中列出的骨骼，且会过滤炮塔/炮管、武器射击点位等 gameplay 骨骼及其
 *   祖先，避免客户端影响瞄准/射击；
 * - 只接受当前驾驶员（载具无人时接受附近玩家）的同步，距离与姿态数值均有限制；
 * - 数据过期（超过 [SERVER_TIMEOUT_TICKS]）后自动回退到正常骨架姿态。
 */
object VehicleBoneSync {
    const val MAX_SYNCED_BONES = 64
    const val MAX_BONE_DISTANCE_SQR = 128.0 * 128.0
    const val MAX_TRANSLATION = 64.0
    const val MIN_SCALE = 0.02
    const val MAX_SCALE = 50.0
    const val SERVER_TIMEOUT_TICKS = 20
    const val CLIENT_TIMEOUT_TICKS = 6

    /**
     * `SyncedBones` 经安全过滤后真正允许同步的骨骼集合。
     *
     * 会移除空名、重复项，以及 gameplay 骨骼（炮塔 Yaw/PitchBone、武器 ShootPos 引用的骨骼）本身和它们的
     * 祖先骨骼（同步祖先会间接移动 gameplay 骨骼）。[skeleton] 不可用时只做名称精确过滤。
     */
    @JvmStatic
    fun computeAllowedBones(vehicle: VehicleEntity, skeleton: VehicleSkeleton?): Set<String> {
        val configured = vehicle.computed().syncedBones
        if (configured.isEmpty()) return emptySet()
        val gameplay = collectGameplayBones(vehicle)
        val allowed = LinkedHashSet<String>()
        for (raw in configured) {
            val name = raw.trim()
            if (name.isEmpty() || name.length > 64) continue
            if (name in gameplay) continue
            if (skeleton != null && gameplay.any { skeleton.isDescendantOf(it, listOf(name)) }) continue
            allowed.add(name)
            if (allowed.size >= MAX_SYNCED_BONES) break
        }
        return allowed
    }

    /** 服务端接收：校验来源/距离/骨骼名/姿态数值，然后写入载具的最新客户端骨骼姿态。 */
    @JvmStatic
    fun receive(player: ServerPlayer, vehicleId: UUID, entries: List<SyncedBonePose>) {
        val level = player.level()
        val vehicle = EntityFindUtil.findEntity(level, vehicleId.toString()) as? VehicleEntity ?: return
        if (vehicle.level() !== level || !vehicle.isAlive) return
        if (player.distanceToSqr(vehicle) > MAX_BONE_DISTANCE_SQR) return
        // 有玩家驾驶时只信任驾驶员；无人（或只有 RC 假人）时允许附近玩家驱动纯视觉同步（便于测试/展示）。
        val playerDriver = vehicle.passengers.firstOrNull { it is Player } as? Player
        if (playerDriver != null && playerDriver !== player) return

        val allowed = vehicle.boneRuntime.allowedSyncedBones()
        if (allowed.isEmpty()) return
        if (entries.isEmpty()) return

        val snapshot = vehicle.serverSyncedBones
        val now = vehicle.tickCount
        val fresh = HashMap<String, SyncedBonePose>(entries.size)
        for (entry in entries) {
            if (fresh.size >= allowed.size || fresh.size >= MAX_SYNCED_BONES) break
            if (entry.name !in allowed || !entry.isValid()) continue
            if (entry.tx * entry.tx + entry.ty * entry.ty + entry.tz * entry.tz >
                MAX_TRANSLATION * MAX_TRANSLATION
            ) continue
            if (entry.sx !in MIN_SCALE..MAX_SCALE ||
                entry.sy !in MIN_SCALE..MAX_SCALE ||
                entry.sz !in MIN_SCALE..MAX_SCALE
            ) continue
            fresh[entry.name] = entry
        }
        if (fresh.isNotEmpty()) {
            // 整体替换，避免客户端不再发送的骨骼残留旧姿态
            snapshot.clear()
            snapshot.putAll(fresh)
            vehicle.serverSyncedBoneTick = now
            Mod.LOGGER.debug("Accepted {} client-synced bones for {}", fresh.size, vehicle.type.descriptionId)
        }
    }

    /** Authoritative anchors for seats, dismounts, ejection, turrets, radar and weapons. */
    private fun collectGameplayBones(vehicle: VehicleEntity): Set<String> {
        val bones = LinkedHashSet<String>()
        for (seat in vehicle.computed().seats()) {
            seat.position.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
            seat.dismountInfo?.let { info ->
                info.position.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
                info.ejectPosition.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
                info.ejectDirection.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
            }
        }
        for (turret in vehicle.turrets) {
            turret.def.yawBone.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
            turret.def.pitchBone.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
        }
        vehicle.computed().radar?.forEach { radar ->
            radar.direction.trim().takeIf { it.isNotEmpty() && !vehicle.isNamedShootDirection(it) }?.let { bones.add(it) }
        }
        for (gunData in vehicle.gunDataMap.values) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            for (position in shootPos.positions) {
                position.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
            }
            for (direction in shootPos.directions) {
                direction.trim().takeIf { it.isNotEmpty() && !vehicle.isNamedShootDirection(it) }?.let { bones.add(it) }
            }
            shootPos.shootPositionForHud.trim().takeIf { it.isNotEmpty() }?.let { bones.add(it) }
            shootPos.shootDirectionForHud.trim()
                .takeIf { it.isNotEmpty() && !vehicle.isNamedShootDirection(it) }?.let { bones.add(it) }
            gunData.get(GunProp.SEEK_WEAPON_INFO)?.seekDirection?.trim()
                ?.takeIf { it.isNotEmpty() && !vehicle.isNamedShootDirection(it) }?.let { bones.add(it) }
        }
        return bones
    }
}
