package com.atsuishio.superbwarfare.entity.vehicle.utils

import org.joml.Quaterniond
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tan

private typealias Obstacle = VehicleCrawlSpace.Obstacle

/** Math-only regression entry point; no Minecraft bootstrap or test framework required. */
fun main() = VehicleCrawlSpaceChecks.run()

private object VehicleCrawlSpaceChecks {
    private val crawlerHalf = Vector3d(0.3, 0.3, 0.3)
    private data class Obstacle(val center: Vector3d, val half: Vector3d, val rotation: Quaterniond)
    private val slopeAngle = Math.toRadians(20.0)
    private fun slope() = Obstacle(Vector3d(0.0, 1.5, 0.0), Vector3d(4.0, 0.2, 2.0),
        Quaterniond().rotateZ(-slopeAngle))

    private fun fraction(start: Vector3d, move: Vector3d, obstacle: Obstacle): Double =
        VehicleCrawlSpace.safeFraction(start, crawlerHalf, move,
            obstacle.center, obstacle.half, obstacle.rotation)

    private fun near(actual: Double, expected: Double, label: String, tolerance: Double = 1e-9) {
        check(actual.isFinite() && abs(actual - expected) <= tolerance) {
            "$label: expected $expected, got $actual"
        }
    }

    private fun at(start: Vector3d, move: Vector3d, fraction: Double) =
        Vector3d(move).mul(fraction).add(start)

    /** Independent static oracle: project actual eight corners, not the sweep's interval formula. */
    private fun overlaps(center: Vector3d, obstacle: Obstacle): Boolean {
        fun corners(center: Vector3d, half: Vector3d, rotation: Quaterniond) =
            (-1..1 step 2).flatMap { x -> (-1..1 step 2).flatMap { y -> (-1..1 step 2).map { z ->
                rotation.transform(Vector3d(half.x * x, half.y * y, half.z * z)).add(center)
            } } }
        val world = listOf(Vector3d(1.0, 0.0, 0.0), Vector3d(0.0, 1.0, 0.0), Vector3d(0.0, 0.0, 1.0))
        val rotated = world.map { obstacle.rotation.transform(Vector3d(it)) }
        val axes = world + rotated + world.flatMap { a -> rotated.map { b -> Vector3d(a).cross(b) } }
        val player = corners(center, crawlerHalf, Quaterniond())
        val vehicle = corners(obstacle.center, obstacle.half, obstacle.rotation)
        return axes.filter { it.lengthSquared() > 1e-16 }.all { axis ->
            val a = player.map { it.dot(axis) }
            val b = vehicle.map { it.dot(axis) }
            a.maxOrNull()!! > b.minOrNull()!! + 1e-10 && b.maxOrNull()!! > a.minOrNull()!! + 1e-10
        }
    }

    private fun blocked(start: Vector3d, move: Vector3d, obstacle: Obstacle, label: String): Double {
        check(!overlaps(start, obstacle)) { "$label: fixture must begin outside penetration" }
        val safe = fraction(start, move, obstacle)
        check(safe.isFinite() && safe > 0.0 && safe < 1.0) { "$label: must stop early, got $safe" }
        repeat(33) { sample ->
            check(!overlaps(at(start, move, safe * sample / 32.0), obstacle)) {
                "$label: accepted path overlaps at sample $sample"
            }
        }
        // The guard leaves a 0.0001-block skin; a further 0.0002 blocks must cross the true boundary.
        check(overlaps(at(start, move, safe + 0.0002 / move.length()), obstacle)) {
            "$label: stopped somewhere other than the actual collision boundary"
        }
        return safe
    }

    private fun descendingUnderside() {
        val obstacle = slope()
        val start = Vector3d(-3.0, 0.3, 0.0)
        val move = Vector3d(6.0, 0.0, 0.0)
        val safe = blocked(start, move, obstacle, "descending underside")
        // Analytic lower-face contact with the crawler's leading upper corner, not an AABB of the roof.
        val contactX = (1.5 - 0.2 / cos(slopeAngle) - 0.6) / tan(slopeAngle) - crawlerHalf.x
        near(safe, (contactX - start.x - 0.0001) / move.x, "sloped lower-face contact")
        check(overlaps(at(start, move, 1.0), obstacle)) { "Unclamped crawl must reproduce penetration" }
    }

