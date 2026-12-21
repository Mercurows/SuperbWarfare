package com.atsuishio.superbwarfare.physics

import org.joml.Quaternionf

/**
 * DTO for one chassis + running-gear + turret presentation sample.
 *
 * M0 keeps the immutable shape and interpolation contract because network,
 * render and camera code still consume it. The old Spark 1.x publish policy and
 * timeline (which imported removed `PhysicsStepProgress`) were removed with the
 * old runtime. B1 will reintroduce a native 60 Hz presentation buffer under
 * `MIGRATION-TODO(CORE-07)`.
 */
internal data class VehicleSnapshot(
    val rigid: RigidState,
    val render: VehiclePhysicsRenderState,
    val timing: VehicleInputTiming? = null,
    val source: VehiclePresentationSource? = null,
    val receivedNanos: Long = 0,
    val worldEpoch: Long = 0L,
    val bodyGeneration: Long = 0L,
    val physicsUpdate: Long = 0L,
    val simulationSeconds: Double = Double.NaN,
    val snapshotSequence: Long = 0L,
    /** Fractional per-body update for drawing geometry on the same clock as the pose. */
    val presentationUpdate: Double = physicsUpdate.toDouble(),
) {
    val update: Long
        get() = when {
            physicsUpdate > 0L -> physicsUpdate
            render.tracked != null -> render.tracked.update
            else -> rigid.frame
        }
    val seconds: Double
        get() = when {
            simulationSeconds.isFinite() -> simulationSeconds
            render.tracked != null -> render.tracked.simulationSeconds
            else -> rigid.frame / 60.0
        }

    fun interpolate(target: VehicleSnapshot, alpha: Float): VehicleSnapshot {
        val t = alpha.coerceIn(0f, 1f)
        val interpolatedSeconds = seconds + (target.seconds - seconds) * t.toDouble()
        return VehicleSnapshot(
            rigid = target.rigid.copy(
                sequence = if (t >= 1f) target.rigid.sequence else rigid.sequence,
                position = rigid.position.lerp(target.rigid.position, t.toDouble()),
                rotation = Quaternionf(rigid.rotation).slerp(target.rigid.rotation, t),
                velocity = rigid.velocity.lerp(target.rigid.velocity, t.toDouble()),
                angularVelocity = rigid.angularVelocity.lerp(target.rigid.angularVelocity, t.toDouble()),
            ),
            render = render.interpolate(target.render, t),
            timing = if (t >= 1f) target.timing else timing,
            source = VehiclePresentationSource(timing, target.timing, seconds, target.seconds, t),
            receivedNanos = if (t >= 1f) target.receivedNanos else receivedNanos,
            worldEpoch = target.worldEpoch,
            bodyGeneration = target.bodyGeneration,
            physicsUpdate = if (t >= 1f) target.physicsUpdate else physicsUpdate,
            simulationSeconds = interpolatedSeconds,
            presentationUpdate = update + (target.update - update) * t.toDouble(),
            snapshotSequence = if (t >= 1f) target.snapshotSequence else snapshotSequence,
        )
    }
}
