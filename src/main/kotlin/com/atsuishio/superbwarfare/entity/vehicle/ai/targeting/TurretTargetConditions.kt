package com.atsuishio.superbwarfare.entity.vehicle.ai.targeting

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.targeting.*
import com.atsuishio.superbwarfare.entity.vehicle.ai.TowerAI
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.tools.SeekTool
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.TagKey
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.neoforged.fml.ModLoader
import net.minecraft.core.registries.BuiltInRegistries

object TurretTargetConditionRegistry {
    private val conditions = LinkedHashMap<ResourceLocation, TurretTargetConditionType>()
    private var frozen = false
    private var bootstrapped = false

    @JvmStatic
    fun bootstrap() {
        if (this.bootstrapped) return
        this.bootstrapped = true
        this.conditions.clear()
        this.frozen = false
        BuiltinTurretTargetConditions.types().forEach { register(it) }
        val event = RegisterTurretTargetConditionEvent()
        ModLoader.postEvent(event)
        event.registered.forEach { register(it) }
        this.frozen = true
    }

    @JvmStatic
    fun register(type: TurretTargetConditionType) {
        if (this.frozen) {
            throw IllegalStateException("Turret target condition registry is already frozen")
        }
        validateDescriptor(type)
        val existing = this.conditions[type.id]
        if (existing != null) {
            throw IllegalStateException(
                "Duplicate turret target condition ${type.id}: " +
                        "provided by ${providerOf(existing)} (${existing.titleKey}) " +
                        "and ${providerOf(type)} (${type.titleKey})"
            )
        }
        this.conditions[type.id] = if (type.provider.isBlank()) {
            TurretTargetConditionType(
                type.id, type.titleKey, type.descriptionKey, type.fields, type.compiler, providerOf(type)
            )
        } else {
            type
        }
    }

    @JvmStatic
    fun find(id: ResourceLocation): TurretTargetConditionType? = this.conditions[id]

    @JvmStatic
    fun find(id: String): TurretTargetConditionType? {
        val location = ResourceLocation.tryParse(id) ?: return null
        return this.conditions[location]
    }

    @JvmStatic
    fun all(): List<TurretTargetConditionType> = this.conditions.values.toList()

    @JvmStatic
    fun isFrozen(): Boolean = this.frozen

    @JvmStatic
    fun isEmpty(): Boolean = this.conditions.isEmpty()

    private fun providerOf(type: TurretTargetConditionType): String = type.provider.ifBlank { Mod.MODID }

    private fun validateDescriptor(type: TurretTargetConditionType) {
        val textLimit = TargetingLimits.MAX_PARAM_TEXT_BYTES
        if (type.titleKey.toByteArray(Charsets.UTF_8).size > textLimit ||
            type.descriptionKey.toByteArray(Charsets.UTF_8).size > textLimit
        ) {
            throw IllegalStateException("Turret target condition ${type.id} has an oversized translation key")
        }
        if (type.fields.size > MAX_FIELDS) {
            throw IllegalStateException("Turret target condition ${type.id} declares too many fields")
        }
        var estimate = textLimit * 3
        for (field in type.fields) {
            if (field.name.toByteArray(Charsets.UTF_8).size > textLimit ||
                field.translationKey.toByteArray(Charsets.UTF_8).size > textLimit ||
                field.unitTranslationKey.toByteArray(Charsets.UTF_8).size > textLimit
            ) {
                throw IllegalStateException("Turret target condition ${type.id} has oversized field text")
            }
            if (field.options.size > MAX_OPTIONS) {
                throw IllegalStateException("Turret target condition ${type.id} declares too many options")
            }
            estimate += textLimit * 3 + field.options.size * textLimit + 40
        }
        if (estimate > MAX_DESCRIPTOR_BYTES) {
            throw IllegalStateException("Turret target condition ${type.id} cannot fit into one catalog page")
        }
    }

    private const val MAX_FIELDS = 16
    private const val MAX_OPTIONS = 64
    private const val MAX_DESCRIPTOR_BYTES = TargetingLimits.MAX_SERVER_TO_CLIENT_BYTES / 2
}

