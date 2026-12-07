package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.tools.camelToSnake
import com.atsuishio.superbwarfare.client.model.entity.ClientVehicleSkeletonResources
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.resource.model.ServerVehicleModelResources
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import net.minecraft.world.entity.EntityType
import net.minecraft.world.phys.Vec3
import net.minecraft.util.Mth
import org.joml.Matrix4d
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d

/** Per-entity gameplay skeleton. Neither a renderer nor a client-supplied muzzle transform is trusted. */
class VehicleBoneRuntime(private val vehicle: VehicleEntity) {
    private var generation = Long.MIN_VALUE
    private var skeleton: VehicleSkeleton? = null
    private var renderScale = 1f
    private val fireTimes = hashMapOf<String, Float>()
    private val warned = hashSetOf<String>()

    private fun ensureLoaded(): VehicleSkeleton? {
        val current = if (vehicle.level().isClientSide) ClientVehicleSkeletonResources.generation
            else ServerVehicleModelResources.generation
        if (current == generation) return skeleton
        generation = current
        fireTimes.clear()
        warned.clear()
        skeleton = null
        try {
            val loaded = if (vehicle.level().isClientSide) {
                ClientVehicleSkeletonResources.get(VehicleResource.getDefault(vehicle))
            } else {
                ServerVehicleModelResources.get(EntityType.getKey(vehicle.type))
            } ?: return null
            require(loaded.renderScale.isFinite() && loaded.renderScale > 0f) { "Invalid model render scale" }
            renderScale = loaded.renderScale
            skeleton = try {
                VehicleSkeleton(loaded.geometry, loaded.animation)
            } catch (e: IllegalArgumentException) {
                if (loaded.animation == null) throw e
                // Unsupported animation must not disable perfectly usable static/turret markers.
                Mod.LOGGER.warn("Gameplay animation unsupported for {}; using bind pose and turrets", vehicle.type.descriptionId, e)
                VehicleSkeleton(loaded.geometry, null)
            }
        } catch (e: Exception) {
            Mod.LOGGER.error("Failed to build gameplay skeleton for {}", vehicle.type.descriptionId, e)
        }
        return skeleton
    }

    /** Evaluate even without a renderer/player nearby; game time, not wall time, drives the pose. */
    fun tick() { pose(1f) }

    private fun pose(partialTick: Float): VehicleSkeleton? {
        val model = ensureLoaded() ?: return null
        try {
            model.pose(age(partialTick), fireTimes)
            val shipYaw = vehicle.vehicle?.let {
                if (ValkyrienSkiesCompat.hasMod()) ValkyrienSkiesCompat.getShipYaw(it) else null
            } ?: 0f
            for (turret in vehicle.turrets) {
                model.rotateYaw(turret.def.yawBone, (Mth.lerp(partialTick, turret.yawO, turret.yaw) + shipYaw) * Mth.DEG_TO_RAD)
                model.rotatePitch(turret.def.pitchBone,
                    Mth.clamp(-Mth.lerp(partialTick, turret.pitchO, turret.pitch), turret.renderMinPitch, turret.renderMaxPitch) * Mth.DEG_TO_RAD)
            }
            return model
        } catch (e: Exception) {
            Mod.LOGGER.error("Gameplay skeleton evaluation failed for {}; disabling until resource reload", vehicle.type.descriptionId, e)
            skeleton = null
            return null
        }
    }

    private fun age(partialTick: Float) = (vehicle.tickCount.toFloat() + partialTick - 1f).coerceAtLeast(0f) / 20f

    fun fire(weaponName: String, index: Int) {
        ensureLoaded() ?: return
        val name = weaponName.camelToSnake()
        val key = if (index == 0) name else "$name#$index"
        fireTimes[key] = age(1f)
    }

    /** World-space anchor: origin at the bone pivot, local -Z as its default forward axis. */
    fun transform(name: String, partialTick: Float): Matrix4d? {
        if (name.isBlank()) return null
        val anchor = pose(partialTick)?.anchor(name)
        if (anchor == null || !anchor.isFinite) {
            if (warned.add(name)) Mod.LOGGER.warn("Vehicle {} has no gameplay bone {}; using position fallback", vehicle.type.descriptionId, name)
            return null
        }
        return modelToWorld(vehicle, partialTick, renderScale).mul(anchor)
    }

    fun shotTransform(data: GunData, partialTick: Float): Matrix4d? {
        val config = data.get(GunProp.SHOOT_POS)
        val name = config.boneAt(data.fireIndex.get(), data.ammo.get()) ?: return null
        return transform(name, partialTick)
    }

    fun position(name: String, partialTick: Float): Vec3? {
        val p = transform(name, partialTick)?.transformPosition(Vector3d()) ?: return null
        return Vec3(p.x, p.y, p.z)
    }

    fun shotPosition(data: GunData, partialTick: Float): Vec3? {
        val config = data.get(GunProp.SHOOT_POS)
        val name = config.boneAt(data.fireIndex.get(), data.ammo.get()) ?: return null
        return position(name, partialTick)
    }

    fun shotDirection(data: GunData, partialTick: Float): Vec3? {
        val d = shotTransform(data, partialTick)?.transformDirection(Vector3d(0.0, 0.0, -1.0)) ?: return null
        if (!d.isFinite || d.lengthSquared() < 1e-12) return null
        return Vec3(d.x, d.y, d.z).normalize()
    }

    companion object {
        /** Same model axes/pivot/body rotation as the bone-camera renderer; no render classes involved. */
        @JvmStatic
        fun modelToWorld(vehicle: VehicleEntity, partialTick: Float, scale: Float): Matrix4d {
            val transform = Matrix4d().translate(
                Mth.lerp(partialTick.toDouble(), vehicle.xo, vehicle.x),
                Mth.lerp(partialTick.toDouble(), vehicle.yo, vehicle.y),
                Mth.lerp(partialTick.toDouble(), vehicle.zo, vehicle.z))
            val root = vehicle.rotateOffsetHeight
            transform.translate(0.0, root, 0.0)
            if (vehicle.usesQuaternionBody()) {
                val q = Quaternionf(vehicle.getBodyRotation(partialTick)).mul(Quaternionf().rotationY(Math.PI.toFloat()))
                val fakePitch = Mth.lerp(partialTick, vehicle.fakePitchO, vehicle.fakePitch)
                val fakeRoll = Mth.lerp(partialTick, vehicle.fakeRollO, vehicle.fakeRoll)
                val roll = vehicle.getRoll(partialTick)
                q.rotateZ(roll * Mth.DEG_TO_RAD).rotateX(-fakePitch * Mth.DEG_TO_RAD)
                    .rotateZ(-(roll + fakeRoll) * Mth.DEG_TO_RAD)
                transform.rotate(Quaterniond(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble()))
            } else {
                transform.rotateY(Math.toRadians((-Mth.lerp(partialTick, vehicle.yRotO, vehicle.yRot) + 180f).toDouble()))
                transform.rotateX(Math.toRadians(-Mth.lerp(partialTick, vehicle.xRotO + vehicle.fakePitchO, vehicle.xRot + vehicle.fakePitch).toDouble()))
                transform.rotateZ(Math.toRadians(-Mth.lerp(partialTick, vehicle.prevRoll + vehicle.fakeRollO, vehicle.roll + vehicle.fakeRoll).toDouble()))
            }
            return transform.translate(0.0, -root, 0.0).scale(scale.toDouble())
        }
    }
}
