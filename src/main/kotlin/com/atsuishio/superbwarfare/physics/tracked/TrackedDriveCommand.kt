package com.atsuishio.superbwarfare.physics.tracked

/**
 * Immutable tracked-vehicle drive command published by the entity input path.
 *
 * Kept as a pure DTO when the old tracked runtime was removed so public physics
 * API and future native tracked runtimes share the same contract.
 */
data class TrackedDriveCommand(
    /** -1 reverse .. +1 forward. */
    val throttle: Float = 0f,
    /** -1 left .. +1 right, matching the vehicle entity steering input. */
    val steer: Float = 0f,
    val brake: Boolean = false,
    /** True while a driver is operating; false means coasting. */
    val powered: Boolean = false,
) {
    companion object {
        val COAST = TrackedDriveCommand()
    }
}
