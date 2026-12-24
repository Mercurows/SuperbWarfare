package com.atsuishio.superbwarfare.entity.vehicle.turret

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.ArticulationRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.nbt.CompoundTag
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3

/** 主炮塔一次物理回读的关节样本，以及逻辑层使用的角度制角度。 */
data class PhysicalTurretPose(
    val state: ArticulationRenderState,
    val yawDeg: Float,
    val pitchDeg: Float,
) {
    companion object {
        fun from(state: ArticulationRenderState): PhysicalTurretPose? {
            if (!state.turretYawRad.isFinite() || !state.barrelPitchRad.isFinite()) return null
            return PhysicalTurretPose(
                state = state,
                yawDeg = Math.toDegrees(state.turretYawRad.toDouble()).toFloat(),
                pitchDeg = Math.toDegrees(state.barrelPitchRad.toDouble()).toFloat(),
            )
        }
    }
}

/**
 * 主炮塔与原生多体装配之间的适配器。
 *
 * [VehicleTurretRuntime] 保存所有炮塔共用的瞄准与同步状态，[VehiclePhysics] 持有服务端原生会话；
 * 本类负责把两者接起来：实测俯仰/偏航角与滑台行程回写到炮塔、把瞄准目标交给原生伺服、
 * 回读客户端同步角与滑台状态，以及换算逻辑层使用的角速度和限位。实体只需调用本类，
 * 不再直接拼装物理字段。
 */
class PhysicalTurretMount internal constructor(private val vehicle: VehicleEntity) {
    private fun isPhysicalTurret(turret: VehicleTurretRuntime): Boolean =
        VehiclePhysics.usesPhysicalTurret(vehicle, turret.def.id)

    /** 服务端：仅当该炮塔已有原生装配且回读角有效时返回物理姿态。 */
    fun poseFor(turret: VehicleTurretRuntime): PhysicalTurretPose? {
        if (!VehiclePhysics.hasBody(vehicle) || !isPhysicalTurret(turret)) return null
        return VehiclePhysics.solvedArticulationState(vehicle, turret.def.id)?.let(PhysicalTurretPose::from)
    }

    /** 服务端：将原生实测角作为炮塔的逻辑角，使炮口、OBB 与 TURRET_STATES 同源。 */
    fun adoptServerSolvedAngles(turret: VehicleTurretRuntime): PhysicalTurretPose? {
        val pose = poseFor(turret) ?: return null
        val (yawMin, yawMax) = vehicle.turretYawRangeFor(turret)
        val (pitchMin, pitchMax) = vehicle.turretPitchRangeFor(turret)
        turret.yaw = pose.yawDeg.coerceIn(yawMin, yawMax)
        turret.pitch = pose.pitchDeg.coerceIn(pitchMin, pitchMax)
        turret.barrelRecoilM = pose.state.barrelRecoilM
        turret.barrelRecoilVelMps = pose.state.barrelRecoilVelMps
        return pose
    }

    /** 客户端直接控制时，用服务端同步的实测角覆盖本地预测显示。 */
    fun adoptClientSyncedAngles(turret: VehicleTurretRuntime, tag: CompoundTag, pose: ArticulationRenderState? = null): Boolean {
        if (!isPhysicalTurret(turret)) return false
        val solvedYaw = pose?.turretYawRad?.times(Mth.RAD_TO_DEG) ?: tag.getFloat("Yaw")
        val solvedPitch = pose?.barrelPitchRad?.times(Mth.RAD_TO_DEG) ?: tag.getFloat("Pitch")
        if (!solvedYaw.isFinite() || !solvedPitch.isFinite()) return false
        turret.syncedYaw = solvedYaw
        turret.syncedPitch = solvedPitch
        turret.yaw = solvedYaw
        turret.pitch = solvedPitch
        adoptClientSyncedRecoil(turret, tag, pose)
        return true
    }

