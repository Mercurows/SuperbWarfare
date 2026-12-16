package com.atsuishio.superbwarfare.physics.tracked

/** Preserve pre-closed-loop fixtures explicitly; they must not silently test the new production topology. */
internal fun TrackedVehicleDefinition.legacyEnvelopeFixture(): TrackedVehicleDefinition = apply {
    track.envelope.closedLoop = false
    track.envelope.splitWheelRuns = false
    track.envelope.bottomLayout = TrackBottomLayout.EQUAL_WHEEL_PLATES
    // Freeze the historical envelope rig rather than inheriting split-run tuning.
    track.pitch = 0.23307
    track.envelope.solverSubsteps = 2
    track.envelope.tension = 20_000.0
    track.envelope.tensionDamping = 8_000.0
    track.envelope.tensionTravel = 0.3
    for (side in listOf(left, right)) {
        side.suspension.frequency = 2.2
        side.returnSupportBones.clear()
        side.wheels.forEach { it.tensioner = null }
    }
}
