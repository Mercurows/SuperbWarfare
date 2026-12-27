package com.atsuishio.superbwarfare.api.physics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry.register
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry.registerAdmissionPredicate
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry.registerModelResolver
import com.atsuishio.superbwarfare.data.CustomData
import com.atsuishio.superbwarfare.data.DataLoader
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.EntityType
import net.minecraftforge.fml.ModList
import org.jetbrains.annotations.ApiStatus
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.BiFunction
import java.util.function.BiPredicate

/**
 * 公开可扩展的载具多体物理模型注册与解析中心。
 *
 * 附属模组添加任意新载具时，**无需硬编码修改主模组白名单**：
 * 1. 默认按载具 JSON 的 `EngineType`（以及 `Physics.Tracked` / `Wheels` / `Turrets`）自动推导物理模型；
 * 2. 可在 `data/<modid>/sbw/vehicles/<id>.json` 的 `Physics.Model` 字段中直接覆写模型（含 `"None"` 禁用）；
 * 3. 也可通过 [register]、[registerModelResolver]、[registerAdmissionPredicate] 或监听
 *    [com.atsuishio.superbwarfare.api.event.RegisterVehiclePhysicsEvent] 进行编程式定制。
 */
@ApiStatus.AvailableSince("0.8.10")
object VehiclePhysicsRegistry {

    private val registeredModels = ConcurrentHashMap<String, VehiclePhysicsModel>()
    private val modelResolvers = CopyOnWriteArrayList<BiFunction<String, DefaultVehicleData?, VehiclePhysicsModel?>>()
    private val admissionPredicates = CopyOnWriteArrayList<BiPredicate<VehicleEntity, DefaultVehicleData>>()

    private data class Bundled(val model: VehiclePhysicsModel, val physics: JsonObject?)

    internal fun settingsFor(id: String): VehiclePhysicsSettings =
        vehicleData(id)?.physics ?: bundledModels[id]?.physics?.let {
            DataLoader.JSON.decodeFromJsonElement(VehiclePhysicsSettings.serializer(), it)
        } ?: VehiclePhysicsSettings()

    // During initial registration there are no synced vehicle data yet. Read only the
    // model selectors, without constructing entities or initializing game registries.
    private val bundledModels by lazy {
        val directory = "data/${Mod.MODID}/sbw/vehicles"
        val root = ModList.get()?.getModFileById(Mod.MODID)?.file?.findResource(directory)
            ?: javaClass.classLoader.getResource(directory)?.takeIf { it.protocol == "file" }?.let { Path.of(it.toURI()) }
        if (root != null) return@lazy readBundledModels(root)

        // Standalone Java callers may load the packaged mod before Forge creates its ModList.
        val source = javaClass.protectionDomain.codeSource?.location
        if (source?.protocol != "file") return@lazy emptyMap()
        val archive = Path.of(source.toURI())
        if (!Files.isRegularFile(archive)) return@lazy emptyMap()
        FileSystems.newFileSystem(archive).use { readBundledModels(it.getPath(directory)) }
    }