    private fun tallGap() {
        val obstacle = slope().let { it.copy(center = Vector3d(it.center).add(0.0, 3.0, 0.0)) }
        val start = Vector3d(-3.0, 0.3, 0.0)
        val move = Vector3d(6.0, 0.0, 0.0)
        near(fraction(start, move, obstacle), 1.0, "safe tall gap")
        repeat(33) { check(!overlaps(at(start, move, it / 32.0), obstacle)) }
    }

    private fun retreat() {
        val obstacle = slope()
        val start = Vector3d(-3.0, 0.3, 0.0)
        val forward = Vector3d(6.0, 0.0, 0.0)
        val stopped = at(start, forward, fraction(start, forward, obstacle))
        near(fraction(stopped, Vector3d(-2.0, 0.0, 0.0), obstacle), 1.0, "backwards from boundary")
        near(fraction(start, Vector3d(-6.0, 0.0, 0.0), obstacle), 1.0, "backwards away from slope")
    }

    private fun parallelMotion() {
        val wall = Obstacle(Vector3d(1.0, 0.3, 0.0), Vector3d(0.2, 2.0, 100.0), Quaterniond())
        near(fraction(Vector3d(0.0, 0.3, 0.0), Vector3d(0.0, 0.0, 50.0), wall), 1.0,
            "parallel wall with clearance")
        near(fraction(Vector3d(0.0, 0.3, 0.0), Vector3d(), wall), 1.0, "stationary separated crawler")
    }

    private fun thinObstacle() {
        val obstacle = Obstacle(Vector3d(123.0, 0.3, 0.0), Vector3d(0.00001, 1.0, 2.0), Quaterniond())
        val start = Vector3d(0.0, 0.3, 0.0)
        val move = Vector3d(1_000_000.0, 0.0, 0.0)
        check(!overlaps(at(start, move, 1.0), obstacle)) { "Endpoint-only checks would miss this obstacle" }
        val safe = blocked(start, move, obstacle, "thin obstacle / million-block move")
        near(safe * move.x, 123.0 - 0.00001 - crawlerHalf.x - 0.0001, "thin obstacle stop distance")
        val shortMove = Vector3d(200.0, 0.0, 0.0)
        near(fraction(start, shortMove, obstacle) * shortMove.x, safe * move.x,
            "skin distance independent of movement length")
    }

    private fun yawAndPitch() {
        for (yaw in listOf(-73.0, 31.0, 90.0)) {
            // Pitch makes the underside descend along local +Z; yaw moves that slope in world X/Z.
            val heading = Quaterniond().rotateY(Math.toRadians(yaw))
            val obstacle = Obstacle(Vector3d(17.0, 1.5, -23.0), Vector3d(2.0, 0.2, 4.0),
                Quaterniond(heading).rotateX(slopeAngle))
            val offset = heading.transform(Vector3d(0.0, 0.0, -3.0))
            val start = Vector3d(obstacle.center.x, 0.3, obstacle.center.z).add(offset)
            val move = heading.transform(Vector3d(0.0, 0.0, 6.0))
            blocked(start, move, obstacle, "yaw=$yaw / pitch=20 underside")
            val shift = Vector3d(30_000_000.0, 70.0, -30_000_000.0)
            near(fraction(Vector3d(start).add(shift), move,
                obstacle.copy(center = Vector3d(obstacle.center).add(shift))), fraction(start, move, obstacle),
                "world translation yaw=$yaw", 1e-8)
        }
    }

    private fun initialPenetrationRemainsCrushResponsibility() {
        val obstacle = Obstacle(Vector3d(0.0, 0.3, 0.0), Vector3d(1.0, 1.0, 1.0), Quaterniond())
        val start = Vector3d(0.0, 0.3, 0.0)
        check(overlaps(start, obstacle)) { "Crush fixture must already penetrate" }
        for (move in listOf(Vector3d(), Vector3d(0.1, 0.0, 0.0), Vector3d(-3.0, 0.0, 0.0))) {
            near(fraction(start, move, obstacle), 1.0, "initial overlap is not a movement veto")
        }
        check(overlaps(at(start, Vector3d(0.1, 0.0, 0.0), 1.0), obstacle)) {
            "Returning fraction=1 must not be interpreted as nonpenetration/damage immunity"
        }
        // This pure helper cannot assert damage application; the existing crush handler still owns it.
    }

