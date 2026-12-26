package com.atsuishio.superbwarfare.physics.towing

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.finite
import com.atsuishio.superbwarfare.physics.rotate
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import java.util.concurrent.ConcurrentHashMap

internal data class TowAnchor(val local: Vec3 = Vec3.ZERO, val preset: String = "") {
    fun world(e: Entity, partial: Float = 1f): Vec3 {
        if (e !is VehicleEntity) return e.boundingBox.center
        VehiclePhysics.rootSample(e)?.let { return it.position.add(it.rotation.rotate(local)) }
        return transform(e.getVehicleTransform(partial), local)
    }

    fun save() = CompoundTag().also {
        it.putDouble("X", local.x)
        it.putDouble("Y", local.y)
        it.putDouble("Z", local.z)
        it.putString("Preset", preset)
    }

    companion object {
        val CENTER = TowAnchor()
        private val warned = ConcurrentHashMap.newKeySet<String>()
        fun read(tag: CompoundTag): TowAnchor? {
            if (!tag.contains("X") || !tag.contains("Y") || !tag.contains("Z")) return null
            val q = Vec3(tag.getDouble("X"), tag.getDouble("Y"), tag.getDouble("Z"))
            return if (q.finite()) TowAnchor(q, tag.getString("Preset")) else null
        }

        fun length(distance: Double) = distance.coerceAtLeast(VehicleConfig.TOW_PULL_DISTANCE.get().toDouble())
            .coerceAtMost(VehicleConfig.TOW_MAX_DISTANCE.get().toDouble())

        private fun transform(matrix: Matrix4d, q: Vec3): Vec3 {
            val v = matrix.transformPosition(Vector3d(q.x, q.y, q.z))
            return Vec3(v.x, v.y, v.z)
        }

        fun select(player: Player, target: Entity, partial: Float = 1f): TowAnchor? {
            val start = player.getEyePosition(partial)
            val reach = player.entityReach
            val end = start.add(player.getViewVector(partial).scale(reach))
            if (target !is VehicleEntity) {
                val box = target.boundingBox.inflate(target.pickRadius.toDouble())
                val hit = if (box.contains(start)) start else box.clip(start, end).orElse(null) ?: return null
                return if (visible(player, start, hit)) CENTER else null
            }
            return surface(target, start, end, player, partial)
        }

        private fun visible(player: Player, start: Vec3, hit: Vec3): Boolean {
            val result = player.level().clip(ClipContext(start, hit, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player))
            return result.type == HitResult.Type.MISS || result.location.distanceToSqr(hit) < 1e-6
        }

        fun migrate(vehicle: VehicleEntity, other: Entity): TowAnchor? {
            val center = VehiclePhysics.readyBody(vehicle)?.towRayCenter()
                ?: vehicle.getOBBs().filter(::onHull).maxByOrNull { it.extents.lengthSquared() }
                    ?.let { OBB.vector3dToVec3(it.center) }
                ?: vehicle.boundingBox.center
            val axis = other.boundingBox.center.subtract(center).normalize()
            val radius = vehicle.boundingBox.size * 3 + 16
            val dir = if (axis.lengthSqr() < 0.1) Vec3(0.0, 0.0, 1.0) else axis
            return surface(vehicle, center.add(dir.scale(radius)), center.subtract(dir.scale(radius)), null, 1f)
        }

        private fun onHull(box: OBB) = box.turretId == null && box.part != OBB.Part.TURRET &&
            box.part != OBB.Part.WHEEL_LEFT && box.part != OBB.Part.WHEEL_RIGHT && box.part != OBB.Part.INTERACTIVE

        private fun surface(v: VehicleEntity, start: Vec3, end: Vec3, player: Player?, partial: Float): TowAnchor? {
            val body = VehiclePhysics.readyBody(v)
            val pose = body?.currentSample
            val root = if (pose != null) Matrix4d().translation(pose.position.x, pose.position.y,
                pose.position.z).rotate(pose.rotation) else v.getVehicleTransform(partial)
            val boxes = v.getOBBs()
            val hit = when {
                body != null && pose != null -> body.clipHull(start, end, pose)
                boxes.isEmpty() -> v.boundingBox.clip(start, end).orElse(null)
                else -> boxes.asSequence().filter(::onHull).mapNotNull { OBB.rayIntersect(it, start, end) }
                    .minByOrNull { it.distanceToSqr(start) }
            } ?: return null
            if (!hit.finite() || hit.distanceToSqr(start) > start.distanceToSqr(end) + 1e-5 ||
                player != null && !visible(player, start, hit)) return null
            val q = transform(Matrix4d(root).invert(), hit)
            if (!q.finite()) return null
            val free = TowAnchor(q)
            val points = v.computed().towPoints
            if (points.isEmpty() || player?.isSprinting == true) return free
            var best = free
            var nearest = Double.POSITIVE_INFINITY
            val ids = hashSetOf<String>()
            for (point in points) {
                val coords = point.position
                if (point.id.isBlank() || !ids.add(point.id) || point.radius !in 0.01..2.0 ||
                    coords.size != 3 || !coords.all { it.isFinite() }) {
                    if (warned.add(v.type.toString())) Mod.LOGGER.warn("Invalid TowPoints for {}", v.type)
                    continue
                }
                val p = Vec3(coords[0], coords[1], coords[2])
                val distance = p.distanceToSqr(q)
                if (distance > point.radius * point.radius || distance > nearest ||
                    (distance == nearest && point.id >= best.preset)) continue
                val candidate = transform(root, p)
                if (player != null && (!visible(player, start, candidate) ||
                    candidate.distanceToSqr(start) > start.distanceToSqr(end))) continue
                val obstruction = if (body != null && pose != null) body.clipHull(start, candidate, pose)
                    else boxes.mapNotNull { OBB.rayIntersect(it, start, candidate) }.minByOrNull { it.distanceToSqr(start) }
                if (obstruction != null && obstruction.distanceTo(start) + 0.15 < candidate.distanceTo(start)) continue
                best = TowAnchor(p, point.id)
                nearest = distance
            }
            return best
        }
    }
}
