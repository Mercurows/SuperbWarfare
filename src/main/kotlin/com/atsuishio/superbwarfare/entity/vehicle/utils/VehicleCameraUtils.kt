package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.entity.GunMountPose
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraPos
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.joml.Vector4d
import java.lang.Math

@OnlyIn(Dist.CLIENT)
object VehicleCameraUtils {

    private val warnedMissingBones = HashSet<String>()
    internal class BoneAnchor(val transform: Matrix4f, val pivot: Vector3f)

    /**
     * 合并后的座位 CameraPos；只有配置了骨骼位置（Position/ZoomPosition/ThirdPersonPosition）
     * 时才视为骨骼相机。
     */
    @JvmStatic
    fun getBoneCameraPos(vehicle: VehicleEntity, seatIndex: Int): CameraPos? {
        // 吊舱模式：当前武器 UseNacelleCamera 且正在瞄准时切换到模型里的 nacelle_camera。
        val local = mc.player
        if (local != null && local.vehicle === vehicle && vehicle.getSeatIndex(local) == seatIndex &&
            ClientEventHandler.isNacelleControl(local)
        ) {
            val instance = getMainModelInstance(vehicle)
            if (instance?.getBone("nacelle_camera") != null) {
                return CameraPos().apply {
                    position = "nacelle_camera"
                    direction = CameraPos.DIRECTION_BONE
                    thirdPersonPosition = "nacelle_camera"
                    thirdPersonDirection = "nacelle_camera"
                    hasFirstPersonFreeCamera = false
                    hasThirdPersonFreeCamera = false
                }
            }
        }
        val seat = vehicle.computed().seats().getOrNull(seatIndex)
        val merged = mergeCameraPos(seat?.cameraPos, getWeaponCameraPos(vehicle, seatIndex))
            ?: return null
        return if (hasBonePosition(merged)) merged else null
    }

    @JvmStatic
    @JvmOverloads
    fun hasBoneCamera(vehicle: VehicleEntity, seatIndex: Int, zoom: Boolean = false): Boolean {
        val cameraPos = getBoneCameraPos(vehicle, seatIndex) ?: return false
        return getBoneNames(cameraPos, zoom).isNotEmpty()
    }

    /** 当前选中武器自带的 CameraPos（如投弹瞄准镜），未配置时返回 null。 */
    @JvmStatic
    fun getWeaponCameraPos(vehicle: VehicleEntity, seatIndex: Int): CameraPos? {
        return vehicle.getGunData(seatIndex)?.get(GunProp.CAMERA_POS)
    }

    /**
     * 将武器 CameraPos 覆盖到座位 CameraPos 上：
     * 位置/方向/第三人称/自由视角开关逐项非空则覆盖，否则继承座位。
     */
    @JvmStatic
    fun mergeCameraPos(base: CameraPos?, override: CameraPos?): CameraPos? = CameraPos.merge(base, override)

    /** 是否配置了至少一个非空位置骨骼（包括独立第三人称位置）。 */
    @JvmStatic
    fun hasBonePosition(cameraPos: CameraPos?): Boolean = cameraPos?.hasBonePosition() == true

    @JvmStatic
    fun hasFirstPersonFreeCamera(vehicle: VehicleEntity, seatIndex: Int): Boolean {
        val seat = vehicle.computed().seats().getOrNull(seatIndex) ?: return true
        val merged = mergeCameraPos(seat.cameraPos, getWeaponCameraPos(vehicle, seatIndex))
        return merged?.hasFirstPersonFreeCamera ?: true
    }

    @JvmStatic
    fun hasThirdPersonFreeCamera(vehicle: VehicleEntity, seatIndex: Int): Boolean {
        val seat = vehicle.computed().seats().getOrNull(seatIndex) ?: return true
        val merged = mergeCameraPos(seat.cameraPos, getWeaponCameraPos(vehicle, seatIndex))
        return merged?.hasThirdPersonFreeCamera ?: true
    }

