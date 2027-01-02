package com.atsuishio.superbwarfare.data.vehicle

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.data.*
import com.atsuishio.superbwarfare.data.gun.DefaultGunData
import com.atsuishio.superbwarfare.data.vehicle.subdata.*
import com.atsuishio.superbwarfare.entity.vehicle.damage.DamageModify
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedSoundEvent
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.ModConfigSpec
import java.util.*
import kotlin.math.max

@Suppress("unused")
@Serializable
class DefaultVehicleData : IDBasedData<DefaultVehicleData> {
    @Transient
    @kotlinx.serialization.Transient
    private var id = ""

    @JvmField
    @Transient
    @kotlinx.serialization.Transient
    var isDefaultData: Boolean = true

    override fun getId(): String {
        return this.id
    }

    override fun setId(id: String) {
        this.id = id
    }

    @SerialName("MaxHealth")
    var maxHealth: Float = 50f

    @SerialName("RepairCooldown")
    var repairCooldown: Int = getConfigOrDefault(VehicleConfig.REPAIR_COOLDOWN)

    @SerialName("RepairAmount")
    var repairAmount: Float = getConfigOrDefault(VehicleConfig.REPAIR_AMOUNT).toFloat()

    /**
     * 开始自动扣血时的血量比例
     */
    @SerialName("SelfHurtPercent")
    var selfHurtPercent: Float = 0.1f

    /**
     * 自动扣血每tick扣血量
     */
    @SerialName("SelfHurtAmount")
    var selfHurtAmount: Float = 0.1f

    @SerialName("MaxEnergy")
    var maxEnergy: Int = Int.MAX_VALUE

    @SerialName("OBB")
    var obb: MutableList<OBBInfo> = mutableListOf()

    /**
     * Explicit wheel / track stations. WHEEL may derive points from legacy
     * OBBs; TRACK must enumerate every road wheel and the two guide stations.
     */
    @SerialName("Wheels")
    var wheels: MutableList<WheelInfo> = mutableListOf()

    @SerialName("Physics")
    var physics: VehiclePhysicsSettings = VehiclePhysicsSettings()

    @SerialName("FastRopeEnabled")
    var fastRopeEnabled: Boolean? = null

    @SerialName("Seats")
    private var seats: SingleOrList<SeatInfo>? = SingleOrList()

    @SerialName("MountSlots")
    var mountSlots: List<VehicleMountSlot> = emptyList()

    /** 本载具的炮塔定义；旧单炮塔数据为空时由旧字段自动合成 main */
    @SerialName("Turrets")
    var turrets: List<TurretInfo> = emptyList()

    /** 本载具的武器站定义（不含武器归属） */

    @SerialName("HandLoadedPayload")
    var handLoadedPayload: HandLoadedPayload? = null

    @SerialName("Radar")
    var radar: SingleOrList<RadarInfo>? = SingleOrList()
    fun seats(): MutableList<SeatInfo> {
        if (seats == null) return mutableListOf()
        return Collections.unmodifiableList(seats!!.list)
    }

    @JvmField
    @SerialName("TrackDistanceMultiply")
    var trackDistanceMultiply: Double = 1.0

    @SerialName("KeepChunkLoaded")
    var keepChunkLoaded: Boolean = true

    /** 关闭全局快捷放置时，装有此类载具的集装箱仍直接部署实体。 */
    @SerialName("ForceQuickPlacement")
    var forceQuickPlacement: Boolean = false

    @SerialName("MouseSensitivity")
    var mouseSensitivity: Double = 0.4

    @SerialName("PassengerRenderScale")
    var passengerRenderScale: Float = 1f

    @SerialName("AllowFreeCam")
    var allowFreeCam: Boolean = false

    @SerialName("HasDecoy")
    var hasDecoy: Boolean = false

    // 用于判断诱饵弹类型是烟雾弹还是干扰弹
    @SerialName("SmokeDecoy")
    var smokeDecoy: Boolean = true

    @JvmField
    @SerialName("ApplyDefaultDamageModifiers")
    var applyDefaultDamageModifiers: Boolean = true

    @SerialName("SendHitParticles")
    var sendHitParticles: Boolean = true

    @JvmField
    @SerialName("DamageModifiers")
    var damageModifiers: SingleOrList<StringOrObject<DamageModify>> = SingleOrList()

    /** Tonnes, derived from the same entries used by the physics assembly. */
    val mass: Float
        get() = resolvedMass ?: calculateMass()

    @Transient
    @kotlinx.serialization.Transient
    private var resolvedMass: Float? = null

    private fun calculateMass() = obb.sumOf { if (it.mass >= 0.0) it.mass else Double.NaN }.toFloat()

    @SerialName("TowPoints")
    var towPoints: List<TowPoint> = emptyList()

    @Serializable
    data class TowPoint(
        @SerialName("Id") val id: String = "",
        @SerialName("Position") val position: List<Double> = emptyList(),
        @SerialName("Radius") val radius: Double = 0.45
    )