    /** 客户端只读服务端实测的滑台行程/速度，不在本地预测物理。 */
    fun adoptClientSyncedRecoil(turret: VehicleTurretRuntime, tag: CompoundTag, pose: ArticulationRenderState? = null): Boolean {
        if (!isPhysicalTurret(turret)) return false
        val recoil = pose?.barrelRecoilM ?: tag.getFloat("Recoil")
        val recoilVel = pose?.barrelRecoilVelMps ?: tag.getFloat("RecoilVel")
        if (!recoil.isFinite() || !recoilVel.isFinite()) return false
        turret.barrelRecoilM = recoil
        turret.barrelRecoilVelMps = recoilVel
        return true
    }

    /**
     * 把逻辑目标角交给原生伺服，并同步炮塔的实测状态。
     * 只做目标限位、受阻方向截断与同源回写；实际运动由原生伺服按力矩/角速度约束完成。
     */
    fun aim(
        turret: VehicleTurretRuntime,
        desiredYawDeg: Float,
        desiredPitchDeg: Float,
        worldAimDir: Vec3?,
        pose: PhysicalTurretPose? = poseFor(turret),
    ): Boolean {
        if (pose == null || !desiredYawDeg.isFinite() || !desiredPitchDeg.isFinite()) return false
        val (yawMin, yawMax) = vehicle.turretYawRangeFor(turret)
        val (pitchMin, pitchMax) = vehicle.turretPitchRangeFor(turret)
        // 行军锁等机制把转速锁为 0 时，不向原生伺服下发新目标，保持当前锁止姿态。
        if (vehicle.turretYawSpeedFor(turret) <= 0f && vehicle.turretPitchSpeedFor(turret) <= 0f) {
            turret.servoTargetActive = false
            turret.worldAimDir = null
            turret.yaw = pose.yawDeg.coerceIn(yawMin, yawMax)
            turret.pitch = pose.pitchDeg.coerceIn(pitchMin, pitchMax)
            vehicle.clampTurretRuntime(turret)
            syncTarget(turret)
            return true
        }
        val continuousYaw = TurretFireControl.isContinuousYaw(yawMin, yawMax)
        val solvedYaw = pose.yawDeg
        val solvedPitch = pose.pitchDeg.coerceIn(pitchMin, pitchMax)

        val safeDeltaY = TurretFireControl.safeYawDelta(
            solvedYaw,
            desiredYawDeg,
            yawMin,
            yawMax,
            continuousYaw,
        )
        var goalYaw = (solvedYaw + safeDeltaY).coerceIn(yawMin, yawMax)
        var goalPitch = desiredPitchDeg.coerceIn(pitchMin, pitchMax)
        goalYaw = TurretFireControl.clampBlockedCommandAngle(
            goalYaw,
            solvedYaw,
            pose.state.turretBlockedDirection,
            continuousYaw,
            maxAdvanceDeg = 0.5f,
        ).coerceIn(yawMin, yawMax)
        goalPitch = TurretFireControl.clampBlockedCommandAngle(
            goalPitch,
            solvedPitch,
            pose.state.barrelBlockedDirection,
            continuous = false,
            maxAdvanceDeg = 0.5f,
        ).coerceIn(pitchMin, pitchMax)

        turret.servoTargetYaw = goalYaw
        turret.servoTargetPitch = goalPitch
        turret.servoTargetActive = true
        turret.worldAimDir = worldAimDir
        turret.yaw = solvedYaw.coerceIn(yawMin, yawMax)
        turret.pitch = solvedPitch
        vehicle.clampTurretRuntime(turret)
        syncTarget(turret)
        return true
    }

    /** 当前原生伺服生效的最大角速度（度/游戏 tick）；未装配物理炮塔时返回 null。 */
    fun rateLimitDegPerTick(turret: VehicleTurretRuntime): Pair<Float, Float>? =
        if (isPhysicalTurret(turret)) VehiclePhysics.turretRateLimitDegPerTick(vehicle, turret.def.id) else null

    /** 将物理炮塔当前逻辑伺服目标提交给原生关节；非物理炮塔为空操作。 */
    fun syncTarget(turret: VehicleTurretRuntime) {
        if (isPhysicalTurret(turret)) VehiclePhysics.syncAim(vehicle)
    }
}
