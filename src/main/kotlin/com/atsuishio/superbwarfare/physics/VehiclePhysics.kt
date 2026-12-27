package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.TurretWreckEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.physics.tracked.TrackedDriveCommand
import com.atsuishio.superbwarfare.tools.sendPacketToTrackingThis
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * 已迁移至 Spark Core 2.0.0 的载具物理运行时持有者。
 *
 * **当前范围：** 内置载具中仅 `superbwarfare:mk_42` 拥有服务端权威的原生装配：
 * 车体、偏航炮塔、耳轴、后坐炮管四个动态刚体，由偏航、俯仰、滑台三个原生
 * `New6Dof` 连接。耳轴只负责俯仰指向，炮管只相对耳轴沿其局部 Z 滑移。
 * 整车质量取载具 `Mass`，`TurnSpeed` 换算为伺服最大角速度；其余物理标定暂硬编码，
 * 待仓库所有者决定如何接入数据驱动。直接设置原生旋转伺服的力矩上限与目标角；
 * 每个物理步回读真实关节角、炮管相对耳轴的实测行程/速度及世界位移。主炮开火冲量
 * 只施加于真实炮口处的炮管刚体，由滑台、耳轴和炮塔串链自然传给车体；复进弹簧阻尼
 * 成对作用于耳轴与炮管。现有 `turret`/`barrel` 骨骼以虚拟耳轴表达俯仰后的滑移，
 * 不修改模型或动画资产。驾驶输入与自定义快照时间线不在当前范围内。
 *
 * 呈现层复用原版受跟踪实体的 20 Hz 通道：服务端 tick 将原生根位姿写回
 * [VehicleEntity]，根四元数通过既有 `BODY_Q*` 同步，主炮塔实测角写入既有炮塔状态；
 * 客户端在 `partialTick` 中对根位姿球面插值并线性插值关节角。客户端不存在任何 Bullet 对象。
 *
 * 其他所有载具类实体仍走明确的拒绝路径，不退回旧物理或原版驾驶移动。
 */
object VehiclePhysics {
    /** 原生白名单之外所有类型的稳定拒绝原因。 */
    const val UNAVAILABLE_REASON: String =
        "only built-in fixed turrets, admitted wheeled, tracked, ship and air vehicles have native Spark physics; this vehicle type is not migrated yet"

    /** 低于此无量纲后坐系数的主炮只播放原有动画，不推动物理炮管。 */
    private const val MIN_SLIDE_RECOIL_FACTOR = 0.3f

    private val reportedTypes = ConcurrentHashMap.newKeySet<String>()

    /** 仅服务端存在的会话。以实体身份为键；逻辑客户端永不写入。 */
    private val sessions = ConcurrentHashMap<Entity, VehicleBody>()

    /** 仅客户端使用的轮态与仪表遥测缓存（保留前后两帧供渲染器按 partialTick 插值）。 */
    private data class ClientRenderTrack(
        val prev: VehiclePhysicsRenderState,
        val curr: VehiclePhysicsRenderState,
    )

    private val clientRenderTracks = ConcurrentHashMap<Int, ClientRenderTrack>()
    private val clientVelocities = ConcurrentHashMap<Int, Vec3>()
    private val inboundSnapshots = ConcurrentLinkedQueue<VehiclePhysicsStateMessage>()
    private const val MAX_QUEUED_INBOUND_SNAPSHOTS = 128

    /**
     * 原生准入闸门：覆盖已迁移的内置固定炮台、轮式、履带、船舰与空中载具。
     */
    fun supportsPhysics(entity: Entity): Boolean {
        if (entity !is VehicleEntity) return false
        val id = VehicleData.getRegistryId(entity.type)
        return StaticTurretPhysicsPolicy.admits(id) ||
            WheeledPhysicsPolicy.admits(id) ||
            TrackedPhysicsPolicy.admits(id) ||
            ShipPhysicsPolicy.admits(id) ||
            AirPhysicsPolicy.admits(id)
    }

    /** 实体创建前由物品/部署闸门使用的按类型判定形式。 */
    fun supportsPhysicsType(type: EntityType<*>): Boolean {
        val id = VehicleData.getRegistryId(type)
        return StaticTurretPhysicsPolicy.admits(id) ||
            WheeledPhysicsPolicy.admits(id) ||
            TrackedPhysicsPolicy.admits(id) ||
            ShipPhysicsPolicy.admits(id) ||
            AirPhysicsPolicy.admits(id)
    }

    private fun turretProfileOf(entity: VehicleEntity): StaticTurretPhysicsProfile? {
        val id = VehicleData.getRegistryId(entity.type) ?: return null
        if (!StaticTurretPhysicsPolicy.admits(id)) return null
        val data = entity.computed()
        if (data.engineType != EngineType.FIXED && id != StaticTurretPhysicsPolicy.TYPE63_ID) return null
        return StaticTurretPhysicsPolicy.profileFor(id, data.mass)
    }

    private fun wheeledProfileOf(entity: VehicleEntity): WheeledPhysicsProfile? {
        val id = VehicleData.getRegistryId(entity.type) ?: return null
        if (!WheeledPhysicsPolicy.admits(id)) return null
        val data = entity.computed()
        val isWheeled = data.engineType == EngineType.WHEEL ||
            data.engineType == EngineType.WHEELCHAIR ||
            data.physics.model == com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel.WHEEL_JOINT
        if (!isWheeled) return null
        return WheeledPhysicsPolicy.profileFor(id, data.mass)
    }

    private fun trackedProfileOf(entity: VehicleEntity): TrackedPhysicsProfile? {
        val id = VehicleData.getRegistryId(entity.type) ?: return null
        if (!TrackedPhysicsPolicy.admits(id)) return null
        val data = entity.computed()
        if (data.engineType != EngineType.TRACK) return null
        return TrackedPhysicsPolicy.profileFor(id, data.mass)
    }

    private fun shipProfileOf(entity: VehicleEntity): ShipPhysicsProfile? {
        val id = VehicleData.getRegistryId(entity.type) ?: return null
        if (!ShipPhysicsPolicy.admits(id)) return null
        val data = entity.computed()
        if (data.engineType != EngineType.SHIP) return null
        return ShipPhysicsPolicy.profileFor(id, data.mass)
    }

    private fun airProfileOf(entity: VehicleEntity): AirPhysicsProfile? {
        val id = VehicleData.getRegistryId(entity.type) ?: return null
        if (!AirPhysicsPolicy.admits(id)) return null
        val data = entity.computed()
        if (data.engineType != EngineType.AIRSHIP &&
            data.engineType != EngineType.DRONE &&
            data.engineType != EngineType.FPV_DRONE &&
            data.engineType != EngineType.HELICOPTER &&
            data.engineType != EngineType.AIRCRAFT &&
            data.engineType != EngineType.TOM6
        ) return null
        return AirPhysicsPolicy.profileFor(id, data.mass)
    }

    /**
     * tick 与渲染入口。对准入通过的客户端载具返回非原生哨兵，使实体继续 tick
     * 与渲染；对不支持的实体保持明确的拒绝并丢弃行为，不回退旧实现。
     */
    internal fun begin(entity: Entity): VehicleBody? {
        if (entity.isRemoved) return null
        if (entity !is VehicleEntity) {
            if (entity is TurretWreckEntity) reportUnavailable(entity)
            return null
        }
        val turretProfile = turretProfileOf(entity)
        val wheeledProfile = if (turretProfile == null) wheeledProfileOf(entity) else null
        val trackedProfile = if (turretProfile == null && wheeledProfile == null) trackedProfileOf(entity) else null
        val shipProfile = if (turretProfile == null && wheeledProfile == null && trackedProfile == null) {
            shipProfileOf(entity)
        } else null
        val airProfile = if (turretProfile == null && wheeledProfile == null && trackedProfile == null && shipProfile == null) {
            airProfileOf(entity)
        } else null
        if (turretProfile == null && wheeledProfile == null && trackedProfile == null && shipProfile == null && airProfile == null) {
            reportUnavailable(entity)
            return null
        }
        if (entity.level().isClientSide) return VehicleBody.CLIENT_VIEW
        val level = entity.level() as? ServerLevel ?: return null

        val existing = sessions[entity]
        if (existing != null) {
            if (existing.closed) {
                sessions.remove(entity, existing)
                return null
            }
            existing.poll(level)
            if (existing.failed) {
                sessions.remove(entity, existing)
                val vehicleId = turretProfile?.vehicleId
                    ?: wheeledProfile?.vehicleId
                    ?: trackedProfile?.vehicleId
                    ?: shipProfile?.vehicleId
                    ?: airProfile?.vehicleId
                    ?: "unknown"
                reportAssemblyFailure(entity, vehicleId, existing.currentStatus)
                return null
            }
            return existing
        }

        val initialRotation = rootRotation(entity)
        val session: VehicleBody
        val vehicleId: String
        if (turretProfile != null) {
            vehicleId = turretProfile.vehicleId
            val mount = planMount(entity, turretProfile) ?: run {
                reportAssemblyFailure(
                    entity,
                    vehicleId,
                    "hull, yaw turret, trunnion or recoil barrel boxes/pivots are missing or invalid",
                )
                return null
            }
            session = VehicleBody.createTurret(
                entity = entity,
                level = level,
                mountPlan = mount,
                profile = turretProfile,
                position = entity.position(),
                rotation = initialRotation,
            )
        } else if (wheeledProfile != null) {
            vehicleId = wheeledProfile.vehicleId
            val builtWheeled = planWheeledAssembly(entity, wheeledProfile) ?: run {
                reportAssemblyFailure(
                    entity,
                    vehicleId,
                    "hull boxes, wheeled stations or mounted turret geometry are missing or invalid",
                )
                return null
            }
            val turretTuning = VehicleBody.wheeledHullTuning(builtWheeled.wheeled.hullFriction)
            val modulesById = LinkedHashMap<String, TurretMountModule>(builtWheeled.turretMounts.size)
            val turretModules = builtWheeled.turretMounts.map { planned ->
                val parentModule = planned.parentTurretId?.let { modulesById[it] }
                TurretMountModule(
                    plan = planned.mountPlan,
                    tuning = turretTuning,
                    turretId = planned.turretId,
                    parentModule = parentModule,
                ).also { modulesById[planned.turretId] = it }
            }
            session = VehicleBody.createWheeled(
                entity = entity,
                level = level,
                wheeledPlan = builtWheeled.wheeled,
                profile = wheeledProfile,
                position = entity.position(),
                rotation = initialRotation,
                turretModules = turretModules,
                amphibiousPlan = builtWheeled.amphibious,
            )
        } else if (trackedProfile != null) {
            vehicleId = trackedProfile.vehicleId
            val builtTracked = planTrackedAssembly(entity, trackedProfile) ?: run {
                reportAssemblyFailure(
                    entity,
                    vehicleId,
                    "hull boxes, tracked wheel bones or mounted turret geometry are missing or invalid",
                )
                return null
            }
            val turretTuning = VehicleBody.wheeledHullTuning(builtTracked.tracked.hullFriction)
            val modulesById = LinkedHashMap<String, TurretMountModule>(builtTracked.turretMounts.size)
            val turretModules = builtTracked.turretMounts.map { planned ->
                val parentModule = planned.parentTurretId?.let { modulesById[it] }
                TurretMountModule(
                    plan = planned.mountPlan,
                    tuning = turretTuning,
                    turretId = planned.turretId,
                    parentModule = parentModule,
                ).also { modulesById[planned.turretId] = it }
            }
            session = VehicleBody.createTracked(
                entity = entity,
                level = level,
                trackedPlan = builtTracked.tracked,
                profile = trackedProfile,
                position = entity.position(),
                rotation = initialRotation,
                turretModules = turretModules,
                amphibiousPlan = builtTracked.amphibious,
            )
        } else if (shipProfile != null) {
            vehicleId = shipProfile.vehicleId
            val builtShip = planShipAssembly(entity, shipProfile) ?: run {
                reportAssemblyFailure(
                    entity,
                    vehicleId,
                    "ship hull boxes, engine info or mounted turret geometry are missing or invalid",
                )
                return null
            }
            val turretTuning = VehicleBody.wheeledHullTuning(builtShip.ship.landFriction)
            val modulesById = LinkedHashMap<String, TurretMountModule>(builtShip.turretMounts.size)
            val turretModules = builtShip.turretMounts.map { planned ->
                val parentModule = planned.parentTurretId?.let { modulesById[it] }
                TurretMountModule(
                    plan = planned.mountPlan,
                    tuning = turretTuning,
                    turretId = planned.turretId,
                    parentModule = parentModule,
                ).also { modulesById[planned.turretId] = it }
            }
            session = VehicleBody.createShip(
                entity = entity,
                level = level,
                shipPlan = builtShip.ship,
                profile = shipProfile,
                position = entity.position(),
                rotation = initialRotation,
                turretModules = turretModules,
            )
        } else {
            val aProfile = airProfile!!
            vehicleId = aProfile.vehicleId
            val airPlan = planAirAssembly(entity, aProfile) ?: run {
                reportAssemblyFailure(
                    entity,
                    vehicleId,
                    "airframe hull boxes or air spec parameters are missing or invalid",
                )
                return null
            }
            session = VehicleBody.createAir(
                entity = entity,
                level = level,
                airPlan = airPlan,
                profile = aProfile,
                position = entity.position(),
                rotation = initialRotation,
            )
        }
        sessions[entity] = session
        session.poll(level)
        if (session.failed) {
            sessions.remove(entity, session)
            reportAssemblyFailure(entity, vehicleId, session.currentStatus)
            return null
        }
        return session
    }

