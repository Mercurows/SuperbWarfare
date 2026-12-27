package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraPos
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.tools.angleTo
import com.atsuishio.superbwarfare.physics.ArticulationRenderState
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.mojang.math.Axis
import net.minecraft.util.Mth
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.joml.*

/**
 * 处理载具相关动量、向量和旋转等数据的工具类
 */
object VehicleVecUtils {
    @JvmStatic
    fun transformPosition(transform: Matrix4d, x: Double, y: Double, z: Double): Vector4d =
        transform.transform(Vector4d(x, y, z, 1.0))

    @JvmStatic
    fun getYRotFromVector(vec3: Vec3) =
        Mth.atan2(vec3.x, vec3.z) * (180f / Math.PI)

    @JvmStatic
    fun getXRotFromVector(vec3: Vec3) =
        Mth.atan2(vec3.y, vec3.horizontalDistance()) * (180f / Math.PI)

    @JvmStatic
    fun getSubmergedHeight(entity: Entity) =
        entity.getFluidTypeHeight(entity.level().getFluidState(entity.blockPosition()).fluidType)

    /**
     * 获取四元数实体的局部Y轴（上方向）在世界空间中的单位向量
     */
    @JvmStatic
    fun getUpVec(q: Quaternionf): Vec3 {
        val dir = Vector3f()
        // 注意：JOML 的 positiveX/Y/Z 是逆旋转（R^T·e），必须用 transformPositiveX/Y/Z
        q.transformPositiveY(dir)
        return Vec3(dir.x.toDouble(), dir.y.toDouble(), dir.z.toDouble())
    }

    /**
     * 获取四元数实体的局部Z轴（前方向）在世界空间中的单位向量
     */
    @JvmStatic
    fun getFrontVec(q: Quaternionf): Vec3 {
        val dir = Vector3f()
        // JOML positiveZ 为逆旋转；transformPositiveZ 才是 R·e_z
        q.transformPositiveZ(dir)
        return Vec3(dir.x.toDouble(), dir.y.toDouble(), dir.z.toDouble())
    }

    /**
     * 获取四元数实体的局部X轴（右方向）在世界空间中的单位向量（取反，因为模型坐标系X轴朝左）
     */
    @JvmStatic
    fun getRightVec(q: Quaternionf): Vec3 {
        val dir = Vector3f()
        q.transformPositiveX(dir)
        dir.negate()
        return Vec3(dir.x.toDouble(), dir.y.toDouble(), dir.z.toDouble())
    }

    /**
     * 欧拉角 -> 四元数。约定与载具变换一致：
     * `R = Ry(-yaw) * Rx(pitch) * Rz(roll)`。
     */
    @JvmStatic
    fun eulerToQuaternion(yaw: Float, pitch: Float, roll: Float): Quaternionf {
        val d = Mth.DEG_TO_RAD
        return Quaternionf().rotationY(-yaw * d).rotateX(pitch * d).rotateZ(roll * d)
    }

    /**
     * 四元数 -> 欧拉角（YXZ，与 [eulerToQuaternion] 互逆）。
     * 返回 (pitch, yaw, roll) 微度；x = pitch，y = -yaw，z = roll。
     */
    @JvmStatic
    fun quaternionToEulerYXZ(q: Quaternionf, out: Vector3f = Vector3f()): Vector3f {
        q.getEulerAnglesYXZ(out)
        return out
    }

    /**
     * 从四元数精确反解欧拉角（pitch，yaw，roll）微度：
     * yaw/pitch 由前方向定义（pitch ∈ [-90,90]），roll 由 residual Rz 定义，
     * 对任意姿态都精确（包括机头竖直）。
     */
    @JvmStatic
    fun quatEulerDegrees(q: Quaternionf, out: Vector3f = Vector3f()): Vector3f {
        val f = getFrontVec(q)
        val h = Math.sqrt(f.x * f.x + f.z * f.z)
        val yaw = if (h > 1.0E-5) Mth.wrapDegrees((Math.atan2(-f.x, f.z) * Mth.RAD_TO_DEG).toFloat()) else 0f
        val pitch = (Math.atan2(-f.y, h) * Mth.RAD_TO_DEG).toFloat()
        val yawRad = yaw * Mth.DEG_TO_RAD
        val pitchRad = pitch * Mth.DEG_TO_RAD
        val residual = Quaternionf().rotationX(-pitchRad)
            .mul(Quaternionf().rotationY(yawRad))
            .mul(q)
        val xAxis = residual.transform(Vector3f(1f, 0f, 0f))
        val roll = Mth.wrapDegrees((Math.atan2(xAxis.y, xAxis.x) * Mth.RAD_TO_DEG).toFloat())
        return out.set(pitch, yaw, roll)
    }

