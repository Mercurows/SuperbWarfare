package com.atsuishio.superbwarfare.physics

/** Publish completed poses at 60 Hz without reducing the solver's substeps. */
internal class VehicleSnapshotCadence {
    private var elapsed = 0.0

    fun advance(stepSeconds: Double): Boolean {
        require(stepSeconds.isFinite() && stepSeconds > 0.0)
        elapsed += stepSeconds
        val interval = 1.0 / 60.0
        if (elapsed + 1e-9 < interval) return false
        elapsed %= interval
        return true
    }
}