    @SerialName("DecoyMagazineSize")
    var decoyMagazineSize: Int = 8

    @SerialName("DecoyReloadTime")
    var decoyReloadTime: Int = 500

    @SerialName("DestroyInfo")
    var destroyInfo: DestroyInfo = DestroyInfo()

    @SerialName("Automation")
    var automation: VehicleAutomationInfo? = null

    @Transient
    @kotlinx.serialization.Transient
    private val automationWarnings: MutableSet<String> = hashSetOf()

    /**
     * Valid, exclusive controller bindings in declaration order. No implicit weapon/turret selection.
     * Re-evaluated against the current data; only warnings are deduplicated, not validation results.
     */
    fun automationBindings(): List<VehicleAutomationBinding> {
        val config = automation?.takeIf { it.enabled } ?: return emptyList()
        fun warn(message: String) {
            if (automationWarnings.add(message)) {
                Mod.LOGGER.warn("Vehicle {} automation: {}", id, message)
            }
        }
        val weaponIds = weaponKeys()
        val turretIds = turrets.map { it.id }.toSet()
        val ids = hashSetOf<String>()
        val usedWeapons = hashSetOf<String>()
        val usedTurrets = hashSetOf<String>()
        val valid = mutableListOf<VehicleAutomationBinding>()
        for ((index, binding) in config.controllers.withIndex()) {
            val reason = when {
                binding.id.isBlank() -> "blank Id"
                binding.weapon.isBlank() -> "blank Weapon"
                binding.turret.isBlank() -> "blank Turret"
                binding.weapon !in weaponIds -> "unknown Weapon '${binding.weapon}'"
                binding.turret !in turretIds -> "unknown Turret '${binding.turret}'"
                weapons()[binding.weapon]?.seekInfo == null -> "Weapon '${binding.weapon}' has no SeekInfo"
                binding.id in ids -> "duplicate Id '${binding.id}'"
                binding.weapon in usedWeapons -> "duplicate Weapon '${binding.weapon}'"
                binding.turret in usedTurrets -> "duplicate Turret '${binding.turret}'"
                else -> null
            }
            if (reason != null) {
                warn("Controllers[$index] '${binding.id}' ignored: $reason")
                continue
            }
            ids.add(binding.id)
            usedWeapons.add(binding.weapon)
            usedTurrets.add(binding.turret)
            valid.add(binding)
        }
        return valid
    }

    @SerialName("VehicleContainerType")
    var vehicleContainerType: VehicleContainerType = VehicleContainerType.MEDIUM

    @SerialName("VehicleIcon")
    var vehicleIcon: SerializedResourceLocation = loc("textures/gun_icon/default_icon.png")

    @SerialName("ContainerIcon")
    var containerIcon: SerializedResourceLocation? = null

    @SerialName("HUDColor")
    var hudColor: ModColor = ModColor(0x66FF00)

    @SerialName("Type")
    var type: VehicleType = VehicleType.EMPTY

    @SerialName("EngineType")
    var engineType: EngineType = EngineType.EMPTY

    @SerialName("EngineInfo")
    var engineInfo: JsonObject = JsonObject(emptyMap())

    /** 起落架收放动画（留空则不播放）。 */
    @SerialName("GearAnimations")
    var gearAnimations: VehicleGearAnimations = VehicleGearAnimations()

    /** 常驻循环播放的动画名（留空则不播放）。 */
    @SerialName("LoopAnimation")
    var loopAnimation: String = ""

    /** 常驻循环音效，残骸不播放。 */
    @SerialName("LoopSound")
    var loopSound: SerializedSoundEvent = SoundEvents.EMPTY

    @SerialName("LoopSoundRange")
    var loopSoundRange: Float = 64f

    @SerialName("LoopSoundVolume")
    var loopSoundVolume: Float = 1f

    // 引擎音效
    @SerialName("EngineSound")
    var engineSound: SerializedSoundEvent = SoundEvents.EMPTY

    // 喇叭音效
    @SerialName("HornSound")
    var hornSound: SerializedSoundEvent = SoundEvents.EMPTY

    /** Optional loop while the vehicle dives. */
    @SerialName("DiveSound")
    var diveSound: SerializedSoundEvent = SoundEvents.EMPTY

    @SerialName("HasLowHealthWarning")
    var hasLowHealthWarning: Boolean = true

    @SerialName("Weapons")
    private var weapons: MutableMap<String, JsonObject> = mutableMapOf()

    @Transient
    @kotlinx.serialization.Transient
    private var processedWeapons: MutableMap<String, DefaultGunData>? = null

