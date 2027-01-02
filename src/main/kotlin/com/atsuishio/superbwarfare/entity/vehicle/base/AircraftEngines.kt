package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.data.vehicle.subdata.PART_REGEN_FRACTION_PER_TICK
import com.atsuishio.superbwarfare.data.vehicle.subdata.AircraftEngineInfo
import com.atsuishio.superbwarfare.physics.air.EngineOutput
import net.minecraft.nbt.CompoundTag

/** Missing entries mean full health. Publish a fresh tag only when a value changes. */
internal class AircraftEngines(private val vehicle: VehicleEntity) {
    private val engines get() = vehicle.computed().engines
    private val states get() = vehicle.engineStates

    fun damaged(id: String?) = id != null && states.contains(id) &&
        engines.any { it.id == id && it.maxHealth > 0f } && states.getCompound(id).getBoolean("Damaged")

    fun health(engine: AircraftEngineInfo): Float =
        if (!states.contains(engine.id)) engine.maxHealth
        else states.getCompound(engine.id).getFloat("Health").coerceIn(0f, engine.maxHealth)

    private fun write(tag: CompoundTag, engine: AircraftEngineInfo, hp: Float, wasDown: Boolean) {
        if (hp >= engine.maxHealth) {
            tag.remove(engine.id)
            return
        }
        tag.put(engine.id, CompoundTag().apply {
            putFloat("Health", hp)
            putBoolean("Damaged", hp <= 0f || wasDown)
        })
    }

    fun hit(id: String?, amount: Float) {
        val engine = engines.firstOrNull { it.id == id && it.maxHealth > 0f } ?: return
        val hp = health(engine)
        if (hp > 0f) vehicle.engineStates = states.copy().also {
            write(it, engine, (hp - amount).coerceAtLeast(0f), damaged(id))
        }
    }

    fun tick() {
        if (engines.isEmpty()) return
        val critical = vehicle.health < vehicle.getMaxHealth() * 0.05f
        if (!critical && (states.isEmpty || vehicle.isWreck)) return
        var next: CompoundTag? = null
        for (engine in engines) {
            val hp = health(engine)
            if ((critical && hp <= 0f) || (!critical && hp >= engine.maxHealth)) continue
            if (next == null) next = states.copy()
            write(next, engine, if (critical) 0f else hp + PART_REGEN_FRACTION_PER_TICK * engine.maxHealth, damaged(engine.id))
        }
        if (next != null) vehicle.engineStates = next
    }

    fun load(tag: CompoundTag) {
        val saved = tag.getCompound("AircraftEngines")
        val result = CompoundTag()
        for (engine in engines) {
            if (engine.maxHealth <= 0f) continue
            if (tag.contains("AircraftEngines")) {
                if (!saved.contains(engine.id)) continue
                val entry = saved.getCompound(engine.id)
                write(result, engine, entry.getFloat("Health").takeIf { it.isFinite() }?.coerceIn(0f, engine.maxHealth) ?: engine.maxHealth, entry.getBoolean("Damaged"))
            } else {
                val legacy = if (engine.lateralOffset < 0) "SubEngine" else "MainEngine"
                if (!tag.contains(legacy + "Health")) continue
                val fraction = (tag.getFloat(legacy + "Health") / 50f).coerceIn(0f, 1f)
                write(result, engine, fraction * engine.maxHealth, tag.getBoolean(legacy + "Damaged"))
            }
        }
        vehicle.engineStates = result
    }

    fun output(): EngineOutput {
        if (engines.isEmpty()) return EngineOutput(
            lift = EngineOutput.efficiency(vehicle.mainEngineHealth, vehicle.getMainEngineMaxHealth(), vehicle.mainEngineDamaged),
            tail = EngineOutput.efficiency(vehicle.subEngineHealth, vehicle.getSubEngineMaxHealth(), vehicle.subEngineDamaged)
        )
        return EngineOutput.combine(engines) { EngineOutput.efficiency(health(it), it.maxHealth, damaged(it.id)) }
    }
}
