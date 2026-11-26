package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer
import com.atsuishio.superbwarfare.data.vehicle.subdata.CameraBone
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import org.joml.Vector3f
import org.joml.Vector4d
import java.lang.Math

@OnlyIn(Dist.CLIENT)
object VehicleCameraBoneUtils {
    private val warnedMissingBones = HashSet<String>()

    internal class BoneAnchor(val transform: Matrix4f, val pivot: Vector3f)

    fun getCameraPosition(vehicle: VehicleEntity, partialTicks: Float, zoom: Boolean, seatIndex: Int): Vec3? =
        VehicleBoneCamera.resolve(vehicle, seatIndex, partialTicks, zoom)?.position

    fun getCameraDirection(vehicle: VehicleEntity, partialTicks: Float, zoom: Boolean, seatIndex: Int): Vec3? {
        val orientation = VehicleBoneCamera.resolve(vehicle, seatIndex, partialTicks, zoom)?.orientation ?: return null
        val forward = orientation.transform(Vector3f(0f, 0f, -1f))
        return Vec3(forward.x.toDouble(), forward.y.toDouble(), forward.z.toDouble())
    }

    internal fun getBoneNames(cameraBone: CameraBone, zoom: Boolean): List<String> {
        val zoomBone = cameraBone.zoomBone
        return if (zoom && !zoomBone.isNullOrBlank() && zoomBone != cameraBone.bone) {
            listOf(zoomBone, cameraBone.bone)
        } else {
            listOf(cameraBone.bone)
        }
    }

    internal fun getMainModelInstance(vehicle: VehicleEntity): VehicleModelInstance? {
        val entries = vehicle.getModelEntries()
        return (entries.firstOrNull { !it.isLOD() } ?: entries.firstOrNull())?.instance
    }

    internal fun resolveBoneAnchor(instance: VehicleModelInstance, boneNames: List<String>): BoneAnchor? {
        for (name in boneNames) {
            val bone = instance.getBone(name) ?: continue
            val definition = bone.definition()
            return BoneAnchor(
                instance.getGlobalTransform(bone.index()),
                Vector3f(definition.pivotX(), definition.pivotY(), definition.pivotZ())
            )
        }
        return null
    }

    internal fun resolveBoneRotation(instance: VehicleModelInstance, boneName: String): Matrix4f? {
        val bone = instance.getBone(boneName)
        if (bone != null) {
            return instance.getGlobalTransform(bone.index())
        }
        return instance.getQueryTransform(boneName)
    }

    private fun bonePositionToWorld(
        vehicle: VehicleEntity,
        partialTicks: Float,
        anchor: BoneAnchor
    ): Vec3 {
        val modelPosition = anchor.transform.transformPosition(Vector3f(anchor.pivot))
        return transformModelPosition(vehicle, partialTicks, modelPosition)
    }

    private fun boneDirectionToWorld(
        vehicle: VehicleEntity,
        partialTicks: Float,
        rotationSource: Matrix4f
    ): Vec3? {
        val modelDirection = rotationSource.transformDirection(Vector3f(0f, 0f, -1f))
        if (modelDirection.lengthSquared() < 1.0E-12f) return null

        val worldDirection = getModelToWorldTransform(vehicle, partialTicks).transformDirection(
            Vector3d(modelDirection.x.toDouble(), modelDirection.y.toDouble(), modelDirection.z.toDouble())
        )
        return Vec3(worldDirection.x, worldDirection.y, worldDirection.z).normalize()
    }

    private fun transformModelPosition(vehicle: VehicleEntity, partialTicks: Float, modelPosition: Vector3f): Vec3 {
        val worldPosition = getModelToWorldTransform(vehicle, partialTicks).transform(
            Vector4d(
                modelPosition.x.toDouble(),
                modelPosition.y.toDouble(),
                modelPosition.z.toDouble(),
                1.0
            )
        )
        return Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
    }

    private fun getModelToWorldTransform(vehicle: VehicleEntity, partialTicks: Float): Matrix4d {
        val transform = Matrix4d()

        transform.translate(
            Mth.lerp(partialTicks.toDouble(), vehicle.xo, vehicle.x),
            Mth.lerp(partialTicks.toDouble(), vehicle.yo, vehicle.y),
            Mth.lerp(partialTicks.toDouble(), vehicle.zo, vehicle.z)
        )

        val root = vehicle.rotateOffsetHeight
        transform.translate(0.0, root, 0.0)
        if (vehicle.usesQuaternionBody()) {
            // 四元数载具：模型旋转 = bodyQuat * Ry(π)，再叠加 fakePitch/fakeRoll（模型局部）
            val q = Quaternionf(vehicle.getBodyRotation(partialTicks))
                .mul(Quaternionf().rotationY(Math.PI.toFloat()))
            val fakePitch = Mth.lerp(partialTicks, vehicle.fakePitchO, vehicle.fakePitch)
            val fakeRoll = Mth.lerp(partialTicks, vehicle.fakeRollO, vehicle.fakeRoll)
            val rollDeg = vehicle.getRoll(partialTicks)
            q.rotateZ(rollDeg * Mth.DEG_TO_RAD)
                .rotateX(-fakePitch * Mth.DEG_TO_RAD)
                .rotateZ(-(rollDeg + fakeRoll) * Mth.DEG_TO_RAD)
            transform.rotate(Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()))
        } else {
            transform.rotateY(
                Math.toRadians((-Mth.lerp(partialTicks, vehicle.yRotO, vehicle.yRot) + 180.0f).toDouble())
            )
            transform.rotateX(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.xRotO + vehicle.fakePitchO,
                        vehicle.xRot + vehicle.fakePitch
                    ).toDouble()
                )
            )
            transform.rotateZ(
                Math.toRadians(
                    -Mth.lerp(
                        partialTicks,
                        vehicle.prevRoll + vehicle.fakeRollO,
                        vehicle.roll + vehicle.fakeRoll
                    ).toDouble()
                )
            )
        }
        transform.translate(0.0, -root, 0.0)

        val scale = getRenderScale(vehicle).toDouble()
        transform.scale(scale, scale, scale)

        return transform
    }

    private fun getRenderScale(vehicle: VehicleEntity): Float {
        val renderer = mc.entityRenderDispatcher.getRenderer(vehicle)
        return if (renderer is GeoVehicleRenderer<*>) renderer.renderScale() else 1f
    }

    internal fun warnMissingBone(vehicle: VehicleEntity, boneName: String) {
        if (warnedMissingBones.add("${vehicle.type.descriptionId}/$boneName")) {
            Mod.LOGGER.warn("[CameraBone] 载具 {} 缺少摄像机骨骼 {}，使用座位的备用视角", vehicle.type.descriptionId, boneName)
        }
    }
}
