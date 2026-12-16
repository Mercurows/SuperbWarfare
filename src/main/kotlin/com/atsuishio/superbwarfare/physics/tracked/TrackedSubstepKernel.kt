package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.level.SubstepStamp

/** Shared pre-solver order. Entity callbacks publish input before this runs. */
internal class TrackedSubstepKernel {
    interface Operations {
        fun beginContactWindow()
        fun suspension()
        fun drive()
        fun geometry()
    }

    var lastPrepared: SubstepStamp? = null
        private set

    fun prepare(stamp: SubstepStamp, operations: Operations): Boolean {
        require(stamp.dtSeconds.isFinite() && stamp.dtSeconds > 0.0)
        require(stamp.subdivision in 0 until stamp.subdivisions)
        lastPrepared?.let { previous ->
            if (previous == stamp) return false
            require(stamp.substep > previous.substep) { "Cannot prepare an old or altered native solve" }
        }
        operations.beginContactWindow()
        operations.suspension()
        operations.drive()
        operations.geometry()
        lastPrepared = stamp
        return true
    }
}
