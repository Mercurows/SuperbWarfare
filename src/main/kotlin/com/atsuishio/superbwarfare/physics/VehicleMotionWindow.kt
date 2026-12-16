package com.atsuishio.superbwarfare.physics

/** Bounded raw solver observations. Extrema are reset only after a report. */
internal class VehicleMotionWindow {
    private var count = 0
    private var minY = Double.POSITIVE_INFINITY
    private var maxY = Double.NEGATIVE_INFINITY
    private var maxVy = 0.0
    private var maxDeltaVy = 0.0
    private var previousVy = Double.NaN
    private var terrainWaits = 0

    fun add(y: Double, vy: Double, waiting: Boolean) {
        count++; minY = minOf(minY, y); maxY = maxOf(maxY, y)
        maxVy = maxOf(maxVy, kotlin.math.abs(vy))
        if (previousVy.isFinite()) maxDeltaVy = maxOf(maxDeltaVy, kotlin.math.abs(vy - previousVy))
        previousVy = vy
        if (waiting) terrainWaits++
    }

    fun drain(): String {
        val result = "samples=$count comY=[$minY,$maxY] maxAbsVy=$maxVy maxDeltaVy=$maxDeltaVy terrainWaitSamples=$terrainWaits"
        count = 0; minY = Double.POSITIVE_INFINITY; maxY = Double.NEGATIVE_INFINITY
        maxVy = 0.0; maxDeltaVy = 0.0; terrainWaits = 0
        return result
    }
}