    /**
     * 最短弧四元数插值（自动处理 q/-q 半球）
     */
    @JvmStatic
    fun slerpQuaternion(a: Quaternionf, b: Quaternionf, t: Float): Quaternionf {
        val dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
        val target = if (dot < 0f) {
            Quaternionf(-b.x, -b.y, -b.z, -b.w)
        } else {
            Quaternionf(b)
        }
        return Quaternionf(a).slerp(target, t).normalize()
    }

    @JvmStatic
    fun calculateAngle(move: Vec3, view: Vec3): Double {
        val nMove = move.multiply(1.0, 0.0, 1.0).normalize()
        val nView = view.multiply(1.0, 0.0, 1.0).normalize()
        return nMove.angleTo(nView)
    }

    @JvmStatic
    fun entityEyePos(entity: Entity, partialTicks: Float): Vec3 {
        return Vec3(
            Mth.lerp(partialTicks.toDouble(), entity.xo, entity.x),
            Mth.lerp(partialTicks.toDouble(), entity.yo + entity.eyeHeight, entity.eyeY),
            Mth.lerp(partialTicks.toDouble(), entity.zo, entity.z)
        )
    }

    @JvmStatic
    fun simulate3P(entity: Entity, partialTicks: Float, distance: Double, height: Double): Vec3 {
        return Vec3(
            Mth.lerp(
                partialTicks.toDouble(),
                entity.xo,
                entity.x
            ) - distance * entity.getViewVector(partialTicks).x,
            Mth.lerp(
                partialTicks.toDouble(),
                entity.yo + entity.eyeHeight + height,
                entity.eyeY + height
            ) - distance * entity.getViewVector(partialTicks).y,
            Mth.lerp(
                partialTicks.toDouble(),
                entity.zo,
                entity.z
            ) - distance * entity.getViewVector(partialTicks).z
        )
    }

    /**
     * 将有炮塔的载具驾驶员的面朝方向设置为炮塔角度
     *
     * @param player 载具驾驶员
     */
    @JvmStatic
    fun setDriverAngle(vehicle: VehicleEntity, player: Player) {
        if (vehicle.hasTurret()) {
            val barrelVector = vehicle.getBarrelVector(0, 1f)

            val xRot = getXRotFromVector(barrelVector)
            val yRot = getYRotFromVector(barrelVector)

            player.xRotO = -xRot.toFloat()
            player.xRot = -xRot.toFloat()
            player.yRotO = -yRot.toFloat()
            player.yRot = -yRot.toFloat()
            player.setYHeadRot(-yRot.toFloat())
        } else {
            player.xRotO = vehicle.xRot
            player.xRot = vehicle.xRot
            player.yRotO = vehicle.yRot
            player.yRot = vehicle.yRot
        }
    }

    /**
     * 计算载具受伤来源的角度
     *
     * @param vehicle    载具
     * @param source     伤害来源
     * @param multiplier 伤害倍率
     * @return 角度
     */
    @JvmStatic
    fun getDamageSourceAngle(vehicle: VehicleEntity, source: DamageSource, multiplier: Float): Float {
        var attacker = source.entity
        if (attacker == null) {
            attacker = source.directEntity
        }

        if (attacker != null) {
            val toVec = Vec3(
                vehicle.x,
                vehicle.y + vehicle.bbHeight / 2,
                vehicle.z
            ).vectorTo(attacker.position()).normalize()
            return Math.max(1f - multiplier * toVec.dot(vehicle.getViewVector(1f)), 0.5).toFloat()
        }
        return 1f
    }

