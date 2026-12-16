package com.atsuishio.superbwarfare.client.renderer.entity

import org.joml.Quaternionf

/** Rotation of a road-wheel model bone. */
internal object WheelBonePose {
    /**
     * Sets [rotation] to `Ry(steering) * Rx(spin)`, in radians, in baked Bedrock
     * model coordinates (model `-Z` is vehicle forward, model `-X` is left).
     *
     * The physics tree steers about the hull's vertical axis, then rolls the wheel
     * about the steered axle. Reversing the product tilts the steering axis with
     * the roll angle and makes the wheel wobble as it turns.
     */
    fun apply(rotation: Quaternionf, spin: Float, steering: Float = 0f): Quaternionf =
        rotation.rotationY(steering).rotateX(spin)

    /**
     * Converts a physics-frame forward roll angle ([physicalSpin] > 0 when rolling
     * toward chassis `+Z`) into baked Bedrock model space (`Ry(pi)` conjugation maps
     * `Rx(+spin)` to `Rx(-spin)` while preserving `Ry(steering)`).
     */
    fun applyPhysical(rotation: Quaternionf, physicalSpin: Float, steering: Float = 0f): Quaternionf =
        apply(rotation, -physicalSpin, steering)
}
