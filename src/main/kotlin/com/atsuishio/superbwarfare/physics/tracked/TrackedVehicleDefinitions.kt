package com.atsuishio.superbwarfare.physics.tracked

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 加载并缓存履带载具的编译规格。
 *
 * 履带配置统一存放在 `data/superbwarfare/sbw/vehicles/<id>.json` 的 `Physics.Tracked` 节点中，
 * 与载具其余数据保持单一事实来源；纯数据编译与缓存按载具 ID 复用。
 */
object TrackedVehicleDefinitions {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, Result>()

    /** 编译结果：成功返回 [TrackedVehicleSpec]，失败记录原因。 */
    sealed interface Result {
        data class Loaded(val spec: TrackedVehicleSpec) : Result
        data class Failed(val reason: String) : Result
    }

    /** 统一载具数据文件路径，如 `data/superbwarfare/sbw/vehicles/ztz_99a.json`。 */
    fun definitionPath(vehicleId: String): String {
        val path = vehicleId.substringAfter(':')
        return "data/superbwarfare/sbw/vehicles/$path.json"
    }

    /** 根据定义中声明的 Bedrock 模型 ID 解析类路径资源路径。 */
    fun modelPath(definition: TrackedVehicleDefinition): String {
        val id = definition.model
        val namespace = id.substringBefore(':', "superbwarfare")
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
        loader: (String) -> String? = ::classpathResource,
    ): TrackedVehicleDefinition? {
        val text = loader(definitionPath(vehicleId)) ?: return null
        return runCatching { decodeDefinition(text) }.getOrNull()
    }

    /**
     * 按载具 ID 加载并缓存编译结果。[loader] 允许外部测试注入资源而不依赖类路径。
     */
    fun load(
        vehicleId: String,
        loader: (String) -> String? = ::classpathResource,
    ): Result = cache.computeIfAbsent(vehicleId) { id ->
        val definitionText = loader(definitionPath(id))
            ?: return@computeIfAbsent Result.Failed("missing vehicle definition ${definitionPath(id)}")
        val definition = try {
            decodeDefinition(definitionText)
                ?: return@computeIfAbsent Result.Failed("missing Physics.Tracked in ${definitionPath(id)}")
        } catch (failure: Throwable) {
            return@computeIfAbsent Result.Failed("cannot parse ${definitionPath(id)}: ${failure.message}")
        }
        compile(id, definition, loader)
    }

    /** 使用已反序列化的 [TrackedVehicleDefinition]（来自 `DefaultVehicleData.physics.tracked`）加载并缓存编译结果。 */
    fun load(
        vehicleId: String,
        definition: TrackedVehicleDefinition,
        loader: (String) -> String? = ::classpathResource,
    ): Result = cache.computeIfAbsent(vehicleId) { id ->
        compile(id, definition, loader)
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

    /** 清空缓存（用于资源重载与测试）。 */
    fun invalidate(vehicleId: String? = null) {
        if (vehicleId == null) cache.clear() else cache.remove(vehicleId)
    }

    private fun classpathResource(path: String): String? {
        val stream = TrackedVehicleDefinitions::class.java.classLoader.getResourceAsStream(path)
            ?: return null
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