    /**
     * 获取载具锁定向量
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 视角向量
     */
    @JvmStatic
    fun getSeekVec(vehicle: VehicleEntity, entity: Entity?, partialTicks: Float): Vec3? {
        val seatIndex = vehicle.getSeatIndex(entity)
        val data = vehicle.getGunData(seatIndex) ?: return vehicle.getViewVector(partialTicks)
        val source = data.get(GunProp.SEEK_WEAPON_INFO)?.seekDirection
            ?: return vehicle.getShootVec(entity, partialTicks)
        return vehicle.resolveShootDirection(source, partialTicks, seatIndex)
            ?: vehicle.getVectorFromString("Default", partialTicks, seatIndex)
    }

    /**
     * 获取载具射击向量
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 射击向量
     */
    @JvmStatic
    fun getShootVec(vehicle: VehicleEntity, entity: Entity?, partialTicks: Float): Vec3 {
        val data = vehicle.getGunData(vehicle.getSeatIndex(entity)) ?: return vehicle.getViewVector(partialTicks)

        vehicle.boneRuntime.shotDirection(data, partialTicks)?.let { return it }
        val seatIndex = vehicle.getSeatIndex(entity)
        return vehicle.resolveShootDirection(data.fireDirection(), partialTicks, seatIndex)
            ?: vehicle.getVectorFromString("Default", partialTicks, seatIndex)
    }

    @JvmStatic
    fun getShootVec(vehicle: VehicleEntity, weaponName: String, partialTicks: Float): Vec3 {
        val data = vehicle.getGunData(weaponName) ?: return vehicle.getViewVector(partialTicks)

        vehicle.boneRuntime.shotDirection(data, partialTicks)?.let { return it }
        return vehicle.resolveShootDirection(data.fireDirection(), partialTicks)
            ?: vehicle.getVectorFromString("Default", partialTicks)
    }

    /**
     * 获取乘客在载具上的摄像机位置
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 摄像机位置
     */
    @JvmStatic
    fun getCameraPos(vehicle: VehicleEntity, entity: Entity, partialTicks: Float): Vec3 {
        val index = vehicle.getSeatIndex(entity)
        val seat = vehicle.computed().seats().getOrNull(index) ?: return entityEyePos(entity, partialTicks)

        VehicleCameraUtils.getCameraPosition(vehicle, partialTicks, false, index)?.let { return it }

        val data = VehicleCameraUtils.mergeCameraPos(seat.cameraPos, VehicleCameraUtils.getWeaponCameraPos(vehicle, index))
            ?: return entityEyePos(entity, partialTicks)

        if (data.useSimulate3P) {
            val simulate3PPos = data.simulate3PPos
            return simulate3P(entity, partialTicks, simulate3PPos.x.toDouble(), simulate3PPos.y.toDouble())
        }

        return entityEyePos(entity, partialTicks)
    }

    /**
     * 获取乘客在载具上的摄像机方向
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 摄像机方向
     */
    @JvmStatic
    fun getCameraDirection(vehicle: VehicleEntity, entity: Entity, partialTicks: Float): Vec3 {
        if (ClientEventHandler.zoomVehicle) return vehicle.getZoomDirection(entity, partialTicks)
        val index = vehicle.getSeatIndex(entity)
        val seat = vehicle.computed().seats().getOrNull(index) ?: return entity.getViewVector(partialTicks)

        VehicleCameraUtils.getCameraDirection(vehicle, partialTicks, false, index)?.let { return it }

        val data = VehicleCameraUtils.mergeCameraPos(seat.cameraPos, VehicleCameraUtils.getWeaponCameraPos(vehicle, index))
            ?: return entity.getViewVector(partialTicks)
        if (data.useSimulate3P) return entity.getViewVector(partialTicks)
        return cameraDirectionFallback(vehicle, entity, partialTicks, data.direction)
    }

