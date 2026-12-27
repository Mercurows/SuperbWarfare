package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.api.targeting.*
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.TagKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.core.registries.BuiltInRegistries

object TargetingValidation {
    private const val ENTRY_SEPARATOR = ","

    @JvmStatic
    fun validate(config: TargetingConfig): List<TargetingError> {
        val errors = mutableListOf<TargetingError>()
        validateGroups(config, errors)
        validateList(config.blacklist, "Blacklist", errors)
        validateList(config.whitelist, "Whitelist", errors)
        return errors
    }

    @JvmStatic
    fun validateGroups(config: TargetingConfig, errors: MutableList<TargetingError>) {
        if (config.groups.size > TargetingLimits.MAX_GROUPS) {
            errors.add(TargetingError("Groups", TargetingErrorKeys.TOO_MANY_GROUPS))
        }
        if (config.totalRuleCount() > TargetingLimits.MAX_RULES_TOTAL) {
            errors.add(TargetingError("Groups", TargetingErrorKeys.TOO_MANY_RULES))
        }
        config.groups.forEachIndexed { groupIndex, group ->
            val groupPath = "Groups[$groupIndex]"
            if (group.isEmpty()) {
                errors.add(TargetingError(groupPath, TargetingErrorKeys.EMPTY_GROUP))
            }
            if (group.size > TargetingLimits.MAX_RULES_PER_GROUP) {
                errors.add(TargetingError(groupPath, TargetingErrorKeys.TOO_MANY_RULES))
            }
            group.forEachIndexed { ruleIndex, rule ->
                validateRule(rule, "$groupPath[$ruleIndex]", errors)
            }
        }
    }

    @JvmStatic
    fun validateRule(rule: TargetingRule, path: String, errors: MutableList<TargetingError>) {
        val location = ResourceLocation.tryParse(rule.type)
        if (location == null || rule.type.toByteArray(Charsets.UTF_8).size > TargetingLimits.MAX_ID_BYTES) {
            errors.add(TargetingError("$path.Type", TargetingErrorKeys.INVALID_CONDITION_ID))
            return
        }
        val type = TurretTargetConditionRegistry.find(location)
        if (type == null) {
            errors.add(TargetingError("$path.Type", TargetingErrorKeys.UNKNOWN_CONDITION_TYPE))
            return
        }
        if (rule.params.names().size > TargetingLimits.MAX_PARAMS_PER_RULE) {
            errors.add(TargetingError("$path.Params", TargetingErrorKeys.TOO_MANY_PARAMS))
        }
        val expected = type.fields.flatMap { it.parameterNames() }.toSet()
        for (name in rule.params.names()) {
            if (name !in expected) {
                errors.add(TargetingError("$path.Params.$name", TargetingErrorKeys.EXTRA_PARAM))
            }
        }
        for (field in type.fields) {
            validateField(field, rule.params, path, errors)
        }
        validateRanges(type.fields, rule.params, path, errors)
    }

