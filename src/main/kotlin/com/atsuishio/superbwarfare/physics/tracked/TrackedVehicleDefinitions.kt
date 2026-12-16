package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.minecraftforge.fml.ModList
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * 加载并缓存履带载具的编译规格。
 *
 * 履带配置统一存放在 `data/<namespace>/sbw/vehicles/<id>.json` 的 `Physics.Tracked` 节点中，
 * 支持任意附属模组命名空间、跨 Mod 资源包与数据包覆盖。
 */
object TrackedVehicleDefinitions {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val resourceLoader: (String) -> String? = ::resolveResource
    private class Compiled(val definition: TrackedVehicleDefinition?, val result: Result)
    private val cache = ConcurrentHashMap<String, Compiled>()

    /** 编译结果：成功返回 [TrackedVehicleSpec]，失败记录原因。 */
    sealed interface Result {
        data class Loaded(val spec: TrackedVehicleSpec) : Result
        data class Failed(val reason: String) : Result
    }

    /** 统一载具数据文件路径，按实际命名空间解析，如 `data/<namespace>/sbw/vehicles/<path>.json`。 */
    fun definitionPath(vehicleId: String): String {
        val namespace = vehicleId.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
        val path = vehicleId.substringAfter(':')
        return "data/$namespace/sbw/vehicles/$path.json"
    }

    /** 根据定义中声明的 Bedrock 模型 ID 解析资源路径，如 `assets/<namespace>/<path>`。 */
    fun modelPath(definition: TrackedVehicleDefinition): String {
        val id = definition.model
        val namespace = id.substringBefore(':', Mod.MODID).ifBlank { Mod.MODID }
        val path = id.substringAfter(':')
        return "assets/$namespace/$path"
    }

    /**
     * 从载具 JSON 文本中提取 [TrackedVehicleDefinition]。
     * 优先读取 `Physics.Tracked` 子节点；若传入的本身就是独立履带定义 JSON（含 `Model` 字段），亦兼容解析。
     */
    fun decodeDefinition(jsonText: String): TrackedVehicleDefinition? {
        val root = json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        val trackedNode = (root["Physics"] as? JsonObject)?.get("Tracked")
        if (trackedNode != null) {
            return json.decodeFromJsonElement(TrackedVehicleDefinition.serializer(), trackedNode)
        }
        if ("Model" in root) {
            return json.decodeFromJsonElement(TrackedVehicleDefinition.serializer(), root)
        }
        return null
    }

    /** 仅加载未编译的 [TrackedVehicleDefinition]（供客户端模型重载等阶段使用）。 */
    fun loadDefinition(
        vehicleId: String,
        loader: (String) -> String? = resourceLoader,
    ): TrackedVehicleDefinition? {
        if (loader === resourceLoader) {
            VehiclePhysicsRegistry.vehicleData(vehicleId)?.let { return it.physics.tracked }
        }
        val text = loader(definitionPath(vehicleId)) ?: return null
        return runCatching { decodeDefinition(text) }.getOrNull()
    }

    /** Custom loaders can change independently of the game's resource reload cycle. */
    fun load(
        vehicleId: String,
        loader: (String) -> String? = resourceLoader,
    ): Result {
        if (loader !== resourceLoader) return loadResource(vehicleId, loader)
        VehiclePhysicsRegistry.vehicleData(vehicleId)?.let { data ->
            val embedded = data.physics.tracked
                ?: return Result.Failed("missing Physics.Tracked in ${definitionPath(vehicleId)}")
            return load(vehicleId, embedded)
        }
        return cached(vehicleId, null) { loadResource(vehicleId, loader) }
    }

    private fun loadResource(id: String, loader: (String) -> String?): Result {
        val definitionText = loader(definitionPath(id))
            ?: return Result.Failed("missing vehicle definition ${definitionPath(id)}")
        val definition = try {
            decodeDefinition(definitionText)
                ?: return Result.Failed("missing Physics.Tracked in ${definitionPath(id)}")
        } catch (failure: Exception) {
            return Result.Failed("cannot parse ${definitionPath(id)}: ${failure.message}")
        }
        return compile(id, definition, loader)
    }

    /** 使用已反序列化的 [TrackedVehicleDefinition]（来自 `DefaultVehicleData.physics.tracked`，天然支持数据包覆写）加载并缓存编译结果。 */
    fun load(
        vehicleId: String,
        definition: TrackedVehicleDefinition,
        loader: (String) -> String? = resourceLoader,
    ): Result {
        if (loader !== resourceLoader) return compile(vehicleId, definition, loader)
        return cached(vehicleId, definition) { compile(vehicleId, definition, loader) }
    }

    // Datapack defaults are shared read-only. Compare identity to avoid hashing the full model
    // every frame. Keep only the most recent definition for each vehicle ID.
    private inline fun cached(
        id: String,
        definition: TrackedVehicleDefinition?,
        crossinline build: () -> Result,
    ): Result {
        val current = cache[id]
        if (current != null && current.definition === definition) return current.result
        return cache.compute(id) { _, previous ->
            if (previous != null && previous.definition === definition) previous else Compiled(definition, build())
        }!!.result
    }

    private fun compile(
        id: String,
        definition: TrackedVehicleDefinition,
        loader: (String) -> String?,
    ): Result {
        val modelText = loader(modelPath(definition))
            ?: return Result.Failed("missing tracked model ${modelPath(definition)}")
        val compilation = TrackedVehicleCompiler.compile(id, definition, modelText)
        val spec = compilation.spec
            ?: return Result.Failed(
                compilation.findings
                    .filter { it.severity == AuditSeverity.ERROR }
                    .joinToString("; ") { "${it.code}: ${it.message}" }
                    .ifEmpty { "tracked definition produced no spec" },
            )
        return Result.Loaded(spec)
    }

    /** 清空缓存（用于数据包重载与测试）。 */
    fun invalidate(vehicleId: String? = null) {
        if (vehicleId == null) cache.clear() else cache.remove(vehicleId)
    }

    /**
     * 多源资源读取：优先从当前类加载器读取；若运行在 Forge 多 Mod 环境中，
     * 同时扫描所有已加载 Mod 的归档文件，确保任意附属模组命名空间的 JSON 与 `.geo.json` 均可被读取。
     */
    fun resolveResource(path: String): String? {
        val normalized = path.trimStart('/')
        TrackedVehicleDefinitions::class.java.classLoader.getResourceAsStream(normalized)?.use {
            return it.readBytes().toString(StandardCharsets.UTF_8)
        }
        val modList = runCatching { ModList.get() }.getOrNull() ?: return null
        val segments = normalized.split('/').filter { it.isNotEmpty() }.toTypedArray()
        if (segments.isEmpty()) return null
        for (info in modList.modFiles.asReversed()) {
            val resource = runCatching { info.file.findResource(*segments) }.getOrNull() ?: continue
            if (Files.isRegularFile(resource)) {
                return runCatching { Files.readString(resource, StandardCharsets.UTF_8) }.getOrNull()
            }
        }
        return null
    }
}