object BuiltinTurretTargetConditions {
    const val IS_PLAYER: String = "superbwarfare:is_player"
    const val IS_ENEMY_MOB: String = "superbwarfare:is_enemy_mob"
    const val IS_VEHICLE: String = "superbwarfare:is_vehicle"
    const val IS_LIVING: String = "superbwarfare:is_living"
    const val IS_PROJECTILE: String = "superbwarfare:is_projectile"
    const val ENTITY_TYPE: String = "superbwarfare:entity_type"
    const val ENTITY_TYPE_TAG: String = "superbwarfare:entity_type_tag"
    const val HAS_VEHICLE: String = "superbwarfare:has_vehicle"
    const val HAS_PASSENGERS: String = "superbwarfare:has_passengers"
    const val ON_GROUND: String = "superbwarfare:on_ground"
    const val IN_WATER: String = "superbwarfare:in_water"
    const val HEIGHT_ABOVE_GROUND: String = "superbwarfare:height_above_ground"
    const val WORLD_Y: String = "superbwarfare:world_y"
    const val SAME_TEAM: String = "superbwarfare:same_team"
    const val FRIENDLY: String = "superbwarfare:friendly"
    const val LEGACY_HOSTILE: String = "superbwarfare:legacy_hostile"
    const val VISIBLE: String = "superbwarfare:visible"
    const val OBSTRUCTED: String = "superbwarfare:obstructed"
    const val PITCH: String = "superbwarfare:pitch"
    const val FORWARD_ANGLE: String = "superbwarfare:forward_angle"
    const val LOCK_DISTANCE: String = "superbwarfare:lock_distance"
    const val HITBOX_SIZE: String = "superbwarfare:hitbox_size"
    const val HITBOX_WIDTH: String = "superbwarfare:hitbox_width"
    const val HITBOX_HEIGHT: String = "superbwarfare:hitbox_height"
    const val SPEED: String = "superbwarfare:speed"
    const val HORIZONTAL_SPEED: String = "superbwarfare:horizontal_speed"
    const val VERTICAL_SPEED: String = "superbwarfare:vertical_speed"
    const val HEALTH: String = "superbwarfare:health"
    const val HEALTH_PERCENT: String = "superbwarfare:health_percent"
    const val HAS_MASS: String = "superbwarfare:has_mass"
    const val MASS: String = "superbwarfare:mass"

    @JvmStatic
    fun types(): List<TurretTargetConditionType> = listOf(
        flag(IS_PLAYER) { context -> TargetMatch.of(context.candidate is Player) },
        flag(IS_ENEMY_MOB) { context ->
            val candidate = context.candidate
            TargetMatch.of(candidate is LivingEntity && candidate is Enemy)
        },
        flag(IS_VEHICLE) { context -> TargetMatch.of(context.candidate is VehicleEntity) },
        flag(IS_LIVING) { context -> TargetMatch.of(context.candidate is LivingEntity) },
        flag(IS_PROJECTILE) { context -> TargetMatch.of(context.candidate is Projectile) },
        entityType(),
        entityTypeTag(),
        flag(HAS_VEHICLE) { context -> TargetMatch.of(context.candidate.vehicle != null) },
        flag(HAS_PASSENGERS) { context -> TargetMatch.of(context.candidate.passengers.isNotEmpty()) },
        flag(ON_GROUND) { context -> TargetMatch.of(context.candidate.onGround()) },
        flag(IN_WATER) { context -> TargetMatch.of(context.candidate.isInWater) },
        range(HEIGHT_ABOVE_GROUND, 0.0, 256.0, "blocks") { context -> context.measurements.heightAboveGround() },
        range(WORLD_Y, -4096.0, 4096.0, "blocks") { context -> context.candidate.y },
        flag(SAME_TEAM) { context ->
            val owner = context.owner ?: return@flag TargetMatch.UNAVAILABLE
            TargetMatch.of(SeekTool.IN_SAME_TEAM.test(owner, context.candidate))
        },
        flag(FRIENDLY) { context ->
            if (context.owner == null) TargetMatch.UNAVAILABLE
            else TargetMatch.of(TowerAI.TeamResolver.isFriendly(context.tower, context.candidate))
        },
        flag(LEGACY_HOSTILE) { context ->
            if (context.candidate is Projectile) TargetMatch.MATCH
            else TargetMatch.of(TowerAI.TeamResolver.isHostile(context.tower, context.candidate))
        },
        flag(VISIBLE) { context -> context.measurements.visible().toMatch() },
        flag(OBSTRUCTED) { context -> context.measurements.obstructed().toMatch() },
        range(PITCH, -90.0, 90.0, "degrees") { context -> context.measurements.pitch() },
        range(FORWARD_ANGLE, 0.0, 180.0, "degrees") { context -> context.measurements.forwardAngle() },
        range(LOCK_DISTANCE, 0.0, 65536.0, "blocks") { context -> context.measurements.distance },
        range(HITBOX_SIZE, 0.0, 1024.0, "blocks") { context -> context.candidate.boundingBox.size },
        range(HITBOX_WIDTH, 0.0, 1024.0, "blocks") { context -> context.candidate.bbWidth.toDouble() },
        range(HITBOX_HEIGHT, 0.0, 1024.0, "blocks") { context -> context.candidate.bbHeight.toDouble() },
        range(SPEED, 0.0, 4096.0, "blocks_per_second") { context -> context.measurements.speed() },
        range(HORIZONTAL_SPEED, 0.0, 4096.0, "blocks_per_second") { context ->
            context.measurements.horizontalSpeed()
        },
        range(VERTICAL_SPEED, -4096.0, 4096.0, "blocks_per_second") { context ->
            context.measurements.verticalSpeed()
        },
        range(HEALTH, 0.0, 1000000.0, "health_points") { context -> context.measurements.health() },
        range(HEALTH_PERCENT, 0.0, 100.0, "percent") { context -> context.measurements.healthPercent() },
        flag(HAS_MASS) { context -> TargetMatch.of(context.measurements.mass() != null) },
        range(MASS, 0.0, 1000000.0, "mass") { context -> context.measurements.mass() },
    )