    fun weapons(): MutableMap<String, DefaultGunData> {
        if (processedWeapons != null) return processedWeapons!!

        val map = hashMapOf<String, DefaultGunData>()

        for (entry in weapons.entries) {
            // kotlinx JsonObject 不可变，不需要 deepCopy
            var value = entry.value

            val template = (value["Template"] as? JsonPrimitive)?.takeIf { it.isString }?.content

            if (template != null) {
                value = JsonObject(value - "Template")
                val templateValue = weapons[template]
                if (templateValue != null) {
                    // 模板在前、本武器声明的键在后，后者优先
                    value = JsonObject(templateValue + value)
                }
            }

            map[entry.key] =
                DataLoader.JSON.decodeFromJsonElement(
                    DefaultGunData.serializer(),
                    value
                )
        }

        processedWeapons = Collections.unmodifiableMap(map)
        return processedWeapons!!
    }

    /**
     * Weapon keys declared by this vehicle, without parsing any per-weapon [DefaultGunData].
     *
     * Callers that only need the weapon key set (e.g. building the runtime gun map) should prefer this
     * over [weapons], which decodes every weapon baseline.
     */
    fun weaponKeys(): Set<String> = weapons.keys.toSet()

    /**
     * 碰撞等级，范围是0~4
     * 0 - 无法撞坏方块
     * 1 - 允许撞坏软方块
     * 2 - 允许撞坏普通方块
     * 3 - 允许撞坏硬方块
     * 4 - 允许野兽撞击模式
     */
    @SerialName("CollisionLevel")
    var collisionLevel: CollisionLevel = CollisionLevel()

    @SerialName("HudType")
    var hudType: String = "@Empty"

    /** 第一人称（含第三人称下瞄准）时使用的载具视角后处理，对应 shaders/post/<path>.json；null 表示不启用 */
    @SerialName("FirstPersonShader")
    var firstPersonShader: SerializedResourceLocation? = null

    /** 第三人称时使用的载具视角后处理，对应 shaders/post/<path>.json；null 表示不启用 */
    @SerialName("ThirdPersonShader")
    var thirdPersonShader: SerializedResourceLocation? = null


    @JvmField
    @SerialName("UsePassengerCreativeAmmoBox")
    var usePassengerCreativeAmmoBox: Boolean = true

    @SerialName("Gravity")
    var gravity: Double = 0.06

    /**
     * 需要在客户端/服务端之间同步姿态的骨骼名列表。
     *
     * 客户端会把这些骨骼在主模型**渲染姿态**中的模型空间全局变换发送到服务端；服务端把最新收到的
     * 变换覆盖到自己的骨架姿态上，使服务端 OBB/挂点等跟随客户端看到的运动（例如车轮滚动/转向）。
     * 只应填写纯视觉骨骼：炮塔/炮管、武器射击点位等 gameplay 骨骼会被自动过滤。
     */
    @SerialName("SyncedBones")
    var syncedBones: MutableList<String> = mutableListOf()

    @SerialName("Engines")
    var engines: List<AircraftEngineInfo> = emptyList()

    @SerialName("PartHealth")
    var partHealth: PartHealth = PartHealth()

    override fun limit() {
        this.maxHealth = max(this.maxHealth, 0f)
        partHealth.apply {
            fun valid(hp: Float) = if (hp.isFinite() && hp > 0f) hp else 0f
            leftWheel = valid(leftWheel)
            rightWheel = valid(rightWheel)
            mainEngine = valid(mainEngine)
            subEngine = valid(subEngine)
        }
        engines = engines.filter { it.id.isNotBlank() }.distinctBy { it.id }.map {
            it.copy(
                maxHealth = it.maxHealth.takeIf { hp -> hp.isFinite() && hp > 0f } ?: 0f,
                thrustWeight = it.thrustWeight.takeIf { w -> w.isFinite() && w >= 0 } ?: 1.0,
                lateralOffset = it.lateralOffset.takeIf { x -> x.isFinite() } ?: 0.0
            )
        }
        this.repairCooldown = max(this.repairCooldown, 0)
        this.maxEnergy = max(this.maxEnergy, 0)
        // In-place: this runs on the shared datapack default, so avoid re-allocating the list.
        resolvedMass = calculateMass()
        for (info in this.obb) {
            info.limit()
        }

        this.collisionLevel.level = this.collisionLevel.level.coerceIn(0, 4)

        for (turret in this.turrets) {
            turret.maxHealth = turret.maxHealth.takeIf { it.isFinite() && it > 0f } ?: 0f
        }

        if (this.syncedBones.isNotEmpty()) {
            // In-place sanitise: trim, drop blanks/duplicates, cap the list length.
            for (i in this.syncedBones.indices) {
                this.syncedBones[i] = this.syncedBones[i].trim()
            }
            this.syncedBones.removeAll { it.isEmpty() }
            val seen = HashSet<String>()
            this.syncedBones.removeAll { !seen.add(it) }
            while (this.syncedBones.size > 64) {
                this.syncedBones.removeAt(this.syncedBones.size - 1)
            }
        }
    }

    companion object {
        private fun <T> getConfigOrDefault(config: ModConfigSpec.ConfigValue<T>): T {
            return try {
                config.get()
            } catch (exception: Exception) {
                config.getDefault()
            }
        }
    }
}
