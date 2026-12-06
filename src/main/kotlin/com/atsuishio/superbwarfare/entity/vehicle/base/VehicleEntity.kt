package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.queueServerWork
import com.atsuishio.superbwarfare.advancement.CriteriaRegister
import com.atsuishio.superbwarfare.annotation.ExcludeBvrSync
import com.atsuishio.superbwarfare.capability.energy.SyncedEntityEnergyStorage
import com.atsuishio.superbwarfare.capability.energy.VehicleEnergyStorage
import com.atsuishio.superbwarfare.client.animation.entity.VehicleAnimationInstance
import com.atsuishio.superbwarfare.client.lighting.VehicleLightingHandler
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat
import com.atsuishio.superbwarfare.config.server.SyncConfig
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.DataLoader
import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.data.gun.AmmoConsumer
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehiclePropertyModifier
import com.atsuishio.superbwarfare.data.vehicle.subdata.*
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo.*
import com.atsuishio.superbwarfare.entity.IBvrSyncableEntity
import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.misc.CatapultShuttleEntity
import com.atsuishio.superbwarfare.entity.mixin.OBBHitter
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.VehicleModelEntry
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.Companion.ENV_RATE_RECOMPUTE_INTERVAL
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.Companion.OBB_GROUND_CACHE_TICKS
import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModifier
import com.atsuishio.superbwarfare.entity.vehicle.remote.RCOperatorBodyEntity
import com.atsuishio.superbwarfare.entity.vehicle.turret.DirectAimCoast
import com.atsuishio.superbwarfare.entity.vehicle.turret.DirectAimMath
import com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime
import com.atsuishio.superbwarfare.entity.vehicle.turret.WeaponStationRuntime
import com.atsuishio.superbwarfare.entity.vehicle.utils.*
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getYRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.releaseHandPayload
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.reloadDecoy
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleWeaponUtils.tryLoadHandPayload
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.ClientMouseHandler
import com.atsuishio.superbwarfare.event.GunEventHandler
import com.atsuishio.superbwarfare.init.*
import com.atsuishio.superbwarfare.inventory.handler.VehicleContainerHandler
import com.atsuishio.superbwarfare.inventory.menu.*
import com.atsuishio.superbwarfare.item.IVehicleInteract
import com.atsuishio.superbwarfare.item.container.ContainerBlockItem
import com.atsuishio.superbwarfare.item.misc.VehicleKeyItem
import com.atsuishio.superbwarfare.mixins.EntityOnGroundAccessor
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.network.message.receive.ClientVehicleItemMessage
import com.atsuishio.superbwarfare.network.message.receive.EntityRelationSyncMessage
import com.atsuishio.superbwarfare.network.message.receive.VehicleShootClientMessage
import com.atsuishio.superbwarfare.resource.model.VehicleLODModelReloadListener
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.tools.OBB.Part.*
import com.atsuishio.superbwarfare.tools.VectorTool.lerpGetEntityBoundingBoxCenter
import com.atsuishio.superbwarfare.world.saveddata.TDMSavedData
import com.google.common.collect.ImmutableList
import com.mojang.math.Axis
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive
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
import net.minecraft.world.entity.projectile.ProjectileUtil
import net.minecraft.world.entity.vehicle.DismountHelper
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.NameTagItem
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.gameevent.GameEvent
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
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
import net.minecraftforge.fluids.FluidType
import net.minecraftforge.items.ItemHandlerHelper
import net.minecraftforge.network.NetworkHooks
import net.minecraftforge.registries.ForgeRegistries
import org.joml.*
import java.util.*
import java.util.function.BiConsumer
import java.util.function.BiPredicate
import java.util.function.Consumer
import java.util.function.Function
import javax.annotation.ParametersAreNonnullByDefault
import kotlin.math.*

