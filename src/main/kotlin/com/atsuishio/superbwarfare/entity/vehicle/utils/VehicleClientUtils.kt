package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraPos
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getYRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.transformPosition
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
import com.atsuishio.superbwarfare.tools.maxZoom
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.Quaternionf
import org.joml.Vector3f

/**
 * 处理载具客户端专用方法的工具类
 */
object VehicleClientUtils {

    /**
     * 获取视角旋转
     *
     * @param vehicle       载具
     * @param partialTicks  部分刻
     * @param player        玩家
     * @param zoom          是否在载具上瞄准
     * @param isFirstPerson 是否是第一人称视角
     * @return 视角旋转角度，如果不需要自定义视角则返回null
     */
    @OnlyIn(Dist.CLIENT)
    @JvmStatic
    fun getCameraRotation(
        vehicle: VehicleEntity,
        partialTicks: Float,
        player: Player,
        zoom: Boolean,
        isFirstPerson: Boolean
    ): Vec2? {
        val index = vehicle.getSeatIndex(player)
        val seat = vehicle.computed().seats().getOrNull(index)
        if (seat != null) {
            // 新第三人称：使用骨骼位置，旋转仍按载具 yaw/pitch + 自由视角，不带 roll
            if (!isFirstPerson && !zoom &&
                VehicleCameraUtils.getThirdPersonBone(vehicle, index) != null &&
                VehicleCameraUtils.getThirdPersonBoneOffset(vehicle, partialTicks, index) != null
            ) {
                val allowFree = VehicleCameraUtils.hasThirdPersonFreeCamera(vehicle, index)
                return Vec2(
                    (vehicle.getYaw(partialTicks) - if (allowFree) ClientMouseHandler.freeCameraYaw else 0.0).toFloat(),
                    (vehicle.getPitch(partialTicks) + if (allowFree) ClientMouseHandler.freeCameraPitch else 0.0).toFloat()
                )
            }
            // A successful rigid bone camera has already cancelled Camera.setup. Failed anchors
            // must continue through the normal eye/simulated camera fallback here.
            val data = VehicleCameraUtils.mergeCameraPos(seat.cameraPos, VehicleCameraUtils.getWeaponCameraPos(vehicle, index))
            if (data != null) {
                if (vehicle.useAircraftCamera(index)) {
                    // 数值偏移只指定位置，不继承驾驶舱的 Direction（如 Barrel:main）或机身朝向。
                    // 显式返回玩家视角，避免退回原版流程后再额外拉远 4 格。
                    if (!isFirstPerson && !zoom && data.thirdPersonPosition.isBlank() &&
                        data.thirdPersonDirection.isBlank()
                    ) {
                        return Vec2(player.getViewYRot(partialTicks), player.getViewXRot(partialTicks))
                    }
                    val isNacelle = ClientEventHandler.isNacelleControl(player)
                    val freeYaw = ClientMouseHandler.freeCameraYaw
                    val freePitch = ClientMouseHandler.freeCameraPitch
                    val q = vehicle.getPhysicsQuaternion(partialTicks)
                    if (q != null) {
                        val camBasis = if (isFirstPerson || isNacelle || ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get()) {
                            Quaternionf(q)
                                .rotateY(Math.toRadians(freeYaw).toFloat())
                                .rotateX(Math.toRadians(freePitch).toFloat())
                        } else {
                            AttitudeIndicators.aircraftCameraTransform(
                                Vec3.ZERO, 0.0, q, freeYaw, freePitch, followRoll = false
                            ).getNormalizedRotation(Quaternionf())
                        }
                        val dirVec = Vector3f().also { camBasis.transformPositiveZ(it) }
                        val (camYaw, camPitch) = AttitudeIndicators.cameraYawPitchFromDirection(
                            Vec3(dirVec.x.toDouble(), dirVec.y.toDouble(), dirVec.z.toDouble()),
                            vehicle.getAttitudeYaw(partialTicks) - freeYaw.toFloat(),
                        )
                        return Vec2(camYaw, camPitch)
                    }
                    return Vec2(
                        (vehicle.getYaw(partialTicks) - freeYaw).toFloat(),
                        (vehicle.getPitch(partialTicks) + freePitch).toFloat()
                    )
                }
                if (zoom || isFirstPerson) {
                    val directionName = VehicleCameraUtils.getDirectionSource(data, zoom).orEmpty()
                    val hasExplicitDirection = directionName.isNotEmpty() &&
                        directionName != "Default" && directionName != CameraPos.DIRECTION_BONE
                    if (!hasExplicitDirection && vehicle.controlsAnyTurret(index) &&
                        !vehicle.isDroneEngine && !ClientEventHandler.isFreeCam(player)
                    ) {
                        val controlled = vehicle.firstControlledTurret(index)
                        val barrelVector = if (controlled != null) {
                            vehicle.getBarrelVectorById(controlled.def.id, partialTicks)
                        } else {
                            vehicle.getBarrelVector(0, partialTicks)
                        }
                        if (barrelVector.lengthSqr() > 1.0E-8) {
                            return Vec2(
                                -getYRotFromVector(barrelVector).toFloat(),
                                -getXRotFromVector(barrelVector).toFloat()
                            )
                        }
                    }
                    return Vec2(
                        -getYRotFromVector(vehicle.cameraDirection(player, partialTicks)).toFloat(),
                        -getXRotFromVector(vehicle.cameraDirection(player, partialTicks)).toFloat()
                    )
                }
            } else {
                // 开放式炮塔/无 CameraPos 骨骼座位（如 M2HB / TOW / MK42）：
                // 决策 A3 同样将 1P/开镜视角锁死在真实物理炮管上，杜绝炮塔受阻时 1P 仍可自由旋转穿墙。
                if ((zoom || isFirstPerson) && vehicle.controlsAnyTurret(index) &&
                    !vehicle.isDroneEngine && !ClientEventHandler.isFreeCam(player)
                ) {
                    val pilotSeat = index == 0 && vehicle.isAerialVehicle && !vehicle.pilotCanControlTurrets
                    if (!pilotSeat || ClientEventHandler.isNacelleControl(player)) {
                        val controlled = vehicle.firstControlledTurret(index)
                        if (controlled != null) {
                            val barrelVector = vehicle.getBarrelVectorById(controlled.def.id, partialTicks)
                            if (barrelVector.lengthSqr() > 1.0E-8) {
                                return Vec2(
                                    -getYRotFromVector(barrelVector).toFloat(),
                                    -getXRotFromVector(barrelVector).toFloat()
                                )
                            }
                        }
                    }
                }
                return null
            }
        }
        return null
    }