    private fun supportAndTangency() {
        val start = Vector3d(0.0, 0.3, 0.0)
        val move = Vector3d(4.0, 0.0, 0.0)
        val floor = Obstacle(Vector3d(0.0, -0.5, 0.0), Vector3d(100.0, 0.5, 100.0), Quaterniond())
        near(fraction(start, move, floor), 1.0, "floor support at crawler bottom")
        val roof = Obstacle(Vector3d(0.0, 1.1, 0.0), Vector3d(100.0, 0.5, 100.0), Quaterniond())
        near(fraction(start, move, roof), 1.0, "roof tangent without penetration")
        val wall = Obstacle(Vector3d(1.3, 0.3, 0.0), Vector3d(1.0, 1.0, 10.0), Quaterniond())
        near(fraction(start, Vector3d(0.0, 0.0, 3.0), wall), 1.0, "side tangent parallel motion")
        near(fraction(start, Vector3d(-1.0, 0.0, 0.0), wall), 1.0, "side tangent retreat")
        near(fraction(start, Vector3d(1.0, 0.0, 0.0), wall), 0.0, "side tangent inward motion")
    }

    private fun repeatedForwardMoves() {
        val obstacle = slope()
        val start = Vector3d(-3.0, 0.3, 0.0)
        val oneShot = at(start, Vector3d(6.0, 0.0, 0.0), fraction(start, Vector3d(6.0, 0.0, 0.0), obstacle))
        val current = Vector3d(start)
        val step = Vector3d(0.17, 0.0, 0.0)
        var firstStop: Vector3d? = null
        var blockedTicks = 0
        repeat(240) { tick ->
            val safe = fraction(current, step, obstacle)
            check(safe.isFinite() && safe in 0.0..1.0) { "Invalid fraction on tick $tick: $safe" }
            current.add(Vector3d(step).mul(safe))
            check(!overlaps(current, obstacle)) { "Repeated crawl penetrated on tick $tick" }
            if (safe < 1.0) {
                blockedTicks++
                val boundary = firstStop
                if (boundary == null) firstStop = Vector3d(current)
                else check(current.distance(boundary) < 1e-9) { "Repeated input crept through stopped boundary" }
            }
        }
        check(blockedTicks > 200) { "Fixture must exercise sustained blocked input" }
        check(current.distance(oneShot) < 1e-9) { "Small steps and one large sweep must stop at the same boundary" }
    }

    private fun upwardMoveAndGravity() {
        val roof = Obstacle(Vector3d(0.0, 1.0, 0.0), Vector3d(10.0, 0.2, 10.0), Quaterniond())
        val start = Vector3d(0.0, 0.3, 0.0)
        val jump = Vector3d(1.0, 0.5, 0.0)
        val safe = fraction(start, jump, roof)
        check(safe in 0.0..0.999)
        val accepted = VehicleCrawlSpace.clippedMovement(jump, safe)
        check(!overlaps(Vector3d(start).add(accepted), roof)) { "Accepted diagonal jump must match the swept path" }
        check(overlaps(Vector3d(start).add(accepted.x, jump.y, accepted.z), roof)) {
            "Preserving full positive Y must reproduce the untested-path penetration bug"
        }
        val falling = VehicleCrawlSpace.clippedMovement(Vector3d(1.0, -0.08, 0.0), 0.0)
        near(falling.y, -0.08, "wall blocking must preserve downward gravity")
        near(falling.x, 0.0, "wall blocking must stop horizontal entry")
    }

    private fun mk42ModelSlope() {
        // Actual obb_turret cube from mk_42.geo.json: origin [-31,42.72,-25.99611],
        // size [62,12.03418,59.99611], pivot [0,62.72,0], rotation [4.3,0,0].
        // Snapshot in blocks, with Bedrock Z reflected and X rotation converted to OBB convention.
        // Isolate this cube: floor/player height is chosen to reproduce its shallow descending gap.
        val angle = Math.toRadians(4.3)
        val rotation = Quaterniond().rotateX(angle)
        val pivot = Vector3d(0.0, 62.72 / 16.0, 0.0)
        val rawCenter = Vector3d(0.0, (42.72 + 12.03418 / 2.0) / 16.0,
            -(-25.99611 + 59.99611 / 2.0) / 16.0)
        val center = rotation.transform(Vector3d(rawCenter).sub(pivot)).add(pivot)
        val half = Vector3d(62.0 / 32.0, 12.03418 / 32.0, 59.99611 / 32.0)
        val obstacle = Obstacle(center, half, rotation)
        val start = Vector3d(center.x, center.y - half.y / cos(angle) - 0.4, center.z - 1.5)
        val move = Vector3d(0.0, 0.0, 3.0)
        val safe = blocked(start, move, obstacle, "actual MK42 4.3-degree turret cube")
        val contactZOffset = 0.1 / tan(angle) - crawlerHalf.z
        near(safe, (contactZOffset + 1.5 - 0.0001) / 3.0, "MK42 shallow underside contact")
    }

