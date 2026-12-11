package com.atsuishio.superbwarfare.api.targeting

import com.atsuishio.superbwarfare.entity.vehicle.base.AutoAimableEntity
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import org.jetbrains.annotations.ApiStatus

@ApiStatus.AvailableSince("0.8.10")
enum class TargetMatch {
    MATCH,
    NO_MATCH,
    UNAVAILABLE,
    ;

    fun negate(): TargetMatch = when (this) {
        MATCH -> NO_MATCH
        NO_MATCH -> MATCH
        UNAVAILABLE -> UNAVAILABLE
    }

    companion object {
        @JvmStatic
        fun of(condition: Boolean): TargetMatch = if (condition) MATCH else NO_MATCH

        @JvmStatic
        fun ofRange(value: Double, min: Double, max: Double): TargetMatch =
            if (value.isFinite()) of(value >= min && value <= max) else UNAVAILABLE
    }
}

@ApiStatus.AvailableSince("0.8.10")
fun interface TurretTargetPredicate {
    fun test(context: TargetConditionContext): TargetMatch
}

@ApiStatus.AvailableSince("0.8.10")
class TargetConditionContext(
    val tower: AutoAimableEntity,
    val candidate: Entity,
    val level: ServerLevel,
    val measurements: CandidateMeasurements,
) {
    val owner: LivingEntity? get() = this.measurements.owner

    val ownerPlayer: Player? get() = this.measurements.ownerPlayer
}
