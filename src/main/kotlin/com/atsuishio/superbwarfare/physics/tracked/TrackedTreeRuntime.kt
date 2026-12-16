package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.physics.DriveFrame
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehicleTreeRuntime
import org.joml.Quaternionf

/** 履带载具物理驱动输入指令。 */
data class TrackedDriveCommand(
    /** -1 倒车 .. +1 前进。 */
    val throttle: Float = 0f,
    /** -1 左转 .. +1 右转，与载具实体转向输入一致。 */
    val steer: Float = 0f,
    /** 是否处于主动制动状态。 */
    val brake: Boolean = false,
    /** 是否有驾驶员操作；false 时惰行。 */
    val powered: Boolean = false,
) {
    companion object {
        val COAST = TrackedDriveCommand()
    }
}

/** 履带多体运行时接口（由 [AnimatedBeltRuntime] 实现）。 */
internal interface TrackedTreeRuntime : VehicleTreeRuntime, TrackedDebugInspectable {
    val spec: TrackedVehicleSpec

    /** 在物理步接触生成前消费履带驱动指令。 */
    fun prepareDrive(command: TrackedDriveCommand): Boolean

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
