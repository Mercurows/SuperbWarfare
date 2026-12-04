@file:JvmName("CameraTool")

package com.atsuishio.superbwarfare.tools

import com.atsuishio.superbwarfare.entity.OBBEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.Matrix4d
import org.joml.Vector4d

@OnlyIn(Dist.CLIENT)
fun Vector4d.maxZoom(transform: Matrix4d): Vec3 = getMaxZoom(transform, this)

@OnlyIn(Dist.CLIENT)
fun getMaxZoom(transform: Matrix4d, maxCameraPos: Vector4d): Vec3 {
    val vehiclePos = transform.transform(Vector4d(0.0, 0.0, 0.0, 1.0))
    val desired = Vec3(maxCameraPos.x, maxCameraPos.y, maxCameraPos.z)
    val start = Vec3(vehiclePos.x, vehiclePos.y, vehiclePos.z)
    val player = localPlayer ?: return desired
    val vehicle = player.vehicle as? VehicleEntity
    if (vehicle == null) {
        val hit = player.level().clip(
            ClipContext(start, desired, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, player)
        )
        return if (hit.type == HitResult.Type.BLOCK) hit.getLocation() else desired
    }
    return clipCameraCollision(vehicle, start, desired)
}

/**
 * 第三人称相机遮挡裁剪：方块 + 其它实体/OBB + 载具自身 OBB。
 * 从载具枢轴到目标相机位置做射线，返回最近的合法相机位置。
 */
@OnlyIn(Dist.CLIENT)
fun clipCameraCollision(vehicle: VehicleEntity, start: Vec3, desired: Vec3): Vec3 {
    if (desired.distanceToSqr(start) < 1.0E-6) return desired

    // 1. 方块
    val blockHit = vehicle.level().clip(
        ClipContext(start, desired, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, vehicle)
    )
    var target = if (blockHit.type == HitResult.Type.BLOCK) {
        blockHit.getLocation().add(start.vectorTo(desired).normalize().scale(-0.15))
    } else desired

    // 2. 载具自身 OBB：相机若落在任何车体 OBB 内，沿射线推到该 OBB 外并留近裁剪面余量
    if (vehicle is OBBEntity) {
        val dir = start.vectorTo(target)
        val dist = dir.length()
        if (dist > 1.0E-6) {
            val unit = dir.scale(1.0 / dist)
            val far = start.add(unit.scale(dist + 20.0))
            for (obb in vehicle.getOBBs()) {
                if (obb.part == OBB.Part.COLLISION) continue
                if (!obb.contains(target) && !obb.contains(start)) continue
                // 目标相机点或起点在 OBB 内：找射线离开 OBB 的 t
                var lo = if (obb.contains(target)) dist / (dist + 20.0) else 0.0
                var hi = 1.0
                if (obb.contains(far)) continue
                repeat(28) {
                    val mid = (lo + hi) * 0.5
                    if (obb.contains(start.lerp(far, mid))) lo = mid else hi = mid
                }
                val exitDist = start.distanceTo(far) * hi
                if (dist < exitDist + 0.35) {
                    target = start.add(unit.scale(exitDist + 0.35))
                }
            }
            // 推到 OBB 外后可能撞到墙，重新做一次方块裁剪
            val postBlock = vehicle.level().clip(
                ClipContext(start, target, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, vehicle)
            )
            if (postBlock.type == HitResult.Type.BLOCK) {
                target = postBlock.getLocation().add(unit.scale(-0.15))
            }
        }
    }

    // 3. 其它实体（OBB 实体用 OBB，普通实体用 AABB）
    val box = AABB(start, target).inflate(1.0)
    val dir = start.vectorTo(target).normalize()
    var bestT = 1.0
    for (entity in vehicle.level().getEntities(vehicle, box)) {
        if (entity === vehicle || entity.vehicle === vehicle || vehicle.passengers.contains(entity)) continue
        if (entity is OBBEntity && !entity.enableAABB()) {
            for (obb in entity.getOBBs()) {
                if (obb.part == OBB.Part.COLLISION) continue
                val hit = obb.clip(start.toVector3d(), target.toVector3d())
                if (hit.isPresent) {
                    val p = Vec3(hit.get().x, hit.get().y, hit.get().z)
                    val t = start.vectorTo(p).dot(start.vectorTo(target)) / start.distanceToSqr(target)
                    if (t in 1.0E-4..bestT) bestT = t
                }
            }
        } else {
            val hit = entity.boundingBox.inflate(0.1).clip(start, target)
            if (hit.isPresent) {
                val t = start.vectorTo(hit.get()).dot(start.vectorTo(target)) / start.distanceToSqr(target)
                if (t in 1.0E-4..bestT) bestT = t
            }
        }
    }
    if (bestT < 1.0) {
        target = start.lerp(target, (bestT - 0.02).coerceAtLeast(0.0))
    }
    if (!target.x.isFinite() || !target.y.isFinite() || !target.z.isFinite()) return desired
    if (dir.lengthSqr() < 1.0E-8) return desired
    return target
}
