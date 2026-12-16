package com.atsuishio.superbwarfare.client.renderer.entity

import org.joml.Quaternionf

/** Rotation of a road-wheel model bone. */
internal object WheelBonePose {
    /**
     * Sets [rotation] to `Ry(steering) * Rx(spin)`, in radians.
     *
     * The physics tree steers about the hull's vertical axis, then rolls the wheel
     * about the steered axle. Reversing the product tilts the steering axis with
     * the roll angle and makes the wheel wobble as it turns.
     */
    fun apply(rotation: Quaternionf, spin: Float, steering: Float = 0f): Quaternionf =
        rotation.rotationY(steering).rotateX(spin)
}
