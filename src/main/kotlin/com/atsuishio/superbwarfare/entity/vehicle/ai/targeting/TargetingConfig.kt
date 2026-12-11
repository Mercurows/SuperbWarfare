package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.api.targeting.TargetRuleParams
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object TargetingLimits {
    const val MAX_GROUPS: Int = 8
    const val MAX_RULES_PER_GROUP: Int = 8
    const val MAX_RULES_TOTAL: Int = 32
    const val MAX_PARAMS_PER_RULE: Int = 8
    const val MAX_LIST_ENTRIES: Int = 128
    const val MAX_ID_BYTES: Int = 128
    const val MAX_PARAM_TEXT_BYTES: Int = 256
    const val MAX_CLIENT_TO_SERVER_BYTES: Int = 16 * 1024
    const val MAX_SERVER_TO_CLIENT_BYTES: Int = 64 * 1024
}

class TargetingError(val path: String, val key: String) {
    override fun equals(other: Any?): Boolean =
        other is TargetingError && other.path == this.path && other.key == this.key

    override fun hashCode(): Int = 31 * this.path.hashCode() + this.key.hashCode()

    override fun toString(): String = "$path:$key"
}

object TargetingErrorKeys {
    const val INVALID_STRUCTURE: String = "invalid_structure"
    const val TOO_MANY_GROUPS: String = "too_many_groups"
    const val TOO_MANY_RULES: String = "too_many_rules"
    const val TOO_MANY_PARAMS: String = "too_many_params"
    const val TOO_MANY_LIST_ENTRIES: String = "too_many_list_entries"
    const val TEXT_TOO_LONG: String = "text_too_long"
    const val UNKNOWN_CONDITION_TYPE: String = "unknown_condition_type"
    const val INVALID_CONDITION_ID: String = "invalid_condition_id"
    const val EMPTY_GROUP: String = "empty_group"
    const val MISSING_PARAM: String = "missing_param"
    const val EXTRA_PARAM: String = "extra_param"
    const val INVALID_PARAM_TYPE: String = "invalid_param_type"
    const val PARAM_OUT_OF_RANGE: String = "param_out_of_range"
    const val REVERSED_RANGE: String = "reversed_range"
    const val INVALID_LIST_ENTRY: String = "invalid_list_entry"
    const val INVALID_PRIORITY: String = "invalid_priority"
    const val UNKNOWN_ENTITY_TYPE: String = "unknown_entity_type"
    const val UNKNOWN_ENTITY_TAG: String = "unknown_entity_tag"
}

@Serializable
enum class TargetingPriority {
    @SerialName("nearest")
    NEAREST,

    @SerialName("farthest")
    FARTHEST,

    @SerialName("lowest_health")
    LOWEST_HEALTH,

    @SerialName("highest_health")
    HIGHEST_HEALTH,

    @SerialName("lowest_health_percent")
    LOWEST_HEALTH_PERCENT,

    @SerialName("highest_health_percent")
    HIGHEST_HEALTH_PERCENT,

    @SerialName("legacy_threat")
    LEGACY_THREAT,
    ;

    val usesHealth: Boolean
        get() = this == LOWEST_HEALTH || this == HIGHEST_HEALTH ||
                this == LOWEST_HEALTH_PERCENT || this == HIGHEST_HEALTH_PERCENT

    val usesPercent: Boolean
        get() = this == LOWEST_HEALTH_PERCENT || this == HIGHEST_HEALTH_PERCENT

    val lowerIsBetter: Boolean
        get() = this == NEAREST || this == LOWEST_HEALTH || this == LOWEST_HEALTH_PERCENT
}

@Serializable
data class TargetingRule(
    @SerialName("Type") var type: String = "",
    @SerialName("Negated") var negated: Boolean = false,
    @SerialName("Params") var params: TargetRuleParams = TargetRuleParams.empty(),
) {
    fun copyRule(): TargetingRule = TargetingRule(this.type, this.negated, this.params)

    companion object {
        @JvmStatic
        fun of(type: String, negated: Boolean = false, params: TargetRuleParams = TargetRuleParams.empty()): TargetingRule =
            TargetingRule(type, negated, params)
    }
}

@Serializable
class TargetingConfig(
    @SerialName("Priority") var priority: TargetingPriority = TargetingPriority.LEGACY_THREAT,
    @SerialName("WhitelistEnabled") var whitelistEnabled: Boolean = false,
    @SerialName("Whitelist") var whitelist: MutableList<String> = mutableListOf(),
    @SerialName("Blacklist") var blacklist: MutableList<String> = mutableListOf(),
    @SerialName("Groups") var groups: MutableList<MutableList<TargetingRule>> = mutableListOf(),
) {
    fun deepCopy(): TargetingConfig = TargetingConfig(
        this.priority,
        this.whitelistEnabled,
        this.whitelist.toMutableList(),
        this.blacklist.toMutableList(),
        this.groups.mapTo(mutableListOf()) { group -> group.mapTo(mutableListOf()) { it.copyRule() } },
    )

    fun totalRuleCount(): Int = this.groups.sumOf { it.size }

    fun isDefault(): Boolean = this == defaults()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TargetingConfig) return false
        return this.priority == other.priority &&
                this.whitelistEnabled == other.whitelistEnabled &&
                this.whitelist == other.whitelist &&
                this.blacklist == other.blacklist &&
                this.groups == other.groups
    }

    override fun hashCode(): Int {
        var result = this.priority.hashCode()
        result = 31 * result + this.whitelistEnabled.hashCode()
        result = 31 * result + this.whitelist.hashCode()
        result = 31 * result + this.blacklist.hashCode()
        result = 31 * result + this.groups.hashCode()
        return result
    }

    companion object {
        const val LEGACY_HOSTILE_TYPE: String = "superbwarfare:legacy_hostile"
        const val OBSTRUCTED_TYPE: String = "superbwarfare:obstructed"

        @JvmStatic
        fun defaults(): TargetingConfig = TargetingConfig(
            priority = TargetingPriority.LEGACY_THREAT,
            whitelistEnabled = false,
            whitelist = mutableListOf(),
            blacklist = mutableListOf(),
            groups = mutableListOf(
                mutableListOf(
                    TargetingRule(LEGACY_HOSTILE_TYPE, false, TargetRuleParams.empty()),
                    TargetingRule(OBSTRUCTED_TYPE, true, TargetRuleParams.empty()),
                )
            ),
        )
    }
}
