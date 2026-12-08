package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat
import com.atsuishio.superbwarfare.data.StringOrVec3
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
                    position = StringOrVec3("nacelle_camera")
                    direction = StringOrVec3(CameraPos.DIRECTION_BONE)
                    thirdPersonPosition = StringOrVec3("nacelle_camera")
                    thirdPersonDirection = StringOrVec3("nacelle_camera")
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
    fun hasBoneCamera(vehicle: VehicleEntity, seatIndex: Int): Boolean {
        val cameraPos = getBoneCameraPos(vehicle, seatIndex) ?: return false
        return getBoneNames(cameraPos, false).isNotEmpty()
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
    fun mergeCameraPos(base: CameraPos?, override: CameraPos?): CameraPos? {
        if (override == null) return base
        if (base == null) return override
        fun StringOrVec3?.isNormalValue(): Boolean {
            if (this == null) return false
            if (isVec3) return true
            return !string.isNullOrBlank()
        }
        return CameraPos().apply {
            transform = base.transform
            position = if (override.position.isNormalValue()) override.position else base.position
            zoomPosition = if (override.zoomPosition.isNormalValue()) override.zoomPosition else base.zoomPosition
            // 旧 CameraBone 的默认 Direction 是 "Bone"：作为覆盖值时表示继承座位方向，
            // 只有明确写了骨骼名/方向名时才覆盖。
            val overrideDirection = override.direction
            val overrideDirectionExplicit = overrideDirection != null && (
                overrideDirection.isVec3 ||
                    (!overrideDirection.string.isNullOrBlank() && overrideDirection.string != CameraPos.DIRECTION_BONE)
                )
            direction = if (overrideDirectionExplicit) overrideDirection else base.direction
            zoomDirection = if (override.zoomDirection.isNormalValue()) override.zoomDirection else base.zoomDirection
            thirdPersonPosition =
                if (override.thirdPersonPosition.isNormalValue()) override.thirdPersonPosition else base.thirdPersonPosition
            thirdPersonDirection =
                if (override.thirdPersonDirection.isNormalValue()) override.thirdPersonDirection else base.thirdPersonDirection
            hasFirstPersonFreeCamera =
                override.hasFirstPersonFreeCamera ?: base.hasFirstPersonFreeCamera
            hasThirdPersonFreeCamera =
                override.hasThirdPersonFreeCamera ?: base.hasThirdPersonFreeCamera
            useFixedCameraPos = base.useFixedCameraPos
            useSimulate3P = base.useSimulate3P
            simulate3PPos = base.simulate3PPos
        }
    }

    /**
     * 是否至少有一个位置字段是骨骼名（字符串）。
     * 只有这种情况下才走骨骼相机；坐标形式的 CameraPos 仍走旧式相机链路。
     */
    @JvmStatic
    fun hasBonePosition(cameraPos: CameraPos?): Boolean {
        if (cameraPos == null) return false
        return cameraPos.position?.isString == true ||
                cameraPos.zoomPosition?.isString == true ||
                cameraPos.thirdPersonPosition?.isString == true
    }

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
            ?.thirdPersonPosition?.takeIf { it.isString }?.string?.takeIf { it.isNotBlank() }
    }

    /** 第三人称位置骨骼名（未合并的座位配置）。 */
    @JvmStatic
    fun getThirdPersonBone(seat: SeatInfo?): String? {
        return seat?.cameraPos?.thirdPersonPosition?.takeIf { it.isString }?.string?.takeIf { it.isNotBlank() }
    }

    /** 第三人称方向配置（骨骼名/方向名）。 */
    @JvmStatic
    fun getThirdPersonDirection(vehicle: VehicleEntity, seatIndex: Int): StringOrVec3? {
        return getBoneCameraPos(vehicle, seatIndex)?.thirdPersonDirection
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

        return bonePositionToWorld(vehicle, partialTicks, anchor)
    }

    /**
     * 计算第三人称骨骼在载具逻辑（数据）坐标系中的偏移（相对 rotateOffsetHeight 枢轴）。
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
        // 模型坐标 -> 数据坐标：data = C * model，C = Ry(180°) => (-x, y, -z)；再扣除 rotateOffsetHeight 枢轴
        val dataX = -modelPosition.x.toDouble()
        val dataY = modelPosition.y.toDouble() - vehicle.rotateOffsetHeight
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

        val source = getDirectionSource(cameraPos, zoom)
        if (source != null && source.isString) {
            val directionName = source.string?.trim().orEmpty()
            if (directionName.isNotEmpty() && directionName != CameraPos.DIRECTION_BONE) {
                val boneRotation = resolveBoneRotation(instance, directionName)
                if (boneRotation != null) {
                    return boneDirectionToWorld(vehicle, partialTicks, boneRotation)
                }
                return vehicle.getVectorFromString(directionName, partialTicks, seatIndex)
            }
        }

        return boneDirectionToWorld(vehicle, partialTicks, anchor.transform)
    }

    /** 当前生效的方向配置：瞄准时优先 ZoomDirection，否则 Direction。 */
    @JvmStatic
    fun getDirectionSource(cameraPos: CameraPos?, zoom: Boolean): StringOrVec3? {
        if (cameraPos == null) return null
        return if (zoom) (cameraPos.zoomDirection ?: cameraPos.direction) else cameraPos.direction
    }

    internal fun getBoneNames(cameraPos: CameraPos, zoom: Boolean): List<String> {
        val baseBone = cameraPos.position?.takeIf { it.isString }?.string?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        if (!zoom) return listOf(baseBone)

        val zoomBone = cameraPos.zoomPosition?.takeIf { it.isString }?.string?.takeIf { it.isNotBlank() }
        return if (zoomBone.isNullOrBlank() || zoomBone == baseBone) {
            listOf(baseBone)
        } else {
            listOf(zoomBone, baseBone)
        }
    }

    @JvmStatic
    fun getMainModelInstance(vehicle: VehicleEntity): VehicleModelInstance? {
        val entries = vehicle.getModelEntries()
        if (entries.isEmpty()) return null
        return (entries.firstOrNull { !it.isLOD() } ?: entries.first()).instance
    }

    private fun applyVehicleBonePose(vehicle: VehicleEntity, instance: VehicleModelInstance, partialTicks: Float) {
        instance.resetPose()

        // 额外炮塔（hmg 等）也必须同步到骨骼；否则 HUD/相机路径会拿到静态骨骼
        for (turret in vehicle.turrets) {
            val extraYaw = Mth.lerp(partialTicks, turret.yawO, turret.yaw)
            instance.getBone(turret.def.yawBone)?.rotation?.rotationY(
                (extraYaw + getShipYaw(vehicle)) * Mth.DEG_TO_RAD
            )
            val extraPitch = Mth.lerp(partialTicks, turret.pitchO, turret.pitch)
            instance.getBone(turret.def.pitchBone)?.rotation?.rotationX(
                Mth.clamp(-extraPitch, turret.renderMinPitch, turret.renderMaxPitch) * Mth.DEG_TO_RAD
            )
        }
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
            return BoneAnchor(
                instance.getGlobalTransform(bone.index()),
                Vector3f(definition.pivotX(), definition.pivotY(), definition.pivotZ())
            )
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

        transform.translate(
            Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
            Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
            Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
        )

        val root = vehicle.rotateOffsetHeight
        transform.translate(0.0, root, 0.0)
        if (vehicle.usesQuaternionBody()) {
            // 四元数载具：模型旋转 = bodyQuat * Ry(π)，再叠加 fakePitch/fakeRoll（模型局部）
            val q = Quaternionf(vehicle.getBodyRotation(partialTicks))
                .mul(Quaternionf().rotationY(Math.PI.toFloat()))
            val fakePitch = Mth.lerp(partialTicks, vehicle.fakePitchO, vehicle.fakePitch)
            val fakeRoll = Mth.lerp(partialTicks, vehicle.fakeRollO, vehicle.fakeRoll)
            val rollDeg = vehicle.getRoll(partialTicks)
            q.rotateZ(rollDeg * Mth.DEG_TO_RAD)
                .rotateX(-fakePitch * Mth.DEG_TO_RAD)
                .rotateZ(-(rollDeg + fakeRoll) * Mth.DEG_TO_RAD)
            transform.rotate(Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()))
        } else {
            transform.rotateY(
                Math.toRadians((-Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot) + 180.0f).toDouble())
            )
            transform.rotateX(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.xRotO + vehicle.fakePitchO,
                        vehicle.xRot + vehicle.fakePitch
                    ).toDouble()
                )
            )
            transform.rotateZ(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.prevRoll + vehicle.fakeRollO,
                        vehicle.roll + vehicle.fakeRoll
                    ).toDouble()
                )
            )
        }
        transform.translate(0.0, -root, 0.0)

        return transform
    }

    private fun warnMissingBone(vehicle: VehicleEntity, boneName: String) {
        val key = "position#" + vehicle.type.descriptionId + "#" + boneName
        if (warnedMissingBones.add(key)) {
            Mod.LOGGER.warn(
                "[CameraPos] 载具 {} 的模型里找不到可用的摄像机骨骼 {}" +
                        "（骨骼需要在主模型里存在，且名字包含 camera 以便烘焙时保留为运行时骨骼），已回退到旧的手写视角系统",
                vehicle.type.descriptionId, boneName
            )
        }
    }
}
