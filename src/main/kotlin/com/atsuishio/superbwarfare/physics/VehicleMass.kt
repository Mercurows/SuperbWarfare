package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.physics.tracked.TrackSideDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.physics.wheeled.WheelPlanPoint
import org.joml.Matrix3d
import org.joml.Vector3d
import kotlin.math.abs

internal fun VehiclePhysicsSettings.hullOffset() = centerOfMassOffset.let { Vector3d(it.x, it.y, it.z) }

internal fun massMatches(expected: Float, actual: Float): Boolean =
    expected.isFinite() && expected > 0f && abs(expected - actual) <= expected * 1e-5f

/** A bone's authored mass is shared among its usable bind cubes exactly once. */
internal fun List<NativeHullBox>.withMassKg(kg: Double, animated: Boolean = false): List<NativeHullBox> {
    fun NativeHullBox.volume() = halfExtents.run { x * y * z * 8.0 }
    val volume = sumOf { it.volume() }
    return map { it.copy(massKg = kg * it.volume() / volume, animated = animated || it.animated) }
}

/** Indexed wheel bodies follow Wheels order, or left then right for tracked assemblies. */
internal fun List<OBBInfo>.wheelMassesKg(): List<Float> {
    val indexed = filter { it.massBody?.startsWith("Wheel:") == true }
    val masses = MutableList(indexed.size) { 0f }
    for (entry in indexed) {
        val index = entry.massBody!!.substringAfter(':').toIntOrNull() ?: return emptyList()
        if (index !in masses.indices || masses[index] != 0f) return emptyList()
        masses[index] = (entry.mass * 1000.0).toFloat()
    }
    return masses
}

/** A reference-only OBB uses the existing joint collider, without adding a damage hitbox. */
internal fun List<NativeHullBox>.jointPlan(entries: List<OBBInfo>, body: String): NativeHullPlan? {
    val reference = entries.singleOrNull { it.isBodyReference && it.massBody == body }
    val boxes = if (reference == null) this else {
        if (any { it.massKg > 0.0 }) return null
        withMassKg(reference.mass * 1000.0)
    }
    return NativeHullPlan.fromBindBoxes(boxes)
}

/** Sum R I R^T and the parallel-axis contribution in vehicle coordinates (kg m²). */
internal fun List<NativeHullBox>.inertiaAt(origin: Vector3d): Matrix3d {
    val result = Matrix3d().zero()
    for (box in this) {
        val m = box.massKg
        if (m == 0.0) continue
        val h = box.halfExtents
        val rotation = Matrix3d().set(box.rotation)
        val local = Matrix3d().scaling(
            m * (h.y * h.y + h.z * h.z) / 3.0,
            m * (h.x * h.x + h.z * h.z) / 3.0,
            m * (h.x * h.x + h.y * h.y) / 3.0,
        )
        result.add(Matrix3d(rotation).mul(local).mul(rotation.transpose()))
        val d = box.center.sub(origin, Vector3d())
        result.add(Matrix3d(
            d.y * d.y + d.z * d.z, -d.x * d.y, -d.x * d.z,
            -d.x * d.y, d.x * d.x + d.z * d.z, -d.y * d.z,
            -d.x * d.z, -d.y * d.z, d.x * d.x + d.y * d.y,
        ).scale(m))
    }
    return result
}

/** A side-wide hitbox may represent several cylindrical rollers. Keep indexed and grouped inputs exclusive. */
internal fun List<OBBInfo>.trackMassesKg(tracks: TrackedVehicleDefinition): List<Float> {
    if (any { it.massBody?.startsWith("Wheel:") == true }) return wheelMassesKg()
    fun sideMasses(side: TrackSideDefinition, part: OBB.Part): List<Float> {
        val entries = filter { it.part == part && it.mass > 0.0 }
        if (entries.size == side.wheels.size) return entries.map { (it.mass * 1000.0).toFloat() }
        val kg = (entries.singleOrNull()?.mass ?: return emptyList()) * 1000.0
        val volumes = side.wheels.map { it.radius * it.radius * it.halfWidth }
        val total = volumes.sum()
        return volumes.map { (kg * it / total).toFloat() }
    }
    return sideMasses(tracks.left, OBB.Part.WHEEL_LEFT) + sideMasses(tracks.right, OBB.Part.WHEEL_RIGHT)
}

/** Only the sprung assembly loads the suspension. Independent wheels carry their own weight. */
internal data class SprungMass(val kg: Double, val center: Vector3d)

internal fun NativeHullPlan.sprungMass(mounts: List<Pair<Vector3d, Float>>): SprungMass? {
    var total = massKg.toDouble()
    val moment = Vector3d(massCenter).mul(total)
    for ((point, mass) in mounts) {
        if (!point.isFinite || !mass.isFinite() || mass <= 0f) return null
        moment.fma(mass.toDouble(), point)
        total += mass
    }
    return SprungMass(total, moment.div(total))
}

/** A separating line through the projected COM exists iff the support directions span less than pi. */
internal fun checkSupport(id: String, points: List<WheelPlanPoint>, x: Double, z: Double) {
    if (points.size < 3 || points.any { abs(it.x - x) + abs(it.z - z) < 1e-6 }) return
    val angles = points.map { kotlin.math.atan2(it.z - z, it.x - x) }.sorted()
    val maxGap = maxOf(angles.first() + 2 * Math.PI - angles.last(),
        angles.zipWithNext { a, b -> b - a }.max())
    if (maxGap > Math.PI + 1e-6) {
        Mod.LOGGER.warn("[SBW physics] {} center ({}, {}) outside support polygon. Check OBB masses and CenterOfMassOffset", id, x, z)
    }
}
