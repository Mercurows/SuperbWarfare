package com.atsuishio.superbwarfare.client.camera

import com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer
import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraPos
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCameraUtils
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleShotDirection
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
import com.atsuishio.superbwarfare.tools.getMaxZoom
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Camera
import net.minecraft.client.CameraType
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.event.ViewportEvent
import net.minecraftforge.eventbus.api.EventPriority
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import org.joml.Matrix3f
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.joml.Vector4d
import java.lang.Math
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2

@OnlyIn(Dist.CLIENT)
@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE, value = [Dist.CLIENT])
object VehicleBoneCamera {

    @JvmField
    var activeThisFrame = false

    @JvmField
    var cameraRoll = 0f

    @JvmField
    val activeOrientation = Quaternionf()
    private val CAMERA_TO_MODEL = Quaternionf().rotationY(Math.PI.toFloat())
    private val TMP_LEFT = Vector3f()
    private val TMP_UP = Vector3f()

    data class RigidView(val position: Vec3, val orientation: Quaternionf)

    private fun validatedRigidView(position: Vec3, orientation: Quaternionf): RigidView? {
        val lengthSquared = orientation.lengthSquared()
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite() ||
            !orientation.x.isFinite() || !orientation.y.isFinite() || !orientation.z.isFinite() ||
            !orientation.w.isFinite() || !lengthSquared.isFinite() || lengthSquared < 1.0e-12f
        ) return null
        return RigidView(position, orientation.normalize())
    }

    data class ShotPose(val position: Vec3, val direction: Vec3)

    private class CachedShotPose(
        var frameId: Long = Long.MIN_VALUE,
        var vehicleId: Int = Int.MIN_VALUE,
        var partialTicks: Float = Float.NaN,
        var gunData: GunData? = null,
        var fireIndex: Int = Int.MIN_VALUE,
        var ammo: Int = Int.MIN_VALUE,
        var pose: ShotPose? = null,
    )
    private val shotPoseCache = Array(4) { CachedShotPose() }
    private var shotPoseCursor = 0

    /** Sample the muzzle origin and forward axis together at the visible frame's time. */
    @JvmStatic
    fun renderedShotPose(
        vehicle: VehicleEntity,
        player: Player,
        partialTicks: Float,
        data: GunData? = vehicle.getGunData(vehicle.getSeatIndex(player))
    ): ShotPose? {
        if (!partialTicks.isFinite() || data == null) return null
        val frameId = com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer.renderFrameId
        val fireIndex = data.fireIndex.get()
        val ammo = data.ammo.get()
        if (frameId > 0L) {
            for (slot in shotPoseCache) {
                if (slot.frameId == frameId &&
                    slot.vehicleId == vehicle.id &&
                    slot.partialTicks == partialTicks &&
                    slot.gunData === data &&
                    slot.fireIndex == fireIndex &&
                    slot.ammo == ammo
                ) {
                    return slot.pose
                }
            }
        }
        val computed = computeRenderedShotPose(vehicle, player, partialTicks, data)
        if (frameId > 0L) {
            val slot = shotPoseCache[shotPoseCursor and 3]
            shotPoseCursor++
            slot.frameId = frameId
            slot.vehicleId = vehicle.id
            slot.partialTicks = partialTicks
            slot.gunData = data
            slot.fireIndex = fireIndex
            slot.ammo = ammo
            slot.pose = computed
        }
        return computed
    }

    private fun computeRenderedShotPose(
        vehicle: VehicleEntity,
        player: Player,
        partialTicks: Float,
        data: GunData,
    ): ShotPose? {
        val renderer = mc.entityRenderDispatcher.getRenderer(vehicle) as? GeoVehicleRenderer<*>
        val point = data.get(GunProp.SHOOT_POS)
        val seatIndex = vehicle.getSeatIndex(player)
        // Use the supplied weapon/index, not the player's potentially changed selection.
        val source = data.fireDirection()
        val logicalDirection = vehicle.boneRuntime.shotDirection(data, partialTicks)
            ?: vehicle.resolveShootDirection(source, partialTicks, seatIndex)
            ?: vehicle.getVectorFromString("Default", partialTicks, seatIndex)
        val hasExplicitDirection = point.directions.isNotEmpty()
        val directionBone = source.takeIf { hasExplicitDirection && !vehicle.isNamedShootDirection(it) }
        val boneName = point.boneAt(data.fireIndex.get(), data.ammo.get())
        var renderedPosition: Vector3d? = null
        var renderedAutoDirection: Vector3d? = null
        var renderedBoneDirection: Vector3d? = null
        if ((boneName != null || directionBone != null) && renderer != null) {
            val instance = VehicleCameraUtils.getMainModelInstance(vehicle)
            if (instance != null) {
                val yaw = Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)
                // Pose once: direction and origin may reference different animated/custom-part bones.
                renderer.poseModelForCamera(vehicle, instance, partialTicks, yaw)
                val modelTransform = Matrix4d(renderer.buildCameraModelTransform(vehicle, partialTicks, yaw))
                val worldOrigin = VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks)
                if (directionBone != null) {
                    VehicleCameraUtils.resolveBoneAnchor(instance, listOf(directionBone))?.let { anchor ->
                        renderedBoneDirection = Matrix4d(modelTransform).mul(Matrix4d(anchor.transform))
                            .transformDirection(Vector3d(0.0, 0.0, -1.0))
                            .takeIf { it.isFinite && it.lengthSquared().isFinite() && it.lengthSquared() >= 1e-12 }
                    }
                }
                if (boneName != null) {
                    VehicleCameraUtils.resolveBoneAnchor(instance, listOf(boneName))?.let { anchor ->
                        val transform = Matrix4d(modelTransform).mul(Matrix4d(anchor.transform))
                        renderedPosition = transform.transformPosition(Vector3d(
                            anchor.pivot.x.toDouble(), anchor.pivot.y.toDouble(), anchor.pivot.z.toDouble()
                        )).add(worldOrigin.x, worldOrigin.y, worldOrigin.z)
                        renderedAutoDirection = transform.transformDirection(Vector3d(0.0, 0.0, -1.0))
                    }
                }
            }
        }
        // Velocity stays world-aligned; other named/missing bone directions retain hull compensation.
        val explicitDirection = if (hasExplicitDirection) renderedBoneDirection
            ?: renderedLogicalDirection(vehicle, renderer, partialTicks, source, logicalDirection) else null
        renderedPosition?.let { position ->
            return validatedShotPose(position, explicitDirection ?: renderedAutoDirection!!)
        }
        // An independently resolved rendered direction remains usable even if the muzzle is missing.
        vehicle.boneRuntime.shotTransform(data, partialTicks)?.let { transform ->
            return validatedShotPose(
                transform.transformPosition(Vector3d()),
                explicitDirection ?: transform.transformDirection(Vector3d(0.0, 0.0, -1.0))
            )
        }

        val logicalPosition = vehicle.boneRuntime.shotPosition(data, partialTicks) ?: vehicle.getEyePosition(partialTicks)
        val position = Vector3d(logicalPosition.x, logicalPosition.y, logicalPosition.z)
        val direction = Vector3d(logicalDirection.x, logicalDirection.y, logicalDirection.z)
        if (renderer == null) return validatedShotPose(position, direction)
        val inverseHull = vehicle.getVehicleTransform(partialTicks).invert()
        inverseHull.transformPosition(position)
        inverseHull.transformDirection(direction)
        // The renderer matrix is relative to the entity origin and the model faces -Z.
        // Convert the logical +Z hull, then restore the same interpolated world origin
        // used by the bone camera (not the entity's un-interpolated tick position).
        val renderedHull = Matrix4d(renderer.buildCameraModelTransform(
            vehicle, partialTicks, Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)
        )).rotateY(Math.PI)
        val worldOrigin = VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks)
        renderedHull.transformPosition(position).add(worldOrigin.x, worldOrigin.y, worldOrigin.z)
        renderedHull.transformDirection(direction)
        return validatedShotPose(position, explicitDirection ?: direction)
    }

    /** Compensate hull-local aim without rotating world-space velocity along visual inertia. */
    private fun renderedLogicalDirection(
        vehicle: VehicleEntity,
        renderer: GeoVehicleRenderer<*>?,
        partialTicks: Float,
        source: String,
        logicalDirection: Vec3
    ): Vector3d {
        val direction = Vector3d(logicalDirection.x, logicalDirection.y, logicalDirection.z)
        if (renderer == null) return direction
        val renderedHull = Matrix4d(renderer.buildCameraModelTransform(
            vehicle, partialTicks, Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)
        )).rotateY(Math.PI)
        return VehicleShotDirection.toRenderedWorld(source, direction, vehicle.getVehicleTransform(partialTicks), renderedHull)
    }

    private fun validatedShotPose(position: Vector3d, direction: Vector3d): ShotPose? {
        val lengthSquared = direction.lengthSquared()
        if (!position.isFinite || !direction.isFinite || !lengthSquared.isFinite() || lengthSquared < 1e-12) return null
        direction.normalize()
        return ShotPose(Vec3(position.x, position.y, position.z), Vec3(direction.x, direction.y, direction.z))
    }

    /** Compatibility entry point for callers that only need the visible muzzle direction. */
    @JvmStatic
    fun renderedShootDirection(vehicle: VehicleEntity, player: Player, partialTicks: Float): Vec3 =
        renderedShotPose(vehicle, player, partialTicks)?.direction ?: vehicle.getShootVec(player, partialTicks)

    @JvmStatic
    fun shouldNailCamera(vehicle: VehicleEntity?, player: Player?): Boolean {
        if (vehicle == null || player == null) return false
        val seatIndex = vehicle.getSeatIndex(player)
        if (seatIndex < 0) return false
        if (!VehicleCameraUtils.hasBoneCamera(vehicle, seatIndex, ClientEventHandler.zoomVehicle)) return false
        return ClientEventHandler.zoomVehicle || mc.options.cameraType == CameraType.FIRST_PERSON
    }

    /** 第三人称骨骼相机：位置绑定 3p 骨骼、旋转包含 body roll，保留自由视角 */
    @JvmStatic
    fun shouldNailThirdPersonCamera(vehicle: VehicleEntity?, player: Player?): Boolean {
        if (vehicle == null || player == null) return false
        if (ClientEventHandler.zoomVehicle) return false
        if (mc.options.cameraType == CameraType.FIRST_PERSON) return false
        val seatIndex = vehicle.getSeatIndex(player)
        if (seatIndex < 0) return false
        return VehicleCameraUtils.getThirdPersonBone(vehicle, seatIndex) != null ||
            (seatIndex == 0 && vehicle.computed().engineType == EngineType.TOM6)
    }

    /**
     * 第三人称骨骼相机：
     * - 位置直接绑定到 ThirdPersonBone 的世界位置（含 body roll）；
     * - 基础朝向 = 载具本体朝向（含 roll）；
     * - 自由视角 = 在本体局部轴上叠加 freeYaw/freePitch（保留旧方向感）；
     * - 滚轮距离沿本体后方/上方平移（与载具后方/上方方向一致，但随 body roll 旋转）。
     */
    /**
     * 构造水平无滚转或稳像云台专用的「模型空间 → 世界」变换（绕 `(0, rootY, 0)` 旋转）：
     * - 普通四旋翼无人机（`EngineType.DRONE`）：仅保留世界水平偏航，完全隔绝 ±30° 机身加减速倾转（云台俯仰由骨骼链提供）；
     * - 固定翼/直升机第三人称且 `AIRCRAFT_CAMERA_ROLL_3P = false`：沿用 [AttitudeIndicators.aircraftCameraTransform] 维持水平地平线。
     */
    private fun buildCameraHullTransform(
        vehicle: VehicleEntity,
        renderer: GeoVehicleRenderer<*>,
        partialTicks: Float,
        entityYaw: Float,
        thirdPerson: Boolean,
    ): Matrix4f {
        val rawModelToWorld = renderer.buildCameraModelTransform(vehicle, partialTicks, entityYaw)
        val engineType = vehicle.computed().engineType
        val rootY = 0f

        if (engineType == EngineType.DRONE) {
            val bodyQuat = vehicle.getPhysicsQuaternion(partialTicks)
                ?: Quaternionf().setFromUnnormalized(Matrix3f(rawModelToWorld)).mul(CAMERA_TO_MODEL)
            val yawDeg = AttitudeIndicators.fromQuaternion(bodyQuat, entityYaw).yawDeg
            val levelModelQuat = Quaternionf()
                .rotationY(Math.toRadians(-yawDeg.toDouble()).toFloat())
                .mul(CAMERA_TO_MODEL)
            return Matrix4f()
                .translate(0f, rootY, 0f)
                .rotate(levelModelQuat)
                .translate(0f, -rootY, 0f)
        }

        val isAir = vehicle.vehicleType == VehicleType.AIRPLANE || vehicle.vehicleType == VehicleType.HELICOPTER
        val isNacelle = mc.player?.let { ClientEventHandler.isNacelleControl(it) } == true
        if (thirdPerson && isAir && !isNacelle && !ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get()) {
            val bodyQuat = vehicle.getPhysicsQuaternion(partialTicks)
                ?: Quaternionf().setFromUnnormalized(Matrix3f(rawModelToWorld)).mul(CAMERA_TO_MODEL)
            val levelBodyQuat = AttitudeIndicators.aircraftCameraTransform(
                Vec3.ZERO, 0.0, bodyQuat, 0.0, 0.0, followRoll = false
            ).getNormalizedRotation(Quaternionf())
            val levelModelQuat = Quaternionf(levelBodyQuat).mul(CAMERA_TO_MODEL)
            return Matrix4f()
                .translate(0f, rootY, 0f)
                .rotate(levelModelQuat)
                .translate(0f, -rootY, 0f)
        }

        return rawModelToWorld
    }

    @JvmStatic
    fun resolveThirdPerson(vehicle: VehicleEntity, seatIndex: Int, partialTicks: Float): RigidView? {
        val boneName = VehicleCameraUtils.getThirdPersonBone(vehicle, seatIndex)
            ?: return resolveAircraftOffset(vehicle, seatIndex, partialTicks)
        val instance = VehicleCameraUtils.getMainModelInstance(vehicle) ?: return null
        val renderer = mc.entityRenderDispatcher.getRenderer(vehicle) as? GeoVehicleRenderer<*> ?: return null
        val entityYaw = Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)

        renderer.poseModelForCamera(vehicle, instance, partialTicks, entityYaw)

        val anchor = VehicleCameraUtils.resolveBoneAnchor(instance, listOf(boneName)) ?: return null
        val modelToWorld = buildCameraHullTransform(vehicle, renderer, partialTicks, entityYaw, thirdPerson = true)
        val modelToWorldRotation = Quaternionf().setFromUnnormalized(Matrix3f(modelToWorld))
        val boneModelPosition = anchor.transform.transformPosition(Vector3f(anchor.pivot))
        val offset = modelToWorld.transformPosition(boneModelPosition)
        val worldOrigin = VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks)
        var position = Vec3(
            worldOrigin.x + offset.x,
            worldOrigin.y + offset.y,
            worldOrigin.z + offset.z
        )

        // 基础朝向：默认使用第三人称定位点自身的世界旋转；
        // 若配置 ThirdPersonDirection，则位置仍用 ThirdPersonBone，旋转改用指定方向骨骼。
        val thirdDirection = VehicleCameraUtils.getThirdPersonDirection(vehicle, seatIndex)
            ?.takeUnless { it == CameraPos.DIRECTION_BONE }
        val directionRotation = if (thirdDirection != null) {
            VehicleCameraUtils.resolveBoneRotation(instance, thirdDirection)
        } else {
            null
        }
        val directionVector = if (thirdDirection != null && directionRotation == null) {
            vehicle.getVectorFromString(thirdDirection, partialTicks, seatIndex).takeIf { it.lengthSqr() > 1.0E-8 }
        } else {
            null
        }
        val baseOrientation = when {
            directionRotation != null -> Quaternionf(modelToWorldRotation)
                .mul(Quaternionf().setFromUnnormalized(Matrix3f(directionRotation)))
                .mul(CAMERA_TO_MODEL)

            directionVector != null -> {
                // 非骨骼方向字符串（如 Barrel/Passenger）回退：由世界前向量反解相机 yaw/pitch
                val forward = directionVector.normalize()
                val yaw = atan2(-forward.x, forward.z)
                // rotationYXZ(-yaw, pitch) 的 forward.y = -sin(pitch)，因此需要取反
                val pitch = -asin(forward.y.coerceIn(-1.0, 1.0))
                Quaternionf().rotationYXZ(-yaw.toFloat(), pitch.toFloat(), 0f)
            }

            else -> Quaternionf(modelToWorldRotation)
                .mul(Quaternionf().setFromUnnormalized(Matrix3f(anchor.transform)))
                .mul(CAMERA_TO_MODEL)
        }

        val allowFree = VehicleCameraUtils.hasThirdPersonFreeCamera(vehicle, seatIndex)
        val qFree = if (allowFree) {
            freeLook(vehicle, baseOrientation)
        } else {
            Quaternionf(baseOrientation)
        }

        // 滚轮拉远/拉近：沿本体后方（-forward）与上方（+up）0.1 倍
        val distance = ClientMouseHandler.custom3pDistanceLerp
        if (distance != 0.0) {
            val forward = Quaternionf(baseOrientation).transform(Vector3f(0f, 0f, 1f))
            val up = Quaternionf(baseOrientation).transform(Vector3f(0f, 1f, 0f))
            position = position.add(
                -forward.x * distance + up.x * 0.1 * distance,
                -forward.y * distance + up.y * 0.1 * distance,
                -forward.z * distance + up.z * 0.1 * distance
            )
        }

        val clipPivot = thirdPersonClipPivot(worldOrigin, modelToWorld, vehicle.bbHeight.toDouble())
        if (allowFree && (ClientMouseHandler.freeCameraYaw != 0.0 || ClientMouseHandler.freeCameraPitch != 0.0)) {
            val delta = Quaternionf(qFree).mul(Quaternionf(baseOrientation).conjugate()).normalize()
            val offsetFromHull = position.subtract(clipPivot).toVector3f()
            delta.transform(offsetFromHull)
            position = clipPivot.add(offsetFromHull.x.toDouble(), offsetFromHull.y.toDouble(), offsetFromHull.z.toDouble())
        }
        return clippedView(clipPivot, position, qFree)
    }

    internal fun thirdPersonClipPivot(worldOrigin: Vec3, modelToWorld: Matrix4f, bbHeight: Double): Vec3 {
        val localY = maxOf(bbHeight * 0.5, 0.25)
        val upOffset = modelToWorld.transformDirection(Vector3f(0f, localY.toFloat(), 0f))
        return worldOrigin.add(upOffset.x.toDouble(), upOffset.y.toDouble(), upOffset.z.toDouble())
    }

    internal fun aircraftOffsetCameraPose(
        rigidPosition: Vec3,
        rigidRotation: Quaternionf,
        pivotLocalY: Double,
        offset: Vec3,
        freeYawDeg: Double,
        freePitchDeg: Double,
        followRoll: Boolean,
    ): Pair<Vec3, RigidView?> {
        val bodyUp = Vector3f(0f, pivotLocalY.toFloat(), 0f).rotate(rigidRotation)
        val pivot = rigidPosition.add(bodyUp.x.toDouble(), bodyUp.y.toDouble(), bodyUp.z.toDouble())
        val transform = AttitudeIndicators.aircraftCameraTransform(
            pivot, 0.0, rigidRotation,
            freeYawDeg,
            freePitchDeg,
            followRoll,
        )
        val position = transform.transformPosition(Vector3d(offset.z, offset.y, -offset.x))
        val view = validatedRigidView(
            Vec3(position.x, position.y, position.z),
            transform.getNormalizedRotation(Quaternionf()),
        )
        return pivot to view
    }

    private fun clippedView(origin: Vec3, position: Vec3, orientation: Quaternionf): RigidView? {
        val transform = Matrix4d().translation(origin.x, origin.y, origin.z)
        val clipped = getMaxZoom(transform, Vector4d(position.x, position.y, position.z, 1.0))
        return validatedRigidView(clipped, orientation)
    }

    /** Numeric third-person offsets use the same aircraft axes as bone cameras. */
    private fun resolveAircraftOffset(vehicle: VehicleEntity, seat: Int, partial: Float): RigidView? {
        val pose = VehiclePhysics.renderSnapshot(vehicle, partial)?.rigid ?: return null
        val offset = vehicle.getThirdPersonCameraPosition(seat)
        val free = VehicleCameraUtils.hasThirdPersonFreeCamera(vehicle, seat)
        val pivotLocalY = resolveAircraftOffsetPivotHeight(vehicle, seat)
        val (pivot, rawView) = aircraftOffsetCameraPose(
            rigidPosition = pose.position,
            rigidRotation = pose.rotation,
            pivotLocalY = pivotLocalY,
            offset = offset,
            freeYawDeg = if (free) ClientMouseHandler.freeCameraYaw else 0.0,
            freePitchDeg = if (free) ClientMouseHandler.freeCameraPitch else 0.0,
            followRoll = ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get(),
        )
        val view = rawView ?: return null
        return clippedView(pivot, view.position, view.orientation)
    }

    private fun resolveAircraftOffsetPivotHeight(vehicle: VehicleEntity, seat: Int): Double {
        val fallback = maxOf(vehicle.bbHeight.toDouble(), 1.0)
        val seatBone = vehicle.computed().seats().getOrNull(seat)?.position
        val seatLocalY = if (!seatBone.isNullOrBlank()) {
            VehicleCameraUtils.getMainModelInstance(vehicle)
                ?.let { VehicleCameraUtils.resolveBoneAnchor(it, listOf(seatBone)) }
                ?.let { it.transform.transformPosition(Vector3f(it.pivot)).y.toDouble() }
        } else {
            null
        }
        val rider = vehicle.getNthEntity(seat) ?: mc.player
        if (seatLocalY != null && rider != null) {
            val eyeLocalY = seatLocalY + rider.eyeHeight.toDouble() + VehicleConfig.getPassengerYOffset(rider.type)
            if (eyeLocalY.isFinite() && eyeLocalY > 0.25) {
                return eyeLocalY
            }
        }
        return fallback
    }

    private fun freeLook(vehicle: VehicleEntity, base: Quaternionf): Quaternionf {
        val yaw = ClientMouseHandler.freeCameraYaw.toFloat() * Mth.DEG_TO_RAD
        val pitch = ClientMouseHandler.freeCameraPitch.toFloat() * Mth.DEG_TO_RAD
        return when (vehicle.computed().engineType) {
            EngineType.AIRCRAFT, EngineType.HELICOPTER, EngineType.TOM6 ->
                Quaternionf(base).rotateY(yaw).rotateX(pitch)
            else -> Quaternionf().rotationY(yaw).mul(base).rotateX(pitch)
        }
    }

    @JvmStatic
    fun resolve(vehicle: VehicleEntity, seatIndex: Int, partialTicks: Float, zoom: Boolean): RigidView? {
        val cameraPos = VehicleCameraUtils.getBoneCameraPos(vehicle, seatIndex) ?: return null
        val instance = VehicleCameraUtils.getMainModelInstance(vehicle) ?: return null
        val renderer = mc.entityRenderDispatcher.getRenderer(vehicle) as? GeoVehicleRenderer<*> ?: return null
        val entityYaw = Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot)

        renderer.poseModelForCamera(vehicle, instance, partialTicks, entityYaw)

        val boneNames = VehicleCameraUtils.getBoneNames(cameraPos, zoom)
        if (boneNames.isEmpty()) return null
        val anchor = VehicleCameraUtils.resolveBoneAnchor(instance, boneNames) ?: return null
        val modelToWorld = buildCameraHullTransform(vehicle, renderer, partialTicks, entityYaw, thirdPerson = false)
        val modelToWorldRotation = Quaternionf().setFromUnnormalized(Matrix3f(modelToWorld))
        val boneModelPosition = anchor.transform.transformPosition(Vector3f(anchor.pivot))
        val offset = modelToWorld.transformPosition(boneModelPosition)
        val worldOrigin = VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks)
        val position = Vec3(
            worldOrigin.x + offset.x,
            worldOrigin.y + offset.y,
            worldOrigin.z + offset.z
        )

        val directionName = VehicleCameraUtils.getDirectionSource(cameraPos, zoom).orEmpty()
        val boneWorldRotation = Quaternionf(modelToWorldRotation)
            .mul(Quaternionf().setFromUnnormalized(Matrix3f(anchor.transform)))

        val orientation = if (directionName.isEmpty() || directionName == CameraPos.DIRECTION_BONE) {
            Quaternionf(boneWorldRotation).mul(CAMERA_TO_MODEL)
        } else {
            val directionBone = VehicleCameraUtils.resolveBoneRotation(instance, directionName)
            var directionWorld: Quaternionf? = null
            val forward = if (directionBone != null) {
                directionWorld = Quaternionf(modelToWorldRotation)
                    .mul(Quaternionf().setFromUnnormalized(Matrix3f(directionBone)))
                val f = directionWorld!!.transform(Vector3f(0f, 0f, -1f))
                Vec3(f.x.toDouble(), f.y.toDouble(), f.z.toDouble())
            } else {
                vehicle.getVectorFromString(directionName, partialTicks, seatIndex)
            }
            var upHint = boneWorldRotation.transform(Vector3f(0f, 1f, 0f))
            val verticalDot = forward.x * upHint.x + forward.y * upHint.y + forward.z * upHint.z
            if (abs(verticalDot) > 0.9999 && directionWorld != null) {
                upHint = directionWorld.transform(Vector3f(0f, 1f, 0f))
            }
            lookRotation(forward, upHint)
        }

        // 主驾飞行员第一人称/瞄准也保留自由视角（基于骨骼基础朝向；第三人称由 resolveThirdPerson 处理）。
        // 仅配置了第三人称位置的座位启用，避免影响炮手/旧骨骼座位。
        var finalOrientation = orientation
        if (cameraPos.thirdPersonPosition.isNotBlank() &&
            VehicleCameraUtils.hasFirstPersonFreeCamera(vehicle, seatIndex) &&
            (ClientMouseHandler.freeCameraYaw != 0.0 || ClientMouseHandler.freeCameraPitch != 0.0)
        ) {
            finalOrientation = freeLook(vehicle, orientation)
        }

        return validatedRigidView(position, finalOrientation)
    }

    @JvmStatic
    fun markActive(orientation: Quaternionf) {
        activeThisFrame = true
        activeOrientation.set(orientation)
    }

    @JvmStatic
    fun clearFrame() {
        activeThisFrame = false
    }

    @JvmStatic
    fun applyViewCorrection(poseStack: PoseStack, camera: Camera) {
        if (!activeThisFrame) return

        val roll = Math.toRadians(cameraRoll.toDouble()).toFloat()
        val pitch = Math.toRadians(camera.xRot.toDouble()).toFloat()
        val yaw = Math.toRadians((camera.yRot + 180.0)).toFloat()

        val vanillaRotation = Quaternionf().rotationZ(roll).rotateX(pitch).rotateY(yaw)
        val desiredViewRotation = Quaternionf(CAMERA_TO_MODEL).mul(Quaternionf(activeOrientation).conjugate())
        val correction = Quaternionf(vanillaRotation).conjugate().mul(desiredViewRotation)

        poseStack.mulPose(correction)

        // 原版在应用相机旋转后就算好了逆视图旋转矩阵（光照用）；这里改写之后必须同步刷新
        RenderSystem.setInverseViewRotationMatrix(Matrix3f(poseStack.last().normal()).invert())
    }

    private fun lookRotation(forward: Vec3, upHint: Vector3f): Quaternionf {
        val f = Vector3f(forward.x.toFloat(), forward.y.toFloat(), forward.z.toFloat())
        if (f.lengthSquared() < 1e-8f) return Quaternionf()
        f.normalize()

        // left = upHint × forward；参考轴与前向平行时换一个参考轴
        TMP_LEFT.set(upHint).cross(f)
        if (TMP_LEFT.lengthSquared() < 1e-8f) {
            TMP_LEFT.set(0f, 1f, 0f).cross(f)
            if (TMP_LEFT.lengthSquared() < 1e-8f) {
                TMP_LEFT.set(1f, 0f, 0f).cross(f)
                if (TMP_LEFT.lengthSquared() < 1e-8f) return Quaternionf()
            }
        }
        TMP_LEFT.normalize()
        TMP_UP.set(f).cross(TMP_LEFT).normalize()

        val basis = Matrix3f().set(TMP_LEFT, TMP_UP, f)
        return Quaternionf().setFromNormalized(basis)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onComputeCameraAngles(event: ViewportEvent.ComputeCameraAngles) {
        cameraRoll = event.roll
    }
}
