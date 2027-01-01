package com.atsuishio.superbwarfare.entity.vehicle.base

import cn.solarmoon.spark_core.api.physicsLevel
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.queueServerWork
import com.atsuishio.superbwarfare.advancement.CriteriaRegister
import com.atsuishio.superbwarfare.annotation.ExcludeBvrSync
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.block.JumpPadBlock
import com.atsuishio.superbwarfare.capability.energy.SyncedEntityEnergyStorage
import com.atsuishio.superbwarfare.capability.energy.VehicleEnergyStorage
import com.atsuishio.superbwarfare.client.animation.AnimationPlayType
import com.atsuishio.superbwarfare.client.animation.entity.VehicleAnimationInstance
import com.atsuishio.superbwarfare.client.lighting.VehicleLightingHandler
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.config.server.SyncConfig
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehiclePropertyModifier
import com.atsuishio.superbwarfare.data.vehicle.subdata.*
import com.atsuishio.superbwarfare.entity.IBvrSyncableEntity
import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.mixin.OBBHitter
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.VehicleModelEntry
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.Companion.ENV_RATE_RECOMPUTE_INTERVAL
import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModifier
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeQueue
import com.atsuishio.superbwarfare.entity.vehicle.model.SyncedBonePose
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleBoneRuntime
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleShootPosBinding
import com.atsuishio.superbwarfare.entity.vehicle.remote.RCOperatorBodyEntity
import com.atsuishio.superbwarfare.entity.vehicle.turret.*
import com.atsuishio.superbwarfare.entity.vehicle.utils.*
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getYRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.releaseHandPayload
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.reloadDecoy
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.tryLoadHandPayload
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.event.GunEventHandler
import com.atsuishio.superbwarfare.event.ManualAircraftControls
import com.atsuishio.superbwarfare.init.*
import com.atsuishio.superbwarfare.inventory.handler.VehicleContainerHandler
import com.atsuishio.superbwarfare.inventory.menu.*
import com.atsuishio.superbwarfare.item.IVehicleInteract
import com.atsuishio.superbwarfare.item.container.ContainerBlockItem
import com.atsuishio.superbwarfare.item.misc.VehicleKeyItem
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.network.message.receive.ClientVehicleItemMessage
import com.atsuishio.superbwarfare.network.message.receive.EntityRelationSyncMessage
import com.atsuishio.superbwarfare.network.message.receive.VehicleShootClientMessage
import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage
import com.atsuishio.superbwarfare.physics.*
import com.atsuishio.superbwarfare.physics.air.HelicopterEngine
import com.atsuishio.superbwarfare.physics.air.hasAircraftGear
import com.atsuishio.superbwarfare.physics.ground.GroundEngine
import com.atsuishio.superbwarfare.physics.ground.GroundRunningSound
import com.atsuishio.superbwarfare.physics.ground.canJump
import com.atsuishio.superbwarfare.physics.towing.TowRegistry
import com.atsuishio.superbwarfare.resource.model.VehicleLODModelReloadListener
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.sound.SpatialSound
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.tools.OBB.Part.*
import com.atsuishio.superbwarfare.tools.VectorTool.lerpGetEntityBoundingBoxCenter
import com.atsuishio.superbwarfare.world.saveddata.TDMSavedData
import com.google.common.collect.ImmutableList
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.mojang.math.Axis
import net.minecraft.ChatFormatting
import net.minecraft.client.CameraType
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Holder
import net.minecraft.core.NonNullList
import net.minecraft.core.particles.ParticleOptions
import net.minecraft.nbt.*
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.network.syncher.EntityDataAccessor
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.server.level.TicketType
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.ContainerHelper
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.*
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.AbstractArrow
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.NameTagItem
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.level.material.PushReaction
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.common.capabilities.Capability
import net.minecraftforge.common.capabilities.ForgeCapabilities
import net.minecraftforge.common.util.FakePlayer
import net.minecraftforge.common.util.LazyOptional
import net.minecraftforge.energy.IEnergyStorage
import net.minecraftforge.entity.IEntityAdditionalSpawnData
import net.minecraftforge.items.ItemHandlerHelper
import net.minecraftforge.network.NetworkHooks
import net.minecraftforge.registries.ForgeRegistries
import org.joml.*
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import java.util.function.Function
import javax.annotation.ParametersAreNonnullByDefault
import kotlin.math.*

