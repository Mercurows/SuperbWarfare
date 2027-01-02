package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.entity.multipartRoot
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

private const val MASS_KEY = "superbwarfare:ProjectileMass"

/** 单枚弹射物的质量（kg）。覆盖值随 Forge 实体数据保存，旧存档和直接生成的弹射物使用分类默认值。 */
var Entity.projectileMassKg: Double
    get() = when {
        persistentData.contains(MASS_KEY) -> persistentData.getDouble(MASS_KEY)
        this is LaserBeamEntity -> 0.0
        this is Mk84Entity -> 900.0
        this is Mk82Entity || this is Sc250Entity -> 250.0
        this is AerialBombEntity || this is NuclearBombEntity -> 50.0
        this is MissileProjectile -> 15.0
        this is CannonShellEntity -> 10.0
        this is MortarShellEntity || this is MediumRocketEntity ||
            this is RpgRocketStandardEntity || this is RpgRocketTBGEntity -> 2.0
        this is SmallCannonShellEntity || this is GunGrenadeEntity -> 0.2
        this is FastThrowableProjectile && this !is GrapeshotEntity -> 0.5
        this is C4Entity -> 1.0
        else -> 0.01
    }
    set(value) {
        persistentData.putDouble(MASS_KEY, if (value.isFinite() && value > 0.0) value else 0.0)
    }

internal fun Entity.applyVehicleImpact(hit: EntityHitResult) =
    applyVehicleImpact(hit.entity, hit.location, deltaMovement)

internal fun Entity.applyVehicleImpact(target: Entity, point: Vec3, motion: Vec3) {
    if (level().isClientSide) return
    val vehicle = target.multipartRoot as? VehicleEntity ?: return
    val mass = projectileMassKg
    if (mass <= 0.0 || !mass.isFinite()) return

    // 用命中瞬间的速度（m/s）计算动能，按弹丸停止时的动量变化施加冲量（N·s）。
    val velocity = VehiclePhysicsUnits.velocity(motion)
    val energy = 0.5 * mass * velocity.lengthSqr()
    val impulse = sqrt(2.0 * mass * energy)
    if (impulse > 0.0 && impulse.isFinite()) {
        VehiclePhysics.impulse(vehicle, velocity.normalize().scale(impulse), point)
    }
}