    private fun slide(start: Vector3d, move: Vector3d, parts: List<Obstacle>): Vector3d =
        VehicleCrawlSpace.slideMovement(start, crawlerHalf, move,
            parts.map { VehicleCrawlSpace.Obstacle(it.center, it.half, it.rotation) })

    private fun wallSliding() {
        val wall = Obstacle(Vector3d(1.0, 1.0, 0.0), Vector3d(0.2, 2.0, 100.0), Quaterniond())
        val position = Vector3d(0.0, 0.3, 0.0)
        repeat(120) {
            val allowed = slide(position, Vector3d(0.1, 0.0, 0.1), listOf(wall))
            near(allowed.z, 0.1, "diagonal wall slide retains full tangent")
            position.add(allowed)
            check(!overlaps(position, wall)) { "repeated slide penetrated wall" }
        }
        near(position.z, 12.0, "sustained wall sliding")
        check(position.x < 0.5)
        val retreat = slide(position, Vector3d(-0.1, -0.08, 0.2), listOf(wall))
        near(retreat.x, -0.1, "retreat from wall")
        near(retreat.y, -0.08, "slide preserves downward gravity")
        val endWall = Obstacle(Vector3d(0.0, 1.0, 1.0), Vector3d(100.0, 2.0, 0.2), Quaterniond())
        val start = Vector3d(0.0, 0.3, 0.0)
        val corner = Vector3d(start).add(slide(start, Vector3d(2.0, 0.0, 2.0), listOf(wall, endWall)))
        check(!overlaps(corner, wall) && !overlaps(corner, endWall))
        check(corner.x < 0.5 && corner.z < 0.5) { "must re-sweep tangential motion at corners" }
    }

    private fun rotatedWallSliding() {
        for (degrees in listOf(-73.0, 31.0, 90.0)) {
            val rotation = Quaterniond().rotateY(Math.toRadians(degrees))
            val wall = Obstacle(Vector3d(), Vector3d(0.2, 2.0, 100.0), rotation)
            val normal = rotation.transform(Vector3d(-1.0, 0.0, 0.0))
            val tangent = rotation.transform(Vector3d(0.0, 0.0, 1.0))
            val start = Vector3d(normal).add(0.0, 0.3, 0.0)
            val movement = Vector3d(normal).negate().add(tangent)
            val allowed = slide(start, movement, listOf(wall))
            near(allowed.dot(tangent), 1.0, "rotated wall preserves tangent $degrees", 1e-8)
            check(!overlaps(Vector3d(start).add(allowed), wall)) { "rotated slide penetrated at $degrees" }
        }
        val roof = slope()
        val start = Vector3d(-3.0, 0.3, 0.0)
        val allowed = slide(start, Vector3d(6.0, 0.0, 0.5), listOf(roof))
        near(allowed.z, 0.5, "sloped underside retains cross-slope motion")
        check(allowed.x < 6.0 && !overlaps(Vector3d(start).add(allowed), roof))
    }

    fun run() {
        val cases = listOf(
            "descending underside" to ::descendingUnderside,
            "safe tall gap" to ::tallGap,
            "backwards retreat" to ::retreat,
            "parallel / stationary movement" to ::parallelMotion,
            "thin obstacle / huge movement" to ::thinObstacle,
            "combined yaw / pitch" to ::yawAndPitch,
            "initial overlap / crush contract" to ::initialPenetrationRemainsCrushResponsibility,
            "floor support / tangent contact" to ::supportAndTangency,
            "repeated forward boundary" to ::repeatedForwardMoves,
            "actual MK42 slope" to ::mk42ModelSlope,
            "upward movement / downward gravity" to ::upwardMoveAndGravity,
            "sustained diagonal wall sliding / corner / retreat" to ::wallSliding,
            "rotated wall / sloped underside sliding" to ::rotatedWallSliding,
        )
        for ((name, test) in cases) {
            test()
            println("PASS: $name")
        }
        println("VehicleCrawlSpace: ${cases.size} standalone regression cases passed.")
    }
}