open class VehicleEntity(pEntityType: EntityType<*>, pLevel: Level) : Entity(pEntityType, pLevel),
    PhysicsHost, VehiclePropertyModifier, HasCustomInventoryScreen, OBBEntity, BasicGeoVehicleEntity, IBvrSyncableEntity,
    IEntityAdditionalSpawnData {

    override val physicsLevel: PhysicsLevel
        get() = level().physicsLevel

    override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = ConcurrentHashMap()

    /**
     * 载具由 SBW 物理运行时自行管理真实刚体装配，禁止 SparkCore 为实体自动创建
     * 名为 "body" 的默认运动学代理刚体。
     */
    override fun shouldCreateDefaultPhysicsBody(): Boolean = false

    val anim: VehicleAnimationInstance<VehicleEntity>? =
        if (pLevel.isClientSide) VehicleAnimationInstance.create(this) else null

    override fun getAnimationInstance() = anim

    // ----- Client-side model entries -----

    private val modelEntriesValue: List<VehicleModelEntry> by lazy {
        if (!level().isClientSide) return@lazy emptyList()

        val models = VehicleResource.compute(this).getModels()
        models.mapNotNull { pojo ->
            val modelPath = pojo.model ?: return@mapNotNull null
            val texture = pojo.texture ?: return@mapNotNull null
            val distance = pojo.distance
            val bakedModel = if (distance > 0) VehicleLODModelReloadListener.getModel(modelPath)
            else VehicleModelReloadListener.getModel(modelPath)
            val instance = bakedModel?.let { VehicleModelInstance(it) } ?: return@mapNotNull null
            VehicleModelEntry(instance, texture, pojo.emissiveTexture, distance)
        }
    }

    override fun getModelEntries() = modelEntriesValue

    /** Logical-side independent skeleton for authoritative attachment points. */
    val boneRuntime = VehicleBoneRuntime(this)

    // Server-driven parts can carry seats and solid colliders. Never accept client poses for them.
    internal open val movingHullBones: Set<String> get() = emptySet()
    internal open fun tickMovingHull() {}
    internal open fun poseMovingHull(model: com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton, partialTick: Float) {}

    @JvmOverloads
    fun getBoneTransform(name: String, partialTick: Float = 1f): Matrix4d? = boneRuntime.transform(name, partialTick)

    @JvmOverloads
    fun getBonePosition(name: String, partialTick: Float = 1f): Vec3? = boneRuntime.position(name, partialTick)

    @JvmOverloads
    fun getBoneDirection(name: String, partialTick: Float = 1f): Vec3? =
        getBoneTransform(name, partialTick)?.transformDirection(Vector3d(0.0, 0.0, -1.0))
            ?.takeIf { it.isFinite && it.lengthSquared() > 1e-12 }?.let { Vec3(it.x, it.y, it.z).normalize() }

    // ----- Server-side per-tick caches -----

    /** Cached environment cooldown rate, recomputed every [ENV_RATE_RECOMPUTE_INTERVAL] ticks. */
    private var cachedEnvRate: Double = 1.0

    /** Tick on which [cachedEnvRate] was last computed. */
    private var envRateCachedTick: Int = -ENV_RATE_RECOMPUTE_INTERVAL

    /** Cached result of [InventoryTool.hasCreativeAmmoBox] for this vehicle. */
    private var cachedCreativeAmmoBox: Boolean = false

    /**
     * Tick on which [cachedCreativeAmmoBox] was last computed.
     * Initialised to [Int.MIN_VALUE] so the first access always triggers a refresh.
     */
    private var creativeAmmoBoxCacheTick: Int = Int.MIN_VALUE

    private var gunDataMapCache: Map<String, GunData>? = null
    private var gunDataMapWeaponKeys: Set<String>? = null
    /** 服务端上次向 SynchedEntityData 提交过的各武器 NBT 快照，避免空闲载具每 tick 无变化仍强制全表深拷贝广播。 */
    private val lastSyncedGunTags = HashMap<String, CompoundTag?>()
    private var gunDataSyncDirty: Boolean = true
    private var insideServerGunTickBatch: Boolean = false

    /** Set to `true` by [setChanged] when vehicle inventory contents are modified. */
    private var inventoryDirty: Boolean = false

    open var gunDataMap: Map<String, GunData>
        get() {
            // Fast path: cache is valid — no allocations, no computed() call.
            if (gunDataMapCache != null && gunDataMapWeaponKeys != null) {
                return gunDataMapCache!!
            }

            // Slow path: rebuild the weapon map from the weapon keys declared by the vehicle data.
            // Only the key set is needed here — every weapon's baseline DefaultGunData is resolved
            // from the stack itself via GunData.defaultDataId (see VehicleData.weaponDefaultDataId),
            // so no default-data supplier has to be injected.
            val vehicleId = VehicleData.getRegistryId(this.type)
            val weaponKeys = computed().weaponKeys()
            val rawMap = entityData.get(GUN_DATA_MAP)
            val newMap = linkedMapOf<String, GunData>()

            for (key in weaponKeys) {
                val defaultDataId = VehicleData.weaponDefaultDataId(vehicleId, key)
                val existing = rawMap[key]
                if (existing != null) {
                    // Reuse the existing GunData instance so its PMC cache survives. A stack from a
                    // legacy save may not carry the id yet, so stamp it through the GunData write path.
                    if (existing.defaultDataId.get() != defaultDataId) {
                        existing.defaultDataId.set(defaultDataId)
                        existing.save()
                    }
                    newMap[key] = existing
                } else {
                    // First encounter: allocate once, never again for this slot.
                    val stack = ItemStack(ModItems.VEHICLE_GUN.get())
                    GunData.setDefaultDataId(stack, defaultDataId)
                    newMap[key] = GunData.from(stack)
                }
            }

            gunDataMapCache = newMap
            gunDataMapWeaponKeys = weaponKeys
            return newMap
        }
        set(value) {
            val snapshot = value.toMap()
            this.gunDataMapCache = null
            this.gunDataMapWeaponKeys = null
            if (!level().isClientSide) {
                flushGunDataMapSync(snapshot)
            } else {
                this.entityData.set(GUN_DATA_MAP, snapshot)
            }
        }

    private fun flushGunDataMapSync(map: Map<String, GunData>) {
        lastSyncedGunTags.keys.retainAll(map.keys)
        for ((key, gunData) in map) {
            val currentTag = gunData.stack.shareTag
            if (!lastSyncedGunTags.containsKey(key) || lastSyncedGunTags[key] != currentTag) {
                lastSyncedGunTags[key] = currentTag?.copy()
            }
        }
        gunDataSyncDirty = false
        this.entityData.set(GUN_DATA_MAP, map, true)
    }

    private fun syncGunDataMapIfChanged(map: Map<String, GunData>) {
        var changed = gunDataSyncDirty || map.size != lastSyncedGunTags.size
        if (!changed) {
            for ((key, gunData) in map) {
                if (!lastSyncedGunTags.containsKey(key) || lastSyncedGunTags[key] != gunData.stack.shareTag) {
                    changed = true
                    break
                }
            }
        }
        if (changed) {
            flushGunDataMapSync(map)
        }
    }

    open fun getSeat(seatIndex: Int) =
        computed().seats().getOrNull(seatIndex)

    open fun getSeat(passenger: Entity?): SeatInfo? {
        return getSeat(getSeatIndex(passenger))
    }

    /**
     * 获取载具座位上选中的武器
     *
     * @param seatIndex 座位号
     * @return 武器数据
     */
    open fun getGunData(seatIndex: Int): GunData? {
        return getGunData(seatIndex, selectedWeapon.getOrNull(seatIndex) ?: return null)
    }

    /**
     * 获取载具座位上指定编号的武器
     *
     * @param seatIndex   座位号
     * @param weaponIndex 武器号
     * @return 武器数据
     */
    open fun getGunData(seatIndex: Int, weaponIndex: Int): GunData? {
        val seat = getSeat(seatIndex) ?: return null

        val name = seat.weapons().getOrNull(weaponIndex) ?: return null

        return getGunData(name)
    }

    /**
     * 获取载具的乘客座位上指定编号的武器
     *
     * @param passenger   乘客
     * @param weaponIndex 武器号
     * @return 武器数据
     */
    open fun getGunData(passenger: Entity?, weaponIndex: Int) = getGunData(getSeatIndex(passenger), weaponIndex)

    /**
     * 获取载具的乘客座位上选中的武器
     *
     * @param passenger 乘客
     * @return 武器数据
     */
    open fun getGunData(passenger: Entity?) =
        getGunData(passenger, this.getSelectedWeapon(this.getSeatIndex(passenger)))

    /**
     * 根据名称获取武器
     *
     * @param name 武器名称
     * @return 武器数据
     */
    open fun getGunData(name: String) = this.gunDataMap[name]

    open fun getGunName(seatIndex: Int): String? {
        if (seatIndex < 0) return null
        val seat = getSeat(seatIndex) ?: return null

        val weaponIndex = selectedWeapon.getOrNull(seatIndex) ?: return null
        if (weaponIndex < 0) return null

        val weapons = seat.weapons()
        if (weaponIndex >= weapons.size) return null

        return getGunName(seatIndex, weaponIndex)
    }

    open fun getGunName(seatIndex: Int, weaponIndex: Int): String? {
        return getSeat(seatIndex)?.weapons()?.getOrNull(weaponIndex)
    }

    open fun modifyGunData(seatIndex: Int, weaponIndex: Int, consumer: Consumer<GunData>) {
        modifyGunData(getGunName(seatIndex, weaponIndex), consumer)
    }

    open fun modifyGunData(seatIndex: Int, consumer: Consumer<GunData>) {
        modifyGunData(getGunName(seatIndex), consumer)
    }

    open fun modifyGunData(name: String?, consumer: Consumer<GunData>) {
        if (name == null) return

        val map = this.gunDataMap
        val data = map[name] ?: return

        consumer.accept(data)
        data.save()

        if (level().isClientSide) {
            this.entityData.set(GUN_DATA_MAP, map, true)
        } else {
            gunDataSyncDirty = true
            if (!insideServerGunTickBatch) {
                flushGunDataMapSync(map)
            }
        }
    }

    private var obbCache: MutableList<OBB>? = null

    /** 骨骼 OBB 几何最近一次解析时的模型资源代际；`/reload` 后自动重新解析。 */
    private var obbBoneGeneration: Long = Long.MIN_VALUE

    /** 缺失/非法的骨骼 OBB 只按代际告警一次。 */
    private val obbBoneWarned = HashSet<String>()

    /**
     * 客户端骨骼同步：客户端从主模型渲染姿态捕获的「骨骼名 → 局部姿态」。
     *
     * 渲染线程写入、客户端线程读取，故使用并发 Map；值为不可变快照。
     */
    val clientSyncedBones = java.util.concurrent.ConcurrentHashMap<String, SyncedBonePose>()

    /** [clientSyncedBones] 最近一次捕获的游戏 tick；过期后客户端骨架回退到动画姿态。 */
    @Volatile
    var clientSyncedBoneTick: Int = Int.MIN_VALUE

    /** 客户端同步列表经安全过滤后的骨骼名（渲染线程读取，客户端 tick 更新）。 */
    @Volatile
    var clientBoneSyncNames: List<String> = emptyList()

    /** 服务端从客户端网络包接收的最新骨骼姿态；由 [com.atsuishio.superbwarfare.entity.vehicle.model.VehicleBoneSync] 写入。 */
    val serverSyncedBones = HashMap<String, SyncedBonePose>()

    /** [serverSyncedBones] 最近一次更新的游戏 tick；过期后退回动画姿态。 */
    @Volatile
    var serverSyncedBoneTick: Int = Int.MIN_VALUE

    /** Holding a strong reference here prevents premature GC */
    @JvmField
    internal var vehicleDataStrong: VehicleData? = null

    open var obb = listOf<OBBInfo>()
        protected set

    protected var interpolationSteps = 0
    protected var xO = 0.0
    protected var yO = 0.0
    protected var zO = 0.0

    open var roll = 0f
    open var prevRoll = 0f

    // 载具本体四元数朝向（SU(2)）。仅直升机/固定翼（含 TOM6）使用它作为权威状态，
    // xRot/yRot/roll 在每 tick 末从四元数派生，用于 HUD/旧逻辑兼容。
    private val bodyQuat = Quaternionf()
    private val prevBodyQuat = Quaternionf()
    private var bodyQuatInitialized = false
    private var quatPrevPitch = 0f
    private var quatPrevYaw = 0f
    private var quatPrevRoll = 0f
    open var repairCoolDown = maxRepairCoolDown()
    open var hurtWarnCoolDown = 0

    open var crash = false

    /** 盘旋参数四元数：x=centerX, y=centerY, z=centerZ, w=radius */
    open var loiterParams by LOITER_PARAMS

    /** 盘旋功能开关 */
    open var loiterActive by LOITER_ACTIVE

    val supportsLoiter: Boolean
        get() = when (computed().engineType) {
            EngineType.AIRCRAFT, EngineType.TOM6 -> true
            else -> false
        }

    val loiterControlsFlight: Boolean
        get() = loiterActive && supportsLoiter && !VehiclePhysics.isGrounded(this)

    /** Local flight-control memory; client/server entities with the same ID must never share it. */
    internal var aircraftTerrainAvoidanceCache: AircraftTerrainAvoidance.Cache? = null

    /** 便捷访问：盘旋中心 X */
    var loiterCenterX: Double
        get() = loiterParams.x().toDouble()
        set(v) {
            loiterParams = Quaternionf(v.toFloat(), loiterParams.y(), loiterParams.z(), loiterParams.w())
        }

    /** 便捷访问：盘旋中心 Y（高度） */
    var loiterCenterY: Double
        get() = loiterParams.y().toDouble()
        set(v) {
            loiterParams = Quaternionf(loiterParams.x(), v.toFloat(), loiterParams.z(), loiterParams.w())
        }

    /** 便捷访问：盘旋中心 Z */
    var loiterCenterZ: Double
        get() = loiterParams.z().toDouble()
        set(v) {
            loiterParams = Quaternionf(loiterParams.x(), loiterParams.y(), v.toFloat(), loiterParams.w())
        }

    /** 便捷访问：盘旋半径 */
    var loiterRadius: Double
        get() = loiterParams.w().toDouble()
        set(v) {
            loiterParams = Quaternionf(loiterParams.x(), loiterParams.y(), loiterParams.z(), v.toFloat())
        }

    // ===== 多炮塔运行时（main 也是普通炮塔） =====
    private var turretRuntimeCache: List<VehicleTurretRuntime>? = null
    private val physicalTurret: PhysicalTurretMount by lazy(LazyThreadSafetyMode.NONE) {
        PhysicalTurretMount(this)
    }

    /** 炮塔几何的模型派生缓存（按模型资源代际失效）。 */
    private var turretGeometryGeneration: Long = Long.MIN_VALUE
    private val turretGeometryCache = HashMap<TurretInfo, TurretGeometry?>()

    /**
     * 从模型推导炮塔几何：`pivot` 取 `YawBone` 绑定 pivot，`barrelPos` 取 `PitchBone` 与
     * `YawBone` 的 pivot 差值，安装俯仰/横滚取 `YawBone` 的绑定旋转；子炮塔相对父炮塔推导。
     */
    private fun resolveTurretGeometry(info: TurretInfo): TurretGeometry? {
        val generation = boneRuntime.modelGeneration
        if (generation != turretGeometryGeneration) {
            turretGeometryCache.clear()
            turretGeometryGeneration = generation
        }
        if (turretGeometryCache.containsKey(info)) return turretGeometryCache[info]

        val yawBone = info.yawBone.trim()
        val pitchBone = info.pitchBone.trim()
        val yawPivot = if (yawBone.isEmpty()) null else boneRuntime.bindPivotData(yawBone)
        val result = if (yawPivot == null) {
            null
        } else {
            val pitchPivot = if (pitchBone.isEmpty()) null else boneRuntime.bindPivotData(pitchBone)
            val yawRotation = boneRuntime.bindRotationData(yawBone)
            // 子炮塔的 Pivot 是相对父炮塔的：模型里两者都是绝对 pivot，需要做差。
            val parentId = info.parent.trim()
            val parentPivot = if (parentId.isEmpty()) {
                null
            } else {
                val parent = computed().turrets.firstOrNull { it.id.trim() == parentId }
                val parentYawBone = parent?.yawBone?.trim()
                if (parentYawBone.isNullOrEmpty()) null else boneRuntime.bindPivotData(parentYawBone)
            }
            TurretGeometry(
                pivot = if (parentPivot == null) yawPivot else yawPivot.subtract(parentPivot),
                barrelPos = pitchPivot?.subtract(yawPivot),
                mountPitch = yawRotation?.let { (-Math.toDegrees(it.x)).toFloat() } ?: 0f,
                mountRoll = yawRotation?.let { (-Math.toDegrees(it.z)).toFloat() } ?: 0f
            )
        }
        turretGeometryCache[info] = result
        return result
    }

    /** 额外炮塔（数据 Turrets 中除 main 外的条目）；main 走旧字段 */
    open val turrets: List<VehicleTurretRuntime>
        get() {
            turretRuntimeCache?.let { return it }
            val list = ArrayList<VehicleTurretRuntime>()
            for (info in computed().turrets) {
                val id = info.id.trim()
                if (id.isEmpty()) continue
                if (list.any { it.def.id == id }) continue
                val runtime = VehicleTurretRuntime(info) {
                    resolveTurretGeometry(it) ?: TurretGeometry(Vec3.ZERO, null, 0f, 0f)
                }
                list.add(runtime)
            }
            turretRuntimeCache = list
            return list
        }

    open fun getTurret(index: Int): VehicleTurretRuntime? = turrets.getOrNull(index)

    open fun getTurretId(index: Int): String? = getTurret(index)?.def?.id

    open fun getTurretYaw(index: Int): Float = getTurret(index)?.yaw ?: 0f

    /**
     * 炮塔相对车体的 yaw：沿 [TurretInfo.Parent] 链累加父炮塔的 yaw。
     *
     * 子炮塔的运行时 yaw 是相对父炮塔的，HUD/罗盘等需要车体基准时应使用这个值。
     */
    open fun getTurretBodyYaw(turret: VehicleTurretRuntime, partialTicks: Float): Float {
        if (computed().physics.joints.isNotEmpty()) {
            val relative = Matrix4d(getVehicleTransformWithCustomPitch(partialTicks)).invert()
                .mul(getTurretTransformById(turret.def.id, partialTicks))
            return Math.toDegrees(Math.atan2(relative.m20(), relative.m22())).toFloat()
        }
        var yaw = Mth.lerp(partialTicks, turret.yawO, turret.yaw)
        val visited = HashSet<String>()
        var parentId = turret.def.parent.trim()
        while (parentId.isNotEmpty() && visited.add(parentId)) {
            val parent = turretRuntime(parentId) ?: break
            yaw += Mth.lerp(partialTicks, parent.yawO, parent.yaw)
            parentId = parent.def.parent.trim()
        }
        return Mth.wrapDegrees(yaw)
    }

    open fun setTurretYaw(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.yaw = value
    }

    open fun getTurretPitch(index: Int): Float = getTurret(index)?.pitch ?: 0f

    open fun setTurretPitch(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.pitch = value
    }

    open fun getTurretYawO(index: Int): Float = getTurret(index)?.yawO ?: 0f

    /** 渲染/脚本用插值角度（物理托管炮塔优先返回 60 Hz 物理权威角，保证 fh_77bw.js 等脚本与物理炮管严丝合缝） */
    open fun getTurretYaw(index: Int, partialTicks: Float): Float {
        val turret = getTurret(index) ?: return 0f
        VehiclePhysics.articulationState(this, turret.def.id, partialTicks)?.let {
            return Math.toDegrees(it.turretYawRad.toDouble()).toFloat()
        }
        return Mth.lerp(partialTicks, turret.yawO, turret.yaw)
    }

    open fun getTurretPitch(index: Int, partialTicks: Float): Float {
        val turret = getTurret(index) ?: return 0f
        VehiclePhysics.articulationState(this, turret.def.id, partialTicks)?.let {
            return Math.toDegrees(it.barrelPitchRad.toDouble()).toFloat()
        }
        return Mth.lerp(partialTicks, turret.pitchO, turret.pitch)
    }

    open fun setTurretYawO(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.yawO = value
    }

    open fun getTurretPitchO(index: Int): Float = getTurret(index)?.pitchO ?: 0f

    open fun setTurretPitchO(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.pitchO = value
    }

    open fun turretRuntime(id: String?): VehicleTurretRuntime? =
        if (id.isNullOrBlank()) null else turrets.firstOrNull { it.def.id == id }

    /** 该座位是否配置了第三人称视角定位骨（用于决定第三人称是否鼠标直接控制炮塔） */
    open fun seatHasThirdPersonBone(seatIndex: Int): Boolean {
        if (seatIndex < 0) return false
        val position = computed().seats().getOrNull(seatIndex)
            ?.cameraPos?.thirdPersonPosition
        return !position.isNullOrBlank()
    }

    open fun turretIds(): List<String> = turrets.map { it.def.id }

    /** 该座位同时控制的炮塔 Id；旧数据无 Turrets 时退回 TurretControllerIndex -> main */
    open fun controlledTurretIds(seatIndex: Int): List<String> {
        val seat = getSeat(seatIndex)
        val explicit = seat?.turrets()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (explicit.isNotEmpty()) {
            return explicit.filter { id -> turretRuntime(id) != null }
        }
        return emptyList()
    }

    open fun controlledTurrets(seatIndex: Int): List<VehicleTurretRuntime> =
        controlledTurretIds(seatIndex).mapNotNull { turretRuntime(it) }

    /** 该座位控制的第一个炮塔（HUD/脚本用，避免依赖 primary/main 座位索引） */
    open fun firstControlledTurret(seatIndex: Int): VehicleTurretRuntime? =
        controlledTurrets(seatIndex).firstOrNull()

    open fun controlsAnyTurret(seatIndex: Int): Boolean =
        controlledTurretIds(seatIndex).isNotEmpty()

    /** 主物理炮塔运行时：优先取 id="main"，否则取首个炮塔。 */
    open fun mainTurretRuntime(): VehicleTurretRuntime? =
        turretRuntime("main") ?: turrets.firstOrNull()

    /** 主物理炮塔 Id，无炮塔时返回 null。 */
    open fun mainTurretIdOrNull(): String? = mainTurretRuntime()?.def?.id

    /** 判断某座位是否控制指定炮塔 Id。 */
    open fun seatControlsTurret(seatIndex: Int, turretId: String): Boolean =
        seatIndex >= 0 && controlledTurretIds(seatIndex).contains(turretId)

    /** 解析指定炮塔定义的炮管枢轴（相对炮塔枢轴）。 */
    open fun resolvedTurretBarrelPos(def: TurretInfo): Vec3 =
        turretRuntime(def.id)?.barrelPos ?: Vec3.ZERO

    /** 客户端：把鼠标增量分发给该额外炮塔的直接输入 */
    open fun addTurretDirectInput(id: String, yawDeg: Float, pitchDeg: Float) {
        if (!yawDeg.isFinite() || !pitchDeg.isFinite()) return
        val turret = turretRuntime(id) ?: return
        turret.directYawInput += yawDeg
        turret.directPitchInput += pitchDeg
    }

    /** 客户端：按当前相机屏幕轴把额外炮塔 aim 转向，生成新的绝对 yaw/pitch。 */
    open fun applyTurretDirectInput(turret: VehicleTurretRuntime) {
        if (turret.damaged) {
            turret.directAimInitialized = false
            turret.directInputHeld = false
            turret.directYawInput = 0f
            turret.directPitchInput = 0f
            turret.directYawVelocity = 0f
            turret.directPitchVelocity = 0f
            turret.directCoast = null
            turret.directPreviousRotation = null
            return
        }
        if (!turret.yaw.isFinite() || !turret.pitch.isFinite()) {
            turret.yaw = turret.initialYaw
            turret.pitch = turret.initialPitch
            turret.directYawVelocity = 0f
            turret.directPitchVelocity = 0f
            turret.directCoast = null
            turret.directPreviousRotation = null
            turret.directAimInitialized = false
        }
        if (!turret.directYawInput.isFinite() || !turret.directPitchInput.isFinite()) {
            turret.directYawInput = 0f
            turret.directPitchInput = 0f
            turret.directAimInitialized = false
        }
        // 单 tick 鼠标增量限制在 (-180,180)，否则高灵敏度下一次移动超过半圈时，
        // 方向向量/最短角差会把“向左”解成“向右”。
        val tracking = if (isAerialVehicle) ClientEventHandler.nacelleTrackingDirection(this) else null
        val yawInput = if (tracking == null) Mth.clamp(turret.directYawInput, -179f, 179f) else 0f
        val pitchInput = if (tracking == null) Mth.clamp(turret.directPitchInput, -89f, 89f) else 0f
        turret.directYawInput = 0f
        turret.directPitchInput = 0f

        // 普通四旋翼无人机单轴稳像云台：仅接受纯标量俯仰增量，彻底切断相机 upVector 正反馈闭环。
        if (computed().engineType == EngineType.DRONE) {
            val (minPitch, maxPitch) = turretPitchRangeFor(turret)
            val maxPitchStep = (turretPitchSpeedFor(turret) * 2.5f).coerceAtLeast(15f)
            val clampedDelta = Mth.clamp(pitchInput, -maxPitchStep, maxPitchStep)
            turret.yaw = 0f
            turret.pitch = Mth.clamp(turret.pitch + clampedDelta, minPitch, maxPitch)
            turret.servoTargetYaw = 0f
            turret.servoTargetPitch = turret.pitch
            turret.servoTargetActive = true
            turret.worldAimDir = null
            turret.directYawVelocity = 0f
            turret.directPitchVelocity = 0f
            turret.directAimInitialized = true
            return
        }
        val hasInput = yawInput != 0f || pitchInput != 0f
        val released = !hasInput && turret.directInputHeld
        turret.directInputHeld = hasInput
        turret.directCoast = null
        if (released) turret.directAimAccumYaw = 0f

        val stabilizer = stabilizerTypeFor(turret)
        val hasYawStab = stabilizer == StabilizerType.TWO_PLANE
        val hasPitchStab = stabilizer == StabilizerType.TWO_PLANE ||
            stabilizer == StabilizerType.VERTICAL

        val hullRot = Matrix4d(getTurretMountTransformById(turret.def.id, 1f))
        hullRot.setTranslation(0.0, 0.0, 0.0)
        val hullUp = hullRot.transformDirection(Vector3d(0.0, 1.0, 0.0))

        val physicalPose = physicalTurret.poseFor(turret)
        val solved = physicalPose?.state
        val (yawMin, yawMax) = turretYawRangeFor(turret)
        val (pitchMin, pitchMax) = turretPitchRangeFor(turret)
        val continuousYaw = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.isContinuousYaw(yawMin, yawMax)

        // 物理托管主炮塔（决策 A3）：以物理权威实测角作为当前炮管参考基准，1P 视角死锁物理炮管，绝不抢跑穿墙。
        val actualYaw = if (solved != null) {
            Math.toDegrees(solved.turretYawRad.toDouble()).toFloat()
        } else {
            turret.yaw
        }
        val actualPitch = if (solved != null) {
            Math.toDegrees(solved.barrelPitchRad.toDouble()).toFloat().coerceIn(pitchMin, pitchMax)
        } else {
            turret.pitch
        }

        // 稳像坐标系传承：
        // - TWO_PLANE：directAimRotation 锁定在世界系，天然双向稳像；
        // - VERTICAL：偏航随车体旋转，俯仰保留世界仰角；
        // - NONE：双轴随车体整转。
        if (tracking != null) {
            // 吊舱随载具移动，每 tick 重新计算目标在炮塔坐标系中的方向，沿用下方的限位和转速。
            val (yaw, pitch) = TurretFireControl.worldDirectionToLocalAngles(
                Vector3d(tracking.x, tracking.y, tracking.z), Matrix4d(hullRot).invert(), actualYaw
            )
            turret.directAimRotation.set(DirectAimMath.aimRotation(hullRot, yaw, pitch))
            turret.directTargetAngles = DirectAimMath.Angles(yaw, pitch)
            turret.directAimInitialized = true
        } else if (turret.directAimInitialized) {
            val previousHull = turret.directPreviousRotation
            if (previousHull != null && !hasYawStab) {
                if (!hasPitchStab) {
                    DirectAimMath.followMount(turret.directAimRotation, previousHull, hullRot)
                } else {
                    val prevAimWorld = turret.directAimRotation.transform(Vector3d(0.0, 0.0, 1.0))
                    val targetWorldY = prevAimWorld.y.coerceIn(-1.0, 1.0)
                    val keptYaw = turret.directTargetAngles.yaw
                    val yawRad = Math.toRadians(keptYaw.toDouble())
                    val fwd = hullRot.transformDirection(Vector3d(sin(yawRad), 0.0, cos(yawRad)))
                    val r = hypot(fwd.y, hullUp.y)
                    val nextPitch = if (r > 1.0e-4) {
                        val phi = atan2(fwd.y, hullUp.y)
                        val pitchRad = phi - asin((targetWorldY / r).coerceIn(-1.0, 1.0))
                        Math.toDegrees(pitchRad).toFloat().coerceIn(pitchMin, pitchMax)
                    } else {
                        turret.directTargetAngles.pitch
                    }
                    turret.directAimRotation.set(DirectAimMath.aimRotation(hullRot, keptYaw, nextPitch))
                    turret.directTargetAngles = DirectAimMath.Angles(keptYaw, nextPitch)
                }
            }
        } else {
            // 完整 yaw/pitch 姿态保留极点处的 right/up，不从平行的 up/forward 重建。
            turret.directAimRotation.set(DirectAimMath.aimRotation(hullRot, actualYaw, actualPitch))
            turret.directTargetAngles = DirectAimMath.Angles(actualYaw, actualPitch)
            turret.directAimInitialized = true
        }

        // 飞行器用相机屏幕轴，避免倒飞/大滚转时鼠标轴错乱；地面载具坚持车体上方向，
        // 否则第一人称抬头/低头时绕倾斜的相机 up 旋转会把水平鼠标输入变成炮塔自旋。
        val useCameraFrame = isAerialVehicle
        var inputUp = hullUp
        var inputRight: Vector3d? = null
        if (useCameraFrame) {
            val camera = mc.gameRenderer.mainCamera
            val camUp = camera.upVector
            if (camUp.lengthSquared() > 1.0E-8f) {
                inputUp = Vector3d(camUp.x.toDouble(), camUp.y.toDouble(), camUp.z.toDouble()).normalize()
            }
            val camRight = camera.leftVector
            if (camRight.lengthSquared() > 1.0E-8f) {
                inputRight = Vector3d(camRight.x.toDouble(), camRight.y.toDouble(), camRight.z.toDouble()).normalize()
            }
        }

        var yawSpeed = turretYawSpeedFor(turret)
        var pitchSpeed = turretPitchSpeedFor(turret)
        if (turret.damaged) {
            yawSpeed *= 0.2f
            pitchSpeed *= 0.2f
        }
        physicalTurret.rateLimitDegPerTick(turret)?.let { physicalRates ->
            yawSpeed = minOf(yawSpeed, physicalRates.first)
            pitchSpeed = minOf(pitchSpeed, physicalRates.second)
        }

        val target = DirectAimMath.applyInput(
            turret.directAimRotation, hullRot, DirectAimMath.Angles(actualYaw, actualPitch),
            yawInput, pitchInput, inputUp, useCameraFrame,
            DirectAimMath.Limits(yawMin, yawMax, pitchMin, pitchMax), inputRight, turret.directTargetAngles,
            maxCameraStep = hypot(yawSpeed.toDouble(), pitchSpeed.toDouble()).toFloat()
        )
        var targetYaw = target.angles.yaw
        var targetPitch = target.angles.pitch

        if (solved != null) {
            // 地面炮塔快速反推时消除上次甩动积压；极点附近保持原有姿态分支。
            if (hasInput && !useCameraFrame && VehiclePhysics.hasGroundDrive(this) &&
                kotlin.math.abs(targetPitch) < 88f && kotlin.math.abs(actualPitch) < 88f) {
                targetYaw = DirectAimMath.unwindReversal(targetYaw, actualYaw, -yawInput,
                    turret.directYawVelocity, yawSpeed, continuousYaw).coerceIn(yawMin, yawMax)
                targetPitch = DirectAimMath.unwindReversal(targetPitch, actualPitch, pitchInput,
                    turret.directPitchVelocity, pitchSpeed, false).coerceIn(pitchMin, pitchMax)
            }
            // 撞墙仅截断受阻同侧的超前目标，反方向立即放行。
            if (solved.turretBlockedDirection != 0) {
                targetYaw = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.clampBlockedCommandAngle(
                    targetYaw,
                    actualYaw,
                    solved.turretBlockedDirection,
                    continuousYaw,
                    maxAdvanceDeg = 0.5f,
                )
            }
            if (solved.barrelBlockedDirection != 0) {
                targetPitch = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.clampBlockedCommandAngle(
                    targetPitch,
                    actualPitch,
                    solved.barrelBlockedDirection,
                    continuous = false,
                    maxAdvanceDeg = 0.5f,
                ).coerceIn(pitchMin, pitchMax)
            }
            if (targetYaw != target.angles.yaw || targetPitch != target.angles.pitch) {
                turret.directAimRotation.set(DirectAimMath.aimRotation(hullRot, targetYaw, targetPitch))
            }
        }

        // 保留持久化目标方向（松开鼠标绝不蒸发未追完的目标，让炮塔匀速无过冲追至终点停准）
        turret.directTargetAngles = DirectAimMath.Angles(targetYaw, targetPitch)
        turret.servoTargetYaw = targetYaw
        turret.servoTargetPitch = targetPitch
        turret.servoTargetActive = true
        val aimWorld = turret.directAimRotation.transform(Vector3d(0.0, 0.0, 1.0))
        turret.worldAimDir = if (aimWorld.lengthSquared() > 1.0e-10) {
            aimWorld.normalize()
            Vec3(aimWorld.x, aimWorld.y, aimWorld.z)
        } else {
            null
        }

        if (solved != null) {
            // 物理托管主炮塔：逻辑角紧贴 60 Hz 物理权威实测角，1P 视角/炮管/碰撞箱同源无滞后。
            turret.yaw = actualYaw
            turret.pitch = actualPitch
            turret.directYawVelocity = -yawInput
            turret.directPitchVelocity = pitchInput
        } else {
            // 非物理副炮塔/未入物理载具：按固定最大角速度匀速直追持久化目标，零过冲、无滑行回弹。
            val safeDeltaY = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.safeYawDelta(
                turret.yaw, targetYaw, yawMin, yawMax, continuousYaw
            )
            val stepY = Mth.clamp(safeDeltaY, -yawSpeed, yawSpeed)
            val stepP = Mth.clamp(targetPitch - turret.pitch, -pitchSpeed, pitchSpeed)
            turret.yaw += stepY
            turret.pitch += stepP
            turret.directYawVelocity = stepY
            turret.directPitchVelocity = stepP
            clampTurretRuntime(turret)
        }
        turret.directPreviousRotation = Matrix4d(hullRot)
    }

    private fun rawTargetYawOr(local: Vector3d, fallback: Float): Float {
        val horizontal = hypot(local.x, local.z)
        return if (horizontal > 1.0E-4) atan2(local.x, local.z).let { Math.toDegrees(it).toFloat() } else fallback
    }

    fun stabilizerTypeFor(turret: VehicleTurretRuntime): StabilizerType {
        val id = VehicleData.getRegistryId(type)
        return com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.resolveStabilizerType(
            id, computed().engineType, turret.def
        )
    }


    // ===== 新运行时对旧载具特殊行为的兼容钩子（main 复用旧 override/自定义角度） =====

    /** 控制该炮塔的座位（按显式 Turrets 列表）；没有返回 -1 */
    open fun turretControllerSeat(turretId: String): Int {
        val seats = computed().seats()
        for (index in seats.indices) {
            if (controlledTurretIds(index).contains(turretId)) return index
        }
        return -1
    }

    open fun turretControllerSeatFor(index: Int): Int =
        turretControllerSeat(getTurretId(index) ?: "")

    /** 该炮塔当前是否由活体乘员（非纯飞行员占位、未毁伤且非残骸）握持控制。 */
    internal fun hasActiveTurretController(turret: VehicleTurretRuntime): Boolean {
        if (isWreck || turret.damaged) return false
        val id = turret.def.id
        val candidates = computed().seats().indices.filter { seatIndex ->
            controlledTurretIds(seatIndex).contains(id)
        }
        val controllerSeat = candidates.firstOrNull { getNthEntity(it) is Player }
            ?: candidates.firstOrNull { getNthEntity(it) != null }
            ?: return false
        val controllerIsPilot = !isDroneEngine && controllerSeat == 0 && isAerialVehicle && !pilotCanControlTurrets
        return !controllerIsPilot
    }

    open fun turretYawRangeFor(turret: VehicleTurretRuntime): Pair<Float, Float> {
        var low = turret.minYaw
        var high = turret.maxYaw

        // 座位显式 MinYaw/MaxYaw 作为炮塔相对座位朝向的限位
        val seatIndex = turretControllerSeat(turret.def.id)
        val seat = computed().seats().getOrNull(seatIndex)
        if (seat != null && (seat.minYaw > -514f || seat.maxYaw < 514f) &&
            getSeatMount(seat) == null
        ) {
            val controller = getNthEntity(seatIndex)
            if (controller != null) {
                val centerDir = getTransformDirection(1f, controller)
                val hullRot = if (computed().physics.joints.isEmpty()) Matrix4d(getVehicleTransformWithCustomPitch(1f))
                    else getTurretMountTransformById(turret.def.id, 1f)
                hullRot.setTranslation(0.0, 0.0, 0.0)
                val invHull = Matrix4d(hullRot).invert()
                val local = invHull.transformDirection(Vector3d(centerDir.x, centerDir.y, centerDir.z))
                val horizontal = Math.sqrt(local.x * local.x + local.z * local.z)
                if (horizontal > 1.0E-4) {
                    val centerYaw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
                    val turn = 360f * Math.round((turret.yaw - centerYaw) / 360f)
                    val seatLow = centerYaw - seat.maxYaw + turn
                    val seatHigh = centerYaw - seat.minYaw + turn
                    if (low <= high) {
                        val lo = maxOf(low, seatLow)
                        val hi = minOf(high, seatHigh)
                        if (lo <= hi) {
                            low = lo
                            high = hi
                        }
                    }
                }
            }
        }
        if (!low.isFinite() || !high.isFinite() || low > high) {
            return turret.minYaw to turret.maxYaw
        }
        return low to high
    }

    open fun turretPitchRangeFor(turret: VehicleTurretRuntime): Pair<Float, Float> {
        var low = turret.minPitch
        var high = turret.maxPitch
        val customMin = if (turret === getTurret(0)) customTurretMinPitch else 0f
        val customMax = if (turret === getTurret(0)) customTurretMaxPitch else 0f
        if (customMax != 0f || customMin != 0f) {
            low += customMax
            high -= customMin
        }

        // 座位 Pitch 限制（-seat.maxPitch .. -seat.minPitch）与数据范围取交集
        val seat = computed().seats().getOrNull(turretControllerSeat(turret.def.id))
        if (seat != null && (seat.minPitch > -90f || seat.maxPitch < 90f) &&
            getSeatMount(seat) == null
        ) {
            // 统一使用 getTurretPitch(0) 状态约定：正=低头，座位范围取 [-maxPitch, -minPitch]
            val seatLow = -seat.maxPitch + customMax
            val seatHigh = -seat.minPitch - customMin
            if (low <= high) {
                val lo = maxOf(low, seatLow)
                val hi = minOf(high, seatHigh)
                if (lo <= hi) {
                    low = lo
                    high = hi
                }
            }
        }
        if (!low.isFinite() || !high.isFinite() || low > high) {
            return turret.minPitch to turret.maxPitch
        }
        return low to high
    }

    open fun turretYawSpeedFor(turret: VehicleTurretRuntime): Float = turret.yawSpeed

    open fun turretPitchSpeedFor(turret: VehicleTurretRuntime): Float = turret.pitchSpeed

    open fun clampTurretRuntime(turret: VehicleTurretRuntime) {
        if (!turret.yaw.isFinite() || !turret.pitch.isFinite()) {
            turret.yaw = turret.initialYaw
            turret.pitch = turret.initialPitch
            turret.directYawVelocity = 0f
            turret.directPitchVelocity = 0f
            turret.directCoast = null
            turret.directPreviousRotation = null
            turret.directAimInitialized = false
        }
        val (minYaw, maxYaw) = turretYawRangeFor(turret)
        val (minPitch, maxPitch) = turretPitchRangeFor(turret)
        turret.yaw = Mth.clamp(turret.yaw, minYaw, maxYaw)
        turret.pitch = Mth.clamp(turret.pitch, minPitch, maxPitch)
    }

    /** 服务端：接收客户端直接控制的额外炮塔目标角与世界瞄准方向，严格限位与防风积后立即推送 60 Hz 物理伺服。 */
    open fun applyDirectTurretRequest(
        turretId: String,
        active: Boolean,
        yRot: Float,
        xRot: Float,
        worldAimX: Float = Float.NaN,
        worldAimY: Float = Float.NaN,
        worldAimZ: Float = Float.NaN,
    ) {
        val turret = turretRuntime(turretId) ?: return
        if (!active) {
            turret.directActive = false
            return
        }
        // 非法包不能让 directActive 卡在 true（否则服务端会永远跳过视线跟随）
        if (isWreck || !yRot.isFinite() || !xRot.isFinite() || Math.abs(yRot) > 100000f || Math.abs(xRot) > 100000f) {
            turret.directActive = false
            return
        }
        turret.directActive = true
        val (yawMin, yawMax) = turretYawRangeFor(turret)
        val (pitchMin, pitchMax) = turretPitchRangeFor(turret)
        val continuousYaw = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.isContinuousYaw(yawMin, yawMax)

        val validWorldAim = worldAimX.isFinite() && worldAimY.isFinite() && worldAimZ.isFinite() &&
            (worldAimX * worldAimX + worldAimY * worldAimY + worldAimZ * worldAimZ) > 1.0e-6f
        val parsedWorldAim = if (validWorldAim) {
            Vec3(worldAimX.toDouble(), worldAimY.toDouble(), worldAimZ.toDouble()).normalize()
        } else {
            null
        }

        if (physicalTurret.aim(turret, yRot, xRot, parsedWorldAim)) {
            return
        }

        // 非物理副炮塔或未组装物理体：按物理/配置限速匀速步进（保留 1.35× 网络抖动容差，杜绝瞬间跳变）
        var maxYawStep = turretYawSpeedFor(turret) * 1.35f
        var maxPitchStep = turretPitchSpeedFor(turret) * 1.35f
        if (turret.damaged) {
            maxYawStep *= 0.2f
            maxPitchStep *= 0.2f
        }
        physicalTurret.rateLimitDegPerTick(turret)?.let { physicalRates ->
            maxYawStep = minOf(maxYawStep, physicalRates.first * 1.35f)
            maxPitchStep = minOf(maxPitchStep, physicalRates.second * 1.35f)
        }
        val yawStep = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.safeYawDelta(
            turret.yaw, yRot, yawMin, yawMax, continuousYaw
        ).coerceIn(-maxYawStep, maxYawStep)
        val clampedTargetPitch = xRot.coerceIn(pitchMin, pitchMax)
        val pitchStep = (clampedTargetPitch - turret.pitch).coerceIn(-maxPitchStep, maxPitchStep)

        turret.yaw += yawStep
        turret.pitch += pitchStep
        turret.servoTargetYaw = turret.yaw
        turret.servoTargetPitch = turret.pitch
        turret.servoTargetActive = false
        turret.worldAimDir = parsedWorldAim
        clampTurretRuntime(turret)

        physicalTurret.syncTarget(turret)
    }

    /** 额外炮塔每 tick 更新：服务端按控制座位视线/自动瞄准，客户端消费同步角。 */
    open fun tickTurrets() {
        if (turrets.isEmpty()) return
        if (level().isClientSide) {
            val mounts = VehiclePhysics.clientPose(this)?.render?.mounts
            val states = turretStates
            val local = mc.player
            val seatIndex = if (local == null) -1 else getSeatIndex(local)
            val freeCam = local != null && ClientEventHandler.isFreeCam(local)
            val directMode = mc.options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle ||
                    seatHasThirdPersonBone(seatIndex) || computed().engineType == EngineType.DRONE
            val canDirect = (directMode || freeCam) && local != null
            val pilotSeat = !isDroneEngine && seatIndex == 0 && isAerialVehicle && !pilotCanControlTurrets
            val nacelleControl = local != null && ClientEventHandler.isNacelleControl(local)
            val controlled = if (seatIndex < 0 || (pilotSeat && !nacelleControl)) emptyList() else controlledTurrets(seatIndex)
            for (turret in turrets) {
                val mount = mounts?.get(turret.def.id)
                val isLocalDirect = canDirect && controlled.any { it.def.id == turret.def.id }
                if (isLocalDirect) {
                    if (freeCam) {
                        // 按住自由视角（C）：冻结玩家鼠标输入，仅保留稳像维持原目标方向，绝不被自由视角带偏炮塔
                        turret.directYawInput = 0f
                        turret.directPitchInput = 0f
                        if (turret.directAimInitialized) {
                            applyTurretDirectInput(turret)
                        }
                    } else {
                        applyTurretDirectInput(turret)
                    }
                    // 直接控制只同步健康/燃烧状态，不回写客户端预测角度。
                    if (states.contains(turret.def.id, 10)) {
                        val tag = states.getCompound(turret.def.id)
                        val syncedHealth = tag.getFloat("Health")
                        if (syncedHealth.isFinite()) {
                            turret.health = syncedHealth.coerceAtLeast(0f)
                            turret.damaged = turret.health <= 0f
                        }
                        if (tag.contains("Burned")) turret.burned = tag.getBoolean("Burned")
                        if (tag.contains("BurnTimer")) turret.burnTimer = tag.getInt("BurnTimer")
                    }
                    // 本地直接输入只产生瞄准目标，物理主炮塔的显示角始终取服务端实测回写。
                    if (states.contains(turret.def.id, 10)) {
                        physicalTurret.adoptClientSyncedAngles(turret, states.getCompound(turret.def.id), mount)
                    }
                    // 决策 A3：非自由视角且非无人机时，1P/开镜玩家朝向严格锁死在物理炮管朝向上，受阻时同步卡停绝不可穿墙。
                    if (!freeCam && computed().engineType != EngineType.DRONE &&
                        (mc.options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle)
                    ) {
                        syncLocalPlayerViewToTurret(turret)
                    }
                } else {
                    turret.directAimInitialized = false
                    turret.directInputHeld = false
                    turret.directYawInput = 0f
                    turret.directPitchInput = 0f
                    turret.servoTargetActive = false
                    turret.worldAimDir = null
                    if (states.contains(turret.def.id, 10)) {
                        val tag = states.getCompound(turret.def.id)
                        val sy = mount?.turretYawRad?.times(Mth.RAD_TO_DEG) ?: tag.getFloat("Yaw")
                        val sp = mount?.barrelPitchRad?.times(Mth.RAD_TO_DEG) ?: tag.getFloat("Pitch")
                        if (sy.isFinite() && sp.isFinite()) {
                            turret.syncedYaw = sy
                            turret.syncedPitch = sp
                            turret.yaw = turret.yawO + Mth.wrapDegrees(turret.syncedYaw - turret.yawO)
                            turret.pitch = turret.pitchO + Mth.wrapDegrees(turret.syncedPitch - turret.pitchO)
                            val syncedHealth = tag.getFloat("Health")
                            if (syncedHealth.isFinite()) {
                                turret.health = syncedHealth.coerceAtLeast(0f)
                                turret.damaged = turret.health <= 0f
                            }
                            if (tag.contains("Burned")) turret.burned = tag.getBoolean("Burned")
                            if (tag.contains("BurnTimer")) turret.burnTimer = tag.getInt("BurnTimer")
                            clampTurretRuntime(turret)
                            physicalTurret.adoptClientSyncedRecoil(turret, tag, mount)
                        }
                    }
                }
                val diffY = Mth.wrapDegrees(turret.yaw - turret.yawO)
                val diffX = turret.pitch - turret.pitchO
                // 客户端也要维护乘客武器站补偿（该值不随网络同步）
                if (Math.abs(diffY) > 0.5f || Math.abs(diffX) > 0.5f) {
                    turretTurnSoundById(turret, diffX, diffY)
                }
            }
            return
        }

        val output = CompoundTag()
        var changed = false
        for (turret in turrets) {
            val id = turret.def.id
            // 原生解算角是权威值：每个服务端 tick 先写回主炮塔状态，使后续逻辑、
            // 炮口/OBB 以及下发给客户端的 TURRET_STATES 都与真实刚体同源。
            physicalTurret.adoptServerSolvedAngles(turret)
            val controllerSeat = run {
                val candidates = computed().seats().indices.filter { seatIndex ->
                    controlledTurretIds(seatIndex).contains(id)
                }
                // 优先在线玩家，其次非空乘员，避免 AI/空座位挡住真正的玩家控制器
                candidates.firstOrNull { getNthEntity(it) is Player }
                    ?: candidates.firstOrNull { getNthEntity(it) != null }
                    ?: -1
            }
            val controller = if (controllerSeat >= 0) getNthEntity(controllerSeat) else null

            if (turret.directActive && controller !is Player) {
                turret.directActive = false
            }
            if (controller !is Player) {
                turret.servoTargetActive = false
                turret.worldAimDir = null
            }
            if (!turret.directActive && controller is Mob && !turret.damaged) {
                aiTurretTarget(turret.def.id)?.let { target ->
                    turretAutoAimFromUuid(target, controller, turret.def.id)
                }
            }
            val controllerIsPilot = !isDroneEngine && controllerSeat == 0 && isAerialVehicle && !pilotCanControlTurrets
            if (!turret.directActive && controller is Player && !turret.damaged && !controllerIsPilot) {
                val hull = Matrix4d(getTurretMountTransformById(id, 1f))
                hull.setTranslation(0.0, 0.0, 0.0)
                val invHull = hull.invert()
                val view = controller.getViewVector(1f)
                val normView = if (view.lengthSqr() > 1.0e-10) view.normalize() else null
                val (yawMin, yawMax) = turretYawRangeFor(turret)
                val (pitchMin, pitchMax) = turretPitchRangeFor(turret)
                val continuousYaw = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                    .isContinuousYaw(yawMin, yawMax)

                val physicalPose = physicalTurret.poseFor(turret)
                if (physicalPose != null) {
                    // 3P 物理托管主炮塔：直接将玩家真实视线目标（最终角 + 世界方向）下发给 60 Hz 伺服与稳像仪！
                    // 彻底消除 20 Hz 阶梯切片导致的惯性转过头再回正，且撞墙受阻时向未受阻反向立即满额力矩脱困。
                    val (rawTargetYaw, rawTargetPitch) = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                        .worldDirectionToLocalAngles(Vector3d(view.x, view.y, view.z), invHull, physicalPose.yawDeg)
                    physicalTurret.aim(turret, rawTargetYaw, rawTargetPitch, normView, physicalPose)
                } else {
                    val (targetYaw, targetPitch) = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                        .worldDirectionToLocalAngles(Vector3d(view.x, view.y, view.z), invHull, turret.yaw)
                    val scale = if (turret.damaged) 0.2f else 1f
                    var yawSpeed = turretYawSpeedFor(turret) * scale
                    var pitchSpeed = turretPitchSpeedFor(turret) * scale
                    physicalTurret.rateLimitDegPerTick(turret)?.let { physicalRates ->
                        yawSpeed = minOf(yawSpeed, physicalRates.first)
                        pitchSpeed = minOf(pitchSpeed, physicalRates.second)
                    }
                    val safeDeltaY = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.safeYawDelta(
                        turret.yaw, targetYaw, yawMin, yawMax, continuousYaw
                    )
                    turret.yaw += Mth.clamp(safeDeltaY, -yawSpeed, yawSpeed)
                    turret.pitch += Mth.clamp(
                        targetPitch - turret.pitch,
                        -pitchSpeed,
                        pitchSpeed
                    )
                    turret.servoTargetYaw = turret.yaw
                    turret.servoTargetPitch = turret.pitch
                    turret.servoTargetActive = false
                    turret.worldAimDir = normView
                    clampTurretRuntime(turret)
                }
            }

            if (turret.burnTimer > 0) turret.burnTimer--
            val tag = CompoundTag()
            tag.putFloat("Yaw", turret.yaw)
            tag.putFloat("Pitch", turret.pitch)
            tag.putFloat("Recoil", turret.barrelRecoilM)
            tag.putFloat("RecoilVel", turret.barrelRecoilVelMps)
            tag.putFloat("Health", turret.health)
            tag.putBoolean("Burned", turret.burned)
            tag.putInt("BurnTimer", turret.burnTimer)
            output.put(id, tag)
            if (!changed) {
                val old = turretStates.getCompound(id)
                if (old.isEmpty || old.getFloat("Yaw") != turret.yaw || old.getFloat("Pitch") != turret.pitch ||
                    old.getFloat("Recoil") != turret.barrelRecoilM ||
                    old.getFloat("RecoilVel") != turret.barrelRecoilVelMps ||
                    old.getFloat("Health") != turret.health || old.getBoolean("Burned") != turret.burned ||
                    old.getInt("BurnTimer") != turret.burnTimer
                ) {
                    changed = true
                }
            }
        }
        if (changed || turretStates.size() != output.size()) {
            turretStates = output
        }
    }

/** 武器站直接鼠标输入：与炮塔同一套 aim/惯性/限位/释放逻辑，只是坐标系换成武器站挂载架。 */
private fun approachAngleVelocity(current: Float, target: Float, accel: Float, maxSpeed: Float): Float {
        if (!current.isFinite() || !target.isFinite() || !accel.isFinite() || !maxSpeed.isFinite()) return 0f
        val next = if (current < target) minOf(current + accel, target) else maxOf(current - accel, target)
        return Mth.clamp(next, -maxSpeed, maxSpeed)
    }

    private fun clampStepToRemaining(step: Float, remaining: Float): Float {
        if (!step.isFinite() || !remaining.isFinite()) return 0f
        if (remaining > 0f) return step.coerceIn(0f, remaining)
        if (remaining < 0f) return step.coerceIn(remaining, 0f)
        return 0f
    }

    /**
     * Client only: the lay predicted for the local gunner. Presentation shows it instead of the
     * solved or commanded angles; aiming and simulation never read it. Null everywhere else.
     */
    @Volatile
    var predictedGunLay: GunAngles? = null

    /** 直接鼠标控炮时，柔和同步玩家实体朝向至瞄准意图（而非滞后物理炮口），避免退出瞄准跳回旧视角且绝不锁死鼠标。 */
    private fun syncLocalPlayerViewToTurret(turret: VehicleTurretRuntime) {
        val local = mc.player ?: return
        val vec = getBarrelVectorById(turret.def.id, 1f)
        if (vec.lengthSqr() < 1.0E-8 || !vec.x.isFinite() || !vec.y.isFinite() || !vec.z.isFinite()) return
        val yaw = -getYRotFromVector(vec).toFloat()
        val pitch = -getXRotFromVector(vec).toFloat()
        local.yRotO = yaw
        local.yRot = yaw
        local.xRotO = pitch
        local.xRot = pitch
    }

    /**
     * 客户端本地直接控炮（1P / 开镜 / 3P 骨骼相机）时的零延迟主炮塔插值角（度），
     * 供 [VehiclePhysics.articulationState] 在未撞墙受阻时直接渲染，1:1 还原 SBW 原版跟手感。
     */
    internal fun localDirectMainTurretDisplayAnglesDeg(partialTick: Float): Pair<Float, Float>? {
        if (!level().isClientSide || isWreck || isDroneEngine) return null
        val main = mainTurretRuntime() ?: return null
        if (!main.directAimInitialized) return null
        val local = mc.player ?: return null
        val seatIndex = getSeatIndex(local)
        if (seatIndex < 0) return null
        if (ClientEventHandler.isFreeCam(local)) return null
        val pilotSeat = seatIndex == 0 && isAerialVehicle
        if (pilotSeat && !ClientEventHandler.isNacelleControl(local)) return null
        if (!seatControlsTurret(seatIndex, main.def.id)) return null
        val directMode = mc.options.cameraType == CameraType.FIRST_PERSON ||
            ClientEventHandler.zoomVehicle ||
            seatHasThirdPersonBone(seatIndex)
        if (!directMode) return null
        val yawDiff = Mth.wrapDegrees(main.yaw - main.yawO)
        val yawDeg = main.yawO + yawDiff * partialTick
        val pitchDeg = Mth.lerp(partialTick, main.pitchO, main.pitch)
        if (!yawDeg.isFinite() || !pitchDeg.isFinite()) return null
        return yawDeg to pitchDeg
    }

    open fun saveExtraTurretStates(): CompoundTag {
        val tag = CompoundTag()
        for (turret in turrets) {
            val t = CompoundTag()
            t.putFloat("Yaw", turret.yaw)
            t.putFloat("Pitch", turret.pitch)
            t.putFloat("Recoil", turret.barrelRecoilM)
            t.putFloat("RecoilVel", turret.barrelRecoilVelMps)
            t.putFloat("Health", turret.health)
            t.putBoolean("Burned", turret.burned)
            t.putInt("BurnTimer", turret.burnTimer)
            tag.put(turret.def.id, t)
        }
        return tag
    }

    open fun loadExtraTurretStates(tag: CompoundTag?) {
        if (tag == null) return
        for (turret in turrets) {
            if (!tag.contains(turret.def.id, 10)) continue
            val t = tag.getCompound(turret.def.id)
            val savedYaw = t.getFloat("Yaw")
            val savedPitch = t.getFloat("Pitch")
            turret.yaw = if (savedYaw.isFinite()) savedYaw else turret.initialYaw
            turret.pitch = if (savedPitch.isFinite()) savedPitch else turret.initialPitch
            turret.yawO = turret.yaw
            turret.pitchO = turret.pitch
            // 滑台行程/速度是原生刚体的实时瞬态量，不跨存档或区块卸载保留。
            turret.barrelRecoilM = 0f
            turret.barrelRecoilPrevM = 0f
            turret.barrelRecoilVelMps = 0f
            turret.barrelRecoilPrevVelMps = 0f
            if (t.contains("Health")) turret.health = t.getFloat("Health").takeIf { it.isFinite() } ?: turret.maxHealth
            // damaged 必须由当前 health 推导；旧存档里的 Damaged=true 不能在满血时继续隐藏炮塔
            turret.damaged = turret.health <= 0f
            if (t.contains("Burned")) turret.burned = t.getBoolean("Burned")
            if (t.contains("BurnTimer")) turret.burnTimer = t.getInt("BurnTimer")
        }
    }

    protected var noPassengerTime = 0
    var damageDebugResultReceiver: Player? = null


    open var lastTickSpeed = 0.0
    open var lastTickVerticalSpeed = 0.0

    open var collisionCoolDown = 0

    internal var groundEngine: GroundEngine? = null
    internal var helicopterEngine: HelicopterEngine? = null
    internal var pendingFlight: SavedFlight? = null
    internal var pendingChassis: Map<String, ChassisRotation> = emptyMap()
    internal var groundRunningSound: GroundRunningSound? = null
    private val firingSounds = mutableSetOf<String>()

    /** Steering-wheel scripts use the same interpolated angles as the front tyre models. */
    fun getFrontSteeringAngle(partialTicks: Float): Float =
        VehiclePhysics.renderState(this, partialTicks).frontSteeringAngle()

    open var rudderRot = 0f
    open var rudderRotO = 0f
    open var leftWheelRot = 0f
    open var rightWheelRot = 0f
    open var leftWheelRotO = 0f
    open var rightWheelRotO = 0f

    open var flap1LRot = 0f
    open var flap1LRotO = 0f
    open var flap1RRot = 0f
    open var flap1RRotO = 0f
    open var flap1L2Rot = 0f
    open var flap1L2RotO = 0f
    open var flap1R2Rot = 0f
    open var flap1R2RotO = 0f
    open var flap2LRot = 0f
    open var flap2LRotO = 0f
    open var flap2RRot = 0f
    open var flap2RRotO = 0f
    open var flap3Rot = 0f
    open var flap3RotO = 0f
    // 客户端渲染使用同一物理快照的减速板端点，避免同步字段在帧间覆盖。
    var airbrakeRot = 0f
    var airbrakeRotO = 0f

    open var engineStart = false
    open var engineStartOver = false

    open var liftSpeed = 0f
    open var destroyRot = 0f

    open var jumpCoolDown = 0
    open var deltaMovementO: Vec3 = deltaMovement
    open var positionO: Vec3 = Vec3.ZERO

    open var absoluteSpeed = 0.0
    open var absoluteSpeedO = 0.0
    open var absoluteSpeedLerp = 0.0

    var wasGearUp = false

    /** 当前正在循环播放的载具动画（数据 `LoopAnimation`），用于判断是否需要切换/停止。 */
    private var playingLoopAnimation: String? = null

    @Transient var physicsRotation: Quaternionf? = null
    @Transient var physicsRotationO: Quaternionf? = null

    /** Local chassis COM after the tracked assembly has been created. */
    open fun getTrackedChassisOrigin(): Vec3? =
        if (computed().physics.tracked != null) VehiclePhysics.readyBody(this)?.localCenter else null

    /** 兼容物理桥接（如 VS 代理区域计算）：返回载具全部 OBB 并集包围盒（无 OBB 时退回 entity.boundingBox）。 */
    open fun getCombinedAABB(): AABB = VehicleMotionUtils.calculateCombinedAABBOptimized(this)

    var physicsBoundsOnly = false
        private set
    private var relativePhysicsBounds: AABB? = null
    private var touchingJumpPad = false
    private var jumpPadLaunchTick = 0
    internal var canJumpFromPad by CAN_JUMP_FROM_PAD
    private var gravityControllerUUID by GRAVITY_CONTROLLER_UUID
    private var gravityControlExpiresAt = Long.MAX_VALUE
    private var boundsOrigin = Vec3.ZERO

    open fun beginGravityControl(player: ServerPlayer) {
        gravityControllerUUID = Optional.of(player.uuid)
        gravityControlExpiresAt = Long.MAX_VALUE
    }

    open fun endGravityControl(player: ServerPlayer) {
        if (gravityControllerUUID.orElse(null) == player.uuid) {
            gravityControlExpiresAt = level().gameTime + 5 * 20
        }
    }

    open fun gravityController(): Player? {
        val uuid = gravityControllerUUID.orElse(null) ?: return null
        if (level().gameTime >= gravityControlExpiresAt) return null
        return level().getPlayerByUUID(uuid)
    }

    open fun onJumpPadLaunch() {
        jumpPadLaunchTick = tickCount
        canJumpFromPad = true
    }

    private fun updateJumpPadContact() {
        if (isRemoved || !VehiclePhysics.hasBody(this)) {
            touchingJumpPad = false
            if (canJumpFromPad) canJumpFromPad = false
            return
        }
        touchingJumpPad = JumpPadBlock.checkVehicleContact(this, touchingJumpPad)
        if (!canJumpFromPad || tickCount - jumpPadLaunchTick <= 2) return

        // 冲量在物理线程执行，车身离开弹射台时车轮仍可能接地。上升阶段不判定为落地。
        if (onGround() && VehiclePhysics.worldVelocityMps(this).y <= 0.5) {
            canJumpFromPad = false
        }
    }

    override fun makeBoundingBox(): AABB = relativePhysicsBounds?.move(position()) ?: super.makeBoundingBox()

    private fun refreshBoundsMode() {
        // 无 OBB 声明的载具（如 tow、waveforce_tower）必须继续使用实体 AABB 参与选中、交互与命中；
        // 若对其启用 physicsBoundsOnly，isPickable/enableAABB 会变为 false，导致完全无法右键交互。
        val supported = VehiclePhysics.supportsPhysics(this) && computed().obb.isNotEmpty()
        if (supported == physicsBoundsOnly) return
        physicsBoundsOnly = supported
        relativePhysicsBounds = null
        boundingBox = super.makeBoundingBox()
    }

    override fun onAddedToWorld() {
        super.onAddedToWorld()
        refreshBoundsMode()
        if (physicsBoundsOnly) updateOBB()
    }

    override fun enableAABB() = !physicsBoundsOnly && getOBBs().isEmpty()

    fun intersectsVehicleParts(box: AABB): Boolean {
        // Fluid sampling can run after setPos but before the next skeleton update.
        val sample = box.move(boundsOrigin.x - x, boundsOrigin.y - y, boundsOrigin.z - z)
        return getOBBs().any { OBB.isColliding(it, sample) }
    }

    fun clipVehicleParts(start: Vec3, end: Vec3): Vec3? {
        val from = OBB.vec3ToVector3d(start)
        val to = OBB.vec3ToVector3d(end)
        var nearest: Vec3? = null
        var distance = Double.POSITIVE_INFINITY
        for (obb in getOBBs()) {
            val hit = obb.clip(from, to).orElse(null) ?: continue
            val d = from.distanceSquared(hit)
            if (d < distance) {
                distance = d
                nearest = OBB.vector3dToVec3(hit)
            }
        }
        return nearest
    }

    private fun missesVehicleParts(player: Player): Boolean {
        if (!physicsBoundsOnly) return false
        val eye = player.eyePosition
        val reachSlack = if (level().isClientSide) 0.0
        else if (player.mainHandItem.`is`(ModTags.Items.TOOLS_CROWBAR)) 3.5 else 1.5
        return clipVehicleParts(eye, eye.add(player.lookAngle.scale(player.entityReach + reachSlack))) == null
    }

    /** 已警告过的缺失循环动画名，避免每 tick 刷日志。 */
    private var warnedLoopAnimations: MutableSet<String>? = null

    open var lastDamageSource: DamageSource? = null
        get() {
            if (this.level().gameTime - this.lastDamageStamp > 40L) {
                this.lastDamageSource = null
            }
            return field
        }
    open var lastDamageStamp: Long = 0

    private fun initOBB() {
        this.obbCache = null
        // Per-entity copies: the datapack default is shared, and each vehicle mutates its own OBB
        // instances (OBBInfo.getOBBs() lazily builds them per instance).
        this.obb = data().getDefault().obb.filterNot { it.isBodyReference }.map { it.copy() }.toList()
    }

    /**
     * Per-key synced-data update handler.
     */
    override fun onSyncedDataUpdated(key: EntityDataAccessor<*>) {
        super.onSyncedDataUpdated(key)

        if (key == OVERRIDE) {
            // OVERRIDE is the only synced field that feeds into VehicleData.compute().
            // Invalidate the cache so the next computed() call re-applies the new JSON.
            data().update()
        }

        if (key == GUN_DATA_MAP) {
            gunDataMapCache = null
            gunDataMapWeaponKeys = null
        }

        if (key == IS_WRECK && isWreck) {
            if (!level().isClientSide) {
                entityData.set(VEHICLE_LIGHTS_ON, false)
            } else if (tickCount > 1) {
                VehicleLightingHandler.emitVehicleExplosionLight(this)
            }
        }
    }

    internal var rollInputMagnitude = 1.0
        private set

    internal var manualFlightAxes: AircraftAxes? = null
        private set
    private var flightToggleHeld = false

    internal fun applyMovementInput(keys: Short, aircraft: AircraftAxes?) {
        val wasManual = manualFlightAxes != null
        manualFlightAxes = aircraft
        val engine = computed().engineType
        val heli = engine == EngineType.HELICOPTER || engine == EngineType.FPV_DRONE
        if (aircraft != null) {
            mouseInput(AircraftAxes.decode(aircraft.yaw) / AircraftAxes.yawScale(heli),
                AircraftAxes.decode(aircraft.pitch) / AircraftAxes.pitchScale(heli))
        }
        // Keyboard packets have no axes. Keep the physical key latch separate from the
        // one-shot input consumed by the engine, even when switching control modes.
        val gear = engine == EngineType.AIRCRAFT && computed().engineInfo.hasAircraftGear()
        val toggle = gear || (heli && aircraft != null)
        val pending = (gear || wasManual) && upInputDown
        val effectiveKeys = if (toggle) VehicleMovementMessage.toggleKeys(keys, flightToggleHeld, pending) else keys
        flightToggleHeld = toggle && keys.toInt() and VehicleMovementMessage.ACTION_KEY != 0
        processInput(effectiveKeys)
    }

    val vehicleLightsOn: Boolean get() = entityData.get(VEHICLE_LIGHTS_ON)

    fun toggleVehicleLights(driver: Player) {
        if (level().isClientSide || !isAlive || isWreck || !driver.isAlive || driver.isSpectator ||
            driver.vehicle !== this || getActiveDriver() !== driver) return
        entityData.set(VEHICLE_LIGHTS_ON, !vehicleLightsOn)
    }

    private fun releaseFlightControls() {
        val manual = manualFlightAxes != null
        if (manual || flightToggleHeld || computed().engineType == EngineType.HELICOPTER ||
            (upInputDown && computed().engineType == EngineType.AIRCRAFT)
        ) {
            manualFlightAxes = null
            flightToggleHeld = false
            processInput(0)
            if (manual) mouseInput(0.0, 0.0)
        }
    }

    open fun processInput(keys: Short) {
        rollInputMagnitude = VehicleMovementMessage.rollMagnitude(keys)
        leftInputDown =
            (keys.toInt() and 0b00000001) > 0
        rightInputDown =
            (keys.toInt() and 0b00000010) > 0
        forwardInputDown =
            (keys.toInt() and 0b00000100) > 0
        backInputDown =
            (keys.toInt() and 0b00001000) > 0
        upInputDown =
            (keys.toInt() and 0b00010000) > 0
        downInputDown =
            (keys.toInt() and 0b00100000) > 0
        decoyInputDown =
            (keys.toInt() and 0b01000000) > 0
        fireInputDown =
            (keys.toInt() and 0b10000000) > 0
        sprintInputDown =
            (keys.toInt() and 256) > 0
    }

    @get:JvmName("forwardInputDown")
    open var forwardInputDown by FORWARD_INPUT_DOWN

    @get:JvmName("backInputDown")
    open var backInputDown by BACK_INPUT_DOWN

    @get:JvmName("leftInputDown")
    open var leftInputDown by LEFT_INPUT_DOWN

    @get:JvmName("rightInputDown")
    open var rightInputDown by RIGHT_INPUT_DOWN

    @get:JvmName("upInputDown")
    open var upInputDown by UP_INPUT_DOWN

    @get:JvmName("downInputDown")
    open var downInputDown by DOWN_INPUT_DOWN

    @get:JvmName("fireInputDown")
    open var fireInputDown by FIRE_INPUT_DOWN

    @get:JvmName("decoyInputDown")
    open var decoyInputDown by DECOY_INPUT_DOWN

    @get:JvmName("sprintInputDown")
    open var sprintInputDown by SPRINT_INPUT_DOWN

    open fun mouseInput(x: Double, y: Double) {
        mouseMoveSpeedX = x.toFloat()
        mouseMoveSpeedY = y.toFloat()
    }

    open var mouseMoveSpeedX by MOUSE_SPEED_X
    open var mouseMoveSpeedY by MOUSE_SPEED_Y

    /** Packet-scoped, validated render-frame sample. Delayed shots capture this immutable value. */
    data class ClientShotPose(
        val shooter: UUID,
        val weaponName: String,
        val position: Vec3,
        val direction: Vec3,
        /** 客户端载具的修正速度（方块/tick），用于补偿移动射击的视觉滞后。 */
        val velocity: Vec3 = Vec3.ZERO
    ) {
        fun spawnPosition(): Vec3 = position.add(velocity)
    }

    @JvmField
    var clientShotPose: ClientShotPose? = null

    open var locked by LOCKED

    // container start
    val inventory = VehicleContainerHandler(6 * 17, this)
    private var itemHandler = LazyOptional.of { this.inventory }

    open fun getItems() = this.inventory.getItems()

    protected fun resizeItems() {
        val newSize = this.getContainerSize()
        val oldSize = inventory.slots
        if (newSize == oldSize) return

        val oldStacks = NonNullList.withSize(oldSize, ItemStack.EMPTY)
        for (i in 0 until oldSize) {
            oldStacks[i] = inventory.getStackInSlot(i)
        }

        inventory.setSize(newSize)

        for (i in 0 until minOf(oldSize, newSize)) {
            inventory.setStackInSlot(i, oldStacks[i])
        }

        if (newSize < oldSize) {
            for (i in newSize until oldSize) {
                val stack = oldStacks[i]
                if (!stack.isEmpty) {
                    spawnAtLocation(stack, 0.5f)
                }
            }
        }
    }

    open fun getContainerSize(): Int {
        return computed().vehicleContainerType.size
    }

    fun getItem(slot: Int): ItemStack {
        if (!this.hasContainer() || slot >= this.getContainerSize() || slot < 0) return ItemStack.EMPTY
        return this.inventory.getStackInSlot(slot)
    }

    fun removeItem(slot: Int, pAmount: Int): ItemStack {
        if (!this.hasContainer() || slot >= this.getContainerSize() || slot < 0) return ItemStack.EMPTY
        return this.inventory.extractItem(slot, pAmount, false)
    }

    open var maxStackSize: Int = 64

    fun setItem(slot: Int, pStack: ItemStack) {
        if (!this.hasContainer() || slot >= this.getContainerSize() || slot < 0) return

        val limit = min(this.maxStackSize, pStack.maxStackSize)
        if (!pStack.isEmpty && pStack.count > limit) {
            Mod.LOGGER.warn(
                "try inserting ItemStack {} exceeding the maximum stack size: {}, clamped to {}",
                pStack.item,
                limit,
                limit
            )
            pStack.count = limit
        }
        this.inventory.setStackInSlot(slot, pStack)
    }

    open fun setChanged() {
        if (this.level().isClientSide) return
        inventoryDirty = true

        val item = itemHandler.resolve().orElse(null) ?: return
        sendPacketToTrackingThis(ClientVehicleItemMessage(this.id, item.serializeNBT()))
    }

    fun clearContent() {
        this.inventory.clear()
    }

    open fun hasContainer() = this.getContainerSize() > 0

    open fun canPlaceItem(slot: Int, stack: ItemStack): Boolean {
        if (!this.hasContainer() || slot >= this.getContainerSize() || slot < 0) return false

        val currentStack = this.inventory.getStackInSlot(slot)
        if (!currentStack.isEmpty && currentStack.item !== stack.item) return false

        val currentCount = currentStack.count
        val stackCount = stack.count
        val combinedCount = currentCount + stackCount
        return !(combinedCount > this.maxStackSize || combinedCount > stack.maxStackSize)
    }

    fun canTakeItem(slot: Int): Boolean {
        return this.hasContainer() && slot in 0 until this.getContainerSize()
    }

    override fun remove(reason: RemovalReason) {
        if (!this.level().isClientSide) {
            // 在原版销毁流程之前即时摘除服务端原生刚体装配；
            // onRemovedFromWorld 会幂等地兜底区块卸载、跨维度切换与客户端取消追踪。
            VehiclePhysics.releaseEntity(this)
            vehicleRays.clear()
            ServerSyncedEntityHandler.unregister(this)
            if (reason == RemovalReason.KILLED) mounts.dropAll()
        }
        if (!this.level().isClientSide && shouldDropInventoryOnRemoval(reason)) {
            for (i in 0 until inventory.slots) {
                val stack = inventory.getStackInSlot(i)
                if (!stack.isEmpty) {
                    spawnAtLocation(stack, 0.5f)
                }
            }
        }
        if (reason.shouldDestroy() || reason == RemovalReason.CHANGED_DIMENSION) clearTowingInfo()
        vehicleDataStrong = null  // Release strong ref, allow GC
        super.remove(reason)
    }

    override fun onRemovedFromWorld() {
        VehiclePhysics.releaseEntity(this)
        super.onRemovedFromWorld()
    }

    open fun shouldDropInventoryOnRemoval(reason: RemovalReason): Boolean =
        reason != RemovalReason.DISCARDED && reason != RemovalReason.UNLOADED_WITH_PLAYER

    open fun clearTowingInfo() {
        val server = level() as? ServerLevel ?: return
        TowRegistry.get(server).clear(server, uuid)
    }

    override fun openCustomInventoryScreen(player: Player) {
        if (player is ServerPlayer) {
            this.openMenu(player)
        }
    }

    open fun hasMenu() = computed().vehicleContainerType.hasMenu()

    open fun openMenu(player: Player) {
        if (!locked && player is ServerPlayer) {
            NetworkHooks.openScreen(
                player, SimpleMenuProvider(
                    { containerId, inv, player -> createMenu(containerId, inv, player) },
                    Component.translatable(this.type.descriptionId)
                )
            ) { buf -> buf.writeInt(this.id) }
        }
    }

    open fun createMenu(
        pContainerId: Int,
        pPlayerInventory: Inventory,
        pPlayer: Player
    ): AbstractContainerMenu? {
        if (!locked && !pPlayer.isSpectator && this.hasMenu()) {
            val computed = computed()
            val type = computed.vehicleContainerType
            if (!type.hasMenu()) return null
            return when (type) {
                VehicleContainerType.MINI -> MiniVehicleContainerMenu(pContainerId, pPlayerInventory, this.id)
                VehicleContainerType.SMALL -> SmallVehicleContainerMenu(pContainerId, pPlayerInventory, this.id)
                VehicleContainerType.MEDIUM -> MediumVehicleContainerMenu(pContainerId, pPlayerInventory, this.id)
                VehicleContainerType.LARGE -> LargeVehicleContainerMenu(pContainerId, pPlayerInventory, this.id)
                VehicleContainerType.HUGE -> HugeVehicleContainerMenu(pContainerId, pPlayerInventory, this.id)
                else -> null
            }
        }
        return null
    }

    // container end
    // 自定义骑乘
    private val orderedPassengers: MutableList<Entity?> = generatePassengersList()

    private fun generatePassengersList() = MutableList(maxPassengers) { null as Entity? }

    protected fun initSeatData(targetSize: Int) {
        padList(orderedPassengers, targetSize, null, null)
    }

    protected fun <T> padList(list: MutableList<T?>, targetSize: Int, defaultValue: T?, onRemove: Consumer<T>?) {
        while (targetSize != list.size) {
            if (targetSize > list.size) {
                list.add(defaultValue)
            } else {
                val last = list.removeLast()
                if (last != null && onRemove != null) {
                    onRemove.accept(last)
                }
            }
        }
    }

    protected fun checkSeatsSize() {
        val targetSize = computed().seats().size
        if (targetSize == orderedPassengers.size) return

        initSeatData(targetSize)
    }

    /**
     * 获取按顺序排列的成员列表
     *
     * @return 按顺序排列的成员列表
     */
    open fun getOrderedPassengers(): MutableList<Entity?> {
        checkSeatsSize()
        return orderedPassengers
    }

    // 仅在客户端存在的实体顺序获取，用于在客户端正确同步实体座位顺序
    open var entityIndexOverride: Function<Entity, Int>? = null

    private var pendingSeat: Pair<Entity, Int>? = null

    open fun boardSeat(passenger: Entity, index: Int): Boolean {
        if (level().isClientSide || pendingSeat != null || index !in 0 until maxPassengers || getNthEntity(index) != null ||
            passenger.isPassenger || !canAddPassenger(passenger)
        ) return false
        pendingSeat = passenger to index
        try {
            if (!passenger.startRiding(this, true)) return false
            if (getNthEntity(index) === passenger) return true
            passenger.stopRiding()
            return false
        } finally {
            pendingSeat = null
        }
    }

    override fun addPassenger(pPassenger: Entity) {
        check(pPassenger.vehicle === this) { "Use x.startRiding(y), not y.addPassenger(x)" }
        checkSeatsSize()

        var index: Int

        val indexOverride = entityIndexOverride
        val reserved = pendingSeat
        if (reserved?.first === pPassenger) {
            index = reserved.second
        } else if (indexOverride != null && indexOverride.apply(pPassenger) != -1) {
            index = indexOverride.apply(pPassenger)
        } else {
            index = 0
            for (passenger in orderedPassengers) {
                if (passenger == null) {
                    break
                }
                index++
            }
        }
        if (index >= this.maxPassengers || index < 0 || orderedPassengers[index] != null) return

        orderedPassengers[index] = pPassenger

        pPassenger.persistentData.putInt(TAG_SEAT_INDEX, index)

        this.passengers =
            ImmutableList.copyOf(orderedPassengers.stream().filter { obj: Entity? -> Objects.nonNull(obj) }.toList())
        this.gameEvent(GameEvent.ENTITY_MOUNT, pPassenger)

        this.setChanged()

        // Force immediate backup ammo recount so the HUD never shows "0" on mount.
        if (!level().isClientSide) {
            updateBackupAmmoCount()
        }
    }

    override fun removePassenger(pPassenger: Entity) {
        check(pPassenger.vehicle !== this) { "Use x.stopRiding(y), not y.removePassenger(x)" }
        checkSeatsSize()

        val index = getSeatIndex(pPassenger)
        if (index == -1) {
            if (!this.passengers.contains(pPassenger)) return
        } else {
            if (index == 0) releaseFlightControls()
            orderedPassengers[index] = null
        }
        this.passengers =
            ImmutableList.copyOf(orderedPassengers.stream().filter { obj: Entity? -> Objects.nonNull(obj) }
                .toList())

        pPassenger.boardingCooldown = 60
        this.gameEvent(GameEvent.ENTITY_DISMOUNT, pPassenger)
    }

    /**
     * Returns the [VehicleData] for this vehicle, creating it on first access.
     *
     * @return the vehicle's [VehicleData] instance
     */
    open fun data(): VehicleData {
        var d = vehicleDataStrong
        if (d == null) {
            d = VehicleData.from(this)
            vehicleDataStrong = d
        }
        return d
    }

    /**
     * Returns the cached computed [DefaultVehicleData] for this vehicle.
     *
     * @return the computed vehicle data for the current tick
     */
    open fun computed(): DefaultVehicleData = data().compute()

    open val mounts: VehicleMounts by lazy { createMounts() }

    open fun createMounts(): VehicleMounts = VehicleMounts(this)

    override fun getFirstPassenger(): Entity? {
        checkSeatsSize()
        if (orderedPassengers.isEmpty()) {
            return null
        }
        return orderedPassengers.firstOrNull()
    }

    open fun getActiveDriver(): Entity? = firstPassenger?.takeUnless { it is RCOperatorBodyEntity }

    /**
     * 获取第index个乘客
     *
     * @param index 目标座位
     * @return 目标座位的乘客
     */
    open fun getNthEntity(index: Int): Entity? {
        checkSeatsSize()
        if (index >= orderedPassengers.size || index < 0) {
            return null
        }
        return orderedPassengers[index]
    }

    /**
     * 尝试切换座位
     *
     * @param entity 乘客
     * @param index  目标座位
     * @return 是否切换成功
     */
    open fun changeSeat(entity: Entity, index: Int): Boolean {
        if (index < 0 || index >= this.maxPassengers) return false
        checkSeatsSize()
        if (orderedPassengers[index] != null) return false
        if (!orderedPassengers.contains(entity)) return false

        if (entity === firstPassenger) releaseFlightControls()
        orderedPassengers[orderedPassengers.indexOf(entity)] = null
        orderedPassengers[index] = entity

        entity.persistentData.putInt(TAG_SEAT_INDEX, index)

        // 在服务端运行时，向所有玩家同步载具座位信息
        val level = this.level()
        if (level is ServerLevel) {
            level.getPlayers { true }
                .forEach { p -> p!!.connection.send(ClientboundSetPassengersPacket(this)) }
        }

        return true
    }

    /**
     * 获取乘客所在座位索引
     *
     * @param entity 乘客
     * @return 座位索引
     */
    open fun getSeatIndex(entity: Entity?): Int {
        checkSeatsSize()
        return orderedPassengers.indexOf(entity)
    }

    /**
     * 获取乘客所在座位索引，用于下车时的位置判定
     * 下车前会先移除载具，因此 [VehicleEntity.getSeatIndex] 会返回-1
     *
     * @param entity 乘客
     * @return 座位索引
     */
    open fun getTagSeatIndex(entity: Entity) = entity.persistentData.getInt(TAG_SEAT_INDEX)

    /** 指定座位的第三人称相机偏移；座位不存在时使用默认值。 */
    open fun getThirdPersonCameraPosition(seatIndex: Int): Vec3 {
        val pos = computed().seats().getOrNull(seatIndex)?.thirdPersonCameraPos ?: Vec3(0.0, 1.0, 3.0)
        return Vec3(pos.z + ClientMouseHandler.custom3pDistanceLerp, pos.y, pos.x)
    }

    open fun getRoll(tickDelta: Float) = Mth.lerp(tickDelta, prevRoll, roll)
    open fun getYaw(tickDelta: Float) = Mth.lerp(tickDelta, yRotO, yRot)
    open fun getPitch(tickDelta: Float) = Mth.lerp(tickDelta, xRotO, xRot)

    /** 权威物理四元数插值结果；未受物理托管时返回 null 以退回原欧拉角路径。 */
    open fun getPhysicsQuaternion(partialTicks: Float): Quaternionf? {
        if (level().isClientSide) {
            VehiclePhysics.renderSnapshot(this, partialTicks)?.rigid?.rotation?.let {
                return Quaternionf(it)
            }
        }
        val curr = physicsRotation ?: return null
        val prev = physicsRotationO ?: return Quaternionf(curr)
        return Quaternionf(prev).slerp(curr, partialTicks.coerceIn(0f, 1f)).normalize()
    }

    /** 基于四元数的无万向节锁人工地平仪俯仰角（度），非物理载具退回 [getPitch]。 */
    open fun getAttitudePitch(partialTicks: Float): Float {
        val q = getPhysicsQuaternion(partialTicks) ?: return getPitch(partialTicks)
        return com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
            .fromQuaternion(q, getYaw(partialTicks), getRoll(partialTicks)).pitchDeg
    }

    /** 基于四元数的无万向节锁全范围 [-180, 180] 滚转角（度），非物理载具退回 [getRoll]。 */
    open fun getAttitudeRoll(partialTicks: Float): Float {
        val q = getPhysicsQuaternion(partialTicks) ?: return getRoll(partialTicks)
        return com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
            .fromQuaternion(q, getYaw(partialTicks), getRoll(partialTicks)).rollDeg
    }

    /** 基于四元数的连续水平航向（度），非物理载具退回 [getYaw]。 */
    open fun getAttitudeYaw(partialTicks: Float): Float {
        val q = getPhysicsQuaternion(partialTicks) ?: return getYaw(partialTicks)
        return com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
            .fromQuaternion(q, getYaw(partialTicks), getRoll(partialTicks)).yawDeg
    }

    override fun getViewXRot(partialTicks: Float): Float =
        if (usesQuaternionBody()) getPitch(partialTicks) else super.getViewXRot(partialTicks)

    override fun getViewYRot(partialTicks: Float): Float =
        if (usesQuaternionBody()) getYaw(partialTicks) else super.getViewYRot(partialTicks)

    open fun setZRot(rot: Float) {
        roll = rot
    }

    /** 当前载具是否使用四元数作为本体朝向的权威表示（原生物理载具或空中六自由度载具） */
    open fun usesQuaternionBody(): Boolean {
        if (VehiclePhysics.supportsPhysics(this)) return true
        val type = computed().engineType
        return type == EngineType.HELICOPTER || type == EngineType.DRONE || type == EngineType.AIRCRAFT || type == EngineType.TOM6 || type == EngineType.FPV_DRONE
    }

    /** 是否为本地玩家驾驶的四元数载具（客户端运行与服务端相同的本体积分以保证操控跟手） */
    open fun isLocalPilot(): Boolean {
        if (VehiclePhysics.supportsPhysics(this)) return false
        return level().isClientSide && getActiveDriver() === net.minecraft.client.Minecraft.getInstance().player
    }

    /** 供自动瞄准、间瞄与手轮逻辑将目标角下发给原生炮塔伺服；非主物理炮塔返回 false。 */
    internal fun aimPhysicalTurret(
        turret: VehicleTurretRuntime,
        desiredYawDeg: Float,
        desiredPitchDeg: Float,
        worldAimDir: Vec3? = null,
    ): Boolean = physicalTurret.aim(turret, desiredYawDeg, desiredPitchDeg, worldAimDir)

    /** 获取插值后的本体朝向四元数；物理托管载具优先返回 Bullet 60Hz 权威四元数。 */
    open fun getBodyRotation(partialTicks: Float): Quaternionf =
        getPhysicsQuaternion(partialTicks) ?: if (usesQuaternionBody()) {
            VehicleVecUtils.slerpQuaternion(prevBodyQuat, bodyQuat, partialTicks)
        } else {
            VehicleVecUtils.eulerToQuaternion(
                Mth.lerp(partialTicks, yRotO, yRot),
                Mth.lerp(partialTicks, xRotO, xRot),
                Mth.lerp(partialTicks, prevRoll, roll)
            )
        }

    /** 获取当前帧不插值的本体朝向四元数 */
    open fun getCurrentBodyRotation(): Quaternionf =
        physicsRotation?.let { Quaternionf(it) } ?: Quaternionf(bodyQuat)

    /** 直接设置本体朝向（出生包/BVR/放置使用）：同时刷新 prev 与派生欧拉角 */
    open fun setBodyRotationDirect(rotation: Quaternionf) {
        bodyQuat.set(rotation).normalize()
        prevBodyQuat.set(bodyQuat)
        bodyQuatInitialized = true
        syncEulerFromBody()
    }

    /** 直接写入本体四元数（保留上一 tick 朝向用于渲染插值）。 */
    open fun setBodyRotationQuaternion(rotation: Quaternionf) {
        bodyQuat.set(rotation).normalize()
        syncEulerFromBody()
    }

    /** 直接用欧拉角设置本体朝向（无人机自定义飞行模型用）：保留上一 tick 朝向用于渲染插值 */
    open fun setBodyRotationFromEuler(yawDeg: Float, pitchDeg: Float, rollDeg: Float) {
        prevBodyQuat.set(bodyQuat)
        bodyQuat.set(VehicleVecUtils.eulerToQuaternion(yawDeg, pitchDeg, rollDeg))
        bodyQuatInitialized = true
        syncEulerFromBody()
    }

    open fun rotateBodyLocalX(angleRad: Float) {
        bodyQuat.rotateX(angleRad)
        syncEulerFromBody()
    }

    /**
     * 按旧欧拉语义增加俯仰角（等价于 `xRot += angle`，但不会在 ±90° 锁死）。
     * 旧语义：R = Ry(-yaw)Rx(pitch)Rz(roll)，xRot 增量对应
     * `R * Rz(-roll) * Rx(Δ) * Rz(roll)`（即绕 body 轴 (cos roll, -sin roll, 0)）。
     */
    open fun rotateBodyPitch(angleRad: Float) {
        syncEulerFromBody()
        val rollRad = roll * Mth.DEG_TO_RAD
        bodyQuat.rotateZ(-rollRad).rotateX(angleRad).rotateZ(rollRad)
        syncEulerFromBody()
    }

    open fun rotateBodyLocalY(angleRad: Float) {
        bodyQuat.rotateY(angleRad)
        syncEulerFromBody()
    }

    open fun rotateBodyLocalZ(angleRad: Float) {
        bodyQuat.rotateZ(angleRad)
        syncEulerFromBody()
    }

    /** 绕世界 Y 轴旋转（旧 yRot 行为） */
    open fun rotateBodyWorldY(angleRad: Float) {
        bodyQuat.premul(Quaternionf().rotationY(angleRad))
        syncEulerFromBody()
    }

    /**
     * 从四元数完整派生欧拉角 xRot/yRot/roll（供 HUD、旧代码使用）。
     * 注意：不能用普通 YXZ 分解在 ±90° 附近会丢失 roll；这里用
     * “前方向定 yaw/pitch（pitch ∈ [-90,90]）+ 残余 Rz 定 roll”的方式，对
     * 任意姿态都是精确的（即使机头竖直）。
     */
    /**
     * 保持物理航向，把 canonical pitch/roll 朝目标修正（用于地形贴合/落地恢复）。
     * 两步世界轴旋转：① 绕 u×up 修 pitch（不改变前方水平方位角）；② 绕当前前方轴修 roll。
     * targetPitchDeg/targetRollDeg 为等价 Euler 目标（pitch 正=低头，roll 正=右滚）。
     */
    open fun levelBodyToward(targetPitchDeg: Float, targetRollDeg: Float, factor: Float) {
        if (factor <= 0f) return
        var f = VehicleVecUtils.getFrontVec(bodyQuat)
        var h = Math.sqrt((f.x * f.x + f.z * f.z))
        if (h <= 0.05) {
            val target = VehicleVecUtils.eulerToQuaternion(yRot, targetPitchDeg, targetRollDeg)
            bodyQuat.slerp(target, factor.coerceIn(0f, 1f))
            bodyQuat.normalize()
            syncEulerFromBody()
            return
        }
        var yawF = (Math.atan2(-f.x, f.z) * Mth.RAD_TO_DEG).toFloat()
        var pitchF = (Math.atan2(-f.y, h) * Mth.RAD_TO_DEG).toFloat()
        val residual = Quaternionf().rotationX(-pitchF * Mth.DEG_TO_RAD)
            .mul(Quaternionf().rotationY(yawF * Mth.DEG_TO_RAD)).mul(bodyQuat)
        var xa = residual.transform(Vector3f(1f, 0f, 0f))
        var rollF = (Math.atan2(xa.y, xa.x) * Mth.RAD_TO_DEG).toFloat()
        // ① pitch：axis = u×up，+角度使 canonical pitchF 减小
        val u = Vector3f(-Math.sin(yawF * Mth.DEG_TO_RAD), 0f, Math.cos(yawF * Mth.DEG_TO_RAD))
        val axisPitch = Vector3f(u).cross(0f, 1f, 0f).normalize()
        bodyQuat.premul(Quaternionf().rotationAxis(
            (pitchF - targetPitchDeg) * factor * Mth.DEG_TO_RAD, axisPitch
        ))
        // ② roll：绕当前前方轴，+角度使 canonical rollF 增大；pitch 修正后重算 canonical
        f = VehicleVecUtils.getFrontVec(bodyQuat)
        h = Math.sqrt((f.x * f.x + f.z * f.z))
        if (h <= 1e-6) {
            bodyQuat.normalize()
            syncEulerFromBody()
            return
        }
        yawF = (Math.atan2(-f.x, f.z) * Mth.RAD_TO_DEG).toFloat()
        pitchF = (Math.atan2(-f.y, h) * Mth.RAD_TO_DEG).toFloat()
        val residual2 = Quaternionf().rotationX(-pitchF * Mth.DEG_TO_RAD)
            .mul(Quaternionf().rotationY(yawF * Mth.DEG_TO_RAD)).mul(bodyQuat)
        xa = residual2.transform(Vector3f(1f, 0f, 0f))
        rollF = (Math.atan2(xa.y, xa.x) * Mth.RAD_TO_DEG)
        val fwd = VehicleVecUtils.getFrontVec(bodyQuat).normalize()
        bodyQuat.premul(Quaternionf().rotationAxis(
            (targetRollDeg - rollF) * factor * Mth.DEG_TO_RAD,
            Vector3f(fwd.x.toFloat(), fwd.y.toFloat(), fwd.z.toFloat())
        ))
        bodyQuat.normalize()
        syncEulerFromBody()
    }

    /** 将本体朝向以最短弧 slerp 到目标朝向（用于地形贴合/落地恢复，避免欧拉分量修正带来的 yaw 漂移） */
    open fun slerpBodyToward(target: Quaternionf, factor: Float) {
        if (factor <= 0f) return
        bodyQuat.slerp(target, factor.coerceIn(0f, 1f))
        bodyQuat.normalize()
        syncEulerFromBody()
    }

    open fun syncEulerFromBody() {
        val f = VehicleVecUtils.getFrontVec(bodyQuat)
        val h = Math.sqrt(f.x * f.x + f.z * f.z)
        val yawF = if (h > 1.0E-5) Mth.wrapDegrees((Math.atan2(-f.x, f.z) * Mth.RAD_TO_DEG).toFloat()) else yRot
        val pitchF = (Math.atan2(-f.y, h) * Mth.RAD_TO_DEG).toFloat()
        val yawRad = yawF * Mth.DEG_TO_RAD
        val pitchRad = pitchF * Mth.DEG_TO_RAD
        val residual = Quaternionf().rotationX(-pitchRad)
            .mul(Quaternionf().rotationY(yawRad))
            .mul(bodyQuat)
        val xAxis = residual.transform(Vector3f(1f, 0f, 0f))
        val rollF = Mth.wrapDegrees((Math.atan2(xAxis.y, xAxis.x) * Mth.RAD_TO_DEG))

        // YXZ 欧拉表示有两个等价支（pitch 折叠）。选择与上一 tick 最近的一支，
        // 使 xRot 在真实俯仰越过 ±90° 时保持连续（旧欧拉语义），避免俯仰折叠导致控制反向。
        val candidates = arrayOf(
            floatArrayOf(pitchF, yawF, rollF),
            floatArrayOf(180f - pitchF, yawF - 180f, rollF - 180f),
            floatArrayOf(-180f - pitchF, yawF - 180f, rollF - 180f)
        )
        var best = candidates[0]
        var bestCost = Float.MAX_VALUE
        for (candidate in candidates) {
            val dp = Mth.wrapDegrees(candidate[0] - xRot)
            val dy = Mth.wrapDegrees(candidate[1] - yRot)
            val dr = Mth.wrapDegrees(candidate[2] - roll)
            val cost = dp * dp + dy * dy + dr * dr
            if (cost < bestCost) {
                bestCost = cost
                best = candidate
            }
        }
        xRot = Mth.wrapDegrees(best[0])
        yRot = Mth.wrapDegrees(best[1])
        roll = Mth.wrapDegrees(best[2])
        // 保持插值基准与当前值走最短弧：跨 ±180° 那一 tick 不会出现 360° 错位
        xRotO = xRot + Mth.wrapDegrees(xRotO - xRot)
        yRotO = yRot + Mth.wrapDegrees(yRotO - yRot)
        prevRoll = roll + Mth.wrapDegrees(prevRoll - roll)
    }

    open fun clampBodyPitch(maxDeg: Float) {
        if (maxDeg <= 0f || maxDeg >= 90f) return
        syncEulerFromBody()
        if (Mth.abs(xRot) > maxDeg) {
            rotateBodyPitch((Math.signum(xRot) * maxDeg - xRot) * Mth.DEG_TO_RAD)
        }
    }

    /** 将连续俯仰角限制到 [minDeg, maxDeg]（保留旧 TOM6 等非对称限位语义） */
    open fun clampBodyPitchRange(minDeg: Float, maxDeg: Float) {
        syncEulerFromBody()
        val target = xRot.coerceIn(minDeg, maxDeg)
        if (target != xRot) {
            rotateBodyPitch((target - xRot) * Mth.DEG_TO_RAD)
        }
    }

    /** 限制滚转角（仅适用于 < 180° 的数据） */
    open fun clampBodyRoll(maxDeg: Float) {
        if (maxDeg <= 0f || maxDeg >= 180f) return
        syncEulerFromBody()
        if (Mth.abs(roll) > maxDeg) {
            rotateBodyLocalZ((Math.signum(roll) * maxDeg - roll) * Mth.DEG_TO_RAD)
        }
    }

    /** 解析转动音效：自定义列表优先，无有效自定义音效时回退默认音效。 */
    private fun resolveTurnSound(
        hasTurnSounds: Boolean,
        customSounds: List<ResourceLocation>
    ): SoundEvent? {
        if (customSounds.isNotEmpty()) {
            for (id in customSounds) {
                ForgeRegistries.SOUND_EVENTS.getValue(id)?.let { return it }
            }
        }
        return if (hasTurnSounds) ModSounds.TURRET_TURN.get() else null
    }

    open fun turretTurnSound(diffX: Float, diffY: Float, pitch: Float) {
        if (!level().isClientSide || (Math.abs(diffY) <= 0.5f && Math.abs(diffX) <= 0.5f)) return
        val def = getTurret(0)?.def
        val sound = if (def != null) resolveTurnSound(def.hasTurnSounds, def.turnSounds) else ModSounds.TURRET_TURN.get()
        if (sound == null) return
        level().playLocalSound(
            this.x,
            this.y + this.bbHeight * 0.5,
            this.z,
            sound,
            this.soundSource,
            min(0.15 * (max(Mth.abs(diffX), Mth.abs(diffY))), 0.75).toFloat(),
            (random.nextFloat() * 0.05f + pitch),
            false
        )
    }

    /** 炮塔独立音效（按炮塔位置播放，读取该炮塔自己的 HasTurnSounds/TurnSounds） */
    open fun turretTurnSoundById(turret: VehicleTurretRuntime, diffX: Float, diffY: Float, pitch: Float = 0.95f) {
        if (!level().isClientSide) return
        if (Math.abs(diffY) <= 0.5f && Math.abs(diffX) <= 0.5f) return
        val sound = resolveTurnSound(turret.def.hasTurnSounds, turret.def.turnSounds) ?: return
        val transform = getTurretTransformById(turret.def.id, 1f)
        val position = transformPosition(transform, 0.0, 0.0, 0.0)
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val volume = min(0.15 * (max(Mth.abs(diffX), Mth.abs(diffY))), 0.75).toFloat()
        val soundPitch = random.nextFloat() * 0.05f + pitch
        if (!volume.isFinite() || !soundPitch.isFinite()) return
        level().playLocalSound(
            position.x,
            position.y,
            position.z,
            sound,
            this.soundSource,
            volume,
            soundPitch,
            false
        )
    }

/**
     * 受击时是否出现粒子效果
     */
    open fun shouldSendHitParticles() = computed().sendHitParticles

    /**
     * 受击时是否出现音效
     */
    open fun shouldSendHitSounds() = true

    protected lateinit var energyStorage: SyncedEntityEnergyStorage
    protected var energyOptional: LazyOptional<IEnergyStorage> = LazyOptional.of { energyStorage }

    var isInitialized: Boolean
        protected set

    override fun defineSynchedData() {
        with(this.entityData) {
            define(OVERRIDE, "")
            define(SKIN_ID, "")
            define(HEALTH, getMaxHealth())
            define(LAST_ATTACKER_UUID, "undefined")
            define(LAST_DRIVER_UUID, "undefined")
            define(DOG_TAG_ICON, List(16) { List(16) { -1 } })
            define(GUN_DATA_MAP, mapOf())
            define(MOUNT_STATE, CompoundTag())

            define(AI_TURRET_TARGETS, CompoundTag())

            define(DELTA_ROT, 0f)
            define(MOUSE_SPEED_X, 0f)
            define(MOUSE_SPEED_Y, 0f)

            define(L_WHEEL_HEALTH, getLeftWheelMaxHealth())
            define(R_WHEEL_HEALTH, getRightWheelMaxHealth())
            define(MAIN_ENGINE_HEALTH, getMainEngineMaxHealth())
            define(SUB_ENGINE_HEALTH, getSubEngineMaxHealth())

            define(TURRET_STATES, CompoundTag())
            define(L_WHEEL_DAMAGED, false)
            define(R_WHEEL_DAMAGED, false)
            define(MAIN_ENGINE_DAMAGED, false)
            define(SUB_ENGINE_DAMAGED, false)

            define(POWER, 0f)
            define(BODY_QX, 0f)
            define(BODY_QY, 0f)
            define(BODY_QZ, 0f)
            define(BODY_QW, 1f)
            define(SERVER_YAW, yRot)
            define(SERVER_PITCH, xRot)
            define(DECOY_COUNT, 0)
            define(DECOY_RELOAD_COOLDOWN, getDecoyReloadTime())
            define(DECOY_ITEM_COUNT, 0)
            define(SYNCHED_GEAR_ROT, 0f)
            define(GEAR_UP, false)
            define(VEHICLE_LIGHTS_ON, false)
            define(FORWARD_INPUT_DOWN, false)
            define(BACK_INPUT_DOWN, false)
            define(LEFT_INPUT_DOWN, false)
            define(RIGHT_INPUT_DOWN, false)
            define(UP_INPUT_DOWN, false)
            define(DOWN_INPUT_DOWN, false)
            define(FIRE_INPUT_DOWN, false)
            define(DECOY_INPUT_DOWN, false)
            define(SPRINT_INPUT_DOWN, false)

            define(PLANE_BREAK, 0f)
            define(SELECTED_WEAPON, List(maxPassengers) { 0 })
            define(ENERGY, 0)
            define(SYNCHED_PROPELLER_ROT, 0f)
            define(PROPELLER_ROT, 0f)

            define(HORN_VOLUME, 0f)
            define(CHARGE_PROGRESS, 0f)
            define(IS_WRECK, false)
            define(SYMPATHETIC_DETONATED, false)
            define(HOVER_MODE, false)
            define(LOCKED, false)
            define(LOITER_PARAMS, Quaternionf(0f, 318f, 0f, 400f))
            define(LOITER_ACTIVE, false)
            define(AUTOMATION_STATE, CompoundTag())
            define(TOWING_UUIDS, CompoundTag())
            define(TOWED_BY_UUID, "")
            define(PHYSICS_CANCELLED, false)
            define(CAN_JUMP_FROM_PAD, false)
            define(GRAVITY_CONTROLLER_UUID, Optional.empty())
        }
    }

    // energy start
    /**
     * 消耗指定电量
     *
     * @param amount 要消耗的电量
     */
    open fun consumeEnergy(amount: Int) {
        if (!this.hasEnergyStorage()) {
            Mod.LOGGER.warn("Trying to consume energy of vehicle {}, but it has no energy storage", this.name)
            return
        }
        if (this.level() is ServerLevel) {
            this.energyStorage.extractEnergy(amount, false)
        }
    }

    protected fun canConsume(amount: Int): Boolean {
        if (!this.hasEnergyStorage()) {
            Mod.LOGGER.warn(
                "Trying to check if can consume energy of vehicle {}, but it has no energy storage",
                this.name
            )
            return false
        }
        return this.energy >= amount
    }

    open var energy: Int
        get() {
            if (!this.hasEnergyStorage()) {
                Mod.LOGGER.warn(
                    "Trying to get energy of vehicle {}, but it has no energy storage",
                    this.name
                )
                return Int.MAX_VALUE
            }
            return this.energyStorage.energyStored
        }
        set(pEnergy) {
            if (!this.hasEnergyStorage()) {
                Mod.LOGGER.warn(
                    "Trying to set energy of vehicle {}, but it has no energy storage",
                    this.name
                )
                return
            }
            val targetEnergy = Mth.clamp(pEnergy, 0, this.maxEnergy)

            if (targetEnergy > energyStorage.energyStored) {
                energyStorage.receiveEnergy(targetEnergy - energyStorage.energyStored, false)
            } else {
                energyStorage.extractEnergy(energyStorage.energyStored - targetEnergy, false)
            }
        }

    open fun getEnergyStorage(): IEnergyStorage? {
        if (!this.hasEnergyStorage()) {
            Mod.LOGGER.warn("Trying to get energy storage of vehicle {}, but it has no energy storage", this.name)
        }
        return this.energyStorage
    }

    open val maxEnergy: Int
        get() = if (!this.hasEnergyStorage()) {
            Mod.LOGGER.warn(
                "Trying to get max energy of vehicle {}, but it has no energy storage",
                this.name
            )
            Int.MAX_VALUE
        } else computed().maxEnergy


    open fun hasEnergyStorage() = this.computed().maxEnergy > 0

    // energy end
    /**
     * 当前情况载具是否可以开火
     *
     * @param living 玩家
     * @return 是否可以开火
     */
    open fun canShoot(living: LivingEntity?): Boolean {
        val gunData = getGunData(getSeatIndex(living))
        return gunData != null && gunData.canShoot(this.ammoSupplier)
    }

    /**
     * 主武器射速
     *
     * @return 射速
     */
    open fun vehicleWeaponRpm(living: LivingEntity?): Int {
        val data = getGunData(getSeatIndex(living))
        if (data == null || data.get(GunProp.RPM) <= 0) return 60
        return data.weaponRpm()
    }

    open fun vehicleWeaponRpm(seatIndex: Int): Int {
        val data = getGunData(seatIndex)
        if (data == null || data.get(GunProp.RPM) <= 0) return 60
        return data.weaponRpm()
    }

    open fun vehicleWeaponRpm(weaponName: String): Int {
        val data = getGunData(weaponName) ?: return 1
        return data.weaponRpm()
    }

    /**
     * 武器实际射速：基础 RPM 乘上全局射速倍率，最小为 1。
     *
     * 倍率可能来自数据包或 perk（例如权宜之计把它压到 0.2）；载具这边没有
     * 手持武器那套每发累加值（customRpm），所以只乘倍率。
     */
    private fun GunData.weaponRpm(): Int =
        (get(GunProp.RPM) * get(GunProp.RPM_MULTIPLIER)).roundToInt().coerceAtLeast(1)

    open fun getWeaponHeat(living: LivingEntity?): Int {
        val gunData = getGunData(getSeatIndex(living)) ?: return 0
        return Math.round(gunData.heat.get()).toInt()
    }

    open fun getWeaponHeat(seatIndex: Int): Int {
        val gunData = getGunData(seatIndex) ?: return 0
        return Math.round(gunData.heat.get()).toInt()
    }

    open fun getWeaponHeat(weaponName: String): Int {
        val gunData = getGunData(weaponName) ?: return 0
        return Math.round(gunData.heat.get()).toInt()
    }

    open fun getWeaponHeat(seatIndex: Int, weaponIndex: Int): Int {
        val gunData = getGunData(seatIndex, weaponIndex) ?: return 0
        return Math.round(gunData.heat.get()).toInt()
    }

    private fun onWeaponBoneFire(living: LivingEntity?, name: String, index: Int, data: GunData) {
        val animationName = data.get(GunProp.ANIMATIONS).fireName(index)
        boneRuntime.fire(name, index, animationName)
        // Bone-based client prediction must use the index of the actual delayed shot, not the next barrel.
        if (living != null && data.get(GunProp.SHOOT_POS).hasBonePositions()) {
            sendPacketToAll(
                VehicleShootClientMessage(living.uuid, uuid, index, name, animationName = animationName)
            )
        }
    }

    private fun clientShotFor(living: LivingEntity?, weaponName: String?): ClientShotPose? =
        clientShotPose?.takeIf { it.shooter == living?.uuid && it.weaponName == weaponName }

    open fun vehicleShoot(living: LivingEntity?, weaponName: String, targetPos: Vec3?) =
        queueWeaponShot(living, weaponName, targetPos, null)

    internal fun queueWeaponShot(
        living: LivingEntity?, weaponName: String, targetPos: Vec3?, automationGuard: (() -> Boolean)?
    ) {
        if (isWreck) return
        val serverLevel = this.level() as? ServerLevel ?: return

        val gunData = getGunData(weaponName) ?: return
        val delay = gunData.get(GunProp.SHOOT_DELAY_TIME)
        val clientShot = if (automationGuard == null && delay <= 0) clientShotFor(living, weaponName) else null
        val shotDir = clientShot?.direction ?: getShootVec(weaponName, 1f)

        queueServerWork(delay) {
            if (isRemoved || isWreck) return@queueServerWork
            if (automationGuard?.invoke() == false) return@queueServerWork
            modifyGunData(weaponName) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                val boneIndex = data.get(GunProp.SHOOT_POS).positionIndex(data.fireIndex.get(), data.ammo.get())
                // 延迟发射（SHOOT_DELAY_TIME > 0）必须在真正击发刻重新采样当前物理炮口坐标与射向，严禁沿用延迟前冻结旧位姿。
                val liveShotDir = if (delay > 0) {
                    boneRuntime.shotDirection(data, 1f) ?: getShootVec(weaponName, 1f)
                } else {
                    clientShot?.direction ?: boneRuntime.shotDirection(data, 1f) ?: shotDir
                }
                val liveShotPos = if (delay > 0) {
                    getShootPos(weaponName, 1f)
                } else {
                    clientShot?.spawnPosition() ?: getShootPos(weaponName, 1f)
                }
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier,
                        living,
                        serverLevel,
                        liveShotPos,
                        liveShotDir,
                        data,
                        data.get(GunProp.SPREAD),
                        true,
                        null,
                        targetPos
                    )
                )
                onWeaponBoneFire(living, weaponName, boneIndex, data)
            }
        }

        playShootSound3p(living, weaponName)

        if (living != null && !gunData.get(GunProp.SHOOT_POS).hasBonePositions()) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val index = shootPos.positionIndex(gunData.fireIndex.get(), gunData.ammo.get())

            sendPacketToAll(
                VehicleShootClientMessage(
                    living.uuid,
                    this.uuid,
                    index,
                    weaponName,
                    animationName = gunData.get(GunProp.ANIMATIONS).fireName(index)
                )
            )
        }
    }

    /** 按武器名发射，同时支持锁定实体 UUID 和指定目标位置 */
    open fun vehicleShoot(living: LivingEntity?, weaponName: String, uuid: UUID?, targetPos: Vec3?) {
        if (isWreck) return
        val serverLevel = this.level() as? ServerLevel ?: return
        val gunData = getGunData(weaponName) ?: return
        val delay = gunData.get(GunProp.SHOOT_DELAY_TIME)
        val clientShot = if (delay <= 0) clientShotFor(living, weaponName) else null
        val shotDir = clientShot?.direction ?: getShootVec(weaponName, 1f)

        queueServerWork(delay) {
            if (isRemoved || isWreck) return@queueServerWork
            modifyGunData(weaponName) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                val boneIndex = data.get(GunProp.SHOOT_POS).positionIndex(data.fireIndex.get(), data.ammo.get())
                val liveShotDir = if (delay > 0) {
                    boneRuntime.shotDirection(data, 1f) ?: getShootVec(weaponName, 1f)
                } else {
                    clientShot?.direction ?: boneRuntime.shotDirection(data, 1f) ?: shotDir
                }
                val liveShotPos = if (delay > 0) {
                    getShootPos(weaponName, 1f)
                } else {
                    clientShot?.spawnPosition() ?: getShootPos(weaponName, 1f)
                }
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier, living, serverLevel,
                        liveShotPos, liveShotDir,
                        data, data.get(GunProp.SPREAD), true,
                        uuid, targetPos
                    )
                )
                onWeaponBoneFire(living, weaponName, boneIndex, data)
            }
        }

        playShootSound3p(living, weaponName)

        if (living != null && !gunData.get(GunProp.SHOOT_POS).hasBonePositions()) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val index = shootPos.positionIndex(gunData.fireIndex.get(), gunData.ammo.get())
            sendPacketToAll(
                VehicleShootClientMessage(
                    living.uuid, this.uuid, index, weaponName,
                    animationName = gunData.get(GunProp.ANIMATIONS).fireName(index)
                )
            )
        }
    }

    open fun vehicleShoot(living: LivingEntity?, uuid: UUID?, targetPos: Vec3?) {
        if (isWreck) return
        val serverLevel = this.level() as? ServerLevel ?: return
        val seatIndex = getSeatIndex(living)

        val gunData = getGunData(seatIndex) ?: return
        val delay = gunData.get(GunProp.SHOOT_DELAY_TIME)
        val clientShot = if (delay <= 0) clientShotFor(living, getGunName(seatIndex)) else null
        val shotDir = clientShot?.direction ?: getShootVec(living, 1f)

        queueServerWork(delay) {
            if (isRemoved || isWreck) return@queueServerWork
            modifyGunData(seatIndex) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                val boneIndex = data.get(GunProp.SHOOT_POS).positionIndex(data.fireIndex.get(), data.ammo.get())
                val liveShotDir = if (delay > 0) {
                    boneRuntime.shotDirection(data, 1f) ?: getShootVec(living, 1f)
                } else {
                    clientShot?.direction ?: boneRuntime.shotDirection(data, 1f) ?: shotDir
                }
                val liveShotPos = if (delay > 0) {
                    getShootPos(living, 1f)
                } else {
                    clientShot?.spawnPosition() ?: getShootPos(living, 1f)
                }
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier,
                        living,
                        serverLevel,
                        liveShotPos,
                        liveShotDir,
                        data,
                        data.get(GunProp.SPREAD),
                        true,
                        uuid,
                        targetPos
                    )
                )
                getGunName(seatIndex)?.let { onWeaponBoneFire(living, it, boneIndex, data) }
            }
        }

        playShootSound3p(living, seatIndex)

        if (living != null && !gunData.get(GunProp.SHOOT_POS).hasBonePositions()) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val index = shootPos.positionIndex(gunData.fireIndex.get(), gunData.ammo.get())

            sendPacketToAll(
                VehicleShootClientMessage(
                    living.uuid,
                    this.uuid,
                    index,
                    getGunName(seatIndex) ?: "",
                    animationName = gunData.get(GunProp.ANIMATIONS).fireName(index)
                )
            )
        }
    }

    /** Once per successful trigger. GunItem has already applied recoil at each fired muzzle. */
    open fun afterShoot(gunData: GunData?, shootVec: Vec3) {
        if (gunData != null) {
            val recoilForce = gunData.get(GunProp.RECOIL_FORCE)
            val recoilFactor = gunData.get(GunProp.RECOIL_FACTOR)
            if (recoilForce > 0f || recoilFactor > 0f) {
                gunData.shakePlayers(this)
            }
        }
    }

    open fun playShootSound3p(living: LivingEntity?, weaponName: String) {
        val gunData = this.getGunData(weaponName) ?: return
        val pos = getShootPos(weaponName, 1f)

        playShootSound3p(living, gunData, pos)
    }

    open fun playShootSound3p(living: LivingEntity?, seatIndex: Int) {
        val gunData = this.getGunData(seatIndex) ?: return
        val pos = getShootPos(living, 1f)

        playShootSound3p(living, gunData, pos)
    }

    open fun playShootSound3p(living: LivingEntity?, gunData: GunData?, pos: Vec3?) {
        val serverLevel = this.level() as? ServerLevel ?: return

        if (gunData == null) return

        val soundInfo = gunData.get(GunProp.SOUND_INFO)
        val pitch = if (getWeaponHeat(living) <= 60) 1f else (1 - 0.011 * abs(60 - getWeaponHeat(living))).toFloat()

        val listener: Entity?

        if (living != null && (living.vehicle !== this || living.vehicle == null)) {
            listener = null
        } else {
            val shootGunData = getGunData(living)
            listener = if (shootGunData != null && shootGunData == gunData) {
                living
            } else {
                null
            }
        }

        val soundRadius = gunData.get(GunProp.SOUND_RADIUS)
        val fire3P = soundInfo.fire3P
        if (fire3P != null) {
            pos?.let {
                SoundTool.playDistantSound(
                    serverLevel,
                    fire3P,
                    it,
                    (soundRadius * 0.4f).toFloat(),
                    pitch,
                    listener
                )
            }
        }

        val fire3PFar = soundInfo.fire3PFar
        if (fire3PFar != null) {
            pos?.let {
                SoundTool.playDistantSound(
                    serverLevel,
                    fire3PFar,
                    it,
                    (soundRadius * 0.7f).toFloat(),
                    pitch,
                    listener
                )
            }
        }

        val fire3PVeryFar = soundInfo.fire3PVeryFar
        if (fire3PVeryFar != null) {
            pos?.let {
                SoundTool.playDistantSound(
                    serverLevel,
                    fire3PVeryFar,
                    it,
                    soundRadius.toFloat(),
                    pitch,
                    listener
                )
            }
        }
    }

    /**
     * 获取该槽位当前的武器编号，返回-1则表示该位置没有可用武器
     *
     * @param seatIndex 槽位
     * @return 武器类型
     */
    open fun getWeaponIndex(seatIndex: Int) =
        selectedWeapon.getOrElse(seatIndex) { -1 }

    /**
     * 检测载具是否有武器
     *
     * @return 是否有武器
     */
    open fun hasWeapon(): Boolean {
        return this.computed().seats().stream()
            .filter { seat: SeatInfo? -> seat!!.weapons().isNotEmpty() }
            .flatMap { seat: SeatInfo? -> seat!!.weapons().stream() }
            .filter { name: String? -> !name.isNullOrEmpty() }
            .anyMatch { name -> this.getGunData(name) != null }
    }

    /**
     * 检测该槽位是否有可用武器
     *
     * @param seatIndex 武器槽位
     * @return 武器是否可用
     */
    open fun hasWeapon(seatIndex: Int): Boolean {
        if (seatIndex < 0 || seatIndex >= this.maxPassengers) return false
        return this.getGunData(seatIndex) != null
    }

    /**
     * 设置该槽位当前的武器编号
     *
     * @param seatIndex      武器槽位
     * @param selectedWeaponIndex 武器类型
     */
    open fun setWeaponIndex(seatIndex: Int, selectedWeaponIndex: Int) {
        val oldIndex = selectedWeapon.getOrNull(seatIndex) ?: return
        if (oldIndex == selectedWeaponIndex) return

        this.modifyGunData(seatIndex, oldIndex) { gunData ->
            if (gunData.get(GunProp.WITHDRAW_AMMO_WHEN_CHANGE_SLOT)) {
                gunData.withdrawAmmo(this.ammoSupplier)
            }
        }

        val newList = selectedWeapon.toMutableList()
        newList[seatIndex] = selectedWeaponIndex
        selectedWeapon = newList

        // Instantly recalculate backup ammo count for the newly selected weapon slot
        if (!level().isClientSide) {
            updateBackupAmmoCount()
        }
    }

    /**
     * 切换武器事件
     *
     * @param seatIndex 武器槽位
     * @param value     数值（可能为-1~1之间的滚动，或绝对数值）
     * @param isScroll  是否是滚动事件
     */
    open fun changeWeapon(seatIndex: Int, value: Int, isScroll: Boolean) {
        if (seatIndex < 0 || seatIndex >= this.maxPassengers) return

        val weapons = this.computed().seats()[seatIndex].weapons()
        if (weapons.isEmpty()) return
        val count = weapons.size

        val currentIndex = this.getWeaponIndex(seatIndex)
        val typeIndex = Mth.clamp(if (isScroll) (value + currentIndex + count) % count else value, 0, count - 1)
        if (typeIndex == currentIndex) return

        val weapon = this.getGunData(weapons[typeIndex]) ?: return

        // 修改该槽位选择的武器
        this.setWeaponIndex(seatIndex, typeIndex)

        // 播放武器切换音效
        val sound = weapon.get(GunProp.SOUND_INFO).change
        if (sound != null) {
            this.level().playSound(null, this, sound, this.soundSource, 1f, 1f)
        }
    }

    // ----- Client-side weapon switch animations -----

    /** 上一 tick 各座位选中的武器名，用于在客户端检测武器切换。 */
    private var lastSelectedWeaponNames: Array<String?>? = null

    /** 各座位切入动画的结束时间（客户端 gameTime，单位 tick）；只有开启禁射击的武器才会记录。 */
    private val weaponSwitchInEndTick = hashMapOf<Int, Long>()

    /**
     * 客户端检测各座位选中武器的变化，播放武器数据 `Animations.SwitchIn` / `SwitchOut` 配置的动画。
     *
     * 切入动画使用 `PLAY_ONCE_HOLD` 淡入并保持末帧，切出时淡出；淡入淡出按**真实时间**（数据里的秒数）
     * 推进，和帧率无关。切换瞬间还会清掉该座位的禁射击计时。
     *
     * 首次同步（[lastSelectedWeaponNames] 为空）时按“切入当前武器”处理，保证载具出现/重载时
     * 已经处于选中状态的武器也会补上切入动画（例如发射井盖板）。
     */
    private fun tickWeaponSwitchAnimations() {
        val ctx = anim?.context ?: return
        val seatCount = maxPassengers
        val current = Array(seatCount) { getGunName(it) }
        val previous = lastSelectedWeaponNames
        lastSelectedWeaponNames = current

        for (seat in 0 until seatCount) {
            // 首次同步（previous 为空）时按“切入当前武器”处理，和旧版特写动画的初始化表现一致。
            val oldName = previous?.getOrNull(seat)
            val newName = current.getOrNull(seat)
            if (oldName == newName) continue

            weaponSwitchInEndTick.remove(seat)

            if (oldName != null) {
                val oldAnimations = getGunData(oldName)?.get(GunProp.ANIMATIONS)
                if (oldAnimations != null) {
                    val fadeMillis = (oldAnimations.switchOutTime * 1000f).toLong().coerceAtLeast(0L)
                    oldAnimations.switchIn?.takeIf { it.isNotBlank() }
                        ?.let { ctx.stopAnimationTimed(it, fadeMillis) }
                    oldAnimations.switchOut?.takeIf { it.isNotBlank() }
                        ?.let { ctx.playAnimationTimed(it, AnimationPlayType.PLAY_ONCE_HOLD, fadeMillis) }
                    oldAnimations.switchOutSound?.let { playWeaponSwitchSound(it) }
                }
            }

            if (newName != null) {
                val animations = getGunData(newName)?.get(GunProp.ANIMATIONS)
                if (animations != null) {
                    animations.switchInSound?.let { playWeaponSwitchSound(it) }
                    val switchIn = animations.switchIn?.takeIf { it.isNotBlank() }
                    if (switchIn != null) {
                        val blockTicks = (animations.switchInTime * 20f).roundToInt().coerceAtLeast(0)
                        ctx.playAnimationTimed(
                            switchIn,
                            AnimationPlayType.PLAY_ONCE_HOLD,
                            (animations.switchInTime * 1000f).toLong().coerceAtLeast(0L)
                        )
                        if (animations.blockShootUntilSwitchInDone && blockTicks > 0) {
                            weaponSwitchInEndTick[seat] = level().gameTime + blockTicks
                        }
                    }
                }
            }

            onClientWeaponSwitch(seat, oldName, newName)
        }
    }

    /** 在客户端本地播放武器切换音效（所有能看到该载具的客户端都会各自播放）。 */
    private fun playWeaponSwitchSound(sound: SoundEvent) {
        if (!level().isClientSide) return
        level().playLocalSound(boundingBox.center.toBlockPos(), sound, soundSource, 1f, 1f, false)
    }

    /**
     * 客户端查询：该座位当前武器的切入动画是否还没播放完毕（此时应禁止玩家射击）。
     */
    fun isWeaponSwitchBlockingShoot(seatIndex: Int): Boolean {
        val end = weaponSwitchInEndTick[seatIndex] ?: return false
        if (level().gameTime >= end) {
            weaponSwitchInEndTick.remove(seatIndex)
            return false
        }
        return true
    }

    /**
     * 客户端武器切换回调（切换动画已由 [tickWeaponSwitchAnimations] 统一处理）。
     *
     * 子类可重写以播放载具专属音效等。
     */
    open fun onClientWeaponSwitch(seatIndex: Int, oldWeapon: String?, newWeapon: String?) {}

    // ----- Client-side gear animations -----

    /**
     * 客户端检测起落架目标状态的变化，播放载具数据 `GearAnimations` 配置的收起/放下动画。
     *
     * 判定条件与旧 A-10 / AC-130 特写一致：按 [gearUp] 目标状态与 [synchedGearRot] 的过渡阶段
     * 判断当前应收起还是放下；状态切换时停掉反方向动画并播放对应动画。
     */
    private fun tickGearAnimations(computed: DefaultVehicleData) {
        val animations = computed.gearAnimations
        val upName = animations.up?.takeIf { it.isNotBlank() }
        val downName = animations.down?.takeIf { it.isNotBlank() }
        if (upName == null && downName == null) return
        val ctx = anim?.context ?: return

        val gearUpAnimating = (gearUp && synchedGearRot > 0 && synchedGearRot < 1) || synchedGearRot == 1f
        val gearDownAnimating = (!gearUp && synchedGearRot > 0 && synchedGearRot < 1) || synchedGearRot == 0f

        if (gearUpAnimating && !wasGearUp) {
            downName?.let { ctx.stopAnimation(it) }
            upName?.let { ctx.playAnimation(it, AnimationPlayType.PLAY_ONCE_HOLD) }
        } else if (gearDownAnimating && wasGearUp) {
            upName?.let { ctx.stopAnimation(it) }
            downName?.let { ctx.playAnimation(it, AnimationPlayType.PLAY_ONCE_HOLD) }
        }
        wasGearUp = gearUpAnimating
    }

    // ----- Client-side looping animation -----

    /**
     * 客户端维持载具数据 `LoopAnimation` 指定的常驻循环动画。
     *
     * 数据里写动画名即可（动画文件里的 clip 名）；为空则停止播放。
     * 循环动画作为底层，其它动画定义过的骨骼会覆盖它（见 `VehicleAnimationContext.getPose`）。
     * 动画缺失时只告警一次，不会每 tick 重复尝试。
     */
    private fun tickLoopAnimation(computed: DefaultVehicleData) {
        val ctx = anim?.context ?: return
        val desired = computed.loopAnimation.trim()
        if (desired == playingLoopAnimation) return

        playingLoopAnimation = null
        if (desired.isEmpty()) {
            ctx.stopLoopAnimation()
            return
        }

        if (!ctx.animations.containsKey(desired)) {
            ctx.stopLoopAnimation()
            val warned = warnedLoopAnimations ?: hashSetOf<String>().also { warnedLoopAnimations = it }
            if (warned.add(desired)) {
                Mod.LOGGER.warn(
                    "Vehicle {} configured loop animation '{}' not found in its animation file",
                    type.descriptionId, desired
                )
            }
            return
        }

        ctx.playLoopAnimation(desired)
        playingLoopAnimation = desired
    }

    /**
     * Returns the packet required to spawn this entity on the client,
     * utilizing Forge's network hooks to include additional spawn data.
     *
     * @return the clientbound spawning packet.
     */
    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> {
        return NetworkHooks.getEntitySpawningPacket(this)
    }

    /**
     * Writes essential initial client-sync states (turret angles, gears, flight modes)
     * to the spawn packet payload sent when a client starts tracking this entity.
     *
     * @param buffer the packet buffer to write into.
     */
    override fun writeSpawnData(buffer: FriendlyByteBuf) {
        buffer.writeFloat(synchedGearRot)
        buffer.writeBoolean(gearUp)
        buffer.writeBoolean(hoverMode)
        buffer.writeBoolean(loiterActive)

        if (usesQuaternionBody()) {
            val q = if (bodyQuatInitialized) bodyQuat else VehicleVecUtils.eulerToQuaternion(yRot, xRot, roll)
            buffer.writeFloat(q.x)
            buffer.writeFloat(q.y)
            buffer.writeFloat(q.z)
            buffer.writeFloat(q.w)
        }
    }

    /**
     * Reads initial client-sync states from the spawn packet payload on the client.
     * Instantly updates current and previous rotation frames to prevent rendering glitches.
     *
     * @param additionalData the packet buffer to read from.
     */
    override fun readSpawnData(additionalData: FriendlyByteBuf) {
        synchedGearRot = additionalData.readFloat()
        gearUp = additionalData.readBoolean()
        hoverMode = additionalData.readBoolean()
        loiterActive = additionalData.readBoolean()

        if (usesQuaternionBody()) {
            val q = Quaternionf(
                additionalData.readFloat(),
                additionalData.readFloat(),
                additionalData.readFloat(),
                additionalData.readFloat()
            ).normalize()
            setBodyRotationDirect(q)
        }

        // Sync interpolation baseline frames
        setTurretYawO(0, getTurretYaw(0))
        setTurretPitchO(0, getTurretPitch(0))
    }

    override fun readAdditionalSaveData(compound: CompoundTag) {
        if (!entityData.get(MOUNT_STATE).isEmpty) mounts.resetGuns()
        entityData.set(MOUNT_STATE, compound.getCompound("MountState").copy())
        VehicleData.from(this).update()
        override = compound.getString("Override")
        skinId = compound.getString("SkinId")

        // GunData
        val state = compound.getCompound("WeaponState")
        val newMap = mutableMapOf<String, GunData>()
        val vehicleId = VehicleData.getRegistryId(this.type)
        for (key in state.allKeys) {
            val tag = state.getCompound(key).copy()

            tag.putString("id", "superbwarfare:vehicle_gun")
            tag.putInt("Count", 1)

            val stack = ItemStack.of(tag)
            GunData.setDefaultDataId(stack, VehicleData.weaponDefaultDataId(vehicleId, key))
            newMap[key] = GunData.from(stack)
        }
        gunDataMap = newMap

        health = if (compound.contains("Health")) {
            compound.getFloat("Health")
        } else {
            this.getMaxHealth()
        }

        if (compound.contains("BodyQX")) {
            bodyQuat.set(
                compound.getFloat("BodyQX"),
                compound.getFloat("BodyQY"),
                compound.getFloat("BodyQZ"),
                compound.getFloat("BodyQW")
            )
            if (bodyQuat.lengthSquared() < 1.0E-6f) bodyQuat.identity()
            bodyQuat.normalize()
            prevBodyQuat.set(bodyQuat)
            bodyQuatInitialized = true
            syncEulerFromBody()
        }

        leftWheelHealth = if (compound.contains("LeftWheelHealth")) {
            compound.getFloat("LeftWheelHealth")
        } else this.getLeftWheelMaxHealth()
        rightWheelHealth = if (compound.contains("RightWheelHealth")) {
            compound.getFloat("RightWheelHealth")
        } else this.getRightWheelMaxHealth()
        mainEngineHealth = if (compound.contains("MainEngineHealth")) {
            compound.getFloat("MainEngineHealth")
        } else this.getMainEngineMaxHealth()
        subEngineHealth = if (compound.contains("SubEngineHealth")) {
            compound.getFloat("SubEngineHealth")
        } else this.getSubEngineMaxHealth()

        leftWheelDamaged = compound.getBoolean("LeftWheelDamaged")
        rightWheelDamaged = compound.getBoolean("RightWheelDamaged")
        mainEngineDamaged = compound.getBoolean("MainEngineDamaged")
        subEngineDamaged = compound.getBoolean("SubEngineDamaged")

        power = compound.getFloat("Power")
        decoyCount = compound.getInt("DecoyCount")
        decoyReloadCoolDown = compound.getInt("DecoyReloadCoolDown")
        synchedGearRot = compound.getFloat("GearRot")
        gearUp = compound.getBoolean("GearUp")
        propellerRot = compound.getFloat("PropellerRot")
        chargeProgress = compound.getFloat("ChargeProgress")
        lastAttackerUUID = compound.getString("LastAttacker")
        lastDriverUUID = compound.getString("LastDriver")

        val dogTagTag = compound.get("DogTagIcon")
        val list = mutableListOf<List<Short>>()
        if (dogTagTag is ListTag) {
            dogTagTag.forEach {
                val sl = mutableListOf<Short>()
                if (it is IntArrayTag) {
                    sl.addAll(it.asIntArray.map { num -> num.toShort() })
                }
                list.add(sl)
            }
        }
        dogTagIcon = list

        serverYaw = compound.getFloat("ServerYaw")
        serverPitch = compound.getFloat("ServerPitch")

        // Restore turret & gun orientation from NBT
        val extraTurretTag = compound.getCompound("ExtraTurrets")
        loadExtraTurretStates(extraTurretTag)
        setTurretYawO(0, getTurretYaw(0))
        setTurretPitchO(0, getTurretPitch(0))
        getTurret(0)?.let { it.damaged = it.health <= 0f }

        // Restore flight modes from NBT
        if (compound.contains("HoverMode")) {
            hoverMode = compound.getBoolean("HoverMode")
        }

        isWreck = compound.getBoolean("IsWreck")
        sympatheticDetonated = compound.getBoolean("SympatheticDetonated")

        val selectedWeaponTag = compound.get("SelectedWeapon")
        val selected = if (selectedWeaponTag is IntArrayTag) {
            selectedWeaponTag.asIntArray
        } else {
            IntArray(this.maxPassengers)
        }

        selectedWeapon = if (selected.size != this.maxPassengers) {
            // 数量不符时（可能是更新或遇到损坏数据），重新初始化已选择武器
            MutableList(maxPassengers) { 0 }
        } else {
            selected.toMutableList()
        }

        val energyNBT = compound.get("Energy")
        if (this.hasEnergyStorage() && energyNBT is IntTag) {
            energyStorage.deserializeNBT(energyNBT)
        }

        this.resizeItems()
        if (compound.contains("Inventory")) {
            this.inventory.deserializeNBT(compound.getCompound("Inventory"))
        } else {
            val items = NonNullList.withSize(this.getContainerSize(), ItemStack.EMPTY)
            ContainerHelper.loadAllItems(compound, items)
            this.inventory.setItems(items)
        }

        locked = compound.getBoolean("Locked")

        if (compound.contains("LoiterX")) {
            loiterParams = Quaternionf(
                compound.getFloat("LoiterX"),
                compound.getFloat("LoiterY"),
                compound.getFloat("LoiterZ"),
                compound.getFloat("LoiterR")
            )
        }
        if (compound.contains("LoiterActive")) {
            loiterActive = compound.getBoolean("LoiterActive")
        }

        // 加载牵引列表：优先新格式，回退旧格式
        if (compound.contains("TowingUUIDs")) {
            val listTag = compound.getList("TowingUUIDs", Tag.TAG_STRING.toInt())
            val list = mutableListOf<String>()
            for (i in listTag.indices) {
                list.add(listTag.getString(i))
            }
            towingUUIDs = list
        } else if (compound.contains("TowingUUID")) {
            val oldUuid = compound.getString("TowingUUID")
            towingUUIDs = if (oldUuid.isNotBlank()) mutableListOf(oldUuid) else mutableListOf()
        }
        towedByUUID = compound.getString("TowedByUUID")
        if (!level().isClientSide && compound.contains("Automation", Tag.TAG_COMPOUND.toInt())) {
            automation?.load(compound.getCompound("Automation"))
        }
        VehiclePhysics.load(this, compound)
    }

    public override fun addAdditionalSaveData(compound: CompoundTag) {
        VehiclePhysics.save(this, compound)
        checkSeatsSize()
        if (!level().isClientSide) automation?.let { compound.put("Automation", it.save()) }

        val mountState = entityData.get(MOUNT_STATE)
        if (!mountState.isEmpty) compound.put("MountState", mountState.copy())
        compound.putFloat("Health", health)
        if (usesQuaternionBody()) {
            compound.putFloat("BodyQX", bodyQuat.x)
            compound.putFloat("BodyQY", bodyQuat.y)
            compound.putFloat("BodyQZ", bodyQuat.z)
            compound.putFloat("BodyQW", bodyQuat.w)
        }

        val overrideString = override
        if (!overrideString.isBlank()) {
            compound.putString("Override", overrideString)
        }

        val skinIdString = skinId
        if (!skinIdString.isBlank()) {
            compound.putString("SkinId", skinIdString)
        }

        compound.putString("LastAttacker", lastAttackerUUID)
        compound.putString("LastDriver", lastDriverUUID)

        val listTag = ListTag()
        dogTagIcon.forEach {
            listTag.add(IntArrayTag(it.toShortArray().map { num -> num.toInt() }))
        }
        compound.put("DogTagIcon", listTag)

        // FAST NBT SERIALIZATION: Read stack NBT directly and strip BackupAmmoCount.
        // Completely avoids GunData.copy(), memory allocations, and default suppliers
        // on every sync tick.
        val tag = CompoundTag()
        for ((weaponName, gunData) in gunDataMap) {
            val stackTag = gunData.stack.save(CompoundTag())

            // Clean stack payload
            stackTag.remove("id")
            stackTag.remove("Count")

            if (stackTag.contains("tag", Tag.TAG_COMPOUND.toInt())) {
                val itemTag = stackTag.getCompound("tag")
                if (itemTag.contains("GunData", Tag.TAG_COMPOUND.toInt())) {
                    val gunTag = itemTag.getCompound("GunData")
                    gunTag.remove("BackupAmmoCount")
                }
            }

            if (stackTag.isEmpty) continue
            tag.put(weaponName, stackTag)
        }

        if (!tag.isEmpty) {
            compound.put("WeaponState", tag)
        }

        compound.putFloat("LeftWheelHealth", leftWheelHealth)
        compound.putFloat("RightWheelHealth", rightWheelHealth)
        compound.putFloat("MainEngineHealth", mainEngineHealth)
        compound.putFloat("SubEngineHealth", subEngineHealth)

        compound.putBoolean("LeftWheelDamaged", leftWheelDamaged)
        compound.putBoolean("RightWheelDamaged", rightWheelDamaged)
        compound.putBoolean("MainEngineDamaged", mainEngineDamaged)
        compound.putBoolean("SubEngineDamaged", subEngineDamaged)

        compound.putFloat("Power", power)
        compound.putInt("DecoyCount", decoyCount)
        compound.putInt("DecoyReloadCoolDown", decoyReloadCoolDown)
        compound.putFloat("GearRot", synchedGearRot)
        compound.putBoolean("GearUp", gearUp)
        compound.putFloat("PropellerRot", propellerRot)
        compound.putFloat("ChargeProgress", chargeProgress)

        compound.putFloat("ServerYaw", serverYaw)
        compound.putFloat("ServerPitch", serverPitch)

        // Save turret & gun orientation to NBT
        compound.put("ExtraTurrets", saveExtraTurretStates())

        // Save flight modes to NBT
        compound.putBoolean("HoverMode", hoverMode)

        if (this.maxPassengers > 0) {
            compound.putIntArray("SelectedWeapon", selectedWeapon)
        }

        if (this.hasEnergyStorage()) {
            compound.put("Energy", energyStorage.serializeNBT())
        }

        compound.putBoolean("IsWreck", isWreck)
        compound.putBoolean("SympatheticDetonated", sympatheticDetonated)

        this.resizeItems()
        compound.put("Inventory", this.inventory.serializeNBT())

        compound.putBoolean("Locked", locked)

        val lp = loiterParams
        compound.putFloat("LoiterX", lp.x())
        compound.putFloat("LoiterY", lp.y())
        compound.putFloat("LoiterZ", lp.z())
        compound.putFloat("LoiterR", lp.w())
        compound.putBoolean("LoiterActive", loiterActive)

        // 普通锁链由维度存档管理，弹射杆仍用旧字段
        if (!ordinaryTow) {
            compound.putString("TowedByUUID", towedByUUID)
        }
    }

    /**
     * Direct lightweight BVR serialization for vehicle entities.
     *
     * Serializes only network-relevant orientation, position, health, and visual rendering flags,
     * skipping 102 vehicle inventory slots, energy capabilities, and gun data maps.
     *
     * @param tag destination compound tag.
     */
    override fun buildBvrSyncNbt(tag: CompoundTag) {
        val encodeId = this.encodeId ?: return
        tag.putString("id", encodeId)
        tag.putInt("EntityId", this.id)

        // Position & Motion
        tag.putDouble("PosX", x)
        tag.putDouble("PosY", y)
        tag.putDouble("PosZ", z)
        tag.putDouble("MotionX", deltaMovement.x)
        tag.putDouble("MotionY", deltaMovement.y)
        tag.putDouble("MotionZ", deltaMovement.z)

        // Rotation
        tag.putFloat("Yaw", yRot)
        tag.putFloat("Pitch", xRot)
        if (usesQuaternionBody()) {
            val q = getCurrentBodyRotation()
            tag.putFloat("BodyQX", q.x)
            tag.putFloat("BodyQY", q.y)
            tag.putFloat("BodyQZ", q.z)
            tag.putFloat("BodyQW", q.w)
        }

        // Turrets

        // Combat & Visual state
        tag.putFloat("Health", health)
        tag.putBoolean("IsWreck", isWreck)

        // 同步武器可用射击次数：超视距假实体没有同步的 GUN_DATA_MAP，
        // 战术地图聚合远程打击武器时需要备弹数据，这里用轻量的
        // <武器名, 可用射击次数> 映射补齐（弹药消耗系数已在服务器端折算）。
        val gunAmmoTag = CompoundTag()
        for ((name, gd) in gunDataMap) {
            val ammoCost = gd.get(GunProp.AMMO_COST_PER_SHOOT)
            val shots = if (ammoCost <= 0) 999 else gd.currentAvailableAmmo(null) / ammoCost
            gunAmmoTag.putInt(name, shots)
        }
        tag.put("GunAmmo", gunAmmoTag)

        tag.putUUID("UUID", this.uuid)
    }

    override fun interact(player: Player, hand: InteractionHand): InteractionResult {
        if (missesVehicleParts(player)) return InteractionResult.PASS
        val payload = computed().handLoadedPayload
        if (payload != null && tryLoadHandPayload(this, payload, player)) return InteractionResult.SUCCESS

        if (player.vehicle === this) return InteractionResult.PASS

        val mainStack = player.mainHandItem
        val mainItem = mainStack.item

        if (this.locked && mainItem !is VehicleKeyItem) {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.vehicle.locked")
                    .withStyle(ChatFormatting.RED), true
            )
            return InteractionResult.FAIL
        }

        automation?.interact(player, hand)?.let { return it }
        val mainRes = if (mainStack.`is`(ModTags.Items.TOOLS_CROWBAR)) {
            this.onCrowbarInteract(mainStack, player, hand)
        } else if (mainItem is IVehicleInteract) {
            mainItem.onInteractVehicle(this, mainStack, player, hand)
        } else null
        if (mainRes != null) return mainRes

        if (mainStack.item is NameTagItem && mainStack.hasCustomHoverName()) {
            this.customName = mainStack.hoverName
            mainStack.shrink(1)
            return InteractionResult.sidedSuccess(this.level().isClientSide())
        }

        if (this.hasMenu() && player.isShiftKeyDown) {
            this.openMenu(player)
            return InteractionResult.sidedSuccess(player.level().isClientSide)
        }

        if (!player.isShiftKeyDown
            && (mainStack.`is`(ModItems.C4_BOMB.get()) || mainStack.`is`(ModItems.DETONATOR.get()))
            && this.maxPassengers > 0
        ) {
            // Player is holding C4 — don't mount, let the item's use() handle the interaction
            return InteractionResult.PASS
        } else if (!player.isShiftKeyDown && this.maxPassengers > 0) {
            if (VehicleConfig.SAME_TEAM_ENTER_VEHICLE.get()) {
                for (passenger in this.getPassengers()) {
                    if (passenger.team != null && (TDMSavedData.enabledTDM(passenger) || passenger.team !== player.team)) {
                        return InteractionResult.PASS
                    }
                }

                if (this.lastDriver != null
                    && !SeekTool.IN_SAME_TEAM.test(player, this.lastDriver)
                    && this.lastDriver?.team != null
                ) {
                    return InteractionResult.PASS
                }
            }

            if (isWreck) {
                return InteractionResult.PASS
            }

            if (this.getFirstPassenger() == null) {
                if (player is FakePlayer) return InteractionResult.PASS
                VehicleVecUtils.setDriverAngle(this, player)
                player.isSprinting = false
                if (player.level() is ServerLevel) {
                    return if (player.startRiding(this)) InteractionResult.CONSUME else InteractionResult.PASS
                }
            } else if (this.getFirstPassenger() !is Player && this.getFirstPassenger() !is RCOperatorBodyEntity) {
                if (player is FakePlayer) return InteractionResult.PASS
                this.getFirstPassenger()!!.stopRiding()
                VehicleVecUtils.setDriverAngle(this, player)
                player.isSprinting = false
                if (player.level() is ServerLevel) {
                    return if (player.startRiding(this)) InteractionResult.CONSUME else InteractionResult.PASS
                }
            }
            if (this.canAddPassenger(player)) {
                if (player is FakePlayer) return InteractionResult.PASS
                player.isSprinting = false
                if (player.level() is ServerLevel) {
                    return if (player.startRiding(this)) InteractionResult.CONSUME else InteractionResult.PASS
                }
            }
        }
        return InteractionResult.PASS
    }

    open fun onCrowbarInteract(stack: ItemStack, player: Player, hand: InteractionHand): InteractionResult? {
        automation?.let { return it.pack(player) }
        if (!player.isShiftKeyDown || this.passengers.isNotEmpty()) return null
        if (this.isWreck) {
            return InteractionResult.PASS
        } else {
            if (!this.level().isClientSide) {
                for (item in this.getRetrieveItems()) {
                    ItemHandlerHelper.giveItemToPlayer(player, item)
                }
                this.remove(RemovalReason.DISCARDED)
                this.discard()
            }
            return InteractionResult.sidedSuccess(this.level().isClientSide)
        }
    }

    open val lastDriver: Entity?
        get() = EntityFindUtil.findEntity(level(), lastDriverUUID)

    override fun hurt(source: DamageSource, amount: Float): Boolean {
        if (source.`is`(ModTags.DamageTypes.VEHICLE_IMMUNE)) return false

        if (DamageTypeTool.isGunDamage(source)
            && source.entity != null
            && source.entity!!.vehicle === this
            && !source.`is`(ModDamageTypes.CUSTOM_EXPLOSION)
        ) {
            return false
        }

        val lastDriver = if (this is OwnableEntity) this.owner else automation?.owner ?: this.lastDriver
        val entity = source.entity
        val isVehicleStrike = source.`is`(ModDamageTypes.VEHICLE_STRIKE)
        val isSelfCollision = isVehicleStrike && source.directEntity === this
        if (!isSelfCollision && entity != null && lastDriver != null
            && SeekTool.IS_FRIENDLY.test(lastDriver, entity)
            && lastDriver.team != null
            && entity.team != null
            && entity.team === lastDriver.team
            && !entity.team!!.isAllowFriendlyFire
        ) {
            return false
        }
        if (entity === lastDriver && !isVehicleStrike && !source.`is`(ModDamageTypes.CUSTOM_EXPLOSION)) {
            return false
        }

        if (this.damageDebugResultReceiver != null) {
            this.damageDebugResultReceiver!!.sendSystemMessage(DamageHandler.getDamageInfo(this, source, amount))
        }

        // 计算减伤后的伤害
        var computedAmount = amount
        val classifiedAirImpact = isSelfCollision && isAerialVehicle && VehiclePhysics.handlesAirImpacts(this)
        if (!classifiedAirImpact && !source.`is`(ModTags.DamageTypes.BYPASSES_VEHICLE)) {
            computedAmount = this.getDamageModifier().compute(this, source, amount)
        }

        this.crash = isVehicleStrike

        if (entity != null) {
            lastAttackerUUID = entity.getStringUUID()
        }

        val projectile = source.directEntity
        if (projectile is Projectile) {
            val accessor = OBBHitter.getInstance(projectile)
            val part = accessor.`sbw$getCurrentHitPart`()

            if (part != null) {
                when (part) {
                    TURRET -> {
                        val hitTurretId = accessor.`sbw$getCurrentHitTurretId`()
                        val turret = hitTurretId?.let { turretRuntime(it) } ?: getTurret(0)
                        if (turret != null) {
                            turret.health = (turret.health - computedAmount).coerceAtLeast(0f)
                            turret.damaged = turret.health <= 0f
                        }
                    }
                    WHEEL_LEFT -> leftWheelHealth -= computedAmount
                    WHEEL_RIGHT -> rightWheelHealth -= computedAmount
                    MAIN_ENGINE -> mainEngineHealth -= computedAmount
                    SUB_ENGINE -> subEngineHealth -= computedAmount

                    else -> {}
                }
            }
        }

        this.lastDamageSource = source
        this.lastDamageStamp = level().gameTime

        this.onHurt(computedAmount, source.entity, true)

        // 触发载具受伤进度条件
        if (entity is ServerPlayer) {
            CriteriaRegister.VEHICLE_HURT.trigger(entity, source, computedAmount)
        }

        return super.hurt(source, computedAmount)
    }

    /**
     * 控制载具伤害免疫
     *
     * @return DamageModifier
     */
    open fun getDamageModifier(): DamageModifier = data().damageModifier()

    open fun getSourceAngle(source: DamageSource, multiplier: Float): Float {
        return VehicleVecUtils.getDamageSourceAngle(this, source, multiplier)
    }

    open fun heal(pHealAmount: Float) {
        if (this.level() is ServerLevel) {
            if (health > 0) {
                this.health += pHealAmount
            }
        }
    }

    open fun onHurt(pHealAmount: Float, attacker: Entity?, send: Boolean) {
        if (this.level() is ServerLevel) {
            val holder = Holder.direct(ModSounds.INDICATION_VEHICLE.get())
            for (player in server!!.playerList.players) {
                if (player == attacker && pHealAmount > 0 && this.health > 0 && send) {
                    player.connection.send(
                        ClientboundSoundPacket(
                            holder,
                            SoundSource.PLAYERS,
                            player.x,
                            player.eyeY,
                            player.z,
                            0.25f + (2.75f * pHealAmount / this.getMaxHealth()),
                            random.nextFloat() * 0.1f + 0.9f,
                            player.level().random.nextLong()
                        )
                    )
                    player.sendPacket(ClientIndicatorMessage(3, 5))
                }
            }

            if (pHealAmount > 0 && send) {
                repairCoolDown = maxRepairCoolDown()
                val passengers = this.getPassengers()
                for (entity in passengers) {
                    if (entity is ServerPlayer) {
                        entity.connection.send(
                            ClientboundSoundPacket(
                                holder,
                                SoundSource.PLAYERS,
                                entity.x,
                                entity.eyeY,
                                entity.z,
                                0.25f + (4.75f * pHealAmount / this.getMaxHealth()),
                                random.nextFloat() * 0.1f + 0.6f,
                                entity.level().random.nextLong()
                            )
                        )
                    }
                }
            }

            this.health -= Math.min(pHealAmount, getMaxHealth() + 1)
        }

        val driver = this.lastDriver
        if (this.locked && driver is Player && attacker != driver && hurtWarnCoolDown <= 0 && !this.isWreck) {
            if (this.level() is ServerLevel) {
                driver.displayClientMessage(
                    Component.translatable(
                        "tips.superbwarfare.vehicle.lock_hurt",
                        FormatTool.format1D(this.x),
                        FormatTool.format1D(this.y),
                        FormatTool.format1D(this.z),
                        this.displayName
                    ).withStyle(ChatFormatting.YELLOW), false
                )
            }
            hurtWarnCoolDown = 60
        }
    }

    /**
     * Throttles vanilla fluid-state scanning for vehicle entities to conserve CPU.
     *
     * <p>Vanilla [Entity.baseTick] invokes this method every tick, scanning every block
     * in the entity's bounding box. For huge vehicle bounding boxes (e.g. KirovEntity airship),
     * this performs hundreds of block fluid lookups per tick.
     *
     * <p>Throttle strategy:
     * <ul>
     *   <li><b>Watercraft ([EngineType.SHIP])</b>: Checked every 1 tick (full accuracy for buoyancy).</li>
     *   <li><b>Aircraft</b>: Sample every tick so brief water entries are visible to flight physics.</li>
     *   <li><b>Ground vehicles</b>: Checked every 4 ticks (0.2s lag is imperceptible).</li>
     * </ul>
     */
    override fun updateInWaterStateAndDoFluidPushing(): Boolean {
        // Safety guard: execute standard logic during entity constructor initialization
        if (!isInitialized) {
            return super.updateInWaterStateAndDoFluidPushing()
        }

        val interval = when {
            computed().engineType == EngineType.SHIP -> 1
            isAerialVehicle -> 1

            else -> 4
        }

        if (tickCount % interval != 0) {
            return isInWater
        }

        return super.updateInWaterStateAndDoFluidPushing()
    }

    open var health: Float
        get() = this.entityData.get(HEALTH)
        set(value) {
            this.entityData.set(HEALTH, value.coerceIn(-this.getMaxHealth() - 10, this.getMaxHealth()))
        }

    open fun getMaxHealth() = computed().maxHealth
    open fun getDecoyReloadTime() = computed().decoyReloadTime
    open fun getLeftWheelMaxHealth() = computed().partHealth.leftWheel
    open fun getRightWheelMaxHealth() = computed().partHealth.rightWheel
    open fun getMainEngineMaxHealth() = computed().partHealth.mainEngine
    open fun getSubEngineMaxHealth() = computed().partHealth.subEngine

    override fun lavaHurt() {
        if (tickCount % 10 == 0) {
            this.hurt(this.damageSources().lava(), 4.0f)
        }
    }

    override fun makeStuckInBlock(pState: BlockState, pMotionMultiplier: Vec3) {
        //留空
    }

    @ParametersAreNonnullByDefault
    override fun playStepSound(pPos: BlockPos, pState: BlockState) {
        if (usesGroundAudio()) return
    }

    override fun canBeCollidedWith(): Boolean {
        return this.enableAABB()
    }

    private fun suppressVanillaBodyCollision(): Boolean = physicsBoundsOnly || VehiclePhysics.isManaged(this)

    override fun onGround(): Boolean =
        if (physicsBoundsOnly || VehiclePhysics.isManaged(this)) VehiclePhysics.isGrounded(this) else super.onGround()

    override fun canCollideWith(other: Entity) = !suppressVanillaBodyCollision() && super.canCollideWith(other)

    // Prevent vanilla/Create contraption colliders from directly calling setPos() against Bullet-owned vehicles.
    override fun getPistonPushReaction(): PushReaction =
        if (VehiclePhysics.isManaged(this)) PushReaction.IGNORE else super.getPistonPushReaction()

    override fun push(other: Entity) {
        if (!suppressVanillaBodyCollision()) super.push(other)
    }

    override fun isIgnoringBlockTriggers() = suppressVanillaBodyCollision() || super.isIgnoringBlockTriggers()

    override fun checkInsideBlocks() {
        if (!suppressVanillaBodyCollision()) super.checkInsideBlocks()
    }

    override fun isPickable(): Boolean {
        // ProjectileUtil 的 OBB 精判也使用此过滤器。
        return !isRemoved && (!physicsBoundsOnly || getOBBs().isNotEmpty())
    }

    override fun skipAttackInteraction(attacker: Entity): Boolean {
        return hasPassenger(attacker) || (attacker is Player && missesVehicleParts(attacker)) || super.skipAttackInteraction(attacker)
    }

    override fun canAddPassenger(pPassenger: Entity): Boolean {
        return this.getPassengers().size < this.maxPassengers
    }

    open val maxPassengers: Int
        get() = computed().seats().size

    /**
     * 呼吸回血冷却时长(单位:tick)，设为小于0的值以禁用呼吸回血
     */
    open fun maxRepairCoolDown(): Int {
        return computed().repairCooldown
    }

    /**
     * 呼吸回血回血量
     */
    open fun repairAmount(): Float {
        return computed().repairAmount
    }

    internal val vehicleRays = VehicleRayManager(this)

    // Resolve the live owner's team without writing a permanent scoreboard entry.
    override fun getTeam() = automationRuntime?.owner?.team ?: super.getTeam()

    private var automationDefinition: DefaultVehicleData? = null
    private var automationRuntime: VehicleAutomationController? = null
    val automation: VehicleAutomationController? get() = resolveAutomation(computed())

    private fun resolveAutomation(definition: DefaultVehicleData): VehicleAutomationController? {
        val oldDefinition = automationDefinition
        if (oldDefinition === definition) return automationRuntime
        val previous = automationRuntime
        automationDefinition = definition
        if (oldDefinition != null && (previous != null || definition.automation?.enabled == true)) {
            if (oldDefinition.weaponKeys() != definition.weaponKeys()) {
                gunDataMapCache = null
                gunDataMapWeaponKeys = null
            }
            if (oldDefinition.turrets !== definition.turrets && turretRuntimeCache != null) {
                val saved = saveExtraTurretStates()
                turretRuntimeCache = null
                turretGeometryCache.clear()
                loadExtraTurretStates(saved)
            }
        }
        previous?.clearTargets()
        automationRuntime = null
        if (definition.automation?.enabled != true) return null
        val bindings = definition.automationBindings()
        if (bindings.isEmpty()) return null
        val controller = VehicleAutomationController(this, definition, bindings)
        automationRuntime = controller
        if (!level().isClientSide) controller.load(previous?.save() ?: entityData.get(AUTOMATION_STATE))
        return controller
    }

    internal var physicsRegistrationCancelled by PHYSICS_CANCELLED

    override fun tick() {
        if (!level().isClientSide && level().gameTime >= gravityControlExpiresAt) {
            gravityControllerUUID = Optional.empty()
            gravityControlExpiresAt = Long.MAX_VALUE
        }
        if (!VehiclePhysics.begin(this)) return
        super.tick()
        fastRopeQueue?.let { if (!it.tick(this)) fastRopeQueue = null }
    }

    override fun baseTick() {
        // Previous-tick rotation must be captured before the physics pose is
        // applied. Vanilla baseTick copies the *current* rotation into yRotO/xRotO,
        // which would erase the step begin() just wrote and leave the model
        // without rotational interpolation.
        val previousYaw = yRot
        val previousPitch = xRot
        this.prevRoll = this.roll
        this.physicsRotationO = this.physicsRotation?.let { Quaternionf(it) }

        val presented = VehiclePhysics.clientPose(this)?.rigid
        if (VehiclePhysics.isManaged(this)) {
            if (!level().isClientSide) {
                VehiclePhysics.rootSample(this)?.let { root ->
                    if (root.position.x.isFinite() && root.position.y.isFinite() && root.position.z.isFinite()) {
                        setPos(root.position.x, root.position.y, root.position.z)
                    }
                    val q = Quaternionf(root.rotation)
                    if (q.isFinite && q.lengthSquared() > 1.0e-8f) {
                        q.normalize()
                        physicsRotation = q
                        if (usesQuaternionBody()) {
                            bodyQuat.set(q).normalize()
                            bodyQuatInitialized = true
                            syncEulerFromBody()
                        }
                    }
                    VehiclePhysics.syncClientState(this)
                }
            } else if (presented != null) {
                physicsRotation = Quaternionf(presented.rotation)
            } else if (usesQuaternionBody()) {
                val q = Quaternionf(
                    entityData.get(BODY_QX),
                    entityData.get(BODY_QY),
                    entityData.get(BODY_QZ),
                    entityData.get(BODY_QW),
                )
                if (q.isFinite && q.lengthSquared() > 1.0e-8f) {
                    physicsRotation = q.normalize()
                }
            }
        }
        if (movingHullBones.isNotEmpty()) {
            tickMovingHull()
            boneRuntime.invalidatePoseCache()
        }
        refreshBoundsMode()
        if (!level().isClientSide) vehicleRays.tick()
        if (level().isClientSide) tickWeaponSwitchAnimations()
        if (!level().isClientSide) boneRuntime.tick()
        if (!level().isClientSide && !entityData.get(MOUNT_STATE).isEmpty) mounts.tickGuns()
        // Cache computed vehicle data for this tick.
        // All downstream reads must use this local variable — never call computed() directly
        // inside baseTick() to avoid redundant DefaultVehicleData lookups.
        val computed = computed()
        if (level().isClientSide) {
            tickGearAnimations(computed)
            tickLoopAnimation(computed)
        }

        if (usesQuaternionBody()) {
            if (VehiclePhysics.isManaged(this)) {
                physicsRotationO?.let { prevBodyQuat.set(it).normalize() }
                physicsRotation?.let {
                    bodyQuat.set(it).normalize()
                    bodyQuatInitialized = true
                }
            } else if (this.level().isClientSide) {
                quatPrevPitch = xRot
                quatPrevYaw = yRot
                quatPrevRoll = roll
                prevBodyQuat.set(bodyQuat)
                val serverQ = Quaternionf(
                    entityData.get(BODY_QX),
                    entityData.get(BODY_QY),
                    entityData.get(BODY_QZ),
                    entityData.get(BODY_QW)
                )
                if (isLocalPilot()) {
                    // 本地飞行员：保留本地预测姿态，每 tick 往服务端姿态软校正（与旧版 10% 插值类似）
                    if (!bodyQuatInitialized) {
                        bodyQuat.set(serverQ)
                        if (bodyQuat.lengthSquared() < 1.0E-6f) {
                            bodyQuat.set(VehicleVecUtils.eulerToQuaternion(yRot, xRot, roll))
                        }
                        prevBodyQuat.set(bodyQuat)
                        bodyQuatInitialized = true
                    } else if (serverQ.lengthSquared() > 1.0E-6f) {
                        bodyQuat.slerp(serverQ.normalize(), 0.05f)
                    }
                } else {
                    bodyQuat.set(serverQ)
                    if (bodyQuat.lengthSquared() < 1.0E-6f) {
                        bodyQuat.set(VehicleVecUtils.eulerToQuaternion(yRot, xRot, roll))
                        prevBodyQuat.set(bodyQuat)
                    }
                    if (!bodyQuatInitialized) {
                        if (bodyQuat.x * bodyQuat.x + bodyQuat.y * bodyQuat.y + bodyQuat.z * bodyQuat.z < 1.0E-6f
                            && (Mth.abs(yRot) + Mth.abs(xRot) + Mth.abs(roll)) > 1.0E-4f
                        ) {
                            bodyQuat.set(VehicleVecUtils.eulerToQuaternion(yRot, xRot, roll))
                            prevBodyQuat.set(bodyQuat)
                        }
                        bodyQuatInitialized = true
                    }
                }
                bodyQuat.normalize()
                syncEulerFromBody()
            } else {
                prevBodyQuat.set(bodyQuat)
                if (!bodyQuatInitialized) {
                    bodyQuat.set(VehicleVecUtils.eulerToQuaternion(yRot, xRot, roll))
                    prevBodyQuat.set(bodyQuat)
                    bodyQuatInitialized = true
                }
            }
        }

        if (this.level().isClientSide) {
            updateLoopSounds()
            if (computed.engineType == EngineType.AIRSHIP && isInFluidType) {
                VehicleEffectUtils.airshipWake(this)
            }
        } else {
            updateDiveSound()

            // Server side: tick all gun data with cached environment rate.
            // Computing fluid state (isInLava, isInWaterOrRain) is expensive for
            // large vehicles — dozens of block lookups per call. By computing
            // the environment rate once and passing it to all weapons, we avoid
            // N redundant fluid scans (where N = number of mounted weapons).
            val map = this.gunDataMap
            val firstGun = map.values.firstOrNull()
            if (firstGun != null) {
                // Recompute environment rate at most once every ENV_RATE_RECOMPUTE_INTERVAL ticks.
                // isInLava / isInWaterOrRain scan the full bounding box — for large vehicles
                // (KirovEntity) this can touch hundreds of blocks per call.
                if (tickCount - envRateCachedTick >= ENV_RATE_RECOMPUTE_INTERVAL) {
                    cachedEnvRate = map.values.firstOrNull()
                        ?.let { GunEventHandler.computeEnvironmentRate(this, it) }
                        ?: 1.0
                    envRateCachedTick = tickCount
                }

                insideServerGunTickBatch = true
                try {
                    for ((_, gunData) in map) {
                        GunEventHandler.gunTick(this, gunData, true, cachedEnvRate)
                    }
                } finally {
                    insideServerGunTickBatch = false
                }
            }

            // 仅在武器 NBT 状态实际发生变化或显式修改标脏时触发 SynchedEntityData 广播，
            // 既保证任意武器状态变更 100% 当 tick 同步，又消除大量未开火载具每 tick 全表 NBT 深拷贝与网络风暴。
            syncGunDataMapIfChanged(map)
        }

        setTurretYawO(0, getTurretYaw(0))
        setTurretPitchO(0, getTurretPitch(0))
        for (turret in turrets) {
            turret.markPrevious()
        }


        leftWheelRotO = this.leftWheelRot
        rightWheelRotO = this.rightWheelRot

        rudderRotO = this.rudderRot
        flap1LRotO = this.flap1LRot
        flap1RRotO = this.flap1RRot
        flap1L2RotO = this.flap1L2Rot
        flap1R2RotO = this.flap1R2Rot
        flap2LRotO = this.flap2LRot
        flap2RRotO = this.flap2RRot
        flap3RotO = this.flap3Rot
        airbrakeRotO = airbrakeRot
        VehiclePhysics.tickPropellerRender(this)

        lastTickSpeed =
            Vec3(this.deltaMovement.x, this.deltaMovement.y + 0.06, this.deltaMovement.z).length()
        lastTickVerticalSpeed = this.deltaMovement.y + 0.06
        if (collisionCoolDown > 0) {
            collisionCoolDown--
        }

        deltaMovementO = deltaMovement
        positionO = position()
        absoluteSpeedO = absoluteSpeed

        super.baseTick()
        // Restore the pre-physics rotation as the interpolation start, on the
        // shortest arc so a heading across +-180 degrees does not spin the model.
        // 客户端物理呈现载具由 VehiclePresentationTick 在 setOldPosAndRot() 之前写入了 tick 末位姿态，
        // 必须从 snapshotTimeline.sample(0f) 恢复本 tick 真实起点，避免 xo == x / yRotO == yRot 导致 20Hz 硬跳。
        val presentedStart = if (level().isClientSide) VehiclePhysics.presentedTickStartRigid(this) else null
        if (presentedStart != null) {
            xo = presentedStart.position.x
            yo = presentedStart.position.y
            zo = presentedStart.position.z
            xOld = presentedStart.position.x
            yOld = presentedStart.position.y
            zOld = presentedStart.position.z
            val startQuat = Quaternionf(presentedStart.rotation)
            val startEuler = startQuat.getEulerAnglesYXZ(Vector3f())
            val startYaw = -Math.toDegrees(startEuler.y.toDouble()).toFloat()
            val startPitch = Math.toDegrees(startEuler.x.toDouble()).toFloat()
            val startRoll = Math.toDegrees(startEuler.z.toDouble()).toFloat()
            yRotO = yRot + Mth.wrapDegrees(startYaw - yRot)
            xRotO = xRot + Mth.wrapDegrees(startPitch - xRot)
            prevRoll = roll + Mth.wrapDegrees(startRoll - roll)
            physicsRotationO = startQuat
            if (usesQuaternionBody()) {
                prevBodyQuat.set(startQuat).normalize()
            }
        } else {
            yRotO = yRot + Mth.wrapDegrees(previousYaw - yRot)
            xRotO = xRot + Mth.wrapDegrees(previousPitch - xRot)
            prevRoll = roll + Mth.wrapDegrees(prevRoll - roll)
        }

        if (!VehiclePhysics.isManaged(this) && usesQuaternionBody() && level().isClientSide) {
            // 四元数载具的客户端已在 tick 开头用服务端姿态更新了 xRot/roll，
            // 这里恢复上一 tick 的值作为插值基准，避免 HUD/相机 20Hz 抖动。
            xRotO = quatPrevPitch
            yRotO = quatPrevYaw
            prevRoll = quatPrevRoll
        }

        if (repairCoolDown > 0) {
            repairCoolDown--
        }

        if (hurtWarnCoolDown > 0) {
            hurtWarnCoolDown--
        }

        if (this.health >= this.getMaxHealth()) {
            repairCoolDown = maxRepairCoolDown()
        }

        val delta = Math.abs(yRot - yRotO)
        while (yRot > 180f) {
            yRot -= 360f
            yRotO = yRot - delta
        }
        while (yRot <= -180f) {
            yRot += 360f
            yRotO = delta + yRot
        }

        val deltaX = Math.abs(xRot - xRotO)
        while (xRot > 180f) {
            xRot -= 360f
            xRotO = xRot - deltaX
        }
        while (xRot <= -180f) {
            xRot += 360f
            xRotO = deltaX + xRot
        }

        val deltaZ = Math.abs(this.roll - prevRoll)
        while (this.roll > 180f) {
            setZRot(this.roll - 360f)
            prevRoll = this.roll - deltaZ
        }
        while (this.roll <= -180f) {
            setZRot(this.roll + 360f)
            prevRoll = deltaZ + this.roll
        }

        this.handleClientSync()

        if (this.level() is ServerLevel) {
            if (this.health <= 0 && !isWreck) {
                isWreck = true
                destroy()
            }
            if (computed.engineType != EngineType.AIRSHIP) updateVehicleLoopSound()
        }

        if (isWreck) {
            if (isAerialVehicle && (onGround() || isInFluidType) && !sympatheticDetonated) {
                sympatheticDetonated = true
                val destroyInfo = computed.destroyInfo
                if (destroyInfo.explodePassengers) {
                    if (this.crash && destroyInfo.crashPassengers) {
                        crashPassengers()
                    } else {
                        explodePassengers()
                    }
                }
                vehicleExplosion(destroyInfo)
                ejectPassengers()
            }

            if (health <= -getMaxHealth()) {
                this.discard()
                createCustomExplosion()
                    .radius(5f)
                    .damage(1f)
                    .keepBlock()
                    .explode()

                this.generateWreckageLoot()
            }

            if (!isAerialVehicle) {
                ejectPassengers()
            }
        }

        VehiclePhysics.control(this) { this.travel() }

        vehicleRadar()

        if (this.health <= computed.selfHurtPercent * this.getMaxHealth()) {
            // 血量过低时自动扣血
            this.onHurt(computed.selfHurtAmount, this.lastAttacker, false)
        } else {
            // 呼吸回血
            if (repairCoolDown == 0 && health > 0) {
                this.heal(repairAmount())
            }
        }

        getActiveDriver()?.let { lastDriverUUID = it.stringUUID }

        // 如果没锁车，下车10秒后清空上一个驾驶员UUID
        if (getPassengers().isEmpty()) {
            noPassengerTime++
            if (noPassengerTime > 200 && !this.locked) {
                lastDriverUUID = "undefined"
            }
        } else {
            noPassengerTime = 0
        }

        mouseMoveSpeedX *= 0.95f
        mouseMoveSpeedY *= 0.95f

        for (i in data().getDefault().seats().indices) {
            val mob = getNthEntity(i)
            if (mob is Mob && canShoot(mob) && mob.target != null && getGunData(mob) != null && mob.level() is ServerLevel) {
                val target = mob.target!!
                mob.lookAt(target, 30f, 30f)
                val rpm = Math.ceil(20f / (vehicleWeaponRpm(mob).toFloat() / 60)).toInt()
                if (tickCount % rpm == 0 && canShoot(mob) &&
                    getShootDirectionForHud(mob, 1f).angleTo(
                        getShootPos(mob, 1f).vectorTo(lerpGetEntityBoundingBoxCenter(target, 1f))
                    ) < 4
                ) {
                    vehicleShoot(mob, target.getUUID(), null)
                }
            }
            if (mob is Player && level() is ServerLevel) {
                if (tickCount % 20 == 0) {
                    val gunData: GunData? = getGunData(mob)
                    if (gunData != null) {
                        if (gunData.selectedAmmoConsumer().type == AmmoConsumer.AmmoConsumeType.ENERGY) {
                            if (!canConsume(gunData.get(GunProp.AMMO_COST_PER_SHOOT))) {
                                mob.displayClientMessage(
                                    Component.translatable("tips.superbwarfare.not.enough.energy"),
                                    true
                                )
                            }
                        } else if (getAmmoCount(mob) < gunData.get(GunProp.AMMO_COST_PER_SHOOT)) {
                            val stack = gunData.selectedAmmoConsumer().stack()
                            if (stack != ItemStack.EMPTY && !InventoryTool.hasCreativeAmmoBox(this) && !gunData.reloading()) {
                                mob.displayClientMessage(
                                    Component.translatable("tips.superbwarfare.need.ammo")
                                        .append(
                                            Component.literal("[").append(stack.hoverName).append("]")
                                                .withStyle(ChatFormatting.YELLOW)
                                        ), true
                                )
                            }
                        }
                    }
                }
            }
        }

        this.tickTurrets()
        if (!level().isClientSide && hasTurret()) {
            VehiclePhysics.syncAim(this)
        }

        // 仅在连续旋转炮塔累积多圈超出 ±3600° 时等量同步平移 yaw 与 yawO（保持有符号增量不变，绝不破坏插值方向）
        for (i in turrets.indices) {
            val runtime = turrets[i]
            if (!com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.isContinuousYaw(runtime.minYaw, runtime.maxYaw)) {
                continue
            }
            if (runtime.yaw > 3600f || runtime.yaw < -3600f) {
                val shift = floor((runtime.yaw / 360f).toDouble()).toFloat() * 360f
                runtime.yaw -= shift
                runtime.yawO -= shift
                runtime.syncedYaw -= shift
            }
        }

        if (tickCount % 4 == 0) {
            this.clearArrow()
            this.preventStacking()
            this.moveOnDragonTeeth()
        }

        if (!VehiclePhysics.isManaged(this)) {
            this.setDeltaMovement(this.deltaMovement.add(0.0, -computed.gravity, 0.0))
            this.move(MoverType.SELF, this.deltaMovement)
        }
        // Resolve strikes before deck support pushes intersecting entities out of the hull.
        if (!level().isClientSide && !enableAABB()) updateOBB()
        this.crushEntities()
        if (!level().isClientSide) this.collideBlocks()
        this.supportEntities()

        if (!level().isClientSide && isAlive) {
            if (onGround() && isWreck) {
                ServerSyncedEntityHandler.unregister(this)
            } else if (this.tickCount % SyncConfig.SYNC_ENTITY_INTERVAL.get() == 0) {
                ServerSyncedEntityHandler.register(this)

                // 向友方玩家同步自身 ID（轻量级，实体状态数据由 BeyondVisualEntitySyncMessage 统一发送）
                val srv = this.server
                if (srv != null) {
                    val dim = level().dimension().location()
                    val msg = EntityRelationSyncMessage(dim, friendlyIds = listOf(id))
                    for (player in srv.playerList.players) {
                        if (player.isAlive && SeekTool.IS_FRIENDLY.test(player, this)) {
                            sendPacketTo(player, msg)
                        }
                    }
                }
            }
        }

        if (this.hasEnergyStorage() && this.tickCount % 20 == 0) {
            for (stack in this.inventory.getItems()) {
                val neededEnergy: Int = this.maxEnergy - this.energy
                if (neededEnergy <= 0) break

                val energyCap = stack.getCapability(ForgeCapabilities.ENERGY).resolve()
                if (energyCap.isEmpty) continue

                val energyStorage = energyCap.get()
                val stored = energyStorage.energyStored
                if (stored <= 0) continue

                val energyToExtract = Math.min(stored, neededEnergy)
                val extracted = energyStorage.extractEnergy(energyToExtract, false)
                this.energy += extracted
            }
        }

        // Event-driven: update immediately when inventory changed (dirty flag from setChanged).
        // Periodic scan (every 20 ticks) serves only as drift-correction safety net
        // for external changes (e.g. hopper insertion, player picking up ammo from ground).
        if (this.level() is ServerLevel && (inventoryDirty || tickCount % BACKUP_AMMO_UPDATE_INTERVAL == 0)) {
            inventoryDirty = false
            updateBackupAmmoCount()
        }

        hornVolume *= 0.5f

        if (hasDecoy() && level() is ServerLevel) {
            decoyItemCount = countDecoyItem()
            // 创造弹药盒可无限供弹：即使载具物品栏内没有诱饵物品也能装填。
            val hasInfiniteDecoyAmmo = hasCreativeAmmoBoxCached()
            if (this.hasSmokeDecoy()) {
                releaseSmokeDecoy(getTurretVector(0, 1f))
            } else {
                releaseDecoy()
            }

            if (decoyReloadCoolDown > 0) {
                if ((decoyItemCount > 0 || hasInfiniteDecoyAmmo) && decoyCount == 0) {
                    decoyReloadCoolDown--
                } else {
                    decoyReloadCoolDown = getDecoyReloadTime()
                }
            }

            if (decoyReloadCoolDown == 0 && (decoyItemCount > 0 || hasInfiniteDecoyAmmo) && decoyCount == 0) {
                reloadDecoy(this)
            }
        }

        if (level().isClientSide) {
            val physicsSpeed = VehiclePhysics.speedBlocksPerTick(this)
            val sample = if (physicsSpeed.isFinite()) physicsSpeed else positionO.vectorTo(position()).length()
            absoluteSpeedLerp = Mth.lerp(0.2, absoluteSpeedLerp, sample)
            absoluteSpeed = absoluteSpeedLerp
        }

        if (usesQuaternionBody()) {
            if (!this.level().isClientSide) {
                bodyQuat.normalize()
                syncEulerFromBody()
                entityData.set(BODY_QX, bodyQuat.x)
                entityData.set(BODY_QY, bodyQuat.y)
                entityData.set(BODY_QZ, bodyQuat.z)
                entityData.set(BODY_QW, bodyQuat.w)
            } else {
                syncEulerFromBody()
            }
        }

        lowHealthWarning()
        if (!this.enableAABB()) {
            this.handlePartDamaged(this)
            // 处理部件血量
            this.handlePartHealth()
            // 物理托管载具在 VehiclePhysics.control 捕获期间的临时位移会在 control finally 中立即回滚并统一执行 updateOBB + publishHullObbs，
            // 跳过此处被回滚前的冗余重算以避免单 Tick 重复 3 次全车 OBB 构建。
            if (!VehiclePhysics.isCapturing(this)) {
                this.updateOBB()
                // Publish after the virtual call so subclasses can finish adjusting their boxes.
                if (!level().isClientSide) {
                    VehiclePhysics.publishHullObbs(this)
                    updateJumpPadContact()
                }
            }
        }

        if (level() is ServerLevel && VehicleConfig.VEHICLE_CHUNK_LOADING.get() && computed.keepChunkLoaded) {
            this.keepChunkLoaded(this.position())
            this.keepChunkLoaded(position().add(deltaMovement.normalize().scale(16.0)))
        }

        computed.handLoadedPayload?.let { releaseHandPayload(this, it) }
        if (!level().isClientSide && !isRemoved) resolveAutomation(computed)?.tick()
    }

    /**
     * Returns whether this vehicle (or any of its passengers) carries a Creative
     * Ammo Box, using a **per-tick cache** to avoid redundant inventory scans.
     *
     * The result is recomputed at most once per tick regardless of how many
     * callers (e.g. [GunEventHandler.gunTick] and [updateBackupAmmoCount]) ask
     * within the same tick.
     *
     * @return `true` if a Creative Ammo Box is available to this vehicle this tick
     */
    fun hasCreativeAmmoBoxCached(): Boolean {
        // tickCount equality — exact single-tick freshness guarantee.
        if (tickCount != creativeAmmoBoxCacheTick) {
            cachedCreativeAmmoBox = InventoryTool.hasCreativeAmmoBox(this)
            creativeAmmoBoxCacheTick = tickCount
        }
        return cachedCreativeAmmoBox
    }

    /**
     * Forces the chunk at [chunkPos] to stay loaded via a POST_TELEPORT ticket.
     *
     * @param chunkPos target chunk position
     */
    private fun keepChunkLoaded(chunkPos: ChunkPos) {
        (level() as ServerLevel).chunkSource.addRegionTicket(
            TicketType.POST_TELEPORT, chunkPos, 3, this.id
        )
    }

    /**
     * Keeps the vehicle's current chunk and the chunk ahead of it (based on
     * current velocity) loaded, to prevent entity pop-in during fast movement.
     *
     * Only issues two distinct [net.minecraft.server.level.ServerChunkCache.addRegionTicket] calls when the two positions
     * actually fall in different chunks — avoids a redundant ticket when the
     * vehicle is stationary or moving slowly within one chunk boundary.
     */
    open fun keepChunkLoaded(position: Vec3) {
        val currentChunk = ChunkPos(BlockPos.containing(position))
        keepChunkLoaded(currentChunk)

        // Only add a second ticket when the look-ahead position is in a different chunk.
        val aheadPos = position.add(deltaMovement.normalize().scale(16.0))
        val aheadChunk = ChunkPos(BlockPos.containing(aheadPos))
        if (aheadChunk != currentChunk) {
            keepChunkLoaded(aheadChunk)
        }
    }

    fun vehicleRadar() {
        if (!SyncConfig.SYNC_ENTITY_OVER_RANGE.get()) return
        val radars = computed().radar ?: return
        val level = this.level()
        if (level !is ServerLevel) return

        val player = EntityFindUtil.findPlayer(level(), lastDriverUUID)
        if (player !is Player) return

        for (radarInfo in radars) {
            val dirVec = getRadarVec(1f, radarInfo.direction)
            val baseYRot = -getYRotFromVector(dirVec) + 180

            val config = RadarScanner.RadarConfig(
                owner = player,
                center = position(),
                radius = radarInfo.range.toDouble(),
                sweepAngle = radarInfo.angle.toDouble(),
                yRot = baseYRot,
                rotationSpeed = radarInfo.rotateSpeed.toDouble(),
                searchType = RadarScanner.SearchType.VEHICLES,
                minTargetHeight = radarInfo.minTargetHeight,
                maxTargetHeight = radarInfo.maxTargetHeight,
                shareWithTeammates = radarInfo.shareWithTeammates,
                showIcon = false,
                sourceId = "vehicle_${this.id}",
                affectedByStealthTarget = radarInfo.affectedByStealthTarget
            )

            RadarScanner.sendRadarConfig(config, level)
            RadarScanner.scan(level, config).sendToClients(player, level, config.shareWithTeammates)
        }
    }

    fun getRadarVec(partialTicks: Float, direction: String): Vec3 =
        resolveShootDirection(direction, partialTicks) ?: getViewVector(partialTicks)

    override fun canFreeze() = false

    private var lastObbSignature1: Long = Long.MIN_VALUE
    private var lastObbSignature2: Long = Long.MIN_VALUE
    private var cachedBoneObbNamesSourceSize: Int = -1
    private var cachedBoneObbNames: Set<String> = emptySet()

    internal fun hasCustomUpdateObbOverride(): Boolean =
        CUSTOM_UPDATE_OBB_CACHE.computeIfAbsent(this.javaClass) { cls: Class<*> ->
            runCatching { cls.getMethod("updateOBB").declaringClass !== VehicleEntity::class.java }.getOrDefault(true)
        }

    private fun computeObbPoseSignature(): Pair<Long, Long> {
        var h1 = 1469598103934665603L
        h1 = h1 * 1099511628211L + java.lang.Double.doubleToRawLongBits(x)
        h1 = h1 * 1099511628211L + java.lang.Double.doubleToRawLongBits(y)
        h1 = h1 * 1099511628211L + java.lang.Double.doubleToRawLongBits(z)
        h1 = h1 * 1099511628211L + java.lang.Float.floatToRawIntBits(yRot).toLong()
        h1 = h1 * 1099511628211L + java.lang.Float.floatToRawIntBits(xRot).toLong()
        h1 = h1 * 1099511628211L + java.lang.Float.floatToRawIntBits(roll).toLong()
        val pq = physicsRotation
        if (pq != null) {
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(pq.x).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(pq.y).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(pq.z).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(pq.w).toLong()
        } else if (usesQuaternionBody()) {
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(bodyQuat.x).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(bodyQuat.y).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(bodyQuat.z).toLong()
            h1 = h1 * 31L + java.lang.Float.floatToRawIntBits(bodyQuat.w).toLong()
        }

        var h2 = boneRuntime.currentPoseSignature(1f)
        h2 = h2 * 31L + boneRuntime.modelGeneration
        h2 = h2 * 31L + this.obb.size.toLong()
        h2 = h2 * 31L + (if (sympatheticDetonated) 1L else 0L)
        h2 = h2 * 31L + (if (physicsBoundsOnly) 1L else 0L)
        h2 = h2 * 31L + java.lang.Float.floatToRawIntBits(rudderRot).toLong()
        h2 = h2 * 31L + java.lang.Float.floatToRawIntBits(leftWheelRot).toLong()
        h2 = h2 * 31L + java.lang.Float.floatToRawIntBits(rightWheelRot).toLong()
        return h1 to h2
    }

    private fun OBBInfo.customObbRotation(): Quaterniond = Quaterniond()
        .mul(Quaterniond(Axis.YP.rotationDegrees(customRotate.y.toFloat())))
        .mul(Quaterniond(Axis.XP.rotationDegrees(customRotate.x.toFloat())))
        .mul(Quaterniond(Axis.ZP.rotationDegrees(customRotate.z.toFloat())))

    // Resolve the same flattened cube as getOBBs(), using the renderer's partial tick.
    internal fun deckObbPose(index: Int, partial: Float): Matrix4d? {
        val box = getOBBs().getOrNull(index) ?: return null
        if (box.extents.lengthSquared() == 0.0) return null
        var cube = index
        for (info in obb) {
            val count = info.getOBBs().size
            if (cube >= count) {
                cube -= count
                continue
            }
            val bone = info.bone
            if (bone != null) {
                boneRuntime.worldCubePose(bone, cube, partial)?.let { return it }
                if (count != 1 || info.size == Vec3.ZERO) return null
            }
            val pos = info.position
            val center = transformPosition(getTransformFromString(info.transform, partial), pos.x, pos.y, pos.z)
            return Matrix4d().translation(center.x, center.y, center.z)
                .rotate(getRotationFromString(info.rotation, partial)).rotate(info.customObbRotation())
        }
        return null
    }

    open fun updateOBB() {
        val useBaseFastSkip = !hasCustomUpdateObbOverride()
        var sig1 = 0L
        var sig2 = 0L
        if (useBaseFastSkip && this.obbCache != null) {
            val (s1, s2) = computeObbPoseSignature()
            sig1 = s1
            sig2 = s2
            if (s1 == lastObbSignature1 && s2 == lastObbSignature2 &&
                (!physicsBoundsOnly || boundsOrigin == position())
            ) {
                return
            }
        }
        // 骨骼驱动条目：每 tick 从骨架**当前姿态**取每个 cube 的世界空间盒子，
        // 因此会跟随父级骨骼（炮塔 yaw、炮管 pitch、动画）一起运动。
        val boneCubes = this.collectBoneObbCubes()

        // Deduplicate transform computation: if multiple OBBs share the same
        // transform string (e.g. several body panels under "Default"), we compute
        // the Matrix4d only once and reuse it for all of them.
        // Typical vehicle has 2–4 unique transform keys, so a small HashMap is ideal.
        val transformCache = HashMap<String?, Matrix4d>(4)
        val rotationCache = HashMap<String, Quaterniond>(4)
        // 殉爆/飞炮塔时，位于炮塔/炮管骨骼子树内的骨骼 OBB 一并失效
        val detonatedTurretBones = if (hasTurret() && sympatheticDetonated) {
            turrets.flatMap {
                listOfNotNull(
                    it.def.yawBone.takeIf { name -> name.isNotBlank() },
                    it.def.pitchBone.takeIf { name -> name.isNotBlank() }
                )
            }
        } else {
            emptyList()
        }

        this.obb.forEach { obbInfo ->
            val bone = obbInfo.bone
            if (bone != null) {
                val boxes = boneCubes[bone]
                if (!boxes.isNullOrEmpty()) {
                    // 骨骼驱动：每个 cube 一个独立的世界空间有向盒，朝向/位置都来自当前骨架姿态
                    val obbs = obbInfo.ensureOBBs(boxes.size)
                    val zeroExtents = detonatedTurretBones.isNotEmpty() &&
                            this.boneRuntime.isBoneUnder(bone, detonatedTurretBones)
                    for (i in boxes.indices) {
                        val box = boxes[i]
                        val obb = obbs[i]
                        if (zeroExtents) {
                            obb.setExtents(Vector3d(0.0, 0.0, 0.0))
                        } else {
                            obb.setExtents(Vector3d(box.halfExtents.x, box.halfExtents.y, box.halfExtents.z))
                        }
                        obb.center.set(box.center.toVector3d())
                        obb.updateRotation(box.rotation)
                    }
                    return@forEach
                }
                this.warnBoneObbMissing(bone)
                // 模型/骨骼不可用：回退到下面数据中的 Size/Position 数值盒
            }

            // Compute or retrieve cached transform for this key.
            val transform = transformCache.getOrPut(obbInfo.transform) {
                this.getTransformFromString(obbInfo.transform)
            }
            val baseRotation = rotationCache.getOrPut(obbInfo.rotation) {
                this.getRotationFromString(obbInfo.rotation)
            }

            val customRotation = obbInfo.customObbRotation()

            // 只有载具殉爆/飞炮塔才让炮塔 OBB 失效；普通受损或车体低血不改变 OBB。
            val zeroExtents = hasTurret() && sympatheticDetonated
                    && (obbInfo.transform?.startsWith("Turret") == true || obbInfo.transform?.startsWith("Barrel") == true)

            val obb = obbInfo.ensureOBBs(1)[0]
            val worldPos = this.transformPosition(
                transform, obbInfo.position.x, obbInfo.position.y, obbInfo.position.z
            )
            if (zeroExtents) {
                obb.setExtents(Vector3d(0.0, 0.0, 0.0))
            } else {
                obb.setExtents(Vector3d(obbInfo.size.x, obbInfo.size.y, obbInfo.size.z))
            }
            obb.center.set(Vec3(worldPos.x, worldPos.y, worldPos.z).toVector3d())
            obb.updateRotation(baseRotation)
            obb.rotation.mul(customRotation)
        }

        // cube 数变化（模型替换、/reload）后，按条目展开的 OBB 缓存需要重建
        val cached = this.obbCache
        if (cached != null && cached.size != this.obb.sumOf { it.getOBBs().size }) {
            this.obbCache = null
        }
        if (physicsBoundsOnly) {
            val bounds = if (getOBBs().isEmpty()) super.makeBoundingBox()
                else VehicleMotionUtils.calculateCombinedAABBOptimized(this)
            boundsOrigin = position()
            relativePhysicsBounds = bounds.move(-x, -y, -z)
            boundingBox = bounds
        }
        if (useBaseFastSkip) {
            if (sig1 == 0L && sig2 == 0L) {
                val (s1, s2) = computeObbPoseSignature()
                lastObbSignature1 = s1
                lastObbSignature2 = s2
            } else {
                lastObbSignature1 = sig1
                lastObbSignature2 = sig2
            }
        }
    }

    /** 收集所有骨骼驱动条目需要的「骨骼名 -> 当前姿态世界空间盒子」。 */
    private fun collectBoneObbCubes(): Map<String, List<VehicleBoneRuntime.WorldBox>> {
        val currentObbs = this.obb
        if (currentObbs.size != cachedBoneObbNamesSourceSize) {
            val names = LinkedHashSet<String>(currentObbs.size)
            for (info in currentObbs) {
                val b = info.bone
                if (b != null) names.add(b)
            }
            cachedBoneObbNames = names
            cachedBoneObbNamesSourceSize = currentObbs.size
        }
        if (cachedBoneObbNames.isEmpty()) return emptyMap()
        return this.boneRuntime.worldCubes(cachedBoneObbNames)
    }

    /** 模型/骨骼缺失时，每个模型资源代际只告警一次。 */
    private fun warnBoneObbMissing(bone: String) {
        val generation = this.boneRuntime.modelGeneration
        if (generation != this.obbBoneGeneration) {
            this.obbBoneGeneration = generation
            this.obbBoneWarned.clear()
        }
        if (this.obbBoneWarned.add(bone)) {
            Mod.LOGGER.warn(
                "Vehicle {} has no model bone '{}' for its OBB geometry; using authored Size/Position fallback",
                this.type.descriptionId, bone
            )
        }
    }

    private fun updateVehicleLoopSound() {
        val data = computed()
        val sound = data.loopSound
        if (isWreck || isRemoved || sound.location == SoundEvents.EMPTY.location ||
            data.loopSoundRange <= 0f || data.loopSoundVolume <= 0f) {
            SpatialSound.stopLoop(this, "vehicle_loop")
            return
        }

        SpatialSound.loopWhile(this, "vehicle_loop", sound, true, range = data.loopSoundRange,
            volume = data.loopSoundVolume, pitch = 1f)
    }

    private fun updateDiveSound() {
        val sound = computed().diveSound
        // 物理托管载具的 deltaMovement 不再更新，垂直速度改读物理同步值（方块/tick）。
        val verticalMotion = VehiclePhysics.worldMotion(this).y
        if (sound.location == SoundEvents.EMPTY.location || onGround() || verticalMotion >= -0.4) {
            SpatialSound.stopLoop(this, "dive")
            return
        }

        val pitch = getAttitudePitch(1f)
        val angle = (minOf(pitch, 180f - pitch) - 5f).coerceAtLeast(0f) / 85f
        val volume = ((-verticalMotion - 0.4) * angle * 0.2).coerceIn(0.0, 5.0).toFloat()
        SpatialSound.loopWhile(this, "dive", sound, volume > 0f, range = 1024, volume = volume * 3f)
    }

    private fun updateLoopSounds() {
        // The old three-tick ramp peaked at three times the base volume.
        val gain = 3f * ((mc.player?.tickCount ?: 0) * 0.01f).coerceIn(0f, 1f)
        SpatialSound.loopWhile(this, "horn", hornSound, hornWorking(),
            category = SoundSource.PLAYERS, volume = hornVolume.coerceAtLeast(0f) * 3f)

        val weapons = gunDataMap
        firingSounds.removeIf { name ->
            val stopped = name !in weapons || !isWeaponFiring(name) || getShootSoundInstance(name) == SoundEvents.EMPTY
            if (stopped) SpatialSound.stopLoop(this, "fire:$name")
            stopped
        }
        for (name in weapons.keys) {
            if (!isWeaponFiring(name)) continue
            val sound = getShootSoundInstance(name)
            if (sound == SoundEvents.EMPTY) continue
            firingSounds.add(name)
            SpatialSound.loopWhile(this, "fire:$name", sound, true,
                volume = weaponShootingVolume(name) * gain, pitch = weaponShootingPitch(name).coerceAtLeast(0.01f),
                position = getShootPos(name, 1f))
        }
    }

    open fun getShootSoundInstance(weaponName: String): SoundEvent {
        val gunData = getGunData(weaponName) ?: return SoundEvents.EMPTY

        return gunData.get(GunProp.SOUND_INFO).fireSoundInstances ?: SoundEvents.EMPTY
    }

    open fun isWeaponFiring(weaponName: String): Boolean {
        val gunData = getGunData(weaponName) ?: return false
        return gunData.shootTimer.get() > 0
    }

    open fun weaponShootingVolume(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 0f
        return gunData.shootTimer.get() * 0.15f
    }

    open fun weaponShootingPitch(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 1f
        return (0.98f + gunData.shootTimer.get() * 0.01f - (if (gunData.heat.get() > 80) (gunData.heat.get() - 80) * 0.01 else 0.0)).toFloat()
    }

    protected fun updateBackupAmmoCount() {
        for (i in 0..<this.maxPassengers) {
            val currentData = getGunData(i) ?: continue

            if (!currentData.useBackpackAmmo()) {
                if (currentData.backupAmmoCount.get() != 0) {
                    modifyGunData(i) { it.backupAmmoCount.reset() }
                }
                continue
            }

            // Invalidate scan cache before recount — ensures countBackupAmmo()
            // always rescans the actual inventory instead of returning a stale result.
            currentData.cachedBackupAmmo = -1

            val count = currentData.countBackupAmmo(this.ammoSupplier)
            if (currentData.backupAmmoCount.get() != count) {
                modifyGunData(i) { it.backupAmmoCount.set(count) }
            }
        }
    }

    open val ammoSupplier: Entity
        /**
         * 获取开火用AmmoSupplier实体
         */
        get() = this

    open fun handlePartDamaged(obbEntity: OBBEntity) {
        VehicleEffectUtils.handlePartDamaged(this, obbEntity)
    }

    open fun handlePartHealth() {
        VehicleEffectUtils.handlePartHealth(this)
    }

    open fun addRandomParticle(
        particleOptions: ParticleOptions,
        pos: Vec3,
        randomPos: Float,
        level: Level,
        speed: Float,
        count: Int
    ) {
        VehicleEffectUtils.addRandomParticle(this, particleOptions, pos, randomPos, level, speed, count)
    }

    open fun addRandomParticle(
        particleOptions: ParticleOptions,
        pos: Vec3,
        randomPos: Float,
        level: Level,
        count: Int,
        vec3: Vec3
    ) {
        VehicleEffectUtils.addRandomParticle(this, particleOptions, pos, randomPos, level, count, vec3)
    }

    open fun defaultPartDamageEffect(pos: Vec3) {
        VehicleEffectUtils.defaultPartDamageEffect(this, pos)
    }

    open fun onTurretDamaged(pos: Vec3) {
        this.defaultPartDamageEffect(pos)
    }

    open fun onLeftWheelDamaged(pos: Vec3) {
        this.defaultPartDamageEffect(pos)
    }

    open fun onRightWheelDamaged(pos: Vec3) {
        this.defaultPartDamageEffect(pos)
    }

    open fun onEngine1Damaged(pos: Vec3) {
        this.defaultPartDamageEffect(pos)
    }

    open fun onEngine2Damaged(pos: Vec3) {
        this.defaultPartDamageEffect(pos)
    }

    open fun clearArrow() {
        if (tickCount % 5 != 0) return
        this.level().getEntities(
            this,
            this.boundingBox.inflate(0.0, 0.5, 0.0)
        ) { e -> e is AbstractArrow }
            .forEach { obj -> obj.discard() }
    }

    open fun lowHealthWarning() {
        VehicleEffectUtils.lowHealthWarning(this)
    }

    open fun turretBurnEffectPos(turretId: String = ""): Vec3? {
        return VehicleEffectUtils.turretBurnEffectPos(this, turretId)
    }

    open fun playLowHealthParticle() {
        VehicleEffectUtils.playLowHealthParticle(this)
    }

    open fun adjustTurretAngle() {
        VehicleWeaponUtils.adjustTurretAngle(this)
    }

    /**
     * 第三人称（非瞄准）视线跟随：以“视线方向（俯仰钳制 ±80°）”为世界目标，
     * 用车体旋转逆解成炮塔局部角后按原转速追随，最后硬限制炮管世界俯仰 ±80°。
     * 相比旧的 turretAutoAimFromVector（世界 yaw/pitch 反馈 + 枪口视差），
     * 这个实现在 roll 坡上不会出现极限环/死锁，也能保证世界俯仰不超限。
     */
    /**
     * 服务端接受客户端上报的炮塔控制模式与角度：
     * active=true（第一人称/瞄准）时角度由客户端直接写入；active=false（第三人称）时走旧视线追随。
     */
    open fun clampTurretAngles() {
        val turret = getTurret(0) ?: return
        val (minYaw, maxYaw) = turretYawRangeFor(turret)
        setTurretYaw(0, Mth.clamp(getTurretYaw(0), minYaw, maxYaw))
        setTurretPitch(
            0,
            Mth.clamp(
                getTurretPitch(0),
                -turretMaxPitch + customTurretMaxPitch,
                -turretMinPitch - customTurretMinPitch
            )
        )
    }

    /**
     * 控制炮塔的玩家座位对应的有效水平偏航范围（已对齐到当前 getTurretYaw(0) 附近）。
     *
     * 若坐位显式配置了 MinYaw/MaxYaw（非默认 ±514）且骨骼不在炮塔/炮管子树中，
     * 则把“坐位朝向 + 视角偏航限位”映射到炮塔本地偏航：
     * centerYaw = 坐位朝向在车体坐标系下的 local yaw，
     * 炮塔目标偏航 = centerYaw - 视角偏航，所以范围为 [centerYaw - maxYaw, centerYaw - minYaw]。
     * 然后与数据 TurretYawRange 求交，并对齐到当前角度附近。
     * 否则返回数据 TurretYawRange。
     */
    open fun effectiveTurretYawRange(): Pair<Float, Float> {
        var low = -turretMaxYaw
        var high = -turretMinYaw

        val controllerSeat = turretControllerSeatFor(0)
        val seat = computed().seats().getOrNull(controllerSeat)
        if (seat != null && (seat.minYaw > -514f || seat.maxYaw < 514f) &&
            getSeatMount(seat) == null
        ) {
            val controller = getNthEntity(controllerSeat)
            if (controller != null) {
                val centerDir = getTransformDirection(1f, controller)
                val hullRot = if (computed().physics.joints.isEmpty()) Matrix4d(getVehicleTransformWithCustomPitch(1f))
                    else getTurretMountTransformById(getTurretId(0).orEmpty(), 1f)
                hullRot.setTranslation(0.0, 0.0, 0.0)
                val invHull = Matrix4d(hullRot).invert()
                val local = invHull.transformDirection(Vector3d(centerDir.x, centerDir.y, centerDir.z))
                val horizontal = Math.sqrt(local.x * local.x + local.z * local.z)
                if (horizontal > 1.0E-4) {
                    val centerYaw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
                    val turn = 360f * Math.round((getTurretYaw(0) - centerYaw) / 360f)
                    val seatLow = centerYaw - seat.maxYaw + turn
                    val seatHigh = centerYaw - seat.minYaw + turn
                    if (low <= high) {
                        val intersectLow = maxOf(low, seatLow)
                        val intersectHigh = minOf(high, seatHigh)
                        if (intersectLow <= intersectHigh) {
                            low = intersectLow
                            high = intersectHigh
                        }
                    }
                }
            }
        }
        return low to high
    }

    open fun getSelectedWeapon(seatIndex: Int) =
        selectedWeapon.getOrElse(seatIndex) { -1 }

    open fun turretAutoAimFromVector(shootVec: Vec3, turretId: String = "") {
        VehicleWeaponUtils.turretAutoAimFromVector(this, shootVec, turretId)
    }

    open fun turretAutoAimFromUuid(uuid: String, pLiving: LivingEntity, turretId: String = "") {
        VehicleWeaponUtils.turretAutoAimFromUuid(this, uuid, pLiving, turretId)
    }

    override fun onPassengerTurned(entity: Entity) {
        this.clampRotation(entity)
    }

    val wrappedTurretYRot: Float
        get() = Mth.wrapDegrees(getTurretYaw(0))

    open val customTurretMinPitch: Float
        /**
         * @return 自定义炮塔最低俯角
         */
        get() = 0f

    open val customTurretMaxPitch: Float
        /**
         * @return 自定义炮塔最大仰角
         */
        get() = 0f

    private data class SeatMount(val turret: VehicleTurretRuntime, val followsPitch: Boolean)

    /** Infer attachment from the actual model hierarchy; nested turrets use the nearest mount. */
    private fun getSeatMount(seat: SeatInfo): SeatMount? {
        val candidates = turrets
        if (candidates.isEmpty()) return null
        val bone = boneRuntime.closestBoneAncestor(seat.position,
            candidates.flatMap { listOf(it.def.yawBone, it.def.pitchBone) }) ?: return null
        val turret = candidates.firstOrNull { it.def.yawBone == bone || it.def.pitchBone == bone } ?: return null
        return SeatMount(turret, bone == turret.def.pitchBone)
    }

    private fun clampRotation(entity: Entity) {
        val index = getSeatIndex(entity)
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return
        val seat = seats[index]

        val mount = getSeatMount(seat)
        var vec3 = getTransformDirection(1f, entity)
        if (mount?.followsPitch == true && controlsAnyTurret(index)) {
            // A controller's pitch limits must not chase the barrel it is currently aiming.
            // Strip only the barrel mount, preserving the seat's own installation rotation.
            val turret = mount.turret
            val yawFrame = getBoneTransform(turret.def.yawBone, 1f)?.rotateY(Math.PI)
            val pitchFrame = getBoneTransform(turret.def.pitchBone, 1f)?.rotateY(Math.PI)
            val direction = if (yawFrame != null && pitchFrame != null &&
                abs(pitchFrame.determinant()) > 1e-12
            ) {
                yawFrame.mul(pitchFrame.invert()).mul(getSeatTransform(index, 1f))
                    .transformDirection(Vector3d(0.0, 0.0, 1.0))
            } else null
            vec3 = if (direction != null && direction.isFinite && direction.lengthSquared() > 1e-12) {
                Vec3(direction.x, direction.y, direction.z).normalize()
            } else getTurretVectorById(turret.def.id, 1f)
        }

        val minPitch = -seat.maxPitch + customTurretMaxPitch
        val maxPitch = -seat.minPitch - customTurretMinPitch
        val f = Mth.wrapDegrees(entity.xRot - -getXRotFromVector(vec3)).toFloat()
        val f1 = Mth.clamp(f, minPitch, maxPitch)
        entity.xRotO += f1 - f
        entity.xRot = entity.xRot + f1 - f

        val minYaw = seat.minYaw
        val maxYaw = seat.maxYaw
        val f2 = Mth.wrapDegrees(entity.yRot - -getYRotFromVector(vec3)).toFloat()
        val f3 = Mth.clamp(f2, minYaw, maxYaw)
        entity.yRotO += f3 - f2
        entity.yRot = entity.yRot + f3 - f2

        // 相机已经由炮管骨骼驱动（含 "Barrel" 与 "Barrel:<id>"）时，玩家视角不需要再被硬夹到 turret ±16°；
        // 否则高灵敏度快速转视角会形成“视角撞墙、炮塔继续走”的反向观感。
        val cameraFollowsBarrel = seat.cameraPos?.direction?.startsWith("barrel", ignoreCase = true) == true
        if (!cameraFollowsBarrel && mount != null && !mount.followsPitch && controlsAnyTurret(index)) {
            if (!entity.level().isClientSide) return
            if (mc.options.cameraType != CameraType.FIRST_PERSON) return

            val f4 = Mth.wrapDegrees(entity.yRot - -getYRotFromVector(vec3)).toFloat()
            val f5 = Mth.clamp(f4, -16f, 16f)
            entity.yRotO += f5 - f4
            entity.yRot = entity.yRot + f5 - f4
        }
    }

    open fun copyEntityData(entity: Entity) {
        entity.yRot += destroyRot
        val index = getSeatIndex(entity)
        val seat = computed().seats()[index]
        val vec3 = getTransformDirection(1f, entity)
        val yaw = -getYRotFromVector(vec3).toFloat()

        if (seat.rotateWithVehicle) {
            // Follow the attachment frame, including a rotating parent bone, not just hull yaw.
            val previousYaw = -getYRotFromVector(getTransformDirection(0f, entity)).toFloat()
            entity.yRot += Mth.wrapDegrees(yaw - previousYaw)
        }

        // A hull-mounted passenger can be locked to the seat; turret controllers must still aim.
        if (getSeatMount(seat) == null && !seat.canRotateHead) {
            entity.yRot = yaw
        }

        if (!seat.canRotateBody) {
            entity.setYBodyRot(yaw)
        }
    }

    /** World-space passenger frame: origin at the main-model bone pivot, forward along +Z.
     * Model anchors face local -Z, so the half-turn changes only the frame, never its origin.
     * A missing marker falls back to the hull origin/rotation, not legacy coordinate offsets.
     */
    open fun getSeatTransform(seatIndex: Int, ticks: Float): Matrix4d {
        val bone = computed().seats().getOrNull(seatIndex)?.position
        if (!bone.isNullOrBlank()) {
            getBoneTransform(bone, ticks)?.let { return it.rotateY(Math.PI) }
        }
        return getVehicleTransform(ticks)
    }

    open fun getTransformDirection(ticks: Float, entity: Entity): Vec3 {
        val direction = getSeatTransform(getSeatIndex(entity), ticks).transformDirection(Vector3d(0.0, 0.0, 1.0))
        return if (direction.isFinite && direction.lengthSquared() > 1e-12) {
            Vec3(direction.x, direction.y, direction.z).normalize()
        } else getViewVector(ticks)
    }

    /** 客户端物理托管载具在 [partialTicks] 下的 60 Hz 平滑座位眼位，供第三人称自由视角相机与车体渲染同源对齐。 */
    fun getInterpolatedPassengerEyePosition(passenger: Entity, partialTicks: Float): Vec3? {
        if (!level().isClientSide || !VehiclePhysics.isManaged(this)) return null
        if (!hasPassenger(passenger)) return null
        val index = getSeatIndex(passenger)
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return null
        val worldPosition = getSeatTransform(index, partialTicks).getTranslation(Vector3d())
        if (!worldPosition.isFinite) return null
        val passengerType = if (passenger is RCOperatorBodyEntity) EntityType.PLAYER else passenger.type
        val yOffset = VehicleConfig.getPassengerYOffset(passengerType)
        return Vec3(
            worldPosition.x,
            worldPosition.y + yOffset + passenger.eyeHeight.toDouble(),
            worldPosition.z,
        )
    }

    public override fun positionRider(passenger: Entity, callback: MoveFunction) {
        if (!this.hasPassenger(passenger)) {
            return
        }

        val index = getSeatIndex(passenger)
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return

        passengerPos(passenger, callback, getSeatTransform(index, 1f))
    }

    open fun passengerPos(passenger: Entity, callback: MoveFunction, transform: Matrix4d) {
        val worldPosition = transform.getTranslation(Vector3d())
        val passengerType = if (passenger is RCOperatorBodyEntity) EntityType.PLAYER else passenger.type
        val yOffset = VehicleConfig.getPassengerYOffset(passengerType)
        passenger.setPos(worldPosition.x, worldPosition.y + yOffset, worldPosition.z)
        callback.accept(passenger, worldPosition.x, worldPosition.y + yOffset, worldPosition.z)
        copyEntityData(passenger)
    }

    protected var positionTransform = HashMap<String, Function<Float, Matrix4d>>()
    protected var vectorTransform = HashMap<String, Function<Float, Vec3>>()
    protected var rotationTransform = HashMap<String, Function<Float, Quaterniond>>()

    init {
        registerTransforms()
        initOBB()

        if (this.hasEnergyStorage()) {
            this.energyStorage = VehicleEnergyStorage(this)
        }
        this.isInitialized = true

        this.health = this.getMaxHealth()
    }

    protected fun registerTransforms() {
        positionTransform["VehicleFlat"] = Function { partialTicks -> this.getVehicleFlatTransform(partialTicks) }
        positionTransform["Default"] = Function { ticks -> this.getVehicleTransform(ticks) }

        vectorTransform["DeltaMovement"] = Function { _ -> VehiclePhysics.worldMotion(this).normalize() }
        vectorTransform["Up"] = Function { ticks -> this.getUpVec(ticks) }
        vectorTransform["Default"] = Function { partialTicks -> this.getViewVector(partialTicks) }

        rotationTransform["RotationsYaw"] = Function { tick -> VectorTool.combineRotationsYaw(tick, this) }
        rotationTransform["Default"] = Function { tick -> VectorTool.combineRotations(tick, this) }
    }

    open fun getTransformFromString(string: String?): Matrix4d {
        return getTransformFromString(string, 1f)
    }

    open fun getTransformFromString(string: String?, ticks: Float): Matrix4d {
        if (string != null) {
            if (string.equals("Turret", ignoreCase = true)) {
                val mainId = mainTurretIdOrNull()
                if (mainId != null) return getTurretTransformById(mainId, ticks)
            } else if (string.startsWith("Turret:", ignoreCase = true)) {
                return getTurretTransformById(string.substringAfter(':'), ticks)
            } else if (string.equals("Barrel", ignoreCase = true)) {
                val mainId = mainTurretIdOrNull()
                if (mainId != null) return getBarrelTransformById(mainId, ticks)
            } else if (string.startsWith("Barrel:", ignoreCase = true)) {
                return getBarrelTransformById(string.substringAfter(':'), ticks)
            }
        }
        return positionTransform
            .getOrDefault(string, positionTransform["Default"])!!
            .apply(ticks)
    }

    open fun getVectorFromString(string: String?): Vec3 {
        return getVectorFromString(string, 0f)
    }

    open fun getVectorFromString(string: String?, ticks: Float): Vec3 {
        if (string != null) {
            if (string.equals("Turret", ignoreCase = true)) {
                val mainId = mainTurretIdOrNull()
                if (mainId != null) return getTurretVectorById(mainId, ticks)
            } else if (string.startsWith("Turret:", ignoreCase = true)) {
                return getTurretVectorById(string.substringAfter(':'), ticks)
            } else if (string.equals("Barrel", ignoreCase = true)) {
                val mainId = mainTurretIdOrNull()
                if (mainId != null) return getBarrelVectorById(mainId, ticks)
            } else if (string.startsWith("Barrel:", ignoreCase = true)) {
                return getBarrelVectorById(string.substringAfter(':'), ticks)
            }
        }
        return vectorTransform
            .getOrDefault(string, vectorTransform["Default"])!!
            .apply(ticks)
    }

    open fun getVectorFromString(string: String, ticks: Float, seatIndex: Int): Vec3 {
        val entity = getNthEntity(seatIndex)
        return when (string) {
            "Bomb" -> {
                val cached = if (level().isClientSide && entity is Player) {
                    ClientEventHandler.cachedBombHitPos(this, entity, ticks)
                } else {
                    null
                }
                val origin = getShootPosForHud(entity, if (cached == null) 1f else ticks)
                origin.vectorTo(cached ?: bombHitPos(entity)).normalize()
            }
            "Passenger" -> if (entity != null) entity.getViewVector(ticks) else getViewVector(ticks)
            "ClientCamera" -> if (entity != null && entity.level().isClientSide) cameraDirection() else getViewVector(
                ticks
            )

            else -> getVectorFromString(string, ticks)
        }
    }

    /** Keep registered/special direction tokens ahead of identically named model bones. */
    open fun isNamedShootDirection(source: String): Boolean =
        vectorTransform.containsKey(source) || source == "Bomb" || source == "Passenger" ||
            source == "ClientCamera" ||
            source.equals("Barrel", ignoreCase = true) || source.startsWith("Barrel:", ignoreCase = true) ||
            source.equals("Turret", ignoreCase = true) || source.startsWith("Turret:", ignoreCase = true)

    /** Shared by shooting, HUD, SeekDirection and radar; named directions take precedence over model bones. */
    open fun resolveShootDirection(source: String, ticks: Float, seatIndex: Int? = null): Vec3? {
        val direction = source.trim().ifEmpty { "Default" }
        if (isNamedShootDirection(direction)) {
            return if (seatIndex == null) getVectorFromString(direction, ticks)
            else getVectorFromString(direction, ticks, seatIndex)
        }
        return getBoneDirection(direction, ticks)
    }

    open fun cameraDirection(): Vec3 {
        return Vec3(mc.gameRenderer.mainCamera.lookVector)
    }

    open fun getRotationFromString(string: String?): Quaterniond {
        return getRotationFromString(string, 1f)
    }

    open fun getRotationFromString(string: String?, ticks: Float): Quaterniond {
        if (string != null && (
                string.equals("Turret", ignoreCase = true) ||
                string.startsWith("Turret:", ignoreCase = true) ||
                string.equals("Barrel", ignoreCase = true) ||
                string.startsWith("Barrel:", ignoreCase = true)
            )
        ) {
            return Quaterniond().setFromUnnormalized(Matrix3d(getTransformFromString(string, ticks)))
        }
        return rotationTransform
            .getOrDefault(string, rotationTransform["Default"])!!
            .apply(ticks)
    }

    /**
     * @return 炮弹发射位置
     */
    open fun getShootPos(seatIndex: Int, ticks: Float): Vec3 {
        return getShootPos(getNthEntity(seatIndex), ticks)
    }

    open fun bombHitPos(entity: Entity?): Vec3 {
        val gunData = getGunData(entity)
        return if (gunData != null && level().isClientSide) {
            ProjectileCalculator.calculatePreciseImpactPoint(
                level(),
                getShootPosForHud(entity, 1f),
                getShootVec(entity, 1f),
                VehiclePhysics.worldMotion(this).length() * gunData.get(GunProp.VELOCITY),
                -getProjectileGravity(entity).toDouble()
            )
        } else {
            Vec3.ZERO
        }
    }

    /**
     * @param entity 操控载具的实体
     * @return 炮弹发射位置
     */
    open fun getShootPos(entity: Entity?, ticks: Float): Vec3 {
        val data = getGunData(getSeatIndex(entity))
        return data?.let { boneRuntime.shotPosition(it, ticks) } ?: getEyePosition(ticks)
    }

    open fun getShootPos(weaponName: String, ticks: Float): Vec3 {
        val data = getGunData(weaponName)
        return data?.let { boneRuntime.shotPosition(it, ticks) } ?: getEyePosition(ticks)
    }

    /**
     * @param entity 操控载具的实体
     * @return 所有炮弹发射位置的中心点，用于HUD瞄准
     */
    open fun getShootPosForHud(entity: Entity?, ticks: Float): Vec3 {
        val data = getGunData(getSeatIndex(entity)) ?: return getShootPos(entity, ticks)
        val name = data.get(GunProp.SHOOT_POS).shootPositionForHud.trim()
        return if (name.isNotEmpty()) getBonePosition(name, ticks) ?: getShootPos(entity, ticks)
        else getShootPos(entity, ticks)
    }

    /**
     * @param entity 操控载具的实体
     * @return 所有炮弹发射位置的方向，用于HUD瞄准
     */
    open fun getShootDirectionForHud(entity: Entity, partialTicks: Float): Vec3 {
        val data = getGunData(getSeatIndex(entity)) ?: return getViewVector(partialTicks)

        data.fireDirectionForHud()?.let { source ->
            return resolveShootDirection(source, partialTicks, getSeatIndex(entity))
                ?: getShootVec(entity, partialTicks)
        }
        // In auto mode a fixed HUD bone supplies its stable axis before the active muzzle.
        for (name in data.get(GunProp.SHOOT_POS).hudDirectionBones(data.fireIndex.get(), data.ammo.get())) {
            getBoneDirection(name, partialTicks)?.let { return it }
        }
        return getShootVec(entity, partialTicks)
    }


    open fun getShootVec(seatIndex: Int, ticks: Float): Vec3? {
        return getShootVec(getNthEntity(seatIndex), ticks)
    }

    open fun getShootVec(entity: Entity?, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getShootVec(this, entity, partialTicks)
    }

    /** 当前发射骨骼最近的炮塔；显式射向与 HUD 不改变实际挂载归属。 */
    private fun turretIndexForGun(data: GunData): Int? = VehicleShootPosBinding.turretIndex(
        data.get(GunProp.SHOOT_POS), data.fireIndex.get(), data.ammo.get(),
        turrets.map { VehicleShootPosBinding.TurretBones(it.def.id, it.def.yawBone, it.def.pitchBone) },
        boneRuntime::closestBoneAncestor
    )

    /** 供线导导弹选择当前武器的炮塔；无法关联时保留主炮塔回退。 */
    open fun getTurretIndexForGun(passenger: Entity?): Int =
        getGunData(passenger)?.let { turretIndexForGun(it) } ?: 0

    /** 按实际骨骼挂接找出该炮塔的武器，供独立弹道解算；车体武器不冒充主炮塔。 */
    open fun weaponNameForTurret(turretId: String): String? {
        val index = turrets.indexOfFirst { it.def.id == turretId }
        if (index < 0) return null
        for (seat in computed().seats()) {
            for (name in seat.weapons()) {
                val data = getGunData(name) ?: continue
                if (turretIndexForGun(data) == index) return name
            }
        }
        return null
    }

    open fun getShootVec(weaponName: String, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getShootVec(this, weaponName, partialTicks)
    }

    open fun getSeekVec(entity: Entity?, partialTicks: Float): Vec3? {
        return VehicleVecUtils.getSeekVec(this, entity, partialTicks)
    }

    open fun getSeekVec(seatIndex: Int, partialTicks: Float): Vec3? {
        return VehicleVecUtils.getSeekVec(this, getNthEntity(seatIndex), partialTicks)
    }

    open fun getPlayerLookAtEntityOnVehicle(shooter: Entity, entityReach: Double, partialTick: Float): Entity? {
        val eye = getShootPosForHud(shooter, partialTick)
        val distance = entityReach * entityReach
        val viewVec = getShootVec(shooter, partialTick)
        val entityHitResult = TraceTool.raycastClosestEntitySegmented(
            this, eye, viewVec, entityReach, 1.0, distance
        ) { p ->
            !p.isSpectator
                    && p.isAlive
                    && SeekTool.BASIC_FILTER.test(p)
                    && !p.type.`is`(ModTags.EntityTypes.DECOY)
                    && SeekTool.NOT_IN_SMOKE.test(p)
                    && p !== shooter
                    && p.vehicle != shooter.vehicle
                    && (p !is Projectile)
        }
        return entityHitResult?.entity
    }

    /**
     * @param entity 操控载具的实体
     * @return 炮弹发射时的初始速度
     */
    open fun getProjectileVelocity(entity: Entity?): Float {
        val gunData = getGunData(getSeatIndex(entity)) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (VehiclePhysics.worldMotion(this).length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(seatIndex: Int): Float {
        val gunData = getGunData(seatIndex) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (VehiclePhysics.worldMotion(this).length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (VehiclePhysics.worldMotion(this).length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(gunData: GunData?): Float {
        if (gunData == null) return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (VehiclePhysics.worldMotion(this).length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }
        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    /**
     * @param entity 操控载具的实体
     * @return 炮弹重力
     */
    open fun getProjectileGravity(entity: Entity?): Float {
        val gunData = getGunData(getSeatIndex(entity)) ?: return 0f

        return gunData.get(GunProp.GRAVITY).toFloat()
    }

    open fun getProjectileGravity(seatIndex: Int): Float {
        val gunData = getGunData(seatIndex) ?: return 0f

        return gunData.get(GunProp.GRAVITY).toFloat()
    }

    open fun getProjectileGravity(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 0f

        return gunData.get(GunProp.GRAVITY).toFloat()
    }

    open fun getProjectileGravity(gunData: GunData?): Float {
        if (gunData == null) return 0f
        return gunData.get(GunProp.GRAVITY).toFloat()
    }

    /**
     * 客户端射击位置视觉补偿用的载具速度（方块/tick）。
     *
     * 物理托管载具直接读取物理同步的世界速度（已包含重力效果）。
     * 原版路径的 [deltaMovement] 在 tick 中已经叠加了 `-Gravity`，这里把重力分量加回来，
     * 只保留实际机动带来的位移，避免移动/悬停时被重力额外拉偏。
     */
    open fun getShotVelocityCorrection(): Vec3 {
        if (VehiclePhysics.currentVelocity(this) != null) {
            return VehiclePhysics.worldMotion(this)
        }
        val gravity = computed().gravity
        return Vec3(deltaMovement.x, deltaMovement.y + gravity, deltaMovement.z)
    }

    /**
     * @param entity 操控载具的实体
     * @return 炮弹发射时的散布
     */
    open fun getProjectileSpread(entity: Entity?): Float {
        val gunData = getGunData(getSeatIndex(entity)) ?: return 0.5f

        return gunData.get(GunProp.SPREAD).toFloat()
    }

    open fun getProjectileSpread(seatIndex: Int): Float {
        val gunData = getGunData(seatIndex) ?: return 0.5f

        return gunData.get(GunProp.SPREAD).toFloat()
    }

    open fun getProjectileSpread(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 0.5f

        return gunData.get(GunProp.SPREAD).toFloat()
    }

    open fun getProjectileSpread(gunData: GunData?): Float {
        if (gunData == null) return 0.5f
        return gunData.get(GunProp.SPREAD).toFloat()
    }

    open fun destroy() {
        val finishMountDestruction = mounts.beforeDestroy()
        beforeVehicleDestruction()
        val driver = this.lastDriver
        if (this.locked && driver is Player) {
            driver.displayClientMessage(
                Component.translatable(
                    "tips.superbwarfare.vehicle.lock_destroy",
                    FormatTool.format1D(this.x),
                    FormatTool.format1D(this.y),
                    FormatTool.format1D(this.z),
                    this.displayName
                ).withStyle(ChatFormatting.RED), false
            )
        }

        VehicleDestroyUtils.destroy(this)
        finishMountDestruction()
    }

    open fun beforeVehicleDestruction() = Unit

    open fun vehicleExplosion(destroyInfo: DestroyInfo) {
        VehicleDestroyUtils.vehicleExplosion(this, destroyInfo)
    }

    open fun createCustomExplosion(): CustomExplosion.Builder = CustomExplosion.Builder(this)
        .attacker(this.lastAttacker)

    open fun crashPassengers() {
        VehicleDestroyUtils.crashPassengers(this)
    }

    open fun explodePassengers() {
        VehicleDestroyUtils.explodePassengers(this)
    }

    open fun travel() {
        if (computed().engineType == EngineType.FIXED) fixedEngine()
    }

    open fun getVehicleTransform(ticks: Float): Matrix4d {
        return this.getVehicleYOffsetTransform(ticks)
    }

    open fun getVehicleTransformWithCustomPitch(ticks: Float): Matrix4d {
        return this.getVehicleYOffsetTransform(ticks)
    }

    // From Immersive_Aircraft
    open fun getVehicleYOffsetTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getVehicleYOffsetTransform(this, partialTicks)
    }

    open fun getVehicleFlatTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getVehicleFlatTransform(this, partialTicks)
    }

    open fun getClientVehicleTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getClientVehicleTransform(this, partialTicks)
    }

    open fun hasTurret() = getTurret(0) != null

    open val turretPos: Vec3?
        get() = getTurret(0)?.pivot


    open val turretTurnXSpeed: Float
        /**
         * @return 炮塔最大俯仰速度
         */
        get() = getTurret(0)?.def?.turnSpeed?.x ?: 0f

    open val turretTurnYSpeed: Float
        /**
         * @return 炮塔最大偏航速度
         */
        get() = getTurret(0)?.def?.turnSpeed?.y ?: 0f

    open val turretMinYaw: Float
        /**
         * @return 炮塔最小偏航
         */
        get() = getTurret(0)?.def?.turretYawRange?.x ?: 0f

    open val turretMaxYaw: Float
        /**
         * @return 炮塔最大偏航
         */
        get() = getTurret(0)?.def?.turretYawRange?.y ?: 0f

    open val turretMinPitch: Float
        /**
         * @return 炮塔最小俯角
         */
        get() = getTurret(0)?.def?.barrelPitchRange?.x ?: 0f

    open val turretMaxPitch: Float
        /**
         * @return 炮塔最大仰角
         */
        get() = getTurret(0)?.def?.barrelPitchRange?.y ?: 0f

    open val barrelPosition: Vec3?
        get() = getTurret(0)?.barrelPos

    /** 按 Id 获取炮塔变换；main 走旧单炮塔路径 */
    open fun getTurretTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getTurretId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getTurretTransformById(id, partialTicks)
    }

    open fun getTurretYawTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getTurretId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getTurretTransformById(id, partialTicks)
    }

    open fun getBarrelTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getTurretId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getBarrelTransformById(id, partialTicks)
    }

    open fun getTurretVector(index: Int, partialTicks: Float): Vec3 {
        val id = getTurretId(index) ?: return getViewVector(partialTicks)
        return getTurretVectorById(id, partialTicks)
    }

    open fun getBarrelVector(index: Int, partialTicks: Float): Vec3 {
        val id = getTurretId(index) ?: return getViewVector(partialTicks)
        return getBarrelVectorById(id, partialTicks)
    }

    open fun getBarrelRotation(index: Int, partialTicks: Float): Quaterniond {
        val id = getTurretId(index) ?: return Quaterniond().setFromUnnormalized(Matrix3d(getVehicleTransform(partialTicks)))
        return getBarrelRotationById(id, partialTicks)
    }

    open fun getTurretRotation(index: Int, partialTicks: Float): Quaterniond {
        val id = getTurretId(index) ?: return Quaterniond().setFromUnnormalized(Matrix3d(getVehicleTransform(partialTicks)))
        return getTurretRotationById(id, partialTicks)
    }

    open fun getTurretTransformById(id: String, partialTicks: Float): Matrix4d =
        turretTransformRecursive(id, partialTicks, HashSet(), includeYaw = true, usePhysical = true)

    /** 炮塔安装架变换：父炮塔 yaw mount + 自身 Pivot，不含自身 yaw。 */
    open fun getTurretMountTransformById(id: String, partialTicks: Float): Matrix4d =
        turretTransformRecursive(id, partialTicks, HashSet(), includeYaw = false, usePhysical = true)

    private fun turretTransformRecursive(
        id: String,
        partialTicks: Float,
        visiting: MutableSet<String>,
        includeYaw: Boolean,
        usePhysical: Boolean = true
    ): Matrix4d {
        if (id.isBlank()) return getVehicleTransformWithCustomPitch(partialTicks)
        val turret = turretRuntime(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        if (!visiting.add(id)) return getVehicleTransformWithCustomPitch(partialTicks)
        try {
            val parentId = turret.def.parent.trim()
            val transform = if (parentId.isNotEmpty() && parentId != id && turretRuntime(parentId) != null) {
                turretTransformRecursive(parentId, partialTicks, visiting, includeYaw = true, usePhysical = usePhysical)
            } else {
                chassisTransform(getVehicleTransformWithCustomPitch(partialTicks),
                    turret.def.body.ifBlank { chassisOwner(turret.def.yawBone) }, partialTicks)
            }
            val yawPivot = turret.pivot
            transform.translate(yawPivot.x, yawPivot.y, yawPivot.z)
            // 炮塔安装倾角：作用于自身及所有子炮塔的旋转基准。
            if (turret.mountPitch != 0f) {
                transform.rotate(Axis.XP.rotationDegrees(turret.mountPitch))
            }
            if (turret.mountRoll != 0f) {
                transform.rotate(Axis.ZP.rotationDegrees(turret.mountRoll))
            }
            // Turret 只应用 yaw；pitch 属于 Barrel，保持旧 API 语义
            if (includeYaw) {
                val physicalYawDeg = if (usePhysical && (id == mainTurretIdOrNull() || computed().physics.joints.isNotEmpty())) {
                    VehiclePhysics.articulationState(this, id, partialTicks)?.let { it.turretYawRad * Mth.RAD_TO_DEG }
                } else null
                val yawDeg = physicalYawDeg ?: Mth.lerp(partialTicks, turret.yawO, turret.yaw)
                transform.rotate(Axis.YP.rotationDegrees(yawDeg))
            }
            return transform
        } finally {
            visiting.remove(id)
        }
    }

    open fun getTurretVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getTurretTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }

    /** 按 Id 获取炮管/炮口变换（多炮塔通用）：yaw → 炮管安装点 → pitch → 物理后坐滑移，物理主炮塔优先用物理伺服角 */
    open fun getBarrelTransformById(id: String, partialTicks: Float): Matrix4d {
        val turret = turretRuntime(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        val transform = getTurretTransformById(id, partialTicks)
        turret.barrelPos?.let { transform.translate(it.x, it.y, it.z) }
        val physicalMount = if (id == mainTurretIdOrNull() || computed().physics.joints.isNotEmpty()) {
            VehiclePhysics.articulationState(this, id, partialTicks)
        } else null
        val pitchDeg = physicalMount?.let { it.barrelPitchRad * Mth.RAD_TO_DEG }
            ?: Mth.lerp(partialTicks, turret.pitchO, turret.pitch)
        transform.rotate(Axis.XP.rotationDegrees(pitchDeg))
        if (physicalMount != null && physicalMount.barrelRecoilM != 0f) {
            // 车体数据系 +Z 朝前，物理驻退正行程为向炮尾（-Z）滑动
            transform.translate(0.0, 0.0, -physicalMount.barrelRecoilM.toDouble())
        }
        return transform
    }

    /** 按 Id 获取命令态炮管变换（不含物理伺服滞后，供准星目标与瞄准控制使用） */
    open fun getCommandBarrelTransformById(id: String, partialTicks: Float): Matrix4d {
        val turret = turretRuntime(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        val transform = turretTransformRecursive(id, partialTicks, HashSet(), includeYaw = true, usePhysical = false)
        turret.barrelPos?.let { transform.translate(it.x, it.y, it.z) }
        transform.rotate(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, turret.pitchO, turret.pitch)))
        return transform
    }

    open fun getBarrelVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getBarrelTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }

    /** 按 Id 获取炮塔/炮管的旋转 */
    open fun getTurretRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getTurretTransformById(id, partialTicks)))

    open fun getBarrelRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getBarrelTransformById(id, partialTicks)))

    open fun transformPosition(transform: Matrix4d, x: Double, y: Double, z: Double): Vector4d {
        return transform.transform(Vector4d(x, y, z, 1.0))
    }

    open fun handleClientSync() {
        // Keep vanilla targets as a fallback if the physics stream stops.
        VehiclePhysics.clientPose(this)?.rigid?.let {
            setPos(it.position.x, it.position.y, it.position.z)
            return
        }
        if (!level().isClientSide) {
            serverYaw = yRot
            serverPitch = xRot
        }

        if (!VehiclePhysics.isManaged(this) && isControlledByLocalInstance) {
            interpolationSteps = 0
            syncPacketPositionCodec(x, y, z)
        }
        if (interpolationSteps <= 0) {
            return
        }

        val interpolatedX = x + (xO - x) / interpolationSteps.toDouble()
        val interpolatedY = y + (yO - y) / interpolationSteps.toDouble()
        val interpolatedZ = z + (zO - z) / interpolationSteps.toDouble()

        if (!usesQuaternionBody()) {
            val diffY = Mth.wrapDegrees(serverYaw - this.yRot)
            val diffX = Mth.wrapDegrees(serverPitch - this.xRot)

            this.yRot += 0.1f * diffY
            this.xRot += 0.1f * diffX
        }

        setPos(interpolatedX, interpolatedY, interpolatedZ)

        --interpolationSteps
    }

    override fun lerpTo(
        x: Double,
        y: Double,
        z: Double,
        yaw: Float,
        pitch: Float,
        interpolationSteps: Int,
        interpolate: Boolean
    ) {
        // 原生根实体也走此路径。它们使用 1 tick 的权威跟踪加 partialTick
        // 插值；旋转由同步的 BODY_Q* 四元数单独承载。历史遗留的 10 tick 追赶
        // 仅保留给非托管回退路径。
        this.xO = x
        this.yO = y
        this.zO = z
        this.serverYaw = yaw
        this.serverPitch = pitch
        this.interpolationSteps = if (VehiclePhysics.isManaged(this)) 1 else 10
    }

    internal var fastRopeQueue: FastRopeQueue? = null

    open fun createFastRope(rider: LivingEntity, seat: Int): FastRopeEntity? =
        if (rider is ServerPlayer) createFastRope(rider, seat) else ModEntities.FAST_ROPE.get().create(level())

    open fun createFastRope(player: ServerPlayer, seat: Int): FastRopeEntity? =
        ModEntities.FAST_ROPE.get().create(level())

    open fun getFastRopeBone(seat: Int): String? {
        val data = computed()
        if (this is RCEntity || !(data.fastRopeEnabled ?: (vehicleType == VehicleType.HELICOPTER))) return null
        return data.seats().getOrNull(seat)?.resolveFastRopePosition()
    }

    @JvmOverloads
    open fun getFastRopeAnchor(bone: String, partial: Float = 1f): Vec3? =
        getBonePosition(bone, partial)?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }

    open fun isStableForFastRope() = !onGround()

    internal var ropeExit: Pair<LivingEntity, Vec3>? = null

    override fun getDismountLocationForPassenger(passenger: LivingEntity): Vec3 {
        ropeExit?.let { if (it.first === passenger) return it.second }
        val index = this.getTagSeatIndex(passenger)
        return if (index < 0) {
            super.getDismountLocationForPassenger(passenger)
        } else {
            this.getDismountLocationForIndex(passenger, index)
        }
    }

    /**
     * 获取第N个乘客的下车位置；骨骼不可用时使用原有地面/碰撞检查回退。
     *
     * @param passenger 乘客
     * @param index     座位
     * @return 下车的位置
     */
    open fun getDismountLocationForIndex(passenger: LivingEntity, index: Int): Vec3 {
        val name = computed().seats().getOrNull(index)?.dismountInfo?.position
        if (!name.isNullOrBlank()) {
            val anchor = getBonePosition(name, 1f)
            if (anchor != null && anchor.x.isFinite() && anchor.y.isFinite() && anchor.z.isFinite()) {
                VehicleDismountUtils.findSafePlacement(this, passenger, anchor)?.let { placement ->
                    passenger.pose = placement.pose
                    return placement.position
                }
            }
        }
        return dismount(passenger)
    }

    open fun dismount(passenger: LivingEntity): Vec3 {
        val vec3d = VehicleMiscUtils.getDismountOffset(
            this,
            (bbWidth * Mth.SQRT_OF_TWO).toDouble(),
            (passenger.bbWidth * Mth.SQRT_OF_TWO).toDouble()
        )
        val ox = x - vec3d.x
        val oz = z + vec3d.z
        val exitPos = BlockPos(ox.toInt(), y.toInt(), oz.toInt())
        val floorPos = exitPos.below()
        if (!level().isWaterAt(floorPos)) {
            val preferred = Vec3(ox, y, oz)
            VehicleDismountUtils.findSafePlacement(this, passenger, preferred, exactPreferred = false)?.let { placement ->
                passenger.pose = placement.pose
                return placement.position
            }
        }
        return super.getDismountLocationForPassenger(passenger)
    }

    open fun getEjectionPosition(passenger: LivingEntity, index: Int): Vec3 {
        val name = computed().seats().getOrNull(index)?.dismountInfo?.ejectPosition?.trim()
        if (name.isNullOrEmpty()) return passenger.position()
        return getBonePosition(name, 1f)?.takeIf { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }
            ?: passenger.position()
    }

    open fun allowEjection(seatIndex: Int) =
        computed().seats().getOrNull(seatIndex)?.dismountInfo?.canEject ?: false

    open fun removeSeatIndexTag(entity: Entity) {
        entity.persistentData.remove(TAG_SEAT_INDEX)
    }

    open fun getEjectionMovement(entity: LivingEntity?, index: Int): Vec3 {
        val motion = VehiclePhysics.worldMotion(this)
        val dismountInfo = this.computed().seats().getOrNull(index)?.dismountInfo ?: return motion

        val direction = dismountInfo.ejectDirection.trim().takeIf { it.isNotEmpty() }
            ?.let { getBoneDirection(it, 1f) }
            ?.takeIf { it.lengthSqr() > 0.0 }
            ?: getUpVec(1f)
        return motion.add(direction.scale(dismountInfo.ejectForce))
    }

    open val vehicleIcon: ResourceLocation?
        get() = computed().vehicleIcon

    open fun allowFreeCam() = computed().allowFreeCam

    open fun getUpVec(ticks: Float): Vec3 {
        val transform = getVehicleTransform(ticks)
        val force0 = transformPosition(transform, 0.0, 0.0, 0.0)
        val force1 = transformPosition(transform, 0.0, 1.0, 0.0)
        return Vec3(force0.x, force0.y, force0.z).vectorTo(Vec3(force1.x, force1.y, force1.z))
    }

    open fun getRightVec(ticks: Float): Vec3 {
        val transform = getVehicleTransform(ticks)
        val force0 = transformPosition(transform, 0.0, 0.0, 0.0)
        val force1 = transformPosition(transform, -1.0, 0.0, 0.0)
        return Vec3(force0.x, force0.y, force0.z).vectorTo(Vec3(force1.x, force1.y, force1.z))
    }

    // 本方法留空
    override fun push(pX: Double, pY: Double, pZ: Double) {}

    /** 主炮塔兼容重载：委托到主物理炮塔或 0 号炮塔，并优先采用本地炮手预测角。 */
    open fun getTurretYaw(pPartialTick: Float): Float {
        return predictedGunLay?.yawDeg ?: getTurretYaw(0, pPartialTick)
    }

    /** 主炮塔兼容重载：委托到主物理炮塔或 0 号炮塔，并优先采用本地炮手预测角。 */
    open fun getTurretPitch(pPartialTick: Float): Float {
        return predictedGunLay?.pitchDeg ?: getTurretPitch(0, pPartialTick)
    }

    open fun getBarrelVector(pPartialTicks: Float): Vec3 = getBarrelVector(0, pPartialTicks)

    open fun getCameraPos(entity: Entity, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getCameraPos(this, entity, partialTicks)
    }

    open fun cameraDirection(entity: Entity, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getCameraDirection(this, entity, partialTicks)
    }

    open fun getZoomPos(entity: Entity, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getZoomPos(this, entity, partialTicks)
    }

    open fun getZoomDirection(entity: Entity, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getZoomDirection(this, entity, partialTicks)
    }

    override fun isAlwaysTicking(): Boolean {
        return true
    }

    private fun tom6ManualChaseCamera(): Boolean =
        level().isClientSide && localPlayer?.vehicle === this &&
            ManualAircraftControls.active(localPlayer) && !ManualAircraftControls.followsLook(this)

    private fun tom6FreelookHeld(): Boolean =
        level().isClientSide && localPlayer?.takeIf { it.vehicle === this }?.let { ClientEventHandler.isFreeCam(it) } == true

    open fun useAircraftCamera(seatIndex: Int): Boolean {
        val data = computed()
        if (data.engineType == EngineType.TOM6) {
            return (tom6FreelookHeld() || tom6ManualChaseCamera()) && !ClientEventHandler.zoom
        }
        return isAerialVehicle && seatIndex == 0
    }

    open val mouseSensitivity: Double
        get() {
            val data = computed()
            if (data.engineType == EngineType.TOM6) {
                return when {
                    tom6FreelookHeld() -> 0.3
                    tom6ManualChaseCamera() -> data.mouseSensitivity
                    else -> 0.0
                }
            }
            return data.mouseSensitivity
        }

    open val passengerRenderScale: Float
        get() = computed().passengerRenderScale

    open val mass: Float
        get() = computed().mass

    override fun setDeltaMovement(pDeltaMovement: Vec3) {
        if (!pDeltaMovement.x.isFinite() || !pDeltaMovement.y.isFinite() || !pDeltaMovement.z.isFinite()) return
        VehiclePhysics.velocityChanged(this, deltaMovement, pDeltaMovement)
        if (VehiclePhysics.isManaged(this)) {
            super.setDeltaMovement(pDeltaMovement)
            return
        }
        val currentMomentum = this.deltaMovement

        // 计算当前速度和新速度的标量大小
        val currentSpeedSq = currentMomentum.lengthSqr()
        val newSpeedSq = pDeltaMovement.lengthSqr()

        // 只在新速度大于当前速度时（加速过程）进行检查
        if (newSpeedSq > currentSpeedSq) {
            // 计算加速度向量
            val acceleration = pDeltaMovement.subtract(currentMomentum)

            // 检查加速度大小是否超过阈值
            if (acceleration.lengthSqr() > 8) {
                // 限制加速度不超过阈值
                val limitedAcceleration = acceleration.normalize().scale(0.125)
                val finalMomentum = currentMomentum.add(limitedAcceleration)

                super.setDeltaMovement(finalMomentum)
                return
            }
        }
        // 对于减速或允许的加速，直接设置新动量
        super.setDeltaMovement(pDeltaMovement)
    }

    override fun addDeltaMovement(pAddend: Vec3) {
        if (VehiclePhysics.isManaged(this)) {
            setDeltaMovement(deltaMovement.add(pAddend))
            return
        }
        var pAddend = pAddend
        val length = pAddend.length()
        if (length > 0.1) pAddend = pAddend.scale(0.1 / length)

        super.addDeltaMovement(pAddend)
    }

    /**
     * 玩家在载具上的灵敏度调整
     *
     * @param original   原始灵敏度
     * @param zoom       是否在载具上瞄准
     * @param seatIndex  玩家座位
     * @param isOnGround 载具是否在地面
     * @return 调整后的灵敏度
     */
    open fun getSensitivity(original: Double, zoom: Boolean, seatIndex: Int, isOnGround: Boolean): Double {
        val data = computed()
        if (data.engineType == EngineType.TOM6) {
            return if (tom6FreelookHeld() || tom6ManualChaseCamera()) 0.0 else 0.6
        }
        val seat = data.seats()[seatIndex]
        val sensitivity = seat.sensitivity
        return if (zoom) sensitivity.x * original else if (mc.options.cameraType
                .isFirstPerson
        ) sensitivity.y * original else sensitivity.z * original
    }

    open val vehicleItemIcon: ResourceLocation?
        /**
         * 载具在集装箱物品上显示的贴图
         */
        get() = computed().containerIcon

    /**
     * 判断一个座位是否是封闭的（封闭载具座位具有免疫负面效果等功能）
     * 默认认为隐藏乘客的座位均为封闭座位
     *
     * @param index 位置
     */
    open fun isEnclosed(index: Int): Boolean {
        val seats = computed().seats()

        val seat = seats.getOrNull(index) ?: return false
        if (seat.isEnclosed == null) {
            return seat.hidePassenger
        }

        return seat.isEnclosed!!
    }

    open fun isEnclosed(passenger: Entity?): Boolean {
        return isEnclosed(getSeatIndex(passenger))
    }

    open fun canAbsorbPassengerDamage(passenger: Entity): Boolean = passenger !is RCOperatorBodyEntity

    /**
     * 是否禁用玩家手臂
     *
     * @param entity 玩家
     */
    open fun banHand(entity: LivingEntity?): Boolean {
        val index = getSeatIndex(entity)

        val gunData = getGunData(index)
        val seat = computed().seats().getOrNull(index) ?: return false
        return gunData != null || seat.banHand
    }

    /**
     * 是否隐藏载具上的玩家
     *
     * @return 是否隐藏
     */
    open fun hidePassenger(index: Int): Boolean {
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return false

        val seat = seats[index]
        return seat.hidePassenger
    }

    open fun hidePassenger(passenger: Entity?) = hidePassenger(getSeatIndex(passenger))

    open fun getAmmoCount(living: LivingEntity?): Int {
        val data = getGunData(getSeatIndex(living)) ?: return 0
        return getAmmo(data)
    }

    open fun getAmmoCount(seatIndex: Int): Int {
        val data = getGunData(seatIndex) ?: return 0
        return getAmmo(data)
    }

    open fun getAmmoCount(weaponName: String): Int {
        val data = getGunData(weaponName) ?: return 0
        return getAmmo(data)
    }

    open fun getAmmo(data: GunData) = if (data.useBackpackAmmo()) data.backupAmmoCount.get() else data.ammo.get()

    override fun getPickResult(): ItemStack? {
        if (!this.getRetrieveItems().isEmpty()) {
            return this.getRetrieveItems().firstOrNull()
        }
        return ContainerBlockItem.createInstance(this.type)
    }

    /**
     * 获取视角旋转
     *
     * @param zoom          是否在载具上瞄准
     * @param isFirstPerson 是否是第一人称视角
     */
    @OnlyIn(Dist.CLIENT)
    open fun getCameraRotation(partialTicks: Float, player: Player, zoom: Boolean, isFirstPerson: Boolean): Vec2? {
        return VehicleClientUtils.getCameraRotation(this, partialTicks, player, zoom, isFirstPerson)
    }

    /**
     * 获取视角位置
     *
     * @param zoom          是否在载具上瞄准
     * @param isFirstPerson 是否是第一人称视角
     */
    @OnlyIn(Dist.CLIENT)
    open fun getCameraPosition(partialTicks: Float, player: Player, zoom: Boolean, isFirstPerson: Boolean): Vec3? {
        return VehicleClientUtils.getCameraPosition(this, partialTicks, player, zoom, isFirstPerson)
    }

    override fun <T> getCapability(cap: Capability<T?>, side: Direction?): LazyOptional<T?> {
        if (cap === ForgeCapabilities.ENERGY && this.hasEnergyStorage()) {
            return energyOptional.cast<T?>()
        } else if (cap === ForgeCapabilities.ITEM_HANDLER && this.hasContainer()) {
            return itemHandler.cast<T?>()
        }
        return super.getCapability(cap, side)
    }

    override fun <T> getCapability(cap: Capability<T?>): LazyOptional<T?> {
        return this.getCapability(cap, null)
    }

    override fun invalidateCaps() {
        super.invalidateCaps()
        if (this.hasContainer()) {
            itemHandler.invalidate()
        }
        if (this.hasEnergyStorage()) {
            energyOptional.invalidate()
        }
    }

    override fun reviveCaps() {
        super.reviveCaps()
        if (this.hasContainer()) {
            itemHandler = LazyOptional.of { this.inventory }
        }
        if (this.hasEnergyStorage()) {
            energyOptional = LazyOptional.of { VehicleEnergyStorage(this) }
        }
    }

    /**
     * 瞄准时的放大倍率
     *
     * @return 放大倍率
     */
    open fun getDefaultZoom(entity: Entity?): Double {
        val gunData = getGunData(getSeatIndex(entity))
        return gunData?.get(GunProp.DEFAULT_ZOOM) ?: 1.0
    }

    open fun canCrushEntities() = true

    open fun fixedEngine() {
        this.move(MoverType.SELF, Vec3(0.0, this.deltaMovement.y, 0.0))
        if (this.onGround()) {
            this.setDeltaMovement(Vec3.ZERO)
        } else {
            this.setDeltaMovement(Vec3(0.0, this.deltaMovement.y, 0.0))
        }
    }

    open fun releaseSmokeDecoy(vec3: Vec3) = VehicleWeaponUtils.releaseSmokeDecoy(this, vec3)

    open fun releaseDecoy() = VehicleWeaponUtils.releaseDecoy(this)

    open fun countDecoyItem(): Int {
        return if (this.hasSmokeDecoy()) {
            InventoryTool.countItem(this, ModItems.VEHICLE_SMOKE_AMMO.get())
        } else {
            InventoryTool.countItem(this, ModItems.FLYING_FLARE_AMMO.get())
        }
    }

    open fun moveOnDragonTeeth() {
        VehicleMotionUtils.handleVehicleMoveOnDragonTeeth(this)
    }

    open fun collideBlocks() {
        if (computed().engineType == EngineType.FIXED) return
        VehicleMotionUtils.collideBlocks(this)
    }

    open val lastAttacker: Entity?
        get() = EntityFindUtil.findEntity(level(), lastAttackerUUID)

    private fun unsafeLanding() = vehicleType == VehicleType.AIRPLANE &&
            ((synchedGearRot > 0.15 && computed().engineType != EngineType.TOM6) ||
                    Mth.abs(roll) > 20 || Mth.abs(xRot) > 30)

    /** Server thread only. Bullet already resolved the bounce and suspension response. */
    internal fun applyTerrainImpact(impacts: TerrainImpacts) {
        val unsafe = unsafeLanding()
        val hit = impacts.drain(unsafe, roll)?.takeIf { collisionCoolDown <= 0 }
        val scrape = impacts.drainScrape(tickCount)
        if (isRemoved || isWreck || !isAlive || isPassenger) return
        val damage = maxOf(hit?.damage(unsafe, roll) ?: 0f, scrape)
        if (!damage.isFinite() || damage <= 0f) return
        if (hit != null) {
            collisionCoolDown = 4
            if (hit.verticalSpeed == null) power *= 0.8f
        }
        hurt(ModDamageTypes.causeVehicleStrikeDamage(level().registryAccess(), this, lastDriver ?: this, scrape), damage)
        if (hit != null) level().playSound(null, this, ModSounds.VEHICLE_STRIKE.get(), soundSource, 1f, 1f)
    }

    override fun move(movementType: MoverType, movement: Vec3) {
        if (VehiclePhysics.isManaged(this)) return
        val impactOrigin = if (!level().isClientSide && movementType == MoverType.SELF &&
            !entityData.get(MOUNT_STATE).isEmpty) position() else null

        super.move(movementType, movement)

        if (impactOrigin != null) {
            mounts.onImpact(impactOrigin, movement)
            if (isRemoved) return
        }
        if (lastTickSpeed < 0.2 || collisionCoolDown > 0) return
        val driver = this.lastDriver

        if (verticalCollision) {
            if (unsafeLanding()) {
                this.hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        this.level().registryAccess(),
                        this,
                        driver ?: this
                    ),
                    if (isWreck) 0f else TerrainImpacts.landingDamage(lastTickSpeed, lastTickVerticalSpeed, true, roll)
                )
                this.bounceVertical(
                    Direction.getNearest(
                        this.deltaMovement.x(),
                        this.deltaMovement.y(),
                        this.deltaMovement.z()
                    ).opposite
                )
            } else if (Mth.abs(lastTickVerticalSpeed.toFloat()) > 0.4) {
                this.hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        this.level().registryAccess(),
                        this,
                        driver ?: this
                    ),
                    if (isWreck) 0f else TerrainImpacts.landingDamage(lastTickSpeed, lastTickVerticalSpeed, false, roll)
                )
                if (!this.level().isClientSide) {
                    this.level().playSound(null, this, ModSounds.VEHICLE_STRIKE.get(), this.soundSource, 1f, 1f)
                }
                this.bounceVertical(
                    Direction.getNearest(
                        this.deltaMovement.x(),
                        this.deltaMovement.y(),
                        this.deltaMovement.z()
                    ).opposite
                )
            }
        }

        if (this.horizontalCollision) {
            this.hurt(
                ModDamageTypes.causeVehicleStrikeDamage(
                    this.level().registryAccess(),
                    this,
                    driver ?: this
                ), TerrainImpacts.wallDamage(lastTickSpeed)
            )
            this.bounceHorizontal(
                Direction.getNearest(
                    this.deltaMovement.x(),
                    this.deltaMovement.y(),
                    this.deltaMovement.z()
                ).opposite
            )
            if (!this.level().isClientSide) {
                this.level().playSound(null, this, ModSounds.VEHICLE_STRIKE.get(), this.soundSource, 1f, 1f)
            }
            collisionCoolDown = 4
            crash = true
            power *= 0.8f
        }
    }

    open fun bounceHorizontal(direction: Direction) {
        VehicleMotionUtils.bounceHorizontal(this, direction)
    }

    open fun bounceVertical(direction: Direction) {
        VehicleMotionUtils.bounceVertical(this, direction)
    }

    open fun preventStacking() {
        VehicleMotionUtils.preventStacking(this)
    }

    open fun pushNew(pX: Double, pY: Double, pZ: Double) {
        this.setDeltaMovement(this.deltaMovement.add(pX, pY, pZ))
    }

    open fun supportEntities() {
        VehicleMotionUtils.supportEntities(this)
    }

    fun getRandom(): RandomSource = this.random

    open fun crushEntities() = VehicleMotionUtils.crushEntities(this)

    open fun getForwardDirection(): Vector3f = Vector3f(
        Mth.sin(-yRot * (Math.PI.toFloat() / 180)),
        0.0f,
        Mth.cos(yRot * (Math.PI.toFloat() / 180))
    ).normalize()

    open fun getRightDirection(): Vector3f = Vector3f(
        Mth.cos(-yRot * (Math.PI.toFloat() / 180)),
        0.0f,
        Mth.sin(yRot * (Math.PI.toFloat() / 180))
    ).normalize()

    open fun getAcceleration() = absoluteSpeed - absoluteSpeedO

    open fun hasDecoy() = computed().hasDecoy

    open fun hasSmokeDecoy() = computed().smokeDecoy

    private fun usesGroundAudio() = computed().engineType.usesGroundMotor

    /**
     * 撬棍shift+右键收回载具时返还的物品
     */
    open fun getRetrieveItems(): List<ItemStack> = listOf(ContainerBlockItem.createInstance(this))

    /** 只重置写入集装箱的姿态，避免取样或复制物品时改变场上载具。 */
    open fun serializeForContainer(): CompoundTag = serializeNBT().apply {
        put("Rotation", newFloatList(0f, 0f))
        put("Motion", newDoubleList(0.0, 0.0, 0.0))
        putFloat("FallDistance", 0f)
        putBoolean("OnGround", false)
        remove("BodyQX")
        remove("BodyQY")
        remove("BodyQZ")
        remove("BodyQW")
        remove("ServerYaw")
        remove("ServerPitch")
        remove("Yaw")
        remove("Pitch")
        remove("Power")
        remove("GearUp")
        remove("GearRot")
        remove("PropellerRot")
        remove("HoverMode")
        remove("LoiterActive")
        VehiclePhysics.clearSavedPose(this)

        // 保留各炮塔的损伤和燃烧状态，炮向恢复为各自的 DefaultBarrelDirection。
        val states = getCompound("ExtraTurrets")
        for (turret in turrets) {
            val state = states.getCompound(turret.def.id)
            state.putFloat("Yaw", turret.initialYaw)
            state.putFloat("Pitch", turret.initialPitch)
            state.remove("Recoil")
            state.remove("RecoilVel")
        }
    }

    open val hudColor: Int
        get() = computed().hudColor.get()

    open var power by POWER
    open var deltaRot by DELTA_ROT
    open var decoyCount by DECOY_COUNT
    open var decoyReloadCoolDown by DECOY_RELOAD_COOLDOWN
    open var synchedPropellerRot by SYNCHED_PROPELLER_ROT
    open var decoyItemCount by DECOY_ITEM_COUNT
    open var propellerRot by PROPELLER_ROT
    open var propellerRotO = 0f
    open var planeBreak by PLANE_BREAK
    open var synchedGearRot by SYNCHED_GEAR_ROT
    open var gearUp by GEAR_UP

    open var subEngineDamaged by SUB_ENGINE_DAMAGED
    open var subEngineHealth by SUB_ENGINE_HEALTH
    open var mainEngineDamaged by MAIN_ENGINE_DAMAGED
    open var mainEngineHealth by MAIN_ENGINE_HEALTH

    open var leftWheelDamaged by L_WHEEL_DAMAGED
    open var leftWheelHealth by L_WHEEL_HEALTH
    open var rightWheelDamaged by R_WHEEL_DAMAGED
    open var rightWheelHealth by R_WHEEL_HEALTH


    /** 额外炮塔同步状态：{id: {Yaw,Pitch,SyncedYaw,SyncedPitch}}；main 仍走旧字段 */
    open var turretStates by TURRET_STATES

    open var selectedWeapon by SELECTED_WEAPON
    open var chargeProgress by CHARGE_PROGRESS

    open var serverYaw by SERVER_YAW
    open var serverPitch by SERVER_PITCH

    open var override by OVERRIDE
    open var skinId by SKIN_ID
    open var lastAttackerUUID by LAST_ATTACKER_UUID
    open var lastDriverUUID by LAST_DRIVER_UUID
    open var dogTagIcon by DOG_TAG_ICON
    open var aiTurretTargets by AI_TURRET_TARGETS

    open fun aiTurretTarget(turretId: String): String? =
        aiTurretTargets.getString(turretId).takeIf { it.isNotBlank() && it != "undefined" }

    open fun setAiTurretTarget(turretId: String, uuid: String?) {
        val tag = CompoundTag()
        aiTurretTargets.copy().let { old ->
            for (key in old.allKeys) tag.putString(key, old.getString(key))
        }
        if (uuid.isNullOrBlank() || uuid == "undefined") tag.remove(turretId) else tag.putString(turretId, uuid)
        aiTurretTargets = tag
    }

    /** 已牵引实体UUID列表（支持多目标），通过TOWING_UUIDS同步 */
    open var towingUUIDs: MutableList<String>
        get() {
            val tag = entityData.get(TOWING_UUIDS)
            val listTag = tag.getList("list", Tag.TAG_STRING.toInt())
            val result = mutableListOf<String>()
            for (i in listTag.indices) {
                result.add(listTag.getString(i))
            }
            return result
        }
        set(value) {
            val tag = CompoundTag()
            val listTag = ListTag()
            for (uuid in value) {
                listTag.add(StringTag.valueOf(uuid))
            }
            tag.put("list", listTag)
            entityData.set(TOWING_UUIDS, tag)
        }

    /** 向后兼容：返回第一个被牵引实体的UUID，未牵引时返回空字符串 */
    open var towingUUID: String
        get() = towingUUIDs.firstOrNull() ?: ""
        set(value) {
            if (value.isBlank()) {
                towingUUIDs = mutableListOf()
            } else {
                val current = towingUUIDs
                if (current.isEmpty()) {
                    towingUUIDs = mutableListOf(value)
                } else {
                    current[0] = value
                    towingUUIDs = current
                }
            }
        }

    internal var ordinaryTow = false
    open var towedByUUID by TOWED_BY_UUID

    /** 所有被牵引实体列表 */
    open val towingEntities: List<Entity>
        get() = towingUUIDs.mapNotNull { uuid ->
            if (uuid.isBlank()) null
            else EntityFindUtil.findEntity(level(), uuid)
        }

    /** 向后兼容：返回第一个被牵引实体 */
    open val towingEntity: Entity?
        get() {
            val uuid = towingUUID
            if (uuid.isBlank()) return null
            return EntityFindUtil.findEntity(level(), uuid)
        }

    open val towedByEntity: VehicleEntity?
        get() {
            if (towedByUUID.isBlank()) return null
            return EntityFindUtil.findEntity(level(), towedByUUID) as? VehicleEntity
        }

    /** 检查是否正在牵引指定实体 */
    open fun isTowing(entity: Entity): Boolean =
        entity.stringUUID in towingUUIDs

    /** 是否有任何牵引目标 */
    open fun isTowingAny(): Boolean = towingUUIDs.isNotEmpty()
    open var hornVolume by HORN_VOLUME

    open var isWreck by IS_WRECK
    open var sympatheticDetonated by SYMPATHETIC_DETONATED
    open var hoverMode by HOVER_MODE

    open val hornSound: SoundEvent
        get() = this.computed().hornSound

    open fun horn() {
        hornVolume += 0.7f
    }

    open fun hornWorking() = Math.abs(this.hornVolume) > 0.05

    open val vehicleType: VehicleType?
        get() = computed().type

    /** 遥控类载具（VehicleType.RC）专用的引擎判断；RC 本身不代表飞行器。 */
    open val isDroneEngine: Boolean
        get() = computed().engineType == EngineType.DRONE || computed().engineType == EngineType.FPV_DRONE

    /** 真正使用飞行器操控/残骸逻辑的载具：由引擎类型决定，而不是 VehicleType.RC。 */
    open val isAerialVehicle: Boolean
        get() = when (computed().engineType) {
            EngineType.AIRCRAFT,
            EngineType.HELICOPTER,
            EngineType.DRONE,
            EngineType.FPV_DRONE,
            EngineType.AIRSHIP,
            EngineType.TOM6 -> true
            else -> false
        }

    /**
     * 飞行器主驾驶是否允许鼠标直接控制座位炮塔。
     *
     * 默认关闭：飞机/直升机的主驾驶鼠标用于操控本体。像 HappiestGhast 这种
     * 使用键盘驾驶、同时由主驾驶瞄准炮塔的载具可以覆盖为 true。
     */
    open val pilotCanControlTurrets: Boolean = false

    open val isAmphibious: Boolean
        get() = VehicleMiscUtils.isAmphibious(this)

    @OnlyIn(Dist.CLIENT)
    open fun firstPersonAmmoComponent(data: GunData, player: Player?): Component {
        return VehicleClientUtils.firstPersonAmmoComponent(this, data, player)
    }

    @OnlyIn(Dist.CLIENT)
    open fun thirdPersonAmmoComponent(data: GunData, player: Player?): Component {
        return VehicleClientUtils.thirdPersonAmmoComponent(this, data, player)
    }

    override fun getOBBs(): MutableList<OBB> {
        if (this.obbCache == null) {
            // 骨骼驱动条目按 cube 展开：一个数据条目可对应多个 OBB；数值条目仍是单盒
            this.obbCache = this.obb.flatMap { it.getOBBs() }.toMutableList()
        }
        return this.obbCache!!
    }

    open fun getEnergyDataAccessor() = ENERGY

    open fun generateWreckageLoot() {
        VehicleLootUtils.generateWreckageLoot(this)
    }

    /**
     * 是否允许物理系统接管本载具；附属模组子类可覆写为 false 以使用自定义运动逻辑。
     */
    open fun allowsPhysics(): Boolean = true

    /**
     * 可选代码级动力学模型覆写；返回非 null 时优先于 JSON `Physics.Model` 与注册表自动推导。
     */
    open fun getPhysicsModelOverride(): VehiclePhysicsModel? = null

    open fun canGroundJump(): Boolean = computed().engineInfo.canJump()

    /**
     * 固定炮台/迫击炮在物理装配时是否保留实体原始欧拉角（避免静态炮台物理覆写部署朝向）。
     */
    open fun preserveStaticTurretAngles(): Boolean = computed().physics.preserveEntityAngles

    /**
     * 无乘员状态下是否仍保持主炮塔伺服锁角不下垂（如机械锁定的迫击炮或自动稳角炮台）。
     */
    open fun holdsUnmannedTurretServo(): Boolean = preserveStaticTurretAngles()

    /**
     * 可选覆写地面行驶目标极速（m/s）；返回 null 时由 JSON `EngineInfo` 自动计算。
     */
    open fun getGroundTargetSpeedMps(reversing: Boolean): Double? = null

    /**
     * 当载具 OBB 全部归属可动炮塔或缺失车身盒时，返回自定义底座碰撞盒 `(halfSize, localCenter)`（载具脚底系，米）。
     */
    open fun getFallbackHullBox(): Pair<Vec3, Vec3>? {
        val physics = computed().physics
        val half = physics.fallbackHullSize ?: return null
        val center = physics.fallbackHullCenter ?: Vec3(0.0, half.y, 0.0)
        return half to center
    }

    /**
     * 客户端注视本载具时是否显示迫击炮俯仰角/方位角/射程 HUD（附属迫击炮子类可覆写为 true）。
     */
    open fun showMortarInfoOverlay(): Boolean = false

    /**
     * 指定座位在第一人称或缩放瞄准时是否显示反坦克导弹瞄准镜遮罩（附属导弹载具可覆写）。
     */
    open fun showTowScopeOverlay(seatIndex: Int): Boolean = false

    /**
     * 火炮 HUD 激光测距是否直接使用玩家眼位而非座位缩放视点（如巨型固定轨道炮）。
     */
    open fun usePlayerEyeForArtilleryRangefinder(): Boolean = false

    companion object {
        const val TAG_SEAT_INDEX: String = "SBWSeatIndex"

        /**
         * How many ticks between environment-rate recomputations.
         *
         * Fluid-state checks ([isInLava], [isInWaterOrRain]) scan every block
         * in the entity's bounding box — expensive for large vehicles such as
         * KirovEntity.  Recomputing every 4 ticks introduces at most 0.2 s of
         * lag when the environment changes (e.g. vehicle drives into lava),
         * which is imperceptible during gameplay.
         */
        private const val ENV_RATE_RECOMPUTE_INTERVAL = 4

        /**
         * Frequency divisor for the periodic backup-ammo safety-net scan.
         *
         * With event-driven updates covering all known mutation paths (consumption,
         * ammo type switch, passenger mount, inventory changes), this periodic scan
         * serves only as drift correction for unforeseen external modifications
         * (e.g. mod compat, hopper edge cases). 100-tick (5 s) interval is sufficient.
         */
        private const val BACKUP_AMMO_UPDATE_INTERVAL = 100

        @JvmField
        val HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val OVERRIDE: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

        @JvmField
        val SKIN_ID: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

        @JvmField
        @ExcludeBvrSync("LastAttacker")
        val LAST_ATTACKER_UUID: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

        @JvmField
        val LAST_DRIVER_UUID: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

        @JvmField
        @ExcludeBvrSync("DogTagIcon")
        val DOG_TAG_ICON: EntityDataAccessor<List<List<Short>>> =
            SynchedEntityData.defineId(VehicleEntity::class.java, ModSerializers.SHORT_LIST_LIST_SERIALIZER.get())

        @JvmField
        val AI_TURRET_TARGETS: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        @JvmField
        val DELTA_ROT: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val MOUSE_SPEED_X: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val MOUSE_SPEED_Y: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        /** 载具本体四元数（仅直升机/固定翼同步） */
        @JvmField
        val BODY_QX: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val BODY_QY: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val BODY_QZ: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val BODY_QW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)
        /** 服务端 -> 客户端：当前是否处于“第一人称/瞄准的直接控制”模式（第三人称为 false） */
        @JvmField
        @ExcludeBvrSync("SelectedWeapon")
        val SELECTED_WEAPON: EntityDataAccessor<List<Int>> = SynchedEntityData.defineId(
            VehicleEntity::class.java, ModSerializers.INT_LIST_SERIALIZER.get()
        )

        @JvmField
        @ExcludeBvrSync("LeftWheelHealth")
        val L_WHEEL_HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        @ExcludeBvrSync("RightWheelHealth")
        val R_WHEEL_HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        @ExcludeBvrSync("MainEngineHealth")
        val MAIN_ENGINE_HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        @ExcludeBvrSync("SubEngineHealth")
        val SUB_ENGINE_HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val TURRET_STATES: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        @JvmField
        @ExcludeBvrSync("LeftWheelDamaged")
        val L_WHEEL_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("RightWheelDamaged")
        val R_WHEEL_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("MainEngineDamaged")
        val MAIN_ENGINE_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("SubEngineDamaged")
        val SUB_ENGINE_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val HORN_VOLUME: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SERVER_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SERVER_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val POWER: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        @ExcludeBvrSync("DecoyCount")
        val DECOY_COUNT: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        @ExcludeBvrSync("DecoyReloadCoolDown")
        val DECOY_RELOAD_COOLDOWN: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val DECOY_ITEM_COUNT: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val SYNCHED_PROPELLER_ROT: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val PROPELLER_ROT: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SYNCHED_GEAR_ROT: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val GEAR_UP: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val VEHICLE_LIGHTS_ON: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val FORWARD_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val BACK_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val LEFT_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val RIGHT_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val UP_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val DOWN_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val DECOY_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val FIRE_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val SPRINT_INPUT_DOWN: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val PLANE_BREAK: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        @ExcludeBvrSync("Energy")
        val ENERGY: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        @ExcludeBvrSync("ChargeProgress")
        val CHARGE_PROGRESS: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val IS_WRECK: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val SYMPATHETIC_DETONATED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val HOVER_MODE: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("Locked")
        val LOCKED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        // Map SeatIndex -> GunData
        protected val GUN_DATA_MAP: EntityDataAccessor<Map<String, GunData>> =
            SynchedEntityData.defineId(VehicleEntity::class.java, ModSerializers.VEHICLE_GUN_DATA_MAP_SERIALIZER.get())

        /** 盘旋参数四元数: x=centerX, y=centerZ, z=altitude, w=radius */
        @JvmField
        val LOITER_PARAMS: EntityDataAccessor<Quaternionf> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.QUATERNION)

        internal val AUTOMATION_STATE: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        /** 盘旋功能开关 */
        @JvmField
        @ExcludeBvrSync("LoiterActive")
        val LOITER_ACTIVE: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        /** 正在牵引的实体UUID列表（支持多目标牵引） */
        @JvmField
        val TOWING_UUIDS: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        @JvmField
        val MOUNT_STATE: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        /** 正在被牵引的载具UUID */
        @JvmField
        val TOWED_BY_UUID: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

        @JvmField
        val PHYSICS_CANCELLED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val CAN_JUMP_FROM_PAD: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val GRAVITY_CONTROLLER_UUID: EntityDataAccessor<Optional<UUID>> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.OPTIONAL_UUID)

        private val CUSTOM_UPDATE_OBB_CACHE = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()

        init {
            // 注册超视距同步排除：扫描 @ExcludeBvrSync 注解标记的 EntityDataAccessor 字段
            BvrSyncExclusion.scanClass(VehicleEntity::class.java)
            // 手动注册非 EntityDataAccessor 对应的 NBT key（如 Inventory 容器数据）
            BvrSyncExclusion.registerDirectKeys(
                VehicleEntity::class.java,
                "Inventory",
                "LoiterX", "LoiterY", "LoiterZ", "LoiterR",
                "PropellerRotO"
            )
        }
    }
}
