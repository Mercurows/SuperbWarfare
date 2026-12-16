package com.atsuishio.superbwarfare.client.debug

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import kotlin.math.PI

/** Model-space transform used by the vehicle renderer, built from one physics pose. */
internal object VehicleRenderTransform {
    /**
     * Exact rotation order used by [GeoVehicleRenderer.rotateVehicleAxis] without gimbal-lock Euler decomposition:
     * since `Ry(pi)` conjugates both X and Z axes to their negatives (`Rx(a)*Ry(pi) = Ry(pi)*Rx(-a)` and
     * `Rz(b)*Ry(pi) = Ry(pi)*Rz(-b)`), `q * Ry(pi)` equals `Ry(yaw + pi) * Rx(-pitch) * Rz(-roll)` across all SO(3).
     */
    fun modelRotation(rotation: Quaternionf): Quaternionf =
        Quaternionf(rotation).rotateY(PI.toFloat())

    /** Coordinates for a VertexConsumer drawn under the vehicle PoseStack. */
    fun toBakedModel(x: Double, y: Double, z: Double, renderScale: Double): Vector3d =
        Vector3d(-x / renderScale, y / renderScale, -z / renderScale)

    /** Coordinates for a BoneState, whose translation is converted from pixels. */
    fun toBakedModelPixels(x: Double, y: Double, z: Double, renderScale: Double): Vector3d =
        Vector3d(-x * 16.0 / renderScale, y * 16.0 / renderScale, -z * 16.0 / renderScale)

    fun fromPose(entityOrigin: Vec3, rotation: Quaternionf, pivotHeight: Double): Matrix4d =
        Matrix4d()
            .translation(entityOrigin.x, entityOrigin.y + pivotHeight, entityOrigin.z)
            .rotate(rotation)
            .translate(0.0, -pivotHeight, 0.0)

    fun rebasePosition(point: Vector3d, from: Matrix4d, to: Matrix4d): Vector3d =
        Matrix4d(to).transformPosition(Matrix4d(from).invert().transformPosition(Vector3d(point)))

    fun rebaseRotation(rotation: Quaterniond, from: Matrix4d, to: Matrix4d): Quaterniond {
        val fromRotation = from.getNormalizedRotation(Quaterniond())
        val toRotation = to.getNormalizedRotation(Quaterniond())
        return toRotation.mul(fromRotation.invert()).mul(Quaterniond(rotation))
    }
}
