package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.ClientVehicleSkeletonResources
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.model.ServerVehicleModelResources
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.tools.camelToSnake
import net.minecraft.util.Mth
import net.minecraft.world.entity.EntityType
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import java.lang.Math
import java.util.Collections

/** Per-entity gameplay skeleton. Neither a renderer nor a client-supplied muzzle transform is trusted. */
class VehicleBoneRuntime(private val vehicle: VehicleEntity) {
    private var generation = Long.MIN_VALUE
    private var skeleton: VehicleSkeleton? = null
    private val fireTimes = hashMapOf<String, VehicleSkeleton.FirePlay>()
    private val warned = hashSetOf<String>()

    private var allowedSyncedBonesCache: Set<String>? = null
    private var allowedSyncedBonesGeneration = Long.MIN_VALUE
    private var allowedSyncedBonesData: Any? = null
    private var poseMutationSerial = 0L
    private var lastPosedGeneration = Long.MIN_VALUE
    private var lastPosedTickCount = Int.MIN_VALUE
    private var lastPosedPartialTick = Float.NaN
    private var lastPosedSignature = Long.MIN_VALUE

    internal fun invalidatePoseCache() {
        poseMutationSerial++
        lastPosedTickCount = Int.MIN_VALUE
    }

    internal fun hasDynamicChassisMotion(): Boolean =
        fireTimes.isNotEmpty() || weights?.isNotEmpty() == true || vehicle.movingHullBones.isNotEmpty() ||
            vehicle.computed().physics.joints.isNotEmpty() || allowedSyncedBones().isNotEmpty()

    internal fun currentPoseSignature(partialTick: Float): Long {
        var h = 1125899906842597L
        h = h * 31L + poseMutationSerial
        if (vehicle.computed().physics.joints.isNotEmpty()) {
            val state = VehiclePhysics.renderState(vehicle, partialTick)
            h = h * 31L + state.chassis.hashCode()
            h = h * 31L + state.wheels.hashCode()
        }
        h = h * 31L + java.lang.Float.floatToRawIntBits(vehicle.synchedGearRot).toLong()
        h = h * 31L + if (vehicle.gearUp) 1L else 0L
        val syncedTick = if (vehicle.level().isClientSide) vehicle.clientSyncedBoneTick else vehicle.serverSyncedBoneTick
        h = h * 31L + syncedTick.toLong()
        if (hasDynamicChassisMotion()) {
            h = h * 31L + vehicle.tickCount.toLong()
            h = h * 31L + java.lang.Float.floatToRawIntBits(partialTick).toLong()
        }
        for (turret in vehicle.turrets) {
            val physicalMount = VehiclePhysics.articulationState(vehicle, turret.def.id, partialTick)
            val yawBits = if (physicalMount != null) {
                java.lang.Float.floatToRawIntBits(physicalMount.turretYawRad)
            } else {
                java.lang.Float.floatToRawIntBits(Mth.lerp(partialTick, turret.yawO, turret.yaw))
            }
            val pitchBits = if (physicalMount != null) {
                java.lang.Float.floatToRawIntBits(physicalMount.barrelPitchRad)
            } else {
                java.lang.Float.floatToRawIntBits(Mth.lerp(partialTick, turret.pitchO, turret.pitch))
            }
            val recoilBits = if (physicalMount != null) java.lang.Float.floatToRawIntBits(physicalMount.barrelRecoilM) else 0
            h = h * 31L + yawBits.toLong()
            h = h * 31L + pitchBits.toLong()
            h = h * 31L + recoilBits.toLong()
        }
        return h
    }

