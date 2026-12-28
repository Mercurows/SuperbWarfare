package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.air.AirCraftKind
import com.atsuishio.superbwarfare.physics.air.HelicopterEngine
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.world.phys.Vec3

/** 原生物理使用世界坐标的 m/s 和 rad/s。独立于原版 Motion（方块/tick）保存。 */
internal data class SavedFlight(
    val kind: AirCraftKind,
    val velocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
    val piloted: Boolean,
    val running: Boolean,
    val throttle: Double,
    val rpm: Float,
    val phase: Float,
    val hover: Boolean,
    val gearUp: Boolean,
    val gearDeploy: Float,
) {
    // 速度样本在机身质心。机轮等附属刚体还需叠加绕质心转动的切向速度。
    fun velocityAt(offset: Vec3): Vec3 = velocity.add(angularVelocity.cross(offset))

    fun write(tag: CompoundTag) {
        tag.put(KEY, CompoundTag().apply {
            putString("Kind", kind.name)
            putDouble("Vx", velocity.x)
            putDouble("Vy", velocity.y)
            putDouble("Vz", velocity.z)
            putDouble("Wx", angularVelocity.x)
            putDouble("Wy", angularVelocity.y)
            putDouble("Wz", angularVelocity.z)
            putBoolean("Grounded", grounded)
            putBoolean("Piloted", piloted)
            putBoolean("Running", running)
            putDouble("Throttle", throttle)
            putFloat("Rpm", rpm)
            putFloat("Phase", phase)
            putBoolean("Hover", hover)
            putBoolean("GearUp", gearUp)
            putFloat("GearDeploy", gearDeploy)
        })
    }

    companion object {
        private const val KEY = "SBWFlight"

        /** 旧存档只有 HUD 动力和原版 Motion，没有转速样本，按当时油门估算稳态转速。 */
        fun legacy(tag: CompoundTag, kind: AirCraftKind): SavedFlight? {
            if (kind != AirCraftKind.HELICOPTER && kind != AirCraftKind.FIXED_WING) return null
            if (tag.contains(KEY) || !tag.contains("Power") || !tag.contains("BodyQX")) return null
            val heli = kind == AirCraftKind.HELICOPTER
            val power = tag.getFloat("Power").takeIf { it.isFinite() } ?: return null
            val throttle = if (heli) (power / HelicopterEngine.MAX_POWER).coerceIn(0f, 1f) else power.coerceIn(-0.25f, 3f)
            val motion = tag.getList("Motion", Tag.TAG_DOUBLE.toInt())
            val velocity = if (motion.size == 3) {
                VehiclePhysicsUnits.velocity(Vec3(motion.getDouble(0), motion.getDouble(1), motion.getDouble(2)))
                    .takeIf { it.lengthSqr() <= 2000.0 * 2000.0 } ?: Vec3.ZERO
            } else Vec3.ZERO
            val rpm = when {
                throttle == 0f -> 0f
                heli && tag.getBoolean("MainEngineDamaged") -> 0.70f + 0.12f * throttle
                heli -> 0.90f + 0.10f * throttle
                throttle < 0f -> 0.35f
                else -> 0.28f + 0.72f * throttle.coerceAtMost(1f)
            }
            return SavedFlight(
                kind, velocity, Vec3.ZERO, tag.getBoolean("OnGround"), tag.getString("LastDriver").isNotBlank(),
                throttle != 0f, throttle.toDouble(), rpm, 0f, tag.getBoolean("HoverMode"), tag.getBoolean("GearUp"),
                1f - (tag.getFloat("GearRot").takeIf { it.isFinite() } ?: 0f).coerceIn(0f, 1f),
            )
        }

        fun read(tag: CompoundTag): SavedFlight? {
            if (!tag.contains(KEY, Tag.TAG_COMPOUND.toInt())) return null
            val data = tag.getCompound(KEY)
            val kind = when (data.getString("Kind")) {
                AirCraftKind.HELICOPTER.name -> AirCraftKind.HELICOPTER
                AirCraftKind.FIXED_WING.name -> AirCraftKind.FIXED_WING
                else -> return null
            }
            fun vector(prefix: String, limit: Double): Vec3 {
                val value = Vec3(data.getDouble(prefix + "x"), data.getDouble(prefix + "y"), data.getDouble(prefix + "z"))
                return if (value.lengthSqr() <= limit * limit) value else Vec3.ZERO
            }
            val power = data.getDouble("Throttle").takeIf { it.isFinite() } ?: 0.0
            val heli = kind == AirCraftKind.HELICOPTER
            return SavedFlight(
                kind, vector("V", 2000.0), vector("W", 100.0),
                data.getBoolean("Grounded"), data.getBoolean("Piloted"), data.getBoolean("Running"),
                if (heli) power.coerceIn(0.0, 1.0) else power.coerceIn(-0.25, 3.0),
                data.getFloat("Rpm").takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
                data.getFloat("Phase").takeIf { it.isFinite() } ?: 0f,
                data.getBoolean("Hover"), data.getBoolean("GearUp"),
                data.getFloat("GearDeploy").takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
            )
        }
    }
}
