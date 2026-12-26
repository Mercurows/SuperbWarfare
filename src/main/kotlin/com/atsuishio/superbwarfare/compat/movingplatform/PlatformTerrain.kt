package com.atsuishio.superbwarfare.compat.movingplatform

import com.atsuishio.superbwarfare.physics.ground.RampClearance
import com.atsuishio.superbwarfare.physics.ground.RampPath
import com.atsuishio.superbwarfare.physics.terrain.GroundContactDecision
import com.atsuishio.superbwarfare.physics.terrain.GroundContactResponse
import com.atsuishio.superbwarfare.physics.terrain.SupportBottomQuery
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.min

/** Local geometry of one platform, restricted to sections currently present in the solver. */
internal class PlatformTerrain(val key: PlatformKey) {
    private val sections = HashMap<Long, CollisionSection>()

    fun add(section: CollisionSection) {
        val r = section.region
        sections[index(r.x, r.y, r.z)] = section
    }

    // Shipyard coordinates must not be packed into a BlockPos after conversion to float.
    private fun index(x: Int, y: Int, z: Int) =
        (x.toLong() shl 42) or ((z.toLong() and 0x3fffff) shl 20) or (y.toLong() and 0xfffff)

    /** Highest solid surface within one block layer, including partial voxel boxes. */
    fun top(x: Double, y: Int, z: Double): Double {
        val cx = floor(x / 16).toInt()
        val cz = floor(z / 16).toInt()
        val section = sections[index(cx, y shr 4, cz)] ?: return Double.NaN
        val center = section.region.center
        val dx = x - center.x
        val dz = z - center.z
        val dy = y - center.y
        var highest = Double.NEGATIVE_INFINITY
        for (box in section.boxes) {
            if (dx < box.minX || dx >= box.maxX || dz < box.minZ || dz >= box.maxZ ||
                box.minY >= dy + 1 || box.maxY <= dy) continue
            highest = maxOf(highest, box.maxY + center.y)
        }
        return if (highest.isFinite()) highest else Double.NaN
    }

    /** Reject undersides, seams, tall walls and ledges with no headroom. */
    fun rise(hit: Vec3, normal: Vec3, bottom: Double, limit: Double, clearance: Double): Double? {
        if (!bottom.isFinite() || normal.y !in -0.08..0.82 || limit <= 0) return null
        val x = hit.x - normal.x * .06
        val z = hit.z - normal.z * .06
        val layer = floor(hit.y - .015).toInt()
        var height = top(x, layer, z)
        if (!height.isFinite()) height = top(x, layer + 1, z)
        if (!height.isFinite() || height < hit.y - .04) return null
        val maxRise = min(1.05, limit)
        if (height - bottom !in .025..maxRise) return null
        val near = top(hit.x + normal.x * .08, floor(height - .045).toInt(), hit.z + normal.z * .08)
        if (near.isFinite() && near >= height - .045) return null
        for (y in floor(height + .001).toInt()..floor(height + clearance - .001).toInt()) {
            val above = top(x, y, z)
            if (above > height + .001) return null
        }
        return height - bottom
    }

    fun scan(frame: PlatformFrame, from: Vec3, to: Vec3, reach: Double, speed: Double, stepHeight: Double,
             ground: (Int, Int, Int) -> Double, crests: MutableList<Double>): RampClearance? {
        val a = frame.local(from)
        val b = frame.local(to)
        val path = RampPath(a.x, a.y, a.z, b.x, b.y, b.z)
        var found = false
        val result = path.scan(reach, speed, stepHeight) { x, y, z ->
            val height = top(x + .5, y, z + .5)
            if (height.isFinite()) {
                found = true
                height
            } else {
                // Shore to deck: only static terrain is sampled in the world grid.
                val p = frame.world(Vec3(x + .5, y + .5, z + .5))
                val h = ground(floor(p.x).toInt(), floor(p.y).toInt(), floor(p.z).toInt())
                if (h.isFinite()) frame.local(Vec3(p.x, h, p.z)).y else Double.NaN
            }
        } ?: return null
        if (!found) return null
        for (i in path.crests.indices step 3) {
            val p = frame.world(Vec3(path.crests[i], path.crests[i + 1], path.crests[i + 2]))
            crests.add(p.x)
            crests.add(p.y)
            crests.add(p.z)
        }
        return result
    }

    fun step(frame: PlatformFrame, body: PhysicsRigidBody, hit: Vec3, normal: Vector3f, radius: Float,
             limit: Float, bottomQuery: SupportBottomQuery?, penetration: Float): GroundContactDecision? {
        val up = frame.rotation.rotate(Vec3(0.0, 1.0, 0.0))
        if (up.y < .70) return null
        val n = frame.rotation.inverse(Vec3(normal.x.toDouble(), normal.y.toDouble(), normal.z.toDouble()))
        if (n.y !in -.08..0.82) return null
        val center = body.getPhysicsLocationDp(Vec3d())
        val hub = Vec3(center.x, center.y, center.z)
        val foot = if (radius > 0) hub.subtract(up.scale(radius.toDouble())) else {
            val y = bottomQuery?.referenceBottomY(body, hit.x.toFloat(), hit.z.toFloat()) ?: return null
            if (!y.isFinite()) return null
            Vec3(hit.x, y.toDouble(), hit.z)
        }
        val rise = rise(frame.local(hit), n, frame.local(foot).y, limit.toDouble(), maxOf(1.0, radius * 2.0))
            ?: return null
        val point = if (radius > 0) foot.lerp(hit, .30) else hit
        return GroundContactDecision(GroundContactResponse.PAD,
            Vector3f(up.x.toFloat(), up.y.toFloat(), up.z.toFloat()),
            Vector3f(point.x.toFloat(), point.y.toFloat(), point.z.toFloat()),
            -min(penetration, rise.toFloat()), clearImpulses = true, zeroRestitution = true,
            zeroFriction = radius == 0f, grounded = radius > 0f)
    }
}