    private fun ensureLoaded(): VehicleSkeleton? {
        val current = if (vehicle.level().isClientSide) ClientVehicleSkeletonResources.generation
            else ServerVehicleModelResources.generation
        if (current == generation) return skeleton
        generation = current
        fireTimes.clear()
        warned.clear()
        skeleton = null
        try {
            val loaded = if (vehicle.level().isClientSide) {
                ClientVehicleSkeletonResources.get(VehicleResource.getDefault(vehicle))
            } else {
                ServerVehicleModelResources.get(EntityType.getKey(vehicle.type))
            } ?: return null
            skeleton = try {
                VehicleSkeleton(loaded.geometry, loaded.animation)
            } catch (e: IllegalArgumentException) {
                if (loaded.animation == null) throw e
                // Unsupported animation must not disable perfectly usable static/turret markers.
                Mod.LOGGER.warn("Gameplay animation unsupported for {}; using bind pose and turrets", vehicle.type.descriptionId, e)
                VehicleSkeleton(loaded.geometry, null)
            }
        } catch (e: Exception) {
            Mod.LOGGER.error("Failed to build gameplay skeleton for {}", vehicle.type.descriptionId, e)
        }
        return skeleton
    }

    /** Evaluate even without a renderer/player nearby; game time, not wall time, drives the pose. */
    fun tick() { pose(1f) }

    private fun pose(partialTick: Float): VehicleSkeleton? {
        val model = ensureLoaded() ?: return null
        val shipYaw = vehicle.vehicle?.let {
            MovingPlatformCompat.platformYaw(it)
        } ?: 0f
        val sig = currentPoseSignature(partialTick) * 31L + java.lang.Float.floatToRawIntBits(shipYaw).toLong()
        val dynamicTimeDependent = hasDynamicChassisMotion()
        if (lastPosedGeneration == generation &&
            lastPosedSignature == sig &&
            (!dynamicTimeDependent || (lastPosedTickCount == vehicle.tickCount && lastPosedPartialTick == partialTick))
        ) {
            return model
        }
        try {
            model.pose(age(partialTick), fireTimes)
            if (vehicle.computed().physics.joints.isNotEmpty()) {
                val state = VehiclePhysics.renderState(vehicle, partialTick)
                for (body in vehicle.computed().physics.bodies) {
                    val q = state.chassis[body.id] ?: continue
                    model.setChassisRotation(body.bone, q.modelRotation())
                }
                for (wheel in state.wheels) {
                    val side = if (wheel.side == com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide.LEFT) "L" else "R"
                    val name = "wheel" + side + wheel.index
                    model.poseWheel(name + "Turn", wheel.steeringAngle, wheel.suspensionTravel)
                    model.poseWheel(name, 0f, wheel.suspensionTravel)
                }
            }
            for (turret in vehicle.turrets) {
                val physicalMount = com.atsuishio.superbwarfare.physics.VehiclePhysics.articulationState(vehicle, turret.def.id, partialTick)
                val yawDeg = if (physicalMount != null) {
                    Math.toDegrees(physicalMount.turretYawRad.toDouble()).toFloat()
                } else {
                    Mth.lerp(partialTick, turret.yawO, turret.yaw)
                }
                val pitchDeg = if (physicalMount != null) {
                    Math.toDegrees(physicalMount.barrelPitchRad.toDouble()).toFloat()
                } else {
                    Mth.lerp(partialTick, turret.pitchO, turret.pitch)
                }
                model.setLocalRotation(turret.def.yawBone, yaw = (yawDeg + shipYaw) * Mth.DEG_TO_RAD, relativeToBind = true)
                val renderedPitchRad = Mth.clamp(-pitchDeg, turret.renderMinPitch, turret.renderMaxPitch) * Mth.DEG_TO_RAD
                model.setLocalRotation(
                    turret.def.pitchBone,
                    pitch = renderedPitchRad,
                    relativeToBind = true,
                )
                if (physicalMount != null && physicalMount.recoilBone.isNotBlank() && physicalMount.barrelRecoilM != 0f) {
                    model.translateBoneByRecoil(
                        physicalMount.recoilBone,
                        renderedPitchRad,
                        physicalMount.barrelRecoilM.toDouble(),
                    )
                }
            }
            if (!vehicle.level().isClientSide && VehiclePhysics.supportsPhysics(vehicle)) {
                // Never let a client's rendered pose move a solid collider.
                poseServerBones(model, partialTick)
            } else {
                applySyncedBoneOverrides(model)
            }
            vehicle.poseMovingHull(model, partialTick)
            lastPosedGeneration = generation
            lastPosedTickCount = vehicle.tickCount
            lastPosedPartialTick = partialTick
            lastPosedSignature = sig
            return model
        } catch (e: Exception) {
            Mod.LOGGER.error("Gameplay skeleton evaluation failed for {}; disabling until resource reload", vehicle.type.descriptionId, e)
            skeleton = null
            return null
        }
    }