    private data class PlannedTurretMount(
        val turretId: String,
        val parentTurretId: String?,
        val mountPlan: NativeTurretMountPlan,
    )

    private data class PlannedWheeledAssembly(
        val wheeled: NativeWheeledPlan,
        val turretMounts: List<PlannedTurretMount>,
        val amphibious: NativeAmphibiousPlan? = null,
    )

    private data class PlannedTrackedAssembly(
        val tracked: NativeTrackedPlan,
        val turretMounts: List<PlannedTurretMount>,
        val amphibious: NativeAmphibiousPlan? = null,
    )

    private data class PlannedShipAssembly(
        val ship: NativeShipPlan,
        val turretMounts: List<PlannedTurretMount>,
    )

    /** 为空中载具解析机身复合盒体（跳过动态同步触手/附属骨骼）与 6-DOF 气动/浮空规格。 */
    private fun planAirAssembly(entity: VehicleEntity, profile: AirPhysicsProfile): NativeAirPlan? {
        val data = entity.computed()
        val syncedBones = data.syncedBones.map { it.trim() }.filter { it.isNotEmpty() }
        val hullBoxes = ArrayList<NativeHullBox>()
        for (info in data.obb) {
            if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE) continue
            val bone = info.bone?.takeIf { it.isNotBlank() } ?: continue
            if (syncedBones.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, syncedBones)) continue
            val cubes = bindBoxes(entity, bone) ?: continue
            hullBoxes.addAll(cubes)
        }
        if (hullBoxes.isEmpty()) {
            val hw = (entity.bbWidth.toDouble() * 0.5).coerceIn(0.35, 32.0)
            val hh = (entity.bbHeight.toDouble() * 0.5).coerceIn(0.35, 32.0)
            hullBoxes += NativeHullBox(
                center = org.joml.Vector3d(0.0, hh, 0.0),
                halfExtents = org.joml.Vector3d(hw, hh, hw),
                rotation = org.joml.Quaterniond(),
            )
        }
        return NativeAirPlan.build(
            profile = profile,
            data = data,
            hullBoxes = hullBoxes,
            fallbackHalfWidth = (entity.bbWidth.toDouble() * 0.5).coerceAtLeast(0.5),
            fallbackHeight = entity.bbHeight.toDouble().coerceAtLeast(0.8),
            bonePosition = { bone -> runCatching { entity.boneRuntime.bindPivotData(bone) }.getOrNull() },
        )
    }

    /** 为船舰解析船体复合盒体、5 点龙骨浮力布局及可选船载炮塔装配计划。 */
    private fun planShipAssembly(entity: VehicleEntity, profile: ShipPhysicsProfile): PlannedShipAssembly? {
        val data = entity.computed()
        val orderedTurrets = orderTurretsForAssembly(entity.turrets)
        val mainTurret = entity.mainTurretRuntime()

        data class ShipTurretPrep(
            val runtime: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime,
            val parentTurretId: String?,
            val yawPivot: org.joml.Vector3d,
            val pitchPivot: org.joml.Vector3d,
        )

        val turretPreps = ArrayList<ShipTurretPrep>(orderedTurrets.size)
        for ((turret, parentId) in orderedTurrets) {
            val tp = turret.pivot
            val bo = turret.barrelPos ?: return null
            if (!tp.finite() || !bo.finite()) return null
            turretPreps += ShipTurretPrep(
                runtime = turret,
                parentTurretId = parentId,
                yawPivot = org.joml.Vector3d(tp.x, tp.y, tp.z),
                pitchPivot = org.joml.Vector3d(tp.x + bo.x, tp.y + bo.y, tp.z + bo.z),
            )
        }

        val hullBoxes = ArrayList<NativeHullBox>()
        val turretBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        val barrelBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        for (prep in turretPreps) {
            turretBoxMap[prep.runtime.def.id] = ArrayList()
            barrelBoxMap[prep.runtime.def.id] = ArrayList()
        }

        val syncedBones = data.syncedBones.map { it.trim() }.filter { it.isNotEmpty() }
        val matchOrder = turretPreps.asReversed()
        for (info in data.obb) {
            if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE) continue
            val bone = info.bone?.takeIf { it.isNotBlank() } ?: continue
            if (syncedBones.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, syncedBones)) continue
            val cubes = bindBoxes(entity, bone) ?: continue
            var assigned = false
            for (prep in matchOrder) {
                val pitchBone = prep.runtime.def.pitchBone.takeIf { it.isNotBlank() }
                if (pitchBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(pitchBone))) {
                    barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                    assigned = true
                    break
                }
            }
            if (!assigned) {
                for (prep in matchOrder) {
                    val yawBone = prep.runtime.def.yawBone.takeIf { it.isNotBlank() }
                    if (yawBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(yawBone))) {
                        if (bone.contains("barrel", ignoreCase = true)) {
                            barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                        } else {
                            turretBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                        }
                        assigned = true
                        break
                    }
                }
            }
            if (!assigned) {
                if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.TURRET) {
                    val explicitId = info.turretId?.takeIf { it in turretBoxMap } ?: mainTurret?.def?.id
                    if (explicitId != null && explicitId in turretBoxMap) {
                        if (bone.contains("barrel", ignoreCase = true)) {
                            barrelBoxMap[explicitId]!!.addAll(cubes)
                        } else {
                            turretBoxMap[explicitId]!!.addAll(cubes)
                        }
                    } else {
                        hullBoxes.addAll(cubes)
                    }
                } else {
                    hullBoxes.addAll(cubes)
                }
            }
        }
        if (hullBoxes.isEmpty()) return null

        val turretPlans = LinkedHashMap<String, Pair<NativeHullPlan, NativeHullPlan>>(turretPreps.size)
        var totalMountedMassKg = 0f
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val tMass = profile.massKg * ShipPhysicsPolicy.MOUNTED_TURRET_MASS_FRACTION
            val bMass = profile.massKg * ShipPhysicsPolicy.MOUNTED_BARREL_MASS_FRACTION
            val tBoxes = turretBoxMap[id]!!.ifEmpty {
                listOf(
                    NativeHullBox(
                        center = org.joml.Vector3d(prep.yawPivot),
                        halfExtents = org.joml.Vector3d(0.20, 0.12, 0.20),
                        rotation = org.joml.Quaterniond(),
                    ),
                )
            }
            val bBoxes = barrelBoxMap[id]!!.ifEmpty {
                listOf(
                    NativeHullBox(
                        center = org.joml.Vector3d(prep.pitchPivot),
                        halfExtents = org.joml.Vector3d(0.12, 0.12, 0.25),
                        rotation = org.joml.Quaterniond(),
                    ),
                )
            }
            val tPlan = NativeHullPlan.fromBindBoxes(tBoxes, tMass) ?: return null
            val bPlan = NativeHullPlan.fromBindBoxes(bBoxes, bMass) ?: return null
            turretPlans[id] = tPlan to bPlan
            totalMountedMassKg += tMass + bMass
        }

        val comOff = data.physics.centerOfMassOffset
        val shipPlan = NativeShipPlan.build(
            hullBoxes = hullBoxes,
            centerOfMassOffset = org.joml.Vector3d(comOff.x, comOff.y, comOff.z),
            totalMassKg = profile.massKg,
            mountedMassKg = totalMountedMassKg,
            engineInfoJson = data.engineInfo,
            gravityMps2 = data.physics.gravity.takeIf { it.isFinite() && it > 0.0 }
                ?: ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
            waterFriction = profile.waterFriction,
            landFriction = profile.landFriction,
        ) ?: return null

        val builtMounts = ArrayList<PlannedTurretMount>(turretPreps.size)
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val (tPlan, bPlan) = turretPlans[id] ?: return null
            val parentHullPlan = prep.parentTurretId?.let { turretPlans[it]?.first } ?: shipPlan.hull
            val (yawTorqueNm, pitchTorqueNm) = ShipPhysicsPolicy.resolveMountedTurretServoTorquesNm(
                totalMassKg = profile.massKg,
                turretMassKg = tPlan.massKg,
                barrelMassKg = bPlan.massKg,
            )
            val yawRange = if (com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                    .isContinuousYaw(prep.runtime.minYaw, prep.runtime.maxYaw)
            ) null else prep.runtime.minYaw to prep.runtime.maxYaw
            val pitchRange = prep.runtime.minPitch to prep.runtime.maxPitch
            val mountPlan = NativeTurretMountPlan.fromResolvedParts(
                hull = parentHullPlan,
                turret = tPlan,
                barrel = bPlan,
                yawPivot = prep.yawPivot,
                pitchPivot = prep.pitchPivot,
                yawRangeDeg = yawRange,
                pitchRangeDeg = pitchRange,
                initialYawDeg = prep.runtime.initialYaw,
                initialPitchDeg = prep.runtime.initialPitch,
                yawTurnDegPerTick = prep.runtime.yawSpeed,
                pitchTurnDegPerTick = prep.runtime.pitchSpeed,
                yawMaxTorqueNm = yawTorqueNm,
                pitchMaxTorqueNm = pitchTorqueNm,
                unmannedLock = prep.runtime.def.unmannedLock,
            ) ?: return null
            builtMounts += PlannedTurretMount(id, prep.parentTurretId, mountPlan)
        }
        return PlannedShipAssembly(shipPlan, builtMounts)
    }

    /**
     * 为履带载具解析车体复合盒体、左右履带轮组、履带可视化标定及车载主/副炮塔装配计划；
     * 射孔枪口（`move_port*`）保留轻量运动学路径，不分配独立刚体。
     */
    private fun planTrackedAssembly(entity: VehicleEntity, profile: TrackedPhysicsProfile): PlannedTrackedAssembly? {
        val data = entity.computed()
        val trackedDef = data.physics.tracked ?: return null
        val physicalTurrets = entity.turrets.filter { !it.def.id.startsWith("move_port", ignoreCase = true) }
        val orderedTurrets = orderTurretsForAssembly(physicalTurrets)
        val mainTurret = entity.mainTurretRuntime()

        data class TrackedTurretPrep(
            val runtime: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime,
            val parentTurretId: String?,
            val yawPivot: org.joml.Vector3d,
            val pitchPivot: org.joml.Vector3d,
            val isPrimary: Boolean,
        )

        val turretPreps = ArrayList<TrackedTurretPrep>(orderedTurrets.size)
        for ((turret, parentId) in orderedTurrets) {
            val tp = turret.pivot
            val bo = turret.barrelPos ?: return null
            if (!tp.finite() || !bo.finite()) return null
            turretPreps += TrackedTurretPrep(
                runtime = turret,
                parentTurretId = parentId,
                yawPivot = org.joml.Vector3d(tp.x, tp.y, tp.z),
                pitchPivot = org.joml.Vector3d(tp.x + bo.x, tp.y + bo.y, tp.z + bo.z),
                isPrimary = turret === mainTurret,
            )
        }

        val hullBoxes = ArrayList<NativeHullBox>()
        val turretBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        val barrelBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        for (prep in turretPreps) {
            turretBoxMap[prep.runtime.def.id] = ArrayList()
            barrelBoxMap[prep.runtime.def.id] = ArrayList()
        }

        val syncedBones = data.syncedBones.map { it.trim() }.filter { it.isNotEmpty() }
        val matchOrder = turretPreps.asReversed()
        for (info in data.obb) {
            if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_LEFT ||
                info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_RIGHT ||
                info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE
            ) continue
            val bone = info.bone
            if (bone != null) {
                if (syncedBones.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, syncedBones)) continue
                val cubes = bindBoxes(entity, bone) ?: continue
                var assigned = false
                for (prep in matchOrder) {
                    val pitchBone = prep.runtime.def.pitchBone.takeIf { it.isNotBlank() }
                    if (pitchBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(pitchBone))) {
                        barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                        assigned = true
                        break
                    }
                }
                if (!assigned) {
                    for (prep in matchOrder) {
                        val yawBone = prep.runtime.def.yawBone.takeIf { it.isNotBlank() }
                        if (yawBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(yawBone))) {
                            if (bone.contains("barrel", ignoreCase = true)) {
                                barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                            } else {
                                turretBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                            }
                            assigned = true
                            break
                        }
                    }
                }
                if (!assigned) {
                    if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.TURRET) {
                        val explicitId = info.turretId?.takeIf { it in turretBoxMap } ?: mainTurret?.def?.id
                        if (explicitId != null && explicitId in turretBoxMap) {
                            if (bone.contains("barrel", ignoreCase = true)) {
                                barrelBoxMap[explicitId]!!.addAll(cubes)
                            } else {
                                turretBoxMap[explicitId]!!.addAll(cubes)
                            }
                        } else {
                            hullBoxes.addAll(cubes)
                        }
                    } else {
                        hullBoxes.addAll(cubes)
                    }
                }
                continue
            }
            val half = info.size
            val pos = info.position
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                !pos.x.isFinite() || !pos.y.isFinite() || !pos.z.isFinite() ||
                half.x <= 1.0e-3 || half.y <= 1.0e-3 || half.z <= 1.0e-3
            ) continue
            val rot = org.joml.Quaterniond()
                .rotateY(Math.toRadians(info.customRotate.y.toDouble()))
                .rotateX(Math.toRadians(info.customRotate.x.toDouble()))
                .rotateZ(Math.toRadians(info.customRotate.z.toDouble()))
                .normalize()
            val tr = info.transform?.trim()
            val primaryPrep = turretPreps.firstOrNull { it.isPrimary }
            when {
                primaryPrep != null && tr != null && tr.startsWith("Barrel", ignoreCase = true) -> {
                    barrelBoxMap[primaryPrep.runtime.def.id]!! += NativeHullBox(
                        center = org.joml.Vector3d(primaryPrep.pitchPivot.x + pos.x, primaryPrep.pitchPivot.y + pos.y, primaryPrep.pitchPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                primaryPrep != null && tr != null && tr.startsWith("Turret", ignoreCase = true) -> {
                    turretBoxMap[primaryPrep.runtime.def.id]!! += NativeHullBox(
                        center = org.joml.Vector3d(primaryPrep.yawPivot.x + pos.x, primaryPrep.yawPivot.y + pos.y, primaryPrep.yawPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                else -> {
                    hullBoxes += NativeHullBox(
                        center = org.joml.Vector3d(pos.x, pos.y, pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
            }
        }
        if (hullBoxes.isEmpty()) return null

        val turretPlansById = LinkedHashMap<String, Pair<NativeHullPlan, NativeHullPlan>>(turretPreps.size)
        var reservedExtraMassKg = 0f
        val additionalMassPoints = ArrayList<Pair<org.joml.Vector3d, Float>>(turretPreps.size * 2)
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val tBoxes = turretBoxMap[id]!!
            val bBoxes = barrelBoxMap[id]!!
            if (tBoxes.isEmpty()) {
                val halfXZ = if (prep.isPrimary) (entity.bbWidth.toDouble() * 0.12).coerceIn(0.12, 0.40) else 0.16
                tBoxes += NativeHullBox(
                    center = org.joml.Vector3d(prep.yawPivot),
                    halfExtents = org.joml.Vector3d(halfXZ, 0.10, halfXZ),
                    rotation = org.joml.Quaterniond(),
                )
            }
            if (bBoxes.isEmpty()) {
                val half = if (prep.isPrimary) (entity.bbWidth.toDouble() * 0.10).coerceIn(0.08, 0.35) else 0.12
                bBoxes += NativeHullBox(
                    center = org.joml.Vector3d(prep.pitchPivot),
                    halfExtents = org.joml.Vector3d(half, half, (half * 2.0).coerceAtLeast(0.25)),
                    rotation = org.joml.Quaterniond(),
                )
            }
            val (tMass, bMass) = if (prep.isPrimary) {
                (profile.massKg * TrackedPhysicsPolicy.PRIMARY_TURRET_MASS_FRACTION) to
                    (profile.massKg * TrackedPhysicsPolicy.PRIMARY_BARREL_MASS_FRACTION)
            } else {
                TrackedPhysicsPolicy.resolveSecondaryTurretMassesKg(profile.massKg)
            }
            val tPlan = NativeHullPlan.fromBindBoxes(tBoxes, tMass) ?: return null
            val bPlan = NativeHullPlan.fromBindBoxes(bBoxes, bMass) ?: return null
            turretPlansById[id] = tPlan to bPlan
            reservedExtraMassKg += tMass + bMass
            additionalMassPoints += tPlan.massCenter to tPlan.massKg
            additionalMassPoints += bPlan.massCenter to bPlan.massKg
        }

        fun extractSideBones(
            sideDef: com.atsuishio.superbwarfare.physics.tracked.TrackSideDefinition,
            wheelSide: com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide,
        ): TrackedSideBoneInputs? {
            val authoredWheels = data.wheels.filter { it.side == wheelSide }.associateBy { it.index }
            val pivots = ArrayList<org.joml.Vector3d>(sideDef.wheels.size)
            for (idx in sideDef.wheels.indices) {
                val wDef = sideDef.wheels[idx]
                val bonePivot = runCatching { entity.boneRuntime.bindPivotData(wDef.bone) }.getOrNull()
                val p = when {
                    bonePivot != null && bonePivot.x.isFinite() && bonePivot.y.isFinite() && bonePivot.z.isFinite() ->
                        org.joml.Vector3d(bonePivot.x, bonePivot.y, bonePivot.z)
                    authoredWheels[idx] != null -> {
                        val pos = authoredWheels[idx]!!.resolvePosition {
                            runCatching { entity.boneRuntime.bindPivotData(it) }.getOrNull()
                        } ?: return null
                        org.joml.Vector3d(pos.x, pos.y, pos.z)
                    }
                    else -> return null
                }
                pivots += p
            }
            val tplBone = sideDef.linkTemplateBone.takeIf { it.isNotBlank() }
            val tplPivot = tplBone?.let { b ->
                runCatching { entity.boneRuntime.bindPivotData(b) }.getOrNull()
                    ?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
                    ?.let { org.joml.Vector3d(it.x, it.y, it.z) }
            }
            val tplSize = tplBone?.let { b ->
                runCatching { entity.boneRuntime.bindCubes(b) }.getOrNull()?.firstOrNull()
                    ?.halfExtents?.takeIf { it.isFinite }
                    ?.let { org.joml.Vector3d(it.x * 2.0, it.y * 2.0, it.z * 2.0) }
            }
            val supportTops = sideDef.returnSupportBones.flatMap { bone ->
                val cubes = runCatching { entity.boneRuntime.bindCubes(bone) }.getOrNull().orEmpty()
                if (cubes.isNotEmpty()) {
                    cubes.mapNotNull { cube ->
                        val topY = cube.center.y + cube.halfExtents.y
                        val centerZ = cube.center.z
                        if (topY.isFinite() && centerZ.isFinite()) topY to centerZ else null
                    }
                } else {
                    val p = runCatching { entity.boneRuntime.bindPivotData(bone) }.getOrNull()
                    if (p != null && p.y.isFinite() && p.z.isFinite()) listOf(p.y to p.z) else emptyList()
                }
            }
            val wheelBoneNames = sideDef.wheels.mapTo(HashSet(sideDef.wheels.size)) { it.bone }
            return TrackedSideBoneInputs(
                wheelPivots = pivots,
                templatePivot = tplPivot,
                templateSize = tplSize,
                returnSupportTopYZ = supportTops,
                // 仅隐藏独立的纯标记骨骼；若 WheelReferenceBones 直接复用可见轮骨（如 ZTZ-99A），不可整骨隐藏。
                hiddenBones = sideDef.wheelReferenceBones.filter { it !in wheelBoneNames },
            )
        }

        val leftBones = extractSideBones(trackedDef.left, com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide.LEFT)
            ?: return null
        val rightBones = extractSideBones(trackedDef.right, com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide.RIGHT)
            ?: return null

        val co = trackedDef.chassisOrigin
        val comOffset = data.physics.centerOfMassOffset
        val referenceRoot = if (co.x.isFinite() && co.y.isFinite() && co.z.isFinite() && co.lengthSqr() > 1e-6) {
            org.joml.Vector3d(co.x, co.y, co.z)
        } else {
            org.joml.Vector3d(
                comOffset.x,
                entity.bbHeight.toDouble() * 0.45 + comOffset.y,
                comOffset.z,
            )
        }
        val trackedPlan = NativeTrackedPlan.build(
            profile = profile,
            trackedDef = trackedDef,
            hullBoxes = hullBoxes,
            leftBones = leftBones,
            rightBones = rightBones,
            referenceRoot = referenceRoot,
            settings = data.physics,
            reservedExtraMassKg = reservedExtraMassKg,
            additionalMassPoints = additionalMassPoints,
        ) ?: return null

        val builtMounts = ArrayList<PlannedTurretMount>(turretPreps.size)
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val (tPlan, bPlan) = turretPlansById[id]!!
            val yawRange = if (com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                    .isContinuousYaw(prep.runtime.minYaw, prep.runtime.maxYaw)
            ) null else prep.runtime.minYaw to prep.runtime.maxYaw
            val pitchRange = prep.runtime.minPitch to prep.runtime.maxPitch
            val tReach = tPlan.boxes.maxOfOrNull { it.center.distance(prep.yawPivot) + it.halfExtents.length() } ?: 1.2
            val bReach = bPlan.boxes.maxOfOrNull { it.center.distance(prep.pitchPivot) + it.halfExtents.length() } ?: 1.5
            val (yawTorqueNm, pitchTorqueNm) = TrackedPhysicsPolicy.resolveMountedTurretServoTorquesNm(
                turretMassKg = tPlan.massKg,
                barrelMassKg = bPlan.massKg,
                turretReachM = tReach,
                barrelReachM = bReach,
            )
            val parentHullPlan = prep.parentTurretId?.let { turretPlansById[it]?.first } ?: trackedPlan.hull
            val mountPlan = NativeTurretMountPlan.fromResolvedParts(
                hull = parentHullPlan,
                turret = tPlan,
                barrel = bPlan,
                yawPivot = prep.yawPivot,
                pitchPivot = prep.pitchPivot,
                yawRangeDeg = yawRange,
                pitchRangeDeg = pitchRange,
                initialYawDeg = prep.runtime.initialYaw,
                initialPitchDeg = prep.runtime.initialPitch,
                yawTurnDegPerTick = prep.runtime.yawSpeed,
                pitchTurnDegPerTick = prep.runtime.pitchSpeed,
                yawMaxTorqueNm = yawTorqueNm,
                pitchMaxTorqueNm = pitchTorqueNm,
                unmannedLock = prep.runtime.def.unmannedLock,
            ) ?: return null
            builtMounts += PlannedTurretMount(id, prep.parentTurretId, mountPlan)
        }
        val amphibiousPlan = NativeAmphibiousPlan.build(
            vehicleId = profile.vehicleId,
            engineInfoJson = data.engineInfo,
            hull = trackedPlan.hull,
            totalMassKg = profile.massKg,
            tracked = true,
            wheelBottomCentersRoot = trackedPlan.allWheels.map { it.hubLocal to it.contactRadiusM.toDouble() },
            gravityMps2 = data.physics.gravity.takeIf { it.isFinite() && it > 0.0 }
                ?: ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
        )
        return PlannedTrackedAssembly(trackedPlan, builtMounts, amphibiousPlan)
    }

    /**
     * 按父先子后拓扑顺序排列载具的全部炮塔；`parent` 为空、`"body"`、`"hull"` 或不对应炮塔 Id 时均视为直接挂在车体上。
     */
    internal fun orderTurretsForAssembly(
        turrets: List<com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime>,
    ): List<Pair<com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime, String?>> {
        if (turrets.isEmpty()) return emptyList()
        val byId = turrets.associateBy { it.def.id }
        fun resolvedParentId(t: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime): String? {
            val raw = t.def.parent.trim()
            if (raw.isEmpty() || raw.equals("body", ignoreCase = true) || raw.equals("hull", ignoreCase = true)) {
                return null
            }
            return if (raw != t.def.id && raw in byId) raw else null
        }
        val visited = HashSet<String>(turrets.size)
        val visiting = HashSet<String>(turrets.size)
        val ordered = ArrayList<Pair<com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime, String?>>(turrets.size)
        fun visit(t: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime) {
            val id = t.def.id
            if (id in visited) return
            val parentId = resolvedParentId(t)
            if (parentId != null && parentId !in visiting && parentId !in visited) {
                visiting += id
                byId[parentId]?.let(::visit)
                visiting -= id
            }
            if (visited.add(id)) {
                val safeParent = parentId?.takeIf { it in visited }
                ordered += t to safeParent
            }
        }
        for (t in turrets) visit(t)
        return ordered
    }

    /**
     * 为轮式载具解析车体复合盒体、车轮轮位、悬挂/变速箱规格及全部车载炮塔/武器站装配计划；
     * 车体、车轮与全部炮塔的总质量严格守恒于载具声明质量，静载分配计入所有炮塔水平质心偏移。
     */
    private fun planWheeledAssembly(entity: VehicleEntity, profile: WheeledPhysicsProfile): PlannedWheeledAssembly? {
        val data = entity.computed()
        val orderedTurrets = orderTurretsForAssembly(entity.turrets)
        val mainTurret = entity.mainTurretRuntime()

        data class TurretPivotPrep(
            val runtime: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime,
            val parentTurretId: String?,
            val yawPivot: org.joml.Vector3d,
            val pitchPivot: org.joml.Vector3d,
            val isPrimary: Boolean,
        )

        val turretPreps = ArrayList<TurretPivotPrep>(orderedTurrets.size)
        for ((turret, parentId) in orderedTurrets) {
            val tp = turret.pivot
            val bo = turret.barrelPos ?: return null
            if (!tp.finite() || !bo.finite()) return null
            turretPreps += TurretPivotPrep(
                runtime = turret,
                parentTurretId = parentId,
                yawPivot = org.joml.Vector3d(tp.x, tp.y, tp.z),
                pitchPivot = org.joml.Vector3d(tp.x + bo.x, tp.y + bo.y, tp.z + bo.z),
                isPrimary = turret === mainTurret,
            )
        }

        val hullBoxes = ArrayList<NativeHullBox>()
        val turretBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        val barrelBoxMap = LinkedHashMap<String, ArrayList<NativeHullBox>>(turretPreps.size)
        for (prep in turretPreps) {
            turretBoxMap[prep.runtime.def.id] = ArrayList()
            barrelBoxMap[prep.runtime.def.id] = ArrayList()
        }

        // 跳过同步动画伸缩件（如 FH-77BW 驻锄 `hoe`）的静态接地 OBB，避免行驶时绑定态接地盒体拖刮地面。
        val syncedBones = data.syncedBones.map { it.trim() }.filter { it.isNotEmpty() }
        // 子炮塔优先匹配，保证嵌套炮塔下的 OBB 不会误归父炮塔。
        val matchOrder = turretPreps.asReversed()

        for (info in data.obb) {
            if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_LEFT ||
                info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_RIGHT ||
                info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE
            ) continue
            val bone = info.bone
            if (bone != null) {
                if (syncedBones.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, syncedBones)) continue
                val cubes = bindBoxes(entity, bone) ?: continue
                var assigned = false
                // 优先按骨骼子树归属到对应炮塔的俯仰炮械或偏航炮塔。
                for (prep in matchOrder) {
                    val pitchBone = prep.runtime.def.pitchBone.takeIf { it.isNotBlank() }
                    if (pitchBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(pitchBone))) {
                        barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                        assigned = true
                        break
                    }
                }
                if (!assigned) {
                    for (prep in matchOrder) {
                        val yawBone = prep.runtime.def.yawBone.takeIf { it.isNotBlank() }
                        if (yawBone != null && entity.boneRuntime.isBoneUnder(bone, listOf(yawBone))) {
                            if (bone.contains("barrel", ignoreCase = true)) {
                                barrelBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                            } else {
                                turretBoxMap[prep.runtime.def.id]!!.addAll(cubes)
                            }
                            assigned = true
                            break
                        }
                    }
                }
                if (!assigned) {
                    val explicitTurretId = info.turretId?.trim()?.takeIf { it.isNotEmpty() }
                    val explicitMatch = explicitTurretId?.let { id -> turretPreps.firstOrNull { it.runtime.def.id == id } }
                        ?: if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.TURRET) turretPreps.firstOrNull { it.isPrimary } else null
                    if (explicitMatch != null) {
                        if (bone.contains("barrel", ignoreCase = true)) {
                            barrelBoxMap[explicitMatch.runtime.def.id]!!.addAll(cubes)
                        } else {
                            turretBoxMap[explicitMatch.runtime.def.id]!!.addAll(cubes)
                        }
                    } else {
                        hullBoxes.addAll(cubes)
                    }
                }
                continue
            }
            val half = info.size
            val pos = info.position
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                !pos.x.isFinite() || !pos.y.isFinite() || !pos.z.isFinite() ||
                half.x <= 1.0e-3 || half.y <= 1.0e-3 || half.z <= 1.0e-3
            ) continue
            val rot = org.joml.Quaterniond()
                .rotateY(Math.toRadians(info.customRotate.y.toDouble()))
                .rotateX(Math.toRadians(info.customRotate.x.toDouble()))
                .rotateZ(Math.toRadians(info.customRotate.z.toDouble()))
                .normalize()
            val tr = info.transform?.trim()
            val primaryPrep = turretPreps.firstOrNull { it.isPrimary }
            when {
                primaryPrep != null && tr != null && tr.startsWith("Barrel", ignoreCase = true) -> {
                    barrelBoxMap[primaryPrep.runtime.def.id]!! += NativeHullBox(
                        center = org.joml.Vector3d(primaryPrep.pitchPivot.x + pos.x, primaryPrep.pitchPivot.y + pos.y, primaryPrep.pitchPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                primaryPrep != null && tr != null && tr.startsWith("Turret", ignoreCase = true) -> {
                    turretBoxMap[primaryPrep.runtime.def.id]!! += NativeHullBox(
                        center = org.joml.Vector3d(primaryPrep.yawPivot.x + pos.x, primaryPrep.yawPivot.y + pos.y, primaryPrep.yawPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                else -> {
                    hullBoxes += NativeHullBox(
                        center = org.joml.Vector3d(pos.x, pos.y, pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
            }
        }
        if (hullBoxes.isEmpty()) {
            // 无显式 OBB 的轮式载具（如载具组装台）：回退至 Physics.FallbackHullSize/Center 或实体兜底盒。
            val entityFallback = entity.getFallbackHullBox()
            val half = data.physics.fallbackHullSize?.takeIf {
                it.x.isFinite() && it.y.isFinite() && it.z.isFinite() &&
                    it.x > 1.0e-3 && it.y > 1.0e-3 && it.z > 1.0e-3
            } ?: entityFallback?.first ?: return null
            val center = data.physics.fallbackHullCenter?.takeIf {
                it.x.isFinite() && it.y.isFinite() && it.z.isFinite()
            } ?: entityFallback?.second ?: Vec3(0.0, half.y, 0.0)
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                half.x <= 1.0e-3 || half.y <= 1.0e-3 || half.z <= 1.0e-3
            ) return null
            hullBoxes += NativeHullBox(
                center = org.joml.Vector3d(center.x, center.y, center.z),
                halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                rotation = org.joml.Quaterniond(),
            )
        }

        // 为未声明独立 OBB 的炮塔/俯仰枪械补充贴合枢轴的紧凑兜底盒体。
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val tBoxes = turretBoxMap[id]!!
            val bBoxes = barrelBoxMap[id]!!
            if (tBoxes.isEmpty()) {
                val halfXZ = if (prep.isPrimary) (entity.bbWidth.toDouble() * 0.15).coerceIn(0.12, 0.40) else 0.16
                tBoxes += NativeHullBox(
                    center = org.joml.Vector3d(prep.yawPivot),
                    halfExtents = org.joml.Vector3d(halfXZ, 0.10, halfXZ),
                    rotation = org.joml.Quaterniond(),
                )
            }
            if (bBoxes.isEmpty()) {
                val half = if (prep.isPrimary) (entity.bbWidth.toDouble() * 0.12).coerceIn(0.10, 0.35) else 0.12
                bBoxes += NativeHullBox(
                    center = org.joml.Vector3d(prep.pitchPivot),
                    halfExtents = org.joml.Vector3d(half, half, (half * 2.0).coerceAtLeast(0.25)),
                    rotation = org.joml.Quaterniond(),
                )
            }
        }

        data class BuiltTurretShapes(
            val prep: TurretPivotPrep,
            val turretPlan: NativeHullPlan,
            val barrelPlan: NativeHullPlan,
        )

        val builtShapes = ArrayList<BuiltTurretShapes>(turretPreps.size)
        var reservedTurretMassKg = 0f
        val additionalMassPoints = ArrayList<Pair<org.joml.Vector3d, Float>>(turretPreps.size * 2)
        for (prep in turretPreps) {
            val id = prep.runtime.def.id
            val tMass = profile.massKg * if (prep.isPrimary) {
                WheeledPhysicsPolicy.MOUNTED_TURRET_MASS_FRACTION
            } else {
                WheeledPhysicsPolicy.SECONDARY_TURRET_MASS_FRACTION
            }
            val bMass = profile.massKg * if (prep.isPrimary) {
                WheeledPhysicsPolicy.MOUNTED_BARREL_MASS_FRACTION
            } else {
                WheeledPhysicsPolicy.SECONDARY_BARREL_MASS_FRACTION
            }
            val tPlan = NativeHullPlan.fromBindBoxes(turretBoxMap[id]!!, tMass) ?: return null
            val bPlan = NativeHullPlan.fromBindBoxes(barrelBoxMap[id]!!, bMass) ?: return null
            reservedTurretMassKg += tMass + bMass
            additionalMassPoints += tPlan.massCenter to tPlan.massKg
            additionalMassPoints += bPlan.massCenter to bPlan.massKg
            builtShapes += BuiltTurretShapes(prep, tPlan, bPlan)
        }

        val fallbackOrigin = Vec3(0.0, entity.bbHeight.toDouble() * 0.5, 0.0)
        val layoutResult = GroundVehicleLayouts.resolve(
            data = data,
            referencePoint = null,
            fallbackOrigin = fallbackOrigin,
            boneCubes = { bone -> runCatching { entity.boneRuntime.bindCubes(bone) }.getOrNull() },
            bonePosition = { bone -> runCatching { entity.boneRuntime.bindPivotData(bone) }.getOrNull() },
        )
        val layout = layoutResult.layout ?: return null
        val comOffset = data.physics.centerOfMassOffset
        val referenceRoot = org.joml.Vector3d(
            fallbackOrigin.x + comOffset.x,
            fallbackOrigin.y + comOffset.y,
            fallbackOrigin.z + comOffset.z,
        )
        val wheeledPlan = NativeWheeledPlan.build(
            profile = profile,
            hullBoxes = hullBoxes,
            wheelStations = layout.stations,
            referenceRoot = referenceRoot,
            settings = data.physics,
            defaultMaxForwardSpeedMps = entity.getGroundTargetSpeedMps(false) ?: 22.0,
            defaultMaxReverseSpeedMps = entity.getGroundTargetSpeedMps(true) ?: 14.0,
            reservedExtraMassKg = reservedTurretMassKg,
            additionalMassPoints = additionalMassPoints,
        ) ?: return null

        val amphibiousPlan = NativeAmphibiousPlan.build(
            vehicleId = profile.vehicleId,
            engineInfoJson = data.engineInfo,
            hull = wheeledPlan.hull,
            totalMassKg = profile.massKg,
            tracked = false,
            wheelBottomCentersRoot = wheeledPlan.wheels.map { it.hubLocal to it.radiusM.toDouble() },
            gravityMps2 = data.physics.gravity.takeIf { it.isFinite() && it > 0.0 }
                ?: ShipPhysicsPolicy.DEFAULT_GRAVITY_MPS2,
        )

        if (builtShapes.isEmpty()) {
            return PlannedWheeledAssembly(wheeledPlan, emptyList(), amphibiousPlan)
        }

        val plannedMounts = ArrayList<PlannedTurretMount>(builtShapes.size)
        val turretHullPlansById = HashMap<String, NativeHullPlan>(builtShapes.size)
        for (shape in builtShapes) {
            val turret = shape.prep.runtime
            val yawRange = if (com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                    .isContinuousYaw(turret.minYaw, turret.maxYaw)
            ) {
                null
            } else {
                turret.minYaw to turret.maxYaw
            }
            val pitchRange = turret.minPitch to turret.maxPitch
            val turretReach = shape.turretPlan.boxes.maxOfOrNull { it.center.distance(shape.prep.yawPivot) + it.halfExtents.length() } ?: 1.0
            val barrelReach = shape.barrelPlan.boxes.maxOfOrNull { it.center.distance(shape.prep.pitchPivot) + it.halfExtents.length() } ?: 1.0
            val (yawTorqueNm, pitchTorqueNm) = WheeledPhysicsPolicy.resolveMountedTurretServoTorquesNm(
                turretMassKg = shape.turretPlan.massKg,
                barrelMassKg = shape.barrelPlan.massKg,
                turretReachM = turretReach,
                barrelReachM = barrelReach,
            )
            val parentHullPlan = shape.prep.parentTurretId?.let { turretHullPlansById[it] } ?: wheeledPlan.hull
            val mountPlan = NativeTurretMountPlan.fromResolvedParts(
                hull = parentHullPlan,
                turret = shape.turretPlan,
                barrel = shape.barrelPlan,
                yawPivot = shape.prep.yawPivot,
                pitchPivot = shape.prep.pitchPivot,
                yawRangeDeg = yawRange,
                pitchRangeDeg = pitchRange,
                initialYawDeg = turret.initialYaw,
                initialPitchDeg = turret.initialPitch,
                yawTurnDegPerTick = turret.yawSpeed,
                pitchTurnDegPerTick = turret.pitchSpeed,
                yawMaxTorqueNm = yawTorqueNm,
                pitchMaxTorqueNm = pitchTorqueNm,
                unmannedLock = turret.def.unmannedLock,
            ) ?: return null
            turretHullPlansById[turret.def.id] = shape.turretPlan
            plannedMounts += PlannedTurretMount(
                turretId = turret.def.id,
                parentTurretId = shape.prep.parentTurretId,
                mountPlan = mountPlan,
            )
        }
        return PlannedWheeledAssembly(
            wheeled = wheeledPlan,
            turretMounts = plannedMounts,
            amphibious = amphibiousPlan,
        )
    }

    private fun bindBoxes(entity: VehicleEntity, bone: String): List<NativeHullBox>? {
        val cubes = runCatching { entity.boneRuntime.bindCubes(bone) }.getOrNull() ?: return null
        return cubes.mapNotNull { cube ->
            val c = cube.center
            val h = cube.halfExtents
            val r = cube.rotation
            if (!c.isFinite || !h.isFinite || !r.isFinite) return@mapNotNull null
            if (h.x <= 1.0e-3 || h.y <= 1.0e-3 || h.z <= 1.0e-3) return@mapNotNull null
            if (r.lengthSquared() <= 1.0e-12) return@mapNotNull null
            val normalized = org.joml.Quaterniond(r).normalize()
            NativeHullBox(
                center = org.joml.Vector3d(c.x, c.y, c.z),
                halfExtents = org.joml.Vector3d(h.x, h.y, h.z),
                rotation = normalized,
            )
        }
    }

    private fun planMount(entity: VehicleEntity, profile: StaticTurretPhysicsProfile): NativeTurretMountPlan? {
        val turretRuntime = entity.mainTurretRuntime() ?: return null
        val turretPivot = turretRuntime.pivot
        val barrelOffset = turretRuntime.barrelPos ?: return null
        if (!turretPivot.finite() || !barrelOffset.finite()) return null

        val yawPivot = org.joml.Vector3d(turretPivot.x, turretPivot.y, turretPivot.z)
        val pitchPivot = org.joml.Vector3d(
            turretPivot.x + barrelOffset.x,
            turretPivot.y + barrelOffset.y,
            turretPivot.z + barrelOffset.z,
        )
        val classified = classifyAssemblyBoxes(
            entity = entity,
            turretRuntime = turretRuntime,
            yawPivot = yawPivot,
            pitchPivot = pitchPivot,
            excludeWheels = false,
            allowFallbackHull = true,
        )
        val recoilConfig = profile.recoilConfig
        val trunnionBoxes: List<NativeHullBox>?
        val barrelBoxes: List<NativeHullBox>
        if (recoilConfig != null) {
            val split = splitBarrelAssemblyBoxes(classified.barrelAssembly) ?: return null
            trunnionBoxes = split.first
            barrelBoxes = split.second
        } else {
            trunnionBoxes = null
            barrelBoxes = classified.barrelAssembly
        }

        val yawRange = if (com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                .isContinuousYaw(turretRuntime.minYaw, turretRuntime.maxYaw)
        ) {
            null
        } else {
            turretRuntime.minYaw to turretRuntime.maxYaw
        }
        val pitchRange = turretRuntime.minPitch to turretRuntime.maxPitch
        val turretReach = classified.turret.maxOfOrNull { it.center.distance(yawPivot) + it.halfExtents.length() } ?: 1.0
        val barrelReach = classified.barrelAssembly.maxOfOrNull { it.center.distance(pitchPivot) + it.halfExtents.length() } ?: 1.0
        val (yawTorqueNm, pitchTorqueNm) = StaticTurretPhysicsPolicy.resolveServoTorquesNm(
            profile = profile,
            turretReachM = turretReach,
            barrelReachM = barrelReach,
        )
        return NativeTurretMountPlan.fromBindBoxes(
            hullBoxes = classified.hull,
            turretBoxes = classified.turret,
            trunnionBoxes = trunnionBoxes,
            barrelBoxes = barrelBoxes,
            totalMassKg = profile.massKg,
            yawPivot = yawPivot,
            pitchPivot = pitchPivot,
            yawRangeDeg = yawRange,
            pitchRangeDeg = pitchRange,
            initialYawDeg = turretRuntime.initialYaw,
            initialPitchDeg = turretRuntime.initialPitch,
            yawTurnDegPerTick = turretRuntime.yawSpeed,
            pitchTurnDegPerTick = turretRuntime.pitchSpeed,
            yawMaxTorqueNm = yawTorqueNm,
            pitchMaxTorqueNm = pitchTorqueNm,
            turretMassFraction = profile.turretMassFraction,
            trunnionMassFraction = profile.trunnionMassFraction,
            barrelMassFraction = profile.barrelMassFraction,
            recoilBone = recoilConfig?.recoilBone ?: StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE,
            recoilMaxStrokeM = recoilConfig?.maxStrokeM ?: 0.55f,
            recoilStiffnessNPerM = recoilConfig?.stiffnessNPerM ?: 360_000f,
            recoilDampingNsPerM = recoilConfig?.dampingNsPerM ?: 38_000f,
            unmannedLock = turretRuntime.def.unmannedLock,
        )
    }

    private data class ClassifiedAssemblyBoxes(
        val hull: List<NativeHullBox>,
        val turret: List<NativeHullBox>,
        val barrelAssembly: List<NativeHullBox>,
    )

    /**
     * 按骨骼归属与显式 OBB 声明将载具碰撞盒拆分为车体、偏航炮塔与俯仰炮械三组；
     * 轮式载具跳过车轮 OBB，固定炮台缺省 OBB 时按尺寸生成接地兜底盒体。
     */
    private fun classifyAssemblyBoxes(
        entity: VehicleEntity,
        turretRuntime: com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime?,
        yawPivot: org.joml.Vector3d?,
        pitchPivot: org.joml.Vector3d?,
        excludeWheels: Boolean,
        allowFallbackHull: Boolean,
    ): ClassifiedAssemblyBoxes {
        val hullBoxes = ArrayList<NativeHullBox>()
        val turretBoxes = ArrayList<NativeHullBox>()
        val barrelBoxes = ArrayList<NativeHullBox>()

        val data = entity.computed()
        val yawBone = turretRuntime?.def?.yawBone?.takeIf { it.isNotBlank() }
        val pitchBone = turretRuntime?.def?.pitchBone?.takeIf { it.isNotBlank() }
        val yawAncestors = yawBone?.let(::listOf).orEmpty()
        val pitchAncestors = pitchBone?.let(::listOf).orEmpty()

        for (info in data.obb) {
            if (excludeWheels && (
                    info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_LEFT ||
                        info.part == com.atsuishio.superbwarfare.tools.OBB.Part.WHEEL_RIGHT
                    )
            ) continue
            val bone = info.bone
            if (bone != null) {
                if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE) continue
                val cubes = bindBoxes(entity, bone) ?: continue
                if (turretRuntime != null) {
                    val isBarrel = (pitchAncestors.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, pitchAncestors)) ||
                        bone.contains("barrel", ignoreCase = true)
                    val isTurret = !isBarrel && (
                        (yawAncestors.isNotEmpty() && entity.boneRuntime.isBoneUnder(bone, yawAncestors)) ||
                            info.part == com.atsuishio.superbwarfare.tools.OBB.Part.TURRET
                        )
                    when {
                        isBarrel -> barrelBoxes.addAll(cubes)
                        isTurret -> turretBoxes.addAll(cubes)
                        else -> hullBoxes.addAll(cubes)
                    }
                } else {
                    hullBoxes.addAll(cubes)
                }
                continue
            }

            // 显式数值 OBB（如 63 式牵引炮）：跳过炮塔/炮管交互盒，仅保留根坐标系驻锄用于接地支撑。
            val tr = info.transform?.trim()
            if (info.part == com.atsuishio.superbwarfare.tools.OBB.Part.INTERACTIVE) {
                if (excludeWheels) continue
                val hasSubTransform = !tr.isNullOrEmpty() && !tr.equals("Default", ignoreCase = true)
                val hasSubRotation = !info.rotation.isNullOrBlank() && !info.rotation.equals("Default", ignoreCase = true)
                if (hasSubTransform || hasSubRotation) continue
            }
            val half = info.size
            val pos = info.position
            if (!half.x.isFinite() || !half.y.isFinite() || !half.z.isFinite() ||
                !pos.x.isFinite() || !pos.y.isFinite() || !pos.z.isFinite() ||
                half.x <= 1.0e-3 || half.y <= 1.0e-3 || half.z <= 1.0e-3
            ) continue
            val rot = org.joml.Quaterniond()
                .rotateY(Math.toRadians(info.customRotate.y.toDouble()))
                .rotateX(Math.toRadians(info.customRotate.x.toDouble()))
                .rotateZ(Math.toRadians(info.customRotate.z.toDouble()))
                .normalize()
            when {
                pitchPivot != null && tr != null && tr.startsWith("Barrel", ignoreCase = true) -> {
                    barrelBoxes += NativeHullBox(
                        center = org.joml.Vector3d(pitchPivot.x + pos.x, pitchPivot.y + pos.y, pitchPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                yawPivot != null && tr != null && tr.startsWith("Turret", ignoreCase = true) -> {
                    turretBoxes += NativeHullBox(
                        center = org.joml.Vector3d(yawPivot.x + pos.x, yawPivot.y + pos.y, yawPivot.z + pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
                else -> {
                    hullBoxes += NativeHullBox(
                        center = org.joml.Vector3d(pos.x, pos.y, pos.z),
                        halfExtents = org.joml.Vector3d(half.x, half.y, half.z),
                        rotation = rot,
                    )
                }
            }
        }

        if (hullBoxes.isEmpty() && allowFallbackHull && yawPivot != null) {
            val fbSize = data.physics.fallbackHullSize
            val fbCenter = data.physics.fallbackHullCenter
            if (fbSize != null && fbSize.x.isFinite() && fbSize.y.isFinite() && fbSize.z.isFinite() &&
                fbSize.x > 0.05 && fbSize.y > 0.05 && fbSize.z > 0.05
            ) {
                val center = fbCenter?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
                    ?: Vec3(0.0, fbSize.y, 0.0)
                hullBoxes += NativeHullBox(
                    center = org.joml.Vector3d(center.x, center.y, center.z),
                    halfExtents = org.joml.Vector3d(fbSize.x, fbSize.y, fbSize.z),
                    rotation = org.joml.Quaterniond(),
                )
            } else {
                val halfXZ = (entity.bbWidth.toDouble() * 0.45).coerceAtLeast(0.20)
                val maxHalfY = (entity.bbHeight.toDouble() * 0.45).coerceAtLeast(0.12)
                val halfY = (if (yawPivot.y > 0.35) yawPivot.y * 0.5 else entity.bbHeight.toDouble() * 0.15)
                    .coerceIn(0.12, maxHalfY)
                hullBoxes += NativeHullBox(
                    center = org.joml.Vector3d(0.0, halfY, 0.0),
                    halfExtents = org.joml.Vector3d(halfXZ, halfY, halfXZ),
                    rotation = org.joml.Quaterniond(),
                )
            }
        }
        if (turretRuntime != null && yawPivot != null && turretBoxes.isEmpty()) {
            val halfXZ = (entity.bbWidth.toDouble() * 0.15).coerceIn(0.12, 0.40)
            turretBoxes += NativeHullBox(
                center = org.joml.Vector3d(yawPivot),
                halfExtents = org.joml.Vector3d(halfXZ, 0.10, halfXZ),
                rotation = org.joml.Quaterniond(),
            )
        }
        if (turretRuntime != null && pitchPivot != null && barrelBoxes.isEmpty()) {
            val half = (entity.bbWidth.toDouble() * 0.12).coerceIn(0.10, 0.35)
            barrelBoxes += NativeHullBox(
                center = org.joml.Vector3d(pitchPivot),
                halfExtents = org.joml.Vector3d(half, half, (half * 2.0).coerceAtLeast(0.25)),
                rotation = org.joml.Quaterniond(),
            )
        }
        return ClassifiedAssemblyBoxes(hullBoxes, turretBoxes, barrelBoxes)
    }

    /** 与既有载具/OBB 代码共用的根朝向约定。 */
    private fun rootRotation(entity: VehicleEntity): Quaternionf {
        val q = Quaternionf().rotationYXZ(
            Math.toRadians(-entity.yRot.toDouble()).toFloat(),
            Math.toRadians(entity.xRot.toDouble()).toFloat(),
            Math.toRadians(entity.roll.toDouble()).toFloat(),
        )
        return if (q.isFinite && q.lengthSquared() > 1.0e-8f) q.normalize() else Quaternionf()
    }

    /** 处理未经过物品闸门而进入世界的实体。 */
    private fun reportUnavailable(entity: Entity) {
        val server = !entity.level().isClientSide
        if (server) {
            val id = entity.type.descriptionId
            if (reportedTypes.add(id)) {
                Mod.LOGGER.warn(
                    "[SBW physics] {} is unavailable: {}. The entity is discarded; legacy 1.4.8 physics, unmigrated fixed turrets and vanilla driving fallback are disabled.",
                    id,
                    UNAVAILABLE_REASON,
                )
            }
            entity.level().players().asSequence()
                .filter { it.distanceToSqr(entity) <= 64.0 * 64.0 }
                .forEach { player ->
                    player.displayClientMessage(
                        Component.translatable("message.superbwarfare.vehicle_physics_unavailable"),
                        true,
                    )
                }
        } else {
            val id = entity.type.descriptionId
            // 客户端世界可能在服务端已记录该类型之后才加入；每个客户端会话输出
            // 一行简明日志即可诊断被拒绝的生成预测，又不会刷屏。
            if (reportedTypes.add("client:$id")) {
                Mod.LOGGER.warn("[SBW physics] client discarded unavailable {}: {}", id, UNAVAILABLE_REASON)
            }
        }
        if (!entity.isRemoved) entity.discard()
    }

    private fun reportAssemblyFailure(entity: VehicleEntity, vehicleId: String, reason: String) {
        if (entity.level().isClientSide) return
        Mod.LOGGER.error(
            "[SBW physics] {} cannot assemble its native physics body: {}. Refusing the entity rather than falling back to vanilla movement.",
            vehicleId,
            reason,
        )
        entity.level().players().asSequence()
            .filter { it.distanceToSqr(entity) <= 64.0 * 64.0 }
            .forEach { it.displayClientMessage(Component.translatable("message.superbwarfare.vehicle_physics_unavailable"), true) }
        if (!entity.isRemoved) entity.discard()
    }

    /**
     * 当准入的 Mk42 由原生根设计驱动时返回 true：服务端涵盖创建中/已就绪，
     * 客户端仅覆盖渲染/呈现。旧移动载具的控制分支对它保持禁用。
     */
    fun isManaged(entity: Entity): Boolean {
        if (!supportsPhysics(entity)) return false
        if (entity.level().isClientSide) return true
        return sessions[entity]?.closed == false
    }

    /** 仅当服务端原生刚体已挂接并正在发布位姿时为 true。 */
    fun hasBody(entity: Entity): Boolean =
        !entity.level().isClientSide && sessions[entity]?.ready == true

    /** 服务端实体 tick 使用的最新完整根位姿；挂接前为 null。 */
    internal fun rootSample(entity: Entity): NativeRootSample? =
        if (entity.level().isClientSide) null
        else sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample

    fun isAvailable(): Boolean = true

    /** 各早期生成闸门共用的动作栏反馈。客户端不执行任何操作。 */
    fun notifyUnavailable(player: Player?) {
        if (player == null || player.level().isClientSide) return
        player.displayClientMessage(
            Component.translatable("message.superbwarfare.vehicle_physics_unavailable"),
            true,
        )
    }

    internal fun isCapturing(entity: Entity): Boolean = false

    fun isWriting(entity: Entity): Boolean = false

    fun currentVelocity(entity: Entity): Vec3? =
        if (entity.level().isClientSide) clientVelocities[entity.id]
        else sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.linearVelocity

    fun currentAngularVelocity(entity: Entity): Vec3? =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.angularVelocity

    fun currentRotation(entity: Entity): Quaternionf? =
        sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.rotation?.let(::Quaternionf)

    fun isGrounded(entity: Entity): Boolean =
        if (entity.level().isClientSide) clientRenderTracks[entity.id]?.curr?.grounded == true
        else sessions[entity]?.takeIf { it.ready && !it.closed }?.currentSample?.grounded == true

    fun hasGroundDrive(entity: VehicleEntity): Boolean {
        if (!supportsPhysics(entity)) return false
        if (entity.level().isClientSide) {
            val id = VehicleData.getRegistryId(entity.type)
            return WheeledPhysicsPolicy.admits(id) || TrackedPhysicsPolicy.admits(id)
        }
        return sessions[entity]?.takeIf { !it.closed }?.hasGroundDrive == true
    }

    internal fun handlesAirImpacts(entity: Entity): Boolean = false

    internal fun publishHullObbs(entity: VehicleEntity) = Unit

    /** 该载具当前是否拥有可用的原生炮塔/俯仰架。客户端按准入且具备物理炮塔判定呈现可用。 */
    fun usesPhysicalTurret(entity: Entity): Boolean {
        if (entity !is VehicleEntity || !supportsPhysics(entity)) return false
        if (entity.level().isClientSide) {
            val id = VehicleData.getRegistryId(entity.type)
            if (AirPhysicsPolicy.admits(id)) return false
            return entity.mainTurretRuntime() != null
        }
        val session = sessions[entity] ?: return false
        return session.ready && !session.closed && session.attachedNative && session.usesPhysicalTurret
    }

    /** 指定炮塔 Id 是否挂载了原生炮塔模块。 */
    fun usesPhysicalTurret(entity: Entity, turretId: String): Boolean {
        if (entity !is VehicleEntity || !supportsPhysics(entity)) return false
        if (entity.level().isClientSide) {
            val id = VehicleData.getRegistryId(entity.type)
            if (AirPhysicsPolicy.admits(id)) return false
            if (turretId.startsWith("move_port", ignoreCase = true)) return false
            return entity.turretRuntime(turretId) != null
        }
        val session = sessions[entity] ?: return false
        return session.ready && !session.closed && session.attachedNative && session.turretModule(turretId) != null
    }

    /**
     * 主炮塔当前解算角。服务端读物理线程回读的关节样本；客户端读服务端同步的
     * 主炮塔角并在相邻 tick 之间线性插值。尚未解算前返回 null。
     */
    fun articulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? {
        if (entity !is VehicleEntity) return null
        val mainId = entity.mainTurretRuntime()?.def?.id ?: TurretMountModule.DEFAULT_TURRET_ID
        return articulationState(entity, mainId, partialTick)
    }

    /**
     * 指定炮塔 Id 的当前解算角（支持单炮塔及多炮塔载具，如 FH-77BW 的 `main` 与 `hmg`）。
     */
    fun articulationState(entity: Entity, turretId: String, partialTick: Float = 1f): ArticulationRenderState? {
        if (entity !is VehicleEntity || !usesPhysicalTurret(entity, turretId)) return null
        if (!entity.level().isClientSide) {
            val session = sessions[entity]
                ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return null
            val turretModule = session.turretModule(turretId) ?: return null
            val solved = turretModule.currentSample
            if (!solved.turretYawRad.isFinite() || !solved.barrelPitchRad.isFinite() ||
                !solved.barrelRecoilM.isFinite() || !solved.barrelRecoilVelMps.isFinite()
            ) return null
            return ArticulationRenderState(
                turretYawRad = solved.turretYawRad,
                barrelPitchRad = solved.barrelPitchRad,
                barrelRecoilM = solved.barrelRecoilM,
                barrelRecoilVelMps = solved.barrelRecoilVelMps,
                recoilBone = turretModule.recoilBone,
            )
        }
        val turret = entity.turretRuntime(turretId) ?: return null
        if (!turret.yaw.isFinite() || !turret.pitch.isFinite() ||
            !turret.yawO.isFinite() || !turret.pitchO.isFinite() ||
            !turret.barrelRecoilM.isFinite() || !turret.barrelRecoilPrevM.isFinite() ||
            !turret.barrelRecoilVelMps.isFinite() || !turret.barrelRecoilPrevVelMps.isFinite()
        ) return null
        val t = partialTick.coerceIn(0f, 1f)
        val yaw = turret.yawO + net.minecraft.util.Mth.wrapDegrees(turret.yaw - turret.yawO) * t
        val pitch = turret.pitchO + (turret.pitch - turret.pitchO) * t
        val isPrimary = turret === entity.mainTurretRuntime()
        return ArticulationRenderState(
            turretYawRad = Math.toRadians(yaw.toDouble()).toFloat(),
            barrelPitchRad = Math.toRadians(pitch.toDouble()).toFloat(),
            barrelRecoilM = turret.barrelRecoilPrevM +
                (turret.barrelRecoilM - turret.barrelRecoilPrevM) * t,
            barrelRecoilVelMps = turret.barrelRecoilPrevVelMps +
                (turret.barrelRecoilVelMps - turret.barrelRecoilPrevVelMps) * t,
            recoilBone = if (isPrimary && hasPhysicalBarrelRecoil(entity)) StaticTurretPhysicsPolicy.RECOIL_RENDER_BONE else "",
        )
    }

    fun solvedArticulationState(entity: Entity, partialTick: Float = 1f): ArticulationRenderState? =
        articulationState(entity, partialTick)

    fun solvedArticulationState(entity: Entity, turretId: String, partialTick: Float = 1f): ArticulationRenderState? =
        articulationState(entity, turretId, partialTick)

    /**
     * 该武器的单发后坐是否驱动物理炮管滑台。滑台由后坐自动复进，因此开火动画中
     * 炮管位移需要让位；过小的后坐系数只在原地产生动画，不推动滑台。
     */
    fun drivesRecoilSlide(gunData: GunData, vehicle: VehicleEntity? = null): Boolean {
        if (vehicle == null || !hasPhysicalBarrelRecoil(vehicle)) return false
        val factor = gunData.get(GunProp.RECOIL_FACTOR)
        val effective = if (factor.isFinite() && factor >= 0f) factor else gunData.get(GunProp.RECOIL_FORCE)
        return effective.isFinite() && effective >= MIN_SLIDE_RECOIL_FACTOR
    }

    /** 仅当装配启用独立后坐滑台时返回 true；三刚体炮塔与轮式车保留原有逻辑。 */
    fun hasPhysicalBarrelRecoil(entity: Entity): Boolean {
        if (entity !is VehicleEntity || !supportsPhysics(entity)) return false
        if (entity.level().isClientSide) {
            return StaticTurretPhysicsPolicy.hasPhysicalRecoilSlide(VehicleData.getRegistryId(entity.type))
        }
        val session = sessions[entity] ?: return false
        return session.ready && !session.closed && session.attachedNative && session.hasPhysicalRecoilSlide
    }

    /**
     * 当前没有自定义根位姿渲染时间线。调用方回退到原版受跟踪位姿，并叠加由
     * `BODY_Q*` 承载的根四元数；车轮/挡位/转速等部件态经 [renderState] 同步。
     */
    internal fun renderSnapshot(entity: Entity, partialTick: Float = 1f): VehicleSnapshot? = null

    fun renderState(entity: Entity): VehiclePhysicsRenderState = renderState(entity, 1f)

    /**
     * 读取载具部件渲染态；客户端按 [partialTick] 在最近两帧服务端状态之间线性插值车轮悬挂、
     * 转向角与滚动角，避免 20 Hz 同步在高刷新率下产生跳帧。
     */
    fun renderState(entity: Entity, partialTick: Float): VehiclePhysicsRenderState {
        if (!entity.level().isClientSide) {
            return sessions[entity]?.renderStateSnapshot() ?: VehiclePhysicsRenderState()
        }
        val track = clientRenderTracks[entity.id] ?: return VehiclePhysicsRenderState()
        val t = partialTick.coerceIn(0f, 1f)
        if (t >= 0.999f || track.prev.wheels.size != track.curr.wheels.size) return track.curr
        val prevByKey = track.prev.wheels.associateBy { it.index to it.side }
        val blendedWheels = track.curr.wheels.map { currW ->
            val prevW = prevByKey[currW.index to currW.side] ?: return@map currW
            currW.copy(
                suspensionTravel = prevW.suspensionTravel + (currW.suspensionTravel - prevW.suspensionTravel) * t,
                steeringAngle = prevW.steeringAngle + (currW.steeringAngle - prevW.steeringAngle) * t,
                spin = prevW.spin + (currW.spin - prevW.spin) * t,
            )
        }
        val blendedTracked = if (track.prev.tracked != null && track.curr.tracked != null) {
            track.prev.tracked.interpolate(track.curr.tracked, t)
        } else {
            track.curr.tracked
        }
        return track.curr.copy(
            leftTravel = track.prev.leftTravel + (track.curr.leftTravel - track.prev.leftTravel) * t,
            rightTravel = track.prev.rightTravel + (track.curr.rightTravel - track.prev.rightTravel) * t,
            wheels = blendedWheels,
            tracked = blendedTracked,
        )
    }

    /** 服务端每 tick 向跟踪客户端同步车轮/履带/船舰/空中舵面与仪表态。 */
    internal fun syncClientState(entity: VehicleEntity) {
        if (entity.level().isClientSide) return
        val session = sessions[entity] ?: return
        if (!session.ready || session.closed || (!session.hasGroundDrive && !session.hasShipDrive && !session.hasAirDrive)) return
        val render = session.renderStateSnapshot() ?: return
        val s = session.currentSample
        val rigid = RigidState(
            frame = s.frame,
            sequence = 0L,
            position = s.position,
            rotation = Quaternionf(s.rotation),
            velocity = s.linearVelocity,
            angularVelocity = s.angularVelocity,
            grounded = s.grounded,
        )
        entity.sendPacketToTrackingThis(VehiclePhysicsStateMessage.of(entity.id, rigid, render))
    }

    @JvmStatic
    fun interpolatedWorldPosition(entity: Entity, partialTick: Float): Vec3 {
        val t = partialTick.toDouble()
        return Vec3(
            net.minecraft.util.Mth.lerp(t, entity.xo, entity.x),
            net.minecraft.util.Mth.lerp(t, entity.yo, entity.y),
            net.minecraft.util.Mth.lerp(t, entity.zo, entity.z),
        )
    }

    internal fun presentedTickStartRigid(entity: Entity): RigidState? = null

    internal fun managesAirRender(entity: Entity): Boolean {
        if (entity !is VehicleEntity) return false
        val id = VehicleData.getRegistryId(entity.type)
        if (!AirPhysicsPolicy.admits(id)) return false
        return runCatching { entity.computed().engineType != EngineType.AIRSHIP }.getOrDefault(false)
    }

    internal fun enqueueInboundSnapshot(message: VehiclePhysicsStateMessage) {
        while (inboundSnapshots.size >= MAX_QUEUED_INBOUND_SNAPSHOTS) {
            inboundSnapshots.poll() ?: break
        }
        inboundSnapshots.offer(message)
    }

    internal fun drainInboundSnapshots() {
        while (true) {
            val msg = inboundSnapshots.poll() ?: break
            msg.applyClientSnapshot()
        }
    }

    @JvmStatic
    fun shouldSuppressVanillaTeleport(entity: Entity, x: Double, y: Double, z: Double): Boolean = false

    internal fun advancePresentation(level: Level, allowStarvePenalty: Boolean = true) = Unit

    internal fun observeDraw(entity: Entity, snapshot: VehicleSnapshot) = Unit

    fun displayKmh(entity: Entity): Double {
        val v = currentVelocity(entity) ?: return Double.NaN
        return v.length() * 3.6
    }

    fun speedBlocksPerTick(entity: Entity): Double {
        val v = currentVelocity(entity) ?: return Double.NaN
        return v.length() / 20.0
    }

    fun localInput(
        vehicle: VehicleEntity,
        keys: Short,
        sampledNanos: Long = System.nanoTime(),
        aircraft: com.atsuishio.superbwarfare.network.message.send.AircraftAxes? = null,
    ): Long = 0L

    fun serverInput(
        vehicle: VehicleEntity,
        keys: Short,
        sequence: Long,
        player: Player,
        sampledNanos: Long = 0,
        receivedNanos: Long = 0,
        aircraft: com.atsuishio.superbwarfare.network.message.send.AircraftAxes? = null,
    ) {
        if (vehicle.level().isClientSide) return
        val session = sessions[vehicle]
        if (session?.airModule != null) {
            vehicle.applyMovementInput(keys, aircraft)
        } else {
            vehicle.processInput(keys)
        }
        if (session == null) return
        val bits = keys.toInt()
        val left = (bits and 0b00000001) != 0
        val right = (bits and 0b00000010) != 0
        val forward = (bits and 0b00000100) != 0
        val back = (bits and 0b00001000) != 0
        val up = (bits and 0b00010000) != 0
        val down = (bits and 0b00100000) != 0
        val brake = up
        val sprint = (bits and 256) != 0
        val throttle = (if (forward) 1.0 else 0.0) - (if (back) 1.0 else 0.0)
        // 右手系 +Y 转向角为向左（A 键为正、D 键为负）
        val steer = (if (left) 1.0 else 0.0) - (if (right) 1.0 else 0.0)
        val ground = session.groundModule
        if (ground != null) {
            // 可跳跃轮式载具（轮椅 / 载具组装台）用 Space 起跳、Shift 刹车，避免起跳瞬间被手刹锁死车轮。
            val groundBrake = if (vehicle.canGroundJump()) down else brake
            ground.setDriverInput(session, throttle, steer, groundBrake)
            return
        }
        val ship = session.shipModule
        if (ship != null) {
            ship.setDriverInput(session, throttle, steer, sprint)
            return
        }
        val air = session.airModule
        if (air != null) {
            air.setPilotInput(session, keys, aircraft)
        }
    }

    fun serverMouseInput(vehicle: VehicleEntity, speedX: Double, speedY: Double, player: Player) {
        if (vehicle.level().isClientSide) return
        val session = sessions[vehicle] ?: return
        val level = session.ownedLevel ?: return
        session.airModule?.setMouseStick(session, level, speedX, speedY)
    }

    /**
     * 将服务端逻辑层算好的全部炮塔瞄准目标角写给对应原生伺服；无人控制且无主动目标时，按炮塔 `UnmannedLock`
     * 决定保持自锁还是关闭旋转电机切入关节阻尼自由态。
     */
    fun syncAim(vehicle: VehicleEntity) {
        if (vehicle.level().isClientSide) return
        val session = sessions[vehicle]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return
        for (turretModule in session.turretModules) {
            val turret = vehicle.turretRuntime(turretModule.turretId) ?: continue
            if (turret.servoTargetActive && !vehicle.isWreck && !turret.damaged) {
                val yawDeg = turret.servoTargetYaw
                val pitchDeg = turret.servoTargetPitch
                if (!yawDeg.isFinite() || !pitchDeg.isFinite()) continue
                turretModule.setServoTarget(
                    session = session,
                    yawRad = Math.toRadians(yawDeg.toDouble()).toFloat(),
                    pitchRad = Math.toRadians(pitchDeg.toDouble()).toFloat(),
                    stabilizerMode = vehicle.stabilizerTypeFor(turret),
                    worldAimDir = turret.worldAimDir,
                )
                continue
            }
            if (vehicle.hasActiveTurretController(turret)) {
                turretModule.engageHoldCurrent(session)
            } else {
                turretModule.onUnmannedIdle(session)
            }
        }
    }

    /** 已接入原生伺服的最大角速度，换算回逻辑层使用的度/游戏 tick。 */
    fun turretRateLimitDegPerTick(vehicle: VehicleEntity): Pair<Float, Float>? {
        val mainId = vehicle.mainTurretRuntime()?.def?.id ?: TurretMountModule.DEFAULT_TURRET_ID
        return turretRateLimitDegPerTick(vehicle, mainId)
    }

    /** 指定炮塔 Id 已接入原生伺服的最大角速度（度/游戏 tick）。 */
    fun turretRateLimitDegPerTick(vehicle: VehicleEntity, turretId: String): Pair<Float, Float>? {
        val session = sessions[vehicle]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return null
        val turretModule = session.turretModule(turretId) ?: return null
        val yaw = Math.toDegrees(turretModule.yawMaxRateRadPerS.toDouble()).toFloat() / 20f
        val pitch = Math.toDegrees(turretModule.pitchMaxRateRadPerS.toDouble()).toFloat() / 20f
        if (!(yaw > 0f) || !(pitch > 0f)) return null
        return yaw to pitch
    }

    /** OP 诊断用：直接给原生伺服写入一个目标角（度），不经过玩家输入；会接通伺服直到释放或被乘员接管。 */
    fun debugSetTurretTarget(
        entity: Entity,
        yawDeg: Float,
        pitchDeg: Float,
        turretId: String = TurretMountModule.DEFAULT_TURRET_ID,
    ): Boolean {
        if (entity.level().isClientSide || !yawDeg.isFinite() || !pitchDeg.isFinite()) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val turretModule = session.turretModule(turretId) ?: return false
        turretModule.setServoTarget(
            session,
            Math.toRadians(yawDeg.toDouble()).toFloat(),
            Math.toRadians(pitchDeg.toDouble()).toFloat(),
            fromDebug = true,
        )
        return true
    }

    /** OP 诊断用：按世界空间偏航/俯仰角（度）与稳像等级驱动炮塔 100 Hz 陀螺稳像前馈。 */
    fun debugSetTurretWorldAim(
        entity: Entity,
        worldYawDeg: Float,
        worldPitchDeg: Float,
        mode: com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType =
            com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.TWO_PLANE,
        turretId: String = TurretMountModule.DEFAULT_TURRET_ID,
    ): Boolean {
        if (entity.level().isClientSide || !worldYawDeg.isFinite() || !worldPitchDeg.isFinite()) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val turretModule = session.turretModule(turretId) ?: return false
        val yawRad = Math.toRadians(worldYawDeg.toDouble())
        val pitchRad = Math.toRadians(worldPitchDeg.toDouble())
        val cosP = kotlin.math.cos(pitchRad)
        // 右手系 +Z 前 / +X 左 / +Y 上，与 TurretFireControl 保持一致：pitch 负为仰角。
        val worldDir = Vec3(
            kotlin.math.sin(yawRad) * cosP,
            -kotlin.math.sin(pitchRad),
            kotlin.math.cos(yawRad) * cosP,
        )
        turretModule.setServoTarget(
            session = session,
            yawRad = turretModule.currentSample.turretYawRad,
            pitchRad = pitchRad.toFloat(),
            fromDebug = true,
            stabilizerMode = mode,
            worldAimDir = worldDir,
        )
        return true
    }

    /** OP 诊断用：释放 `debugSetTurretTarget` 的伺服覆盖，使无自锁炮塔回到关电机+关节阻尼自由态。 */
    fun debugReleaseTurret(entity: Entity, turretId: String = TurretMountModule.DEFAULT_TURRET_ID): Boolean {
        if (entity.level().isClientSide) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val turretModule = session.turretModule(turretId) ?: return false
        turretModule.releaseDebugOverride(session)
        return true
    }

    /** OP 诊断用：运行中修改原生伺服的力矩上限（N·m）和最大角速度（度/秒）。 */
    fun debugTuneServo(
        entity: Entity,
        yawTorqueNm: Float,
        pitchTorqueNm: Float,
        yawRateDegPerS: Float,
        pitchRateDegPerS: Float,
    ): Boolean {
        if (entity.level().isClientSide) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val turretModule = session.mainTurretModule ?: return false
        turretModule.tuneServo(
            session,
            yawTorqueNm,
            pitchTorqueNm,
            Math.toRadians(yawRateDegPerS.toDouble()).toFloat(),
            Math.toRadians(pitchRateDegPerS.toDouble()).toFloat(),
        )
        return true
    }

    /** OP 诊断用：给轮式/履带/船舰/空中载具注入临时驱动指令，便于无乘客服端自动化验收。 */
    fun debugDrive(
        entity: Entity,
        throttle: Double,
        steer: Double,
        brake: Boolean,
        durationTicks: Int,
        vertical: Double = 0.0,
    ): Boolean {
        if (entity.level().isClientSide) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val level = session.ownedLevel ?: return false
        val ground = session.groundModule
        if (ground != null) {
            val jumped = if (ground is WheeledDriveModule && vertical > 0.5) {
                ground.debugJump(session, vertical * 12.0)
            } else {
                false
            }
            return ground.debugDrive(session, level, throttle, steer, brake, durationTicks) || jumped
        }
        val ship = session.shipModule
        if (ship != null) {
            return ship.debugDrive(session, level, throttle, steer, sprint = brake, durationTicks = durationTicks)
        }
        val air = session.airModule ?: return false
        return air.debugDrive(session, level, throttle, steer, vertical, sprint = brake, durationTicks = durationTicks)
    }

    /** OP 诊断用：给空中载具注入 6-DOF 三轴杆量、油门、垂向速度与悬停/微操开关。 */
    fun debugAirFlight(
        entity: Entity,
        throttle: Double,
        pitchStick: Double,
        yawStick: Double,
        rollStick: Double,
        vertical: Double,
        hover: Boolean,
        durationTicks: Int,
    ): Boolean {
        if (entity.level().isClientSide) return false
        val session = sessions[entity]
            ?.takeIf { it.ready && !it.closed && it.attachedNative } ?: return false
        val level = session.ownedLevel ?: return false
        val air = session.airModule ?: return false
        return air.debugAirFlight(
            session = session,
            level = level,
            throttle = throttle,
            pitchStick = pitchStick,
            yawStick = yawStick,
            rollStick = rollStick,
            vertical = vertical,
            hover = hover,
            durationTicks = durationTicks,
        )
    }

    /** 当前没有任何履带运行时发布指令。 */
    fun driveCommand(entity: Entity): TrackedDriveCommand? = null

    internal fun accept(
        entity: Entity,
        value: RigidState,
        render: VehiclePhysicsRenderState? = null,
        timing: VehicleInputTiming? = null,
        receivedNanos: Long = 0,
        worldEpoch: Long = 0L,
        bodyGeneration: Long = 0L,
        physicsUpdate: Long = 0L,
        simulationSeconds: Double = Double.NaN,
        snapshotSequence: Long = 0L,
    ) {
        if (!entity.level().isClientSide) return
        if (render != null) {
            clientRenderTracks.compute(entity.id) { _, existing ->
                val prev = existing?.curr ?: render
                ClientRenderTrack(prev = prev, curr = render)
            }
            val air = render.air
            if (air != null && entity is VehicleEntity) {
                val id = VehicleData.getRegistryId(entity.type)
                if (ShipPhysicsPolicy.admits(id)) {
                    entity.rudderRot = Math.toRadians(air.flapRudder.toDouble()).toFloat()
                    entity.propellerRot = air.rotorPhaseRad
                } else if (AirPhysicsPolicy.admits(id)) {
                    entity.rudderRot = Math.toRadians(air.flapRudder.toDouble()).toFloat()
                    if (AirPhysicsPolicy.isDrone(id)) {
                        // 无人机旋翼每 tick 转速可能超过 π rad，按转速单调累加避免 ±π 折返引起倒转插值。
                        entity.propellerRotO = entity.propellerRot
                        entity.propellerRot = entity.propellerRot + air.rotorRpm.coerceAtLeast(0f) * 2.2f
                    } else if (AirPhysicsPolicy.isHelicopter(id)) {
                        // 直升机主/尾桨转速按 36 rad/s × 0.05 s 单调推进，消除跨 ±π 插值回跳。
                        entity.propellerRotO = entity.propellerRot
                        entity.propellerRot = entity.propellerRot + air.rotorRpm.coerceAtLeast(0f) * 1.8f
                    } else if (AirPhysicsPolicy.isFixedWing(id)) {
                        entity.flap1LRotO = entity.flap1LRot
                        entity.flap1RRotO = entity.flap1RRot
                        entity.flap1L2RotO = entity.flap1L2Rot
                        entity.flap1R2RotO = entity.flap1R2Rot
                        entity.flap2LRotO = entity.flap2LRot
                        entity.flap2RRotO = entity.flap2RRot
                        entity.flap3RotO = entity.flap3Rot
                        entity.flap1LRot = air.flapAileronL
                        entity.flap1RRot = air.flapAileronR
                        entity.flap1L2Rot = air.flapAileronL + air.airbrakeDeg * 0.4f
                        entity.flap1R2Rot = air.flapAileronR + air.airbrakeDeg * 0.4f
                        entity.flap2LRot = air.flapElevatorL
                        entity.flap2RRot = air.flapElevatorR
                        entity.flap3Rot = air.flapRudder
                        entity.planeBreak = air.airbrakeDeg
                        entity.propellerRotO = entity.propellerRot
                        entity.propellerRot = entity.propellerRot + air.rotorRpm.coerceAtLeast(0f) * 2.1f
                    } else {
                        entity.propellerRot = air.rotorPhaseRad
                        if (value.velocity.y.isFinite()) {
                            entity.liftSpeed = (value.velocity.y.toFloat() * 0.5f).coerceIn(-2f, 2f)
                        }
                    }
                }
            }
        }
        if (value.velocity.x.isFinite() && value.velocity.y.isFinite() && value.velocity.z.isFinite()) {
            clientVelocities[entity.id] = value.velocity
        }
    }

    /** 原生根载具不得运行任何旧版 `travel()`/fixedEngine 路径。 */
    fun control(vehicle: VehicleEntity, action: () -> Unit) = Unit

    fun velocityChanged(entity: Entity, old: Vec3, value: Vec3): Boolean = false

    /**
     * 对 Mk42 根刚体施加真实的世界空间线冲量（N·s）。
     * [position] 非空时表示世界空间施力点，会产生绕原生质心的力矩；
     * 为 null 时施加质心冲量。
     */
    fun impulse(entity: Entity, impulse: Vec3, position: Vec3? = null) {
        if (entity.level().isClientSide || !impulse.finite() || impulse.lengthSqr() < 1.0e-18) return
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return
        val ix = impulse.x.toFloat()
        val iy = impulse.y.toFloat()
        val iz = impulse.z.toFloat()
        if (!ix.isFinite() || !iy.isFinite() || !iz.isFinite()) return
        body.submitPhysics("impulse") { native, _ ->
            val jmeImpulse = com.jme3.math.Vector3f(ix, iy, iz)
            if (position == null) {
                native.applyCentralImpulse(jmeImpulse)
            } else {
                val center = native.getPhysicsLocationDp(com.simsilica.mathd.Vec3d())
                val offset = com.jme3.math.Vector3f(
                    (position.x - center.x).toFloat(),
                    (position.y - center.y).toFloat(),
                    (position.z - center.z).toFloat(),
                )
                if (!offset.x.isFinite() || !offset.y.isFinite() || !offset.z.isFinite()) return@submitPhysics
                native.applyImpulse(jmeImpulse, offset)
            }
        }
    }

    /**
     * 对根刚体施加角速度增量（rad/s），等效于瞬时角冲量。刚体会自动唤醒。
     */
    fun angularImpulse(entity: Entity, deltaAngularVelocity: Vec3) {
        if (entity.level().isClientSide || !deltaAngularVelocity.finite()) return
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return
        val dx = deltaAngularVelocity.x.toFloat()
        val dy = deltaAngularVelocity.y.toFloat()
        val dz = deltaAngularVelocity.z.toFloat()
        if (!dx.isFinite() || !dy.isFinite() || !dz.isFinite()) return
        body.submitPhysics("angularImpulse") { native, _ ->
            val current = native.getAngularVelocity(com.jme3.math.Vector3f())
            current.addLocal(dx, dy, dz)
            native.setAngularVelocity(current)
        }
    }

    /**
     * 对根刚体施加标准 SBW 爆炸冲量缩放。当前力指向实体根原点（尚无关节部件），
     * 伤害仍由常规游戏伤害路径负责。
     */
    fun explosion(entity: Entity, center: Vec3, strength: Double) {
        if (entity.level().isClientSide || !center.finite() || !strength.isFinite() || strength <= 0.0) return
        val vehicle = entity as? VehicleEntity ?: return
        val scale = runCatching { vehicle.computed().physics.explosionScale }.getOrDefault(100.0)
        val origin = vehicle.position()
        val direction = center.vectorTo(origin)
        if (direction.lengthSqr() < 1.0e-12) return
        val magnitude = strength * scale
        if (!magnitude.isFinite() || magnitude <= 0.0) return
        // 当前单个刚体用根原点近似车体中心。
        impulse(entity, direction.normalize().scale(magnitude), null)
    }

    /**
     * 沿用弹道公式算出整发后坐冲量。独立滑台已就绪时，把它施加在后坐炮管刚体的
     * 实时世界炮口，由滑台、耳轴和炮塔串链把反作用传给车体；其余路径才回退根刚体。
     */
    @JvmOverloads
    fun fireRecoil(
        entity: Entity,
        gunData: GunData,
        shootVec: Vec3,
        position: Vec3,
        projectileAmount: Int = gunData.get(GunProp.PROJECTILE_AMOUNT),
    ): Boolean {
        if (entity.level().isClientSide || shootVec.lengthSqr() < 1.0e-12) return false
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return false
        val vehicle = entity as? VehicleEntity
        val settings = runCatching { vehicle?.computed()?.physics }.getOrNull() ?: VehiclePhysicsSettings()
        val rawFactor = gunData.get(GunProp.RECOIL_FACTOR).toDouble()
        val ballistics = WeaponBallisticsInput(
            damage = gunData.get(GunProp.DAMAGE),
            explosionDamage = gunData.get(GunProp.EXPLOSION_DAMAGE),
            explosionRadius = gunData.get(GunProp.EXPLOSION_RADIUS),
            velocity = gunData.get(GunProp.VELOCITY),
            projectileAmount = projectileAmount,
            recoilFactor = if (rawFactor >= 0.0) rawFactor else null,
            legacyRecoilForce = gunData.get(GunProp.RECOIL_FORCE).toDouble(),
        )
        val impulseNs = WeaponRecoilFormula.computeShotImpulseNs(
            ballistics,
            WeaponRecoilFormula.resolveVehicleFactor(settings),
        )
        if (!impulseNs.isFinite() || impulseNs <= 0.0) return false
        val recoilDir = shootVec.normalize().scale(-impulseNs)
        if (!recoilDir.finite() || !position.finite()) return false
        if (body.mainTurretModule?.submitRecoilImpulse(body, recoilDir, position) == true) return true
        impulse(entity, recoilDir, position)
        return true
    }

    /** 外部后坐 API；要求驱动滑台时施加于后坐炮管的炮口，否则仍施加于根刚体。 */
    fun applyExternalRecoil(
        entity: Entity,
        direction: Vec3,
        force: Double,
        muzzleWorldPos: Vec3? = null,
        strokeBarrelSlide: Boolean = false,
    ) {
        if (entity.level().isClientSide || !force.isFinite() || force <= 0.0 || direction.lengthSqr() < 1.0e-12) return
        val vehicle = entity as? VehicleEntity ?: return
        val settings = runCatching { vehicle.computed().physics }.getOrDefault(VehiclePhysicsSettings())
        val impulseNs = force * WeaponRecoilFormula.resolveVehicleFactor(settings) *
            WeaponRecoilFormula.LEGACY_RECOIL_SCALE_REFERENCE
        if (!impulseNs.isFinite() || impulseNs <= 0.0) return
        val point = muzzleWorldPos ?: vehicle.boundingBox.center
        val recoilImpulse = direction.normalize().scale(-impulseNs)
        val body = sessions[entity]?.takeIf { it.ready && !it.closed } ?: return
        if (strokeBarrelSlide && body.mainTurretModule?.submitRecoilImpulse(body, recoilImpulse, point) == true) return
        impulse(entity, recoilImpulse, point)
    }

    /** 从保存的实体位姿重建原生刚体；不序列化任何 Bullet 对象。 */
    fun save(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    fun load(entity: Entity, tag: net.minecraft.nbt.CompoundTag) = Unit

    /** 请求摘除 [level] 拥有的全部会话；可安全重复调用。 */
    fun closeVehicles(level: Level): CompletableFuture<Void> {
        if (level.isClientSide) {
            clientRenderTracks.clear()
            clientVelocities.clear()
            inboundSnapshots.clear()
            return CompletableFuture.completedFuture(null)
        }
        if (level !is ServerLevel) return CompletableFuture.completedFuture(null)
        closeVehiclesNow(level)
        return CompletableFuture.completedFuture(null)
    }

    internal fun closeVehiclesNow(level: Level) {
        if (level !is ServerLevel) return
        sessions.entries.removeIf { (_, body) ->
            if (body.ownedLevel === level) {
                body.close()
                true
            } else false
        }
    }

    /** 供实体移除与离开世界事件调用的幂等摘除入口。 */
    fun releaseEntity(entity: Entity) {
        clientRenderTracks.remove(entity.id)
        clientVelocities.remove(entity.id)
        val body = sessions.remove(entity) ?: return
        body.close()
    }

    fun diagnostic(entity: Entity): VehiclePhysicsDiagnostic? =
        sessions[entity]?.diagnostic()

    /** 当前由原生物理会话拥有的已加载服务端实体（诊断/测试用）。 */
    internal fun debugManagedEntities(): List<VehicleEntity> =
        sessions.entries.filter { !it.value.closed }.mapNotNull { it.key as? VehicleEntity }

    /** 仅当原生刚体已确认挂接且样本可用时为 true。 */
    internal fun debugAttached(entity: Entity): Boolean = sessions[entity]?.attachedNative == true

    fun observeStability(entity: Entity, steps: Int) = Unit

    fun stabilityObservation(entity: Entity): VehicleStabilityObservation? = null
}