    /**
     * 获取载具瞄准的坐标
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 瞄准坐标
     */
    @JvmStatic
    fun getZoomPos(vehicle: VehicleEntity, entity: Entity, partialTicks: Float): Vec3 {
        val index = vehicle.getSeatIndex(entity)
        VehicleCameraUtils.getCameraPosition(vehicle, partialTicks, true, index)?.let { return it }
        return getCameraPos(vehicle, entity, partialTicks)
    }

    /**
     * 获取载具瞄准的方向
     *
     * @param vehicle      载具
     * @param entity       乘客
     * @param partialTicks 客户端ticks
     * @return 瞄准方向
     */
    @JvmStatic
    fun getZoomDirection(vehicle: VehicleEntity, entity: Entity, partialTicks: Float): Vec3 {
        val index = vehicle.getSeatIndex(entity)
        val seat = vehicle.computed().seats().getOrNull(index) ?: return entity.getViewVector(partialTicks)

        VehicleCameraUtils.getCameraDirection(vehicle, partialTicks, true, index)?.let { return it }

        val data = VehicleCameraUtils.mergeCameraPos(seat.cameraPos, VehicleCameraUtils.getWeaponCameraPos(vehicle, index))
            ?: return entity.getViewVector(partialTicks)
        if (data.useSimulate3P) return entity.getViewVector(partialTicks)
        return cameraDirectionFallback(vehicle, entity, partialTicks, VehicleCameraUtils.getDirectionSource(data, true))
    }

    /** Named directions remain independent of the camera's position anchor. */
    private fun cameraDirectionFallback(
        vehicle: VehicleEntity,
        entity: Entity,
        partialTicks: Float,
        direction: String?
    ): Vec3 {
        val name = direction?.trim().orEmpty()
        // Bone is resolved only by the bone-camera API; missing anchors use the entity view.
        if (name.isEmpty() || name == "Default" || name == CameraPos.DIRECTION_BONE) {
            return entity.getViewVector(partialTicks)
        }
        return vehicle.getVectorFromString(name, partialTicks, vehicle.getSeatIndex(entity))
    }