    private fun age(partialTick: Float) = (vehicle.tickCount.toFloat() + partialTick - 1f).coerceAtLeast(0f) / 20f

    private fun poseServerBones(model: VehicleSkeleton, partialTick: Float) {
        val allowed = allowedSyncedBones()
        if (allowed.isEmpty()) return
        val data = vehicle.computed()
        val gear = data.gearAnimations
        val up = gear.up?.takeIf { it.isNotBlank() }
        val down = gear.down?.takeIf { it.isNotBlank() }
        val closed = vehicle.synchedGearRot.coerceIn(0f, 1f)
        val raising = up != null && (vehicle.gearUp || down == null)
        model.poseSyncedBones(data.loopAnimation.trim(), age(partialTick), if (raising) up else down,
            if (raising) closed else 1f - closed, allowed)
        for ((name, weight) in weights.orEmpty()) model.blendPose(name, weight, allowed)
    }

    private var weights: MutableMap<String, Float>? = null
    private var weightSnapshot: Map<String, Float>? = null

    /** Read-only snapshot, shared until the next pose change. */
    val poseWeights: Map<String, Float>
        get() {
            val poses = weights ?: return emptyMap()
            return weightSnapshot ?: Collections.unmodifiableMap(poses.toMap()).also { weightSnapshot = it }
        }

    /** Advance once per entity tick, not once per render or OBB query. */
    fun fadePose(name: String, active: Boolean, ticks: Int) {
        val current = weights?.get(name) ?: 0f
        if (current == (if (active) 1f else 0f)) return
        val poses = weights ?: mutableMapOf<String, Float>().also { weights = it }
        val next = current + (if (active) 1f else -1f) / ticks.coerceAtLeast(1)
        if (next <= 0f) poses.remove(name) else poses[name] = next.coerceAtMost(1f)
        weightSnapshot = null
        invalidatePoseCache()
    }

    /**
     * `SyncedBones` 经安全过滤后允许同步的骨骼集合；模型代际或载具数据变化时重新计算。
     *
     * 客户端发送前、服务端接收校验以及两端骨架姿态应用都走这份集合。
     */
    fun allowedSyncedBones(): Set<String> {
        val data = vehicle.computed()
        if (data.syncedBones.isEmpty()) return emptySet()
        val currentGeneration = modelGeneration
        val cached = allowedSyncedBonesCache
        if (cached != null && currentGeneration == allowedSyncedBonesGeneration && data === allowedSyncedBonesData) {
            return cached
        }
        val allowed = VehicleBoneSync.computeAllowedBones(vehicle, ensureLoaded())
        allowedSyncedBonesCache = allowed
        allowedSyncedBonesGeneration = currentGeneration
        allowedSyncedBonesData = data
        return allowed
    }

    /** 把当前端收到的最新客户端骨骼姿态覆盖到 [model] 上；过期或为空时回退到动画姿态。 */
    private fun applySyncedBoneOverrides(model: VehicleSkeleton) {
        val clientSide = vehicle.level().isClientSide
        val snapshot: Map<String, SyncedBonePose> =
            if (clientSide) vehicle.clientSyncedBones else vehicle.serverSyncedBones
        if (snapshot.isEmpty()) return
        val syncedAt = if (clientSide) vehicle.clientSyncedBoneTick else vehicle.serverSyncedBoneTick
        val timeout = if (clientSide) VehicleBoneSync.CLIENT_TIMEOUT_TICKS else VehicleBoneSync.SERVER_TIMEOUT_TICKS
        if (vehicle.tickCount - syncedAt > timeout) return
        val allowed = allowedSyncedBones()
        if (allowed.isEmpty()) return
        for (entry in snapshot.entries) {
            if (entry.key in allowed) {
                model.setBoneLocalPose(entry.key, entry.value)
            }
        }
    }