open class VehicleEntity(pEntityType: EntityType<*>, pLevel: Level) : Entity(pEntityType, pLevel),
    VehiclePropertyModifier, HasCustomInventoryScreen, OBBEntity, BasicGeoVehicleEntity, IBvrSyncableEntity,
    IEntityAdditionalSpawnData {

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
            this.entityData.set(GUN_DATA_MAP, value.toMap())
            // External write — must invalidate cache.
            this.gunDataMapCache = null
            this.gunDataMapWeaponKeys = null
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

        this.entityData.set(GUN_DATA_MAP, map, true)
    }

    private var obbCache: MutableList<OBB>? = null
    private var combinedAabbCache: AABB? = null
    private var combinedAabbCacheTick: Int = -1

    /** Flat array of block AABB coords [x0,y0,z0,x1,y1,z1,...], reused across the tick. */
    @JvmField
    internal var blockCollisionCoords: DoubleArray = DoubleArray(0)

    /** Number of valid entries (each = 6 doubles) in [blockCollisionCoords]. */
    @JvmField
    internal var blockCollisionCount: Int = 0

    @JvmField
    internal var blockCollisionCacheTick: Int = -1

    /** Holding a strong reference here prevents premature GC */
    @JvmField
    internal var vehicleDataStrong: VehicleData? = null

    /** Cached result of [VehicleMotionUtils.checkObbOnGround] for this vehicle. */
    private var cachedObbOnGround: Boolean = false

    /** Tick on which [cachedObbOnGround] was last computed. */
    private var obbOnGroundCacheTick: Int = Int.MIN_VALUE

    open var obb = listOf<OBBInfo>()
        protected set

    open var engineInfo: EngineInfo? = null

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
    private var weaponStationCache: List<WeaponStationRuntime>? = null

    /** 额外炮塔（数据 Turrets 中除 main 外的条目）；main 走旧字段 */
    open val turrets: List<VehicleTurretRuntime>
        get() {
            turretRuntimeCache?.let { return it }
            val list = ArrayList<VehicleTurretRuntime>()
            for (info in computed().turrets) {
                val id = info.id.trim()
                if (id.isEmpty()) continue
                if (list.any { it.def.id == id }) continue
                val runtime = VehicleTurretRuntime(info)
                if (info.maxHealth <= 0f) {
                    runtime.maxHealth = getTurretMaxHealth()
                    runtime.health = runtime.maxHealth
                }
                list.add(runtime)
            }
            turretRuntimeCache = list
            return list
        }

    /** 武器站运行时（定义来自数据，本身不持有武器） */
    open val weaponStations: List<WeaponStationRuntime>
        get() {
            weaponStationCache?.let { return it }
            val list = computed().weaponStations.map { WeaponStationRuntime(it) }
            weaponStationCache = list
            return list
        }

    open fun getTurret(index: Int): VehicleTurretRuntime? = turrets.getOrNull(index)

    open fun getTurretId(index: Int): String? = getTurret(index)?.def?.id

    open fun getTurretYaw(index: Int): Float = getTurret(index)?.yaw ?: 0f

    open fun setTurretYaw(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.yaw = value
    }

    open fun getTurretPitch(index: Int): Float = getTurret(index)?.pitch ?: 0f

    open fun setTurretPitch(index: Int, value: Float) {
        if (value.isFinite()) getTurret(index)?.pitch = value
    }

    open fun getTurretYawO(index: Int): Float = getTurret(index)?.yawO ?: 0f

    /** 渲染/脚本用插值角度 */
    open fun getTurretYaw(index: Int, partialTicks: Float): Float {
        val turret = getTurret(index) ?: return 0f
        return Mth.lerp(partialTicks, turret.yawO, turret.yaw)
    }

    open fun getTurretPitch(index: Int, partialTicks: Float): Float {
        val turret = getTurret(index) ?: return 0f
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

    open fun weaponStation(id: String?): WeaponStationRuntime? =
        if (id.isNullOrBlank()) null else weaponStations.firstOrNull {
            it.def.id == id && it.def.turret.isNotBlank()
        }

    /** 该座位是否配置了第三人称视角定位骨（用于决定第三人称是否鼠标直接控制炮塔） */
    open fun seatHasThirdPersonBone(seatIndex: Int): Boolean {
        if (seatIndex < 0) return false
        val bone = computed().seats().getOrNull(seatIndex)?.cameraBone?.thirdPersonBone
        return !bone.isNullOrBlank()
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

    /** 该座位控制的武器站 Id */
    open fun controlledWeaponStationIds(seatIndex: Int): List<String> =
        getSeat(seatIndex)?.weaponStations()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    open fun controlledWeaponStations(seatIndex: Int): List<WeaponStationRuntime> =
        controlledWeaponStationIds(seatIndex).mapNotNull { weaponStation(it) }

    /** 武器站当前控制座位：优先在线玩家，其次非空乘员 */
    open fun weaponStationControllerSeat(stationId: String): Int {
        val candidates = computed().seats().indices.filter { seatIndex ->
            controlledWeaponStationIds(seatIndex).contains(stationId)
        }
        return candidates.firstOrNull { getNthEntity(it) is Player }
            ?: candidates.firstOrNull { getNthEntity(it) != null }
            ?: -1
    }

    /** 该座位控制的第一个炮塔（HUD/脚本用，避免依赖 primary/main 座位索引） */
    open fun firstControlledTurret(seatIndex: Int): VehicleTurretRuntime? =
        controlledTurrets(seatIndex).firstOrNull()

    open fun controlsAnyTurret(seatIndex: Int): Boolean =
        controlledTurretIds(seatIndex).isNotEmpty()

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
            turret.pitch = turret.def.defaultPitch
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
        val yawInput = Mth.clamp(turret.directYawInput, -179f, 179f)
        val pitchInput = Mth.clamp(turret.directPitchInput, -89f, 89f)
        turret.directYawInput = 0f
        turret.directPitchInput = 0f
        val hasInput = yawInput != 0f || pitchInput != 0f
        val released = !hasInput && turret.directInputHeld
        turret.directInputHeld = hasInput
        if (hasInput) turret.directCoast = null
        if (released) turret.directAimAccumYaw = 0f
        // 即使没有鼠标输入也要继续解算：车体旋转时要保持炮塔的世界朝向（双稳）。

        val hullRot = Matrix4d(getVehicleTransformWithCustomPitch(1f))
        hullRot.setTranslation(0.0, 0.0, 0.0)
        val invHull = Matrix4d(hullRot).invert()
        val hullUp = hullRot.transformDirection(Vector3d(0.0, 1.0, 0.0))

        // 先把上一 tick 实际炮管方向与用户转速搬到当前车体坐标系。
        // 稳定补偿不参与惯性减速，否则松开鼠标会把反向补偿当成瞄准惯性。
        if (!turret.directAimInitialized) turret.directCoast = null
        // 非双稳炮塔：aim 跟随车体一起旋转，炮塔相对车体的角度保持不变。
        if (!turret.def.stabilized) {
            val previousHull = turret.directPreviousRotation
            if (previousHull != null && turret.directAimInitialized) {
                val delta = Matrix4d(hullRot).mul(Matrix4d(previousHull).invert())
                delta.transformDirection(turret.directAimDir)
                delta.transformDirection(turret.directAimUp)
            }
        }
        val previousYaw = turret.yaw
        val previousPitch = turret.pitch
        val motion = if (turret.def.stabilized) {
            DirectAimMath.stabilize(
                turret.directPreviousRotation.takeIf { turret.directAimInitialized }, hullRot,
                turret.yaw, turret.pitch, turret.directYawVelocity, turret.directPitchVelocity
            )
        } else {
            DirectAimMath.Motion(
                DirectAimMath.Angles(turret.yaw, turret.pitch),
                turret.directYawVelocity, turret.directPitchVelocity
            )
        }
        turret.yaw = motion.angles.yaw
        turret.pitch = motion.angles.pitch
        turret.directYawVelocity = motion.yawVelocity
        turret.directPitchVelocity = motion.pitchVelocity
        val stabilizedYaw = turret.yaw
        val stabilizedPitch = turret.pitch

        // 飞行器用相机屏幕轴，避免倒飞/大滚转时鼠标轴错乱；地面载具坚持车体上方向，
        // 否则第一人称抬头/低头时绕倾斜的相机 up 旋转会把水平鼠标输入变成炮塔自旋。
        val useCameraFrame = isAerialVehicle
        var inputUp = hullUp
        if (useCameraFrame) {
            val camUp = mc.gameRenderer.mainCamera.upVector
            if (camUp.lengthSquared() > 1.0E-8f) {
                inputUp = Vector3d(camUp.x.toDouble(), camUp.y.toDouble(), camUp.z.toDouble()).normalize()
            }
        }

        if (!turret.directAimInitialized) {
            // 必须用含 pitch 的炮管方向初始化；用 yaw-only 的 turret 向量会在
            // 鼠标释放重初始化时把瞄准方向拉回水平，造成俯仰自动回正。
            val vector = getBarrelVectorById(turret.def.id, 1f)
            if (vector.lengthSqr() > 1.0E-8) {
                turret.directAimDir.set(vector.x, vector.y, vector.z).normalize()
            } else {
                turret.directAimDir.set(0.0, 0.0, 1.0)
            }
            val dotRef = turret.directAimDir.dot(inputUp)
            turret.directAimUp.set(inputUp).sub(
                turret.directAimDir.x * dotRef,
                turret.directAimDir.y * dotRef,
                turret.directAimDir.z * dotRef
            )
            if (turret.directAimUp.lengthSquared() < 1.0E-8) {
                val localRight = Vector3d(
                    Math.cos(Math.toRadians(turret.yaw.toDouble())),
                    0.0,
                    -Math.sin(Math.toRadians(turret.yaw.toDouble()))
                )
                val axisWorld = hullRot.transformDirection(localRight)
                turret.directAimUp.set(turret.directAimDir).cross(axisWorld)
                if (turret.directAimUp.lengthSquared() < 1.0E-8) {
                    turret.directAimUp.set(0.0, 1.0, 0.0)
                } else {
                    turret.directAimUp.normalize()
                }
            } else {
                turret.directAimUp.normalize()
            }
            turret.directAimInitialized = true
        }

        if (useCameraFrame) {
            val screenDot = turret.directAimDir.dot(inputUp)
            val projectedUp = Vector3d(
                inputUp.x - turret.directAimDir.x * screenDot,
                inputUp.y - turret.directAimDir.y * screenDot,
                inputUp.z - turret.directAimDir.z * screenDot
            )
            if (projectedUp.lengthSquared() > 1.0E-8) {
                turret.directAimUp.set(projectedUp).normalize()
            }
        }

        val aimBeforeInput = invHull.transformDirection(Vector3d(turret.directAimDir))
        val aimYawBeforeInput = Math.toDegrees(Math.atan2(aimBeforeInput.x, aimBeforeInput.z)).toFloat()
        if (yawInput != 0f) {
            val yawRad = -Math.toRadians(yawInput.toDouble())
            turret.directAimDir.rotateAxis(yawRad, inputUp.x, inputUp.y, inputUp.z)
            turret.directAimUp.rotateAxis(yawRad, inputUp.x, inputUp.y, inputUp.z)
        }

        if (pitchInput != 0f) {
            val localAim = invHull.transformDirection(Vector3d(turret.directAimDir))
            val currentLocalPitch = Math.toDegrees(
                Math.asin((-localAim.y).coerceIn(-1.0, 1.0))
            ).toFloat()
            val (minPitch, maxPitch) = turretPitchRangeFor(turret)
            val deltaPitch = pitchInput.coerceIn(minPitch - currentLocalPitch, maxPitch - currentLocalPitch)
            if (deltaPitch != 0f) {
                val upForPitch = if (useCameraFrame) inputUp else turret.directAimUp
                val pitchAxis = Vector3d(upForPitch).cross(turret.directAimDir)
                if (pitchAxis.lengthSquared() < 1.0E-8) {
                    val camLeft = mc.gameRenderer.mainCamera.leftVector
                    pitchAxis.set(camLeft.x.toDouble(), camLeft.y.toDouble(), camLeft.z.toDouble())
                    if (pitchAxis.lengthSquared() < 1.0E-8) {
                        pitchAxis.set(
                            Math.cos(Math.toRadians(turret.yaw.toDouble())),
                            0.0,
                            -Math.sin(Math.toRadians(turret.yaw.toDouble()))
                        )
                        hullRot.transformDirection(pitchAxis, pitchAxis)
                    }
                }
                if (pitchAxis.lengthSquared() > 1.0E-8) {
                    pitchAxis.normalize()
                    turret.directAimDir.rotateAxis(
                        Math.toRadians(deltaPitch.toDouble()),
                        pitchAxis.x, pitchAxis.y, pitchAxis.z
                    )
                    turret.directAimUp.rotateAxis(
                        Math.toRadians(deltaPitch.toDouble()),
                        pitchAxis.x, pitchAxis.y, pitchAxis.z
                    )
                }
            }
        }

        turret.directAimDir.normalize()
        var upDot = turret.directAimDir.dot(turret.directAimUp)
        turret.directAimUp.set(
            turret.directAimUp.x - turret.directAimDir.x * upDot,
            turret.directAimUp.y - turret.directAimDir.y * upDot,
            turret.directAimUp.z - turret.directAimDir.z * upDot
        )
        if (turret.directAimUp.lengthSquared() < 1.0E-8) {
            turret.directAimUp.set(0.0, 1.0, 0.0)
        } else {
            turret.directAimUp.normalize()
        }

        // 输入目标相对当前炮塔方向最多领先 179°；到上限后保持同向，
        // 由炮塔继续按转速追赶，而不是重置 aim 导致“转不动”。
        if (yawInput != 0f) {
            val checkLocal = invHull.transformDirection(Vector3d(turret.directAimDir))
            val checkRaw = Math.toDegrees(Math.atan2(checkLocal.x, checkLocal.z)).toFloat()
            // 车体补偿可能与鼠标反向，不能按鼠标符号判断是否绕过半圈。
            // 分别展开已有误差与本次输入，只有实际越过领先上限才截断。
            val checkDelta = DirectAimMath.yawLead(aimYawBeforeInput, checkRaw, turret.yaw)
            val desiredSign = Math.signum(checkDelta)
            if (Mth.abs(checkDelta) >= 179f) {
                val pitchAngle = Math.asin((-checkLocal.y).coerceIn(-1.0, 1.0))
                val ty = Math.toRadians((turret.yaw + desiredSign * 179f).toDouble())
                val localDir = Vector3d(
                    Math.sin(ty) * Math.cos(pitchAngle),
                    -Math.sin(pitchAngle),
                    Math.cos(ty) * Math.cos(pitchAngle)
                )
                hullRot.transformDirection(localDir, turret.directAimDir)
                turret.directAimDir.normalize()
                var clampUpDot = turret.directAimDir.dot(turret.directAimUp)
                turret.directAimUp.set(
                    turret.directAimUp.x - turret.directAimDir.x * clampUpDot,
                    turret.directAimUp.y - turret.directAimDir.y * clampUpDot,
                    turret.directAimUp.z - turret.directAimDir.z * clampUpDot
                )
                if (turret.directAimUp.lengthSquared() < 1.0E-8) turret.directAimUp.set(0.0, 1.0, 0.0) else turret.directAimUp.normalize()
            }
        }

        val local = invHull.transformDirection(Vector3d(turret.directAimDir))
        val horizontal = Math.sqrt(local.x * local.x + local.z * local.z)

        if (horizontal <= 1.0E-4 && yawInput != 0f) {
            val yawSpeed = turretYawSpeedFor(turret)
            turret.yaw -= Mth.clamp(yawInput, -yawSpeed, yawSpeed)
        }

        val (yawMin, yawMax) = turretYawRangeFor(turret)
        val (pitchMin, pitchMax) = turretPitchRangeFor(turret)
        var aimClamped = false
        var targetYaw = turret.yaw
        var targetPitch = turret.pitch

        if (horizontal > 1.0E-4) {
            val rawTargetYaw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
            val continuousTargetYaw = turret.yaw + Mth.wrapDegrees(rawTargetYaw - turret.yaw)
            targetYaw = Mth.clamp(continuousTargetYaw, yawMin, yawMax)
            if (targetYaw != continuousTargetYaw) aimClamped = true
        }
        val rawTargetPitch = Math.toDegrees(Math.asin((-local.y).coerceIn(-1.0, 1.0))).toFloat()
        targetPitch = Mth.clamp(rawTargetPitch, pitchMin, pitchMax)
        if (targetPitch != rawTargetPitch) aimClamped = true

        val yawSpeed = turretYawSpeedFor(turret)
        val pitchSpeed = turretPitchSpeedFor(turret)
        val yawAccel = maxOf(yawSpeed * 0.18f, 0.02f)
        val pitchAccel = maxOf(pitchSpeed * 0.18f, 0.02f)

        if (!hasInput && turret.def.stabilized) {
            // 在释放瞬间冻结坐标系，只对用户瞄准转速做渐出；每 tick 重新解算当前车体角。
            val coast = turret.directCoast ?: DirectAimCoast(
                hullRot, turret.yaw, turret.pitch, turret.directYawVelocity, turret.directPitchVelocity
            ).also { turret.directCoast = it }
            val next = coast.step(hullRot, turret.yaw, yawAccel, pitchAccel)
            targetYaw = Mth.clamp(next.yaw, yawMin, yawMax)
            targetPitch = Mth.clamp(next.pitch, pitchMin, pitchMax)
            turret.directYawVelocity = Mth.wrapDegrees(next.yaw - turret.yaw)
            turret.directPitchVelocity = next.pitch - turret.pitch
        } else {
            val targetYawStep = Mth.clamp(Mth.wrapDegrees(targetYaw - turret.yaw), -yawSpeed, yawSpeed)
            val targetPitchStep = Mth.clamp(targetPitch - turret.pitch, -pitchSpeed, pitchSpeed)
            turret.directYawVelocity = approachAngleVelocity(
                turret.directYawVelocity, targetYawStep, yawAccel, yawSpeed
            )
            turret.directPitchVelocity = approachAngleVelocity(
                turret.directPitchVelocity, targetPitchStep, pitchAccel, pitchSpeed
            )
        }

        val remainingYaw = Mth.wrapDegrees(targetYaw - turret.yaw)
        val remainingPitch = targetPitch - turret.pitch
        val appliedYaw = clampStepToRemaining(turret.directYawVelocity, remainingYaw)
        val appliedPitch = clampStepToRemaining(turret.directPitchVelocity, remainingPitch)
        turret.directYawVelocity = appliedYaw
        turret.directPitchVelocity = appliedPitch
        turret.yaw += appliedYaw
        turret.pitch += appliedPitch
        if (appliedYaw == 0f) turret.directYawVelocity = 0f
        if (appliedPitch == 0f) turret.directPitchVelocity = 0f
        val slewed = DirectAimMath.limitSlew(previousYaw, previousPitch, turret.yaw, turret.pitch, yawSpeed, pitchSpeed)
        turret.yaw = slewed.yaw
        turret.pitch = slewed.pitch
        clampTurretRuntime(turret)
        turret.directYawVelocity = clampStepToRemaining(
            turret.directYawVelocity, Mth.wrapDegrees(turret.yaw - stabilizedYaw)
        )
        turret.directPitchVelocity = clampStepToRemaining(turret.directPitchVelocity, turret.pitch - stabilizedPitch)
        turret.directCoast?.accept(hullRot, turret.yaw, turret.pitch)
        turret.directPreviousRotation = Matrix4d(hullRot)

        // 滑行每 tick 更新世界 aim，结束后仍保留最终世界方向，既不回弹也不重新带入车体转动。
        // 限位时投影，避免越限累积。
        if (!hasInput || aimClamped) {
            val tyRad = Math.toRadians(turret.yaw.toDouble())
            val txRad = Math.toRadians(turret.pitch.toDouble())
            val localDir = Vector3d(
                Math.sin(tyRad) * Math.cos(txRad),
                -Math.sin(txRad),
                Math.cos(tyRad) * Math.cos(txRad)
            )
            hullRot.transformDirection(localDir, turret.directAimDir)
            turret.directAimDir.normalize()
            upDot = turret.directAimDir.dot(turret.directAimUp)
            turret.directAimUp.set(
                turret.directAimUp.x - turret.directAimDir.x * upDot,
                turret.directAimUp.y - turret.directAimDir.y * upDot,
                turret.directAimUp.z - turret.directAimDir.z * upDot
            )
            if (turret.directAimUp.lengthSquared() < 1.0E-8) {
                turret.directAimUp.set(0.0, 1.0, 0.0)
            } else {
                turret.directAimUp.normalize()
            }
        }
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

    open fun turretYawRangeFor(turret: VehicleTurretRuntime): Pair<Float, Float> {
        var low = turret.minYaw
        var high = turret.maxYaw

        // 座位显式 MinYaw/MaxYaw 作为炮塔相对座位朝向的限位
        val seatIndex = turretControllerSeat(turret.def.id)
        val seat = computed().seats().getOrNull(seatIndex)
        if (seat != null && (seat.minYaw > -514f || seat.maxYaw < 514f) &&
            (seat.transform == "Vehicle" || seat.transform == "VehicleFlat")
        ) {
            val controller = getNthEntity(seatIndex)
            if (controller != null) {
                val centerDir = getTransformDirection(1f, controller)
                val hullRot = Matrix4d(getVehicleTransformWithCustomPitch(1f))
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
            (seat.transform == "Vehicle" || seat.transform == "VehicleFlat")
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
            turret.pitch = turret.def.defaultPitch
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

    /** 服务端：接收客户端直接控制的额外炮塔绝对角 */
    open fun applyDirectTurretRequest(turretId: String, active: Boolean, yRot: Float, xRot: Float) {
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
        turret.yaw = yRot
        turret.pitch = xRot
        clampTurretRuntime(turret)
    }

    /** 额外炮塔每 tick 更新：服务端按控制座位视线/自动瞄准，客户端消费同步角。 */
    open fun tickTurrets() {
        if (turrets.isEmpty()) return
        if (level().isClientSide) {
            getTurret(0)?.let {
                it.health = (turretHealth.takeIf { v -> v.isFinite() } ?: getTurretMaxHealth()).coerceAtLeast(0f)
                it.damaged = it.health <= 0f
            }
            val states = turretStates
            val local = mc.player
            val seatIndex = if (local == null) -1 else getSeatIndex(local)
            val directMode = mc.options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle ||
                    seatHasThirdPersonBone(seatIndex)
            val canDirect = directMode && local != null &&
                    !ClientEventHandler.isFreeCam(local)
            val pilotSeat = !isDroneEngine && seatIndex == 0 && isAerialVehicle
            val nacelleControl = local != null && ClientEventHandler.isNacelleControl(local)
            val controlled = if (seatIndex < 0 || (pilotSeat && !nacelleControl)) emptyList() else controlledTurrets(seatIndex)
            for (turret in turrets) {
                val isLocalDirect = canDirect && controlled.any { it.def.id == turret.def.id }
                if (isLocalDirect) {
                    applyTurretDirectInput(turret)
                    // 第三人称瞄准也使用炮管视角，同步操控者朝向以免退出瞄准时跳回旧视角。
                    if (mc.options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle) {
                        syncLocalPlayerViewToTurret(turret)
                    }
                } else {
                    turret.directAimInitialized = false
                    turret.directInputHeld = false
                    turret.directYawInput = 0f
                    turret.directPitchInput = 0f
                    if (states.contains(turret.def.id, 10)) {
                        val tag = states.getCompound(turret.def.id)
                        val sy = tag.getFloat("Yaw")
                        val sp = tag.getFloat("Pitch")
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
                            clampTurretRuntime(turret)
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
            if (!turret.directActive && controller is Mob && turret === getTurret(0) && !turret.damaged) {
                // 主炮塔 AI 自动瞄准（额外炮塔仍按乘员视线）
                turretAutoAimFromUuid(aiTurretTargetUUID, controller)
            }
            val controllerIsPilot = !isDroneEngine && controllerSeat == 0 && isAerialVehicle
            if (!turret.directActive && controller is Player && !turret.damaged && !controllerIsPilot) {
                val hull = Matrix4d(getVehicleTransformWithCustomPitch(1f))
                hull.setTranslation(0.0, 0.0, 0.0)
                val invHull = hull.invert()
                val view = controller.getViewVector(1f)
                val local = invHull.transformDirection(Vector3d(view.x, view.y, view.z))
                val targetYaw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
                val targetPitch = Math.toDegrees(
                    Math.asin((-local.y).coerceIn(-1.0, 1.0))
                ).toFloat()
                val scale = if (turret.damaged) 0.2f else 1f
                val yawSpeed = turretYawSpeedFor(turret) * scale
                val pitchSpeed = turretPitchSpeedFor(turret) * scale
                turret.yaw += Mth.clamp(
                    Mth.wrapDegrees(targetYaw - turret.yaw),
                    -yawSpeed,
                    yawSpeed
                )
                turret.pitch += Mth.clamp(
                    targetPitch - turret.pitch,
                    -pitchSpeed,
                    pitchSpeed
                )
                clampTurretRuntime(turret)
            }

            // 旧 main 炮塔对乘客武器站的偏航补偿：记录本 tick 的 main 偏航变化
            val tag = CompoundTag()
            tag.putFloat("Yaw", turret.yaw)
            tag.putFloat("Pitch", turret.pitch)
            tag.putFloat("Health", turret.health)
            output.put(id, tag)
            if (!changed) {
                val old = turretStates.getCompound(id)
                if (old.isEmpty || old.getFloat("Yaw") != turret.yaw || old.getFloat("Pitch") != turret.pitch ||
                    old.getFloat("Health") != turret.health
                ) {
                    changed = true
                }
            }
        }
        if (changed || turretStates.size() != output.size()) {
            turretStates = output
        }
    }

    /** 武器站每 tick：服务端按控制座位视线更新并同步，客户端本地座位预测/远端消费同步。 */
    open fun tickWeaponStations() {
        if (weaponStations.isEmpty()) return
        if (level().isClientSide) {
            val states = weaponStationStates
            val local = mc.player
            val localSeat = if (local == null) -1 else getSeatIndex(local)
            val canDirect = local != null && (mc.options.cameraType == CameraType.FIRST_PERSON ||
                    ClientEventHandler.zoomVehicle || seatHasThirdPersonBone(localSeat)) &&
                    !ClientEventHandler.isFreeCam(local)
            for (station in weaponStations) {
                if (local != null && controlledWeaponStationIds(localSeat).contains(station.def.id)) {
                    if (canDirect) {
                        applyWeaponStationDirectInput(station)
                        if (mc.options.cameraType == CameraType.FIRST_PERSON || ClientEventHandler.zoomVehicle) {
                            syncLocalPlayerViewToWeaponStation(station)
                        }
                    } else {
                        station.directYawInput = 0f
                        station.directPitchInput = 0f
                        station.directInputHeld = false
                        station.directAimInitialized = false
                        station.directActive = false
                        aimWeaponStationFromView(station, local.getViewVector(1f))
                    }
                } else {
                    station.directAimInitialized = false
                    station.directInputHeld = false
                    station.directYawInput = 0f
                    station.directPitchInput = 0f
                    if (states.contains(station.def.id, 10)) {
                        val tag = states.getCompound(station.def.id)
                        val sy = tag.getFloat("Yaw")
                        val sp = tag.getFloat("Pitch")
                        if (sy.isFinite() && sp.isFinite()) {
                            station.syncedYaw = sy
                            station.syncedPitch = sp
                            station.yaw = station.yawO + Mth.wrapDegrees(station.syncedYaw - station.yawO)
                            station.pitch = station.pitchO + Mth.wrapDegrees(station.syncedPitch - station.pitchO)
                            station.clampAngles()
                        }
                    }
                }
                weaponStationTurnSound(
                    station,
                    station.pitch - station.pitchO,
                    Mth.wrapDegrees(station.yaw - station.yawO)
                )
            }
            return
        }

        val output = CompoundTag()
        var changed = false
        for (station in weaponStations) {
            val controllerSeat = weaponStationControllerSeat(station.def.id)
            val controller = if (controllerSeat >= 0) getNthEntity(controllerSeat) else null
            if (station.directActive && controller !is Player) {
                station.directActive = false
            }
            if (!station.directActive) {
                if (controller is Mob && controller.target != null) {
                    aimWeaponStationAtPoint(station, controller.target!!.boundingBox.center)
                } else if (controller != null) {
                    aimWeaponStationFromView(station, controller.getViewVector(1f))
                }
            }
            val tag = CompoundTag()
            tag.putFloat("Yaw", station.yaw)
            tag.putFloat("Pitch", station.pitch)
            output.put(station.def.id, tag)
            val old = weaponStationStates.getCompound(station.def.id)
            if (old.isEmpty || old.getFloat("Yaw") != station.yaw || old.getFloat("Pitch") != station.pitch) {
                changed = true
            }
        }
        if (changed || weaponStationStates.size() != output.size()) {
            weaponStationStates = output
        }
    }

    private fun aimWeaponStationFromView(station: WeaponStationRuntime, view: Vec3) {
        aimWeaponStationFromDirection(station, view)
    }

    open fun addWeaponStationDirectInput(id: String, yawDeg: Float, pitchDeg: Float) {
        if (!yawDeg.isFinite() || !pitchDeg.isFinite()) return
        val station = weaponStation(id) ?: return
        station.directYawInput += yawDeg
        station.directPitchInput += pitchDeg
    }

    open fun applyDirectWeaponStationRequest(stationId: String, active: Boolean, yRot: Float, xRot: Float) {
        val station = weaponStation(stationId) ?: return
        if (!active) {
            station.directActive = false
            return
        }
        if (isWreck || !yRot.isFinite() || !xRot.isFinite() || Math.abs(yRot) > 100000f || Math.abs(xRot) > 100000f) {
            station.directActive = false
            return
        }
        station.directActive = true
        station.yaw = yRot
        station.pitch = xRot
        station.clampAngles()
    }

    /** 武器站直接鼠标输入：与炮塔同一套 aim/惯性/限位/释放逻辑，只是坐标系换成武器站挂载架。 */
    fun applyWeaponStationDirectInput(station: WeaponStationRuntime) {
        if (!station.yaw.isFinite() || !station.pitch.isFinite()) {
            station.yaw = station.def.defaultYaw
            station.pitch = station.def.defaultPitch
            station.yawVelocity = 0f
            station.pitchVelocity = 0f
            station.directCoast = null
            station.directPreviousRotation = null
            station.directAimInitialized = false
        }
        if (!station.directYawInput.isFinite() || !station.directPitchInput.isFinite()) {
            station.directYawInput = 0f
            station.directPitchInput = 0f
            station.directAimInitialized = false
        }
        val yawInput = Mth.clamp(station.directYawInput, -179f, 179f)
        val pitchInput = Mth.clamp(station.directPitchInput, -89f, 89f)
        station.directYawInput = 0f
        station.directPitchInput = 0f
        val hasInput = yawInput != 0f || pitchInput != 0f
        val released = !hasInput && station.directInputHeld
        station.directInputHeld = hasInput
        if (hasInput) station.directCoast = null
        if (released) station.directAimAccumYaw = 0f

        val mount = buildStationTransform(station, 1f, false, false)
        val invMount = Matrix4d(mount)
        invMount.setTranslation(0.0, 0.0, 0.0)
        invMount.invert()
        val mountUp = mount.transformDirection(Vector3d(0.0, 1.0, 0.0))

        // 挂载架包含父炮塔旋转，必须用完整变换分离双稳补偿与用户瞄准惯性。
        if (!station.directAimInitialized) station.directCoast = null
        val previousYaw = station.yaw
        val previousPitch = station.pitch
        val motion = DirectAimMath.stabilize(
            station.directPreviousRotation.takeIf { station.directAimInitialized }, mount,
            station.yaw, station.pitch, station.yawVelocity, station.pitchVelocity
        )
        station.yaw = motion.angles.yaw
        station.pitch = motion.angles.pitch
        station.yawVelocity = motion.yawVelocity
        station.pitchVelocity = motion.pitchVelocity
        val stabilizedYaw = station.yaw
        val stabilizedPitch = station.pitch

        if (!station.directAimInitialized) {
            val vector = getStationBarrelVectorById(station.def.id, 1f)
            if (vector.lengthSqr() > 1.0E-8 && vector.x.isFinite() && vector.y.isFinite() && vector.z.isFinite()) {
                station.directAimDir.set(vector.x, vector.y, vector.z).normalize()
            } else {
                station.directAimDir.set(0.0, 0.0, 1.0)
            }
            val dot = station.directAimDir.dot(mountUp)
            station.directAimUp.set(mountUp).sub(
                station.directAimDir.x * dot, station.directAimDir.y * dot, station.directAimDir.z * dot
            )
            if (station.directAimUp.lengthSquared() < 1.0E-8) station.directAimUp.set(0.0, 1.0, 0.0) else station.directAimUp.normalize()
            station.directAimInitialized = true
        }

        val aimBeforeInput = invMount.transformDirection(Vector3d(station.directAimDir))
        val aimYawBeforeInput = Math.toDegrees(Math.atan2(aimBeforeInput.x, aimBeforeInput.z)).toFloat()
        if (yawInput != 0f) {
            val yawRad = -Math.toRadians(yawInput.toDouble())
            station.directAimDir.rotateAxis(yawRad, mountUp.x, mountUp.y, mountUp.z)
            station.directAimUp.rotateAxis(yawRad, mountUp.x, mountUp.y, mountUp.z)
        }
        if (pitchInput != 0f) {
            val localAim = invMount.transformDirection(Vector3d(station.directAimDir))
            val currentPitch = Math.toDegrees(Math.asin((-localAim.y).coerceIn(-1.0, 1.0))).toFloat()
            val deltaPitch = pitchInput.coerceIn(station.minPitch - currentPitch, station.maxPitch - currentPitch)
            if (deltaPitch != 0f) {
                val pitchAxis = Vector3d(station.directAimUp).cross(station.directAimDir)
                if (pitchAxis.lengthSquared() > 1.0E-8) {
                    pitchAxis.normalize()
                    station.directAimDir.rotateAxis(
                        Math.toRadians(deltaPitch.toDouble()), pitchAxis.x, pitchAxis.y, pitchAxis.z
                    )
                    station.directAimUp.rotateAxis(
                        Math.toRadians(deltaPitch.toDouble()), pitchAxis.x, pitchAxis.y, pitchAxis.z
                    )
                }
            }
        }
        station.directAimDir.normalize()
        var upDot = station.directAimDir.dot(station.directAimUp)
        station.directAimUp.set(
            station.directAimUp.x - station.directAimDir.x * upDot,
            station.directAimUp.y - station.directAimDir.y * upDot,
            station.directAimUp.z - station.directAimDir.z * upDot
        )
        if (station.directAimUp.lengthSquared() < 1.0E-8) station.directAimUp.set(0.0, 1.0, 0.0) else station.directAimUp.normalize()

        if (yawInput != 0f) {
            val checkLocal = invMount.transformDirection(Vector3d(station.directAimDir))
            val checkRaw = Math.toDegrees(Math.atan2(checkLocal.x, checkLocal.z)).toFloat()
            // 挂载架转动的稳定补偿允许与鼠标反向；只限制真实的半圈越界。
            val checkDelta = DirectAimMath.yawLead(aimYawBeforeInput, checkRaw, station.yaw)
            val desiredSign = Math.signum(checkDelta)
            if (Mth.abs(checkDelta) >= 179f) {
                val pitchAngle = Math.asin((-checkLocal.y).coerceIn(-1.0, 1.0))
                val ty = Math.toRadians((station.yaw + desiredSign * 179f).toDouble())
                val localDir = Vector3d(
                    Math.sin(ty) * Math.cos(pitchAngle),
                    -Math.sin(pitchAngle),
                    Math.cos(ty) * Math.cos(pitchAngle)
                )
                mount.transformDirection(localDir, station.directAimDir)
                station.directAimDir.normalize()
                var clampUpDot = station.directAimDir.dot(station.directAimUp)
                station.directAimUp.set(
                    station.directAimUp.x - station.directAimDir.x * clampUpDot,
                    station.directAimUp.y - station.directAimDir.y * clampUpDot,
                    station.directAimUp.z - station.directAimDir.z * clampUpDot
                )
                if (station.directAimUp.lengthSquared() < 1.0E-8) station.directAimUp.set(0.0, 1.0, 0.0) else station.directAimUp.normalize()
            }
        }

        val local = invMount.transformDirection(Vector3d(station.directAimDir))
        val horizontal = Math.sqrt(local.x * local.x + local.z * local.z)
        var targetYaw = station.yaw
        var targetPitch = station.pitch
        var aimClamped = false
        if (horizontal > 1.0E-4) {
            val raw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
            val continuous = station.yaw + Mth.wrapDegrees(raw - station.yaw)
            targetYaw = Mth.clamp(continuous, station.minYaw, station.maxYaw)
            if (targetYaw != continuous) aimClamped = true
        }
        val rawPitch = Math.toDegrees(Math.asin((-local.y).coerceIn(-1.0, 1.0))).toFloat()
        targetPitch = Mth.clamp(rawPitch, station.minPitch, station.maxPitch)
        if (targetPitch != rawPitch) aimClamped = true

        val yawSpeed = station.yawSpeed
        val pitchSpeed = station.pitchSpeed
        val yawAccel = maxOf(yawSpeed * 0.18f, 0.02f)
        val pitchAccel = maxOf(pitchSpeed * 0.18f, 0.02f)
        if (!hasInput) {
            val coast = station.directCoast ?: DirectAimCoast(
                mount, station.yaw, station.pitch, station.yawVelocity, station.pitchVelocity
            ).also { station.directCoast = it }
            val next = coast.step(mount, station.yaw, yawAccel, pitchAccel)
            targetYaw = Mth.clamp(next.yaw, station.minYaw, station.maxYaw)
            targetPitch = Mth.clamp(next.pitch, station.minPitch, station.maxPitch)
            station.yawVelocity = Mth.wrapDegrees(next.yaw - station.yaw)
            station.pitchVelocity = next.pitch - station.pitch
        } else {
            val targetYawStep = Mth.clamp(Mth.wrapDegrees(targetYaw - station.yaw), -yawSpeed, yawSpeed)
            val targetPitchStep = Mth.clamp(targetPitch - station.pitch, -pitchSpeed, pitchSpeed)
            station.yawVelocity = approachAngleVelocity(station.yawVelocity, targetYawStep, yawAccel, yawSpeed)
            station.pitchVelocity = approachAngleVelocity(station.pitchVelocity, targetPitchStep, pitchAccel, pitchSpeed)
        }
        station.yawVelocity = clampStepToRemaining(station.yawVelocity, Mth.wrapDegrees(targetYaw - station.yaw))
        station.pitchVelocity = clampStepToRemaining(station.pitchVelocity, targetPitch - station.pitch)
        station.yaw += station.yawVelocity
        station.pitch += station.pitchVelocity
        if (station.yawVelocity == 0f) station.yawVelocity = 0f
        if (station.pitchVelocity == 0f) station.pitchVelocity = 0f
        val slewed = DirectAimMath.limitSlew(previousYaw, previousPitch, station.yaw, station.pitch, yawSpeed, pitchSpeed)
        station.yaw = slewed.yaw
        station.pitch = slewed.pitch
        station.clampAngles()
        station.yawVelocity = clampStepToRemaining(station.yawVelocity, Mth.wrapDegrees(station.yaw - stabilizedYaw))
        station.pitchVelocity = clampStepToRemaining(station.pitchVelocity, station.pitch - stabilizedPitch)
        station.directCoast?.accept(mount, station.yaw, station.pitch)
        station.directPreviousRotation = Matrix4d(mount)

        if (!hasInput || aimClamped) {
            val ty = Math.toRadians(station.yaw.toDouble())
            val tx = Math.toRadians(station.pitch.toDouble())
            val localDir = Vector3d(
                Math.sin(ty) * Math.cos(tx), -Math.sin(tx), Math.cos(ty) * Math.cos(tx)
            )
            mount.transformDirection(localDir, station.directAimDir)
            station.directAimDir.normalize()
            upDot = station.directAimDir.dot(station.directAimUp)
            station.directAimUp.set(
                station.directAimUp.x - station.directAimDir.x * upDot,
                station.directAimUp.y - station.directAimDir.y * upDot,
                station.directAimUp.z - station.directAimDir.z * upDot
            )
            if (station.directAimUp.lengthSquared() < 1.0E-8) station.directAimUp.set(0.0, 1.0, 0.0) else station.directAimUp.normalize()
        }
    }

    private fun syncLocalPlayerViewToWeaponStation(station: WeaponStationRuntime) {
        val local = mc.player ?: return
        val vec = getStationBarrelVectorById(station.def.id, 1f)
        if (vec.lengthSqr() < 1.0E-8 || !vec.x.isFinite() || !vec.y.isFinite() || !vec.z.isFinite()) return
        val yaw = -getYRotFromVector(vec).toFloat()
        val pitch = -getXRotFromVector(vec).toFloat()
        local.yRotO = yaw
        local.yRot = yaw
        local.xRotO = pitch
        local.xRot = pitch
    }

    private fun aimWeaponStationAtPoint(station: WeaponStationRuntime, point: Vec3) {
        val mount = buildStationTransform(station, 1f, false, false)
        val origin = transformPosition(mount, 0.0, 0.0, 0.0)
        val dir = Vec3(origin.x, origin.y, origin.z).vectorTo(point)
        aimWeaponStationFromDirection(station, dir)
    }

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

    /** 直接鼠标控炮时，第一人称及瞄准视角追随炮塔，鼠标增量只驱动炮塔，不反向影响瞄准。 */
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

    private fun aimWeaponStationFromDirection(station: WeaponStationRuntime, worldDir: Vec3) {
        if (!station.yaw.isFinite() || !station.pitch.isFinite()) {
            station.yaw = station.def.defaultYaw
            station.pitch = station.def.defaultPitch
            station.yawVelocity = 0f
            station.pitchVelocity = 0f
        }
        if (!worldDir.x.isFinite() || !worldDir.y.isFinite() || !worldDir.z.isFinite()) return
        val mount = buildStationTransform(station, 1f, false, false)
        mount.setTranslation(0.0, 0.0, 0.0)
        val inv = mount.invert()
        val local = inv.transformDirection(Vector3d(worldDir.x, worldDir.y, worldDir.z))
        val targetYaw = Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
        val targetPitch = Math.toDegrees(Math.asin((-local.y).coerceIn(-1.0, 1.0))).toFloat()
        val targetYawStep = Mth.clamp(
            Mth.wrapDegrees(targetYaw - station.yaw), -station.yawSpeed, station.yawSpeed
        )
        val targetPitchStep = Mth.clamp(
            targetPitch - station.pitch, -station.pitchSpeed, station.pitchSpeed
        )
        station.yawVelocity = approachAngleVelocity(
            station.yawVelocity, targetYawStep, maxOf(station.yawSpeed * 0.18f, 0.02f), station.yawSpeed
        )
        station.pitchVelocity = approachAngleVelocity(
            station.pitchVelocity, targetPitchStep, maxOf(station.pitchSpeed * 0.18f, 0.02f), station.pitchSpeed
        )
        val remainingYaw = Mth.wrapDegrees(targetYaw - station.yaw)
        val remainingPitch = targetPitch - station.pitch
        station.yawVelocity = clampStepToRemaining(station.yawVelocity, remainingYaw)
        station.pitchVelocity = clampStepToRemaining(station.pitchVelocity, remainingPitch)
        station.yaw += station.yawVelocity
        station.pitch += station.pitchVelocity
        station.clampAngles()
    }

    open fun saveWeaponStationStates(): CompoundTag {
        val tag = CompoundTag()
        for (station in weaponStations) {
            val t = CompoundTag()
            t.putFloat("Yaw", station.yaw)
            t.putFloat("Pitch", station.pitch)
            tag.put(station.def.id, t)
        }
        return tag
    }

    open fun loadWeaponStationStates(tag: CompoundTag?) {
        if (tag == null) return
        for (station in weaponStations) {
            val t = tag.getCompound(station.def.id)
            if (t.isEmpty) continue
            val savedYaw = t.getFloat("Yaw")
            val savedPitch = t.getFloat("Pitch")
            station.yaw = if (savedYaw.isFinite()) savedYaw else station.def.defaultYaw
            station.pitch = if (savedPitch.isFinite()) savedPitch else station.def.defaultPitch
            station.yawO = station.yaw
            station.pitchO = station.pitch
            station.clampAngles()
        }
    }

    open fun saveExtraTurretStates(): CompoundTag {
        val tag = CompoundTag()
        for (turret in turrets) {
            val t = CompoundTag()
            t.putFloat("Yaw", turret.yaw)
            t.putFloat("Pitch", turret.pitch)
            t.putFloat("Health", turret.health)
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
            turret.pitch = if (savedPitch.isFinite()) savedPitch else turret.def.defaultPitch
            turret.yawO = turret.yaw
            turret.pitchO = turret.pitch
            if (t.contains("Health")) turret.health = t.getFloat("Health").takeIf { it.isFinite() } ?: turret.maxHealth
            // damaged 必须由当前 health 推导；旧存档里的 Damaged=true 不能在满血时继续隐藏炮塔
            turret.damaged = turret.health <= 0f
        }
    }

    protected var noPassengerTime = 0
    var damageDebugResultReceiver: Player? = null


    open var lastTickSpeed = 0.0
    open var lastTickVerticalSpeed = 0.0

    open var collisionCoolDown = 0

    private var wasEngineRunning = false
    private var wasHornWorking = false
    private var wasStuka = false
    private var wasHeliCrash = false
    private var wasVehicleSkip = false

    //    private var wasInCarMusicPlaying = false;
    private val weaponFiringState: MutableMap<String, Boolean> = mutableMapOf()

    open var targetSpeed = 0.0

    open var rudderRot = 0f
    open var rudderRotO = 0f
    open var leftWheelRot = 0f
    open var rightWheelRot = 0f
    open var leftWheelRotO = 0f
    open var rightWheelRotO = 0f

    open var leftTrackO = 0f
    open var rightTrackO = 0f
    open var leftTrack = 0f
    open var rightTrack = 0f

    open var recoilShake = 0.0
    open var recoilShakeO = 0.0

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

    open var engineStart = false
    open var engineStartOver = false
    open var holdTick = 0
    open var holdPowerTick = 0

    open var holdPitchTick = 0
    open var deltaPitch = 0f

    open var liftSpeed = 0f
    open var destroyRot = 0f
    open var liftOffset by LIFT_OFFSET

    open var jumpCoolDown = 0
    open var deltaMovementO: Vec3 = deltaMovement
    open var positionO: Vec3 = Vec3.ZERO

    open var absoluteSpeed = 0.0
    open var absoluteSpeedO = 0.0
    open var absoluteSpeedLerp = 0.0

    var pitchAngle = 0f
    var pitchVelocity = 0f
    var prevPitchAngle = 0f
    var rollAngle = 0f
    var rollVelocity = 0f
    var prevRollAngle = 0f
    var prevMotion: Vec3? = null

    var fakePitchO = 0f
    var fakeRollO = 0f
    var fakePitch = 0f
    var fakeRoll = 0f

    var wasGearUp = false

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
        this.invalidateAABBCache()
        // Per-entity copies: the datapack default is shared, and each vehicle mutates its own OBB
        // instances (OBBInfo.getOBB() lazily builds one per instance).
        this.obb = data().getDefault().obb.map { it.copy() }.toList()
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

        if (key == IS_WRECK) {
            if (this.isWreck && level().isClientSide && this.tickCount > 1) {
                VehicleLightingHandler.emitVehicleExplosionLight(this)
            }
        }
    }

    open fun processInput(keys: Short) {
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

    @JvmField
    var clientShotDirection: Vec3? = null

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
        this.clearTowingInfo()
        vehicleDataStrong = null  // Release strong ref, allow GC
        super.remove(reason)
    }

    open fun shouldDropInventoryOnRemoval(reason: RemovalReason): Boolean =
        reason != RemovalReason.DISCARDED && reason != RemovalReason.UNLOADED_WITH_PLAYER

    open fun clearTowingInfo() {
        if (!this.level().isClientSide) {
            // 清除所有被牵引实体
            for (uuid in towingUUIDs.toList()) {
                val towed = EntityFindUtil.findEntity(level(), uuid)
                if (towed is VehicleEntity) {
                    towed.towedByUUID = ""
                } else {
                    towed?.persistentData?.remove("TowedByUUID")
                    towed?.persistentData?.remove(CatapultShuttleEntity.TOWED_BY_SHUTTLE_TAG_KEY)
                }
            }
            towingUUIDs = mutableListOf()

            // 清除牵引我方载具的实体
            towedByEntity?.let { tower ->
                val filtered = tower.towingUUIDs.filter { it != this.stringUUID }
                tower.towingUUIDs = filtered.toMutableList()
            }
            towedByUUID = ""
        }
    }

    override fun openCustomInventoryScreen(player: Player) {
        if (player is ServerPlayer) {
            this.openMenu(player)
        }
    }

    open fun hasMenu() = computed().vehicleContainerType.hasMenu()

    open fun openMenu(player: Player) {
        if (player is ServerPlayer) {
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
        if (!pPlayer.isSpectator && this.hasMenu()) {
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

    override fun getStepHeight() = computed().upStep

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

    open val thirdPersonCameraPosition: Vec3
        get() {
            val pos = computed().thirdPersonCameraPos
            return Vec3(pos.z + ClientMouseHandler.custom3pDistanceLerp, pos.y, pos.x)
        }

    open fun getRoll(tickDelta: Float) = Mth.lerp(tickDelta, prevRoll, roll)
    open fun getYaw(tickDelta: Float) = Mth.lerp(tickDelta, yRotO, yRot)
    open fun getPitch(tickDelta: Float) = Mth.lerp(tickDelta, xRotO, xRot)

    override fun getViewXRot(partialTicks: Float): Float =
        if (usesQuaternionBody()) getPitch(partialTicks) else super.getViewXRot(partialTicks)

    override fun getViewYRot(partialTicks: Float): Float =
        if (usesQuaternionBody()) getYaw(partialTicks) else super.getViewYRot(partialTicks)

    open fun setZRot(rot: Float) {
        roll = rot
    }

    /** 当前载具是否使用四元数作为本体朝向的权威表示（直升机/无人机/固定翼） */
    open fun usesQuaternionBody(): Boolean {
        val type = computed().engineType
        return type == EngineType.HELICOPTER || type == EngineType.DRONE || type == EngineType.AIRCRAFT || type == EngineType.TOM6 || type == EngineType.FPV_DRONE
    }

    /** 是否为本地玩家驾驶的四元数载具（客户端运行与服务端相同的本体积分以保证操控跟手） */
    open fun isLocalPilot(): Boolean =
        level().isClientSide && getActiveDriver() === net.minecraft.client.Minecraft.getInstance().player

    /** 获取插值后的本体朝向四元数 */
    open fun getBodyRotation(partialTicks: Float): Quaternionf =
        if (usesQuaternionBody()) {
            VehicleVecUtils.slerpQuaternion(prevBodyQuat, bodyQuat, partialTicks)
        } else {
            VehicleVecUtils.eulerToQuaternion(
                Mth.lerp(partialTicks, yRotO, yRot),
                Mth.lerp(partialTicks, xRotO, xRot),
                Mth.lerp(partialTicks, prevRoll, roll)
            )
        }

    /** 获取当前帧不插值的本体朝向四元数 */
    open fun getCurrentBodyRotation(): Quaternionf = Quaternionf(bodyQuat)

    /** 直接设置本体朝向（出生包/BVR/放置使用）：同时刷新 prev 与派生欧拉角 */
    open fun setBodyRotationDirect(rotation: Quaternionf) {
        bodyQuat.set(rotation).normalize()
        prevBodyQuat.set(bodyQuat)
        bodyQuatInitialized = true
        syncEulerFromBody()
    }

    /** 直接写入本体四元数（保留上一 tick 朝向用于渲染插值）。 */
    open fun setBodyRotationQuaternion(rotation: org.joml.Quaternionf) {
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
        var h = Math.sqrt((f.x * f.x + f.z * f.z).toDouble())
        if (h <= 0.05) {
            val target = VehicleVecUtils.eulerToQuaternion(yRot, targetPitchDeg, targetRollDeg)
            bodyQuat.slerp(target, factor.coerceIn(0f, 1f))
            bodyQuat.normalize()
            syncEulerFromBody()
            return
        }
        var yawF = (Math.atan2(-f.x, f.z) * Mth.RAD_TO_DEG).toFloat()
        var pitchF = (Math.atan2(-f.y, h) * Mth.RAD_TO_DEG).toFloat()
        var residual = Quaternionf().rotationX(-pitchF * Mth.DEG_TO_RAD)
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
        h = Math.sqrt((f.x * f.x + f.z * f.z).toDouble())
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
        rollF = (Math.atan2(xa.y, xa.x) * Mth.RAD_TO_DEG).toFloat()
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
        val rollF = Mth.wrapDegrees((Math.atan2(xAxis.y, xAxis.x) * Mth.RAD_TO_DEG).toFloat())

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
        customSounds: List<net.minecraft.resources.ResourceLocation>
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

    /** 武器站独立音效（按武器站位置播放，读取 WeaponStationInfo 的 HasTurnSounds/TurnSounds） */
    private fun weaponStationTurnSound(station: WeaponStationRuntime, diffX: Float, diffY: Float) {
        if (!level().isClientSide) return
        if (Math.abs(diffY) <= 0.5f && Math.abs(diffX) <= 0.5f) return
        val sound = resolveTurnSound(station.def.hasTurnSounds, station.def.turnSounds) ?: return
        val transform = getStationTransformById(station.def.id, 1f)
        val position = transformPosition(transform, 0.0, 0.0, 0.0)
        if (!position.x.isFinite() || !position.y.isFinite() || !position.z.isFinite()) return
        val volume = min(0.15 * (max(Mth.abs(diffX), Mth.abs(diffY))), 0.75).toFloat()
        val soundPitch = random.nextFloat() * 0.05f + 0.95f
        if (!volume.isFinite() || !soundPitch.isFinite()) return
        level().playLocalSound(position.x, position.y, position.z, sound, this.soundSource, volume, soundPitch, false)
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

            define(AI_TURRET_TARGET_UUID, "undefined")

            define(DELTA_ROT, 0f)
            define(MOUSE_SPEED_X, 0f)
            define(MOUSE_SPEED_Y, 0f)

            define(TURRET_HEALTH, getTurretMaxHealth())
            define(L_WHEEL_HEALTH, getLeftWheelMaxHealth())
            define(R_WHEEL_HEALTH, getRightWheelMaxHealth())
            define(MAIN_ENGINE_HEALTH, getMainEngineMaxHealth())
            define(SUB_ENGINE_HEALTH, getSubEngineMaxHealth())

            define(TURRET_DAMAGED, false)
            define(TURRET_STATES, CompoundTag())
            define(WEAPON_STATION_STATES, CompoundTag())
            define(L_WHEEL_DAMAGED, false)
            define(R_WHEEL_DAMAGED, false)
            define(MAIN_ENGINE_DAMAGED, false)
            define(SUB_ENGINE_DAMAGED, false)

            define(CANNON_RECOIL_TIME, 0)
            define(CANNON_RECOIL_FORCE, 0f)
            define(POWER, 0f)
            define(YAW_WHILE_SHOOT, 0f)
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
            define(LASER_LENGTH, 0f)
            define(LASER_SCALE, 0f)
            define(LASER_SCALE_O, 0f)
            define(CHARGE_PROGRESS, 0f)
            define(LIFT_OFFSET, 0f)
            define(IS_WRECK, false)
            define(SYMPATHETIC_DETONATED, false)
            define(TURRET_BURNED, false)
            define(HOVER_MODE, false)
            define(TURRET_BURN_TIMER, 0)
            define(LOCKED, false)
            define(LOITER_PARAMS, Quaternionf(0f, 318f, 0f, 400f))
            define(LOITER_ACTIVE, false)
            define(TOWING_UUIDS, CompoundTag())
            define(TOWED_BY_UUID, "")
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

    open fun getShootAnimationTimer(weaponName: String): Int {
        val gunData = getGunData(weaponName) ?: return 0
        return gunData.shootAnimationTimer.get()
    }

    open fun getShootAnimationTimer(seatIndex: Int, weaponIndex: Int): Int {
        val gunData = getGunData(seatIndex, weaponIndex) ?: return 0
        return gunData.shootAnimationTimer.get()
    }


    private fun resolveShootDirection(gunData: GunData?, fallback: Vec3): Vec3 {
        if (gunData == null) return fallback
        return clientShotDirection ?: fallback
    }

    open fun vehicleShoot(living: LivingEntity?, weaponName: String, targetPos: Vec3?) {
        if (isWreck) return

        val gunData = getGunData(weaponName)
        val shotDir = resolveShootDirection(gunData, getShootVec(weaponName, 1f))

        queueServerWork(gunData!!.get(GunProp.SHOOT_DELAY_TIME)) {
            modifyGunData(weaponName) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier,
                        living,
                        this.level() as ServerLevel,
                        getShootPos(weaponName, 1f),
                        shotDir,
                        data,
                        data.get(GunProp.SPREAD),
                        true,
                        null,
                        targetPos
                    )
                )
            }
        }

        afterShoot(gunData, shotDir)
        playShootSound3p(living, weaponName)

        if (living != null) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val list = shootPos.positions
            val size = list.size

            val index: Int = if (shootPos.boundUpWithAmmoAmount) {
                Mth.clamp(gunData.ammo.get() - 1, 0, size)
            } else {
                gunData.fireIndex.get() % size
            }

            sendPacketToAll(
                VehicleShootClientMessage(
                    living.uuid,
                    this.uuid,
                    index,
                    weaponName
                )
            )
        }
    }

    /** 按武器名发射，同时支持锁定实体 UUID 和指定目标位置 */
    open fun vehicleShoot(living: LivingEntity?, weaponName: String, uuid: UUID?, targetPos: Vec3?) {
        if (isWreck) return
        val gunData = getGunData(weaponName)
        val shotDir = resolveShootDirection(gunData, getShootVec(weaponName, 1f))

        queueServerWork(gunData!!.get(GunProp.SHOOT_DELAY_TIME)) {
            modifyGunData(weaponName) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier, living, this.level() as ServerLevel,
                        getShootPos(weaponName, 1f), shotDir,
                        data, data.get(GunProp.SPREAD), true,
                        uuid, targetPos
                    )
                )
            }
        }

        afterShoot(gunData, shotDir)
        playShootSound3p(living, weaponName)

        if (living != null) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val list = shootPos.positions
            val size = list.size
            val index: Int = if (shootPos.boundUpWithAmmoAmount) {
                Mth.clamp(gunData.ammo.get() - 1, 0, size)
            } else {
                gunData.fireIndex.get() % size
            }
            sendPacketToAll(VehicleShootClientMessage(living.uuid, this.uuid, index, weaponName))
        }
    }

    open fun vehicleShoot(living: LivingEntity?, uuid: UUID?, targetPos: Vec3?) {
        if (isWreck) return
        val seatIndex = getSeatIndex(living)

        val gunData = getGunData(seatIndex)
        val shotDir = resolveShootDirection(gunData, getShootVec(living, 1f))

        queueServerWork(gunData!!.get(GunProp.SHOOT_DELAY_TIME)) {
            modifyGunData(seatIndex) { data ->
                if (!data.canShoot(this.ammoSupplier)) return@modifyGunData
                data.shoot(
                    ShootParameters(
                        this.ammoSupplier,
                        living,
                        this.level() as ServerLevel,
                        getShootPos(living, 1f),
                        shotDir,
                        data,
                        data.get(GunProp.SPREAD),
                        true,
                        uuid,
                        targetPos
                    )
                )
            }
        }

        afterShoot(gunData, shotDir)
        playShootSound3p(living, seatIndex)

        if (living != null) {
            val shootPos = gunData.get(GunProp.SHOOT_POS)
            val list = shootPos.positions
            val size = list.size

            val index: Int = if (shootPos.boundUpWithAmmoAmount) {
                Mth.clamp(gunData.ammo.get() - 1, 0, size)
            } else {
                gunData.fireIndex.get() % size
            }

            sendPacketToAll(
                VehicleShootClientMessage(
                    living.uuid,
                    this.uuid,
                    index,
                    getGunName(seatIndex) ?: ""
                )
            )
        }
    }

    open fun afterShoot(gunData: GunData?, shootVec: Vec3) {
        if (gunData != null) {
            val recoilTime = gunData.get(GunProp.RECOIL_TIME)
            if (recoilTime > 0) {
                if (recoilTime > cannonRecoilTime) {
                    cannonRecoilTime = recoilTime
                }

                val angle = Mth.wrapDegrees(
                    -getYRotFromVector(getViewVector(1f)) + getYRotFromVector(shootVec)
                ).toFloat()

                val vo = Vec3(0.0, 0.0, 1.0)
                val f =
                    0.3 * cannonRecoilForce * (cannonRecoilTime / recoilTime).toDouble()
                val v1 = vo.yRot(yawWhileShoot * Mth.DEG_TO_RAD).scale(f)
                val v2 = vo.yRot(angle * Mth.DEG_TO_RAD).scale(gunData.get(GunProp.RECOIL_FORCE).toDouble())
                val v3 = v1.add(v2)

                yawWhileShoot =
                    Mth.wrapDegrees(-getYRotFromVector(vo) + getYRotFromVector(v3))
                        .toFloat()
                cannonRecoilForce = v3.length().toFloat()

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

        turretHealth = if (compound.contains("TurretHealth")) {
            compound.getFloat("TurretHealth").takeIf { it.isFinite() } ?: getTurretMaxHealth()
        } else this.getTurretMaxHealth()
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

        turretDamaged = compound.getBoolean("TurretDamaged")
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
        loadWeaponStationStates(compound.getCompound("WeaponStationStates"))
        // 主炮 Health 以 ExtraTurrets 为权威；旧 TurretHealth 仅在没有新字段时兜底
        val mainTurretId = getTurretId(0)
        val extraMainHasHealth = mainTurretId != null && extraTurretTag.contains(mainTurretId, 10) &&
                extraTurretTag.getCompound(mainTurretId).contains("Health")
        if (extraMainHasHealth) {
            turretHealth = getTurret(0)?.health?.coerceAtLeast(0f) ?: getTurretMaxHealth()
        } else {
            getTurret(0)?.let {
                it.health = turretHealth.coerceAtLeast(0f)
                it.damaged = it.health <= 0f
            }
        }
        getTurret(0)?.let { it.damaged = it.health <= 0f }

        // Restore flight modes from NBT
        if (compound.contains("HoverMode")) {
            hoverMode = compound.getBoolean("HoverMode")
        }

        isWreck = compound.getBoolean("IsWreck")
        sympatheticDetonated = compound.getBoolean("SympatheticDetonated")
        turretBurned = compound.getBoolean("TurretBurned")
        turretBurnTimer = compound.getInt("TurretBurnTimer")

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
    }

    public override fun addAdditionalSaveData(compound: CompoundTag) {
        checkSeatsSize()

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

        compound.putFloat("TurretHealth", turretHealth.takeIf { it.isFinite() } ?: getTurretMaxHealth())
        compound.putFloat("LeftWheelHealth", leftWheelHealth)
        compound.putFloat("RightWheelHealth", rightWheelHealth)
        compound.putFloat("MainEngineHealth", mainEngineHealth)
        compound.putFloat("SubEngineHealth", subEngineHealth)

        compound.putBoolean("TurretDamaged", turretDamaged)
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
        compound.put("WeaponStationStates", saveWeaponStationStates())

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
        compound.putBoolean("TurretBurned", turretBurned)
        compound.putInt("TurretBurnTimer", turretBurnTimer)

        this.resizeItems()
        compound.put("Inventory", this.inventory.serializeNBT())

        compound.putBoolean("Locked", locked)

        val lp = loiterParams
        compound.putFloat("LoiterX", lp.x())
        compound.putFloat("LoiterY", lp.y())
        compound.putFloat("LoiterZ", lp.z())
        compound.putFloat("LoiterR", lp.w())
        compound.putBoolean("LoiterActive", loiterActive)

        val towingListTag = ListTag()
        for (uuid in towingUUIDs) {
            towingListTag.add(StringTag.valueOf(uuid))
        }
        compound.put("TowingUUIDs", towingListTag)
        // 向后兼容：同时保存第一个UUID到旧字段
        compound.putString("TowingUUID", towingUUID)
        compound.putString("TowedByUUID", towedByUUID)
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
        tag.putBoolean("EngineRunning", engineRunning())
        tag.putFloat("LaserScale", laserScale)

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
        if (!player.isShiftKeyDown || this.passengers.isNotEmpty()) return null
        if (this.isWreck) {
            return InteractionResult.PASS
        } else {
            for (item in this.getRetrieveItems()) {
                ItemHandlerHelper.giveItemToPlayer(player, item)
            }
            this.remove(RemovalReason.DISCARDED)
            this.discard()
            return InteractionResult.SUCCESS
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

        val lastDriver = if (this is OwnableEntity) this.owner else this.lastDriver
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
        if (!source.`is`(ModTags.DamageTypes.BYPASSES_VEHICLE)) {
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
                            if (turret === getTurret(0)) {
                                turretHealth = turret.health
                            }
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
     *   <li><b>Watercraft ([EngineInfo.Ship])</b>: Checked every 1 tick (full accuracy for buoyancy).</li>
     *   <li><b>Airborne ([VehicleType.AIRPLANE], [VehicleType.HELICOPTER], [VehicleType.AIRSHIP])</b>: Checked every 20 ticks.</li>
     *   <li><b>Ground vehicles</b>: Checked every 4 ticks (0.2s lag is imperceptible).</li>
     * </ul>
     */
    override fun updateInWaterStateAndDoFluidPushing(): Boolean {
        // Safety guard: execute standard logic during entity constructor initialization
        if (!isInitialized) {
            return super.updateInWaterStateAndDoFluidPushing()
        }

        val interval = when {
            engineInfo is Ship -> 1
            isAerialVehicle -> 20

            else -> 4
        }

        if (tickCount % interval != 0) {
            return isInWater
        }

        return super.updateInWaterStateAndDoFluidPushing()
    }

    override fun isInFluidType(predicate: BiPredicate<FluidType, Double>): Boolean {
        val collisionOBB = getCollisionOBB() ?: return super.isInFluidType(predicate)

        // 对于有碰撞OBB的载具，只有当OBB接触到流体时才判定为处于流体中
        val obbAABB = OBB.getWorldAABB(collisionOBB).deflate(0.001)
        if (obbAABB.hasNaN() || obbAABB.size <= 0.0) {
            return super.isInFluidType(predicate)
        }

        val level = level()
        val minX = Mth.floor(obbAABB.minX)
        val maxX = Mth.ceil(obbAABB.maxX)
        val minY = Mth.floor(obbAABB.minY)
        val maxY = Mth.ceil(obbAABB.maxY)
        val minZ = Mth.floor(obbAABB.minZ)
        val maxZ = Mth.ceil(obbAABB.maxZ)

        for (x in minX until maxX) {
            for (z in minZ until maxZ) {
                if (!level.hasChunk(x shr 4, z shr 4)) continue
                for (y in minY until maxY) {
                    val pos = BlockPos(x, y, z)
                    val fluidState = level.getFluidState(pos)
                    if (!fluidState.isEmpty) {
                        val height = (y + fluidState.getHeight(level, pos)).toDouble()
                        if (height >= obbAABB.minY) {
                            val blockAABB = AABB(
                                x.toDouble(), y.toDouble(), z.toDouble(),
                                (x + 1).toDouble(), height, (z + 1).toDouble()
                            )
                            if (OBB.isColliding(collisionOBB, blockAABB)) {
                                if (predicate.test(fluidState.fluidType, height)) {
                                    return true
                                }
                            }
                        }
                    }
                }
            }
        }
        return false
    }

    override fun isInLava(): Boolean {
        if (getCollisionOBB() == null) return super.isInLava()
        return isInFluidType { type, _ ->
            type === ForgeRegistries.FLUID_TYPES.get().getValue(Mod.mcloc("lava"))
        }
    }

    open var health: Float
        get() = this.entityData.get(HEALTH)
        set(value) {
            this.entityData.set(HEALTH, value.coerceIn(-this.getMaxHealth() - 10, this.getMaxHealth()))
        }

    open fun getMaxHealth() = computed().maxHealth
    open fun getDecoyReloadTime() = computed().decoyReloadTime
    open fun getTurretMaxHealth() = computed().partHealth.turret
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
        this.playSound(
            ModSounds.WHEEL_VEHICLE_STEP.get(),
            (deltaMovement.length() * 0.1).toFloat(),
            random.nextFloat() * 0.15f + 1.05f
        )
    }

    override fun canBeCollidedWith(): Boolean {
        return this.enableAABB()
    }

    override fun isPickable(): Boolean {
        return !this.isRemoved
    }

    override fun skipAttackInteraction(attacker: Entity): Boolean {
        return hasPassenger(attacker) || super.skipAttackInteraction(attacker)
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

    override fun baseTick() {
        if (!level().isClientSide && !entityData.get(MOUNT_STATE).isEmpty) mounts.tickGuns()
        // Cache computed vehicle data for this tick.
        // All downstream reads must use this local variable — never call computed() directly
        // inside baseTick() to avoid redundant DefaultVehicleData lookups.
        val computed = computed()

        if (usesQuaternionBody()) {
            if (this.level().isClientSide) {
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
            if (prevMotion == null) {
                prevMotion = this.deltaMovement
            }

            fakePitchO = fakePitch
            fakeRollO = fakeRoll

            this.prevPitchAngle = this.pitchAngle
            this.prevRollAngle = this.rollAngle

            if (!this.wasEngineRunning && this.engineRunning()) {
                playEngineSound.accept(this)
                playSwimSound.accept(this)
                if (computed.engineType == EngineType.TRACK) {
                    playTrackSound.accept(this)
                }
            }

            if (!this.wasHornWorking && this.hornWorking()) {
                playHornSound.accept(this)
            }

            if (!this.wasStuka && this.stuka() && engineInfo is Aircraft && (engineInfo as Aircraft).hasStukaSound) {
                playStukaSound.accept(this)
            }

            if (!this.wasHeliCrash && this.heliCrash()) {
                playHeliCrashSound.accept(this)
            }

            if (!this.wasVehicleSkip && this.vehicleSkip()) {
                playVehicleSkipSound.accept(this)
            }

            //            if (!this.wasInCarMusicPlaying && this.inCarMusicPlaying()) {
//                playInCarMusic.accept(this);
//            }
            if (playFireSound != null) {
                for ((weaponName, gunData) in gunDataMap) {
                    if (gunData.get(GunProp.SOUND_INFO).fireSoundInstances == null) continue
                    val firing = gunData.shootTimer.get() > 0
                    val was = weaponFiringState.getOrDefault(weaponName, false)
                    if (!was && firing) {
                        playFireSound!!.accept(this, weaponName)
                    }
                    weaponFiringState[weaponName] = firing
                }
            }

        } else {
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

                for ((_, gunData) in map) {
                    GunEventHandler.gunTick(this, gunData, true, cachedEnvRate)
                }
            }

            // 每 tick 无条件同步枪械数据：每个服务器 tick 都把最新 map 写入
            // entityData（force=true），由 SynchedEntityData 在实体同步时自动
            // 广播给所有追踪客户端，避免手动脏检查漏同步导致两端不同步。
            this.entityData.set(GUN_DATA_MAP, map, true)
        }

        this.wasEngineRunning = this.engineRunning()
        this.wasHornWorking = this.hornWorking()
        this.wasStuka = this.stuka()
        this.wasHeliCrash = this.heliCrash()
        this.wasVehicleSkip = this.vehicleSkip()

        this.prevRoll = this.roll

        //        this.wasInCarMusicPlaying = this.inCarMusicPlaying();
        setTurretYawO(0, getTurretYaw(0))
        setTurretPitchO(0, getTurretPitch(0))
        for (turret in turrets) {
            turret.markPrevious()
        }
        for (station in weaponStations) {
            station.markPrevious()
        }


        leftWheelRotO = this.leftWheelRot
        rightWheelRotO = this.rightWheelRot

        leftTrackO = this.leftTrack
        rightTrackO = this.rightTrack

        rudderRotO = this.rudderRot
        propellerRotO = this.propellerRot
        recoilShakeO = this.recoilShake

        if (jumpCoolDown > 0 && onGround()) {
            jumpCoolDown--
        }

        lastTickSpeed =
            Vec3(this.deltaMovement.x, this.deltaMovement.y + 0.06, this.deltaMovement.z).length()
        lastTickVerticalSpeed = this.deltaMovement.y + 0.06
        if (collisionCoolDown > 0) {
            collisionCoolDown--
        }

        laserScaleO = laserScale

        flap1LRotO = this.flap1LRot
        flap1RRotO = this.flap1RRot
        flap1L2RotO = this.flap1L2Rot
        flap1R2RotO = this.flap1R2Rot
        flap2LRotO = this.flap2LRot
        flap2RRotO = this.flap2RRot
        flap3RotO = this.flap3Rot
        deltaMovementO = deltaMovement
        positionO = position()
        absoluteSpeedO = absoluteSpeed

        super.baseTick()

        if (usesQuaternionBody() && level().isClientSide) {
            // 四元数载具的客户端已在 tick 开头用服务端姿态更新了 xRot/roll，
            // 这里恢复上一 tick 的值作为插值基准，避免 HUD/相机 20Hz 抖动。
            xRotO = quatPrevPitch
            yRotO = quatPrevYaw
            prevRoll = quatPrevRoll
        }

        if (laserScale > 0) {
            laserScale = Math.max(laserScale - 0.1f, 0f)
            laserScale *= 0.9f
        }

        if (laserScale == 0f) {
            laserLength = 0f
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

        if (this.level() is ServerLevel && this.health <= 0 && !isWreck) {
            isWreck = true
            destroy()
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

        this.travel()
        this.towedTick()
        this.towingTick()
        vehicleRadar()

        // Fixed-wing loiter runs inside aircraftEngine, before aerodynamic forces, not afterwards.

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
        this.tickWeaponStations()

        val deltaT = abs(getTurretYaw(0) - getTurretYawO(0))
        var normalizedYaw = getTurretYaw(0)
        while (normalizedYaw > 360f) {
            normalizedYaw -= 720f
            setTurretYawO(0, normalizedYaw - deltaT)
        }
        while (normalizedYaw <= -360f) {
            normalizedYaw += 720f
            setTurretYawO(0, deltaT + normalizedYaw)
        }
        setTurretYaw(0, normalizedYaw)

        if (this.cannonRecoilTime > 0) {
            cannonRecoilTime -= 1
        }

        this.recoilShake = Mth.abs(cannonRecoilForce) * 0.0000007 * cannonRecoilTime.toDouble()
            .pow(4.0) * sin(0.2 * Math.PI * (cannonRecoilTime - 2.5))
        cannonRecoilForce *= 0.93f

        if (tickCount % 4 == 0) {
            this.clearArrow()
            this.preventStacking()
            this.moveOnDragonTeeth()
            this.collideBlocks()
        }

        this.supportEntities()
        this.crushEntities()
        this.setDeltaMovement(this.deltaMovement.add(0.0, -computed.gravity, 0.0))
        this.move(MoverType.SELF, this.deltaMovement)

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

        val terrainCompat = computed.terrainCompat
        if (terrainCompat.isNotEmpty()) {
            if (!(isAerialVehicle && isWreck)) {
                this.terrainCompact(terrainCompat)
            }
        }

        if (this.leftTrack < 0) {
            this.leftTrackO = this.getTrackAnimationLength().toFloat()
            this.leftTrack = this.getTrackAnimationLength().toFloat()
        }

        if (this.leftTrack > this.getTrackAnimationLength()) {
            this.leftTrackO = 0f
            this.leftTrack = 0f
        }

        if (this.rightTrack < 0) {
            this.rightTrackO = this.getTrackAnimationLength().toFloat()
            this.rightTrack = this.getTrackAnimationLength().toFloat()
        }

        if (this.rightTrack > this.getTrackAnimationLength()) {
            this.rightTrackO = 0f
            this.rightTrack = 0f
        }

        if (turretBurnTimer > 0) {
            turretBurnTimer--
        }

        if (level().isClientSide) {
            absoluteSpeedLerp = Mth.lerp(0.2, absoluteSpeedLerp, positionO.vectorTo(position()).length())
            absoluteSpeed = absoluteSpeedLerp

            fakeRoll *= 0.8f
            fakePitch *= 0.8f

            if (prevMotion != null) {
                val motion = this.deltaMovement
                var acceleration = prevMotion?.let { motion.subtract(it) }

                if (acceleration != null && acceleration.length() > 0.02) {
                    acceleration = acceleration.normalize().scale(0.02)
                }

                val yaw = this.yRot
                val sinYaw = Mth.sin(yaw * Mth.DEG_TO_RAD)
                val cosYaw = Mth.cos(yaw * Mth.DEG_TO_RAD)

                val forward = Vec3(-sinYaw.toDouble(), 0.0, cosYaw.toDouble())
                val right = Vec3(-cosYaw.toDouble(), 0.0, -sinYaw.toDouble())

                val accelForward: Double = acceleration!!.multiply(1.0, 0.0, 1.0).dot(forward)
                val accelRight: Double = acceleration.multiply(1.0, 0.0, 1.0).dot(right)

                val targetPitch = (15 * accelForward).toFloat()
                val omegaP = 2.0f * Math.PI.toFloat() * 2f
                val zetaP = 0.6f
                val angularAccelP: Float =
                    omegaP * omegaP * (targetPitch - pitchAngle) - 2 * zetaP * omegaP * pitchVelocity
                pitchVelocity += angularAccelP * 0.05f // dt = 0.05s
                pitchAngle += pitchVelocity * 0.05f

                val targetRoll = (20 * accelRight).toFloat()
                val omegaR = 2.0f * Math.PI.toFloat() * 2f
                val zetaR = 0.6f
                val angularAccelR: Float =
                    omegaR * omegaR * (targetRoll - rollAngle) - 2 * zetaR * omegaR * rollVelocity
                rollVelocity += angularAccelR * 0.05f
                rollAngle += rollVelocity * 0.05f

                prevMotion = motion

                fakePitch -= pitchAngle * computed.inertiaRotateRate
                fakeRoll -= rollAngle * computed.inertiaRotateRate
            }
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
            this.updateOBB()
            this.refreshBoundingBoxFromOBBs()
        }

        if (level() is ServerLevel && VehicleConfig.VEHICLE_CHUNK_LOADING.get() && computed.keepChunkLoaded) {
            this.keepChunkLoaded(this.position())
            this.keepChunkLoaded(position().add(deltaMovement.normalize().scale(16.0)))
        }

        computed.handLoadedPayload?.let { releaseHandPayload(this, it) }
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

    open fun towedTick() {
        VehicleMotionUtils.towedTick(this)
    }

    open fun towingTick() {
        VehicleMotionUtils.towingTick(this)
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
            val stringOrVec3 = radarInfo.direction
            val dirVec = getRadarVec(1f, stringOrVec3)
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

    fun getRadarVec(partialTicks: Float, stringOrVec3: StringOrVec3?): Vec3 {
        if (stringOrVec3 == null) {
            return getViewVector(partialTicks)
        } else if (stringOrVec3.isString) {
            return getVectorFromString(stringOrVec3.string!!, partialTicks)
        } else {
            val vec3 = stringOrVec3.vec3!!
            val worldPosition = VehicleVecUtils.transformPosition(
                getVehicleTransform(partialTicks),
                vec3.x + stringOrVec3.vec3.x,
                vec3.y + stringOrVec3.vec3.y,
                vec3.z + stringOrVec3.vec3.z
            )

            val worldPositionO = VehicleVecUtils.transformPosition(
                getVehicleTransform(partialTicks),
                vec3.x,
                vec3.y,
                vec3.z
            )

            val startPos = Vec3(worldPositionO.x, worldPositionO.y, worldPositionO.z)
            val endPos = Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
            return startPos.vectorTo(endPos).normalize()
        }
    }

    override fun canFreeze() = false

    /**
     * Returns whether any OBB of this vehicle is currently in contact with the
     * ground, using a **short-lived tick cache** to amortise the cost of the
     * block-collision iteration in [VehicleMotionUtils.checkObbOnGround].
     *
     * The result is refreshed at most every [OBB_GROUND_CACHE_TICKS] ticks.
     * For large vehicles (e.g. KirovEntity) this halves the number of expensive
     * block-state lookups caused by the OBB ground-check.
     *
     * @return `true` if any OBB is touching the ground
     */
    fun checkObbOnGroundCached(): Boolean {
        if (tickCount - obbOnGroundCacheTick >= OBB_GROUND_CACHE_TICKS) {
            cachedObbOnGround = VehicleMotionUtils.checkObbOnGround(this)
            obbOnGroundCacheTick = tickCount
        }
        return cachedObbOnGround
    }

    open fun updateOBB() {
        // Deduplicate transform computation: if multiple OBBs share the same
        // transform string (e.g. several body panels under "Default"), we compute
        // the Matrix4d only once and reuse it for all of them.
        // Typical vehicle has 2–4 unique transform keys, so a small HashMap is ideal.
        val transformCache = HashMap<String?, Matrix4d>(4)

        this.obb.forEach { obbInfo ->
            // Compute or retrieve cached transform for this key.
            val transform = transformCache.getOrPut(obbInfo.transform) {
                this.getTransformFromString(obbInfo.transform)
            }

            val obb = obbInfo.getOBB()
            val worldPos = this.transformPosition(
                transform, obbInfo.position.x, obbInfo.position.y, obbInfo.position.z
            )

            // 只有载具殉爆/飞炮塔才让炮塔 OBB 失效；普通受损或车体低血不改变 OBB。
            val zeroExtents = hasTurret() && sympatheticDetonated
                    && (obbInfo.transform?.startsWith("Turret") == true || obbInfo.transform?.startsWith("Barrel") == true)
            if (zeroExtents) {
                obb.setExtents(Vector3d(0.0, 0.0, 0.0))
            } else {
                obb.setExtents(Vector3d(obbInfo.size.x, obbInfo.size.y, obbInfo.size.z))
            }

            obb.center.set(Vec3(worldPos.x, worldPos.y, worldPos.z).toVector3d())
            obb.updateRotation(this.getRotationFromString(obbInfo.rotation))

            val rotate = obbInfo.customRotate
            obb.rotation.mul(Quaterniond(Axis.YP.rotationDegrees(rotate.y.toFloat())))
            obb.rotation.mul(Quaterniond(Axis.XP.rotationDegrees(rotate.x.toFloat())))
            obb.rotation.mul(Quaterniond(Axis.ZP.rotationDegrees(rotate.z.toFloat())))
        }
    }

    open val shootSoundInstance: SoundEvent?
        get() {
            for (gunData in gunDataMap.values) {
                val instance = gunData.get(GunProp.SOUND_INFO).fireSoundInstances
                if (instance != null) return instance
            }
            return SoundEvents.EMPTY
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
        return gunData.shootTimer.get() * 0.25f
    }

    open fun weaponShootingPitch(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 1f
        return (0.98f + gunData.shootTimer.get() * 0.01f - (if (gunData.heat.get() > 80) (gunData.heat.get() - 80) * 0.01 else 0.0)).toFloat()
    }

    open val isFiring: Boolean
        get() {
            for (seatIndex in computed().seats().indices) {
                val gunData = getGunData(seatIndex) ?: continue
                val instance = gunData.get(GunProp.SOUND_INFO).fireSoundInstances
                if (instance != null && gunData.shootTimer.get() > 0) {
                    return true
                }
            }
            return false
        }

    open fun shootingVolume(): Float {
        for (seatIndex in computed().seats().indices) {
            val gunData = getGunData(seatIndex) ?: continue
            val instance = gunData.get(GunProp.SOUND_INFO).fireSoundInstances
            if (instance != null) {
                return gunData.shootTimer.get() * 0.25f
            }
        }
        return 0f
    }

    open fun shootingPitch(): Float {
        for (seatIndex in computed().seats().indices) {
            val gunData = getGunData(seatIndex) ?: continue
            val instance = gunData.get(GunProp.SOUND_INFO).fireSoundInstances
            if (instance != null) {
                return (0.98f + gunData.shootTimer.get() * 0.01f - (if (gunData.heat.get() > 80) (gunData.heat.get() - 80) * 0.01 else 0.0)).toFloat()
            }
        }
        return 1f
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

    open fun turretBurnEffectPos(): Vec3? {
        return VehicleEffectUtils.turretBurnEffectPos(this)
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
        setTurretYaw(0, Mth.clamp(getTurretYaw(0), -turretMaxYaw, -turretMinYaw))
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
     * 若坐位显式配置了 MinYaw/MaxYaw（非默认 ±514）且坐位固定在车体坐标系
     * （Vehicle / VehicleFlat），则把“坐位朝向 + 视角偏航限位”映射到炮塔本地偏航：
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
            (seat.transform == "Vehicle" || seat.transform == "VehicleFlat")
        ) {
            val controller = getNthEntity(controllerSeat)
            if (controller != null) {
                val centerDir = getTransformDirection(1f, controller)
                val hullRot = Matrix4d(getVehicleTransformWithCustomPitch(1f))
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

    open fun turretAutoAimFromVector(shootVec: Vec3) {
        VehicleWeaponUtils.turretAutoAimFromVector(this, shootVec)
    }

    open fun turretAutoAimFromUuid(uuid: String, pLiving: LivingEntity) {
        VehicleWeaponUtils.turretAutoAimFromUuid(this, uuid, pLiving)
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

    private fun clampRotation(entity: Entity) {
        val index = getSeatIndex(entity)
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return
        val seat = seats[index]

        var vec3 = getTransformDirection(1f, entity)

        if (seat.transform.startsWith("Barrel") && controlsAnyTurret(getSeatIndex(entity))) {
            vec3 = getTransformDirectionFromString(1f, entity, "Turret:" + (getTurretId(0) ?: "main"))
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

        // 相机已经由炮管骨骼驱动时，玩家视角不需要再被硬夹到 turret ±16°；
        // 否则高灵敏度快速转视角会形成“视角撞墙、炮塔继续走”的反向观感。
        val cameraFollowsBarrel = seat.cameraBone?.direction?.equals("barrel", ignoreCase = true) == true
        if (!cameraFollowsBarrel && seat.transform.startsWith("Turret") && controlsAnyTurret(getSeatIndex(entity))) {
            if (!entity.level().isClientSide) return
            if (mc.options.cameraType != CameraType.FIRST_PERSON) return

            val f4 = Mth.wrapDegrees(entity.yRot - -getYRotFromVector(vec3)).toFloat()
            val f5 = Mth.clamp(f2, -16f, 16f)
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
            val vehicleYawDelta = Mth.wrapDegrees(this.yRot - this.yRotO)
            entity.yRot += vehicleYawDelta
        }

        if (seat.transform == "Vehicle" || seat.transform == "VehicleFlat") {
            if (!seat.canRotateHead) {
                entity.yRot = yaw
            }
        }

        if (!seat.canRotateBody) {
            entity.setYBodyRot(yaw)
        }
    }

    open fun getTransformDirection(ticks: Float, entity: Entity): Vec3 {
        val index = getSeatIndex(entity)
        val seat = computed().seats()[index]
        val passengerRot = seat.orientation
        val transform = getTransformFromString(seat.transform, ticks).rotate(Axis.YP.rotationDegrees(-passengerRot))
        val posO = transformPosition(transform, 0.0, 0.0, 0.0)
        val pos = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(posO.x, posO.y, posO.z).vectorTo(Vec3(pos.x, pos.y, pos.z))
    }

    open fun getTransformDirectionNoOrientation(ticks: Float, entity: Entity): Vec3 {
        val index = getSeatIndex(entity)
        val seat = computed().seats()[index]
        val transform = getTransformFromString(seat.transform, ticks)
        val posO = transformPosition(transform, 0.0, 0.0, 0.0)
        val pos = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(posO.x, posO.y, posO.z).vectorTo(Vec3(pos.x, pos.y, pos.z))
    }

    open fun getTransformDirectionFromString(ticks: Float, entity: Entity, string: String): Vec3 {
        val index = getSeatIndex(entity)
        val seat = computed().seats()[index]
        val passengerRot = seat.orientation
        val transform = getTransformFromString(string, ticks).rotate(Axis.YP.rotationDegrees(-passengerRot))
        val posO = transformPosition(transform, 0.0, 0.0, 0.0)
        val pos = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(posO.x, posO.y, posO.z).vectorTo(Vec3(pos.x, pos.y, pos.z))
    }

    public override fun positionRider(passenger: Entity, callback: MoveFunction) {
        if (!this.hasPassenger(passenger)) {
            return
        }

        val index = getSeatIndex(passenger)
        val seats = computed().seats()
        if (index < 0 || index >= seats.size) return

        val seat = seats[index]
        passengerPos(passenger, callback, seat.position, seat.transform)
    }

    open fun passengerPos(passenger: Entity, callback: MoveFunction, vec3: Vec3, string: String?) {
        val worldPosition = transformPosition(getTransformFromString(string), vec3.x, vec3.y, vec3.z)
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

        vectorTransform["DeltaMovement"] = Function { _ -> deltaMovement.normalize() }
        vectorTransform["Up"] = Function { ticks -> this.getUpVec(ticks) }
        vectorTransform["Default"] = Function { partialTicks -> this.getViewVector(partialTicks) }

        rotationTransform["RotationsYaw"] = Function { tick -> VectorTool.combineRotationsYaw(tick, this) }
        rotationTransform["Default"] = Function { tick -> VectorTool.combineRotations(tick, this) }
    }

    open fun getTransformFromString(string: String?): Matrix4d {
        return getTransformFromString(string, 1f)
    }

    open fun getTransformFromString(string: String?, ticks: Float): Matrix4d {
        if (string != null && string.startsWith("Turret:")) {
            return getTurretTransformById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("Barrel:")) {
            return getBarrelTransformById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("StationBarrel:")) {
            return getStationBarrelTransformById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("Station:")) {
            return getStationTransformById(string.substringAfter(':'), ticks)
        }
        return positionTransform
            .getOrDefault(string, positionTransform["Default"])!!
            .apply(ticks)
    }

    open fun getVectorFromString(string: String?): Vec3 {
        return getVectorFromString(string, 0f)
    }

    open fun getVectorFromString(string: String?, ticks: Float): Vec3 {
        if (string != null && string.startsWith("Turret:")) {
            return getTurretVectorById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("Barrel:")) {
            return getBarrelVectorById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("StationBarrel:")) {
            return getStationBarrelVectorById(string.substringAfter(':'), ticks)
        }
        if (string != null && string.startsWith("Station:")) {
            return getStationVectorById(string.substringAfter(':'), ticks)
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

    open fun cameraDirection(): Vec3 {
        return Vec3(mc.gameRenderer.mainCamera.lookVector)
    }

    open fun getRotationFromString(string: String?): Quaterniond {
        return getRotationFromString(string, 0f)
    }

    open fun getRotationFromString(string: String?, ticks: Float): Quaterniond {
        if (string != null && (string.startsWith("Turret:") || string.startsWith("Barrel:") || string.startsWith("Station:") || string.startsWith("StationBarrel:"))) {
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
                deltaMovement.length() * gunData.get(GunProp.VELOCITY),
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
        if (data != null) {
            val vec3 = data.firePosition()

            val worldPosition = transformPosition(
                this.getTransformFromString(data.get(GunProp.SHOOT_POS).transform, ticks),
                vec3.x, vec3.y, vec3.z
            )

            return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
        }
        return getEyePosition(ticks)
    }

    open fun getShootPos(weaponName: String, ticks: Float): Vec3 {
        val data = getGunData(weaponName)
        if (data != null) {
            val vec3 = data.firePosition()

            val worldPosition = transformPosition(
                this.getTransformFromString(data.get(GunProp.SHOOT_POS).transform, ticks),
                vec3.x, vec3.y, vec3.z
            )

            return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
        }
        return getEyePosition(ticks)
    }

    /**
     * @param entity 操控载具的实体
     * @return 所有炮弹发射位置的中心点，用于HUD瞄准
     */
    open fun getShootPosForHud(entity: Entity?, ticks: Float): Vec3 {
        val data = getGunData(getSeatIndex(entity))
        if (data != null) {
            val vec3 = data.firePositionForHud()

            val worldPosition = transformPosition(
                this.getTransformFromString(data.get(GunProp.SHOOT_POS).transform, ticks),
                vec3.x, vec3.y, vec3.z
            )

            return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
        }
        return getEyePosition(ticks)
    }

    /**
     * @param entity 操控载具的实体
     * @return 所有炮弹发射位置的方向，用于HUD瞄准
     */
    open fun getShootDirectionForHud(entity: Entity, partialTicks: Float): Vec3 {
        val data = getGunData(getSeatIndex(entity)) ?: return getViewVector(partialTicks)

        val stringOrVec3 = data.fireDirectionForHud()

        if (stringOrVec3 == null) {
            return getViewVec(entity, partialTicks)
        } else if (stringOrVec3.isString) {
            return getVectorFromString(stringOrVec3.string!!, partialTicks, getSeatIndex(entity))
        } else {
            val vec3 = stringOrVec3.vec3!!
            val worldPosition = transformPosition(
                getTransformFromString(data.get(GunProp.SHOOT_POS).transform, partialTicks),
                vec3.x + stringOrVec3.vec3.x,
                vec3.y + stringOrVec3.vec3.y,
                vec3.z + stringOrVec3.vec3.z
            )

            val worldPositionO = transformPosition(
                getTransformFromString(data.get(GunProp.SHOOT_POS).transform, partialTicks),
                vec3.x, vec3.y, vec3.z
            )

            val startPos = Vec3(worldPositionO.x, worldPositionO.y, worldPositionO.z)
            val endPos = Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
            return startPos.vectorTo(endPos).normalize()
        }
    }


    open fun getShootVec(seatIndex: Int, ticks: Float): Vec3? {
        return getShootVec(getNthEntity(seatIndex), ticks)
    }

    open fun getShootVec(entity: Entity?, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getShootVec(this, entity, partialTicks)
    }

    /** 当前武器 ShootPos.Transform 对应的炮塔序号；找不到时回退 0。 */
    open fun getTurretIndexForGun(passenger: Entity?): Int {
        val data = getGunData(passenger) ?: return 0
        return getTurretIndexForTransform(data.get(GunProp.SHOOT_POS).transform)
    }

    open fun getTurretIndexForTransform(transform: String?): Int {
        val t = transform?.trim() ?: return 0
        val id = when {
            t.startsWith("Barrel:") -> t.substringAfter(':')
            t.startsWith("Turret:") -> t.substringAfter(':')
            t.startsWith("StationBarrel:") -> weaponStation(t.substringAfter(':'))?.def?.turret ?: return 0
            t.startsWith("Station:") -> weaponStation(t.substringAfter(':'))?.def?.turret ?: return 0
            else -> return 0
        }.trim()
        val index = turrets.indexOfFirst { it.def.id == id }
        return if (index >= 0) index else 0
    }

    open fun getShootVec(weaponName: String, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getShootVec(this, weaponName, partialTicks)
    }

    open fun getViewVec(entity: Entity, partialTicks: Float): Vec3 {
        return VehicleVecUtils.getViewVec(this, entity, partialTicks)
    }

    open fun getViewPos(entity: Entity, partialTicks: Float): Vec3? {
        return VehicleVecUtils.getViewPos(this, entity, partialTicks)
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
        var hitResult = TraceTool.pickNew(eye, 512.0, this)

        val viewVec = getViewVec(shooter, partialTick)
        val toVec = eye.add(viewVec.x * entityReach, viewVec.y * entityReach, viewVec.z * entityReach)
        val aabb = boundingBox.expandTowards(viewVec.scale(entityReach)).inflate(1.0)
        val entityHitResult = ProjectileUtil.getEntityHitResult(
            this, eye, toVec, aabb,
            { p ->
                !p!!.isSpectator
                        && p.isAlive
                        && SeekTool.BASIC_FILTER.test(p)
                        && !p.type.`is`(ModTags.EntityTypes.DECOY)
                        && SeekTool.NOT_IN_SMOKE.test(p)
                        && p !== shooter
                        && p.vehicle != shooter.vehicle
                        && (p !is Projectile)
            }, distance
        )
        if (entityHitResult != null) {
            hitResult = entityHitResult
        }
        if (hitResult.type == HitResult.Type.ENTITY) {
            if (entityHitResult != null) {
                return entityHitResult.entity
            }
        }
        return null
    }

    /**
     * @param entity 操控载具的实体
     * @return 炮弹发射时的初始速度
     */
    open fun getProjectileVelocity(entity: Entity?): Float {
        val gunData = getGunData(getSeatIndex(entity)) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (deltaMovement.length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(seatIndex: Int): Float {
        val gunData = getGunData(seatIndex) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (deltaMovement.length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(weaponName: String): Float {
        val gunData = getGunData(weaponName) ?: return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (deltaMovement.length() * gunData.get(GunProp.VELOCITY)).toFloat()
        }

        return gunData.get(GunProp.VELOCITY).toFloat()
    }

    open fun getProjectileVelocity(gunData: GunData?): Float {
        if (gunData == null) return 25f
        if (gunData.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            return (deltaMovement.length() * gunData.get(GunProp.VELOCITY)).toFloat()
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
        val computed = computed()

        val engineType = computed.engineType
        if (engineType == EngineType.EMPTY) return
        if (engineType == EngineType.FIXED) {
            this.fixedEngine()
            return
        }

        if (this.engineInfo == null) {
            val engineInfo = computed.engineInfo
            try {
                val serializer = when (engineType) {
                    EngineType.WHEEL -> Wheel.serializer()
                    EngineType.TRACK -> Track.serializer()
                    EngineType.HELICOPTER -> Helicopter.serializer()
                    EngineType.DRONE -> Drone.serializer()
                    EngineType.FPV_DRONE -> FpvDrone.serializer()
                    EngineType.SHIP -> Ship.serializer()
                    EngineType.AIRCRAFT -> Aircraft.serializer()
                    EngineType.WHEELCHAIR -> WheelChair.serializer()
                    EngineType.TOM6 -> Tom6.serializer()
                    EngineType.AIRSHIP -> AirShip.serializer()

                    else -> null
                }

                this.engineInfo = if (serializer == null) {
                    null
                } else {
                    DataLoader.JSON.decodeFromJsonElement(serializer, engineInfo)
                }
            } catch (e: Exception) {
                Mod.LOGGER.error("Failed to parse engine info for vehicle {}, {}", this, e)
            }
        } else {
            this.engineInfo!!.work(this)
        }
    }

    open fun getEngineSoundVolume(): Float {
        val computed = computed()

        val engineType = computed.engineType
        if (engineType == EngineType.EMPTY || engineType == EngineType.FIXED) return 0f

        // Fallback to computed engineInfo JSON when runtime engineInfo is not yet initialized (e.g. phantom entities)
        val engineSoundVolume = this.engineInfo?.engineSoundVolume
            ?: computed.engineInfo["EngineSoundVolume"]?.jsonPrimitive?.floatOrNull
            ?: 0.4f

        return when (engineType) {
            EngineType.TRACK -> Math.max(
                Mth.abs(power),
                Mth.abs(1.4f * deltaRot)
            ) * engineSoundVolume

            EngineType.HELICOPTER, EngineType.DRONE, EngineType.FPV_DRONE -> synchedPropellerRot * engineSoundVolume
            EngineType.TOM6 -> deltaMovement.length().toFloat()
            EngineType.AIRSHIP -> Mth.clamp(
                Mth.abs(power) * engineSoundVolume + engineSoundVolume,
                engineSoundVolume,
                1.5f
            )

            else -> Mth.abs(power) * engineSoundVolume
        }
    }

    open fun getVehicleTransform(ticks: Float): Matrix4d {
        val transformV = this.getVehicleYOffsetTransform(ticks)
        val transform = Matrix4d()
        val worldPosition = transformPosition(transform, 0.0, -this.rotateOffsetHeight, 0.0)
        transformV.translate(worldPosition.x, worldPosition.y, worldPosition.z)
        return transformV
    }

    open fun getVehicleTransformWithCustomPitch(ticks: Float): Matrix4d {
        val transformV = this.getVehicleYOffsetTransform(ticks)
        val transform = Matrix4d()
        val worldPosition = transformPosition(transform, 0.0, -this.rotateOffsetHeight, 0.0)
        transformV.translate(worldPosition.x, worldPosition.y, worldPosition.z)
        transformV.rotate(Axis.XP.rotationDegrees(turretCustomPitch))
        return transformV
    }

    // From Immersive_Aircraft
    open fun getVehicleYOffsetTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getVehicleYOffsetTransform(this, partialTicks)
    }

    open val rotateOffsetHeight: Double
        get() = computed().rotateOffsetHeight.toDouble()

    open val laserBaseScale: Double
        get() = computed().laserScale.toDouble()

    open fun getVehicleFlatTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getVehicleFlatTransform(this, partialTicks)
    }

    open fun getClientVehicleTransform(partialTicks: Float): Matrix4d {
        return VehicleVecUtils.getClientVehicleTransform(this, partialTicks)
    }

    open fun hasTurret() = getTurret(0) != null

    open val turretPos: Vec3?
        get() = getTurret(0)?.def?.pivot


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
        get() = getTurret(0)?.def?.yawRange?.x ?: 0f

    open val turretMaxYaw: Float
        /**
         * @return 炮塔最大偏航
         */
        get() = getTurret(0)?.def?.yawRange?.y ?: 0f

    open val turretMinPitch: Float
        /**
         * @return 炮塔最小俯角
         */
        get() = getTurret(0)?.def?.pitchRange?.x ?: 0f

    open val turretMaxPitch: Float
        /**
         * @return 炮塔最大仰角
         */
        get() = getTurret(0)?.def?.pitchRange?.y ?: 0f

    open val barrelPosition: Vec3?
        get() = getTurret(0)?.def?.barrelPos

    open val turretCustomPitch: Float
        /**
         * @return 炮塔自定义俯仰
         */
        get() = getTurret(0)?.def?.customPitch ?: 0f

    /** 按 Id 获取炮塔变换；main 走旧单炮塔路径 */
    open fun getTurretTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getTurretId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getTurretTransformById(id, partialTicks)
    }

    open fun getTurretYawTransform(index: Int, partialTicks: Float): Matrix4d {
        val turret = getTurret(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        val transform = getVehicleTransformWithCustomPitch(partialTicks)
        val pivot = turret.def.pivot
        transform.translate(pivot.x, pivot.y, pivot.z)
        transform.rotate(Axis.YP.rotationDegrees(Mth.lerp(partialTicks, turret.yawO, turret.yaw)))
        return transform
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

    open fun getTurretTransformById(id: String, partialTicks: Float): Matrix4d {
        if (id.isBlank()) return getVehicleTransformWithCustomPitch(partialTicks)
        val turret = turretRuntime(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        val transform = getVehicleTransformWithCustomPitch(partialTicks)
        val yawPivot = turret.def.pivot
        // Turret 只应用 yaw；pitch 属于 Barrel，保持旧 API 语义
        transform.translate(yawPivot.x, yawPivot.y, yawPivot.z)
        transform.rotate(Axis.YP.rotationDegrees(Mth.lerp(partialTicks, turret.yawO, turret.yaw)))
        return transform
    }

    open fun getTurretVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getTurretTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }

    /** 按 Id 获取炮管/炮口变换（多炮塔通用）：yaw → 炮管安装点 → pitch，保持旧炮口语义 */
    open fun getBarrelTransformById(id: String, partialTicks: Float): Matrix4d {
        val turret = turretRuntime(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        val yawPivot = turret.def.pivot
        val pitchPivot = turret.def.pitchPivot ?: yawPivot
        val transform = getVehicleTransformWithCustomPitch(partialTicks)
        transform.translate(yawPivot.x, yawPivot.y, yawPivot.z)
        transform.rotate(Axis.YP.rotationDegrees(Mth.lerp(partialTicks, turret.yawO, turret.yaw)))
        transform.translate(
            pitchPivot.x - yawPivot.x,
            pitchPivot.y - yawPivot.y,
            pitchPivot.z - yawPivot.z
        )
        turret.def.barrelPos?.let { transform.translate(it.x, it.y, it.z) }
        transform.rotate(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, turret.pitchO, turret.pitch)))
        return transform
    }

    open fun getBarrelVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getBarrelTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }

    /** 按 Id 获取武器站炮管变换 */
    open fun getStationBarrelTransformById(id: String, partialTicks: Float): Matrix4d {
        val station = weaponStation(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        // 先 yaw/安装角，再平移到炮管安装点，最后 pitch（与旧 barrel 语义一致）
        val transform = buildStationTransform(station, partialTicks, true, false)
        val pos = station.def.barrelPos
        transform.translate(pos.x, pos.y, pos.z)
        if (station.def.pitchBone != null) {
            transform.rotate(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, station.pitchO, station.pitch)))
        }
        return transform
    }

    open fun getStationBarrelVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getStationBarrelTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }

    /** 按 Id 获取炮塔/炮管/武器站/武器站炮管的旋转 */
    open fun getTurretRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getTurretTransformById(id, partialTicks)))

    open fun getBarrelRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getBarrelTransformById(id, partialTicks)))

    open fun getStationRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getStationTransformById(id, partialTicks)))

    open fun getStationBarrelRotationById(id: String, partialTicks: Float): Quaterniond =
        Quaterniond().setFromUnnormalized(Matrix3d(getStationBarrelTransformById(id, partialTicks)))

    /** 按 Id 获取武器站变换（父炮塔/车体 + 固定安装角；独立轴暂由 station state 处理） */
    private fun buildStationTransform(
        station: WeaponStationRuntime,
        partialTicks: Float,
        includeYaw: Boolean,
        includePitch: Boolean
    ): Matrix4d {
        val parentId = station.def.turret.trim()
        // 武器站必须挂在炮塔下；无父炮塔的旧/非法数据回退车体（不会生成“车体固定站”语义）
        val transform = if (parentId.isNotEmpty()) {
            getTurretTransformById(parentId, partialTicks)
        } else {
            getVehicleTransformWithCustomPitch(partialTicks)
        }
        val pos = station.def.pivot
        transform.translate(pos.x, pos.y, pos.z)
        transform.rotate(Axis.YP.rotationDegrees(station.def.localYaw))
        transform.rotate(Axis.XP.rotationDegrees(station.def.localPitch))
        if (includeYaw && station.def.yawBone != null) {
            transform.rotate(Axis.YP.rotationDegrees(Mth.lerp(partialTicks, station.yawO, station.yaw)))
        }
        if (includePitch && station.def.pitchBone != null) {
            transform.rotate(Axis.XP.rotationDegrees(Mth.lerp(partialTicks, station.pitchO, station.pitch)))
        }
        return transform
    }

    open fun getWeaponStation(index: Int): WeaponStationRuntime? = weaponStations.getOrNull(index)

    open fun getStationId(index: Int): String? = getWeaponStation(index)?.def?.id

    open fun getStationYaw(index: Int): Float = getWeaponStation(index)?.yaw ?: 0f

    open fun setStationYaw(index: Int, value: Float) {
        if (value.isFinite()) getWeaponStation(index)?.yaw = value
    }

    open fun getStationPitch(index: Int): Float = getWeaponStation(index)?.pitch ?: 0f

    open fun setStationPitch(index: Int, value: Float) {
        if (value.isFinite()) getWeaponStation(index)?.pitch = value
    }

    open fun getStationYawO(index: Int): Float = getWeaponStation(index)?.yawO ?: 0f

    open fun getStationYaw(index: Int, partialTicks: Float): Float {
        val station = getWeaponStation(index) ?: return 0f
        return Mth.lerp(partialTicks, station.yawO, station.yaw)
    }

    open fun getStationPitch(index: Int, partialTicks: Float): Float {
        val station = getWeaponStation(index) ?: return 0f
        return Mth.lerp(partialTicks, station.pitchO, station.pitch)
    }

    open fun setStationYawO(index: Int, value: Float) {
        if (value.isFinite()) getWeaponStation(index)?.yawO = value
    }

    open fun getStationPitchO(index: Int): Float = getWeaponStation(index)?.pitchO ?: 0f

    open fun setStationPitchO(index: Int, value: Float) {
        if (value.isFinite()) getWeaponStation(index)?.pitchO = value
    }

    open fun getStationTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getStationId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getStationTransformById(id, partialTicks)
    }

    open fun getStationVector(index: Int, partialTicks: Float): Vec3 {
        val id = getStationId(index) ?: return getViewVector(partialTicks)
        return getStationVectorById(id, partialTicks)
    }

    open fun getStationBarrelTransform(index: Int, partialTicks: Float): Matrix4d {
        val id = getStationId(index) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return getStationBarrelTransformById(id, partialTicks)
    }

    open fun getStationBarrelVector(index: Int, partialTicks: Float): Vec3 {
        val id = getStationId(index) ?: return getViewVector(partialTicks)
        return getStationBarrelVectorById(id, partialTicks)
    }

    open fun getStationRotation(index: Int, partialTicks: Float): Quaterniond {
        val id = getStationId(index) ?: return Quaterniond().setFromUnnormalized(Matrix3d(getVehicleTransform(partialTicks)))
        return getStationRotationById(id, partialTicks)
    }

    open fun getStationBarrelRotation(index: Int, partialTicks: Float): Quaterniond {
        val id = getStationId(index) ?: return Quaterniond().setFromUnnormalized(Matrix3d(getVehicleTransform(partialTicks)))
        return getStationBarrelRotationById(id, partialTicks)
    }

    open fun getStationTransformById(id: String, partialTicks: Float): Matrix4d {
        val station = weaponStation(id) ?: return getVehicleTransformWithCustomPitch(partialTicks)
        return buildStationTransform(station, partialTicks, true, true)
    }

    open fun getStationVectorById(id: String, partialTicks: Float): Vec3 {
        val transform = getStationTransformById(id, partialTicks)
        val root = transformPosition(transform, 0.0, 0.0, 0.0)
        val target = transformPosition(transform, 0.0, 0.0, 1.0)
        return Vec3(root.x, root.y, root.z).vectorTo(Vec3(target.x, target.y, target.z))
    }




    open fun transformPosition(transform: Matrix4d, x: Double, y: Double, z: Double): Vector4d {
        return transform.transform(Vector4d(x, y, z, 1.0))
    }

    open fun handleClientSync() {
        // Dont replace client values
        if (!level().isClientSide) {
            serverYaw = yRot
            serverPitch = xRot
        }

        if (isControlledByLocalInstance) {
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
        this.xO = x
        this.yO = y
        this.zO = z
        this.serverYaw = yaw
        this.serverPitch = pitch
        this.interpolationSteps = 10
    }

    override fun getDismountLocationForPassenger(passenger: LivingEntity): Vec3 {
        val index = this.getTagSeatIndex(passenger)
        return if (index < 0) {
            super.getDismountLocationForPassenger(passenger)
        } else {
            this.getDismountLocationForIndex(passenger, index)
        }
    }

    /**
     * 获取第N个乘客的坐下位置
     *
     * @param passenger 乘客
     * @param index     座位
     * @return 下车的位置
     */
    open fun getDismountLocationForIndex(passenger: LivingEntity, index: Int): Vec3 {
        val seats = this.computed().seats()
        if (index >= seats.size) return dismount(passenger)

        val dismountInfo = seats[index].dismountInfo
        if (dismountInfo != null) {
            val vec3 = dismountInfo.position
            if (vec3 != null) {
                val worldPosition = transformPosition(
                    this.getTransformFromString(dismountInfo.transform),
                    vec3.x, vec3.y, vec3.z
                )
                return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
            } else {
                return dismount(passenger)
            }
        } else {
            return dismount(passenger)
        }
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
            val list = mutableListOf<Vec3>()
            val exitHeight = level().getBlockFloorHeight(exitPos)
            if (DismountHelper.isBlockFloorValid(exitHeight)) {
                list.add(Vec3(ox, exitPos.y.toDouble() + exitHeight, oz))
            }
            val floorHeight = level().getBlockFloorHeight(floorPos)
            if (DismountHelper.isBlockFloorValid(floorHeight)) {
                list.add(Vec3(ox, floorPos.y.toDouble() + floorHeight, oz))
            }
            for (entityPose in passenger.dismountPoses) {
                for (vec3d2 in list) {
                    if (!DismountHelper.canDismountTo(level(), vec3d2, passenger, entityPose)) continue
                    passenger.pose = entityPose
                    return vec3d2
                }
            }
        }
        return super.getDismountLocationForPassenger(passenger)
    }

    open fun getEjectionPosition(passenger: LivingEntity, index: Int): Vec3 {
        val seats = this.computed().seats()
        if (index >= seats.size) return passenger.position()

        val dismountInfo = seats[index].dismountInfo
        if (dismountInfo != null) {
            val vec3 = dismountInfo.ejectPosition ?: return passenger.position()
            val worldPosition = transformPosition(
                this.getTransformFromString(dismountInfo.transform),
                vec3.x, vec3.y, vec3.z
            )

            return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
        }
        return passenger.position()
    }

    open fun allowEjection(seatIndex: Int) =
        computed().seats().getOrNull(seatIndex)?.dismountInfo?.canEject ?: false

    open fun removeSeatIndexTag(entity: Entity) {
        entity.persistentData.remove(TAG_SEAT_INDEX)
    }

    open fun getEjectionMovement(entity: LivingEntity?, index: Int): Vec3 {
        val dismountInfo = this.computed().seats().getOrNull(index)?.dismountInfo ?: return deltaMovement

        val force = dismountInfo.ejectForce
        val stringOrVec3 = dismountInfo.ejectDirection

        if (stringOrVec3 == null) {
            return deltaMovement.add(getUpVec(1f).scale(force))
        } else if (stringOrVec3.isString) {
            return deltaMovement.add(
                getVectorFromString(
                    stringOrVec3.string!!,
                    1f,
                    getSeatIndex(entity)
                ).scale(force)
            )
        } else {
            val vec3 = stringOrVec3.vec3!!
            val worldPosition = transformPosition(
                getTransformFromString(dismountInfo.transform),
                vec3.x + stringOrVec3.vec3.x,
                vec3.y + stringOrVec3.vec3.y,
                vec3.z + stringOrVec3.vec3.z
            )

            val worldPositionO = transformPosition(
                getTransformFromString(dismountInfo.transform),
                vec3.x,
                vec3.y,
                vec3.z
            )

            val startPos = Vec3(worldPositionO.x, worldPositionO.y, worldPositionO.z)
            val endPos = Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
            return deltaMovement.add(startPos.vectorTo(endPos).normalize().scale(force))
        }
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

    open val mouseSensitivity: Double
        get() {
            val data = computed()
            if (data.engineType == EngineType.TOM6) {
                return if (ModKeyMappings.FREE_CAMERA.isDown) 0.3 else 0.0
            }
            return data.mouseSensitivity
        }

    open val passengerRenderScale: Float
        get() = computed().passengerRenderScale

    open val mass: Float
        get() = computed().mass

    override fun setDeltaMovement(pDeltaMovement: Vec3) {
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
            return if (ModKeyMappings.FREE_CAMERA.isDown) 0.0 else 0.6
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

    open fun useAircraftCamera(seatIndex: Int): Boolean {
        val data = computed()
        if (data.engineType == EngineType.TOM6) {
            return ModKeyMappings.FREE_CAMERA.isDown && !ClientEventHandler.zoom
        }
        val seat = data.seats().getOrNull(seatIndex)
        if (seat != null) {
            val data = seat.cameraPos
            return data?.useAircraftCamera ?: false
        } else {
            return false
        }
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

    /**
     * 是否使用载具固定视角
     */
    @OnlyIn(Dist.CLIENT)
    open fun useFixedCameraPos(entity: Entity?): Boolean {
        return VehicleClientUtils.useFixedCameraPos(this, entity)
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

    open fun terrainCompact(positions: MutableList<Vec3>) {
        VehicleMotionUtils.terrainCompact(this, positions)
    }

    open fun getWheelsTransform(partialTicks: Float): Matrix4d {
        return VehicleMotionUtils.getWheelsTransform(this, partialTicks)
    }

    open fun moveOnDragonTeeth() {
        VehicleMotionUtils.handleVehicleMoveOnDragonTeeth(this)
    }

    open fun collideBlocks() {
        if (tickCount % 4 != 0) return
        if (computed().engineType == EngineType.FIXED) return
        if (deltaMovement.lengthSqr() < 0.01) return
        VehicleMotionUtils.collideBlocks(this)
    }

    open val lastAttacker: Entity?
        get() = EntityFindUtil.findEntity(level(), lastAttackerUUID)

    open fun vCollide(pVec: Vec3): Vec3 {
        // Invalidate block collision cache
        this.blockCollisionCacheTick = -1

        // Compute effective ground state for the step-up check below without
        // calling the expensive setOnGround(true) which triggers findSupportingBlock
        // via checkSupportingBlock.
        val effectiveOnGround = if (ignoreEntityGroundCheckStepping) {
            ignoreEntityGroundCheckStepping = false
            true
        } else {
            this.onGround()
        }

        // Use OBB collision resolution instead of vanilla AABB collision
        val vec3 = VehicleMotionUtils.resolveObbWorldCollision(this, pVec)
        val flag = pVec.x != vec3.x
        val flag1 = pVec.y != vec3.y
        val flag2 = pVec.z != vec3.z
        val flag3 = effectiveOnGround || flag1 && pVec.y < 0.0
        val stepHeight = stepHeight

        if (stepHeight > 0.0f && flag3 && (flag || flag2)) {
            // Try step-up
            var vec31 = VehicleMotionUtils.resolveObbWorldCollision(
                this, Vec3(pVec.x, stepHeight.toDouble(), pVec.z)
            )
            val vec32 = VehicleMotionUtils.resolveObbWorldCollision(
                this, Vec3(0.0, stepHeight.toDouble(), 0.0)
            )
            if (vec32.y < stepHeight.toDouble()) {
                // Ceiling obstruction — try moving up by vec32, then horizontally
                val collisionObb = this.getCollisionOBB()
                val horizPart: Vec3
                if (collisionObb != null) {
                    val stepUpObbs = listOf(collisionObb.move(Vec3(vec32.x, vec32.y, vec32.z)))
                    horizPart = VehicleMotionUtils.resolveObbWorldCollision(this, Vec3(pVec.x, 0.0, pVec.z), stepUpObbs)
                } else {
                    val movedBox = this.boundingBox.move(vec32)
                    val list = level().getEntityCollisions(this, movedBox.expandTowards(pVec.x, 0.0, pVec.z))
                    horizPart = collideBoundingBox(this, Vec3(pVec.x, 0.0, pVec.z), movedBox, level(), list)
                }
                val vec33 = horizPart.add(vec32)
                if (vec33.horizontalDistanceSqr() > vec31.horizontalDistanceSqr()) {
                    vec31 = vec33
                }
            }

            if (vec31.horizontalDistanceSqr() > vec3.horizontalDistanceSqr()) {
                // Step-up succeeded — handle vertical step-down
                val collisionObb = this.getCollisionOBB()
                var stepDown: Vec3
                if (collisionObb != null) {
                    val stepUpObbs = listOf(collisionObb.move(Vec3(vec31.x, vec31.y, vec31.z)))
                    stepDown = VehicleMotionUtils.resolveObbWorldCollision(
                        this, Vec3(0.0, -vec31.y + pVec.y, 0.0), stepUpObbs
                    )

                    // Support-aware: prevent OBB step-down from clipping into small potholes.
                    // When most of the OBB bottom has block support, limit the sink amount.
                    val steppedObb = stepUpObbs[0].move(stepDown)
                    val (supportRatio, correction) = VehicleMotionUtils.checkBottomSupportRatio(this, steppedObb)
                    if (supportRatio >= 0.75 && correction > 0) {
                        // Most of the bottom has support but the OBB partially sank — correct upward
                        stepDown = Vec3(stepDown.x, stepDown.y + correction, stepDown.z)
                    }
                } else {
                    // No OBB: simulate step-up position using offset AABB
                    val movedBox = this.boundingBox.move(vec31)
                    val list = level().getEntityCollisions(this, movedBox.expandTowards(0.0, -vec31.y + pVec.y, 0.0))
                    stepDown = collideBoundingBox(this, Vec3(0.0, -vec31.y + pVec.y, 0.0), movedBox, level(), list)
                }
                return if (!ValkyrienSkiesCompat.hasMod()) vec31.add(stepDown)
                else ValkyrienSkiesCompat.adjustMovementForShipCollisions(
                    this, vec31.add(stepDown), this.boundingBox, this.level()
                )
            }
        }

        return if (!ValkyrienSkiesCompat.hasMod()) vec3
        else ValkyrienSkiesCompat.adjustMovementForShipCollisions(
            this, vec3, this.boundingBox, this.level()
        )
    }

    open fun vMove(pType: MoverType, pPos: Vec3) {
        var pPos = pPos

        level().profiler.push("move")

        pPos = this.maybeBackOffFromEdge(pPos, pType)
        val vec3 = this.vCollide(pPos)
        val d0 = vec3.lengthSqr()
        if (d0 > 1.0E-7) {
            this.setPos(this.x + vec3.x, this.y + vec3.y, this.z + vec3.z)
        }

        level().profiler.pop()
        level().profiler.push("rest")
        val flag4 = !Mth.equal(pPos.x, vec3.x)
        val flag = !Mth.equal(pPos.z, vec3.z)
        this.horizontalCollision = flag4 || flag
        this.verticalCollision = pPos.y != vec3.y
        this.verticalCollisionBelow = this.verticalCollision && pPos.y < 0.0
        if (this.horizontalCollision) {
            this.minorHorizontalCollision = this.isHorizontalCollisionMinor(vec3)
        } else {
            this.minorHorizontalCollision = false
        }

        this.setOnGroundWithKnownMovement(this.verticalCollisionBelow, vec3)
        // Use the tick-cached variant — avoids re-iterating block collision shapes
        // on every vMove() call for vehicles with large OBBs (e.g. KirovEntity).
        if (!this.onGround() && this.checkObbOnGroundCached()) {
            this.setOnGround(true)
        }
        val blockpos = this.getOnPos(0.2f)
        val blockstate = level().getBlockState(blockpos)
        if (this.isRemoved) {
            level().profiler.pop()
        } else {
            if (this.horizontalCollision) {
                val vec31 = this.deltaMovement
                if (this.minorHorizontalCollision) {
                    // Minor collision: slow down instead of full stop
                    this.setDeltaMovement(
                        if (flag4) vec31.x * 0.3 else vec31.x,
                        vec31.y,
                        if (flag) vec31.z * 0.3 else vec31.z
                    )
                } else {
                    this.setDeltaMovement(if (flag4) 0.0 else vec31.x, vec31.y, if (flag) 0.0 else vec31.z)
                }
            }

            val block = blockstate.block
            if (pPos.y != vec3.y) {
                block.updateEntityAfterFallOn(this.level(), this)
            }

            if (this.onGround()) {
                block.stepOn(this.level(), blockpos, blockstate, this)
            }

            level().profiler.pop()
        }
    }

    override fun move(movementType: MoverType, movement: Vec3) {
        val impactOrigin = if (!level().isClientSide && movementType == MoverType.SELF &&
            !entityData.get(MOUNT_STATE).isEmpty) position() else null
        if (!this.level().isClientSide()) {
            ignoreEntityGroundCheckStepping = true
        }

        if (getCollisionOBBInfo() != null) {
            vMove(movementType, movement)
        } else {
            super.move(movementType, movement)
        }

        if (impactOrigin != null) {
            mounts.onImpact(impactOrigin, movement)
            if (isRemoved) return
        }
        if (lastTickSpeed < 0.2 || collisionCoolDown > 0) return
        val driver = this.lastDriver

        if (verticalCollision) {
            if (this.vehicleType == VehicleType.AIRPLANE
                && ((synchedGearRot > 0.15 && computed().engineType != EngineType.TOM6) ||
                        Mth.abs(this.roll) > 20 || Mth.abs(xRot) > 30)
            ) {
                this.hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        this.level().registryAccess(),
                        this,
                        driver ?: this
                    ),
                    if (isWreck) 0f else ((8 + Mth.abs(this.roll * 0.2f)) * (lastTickSpeed - 0.4) * (lastTickSpeed - 0.4)).toFloat()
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
                    if (isWreck) 0f else (24 * ((Mth.abs(lastTickVerticalSpeed.toFloat()) - 0.4) * (lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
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
                ), (18 * ((lastTickSpeed - 0.2) * (lastTickSpeed - 0.2))).toFloat()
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

    /**
     * Overrides the vanilla method to skip the expensive [findSupportingBlock] scan
     * for OBB-equipped vehicles.
     *
     * @param onGround whether the entity should be considered on the ground
     * @param movement the movement vector that led to this ground state
     */
    override fun setOnGroundWithKnownMovement(onGround: Boolean, movement: Vec3) {
        if (getCollisionOBBInfo() != null) {
            // Direct field write via Mixin @Accessor — bypasses Entity.setOnGround()
            // which would call the private checkSupportingBlock() and trigger a full
            // block-collision iteration.
            (this as EntityOnGroundAccessor).`sbw$setOnGroundRaw`(onGround)
        } else {
            super.setOnGroundWithKnownMovement(onGround, movement)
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

    open fun getEngineSound(): SoundEvent? = this.computed().engineSound

    open fun getAcceleration() = absoluteSpeed - absoluteSpeedO

    open fun getTrackAnimationLength() = 100

    open fun hasDecoy() = computed().hasDecoy

    open fun hasSmokeDecoy() = computed().smokeDecoy

    open fun engineRunning(): Boolean = when {
        computed().engineType == EngineType.TOM6 -> firstPassenger != null && deltaMovement.lengthSqr() > 0
        vehicleType == VehicleType.AIRSHIP -> health > 0
        else -> Math.abs(power) > 0
    }

    /**
     * 撬棍shift+右键收回载具时返还的物品
     */
    open fun getRetrieveItems(): List<ItemStack> = listOf(ContainerBlockItem.createInstance(this))

    open val hudColor: Int
        get() = computed().hudColor.get()

    open val laserColor: Int
        get() = computed().laserColor.get()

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

    open var turretDamaged by TURRET_DAMAGED
    open var turretHealth by TURRET_HEALTH

    /** 额外炮塔同步状态：{id: {Yaw,Pitch,SyncedYaw,SyncedPitch}}；main 仍走旧字段 */
    open var turretStates by TURRET_STATES

    open var weaponStationStates by WEAPON_STATION_STATES

    open var selectedWeapon by SELECTED_WEAPON
    open var chargeProgress by CHARGE_PROGRESS

    open var laserScale by LASER_SCALE
    open var laserScaleO by LASER_SCALE_O
    open var laserLength by LASER_LENGTH

    open var serverYaw by SERVER_YAW
    open var serverPitch by SERVER_PITCH
    open var cannonRecoilTime by CANNON_RECOIL_TIME
    open var cannonRecoilForce by CANNON_RECOIL_FORCE

    open var override by OVERRIDE
    open var skinId by SKIN_ID
    open var lastAttackerUUID by LAST_ATTACKER_UUID
    open var lastDriverUUID by LAST_DRIVER_UUID
    open var dogTagIcon by DOG_TAG_ICON
    open var aiTurretTargetUUID by AI_TURRET_TARGET_UUID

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

    open var yawWhileShoot by YAW_WHILE_SHOOT
    open var hornVolume by HORN_VOLUME

    open var isWreck by IS_WRECK
    open var sympatheticDetonated by SYMPATHETIC_DETONATED
    open var turretBurned by TURRET_BURNED
    open var turretBurnTimer by TURRET_BURN_TIMER
    open var hoverMode by HOVER_MODE

    open val hornSound: SoundEvent
        get() = this.computed().hornSound

    // TODO 以更好的方式播放车载音乐，现在是读取副手的唱片

    //    @NotNull
    //    public SoundEvent getInCarMusicSound() {
    //        var passenger = this.getFirstPassenger();
    //        if (passenger instanceof Player player) {
    //            var stack = player.getOffhandItem();
    //
    //            var playableData = stack.get(DataComponents.JUKEBOX_PLAYABLE);
    //            if (playableData == null) return SoundEvents.EMPTY;
    //
    //            return playableData.song().unwrap(this.level().registryAccess())
    //                    .map(h -> h.value().soundEvent().value())
    //                    .orElse(SoundEvents.EMPTY);
    //        }
    //        return SoundEvents.EMPTY;
    //    }
    open fun horn() {
        hornVolume += 0.7f
    }

    open fun hornWorking() = Math.abs(this.hornVolume) > 0.05

    open fun stuka() = xRot > 5 && xRot < 175 && deltaMovement.y < -0.4 && !onGround()
    open fun heliCrash() = vehicleType == VehicleType.HELICOPTER && health < getMaxHealth() * 0.1f && !onGround()
    open fun vehicleSkip() =
        engineInfo is Wheel && engineInfo !is WheelChair && (if (engineInfo is Track) drift() else upInputDown) && onGround() && deltaMovement.horizontalDistanceSqr() > (if (engineInfo is Track) 0.0004 else 0.01)

    open fun drift() = upInputDown && (rightInputDown || leftInputDown)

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
            this.obbCache = this.obb.asSequence().map { it.getOBB() }.toMutableList()
        }
        return this.obbCache!!
    }

    /**
     * 获取当前tick缓存的组合AABB（所有OBB的最小外接AABB）
     * 如果缓存未命中则实时计算
     */
    open fun getCombinedAABB(): AABB {
        if (this.enableAABB() || this.getCollisionOBBInfo() == null) {
            return this.boundingBox
        }
        if (combinedAabbCache != null && combinedAabbCacheTick == this.tickCount) {
            return combinedAabbCache!!
        }
        combinedAabbCache = VehicleMotionUtils.calculateCombinedAABBOptimized(this)
        combinedAabbCacheTick = this.tickCount
        return combinedAabbCache!!
    }

    /**
     * 使AABB缓存失效，下次调用[getCombinedAABB]时将重新计算
     */
    open fun invalidateAABBCache() {
        combinedAabbCache = null
        combinedAabbCacheTick = -1
    }

    /**
     * 根据当前OBB状态更新entity的boundingBox
     * 应在 [updateOBB] 之后调用，使entity的碰撞箱与OBB保持一致
     */
    open fun refreshBoundingBoxFromOBBs() {
        if (enableAABB()) return
        invalidateAABBCache()
        val aabb = getCombinedAABB()
        if (!aabb.hasNaN() && aabb.size > 0.0) {
            this.boundingBox = aabb
        }
    }

    /**
     * 获取用于碰撞和旋转物理的单个COLLISION类型OBB
     */
    open fun getCollisionOBB(): OBB? {
        return getOBBs().firstOrNull { it.part == COLLISION }
    }

    /**
     * 获取COLLISION类型OBB的定义信息（局部中心位置与半长）
     *
     * 与[getCollisionOBB]不同，这里返回的是数据定义而非世界空间实例，
     * 因此其局部位置/半长不受车身pitch/roll影响，可用于构建稳定的地形采样footprint
     */
    open fun getCollisionOBBInfo(): OBBInfo? {
        return obb.firstOrNull { it.part == COLLISION }
    }

    open fun getEnergyDataAccessor() = ENERGY

    open fun generateWreckageLoot() {
        VehicleLootUtils.generateWreckageLoot(this)
    }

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
         * How many ticks the [cachedObbOnGround] result is considered valid.
         *
         * Ground contact changes at most once every physics step; a 2-tick window
         * eliminates ~50% of the expensive [VehicleMotionUtils.checkObbOnGround] calls
         * (which iterate block collision shapes over a full OBB search box) while
         * remaining responsive to sudden terrain transitions.
         */
        private const val OBB_GROUND_CACHE_TICKS = 2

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
        val AI_TURRET_TARGET_UUID: EntityDataAccessor<String> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.STRING)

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
        @ExcludeBvrSync("TurretHealth")
        val TURRET_HEALTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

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
        @ExcludeBvrSync("TurretDamaged")
        val TURRET_DAMAGED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        val TURRET_STATES: EntityDataAccessor<CompoundTag> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.COMPOUND_TAG)

        val WEAPON_STATION_STATES: EntityDataAccessor<CompoundTag> =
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
        var playTrackSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playEngineSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playSwimSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playHornSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playStukaSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playHeliCrashSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playVehicleSkipSound: Consumer<VehicleEntity?> = Consumer { }

        @JvmField
        var playFireSound: BiConsumer<VehicleEntity, String>? = BiConsumer { _, _ -> }

        @JvmField
        var ignoreEntityGroundCheckStepping = false

        @JvmField
        val SERVER_YAW: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val SERVER_PITCH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val CANNON_RECOIL_TIME: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

        @JvmField
        val CANNON_RECOIL_FORCE: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val POWER: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val YAW_WHILE_SHOOT: EntityDataAccessor<Float> =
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
        val LASER_LENGTH: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val LASER_SCALE: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

        @JvmField
        val LASER_SCALE_O: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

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
        @ExcludeBvrSync("TurretBurned")
        val TURRET_BURNED: EntityDataAccessor<Boolean> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.BOOLEAN)

        @JvmField
        @ExcludeBvrSync("TurretBurnTimer")
        val TURRET_BURN_TIMER: EntityDataAccessor<Int> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.INT)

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

        /** LIFT_OFFSET */
        @JvmField
        val LIFT_OFFSET: EntityDataAccessor<Float> =
            SynchedEntityData.defineId(VehicleEntity::class.java, EntityDataSerializers.FLOAT)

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