    private fun flag(
        id: String,
        predicate: (TargetConditionContext) -> TargetMatch,
    ): TurretTargetConditionType = TurretTargetConditionType(
        ResourceLocation.parse(id),
        titleKey(id),
        descriptionKey(id),
        emptyList(),
        { TurretTargetPredicate { context -> predicate(context) } },
        Mod.MODID,
    )

    private fun range(
        id: String,
        minValue: Double,
        maxValue: Double,
        unit: String,
        value: (TargetConditionContext) -> Double?,
    ): TurretTargetConditionType {
        val field = ConditionField.range(
            TargetParamNames.MIN,
            "turret_targeting.superbwarfare.field.min",
            minValue,
            maxValue,
            minValue,
            maxValue,
            "turret_targeting.superbwarfare.unit.$unit",
        )
        return TurretTargetConditionType(
            ResourceLocation.parse(id),
            titleKey(id),
            descriptionKey(id),
            listOf(field),
            { params ->
                val min = params.number(TargetParamNames.MIN) ?: minValue
                val max = params.number(TargetParamNames.MAX) ?: maxValue
                TurretTargetPredicate { context ->
                    val measured = value(context) ?: return@TurretTargetPredicate TargetMatch.UNAVAILABLE
                    TargetMatch.ofRange(measured, min, max)
                }
            },
            Mod.MODID,
        )
    }

    private fun entityType(): TurretTargetConditionType = TurretTargetConditionType(
        ResourceLocation.parse(ENTITY_TYPE),
        titleKey(ENTITY_TYPE),
        descriptionKey(ENTITY_TYPE),
        listOf(
            ConditionField.entityTypeId(
                TargetParamNames.ENTITY_TYPE,
                "turret_targeting.superbwarfare.field.entity_type"
            )
        ),
        { params: TargetRuleParams ->
            val location = ResourceLocation.tryParse(params.text(TargetParamNames.ENTITY_TYPE).orEmpty())
            TurretTargetPredicate { context ->
                if (location == null) {
                    TargetMatch.UNAVAILABLE
                } else if (!BuiltInRegistries.ENTITY_TYPE.containsKey(location)) {
                    TargetMatch.UNAVAILABLE
                } else {
                    TargetMatch.of(context.candidate.type == BuiltInRegistries.ENTITY_TYPE.get(location))
                }
            }
        },
        Mod.MODID,
    )

    private fun entityTypeTag(): TurretTargetConditionType = TurretTargetConditionType(
        ResourceLocation.parse(ENTITY_TYPE_TAG),
        titleKey(ENTITY_TYPE_TAG),
        descriptionKey(ENTITY_TYPE_TAG),
        listOf(
            ConditionField.entityTypeTag(
                TargetParamNames.ENTITY_TAG,
                "turret_targeting.superbwarfare.field.entity_tag"
            )
        ),
        { params: TargetRuleParams ->
            val text = params.text(TargetParamNames.ENTITY_TAG).orEmpty().trim().removePrefix("#")
            val location = ResourceLocation.tryParse(text)
            val tagKey = location?.let { TagKey.create(Registries.ENTITY_TYPE, it) }
            TurretTargetPredicate { context ->
                if (tagKey == null) {
                    TargetMatch.UNAVAILABLE
                } else {
                    val registry = context.level.registryAccess().registryOrThrow(Registries.ENTITY_TYPE)
                    if (registry.getTag(tagKey).isEmpty) TargetMatch.UNAVAILABLE
                    else TargetMatch.of(context.candidate.type.`is`(tagKey))
                }
            }
        },
        Mod.MODID,
    )

    private fun titleKey(id: String): String {
        val location = ResourceLocation.parse(id)
        return "turret_targeting.${location.namespace}.condition.${location.path}"
    }

    private fun descriptionKey(id: String): String = titleKey(id) + ".desc"

    private fun Boolean?.toMatch(): TargetMatch = when (this) {
        true -> TargetMatch.MATCH
        false -> TargetMatch.NO_MATCH
        null -> TargetMatch.UNAVAILABLE
    }

    @JvmStatic
    fun isRangeKind(kind: ConditionFieldKind): Boolean = kind == ConditionFieldKind.NUMBER_RANGE
}