    /**
     * 触发一次开火动画。
     *
     * @param animationName 武器数据里配置的开火动画名；为空时回退到按武器名推导
     */
    fun fire(weaponName: String, index: Int, animationName: String? = null) {
        ensureLoaded() ?: return
        val name = weaponName.camelToSnake()
        // 物理滑台接管 Main 的炮管位移时，不再叠加旧开火片段里的炮管后坐关键帧。
        val gunData = vehicle.gunDataMap.entries.firstOrNull { it.key.camelToSnake() == name }?.value
        if (gunData != null && VehiclePhysics.drivesRecoilSlide(gunData, vehicle)) return
        val key = if (index == 0) name else "$name#$index"
        fireTimes[key] = VehicleSkeleton.FirePlay(age(1f), animationName)
        invalidatePoseCache()
    }

    /** World-space anchor: origin at the bone pivot, local -Z as its default forward axis. */
    fun transform(name: String, partialTick: Float): Matrix4d? {
        if (name.isBlank()) return null
        val anchor = pose(partialTick)?.anchor(name)
        if (anchor == null || !anchor.isFinite) {
            if (warned.add(name)) Mod.LOGGER.warn("Vehicle {} has no gameplay bone {}; using position fallback", vehicle.type.descriptionId, name)
            return null
        }
        return modelToWorld(vehicle, partialTick).mul(anchor)
    }

    fun shotTransform(data: GunData, partialTick: Float): Matrix4d? {
        val config = data.get(GunProp.SHOOT_POS)
        val name = config.boneAt(data.fireIndex.get(), data.ammo.get()) ?: return null
        return transform(name, partialTick)
    }

    fun position(name: String, partialTick: Float): Vec3? {
        val p = transform(name, partialTick)?.transformPosition(Vector3d()) ?: return null
        return Vec3(p.x, p.y, p.z)
    }

    fun shotPosition(data: GunData, partialTick: Float): Vec3? {
        val config = data.get(GunProp.SHOOT_POS)
        val name = config.boneAt(data.fireIndex.get(), data.ammo.get()) ?: return null
        return position(name, partialTick)
    }

    fun shotDirection(data: GunData, partialTick: Float): Vec3? {
        // Explicit named/bone directions are resolved by the normal weapon direction path.
        if (data.get(GunProp.SHOOT_POS).directions.isNotEmpty()) return null
        val d = shotTransform(data, partialTick)?.transformDirection(Vector3d(0.0, 0.0, -1.0)) ?: return null
        if (!d.isFinite || d.lengthSquared() < 1e-12) return null
        return Vec3(d.x, d.y, d.z).normalize()
    }

    /** 当前逻辑端的模型资源代际。派生数据（如 OBB 几何）可据此判断是否需要重建缓存； */
    val modelGeneration: Long
        get() = if (vehicle.level().isClientSide) ClientVehicleSkeletonResources.generation
        else ServerVehicleModelResources.generation

    /** Sample only the occupied cube without rebuilding or mutating the collision boxes. */
    fun worldCubePose(name: String, index: Int, partialTick: Float): Matrix4d? {
        val cube = pose(partialTick)?.posedCubesReadOnly(name)?.getOrNull(index) ?: return null
        return Matrix4d(modelToWorld(vehicle, partialTick)).rotateY(Math.PI)
            .translate(cube.center).rotate(cube.rotation)
    }

    /** 世界空间的有向盒（已含车体世界变换），用于跟随骨骼姿态的 OBB。 */
    class WorldBox(val center: Vec3, val halfExtents: Vec3, val rotation: Quaterniond)