    @JvmStatic
    fun validateField(
        field: ConditionField,
        params: com.atsuishio.superbwarfare.api.targeting.TargetRuleParams,
        path: String,
        errors: MutableList<TargetingError>,
    ) {
        val names = field.parameterNames()
        if (field.kind == ConditionFieldKind.NUMBER_RANGE) {
            for (name in names) {
                val value = params.value(name)
                if (value == null) {
                    errors.add(TargetingError("$path.Params.$name", TargetingErrorKeys.MISSING_PARAM))
                    continue
                }
                validateNumber(field, value, "$path.Params.$name", errors)
            }
            return
        }
        val value = params.value(field.name)
        if (value == null) {
            errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.MISSING_PARAM))
            return
        }
        when (field.kind) {
            ConditionFieldKind.BOOLEAN -> if (value !is RuleParamValue.Flag) {
                errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_PARAM_TYPE))
            }

            ConditionFieldKind.INTEGER -> if (value !is RuleParamValue.Integer) {
                errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_PARAM_TYPE))
            } else {
                validateNumber(field, value, "$path.Params.${field.name}", errors)
            }

            ConditionFieldKind.NUMBER -> {
                if (value !is RuleParamValue.Decimal && value !is RuleParamValue.Integer) {
                    errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_PARAM_TYPE))
                } else {
                    validateNumber(field, value, "$path.Params.${field.name}", errors)
                }
            }

            ConditionFieldKind.ENUM -> {
                val text = (value as? RuleParamValue.Text)?.value
                if (text == null || text !in field.options) {
                    errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_PARAM_TYPE))
                }
            }

            ConditionFieldKind.ENTITY_TYPE_ID -> {
                val text = (value as? RuleParamValue.Text)?.value
                if (text == null || !isValidId(text)) {
                    errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_LIST_ENTRY))
                }
            }

            ConditionFieldKind.ENTITY_TYPE_TAG -> {
                val text = (value as? RuleParamValue.Text)?.value
                if (text == null || !isValidId(text.removePrefix("#"))) {
                    errors.add(TargetingError("$path.Params.${field.name}", TargetingErrorKeys.INVALID_LIST_ENTRY))
                }
            }

            else -> Unit
        }
    }

    private fun validateNumber(
        field: ConditionField,
        value: RuleParamValue,
        path: String,
        errors: MutableList<TargetingError>,
    ) {
        val number = when (value) {
            is RuleParamValue.Decimal -> value.value
            is RuleParamValue.Integer -> value.value.toDouble()
            else -> Double.NaN
        }
        if (!number.isFinite()) {
            errors.add(TargetingError(path, TargetingErrorKeys.INVALID_PARAM_TYPE))
            return
        }
        if (number < field.minValue || number > field.maxValue) {
            errors.add(TargetingError(path, TargetingErrorKeys.PARAM_OUT_OF_RANGE))
        }
    }

    private fun validateRanges(
        fields: List<ConditionField>,
        params: com.atsuishio.superbwarfare.api.targeting.TargetRuleParams,
        path: String,
        errors: MutableList<TargetingError>,
    ) {
        for (field in fields) {
            if (field.kind != ConditionFieldKind.NUMBER_RANGE) continue
            val min = params.number(TargetParamNames.MIN) ?: continue
            val max = params.number(TargetParamNames.MAX) ?: continue
            if (min > max) {
                errors.add(TargetingError("$path.Params", TargetingErrorKeys.REVERSED_RANGE))
            }
        }
    }

    @JvmStatic
    fun validateList(entries: List<String>, path: String, errors: MutableList<TargetingError>) {
        if (entries.size > TargetingLimits.MAX_LIST_ENTRIES) {
            errors.add(TargetingError(path, TargetingErrorKeys.TOO_MANY_LIST_ENTRIES))
        }
        entries.forEachIndexed { index, entry ->
            if (!isValidId(entry.removePrefix("#"))) {
                errors.add(TargetingError("$path[$index]", TargetingErrorKeys.INVALID_LIST_ENTRY))
            }
        }
    }

    @JvmStatic
    fun isValidId(text: String): Boolean {
        if (text.isBlank()) return false
        if (text.toByteArray(Charsets.UTF_8).size > TargetingLimits.MAX_ID_BYTES) return false
        if (text.indexOf(':') <= 0) return false
        return ResourceLocation.tryParse(text) != null
    }

    @JvmStatic
    fun splitListEntries(text: String): List<String> = text
        .split('\n', '\r', ENTRY_SEPARATOR.single())
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    @JvmStatic
    fun normalizeListEntry(text: String): String = when {
        text.startsWith("#") -> "#" + text.removePrefix("#").trim()
        else -> text.trim()
    }
}

class CompiledTargetingRule(
    val id: ResourceLocation,
    val negated: Boolean,
    private val predicate: TurretTargetPredicate,
) {
    fun matches(context: TargetConditionContext): TargetMatch {
        val result = try {
            this.predicate.test(context)
        } catch (_: Throwable) {
            TargetMatch.UNAVAILABLE
        }
        return if (this.negated) result.negate() else result
    }
}