    private fun readBundledModels(root: Path): Map<String, Bundled> {
        if (!Files.isDirectory(root)) return emptyMap()
        val models = mutableMapOf<String, Bundled>()
        Files.walk(root).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") }.forEach { file ->
                val path = root.relativize(file).joinToString("/").removeSuffix(".json")
                val json = DataLoader.JSON.parseToJsonElement(Files.readString(file)) as JsonObject
                val physics = json["Physics"] as? JsonObject
                val explicit = physics?.get("Model")?.let {
                    DataLoader.JSON.decodeFromJsonElement(VehiclePhysicsModel.serializer(), it)
                }
                val engine = json["EngineType"]?.let { DataLoader.JSON.decodeFromJsonElement(EngineType.serializer(), it) }
                val model = explicit ?: inferModel(
                    engine ?: EngineType.EMPTY,
                    physics?.get("Tracked") != null,
                    physics?.get("Air") != null,
                    (json["Wheels"] as? JsonArray)?.size ?: 0,
                    !(json["Turrets"] as? JsonArray).isNullOrEmpty(),
                )
                if (model != null) models["${Mod.MODID}:$path"] = Bundled(model, physics)
            }
        }
        return models
    }

    /** Publish a complete reload at once. The loader clears and refills its mutable map in place. */
    @Volatile
    private var loadedVehicles: Map<String, DefaultVehicleData>? = null

    internal fun updateVehicleData(vehicles: Map<String, *>?) {
        loadedVehicles = vehicles?.mapValues { (_, value) -> value as DefaultVehicleData }
    }

    internal fun vehicleIds(): Set<String> = loadedVehicles?.keys ?: CustomData.VEHICLE_DATA.keys.toSet()

    internal fun vehicleData(vehicleId: String): DefaultVehicleData? =
        (loadedVehicles ?: CustomData.VEHICLE_DATA)[vehicleId]

    /** All enabled IDs, including data-driven vehicles without an explicit registration. */
    @JvmStatic
    fun enabledIds(): Set<String> {
        val vehicles = loadedVehicles
        val ids = vehicles?.keys ?: (bundledModels.keys + CustomData.VEHICLE_DATA.keys)
        val enabled = (ids + registeredModels.keys).filterTo(linkedSetOf()) { resolveModel(it)?.isEnabled == true }
        return Collections.unmodifiableSet(enabled)
    }

    /** 按完整实体注册 ID（如 `myaddon:leopard_2a7`）注册或覆盖物理模型。 */
    @JvmStatic
    fun register(vehicleId: String, model: VehiclePhysicsModel) {
        registeredModels[vehicleId] = model
    }

    /** 按 [ResourceLocation] 注册或覆盖物理模型。 */
    @JvmStatic
    fun register(id: ResourceLocation, model: VehiclePhysicsModel) {
        register(id.toString(), model)
    }

    /** 按 [EntityType] 注册或覆盖物理模型。 */
    @JvmStatic
    fun register(type: EntityType<*>, model: VehiclePhysicsModel) {
        register(VehicleData.getRegistryId(type), model)
    }

    /** 移除显式注册的物理模型覆盖（移除后仍可按 JSON / EngineType 自动推导）。 */
    @JvmStatic
    fun unregister(vehicleId: String): VehiclePhysicsModel? = registeredModels.remove(vehicleId)

    /** 显式注册禁用某载具的多体物理。 */
    @JvmStatic
    fun disable(vehicleId: String) {
        registeredModels[vehicleId] = VehiclePhysicsModel.NONE
    }

    /** 注册自定义物理模型解析器（返回非 null 时生效，按注册顺序优先匹配）。 */
    @JvmStatic
    fun registerModelResolver(resolver: BiFunction<String, DefaultVehicleData?, VehiclePhysicsModel?>) {
        modelResolvers.add(resolver)
    }

    /** 注册自定义物理准入谓词（任一谓词返回 false 时禁止该实体进入物理世界）。 */
    @JvmStatic
    fun registerAdmissionPredicate(predicate: BiPredicate<VehicleEntity, DefaultVehicleData>) {
        admissionPredicates.add(predicate)
    }

    /** 返回当前所有已显式注册的载具 ID 与其模型快照。 */
    @JvmStatic
    fun getRegisteredModels(): Map<String, VehiclePhysicsModel> =
        Collections.unmodifiableMap(LinkedHashMap(registeredModels))

    /** 兼容检查：查询是否已显式注册且未禁用。 */
    @JvmStatic
    fun isExplicitlyRegistered(vehicleId: String): Boolean =
        registeredModels[vehicleId]?.isEnabled == true

    /**
     * 解析指定载具最终应使用的多体物理模型。
     *
     * 优先级：
     * 1. 实体子类覆写 [VehicleEntity.getPhysicsModelOverride]（若调用方传入实体）
     * 2. 数据包 JSON `Physics.Model` 显式声明
     * 3. 附属模组通过 [registerModelResolver] 注册的自定义解析器
     * 4. 通过 [register] 显式注册的表项
     * 5. 基于 [DefaultVehicleData]（`EngineType` / `Physics.Tracked` / `Wheels` / `Turrets`）的数据驱动自动推导
     */
    @JvmStatic
    @JvmOverloads
    fun resolveModel(
        vehicleId: String,
        data: DefaultVehicleData? = null,
        entity: VehicleEntity? = null,
    ): VehiclePhysicsModel? {
        entity?.getPhysicsModelOverride()?.let { return it }
        val definition = data ?: vehicleData(vehicleId)
        definition?.physics?.model?.let { return it }
        for (resolver in modelResolvers) {
            resolver.apply(vehicleId, definition)?.let { return it }
        }
        registeredModels[vehicleId]?.let { return it }
        if (definition != null) return inferModelFromData(definition)
        return if (loadedVehicles == null && vehicleId.startsWith("${Mod.MODID}:")) bundledModels[vehicleId]?.model else null
    }

    /** 仅根据载具 JSON 数据通用推导物理模型，零硬编码载具 ID。 */
    @JvmStatic
    fun inferModelFromData(data: DefaultVehicleData): VehiclePhysicsModel? = inferModel(
        data.engineType,
        data.physics.tracked != null,
        data.physics.air != null,
        data.wheels.size,
        data.turrets.isNotEmpty(),
    )

    private fun inferModel(
        engine: EngineType,
        tracked: Boolean,
        air: Boolean,
        wheelStations: Int,
        hasTurrets: Boolean,
    ): VehiclePhysicsModel? = when (engine) {
        EngineType.TRACK -> VehiclePhysicsModel.TRACK_RUN
        EngineType.WHEEL, EngineType.WHEELCHAIR -> VehiclePhysicsModel.WHEEL_JOINT
        EngineType.HELICOPTER -> VehiclePhysicsModel.HELICOPTER_MULTIBODY
        EngineType.AIRCRAFT, EngineType.TOM6 -> VehiclePhysicsModel.FIXED_WING_MULTIBODY
        EngineType.DRONE, EngineType.FPV_DRONE -> VehiclePhysicsModel.DRONE_MULTIBODY
        EngineType.AIRSHIP -> VehiclePhysicsModel.AIRSHIP_MULTIBODY
        EngineType.SHIP -> VehiclePhysicsModel.SHIP_MULTIBODY
        EngineType.FIXED -> VehiclePhysicsModel.STATIC_TURRET
        EngineType.EMPTY -> when {
            tracked -> VehiclePhysicsModel.TRACK_RUN
            air -> VehiclePhysicsModel.FIXED_WING_MULTIBODY
            wheelStations >= 4 -> VehiclePhysicsModel.WHEEL_JOINT
            hasTurrets -> VehiclePhysicsModel.STATIC_TURRET
            else -> null
        }
    }

    /** Per-instance overrides and admission predicates apply equally to simulation and presentation. */
    internal fun admittedModel(entity: VehicleEntity): VehiclePhysicsModel? =
        runtimeModel(entity, entity.computed())?.takeIf { it.isEnabled }

    internal fun runtimeModel(entity: VehicleEntity, data: DefaultVehicleData): VehiclePhysicsModel? {
        if (!allowsEntity(entity, data) || entity.physicsRegistrationCancelled) return VehiclePhysicsModel.NONE
        val model = resolveModel(VehicleData.getRegistryId(entity.type), data, entity)
        if (model == VehiclePhysicsModel.NONE) return model
        return model?.takeIf { (data.mass * 1000f).isFinite() && data.mass > 0f }
    }

    /** 检查所有注册的准入谓词是否允许该实体接入物理系统。 */
    @JvmStatic
    fun allowsEntity(entity: VehicleEntity, data: DefaultVehicleData): Boolean {
        if (!entity.allowsPhysics()) return false
        for (predicate in admissionPredicates) {
            if (!predicate.test(entity, data)) return false
        }
        return true
    }
}
