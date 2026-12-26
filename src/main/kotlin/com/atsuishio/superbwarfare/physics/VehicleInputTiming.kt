package com.atsuishio.superbwarfare.physics

import kotlinx.serialization.Serializable

/** Client timestamps are echoed, never subtracted from a server clock. */
@Serializable
data class VehicleInputTiming(
    val sequence: Long = 0,
    val controllerEpoch: Long = 0,
    val sampledNanos: Long = 0,
    val receivedNanos: Long = 0,
    val handledNanos: Long = 0,
    val publishedNanos: Long = 0,
    val consumedNanos: Long = 0,
    val solvedNanos: Long = 0,
    val snapshotNanos: Long = 0,
    val sentNanos: Long = 0,
    val simulationLagSeconds: Double = 0.0,
)