    // From Immersive_Aircraft
    @JvmStatic
    fun getVehicleYOffsetTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        if (vehicle.level().isClientSide) {
            VehiclePhysics.renderSnapshot(vehicle, partialTicks)
                ?.let { snapshot ->
                    return Matrix4d().translation(snapshot.rigid.position.x,
                        snapshot.rigid.position.y, snapshot.rigid.position.z)
                        .rotate(snapshot.rigid.rotation)
                }
        }
        vehicle.getPhysicsQuaternion(partialTicks)?.let { q ->
            val px = Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x)
            val py = Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y)
            val pz = Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
            return Matrix4d().translation(px, py, pz).rotate(q)
        }
        val transform = Matrix4d()
        transform.translate(
            Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
            Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
            Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
        )
        if (vehicle.usesQuaternionBody()) {
            transform.rotate(vehicle.getBodyRotation(partialTicks))
        } else {
            transform.rotate(Axis.YP.rotationDegrees(-Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)))
            transform.rotate(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, vehicle.xRotO, vehicle.xRot)))
            transform.rotate(Axis.ZP.rotationDegrees(Mth.lerp(partialTicks, vehicle.prevRoll, vehicle.roll)))
        }
        return transform
    }

    @JvmStatic
    fun getVehicleFlatTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        vehicle.getPhysicsQuaternion(partialTicks)?.let { q ->
            val pos = if (vehicle.level().isClientSide) {
                VehiclePhysics.renderSnapshot(vehicle, partialTicks)?.rigid?.position ?: vehicle.position()
            } else {
                Vec3(
                    Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
                    Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
                    Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z),
                )
            }
            val yawDeg = com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
                .fromQuaternion(q, vehicle.getYaw(partialTicks), vehicle.getRoll(partialTicks)).yawDeg
            return Matrix4d().translation(pos.x, pos.y, pos.z).rotateY(Math.toRadians(-yawDeg.toDouble()))
        }
        val transform = Matrix4d()
        transform.translate(
            Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
            Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
            Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
        )
        if (vehicle.usesQuaternionBody()) {
            // flat 只用水平 yaw：用派生的连续 yaw，避免 forward 近垂直时水平分量极小导致 yaw 跳变
            transform.rotate(Axis.YP.rotationDegrees(-vehicle.getYaw(partialTicks)))
        } else {
            transform.rotate(Axis.YP.rotationDegrees(-Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)))
        }
        return transform
    }

    @JvmStatic
    fun getClientVehicleTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        if (vehicle.level().isClientSide) {
            VehiclePhysics.renderSnapshot(vehicle, partialTicks)?.let { snapshot ->
                val followRoll = com.atsuishio.superbwarfare.config.client.ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get()
                return com.atsuishio.superbwarfare.physics.air.AttitudeIndicators.aircraftCameraTransform(
                    position = snapshot.rigid.position,
                    pivotHeight = 0.0,
                    vehicleRotation = snapshot.rigid.rotation,
                    freeYawDeg = ClientMouseHandler.freeCameraYaw,
                    freePitchDeg = ClientMouseHandler.freeCameraPitch,
                    followRoll = followRoll,
                )
            }
        }
        val transform = Matrix4d()
        transform.translate(
            Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
            Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
            Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
        )
        if (vehicle.usesQuaternionBody()) {
            // 保持旧观感：第三人称/freecam 不包含 body roll，且 freeYaw 按世界 yaw 叠加
            // 旧式：R = Ry(-yaw + freeYaw) * Rx(pitch + freePitch)
            val yaw = vehicle.getYaw(partialTicks)
            val pitch = vehicle.getPitch(partialTicks)
            transform.rotate(
                Axis.YP.rotationDegrees(
                    (-yaw + ClientMouseHandler.freeCameraYaw).toFloat()
                )
            )
            transform.rotate(
                Axis.XP.rotationDegrees(
                    (pitch + ClientMouseHandler.freeCameraPitch).toFloat()
                )
            )
        } else {
            transform.rotate(
                Axis.YP.rotationDegrees(
                    (-Mth.lerp(
                        partialTicks,
                        vehicle.yRotO,
                        vehicle.yRot
                    ) + ClientMouseHandler.freeCameraYaw).toFloat()
                )
            )
            transform.rotate(
                Axis.XP.rotationDegrees(
                    (Mth.lerp(
                        partialTicks,
                        vehicle.xRotO,
                        vehicle.xRot
                    ) + ClientMouseHandler.freeCameraPitch).toFloat()
                )
            )
        }
        return transform
    }

    /** 兼容入口：获取主炮塔世界变换矩阵（已接入多炮塔树与物理伺服角）。 */
    @JvmStatic
    fun getTurretTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        val mainId = vehicle.mainTurretIdOrNull() ?: return vehicle.getVehicleTransform(partialTicks)
        return vehicle.getTurretTransformById(mainId, partialTicks)
    }

    @JvmStatic
    fun getTurretVector(vehicle: VehicleEntity, partialTicks: Float): Vec3 {
        val transform = getTurretTransform(vehicle, partialTicks)
        val rootPosition = transformPosition(transform, 0.0, 0.0, 0.0)
        val targetPosition = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(rootPosition.x, rootPosition.y, rootPosition.z).vectorTo(
            Vec3(targetPosition.x, targetPosition.y, targetPosition.z)
        )
    }

    /** 兼容入口：获取主炮管世界变换矩阵（已接入多炮塔树与物理伺服角）。 */
    @JvmStatic
    fun getBarrelTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        val mainId = vehicle.mainTurretIdOrNull() ?: return vehicle.getVehicleTransform(partialTicks)
        return vehicle.getBarrelTransformById(mainId, partialTicks)
    }

    /** 兼容入口：仅使用指令角（不掺杂物理伺服/预测角）的主炮管指向向量。 */
    @JvmStatic
    fun getCommandBarrelVector(vehicle: VehicleEntity, partialTicks: Float): Vec3 {
        val mainId = vehicle.mainTurretIdOrNull() ?: return vehicle.getViewVector(partialTicks)
        val transform = vehicle.getCommandBarrelTransformById(mainId, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val tip = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(tip.x, tip.y, tip.z))
    }

}