class CompiledTargeting private constructor(
    private val config: TargetingConfig,
    val priority: TargetingPriority,
    private val whitelistEnabled: Boolean,
    private val whitelistTypes: Set<ResourceLocation>,
    private val whitelistTags: List<TagKey<EntityType<*>>>,
    private val blacklistTypes: Set<ResourceLocation>,
    private val blacklistTags: List<TagKey<EntityType<*>>>,
    private val groups: List<List<CompiledTargetingRule>>,
) {
    fun snapshot(): TargetingConfig = this.config.deepCopy()

    fun matchesLists(entity: Entity): Boolean {
        if (matches(blacklistTypes, blacklistTags, entity)) return false
        if (!this.whitelistEnabled) return true
        return matches(whitelistTypes, whitelistTags, entity)
    }

    fun matchesRules(context: TargetConditionContext): Boolean {
        if (this.groups.isEmpty()) return true
        for (group in this.groups) {
            var passed = true
            for (rule in group) {
                if (rule.matches(context) != TargetMatch.MATCH) {
                    passed = false
                    break
                }
            }
            if (passed) return true
        }
        return false
    }

    fun accepts(context: TargetConditionContext): Boolean = matchesRules(context)

    private fun matches(
        types: Set<ResourceLocation>,
        tags: List<TagKey<EntityType<*>>>,
        entity: Entity,
    ): Boolean {
        if (types.isNotEmpty()) {
            val key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)
            if (key != null && key in types) return true
        }
        for (tag in tags) {
            if (entity.type.`is`(tag)) return true
        }
        return false
    }

    companion object {
        @JvmStatic
        fun build(
            config: TargetingConfig,
            groups: List<List<CompiledTargetingRule>>,
            whitelistTypes: Set<ResourceLocation>,
            whitelistTags: List<TagKey<EntityType<*>>>,
            blacklistTypes: Set<ResourceLocation>,
            blacklistTags: List<TagKey<EntityType<*>>>,
        ): CompiledTargeting = CompiledTargeting(
            config.deepCopy(),
            config.priority,
            config.whitelistEnabled,
            whitelistTypes,
            whitelistTags,
            blacklistTypes,
            blacklistTags,
            groups,
        )

        @JvmStatic
        fun parseEntries(entries: List<String>): Pair<Set<ResourceLocation>, List<TagKey<EntityType<*>>>> {
            val types = LinkedHashSet<ResourceLocation>()
            val tags = mutableListOf<TagKey<EntityType<*>>>()
            for (entry in entries) {
                val trimmed = entry.trim()
                if (trimmed.isEmpty()) continue
                if (trimmed.startsWith("#")) {
                    val location = ResourceLocation.tryParse(trimmed.removePrefix("#").trim()) ?: continue
                    val key = TagKey.create(Registries.ENTITY_TYPE, location)
                    if (key !in tags) tags.add(key)
                } else {
                    val location = ResourceLocation.tryParse(trimmed) ?: continue
                    types.add(location)
                }
            }
            return types to tags
        }
    }
}

class TargetingCompileException(val errors: List<TargetingError>) :
    IllegalArgumentException(errors.joinToString(", "))

object TargetingCompiler {
    @JvmStatic
    fun compile(config: TargetingConfig): CompiledTargeting {
        val errors = TargetingValidation.validate(config)
        if (errors.isNotEmpty()) throw TargetingCompileException(errors)
        val groups = config.groups.map { group ->
            group.map { rule ->
                val type = TurretTargetConditionRegistry.find(rule.type)
                    ?: throw TargetingCompileException(
                        listOf(TargetingError("Groups", TargetingErrorKeys.UNKNOWN_CONDITION_TYPE))
                    )
                val predicate = try {
                    type.compile(rule.params)
                } catch (throwable: Throwable) {
                    throw TargetingCompileException(
                        listOf(TargetingError(rule.type, TargetingErrorKeys.INVALID_STRUCTURE))
                    )
                }
                CompiledTargetingRule(ResourceLocation.parse(rule.type), rule.negated, predicate)
            }
        }
        val (whitelistTypes, whitelistTags) = CompiledTargeting.parseEntries(config.whitelist)
        val (blacklistTypes, blacklistTags) = CompiledTargeting.parseEntries(config.blacklist)
        return CompiledTargeting.build(
            config, groups, whitelistTypes, whitelistTags, blacklistTypes, blacklistTags
        )
    }

    @JvmStatic
    fun compileOrDefault(config: TargetingConfig): CompiledTargeting? = try {
        compile(config)
    } catch (_: Throwable) {
        null
    }
}