    /** 当前生效的第三人称位置骨骼（座位与当前武器 CameraPos 合并后）。 */
    @JvmStatic
    fun getThirdPersonBone(vehicle: VehicleEntity, seatIndex: Int): String? {
        return getBoneCameraPos(vehicle, seatIndex)
            ?.thirdPersonPosition?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 第三人称位置骨骼名（未合并的座位配置）。 */
    @JvmStatic
    fun getThirdPersonBone(seat: SeatInfo?): String? {
        return seat?.cameraPos?.thirdPersonPosition?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** 第三人称方向配置（骨骼名/方向名）。 */
    @JvmStatic
    fun getThirdPersonDirection(vehicle: VehicleEntity, seatIndex: Int): String? {
        return getBoneCameraPos(vehicle, seatIndex)?.thirdPersonDirection?.trim()?.takeIf { it.isNotEmpty() }
    }

    @JvmStatic
    fun getCameraPosition(vehicle: VehicleEntity, partialTicks: Float, zoom: Boolean, seatIndex: Int): Vec3? {
        val cameraPos = getBoneCameraPos(vehicle, seatIndex) ?: return null
        val instance = getMainModelInstance(vehicle) ?: return null
        val boneNames = getBoneNames(cameraPos, zoom)
        if (boneNames.isEmpty()) return null

        applyVehicleBonePose(vehicle, instance, partialTicks)

        val anchor = resolveBoneAnchor(instance, boneNames) ?: run {
            warnMissingBone(vehicle, boneNames.first())
            return null
        }

        return bonePositionToWorld(vehicle, partialTicks, anchor).takeIf {
            it.x.isFinite() && it.y.isFinite() && it.z.isFinite()
        }
    }

    /**
     * 计算第三人称骨骼在载具逻辑（数据）坐标系中的偏移（相对载具原点）。
     */
    @JvmStatic
    fun getThirdPersonBoneOffset(vehicle: VehicleEntity, partialTicks: Float, seatIndex: Int): Vec3? {
        val boneName = getThirdPersonBone(vehicle, seatIndex) ?: return null
        val instance = getMainModelInstance(vehicle) ?: return null
        applyVehicleBonePose(vehicle, instance, partialTicks)
        val anchor = resolveBoneAnchor(instance, listOf(boneName)) ?: run {
            warnMissingBone(vehicle, boneName)
            return null
        }
        val modelPosition = anchor.transform.transformPosition(Vector3f(anchor.pivot))
        // 模型坐标 -> 数据坐标：data = C * model，C = Ry(180°) => (-x, y, -z)
        val dataX = -modelPosition.x.toDouble()
        val dataY = modelPosition.y.toDouble()
        val dataZ = -modelPosition.z.toDouble()
        return Vec3(dataX, dataY, dataZ)
    }

    @JvmStatic
    fun getCameraDirection(vehicle: VehicleEntity, partialTicks: Float, zoom: Boolean, seatIndex: Int): Vec3? {
        val cameraPos = getBoneCameraPos(vehicle, seatIndex) ?: return null
        val instance = getMainModelInstance(vehicle) ?: return null
        val boneNames = getBoneNames(cameraPos, zoom)
        if (boneNames.isEmpty()) return null

        applyVehicleBonePose(vehicle, instance, partialTicks)

        val anchor = resolveBoneAnchor(instance, boneNames) ?: run {
            warnMissingBone(vehicle, boneNames.first())
            return null
        }

        val directionName = getDirectionSource(cameraPos, zoom)
        if (directionName != null && directionName != CameraPos.DIRECTION_BONE) {
            val boneRotation = resolveBoneRotation(instance, directionName)
            if (boneRotation != null) {
                return boneDirectionToWorld(vehicle, partialTicks, boneRotation)
            }
            return vehicle.getVectorFromString(directionName, partialTicks, seatIndex)
        }

        return boneDirectionToWorld(vehicle, partialTicks, anchor.transform)
    }

    /** 当前生效的方向配置：瞄准时优先 ZoomDirection，否则 Direction。 */
    @JvmStatic
    fun getDirectionSource(cameraPos: CameraPos?, zoom: Boolean): String? {
        if (cameraPos == null) return null
        val direction = cameraPos.direction.trim().takeIf { it.isNotEmpty() }
        return if (zoom) cameraPos.zoomDirection.trim().takeIf { it.isNotEmpty() } ?: direction else direction
    }

    internal fun getBoneNames(cameraPos: CameraPos, zoom: Boolean): List<String> = cameraPos.positionBones(zoom)

    @JvmStatic
    fun getMainModelInstance(vehicle: VehicleEntity): VehicleModelInstance? {
        return vehicle.getModelEntries().firstOrNull { !it.isLOD() }?.instance
    }

    private fun applyVehicleBonePose(vehicle: VehicleEntity, instance: VehicleModelInstance, partialTicks: Float) {
        instance.resetPose()

        // 主炮塔优先读取物理权威解算角，并与模型绑定倾角（如 ZTZ-99A 的 3°）合成；其余额外炮塔同步自身 runtime。
        val mainTurret = vehicle.mainTurretRuntime()
        val physicalMount = com.atsuishio.superbwarfare.physics.VehiclePhysics.articulationState(vehicle, partialTicks)
        for (turret in vehicle.turrets) {
            val usePhysical = physicalMount != null && turret === mainTurret
            val extraYaw = if (usePhysical) {
                Math.toDegrees(physicalMount!!.turretYawRad.toDouble()).toFloat()
            } else {
                Mth.lerp(partialTicks, turret.yawO, turret.yaw)
            }
            instance.getBone(turret.def.yawBone)?.let { yawBone ->
                val bindRot = vehicle.boneRuntime.bindRotationData(turret.def.yawBone)
                if (bindRot != null && (Math.abs(bindRot.x) > 1e-6 || Math.abs(bindRot.z) > 1e-6)) {
                    yawBone.rotation
                        .rotationZYX(bindRot.z.toFloat(), bindRot.y.toFloat(), bindRot.x.toFloat())
                        .rotateY((extraYaw + getShipYaw(vehicle)) * Mth.DEG_TO_RAD)
                } else {
                    yawBone.rotation.rotationY((extraYaw + getShipYaw(vehicle)) * Mth.DEG_TO_RAD)
                }
            }
            val extraPitch = if (usePhysical) {
                Math.toDegrees(physicalMount!!.barrelPitchRad.toDouble()).toFloat()
            } else {
                Mth.lerp(partialTicks, turret.pitchO, turret.pitch)
            }
            instance.getBone(turret.def.pitchBone)?.rotation?.rotationX(
                Mth.clamp(-extraPitch, turret.renderMinPitch, turret.renderMaxPitch) * Mth.DEG_TO_RAD
            )
        }
        // 第一人称瞄具挂在炮管下：与渲染器共用同一俯仰后滑移向量，避免炮管和镜头/准星错位。
        if (physicalMount != null) GunMountPose.slideRecoilBone(instance, physicalMount, 1f)
    }

    private fun getShipYaw(vehicle: VehicleEntity): Float {
        return vehicle.vehicle?.let {
            if (!ValkyrienSkiesCompat.hasMod()) null else ValkyrienSkiesCompat.getShipYaw(it)
        } ?: 0f
    }

    internal fun resolveBoneAnchor(instance: VehicleModelInstance, boneNames: List<String>): BoneAnchor? {
        for (name in boneNames) {
            val bone = instance.getBone(name) ?: continue
            val definition = bone.definition()
            val transform = instance.getGlobalTransform(bone.index())
            val pivot = Vector3f(definition.pivotX(), definition.pivotY(), definition.pivotZ())
            if (!pivot.isFinite || !transform.transformPosition(Vector3f(pivot)).isFinite) continue
            return BoneAnchor(transform, pivot)
        }
        return null
    }

    internal fun resolveBoneRotation(instance: VehicleModelInstance, boneName: String): Matrix4f? {
        val bone = instance.getBone(boneName)
        if (bone != null) {
            return instance.getGlobalTransform(bone.index())
        }
        return instance.getQueryTransform(boneName)
    }

    private fun bonePositionToWorld(
        vehicle: VehicleEntity,
        partialTicks: Float,
        anchor: BoneAnchor
    ): Vec3 {
        val modelPosition = anchor.transform.transformPosition(Vector3f(anchor.pivot))
        return transformModelPosition(vehicle, partialTicks, modelPosition)
    }

    private fun boneDirectionToWorld(
        vehicle: VehicleEntity,
        partialTicks: Float,
        rotationSource: Matrix4f
    ): Vec3? {
        val modelDirection = rotationSource.transformDirection(Vector3f(0f, 0f, -1f))
        if (modelDirection.lengthSquared() < 1.0E-12f) return null

        val worldDirection = getModelToWorldTransform(vehicle, partialTicks).transformDirection(
            Vector3d(modelDirection.x.toDouble(), modelDirection.y.toDouble(), modelDirection.z.toDouble())
        )
        return Vec3(worldDirection.x, worldDirection.y, worldDirection.z).normalize()
    }

    private fun transformModelPosition(vehicle: VehicleEntity, partialTicks: Float, modelPosition: Vector3f): Vec3 {
        val worldPosition = getModelToWorldTransform(vehicle, partialTicks).transform(
            Vector4d(
                modelPosition.x.toDouble(),
                modelPosition.y.toDouble(),
                modelPosition.z.toDouble(),
                1.0
            )
        )
        return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
    }

    private fun getModelToWorldTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        val transform = Matrix4d()
        val worldOrigin = com.atsuishio.superbwarfare.physics.VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks)
        transform.translate(worldOrigin.x, worldOrigin.y, worldOrigin.z)

        if (vehicle.usesQuaternionBody()) {
            val q = Quaternionf(vehicle.getBodyRotation(partialTicks))
                .mul(Quaternionf().rotationY(Math.PI.toFloat()))
            transform.rotate(Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()))
        } else {
            transform.rotateY(
                Math.toRadians((-Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot) + 180.0f).toDouble())
            )
            transform.rotateX(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.xRotO,
                        vehicle.xRot
                    ).toDouble()
                )
            )
            transform.rotateZ(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.prevRoll,
                        vehicle.roll
                    ).toDouble()
                )
            )
        }

        return transform
    }

    private fun warnMissingBone(vehicle: VehicleEntity, boneName: String) {
        val key = "position#" + vehicle.type.descriptionId + "#" + boneName
        if (warnedMissingBones.add(key)) {
            Mod.LOGGER.warn(
                "[CameraPos] 载具 {} 的模型里找不到可用的摄像机骨骼 {}" +
                        "（骨骼需要在主模型里存在并在烘焙时保留为运行时骨骼），已回退到乘客眼位/默认视角",
                vehicle.type.descriptionId, boneName
            )
        }
    }
}
