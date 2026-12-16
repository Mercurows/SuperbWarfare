package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import org.joml.Quaternionf

/**
 * A tracked [VehicleTreeRuntime]: the historical D7 material-belt runtime
 * ([TrackedArticulationRuntime]) or the R1 animated-belt runtime ([AnimatedBeltRuntime]).
 */
internal interface TrackedTreeRuntime : VehicleTreeRuntime, TrackedDebugInspectable {
    val spec: TrackedVehicleSpec

    /** Consume the tracked command before the step's contacts are generated. */
    fun prepareDrive(command: TrackedVehicleRuntime.DriveCommand): Boolean

    override fun prepare(input: DriveFrame): Boolean = prepareDrive(input.tracked)

    fun captureRenderState(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): TrackedRenderState

    override fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState {
        val render = captureRenderState(frame, update, seconds, base, rotation)
        return VehiclePhysicsRenderState(wheels = render.wheelStates(), tracked = render)
    }
}