    /**
     * 指定骨骼每个 cube 在**当前姿态**下的世界空间有向盒：跟随父级动画、炮塔 yaw/pitch 与车体变换。
     *
     * 模型或骨骼不可用时返回空 Map（缺少的骨骼键不出现），调用方据此回退数据中的数值 OBB。
     */
    fun worldCubes(names: Collection<String>, partialTick: Float = 1f): Map<String, List<WorldBox>> {
        if (names.isEmpty()) return emptyMap()
        val model = pose(partialTick) ?: return emptyMap()
        // OBB/车体空间 = Ry(180) * 渲染模型空间，再由 modelToWorld 转到世界
        val worldFromObb = Matrix4d(modelToWorld(vehicle, partialTick))
            .rotateY(Math.PI)
        val worldRotation = Quaterniond().setFromUnnormalized(Matrix3d(worldFromObb)).normalize()
        val scratchCenter = Vector3d()
        val result = HashMap<String, List<WorldBox>>(names.size)
        for (name in names) {
            val cubes = model.posedCubesReadOnly(name) ?: continue
            val boxes = ArrayList<WorldBox>(cubes.size)
            for (i in cubes.indices) {
                val cube = cubes[i]
                worldFromObb.transformPosition(cube.center, scratchCenter)
                boxes.add(
                    WorldBox(
                        Vec3(scratchCenter.x, scratchCenter.y, scratchCenter.z),
                        Vec3(cube.halfExtents.x, cube.halfExtents.y, cube.halfExtents.z),
                        Quaterniond(worldRotation).mul(cube.rotation).normalize()
                    )
                )
            }
            result[name] = boxes
        }
        return result
    }

    /** 骨骼 [name] 是否位于 [ancestors] 任意骨骼（含自身）的子树中。 */
    fun isBoneUnder(name: String, ancestors: Collection<String>): Boolean =
        ensureLoaded()?.isDescendantOf(name, ancestors) ?: false

    /** 绑定姿态下 [name] 骨骼所有 cube 在 OBB/车体空间下的有向盒（供物理引擎静态构建碰撞体）。 */
    fun bindCubes(name: String): List<VehicleSkeleton.BindCube>? =
        ensureLoaded()?.bindCubes(name)

    /** Server tick only. Positions are already in the same root frame as bindCubes. */
    internal fun collisionCubes(name: String): List<VehicleSkeleton.BindCube>? =
        pose(1f)?.posedCubesReadOnly(name)

    /** Closest attachment ancestor, without evaluating animation or turret state. */
    fun closestBoneAncestor(name: String, ancestors: Collection<String>): String? =
        ensureLoaded()?.closestAncestor(name, ancestors)

    /** 绑定姿态下 [name] 骨骼的 pivot，转换为载具数据坐标（`(-x, y, -z)` 方块）。 */
    fun bindPivotData(name: String): Vec3? {
        val pivot = ensureLoaded()?.bindPivot(name) ?: return null
        if (!pivot.isFinite) return null
        return Vec3(-pivot.x, pivot.y, -pivot.z)
    }

    /** 绑定姿态下 [name] 骨骼的模型空间欧拉角（弧度，ZYX），供推导安装角使用。 */
    fun bindRotationData(name: String): Vector3d? {
        val rotation = ensureLoaded()?.bindRotation(name) ?: return null
        return if (rotation.isFinite) rotation else null
    }

    companion object {
        /** Same model axes/pivot/body rotation as the bone-camera renderer; no render classes involved. */
        @JvmStatic
        fun modelToWorld(vehicle: VehicleEntity, partialTick: Float): Matrix4d {
            val worldOrigin = com.atsuishio.superbwarfare.physics.VehiclePhysics.interpolatedWorldPosition(vehicle, partialTick)
            val transform = Matrix4d().translate(worldOrigin.x, worldOrigin.y, worldOrigin.z)
            val physQ = vehicle.getPhysicsQuaternion(partialTick)
            if (physQ != null || vehicle.usesQuaternionBody()) {
                val q = Quaternionf(physQ ?: vehicle.getBodyRotation(partialTick)).mul(Quaternionf().rotationY(Math.PI.toFloat()))
                transform.rotate(Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()))
            } else {
                transform.rotateY(Math.toRadians((-Mth.lerp(partialTick, vehicle.yRotO, vehicle.yRot) + 180f).toDouble()))
                transform.rotateX(Math.toRadians(-Mth.lerp(partialTick, vehicle.xRotO, vehicle.xRot).toDouble()))
                transform.rotateZ(Math.toRadians(-Mth.lerp(partialTick, vehicle.prevRoll, vehicle.roll).toDouble()))
            }
            return transform
        }
    }
}
