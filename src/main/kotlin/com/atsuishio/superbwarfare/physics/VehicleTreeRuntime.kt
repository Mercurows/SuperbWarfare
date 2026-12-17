package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.articulation.MultiBodyQueries
import com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType
import com.atsuishio.superbwarfare.physics.tracked.GunMountState
import com.atsuishio.superbwarfare.physics.tracked.TreeImpulseEvent
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.Queue

/**
 * One ground vehicle assembled as a single Core multibody tree.
 *
 * [VehicleBody] drives the tracked and the wheeled runtimes through this contract.
 * Every call belongs to the Level's physics thread.
 */
internal interface VehicleTreeRuntime {
    /** Base collider; its pre/post physics tick hooks frame every solved step. */
    val chassis: MultiBodyCollider

    fun place(center: Vec3, state: RigidState, turretYaw: Float, barrelPitch: Float)

    /** Consume the game-thread command before the step's contacts are generated. */
    fun prepare(input: DriveFrame): Boolean

    /** Runs after each solved step, before the solved state is read. */
    fun afterSolve()

    /** 唤醒休眠中的多体树及其基座碰撞体（例如活动子碰撞箱发生变形或位姿更新时）。 */
    fun wakeUp() {
        chassis.activate(true)
    }

    fun baseMotion(): MultiBodyQueries.PointState

    fun rotation(): Quaternionf

    fun isSupported(): Boolean

    /** True while queued external loads can be applied; only then may the owner drain its queue. */
    val consumesImpulses: Boolean get() = false

    /** Applies and removes queued loads; call before [prepare] in the same step. */
    fun applyImpulses(source: Queue<TreeImpulseEvent>) {}

    /**
     * Servo targets for the next step: turret yaw and barrel pitch, radians.
     * [active] is false when no gunner controls the turret, letting external impacts deflect it cleanly.
     * When [worldAimDir] is non-null and [stabilizerType] != [StabilizerType.NONE], the 60 Hz physics
     * turret servo performs real-time world-to-mount IK and hull angular-velocity gyroscopic stabilization.
     */
    fun aimGuns(
        turretYawRad: Double,
        barrelPitchRad: Double,
        active: Boolean = true,
        worldAimDir: Vec3? = null,
        stabilizerType: StabilizerType = StabilizerType.NONE,
    ) {}

    /** Joint state of the gun mount, or null when this tree has none. */
    fun gunMountState(): GunMountState? = null

    /** True when this tree's gun barrel slides on a recoil joint. */
    val hasRecoilSlide: Boolean get() = false

    /**
     * Running-gear projection of the solved step. The owner fills in the frame,
     * support flag and gun mount before publishing it.
     */
    fun captureRunningGear(
        frame: Long,
        update: Long,
        seconds: Double,
        base: MultiBodyQueries.PointState,
        rotation: Quaternionf,
    ): VehiclePhysicsRenderState

    fun close()
}
