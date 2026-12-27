package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry

/** Select a profile by model. Entity assembly supplies its already resolved instance model. */
internal abstract class NativePhysicsPolicy<P>(private val accepts: (VehiclePhysicsModel) -> Boolean) {
    fun admits(id: String?): Boolean = id?.let { VehiclePhysicsRegistry.resolveModel(it) }?.let(accepts) == true

    fun admittedIds(): Set<String> = VehiclePhysicsRegistry.enabledIds().filterTo(linkedSetOf(), ::admits)

    fun profileFor(
        id: String?,
        authoredMassTonnes: Float,
        model: VehiclePhysicsModel? = id?.let { VehiclePhysicsRegistry.resolveModel(it) },
        settings: VehiclePhysicsSettings? = null,
    ): P? {
        if (id.isNullOrBlank() || model == null || !accepts(model)) return null
        if (!authoredMassTonnes.isFinite() || authoredMassTonnes <= 0f) return null
        val kg = VehiclePhysicsUnits.massKg(authoredMassTonnes)
        if (!kg.isFinite()) return null
        return build(id, kg, model,
            settings ?: VehiclePhysicsRegistry.settingsFor(id))
    }

    protected abstract fun build(
        id: String, massKg: Float, model: VehiclePhysicsModel, settings: VehiclePhysicsSettings,
    ): P
}
