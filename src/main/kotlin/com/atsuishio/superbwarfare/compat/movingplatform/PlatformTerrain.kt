package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.ReadOnlyManifoldPoint
import cn.solarmoon.spark_core.physics.platform.PlatformSurface
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.physics.ground.RampClearance
import com.atsuishio.superbwarfare.physics.ground.RampPath
import com.atsuishio.superbwarfare.physics.terrain.GroundContactDecision
import com.atsuishio.superbwarfare.physics.terrain.GroundContactResponse
import com.atsuishio.superbwarfare.physics.terrain.SupportBottomQuery
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.min

private val UP = Vec3(0.0, 1.0, 0.0)

/** 装置局部坐标不能交给普通世界的撞毁方块收集器。 */
internal fun PlatformSurface.passThrough(point: ReadOnlyManifoldPoint) =
    stateAt(point)?.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH) == true

/** 物理线程对坡道与轮胎使用相同的可穿透方块规则。 */
private fun PlatformSurface.driveTop(cursor: BlockPos.MutableBlockPos, x: Double, y: Int, z: Double): Double {
    val height = collisionTop(x, y, z)
    if (!height.isFinite()) return Double.NaN
    val state = stateAt(cursor.set(floor(x).toInt(), y, floor(z).toInt()))
    return if (state?.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH) == true) Double.NaN else height
}

/** Reject undersides, seams, tall walls and ledges with no headroom. */
private fun PlatformSurface.rise(cursor: BlockPos.MutableBlockPos, hit: Vec3, normal: Vec3, bottom: Double, limit: Double, clearance: Double): Double? {
    if (!bottom.isFinite() || normal.y !in -0.08..0.82 || limit <= 0) return null
    val x = hit.x - normal.x * .06
    val z = hit.z - normal.z * .06
    val layer = floor(hit.y - .015).toInt()
    var height = driveTop(cursor, x, layer, z)
    if (!height.isFinite()) height = driveTop(cursor, x, layer - 1, z)
    if (!height.isFinite() || height < hit.y - .04) height = driveTop(cursor, x, layer + 1, z)
    if (!height.isFinite() || height < hit.y - .04) return null
    val maxRise = min(1.05, limit)
    if (height - bottom !in .025..maxRise) return null
    val near = driveTop(cursor, hit.x + normal.x * .08, floor(height - .045).toInt(), hit.z + normal.z * .08)
    if (near.isFinite() && near >= height - .045) return null
    for (y in floor(height + .001).toInt()..floor(height + clearance - .001).toInt()) {
        val above = driveTop(cursor, x, y, z)
        if (above > height + .001) return null
    }
    return height - bottom
}

internal fun PlatformSurface.scanRamp(cursor: BlockPos.MutableBlockPos, from: Vec3, to: Vec3, reach: Double, speed: Double, stepHeight: Double,
         ground: (Int, Int, Int) -> Double, crests: MutableList<Double>): RampClearance? {
    if (frame.toWorldDirection(UP).y < .70) return null
    val a = frame.toLocal(from)
    val b = frame.toLocal(to)
    val path = RampPath(a.x, a.y, a.z, b.x, b.y, b.z)
    var found = false
    val result = path.scan(reach, speed, stepHeight) { x, y, z ->
        val height = driveTop(cursor, x + .5, y, z + .5)
        if (height.isFinite()) {
            found = true
            height
        } else {
            // Shore to deck: only static terrain is sampled in the world grid.
            val p = frame.toWorld(Vec3(x + .5, y + .5, z + .5))
            val h = ground(floor(p.x).toInt(), floor(p.y).toInt(), floor(p.z).toInt())
            if (h.isFinite()) frame.toLocal(Vec3(p.x, h, p.z)).y else Double.NaN
        }
    } ?: return null
    if (!found) return null
    for (i in path.crests.indices step 3) {
        val p = frame.toWorld(Vec3(path.crests[i], path.crests[i + 1], path.crests[i + 2]))
        crests.add(p.x)
        crests.add(p.y)
        crests.add(p.z)
    }
    return result
}

internal fun PlatformSurface.stepContact(event: PhysicsBodyEvent.Collide.Processed, body: PhysicsRigidBody, normal: Vector3f, radius: Float,
         limit: Float, bottomQuery: SupportBottomQuery?, penetration: Float): GroundContactDecision? {
    val assembly = MovingPlatformCompat.support(body)?.assembly ?: return null
    val direction = assembly.driveDirection
    if (direction.x * normal.x + direction.z * normal.z >= -.15 || event.o1Point.distance > 0f) return null
    val up = frame.toWorldDirection(UP)
    if (up.y < .70) return null
    val n = frame.toLocalDirection(Vec3(normal.x.toDouble(), normal.y.toDouble(), normal.z.toDouble()))
    if (n.y !in -.08..0.82) return null
    val contact = event.o2Point.getPositionWorldDp(assembly.point)
    val hit = Vec3(contact.x, contact.y, contact.z)
    val center = body.getPhysicsLocationDp(assembly.point)
    val hub = Vec3(center.x, center.y, center.z)
    val foot = if (radius > 0) hub.subtract(up.scale(radius.toDouble())) else {
        val y = bottomQuery?.referenceBottomY(body, hit.x.toFloat(), hit.z.toFloat()) ?: return null
        if (!y.isFinite()) return null
        Vec3(hit.x, y.toDouble(), hit.z)
    }
    val rise = rise(assembly.block, frame.toLocal(hit), n, frame.toLocal(foot).y, limit.toDouble(), maxOf(1.0, radius * 2.0))
        ?: return null
    val point = if (radius > 0) foot.lerp(hit, .30) else hit
    return GroundContactDecision(GroundContactResponse.PAD,
        Vector3f(up.x.toFloat(), up.y.toFloat(), up.z.toFloat()),
        Vector3f(point.x.toFloat(), point.y.toFloat(), point.z.toFloat()),
        -min(penetration, rise.toFloat()), clearImpulses = true, zeroRestitution = true,
        zeroFriction = radius == 0f, grounded = radius > 0f)
}