    /**
     * 获取视角位置
     *
     * @param vehicle       载具
     * @param partialTicks  部分刻
     * @param player        玩家
     * @param zoom          是否在载具上瞄准
     * @param isFirstPerson 是否是第一人称视角
     * @return 视角位置，如果不需要自定义视角则返回null
     */
    @OnlyIn(Dist.CLIENT)
    @JvmStatic
    fun getCameraPosition(
        vehicle: VehicleEntity,
        partialTicks: Float,
        player: Player,
        zoom: Boolean,
        isFirstPerson: Boolean
    ): Vec3? {
        val index = vehicle.getSeatIndex(player)
        val seat = vehicle.computed().seats().getOrNull(index)
        if (seat != null) {
            if (!isFirstPerson && !zoom && VehicleCameraUtils.getThirdPersonBone(vehicle, index) != null) {
                val offset = VehicleCameraUtils.getThirdPersonBoneOffset(vehicle, partialTicks, index) ?: return null
                val transform = vehicle.getClientVehicleTransform(partialTicks)
                val maxCameraPosition = transformPosition(
                    transform,
                    offset.x,
                    offset.y + 0.1 * ClientMouseHandler.custom3pDistanceLerp,
                    offset.z - ClientMouseHandler.custom3pDistanceLerp
                )
                return maxCameraPosition.maxZoom(transform)
            }
            // Missing bone anchors retain the ordinary first-person/zoom fallback.
            val data = VehicleCameraUtils.mergeCameraPos(seat.cameraPos, VehicleCameraUtils.getWeaponCameraPos(vehicle, index))
            if (data != null) {
                if (zoom || isFirstPerson) {
                    return if (zoom) {
                        vehicle.getZoomPos(player, partialTicks)
                    } else {
                        vehicle.getCameraPos(player, partialTicks)
                    }
                }
            }
            return null
        }
        return null
    }

    /**
     * 客户端第一人称弹药HUD组件
     */
    @OnlyIn(Dist.CLIENT)
    @JvmStatic
    fun firstPersonAmmoComponent(vehicle: VehicleEntity, data: GunData, player: Player?): Component {
        val name = data.get(GunProp.NAME)
        if (name.isNullOrBlank()) return Component.empty()

        val ammoCount = vehicle.getAmmoCount(player)
        return Component.translatable(name, if (ammoCount == Int.MAX_VALUE) "∞" else ammoCount)
    }

    /**
     * 客户端第三人称弹药HUD组件
     */
    @OnlyIn(Dist.CLIENT)
    @JvmStatic
    fun thirdPersonAmmoComponent(vehicle: VehicleEntity, data: GunData, player: Player?): Component {
        return firstPersonAmmoComponent(vehicle, data, player)
    }
}
