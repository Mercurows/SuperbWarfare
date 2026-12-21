package com.atsuishio.superbwarfare.physics

import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf

/**
 * Immutable pose sample exchanged between the physics runtime, entity code and
 * the client presentation path. The DTO remains stable across the migration.
 */
data class RigidState(
    val frame: Long,
    val sequence: Long,
    val position: Vec3,
    val rotation: Quaternionf,
    val velocity: Vec3,
    val angularVelocity: Vec3,
    val grounded: Boolean,
)

/** Diagnostic snapshot shape retained for the later native diagnostics surface. */
data class VehiclePhysicsDiagnostic(
    val frame: Long,
    val waitingForTerrain: Boolean,
    val position: Vec3,
    val velocity: Vec3,
)

/** Diagnostic shape retained for the later native stability observation. */
data class VehicleStabilityObservation(
    val samples: Int,
    val maxDisplacement: Double,
    val maxHorizontalSpeed: Double,
    val minSupportContacts: Int,
    val terrainLost: Boolean,
    val maxAngularSpeed: Double = 0.0,
    val maxAngularDelta: Double = 0.0,
    val angularJitterSteps: Int = 0,
)

/**
 * M0 shell for the new single-root-rigid-body owner.
 *
 * The old multibody implementation was removed from this file. In M0
 * [VehiclePhysics.begin] returns no instance at all, so this class never
 * pretends to own a native body. B1 will replace this shell with the real
 * native `PhysicsRigidBody` ownership, lifecycle and cleanup.
 *
 * MIGRATION-TODO(CORE-02): implement native create/close/retry ownership here.
 */
internal class VehicleBody private constructor() {
    /** A body is ready only once attached to a live native physics level. */
    val ready: Boolean get() = false

    fun close() = Unit
}
