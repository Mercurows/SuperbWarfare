package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.compat.aeronautics.AeronauticsCompat
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.terrain.GroundContactDecision
import com.atsuishio.superbwarfare.physics.terrain.SupportBottomQuery
import com.atsuishio.superbwarfare.tools.CustomExplosion
import com.atsuishio.superbwarfare.tools.OBB
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import java.util.function.Predicate

/**
 * Shared call sites across Minecraft versions. Only this adapter selects the branch's implementation.
 * Positions include translation, directions do not. Unmanaged inputs pass through unchanged.
 */
object MovingPlatformCompat {
    @Volatile
    private var runtime: PlatformRuntime? = null

    @Synchronized
    internal fun initialize() {
        if (runtime == null) runtime = AeronauticsCompat.initialize()
    }

    internal fun terrainReady(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody, radius: Double): Boolean =
        runtime?.terrainReady(level, physics, session, radius) ?: true

    internal fun attach(level: ServerLevel, physics: PhysicsLevel, session: VehicleBody,
                        parts: List<PhysicsRigidBody>, radius: Double) {
        runtime?.attach(level, physics, session, parts, radius)
    }

    internal fun detach(level: ServerLevel?, session: VehicleBody) {
        val active = runtime ?: return
        val manager = active.worlds[level ?: return] ?: return
        manager.detach(session)
        active.retire(level, manager)
    }

    internal fun register(part: BodySupport, manager: PlatformWorld) {
        runtime?.supports?.put(part.body, part)
        runtime?.managers?.put(part.body, manager)
    }

    internal fun unregister(part: BodySupport) {
        runtime?.supports?.remove(part.body)
        runtime?.managers?.remove(part.body)
    }

    internal fun afterSolve(hull: PhysicsRigidBody) = runtime?.managers?.get(hull)?.afterSolve()
    internal fun support(body: PhysicsRigidBody) = runtime?.supports?.get(body)
    internal fun isProxy(other: com.jme3.bullet.collision.PhysicsCollisionObject) = runtime != null && other is DeckBody

    internal fun drive(hull: PhysicsRigidBody, forward: Vector3d, throttle: Double, supported: Boolean) {
        val assembly = support(hull)?.assembly ?: return
        assembly.driveDirection = if (supported && kotlin.math.abs(throttle) > 0.01)
            Vec3(forward.x, forward.y, forward.z).scale(kotlin.math.sign(throttle)) else Vec3.ZERO
    }

    internal fun stepContact(body: PhysicsRigidBody, event: PhysicsBodyEvent.Collide.Processed,
                             normal: Vector3f, radius: Float, limit: Float, bottom: SupportBottomQuery?,
                             penetration: Float): GroundContactDecision? {
        val proxy = event.o2 as? DeckBody ?: return null
        val direction = support(body)?.assembly?.driveDirection ?: return null
        if (direction.x * normal.x + direction.z * normal.z >= -.15 || event.o1Point.distance > 0f) return null
        val hit = event.o2Point.getPositionWorldDp(Vec3d())
        return proxy.manager.surface(proxy.pose.key)?.step(proxy.pose, body, Vec3(hit.x, hit.y, hit.z),
            normal, radius, limit, bottom, penetration)
    }

    internal fun ramp(body: PhysicsRigidBody, start: Vec3d, end: Vec3d, a: Float, b: Float,
                      reach: Double, speed: Double, stepHeight: Double, ground: (Int, Int, Int) -> Double,
                      crests: MutableList<Double>) = runtime?.managers?.get(body)?.scan(
        Vec3(start.x, start.y - a, start.z), Vec3(end.x, end.y - b, end.z), reach, speed, stepHeight, ground, crests)

    internal fun grounded(body: PhysicsRigidBody, fallback: Boolean): Boolean {
        val support = support(body) ?: return fallback
        return if (support.platformContact) support.supported else fallback
    }

    internal fun relativeLinear(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        body.getLinearVelocityDp(result)
        val v = support(body)?.velocity() ?: return result
        return result.set(result.x - v.x, result.y - v.y, result.z - v.z)
    }

    internal fun relativeAngular(body: PhysicsRigidBody, result: Vec3d): Vec3d {
        body.getAngularVelocityDp(result)
        val w = support(body)?.angular() ?: return result
        return result.set(result.x - w.x, result.y - w.y, result.z - w.z)
    }

    /** Apply the difference between the common reference twist and this wheel's own surface. */
    internal fun rollingOffset(body: PhysicsRigidBody, forward: Vector3d): Double {
        val part = support(body) ?: return 0.0
        if (!part.supported || part.assembly.total.deckImpulseNs == 0.0) return 0.0
        val delta = part.assembly.parts.first().velocity(body).subtract(part.velocity())
        return delta.x * forward.x + delta.y * forward.y + delta.z * forward.z
    }

    @JvmStatic
    fun toWorldSpace(level: Level, pos: Vec3): Vec3 = AeronauticsCompat.toWorldPos(level, pos, pos)

    internal fun renderBlockBounds(level: Level, pos: BlockPos, bounds: AABB): OBB? =
        AeronauticsCompat.renderBlockBounds(level, pos, bounds)

    @JvmStatic
    fun toWorldSpace(entity: Entity): Vec3 = toWorldPos(entity.position(), entity)

    /** Transform an interpolated point using the entity's platform. */
    @JvmStatic
    fun toWorldPos(pos: Vec3, entity: Entity): Vec3 =
        AeronauticsCompat.toWorldPos(entity.level(), entity.position(), pos)

    @JvmStatic
    fun toWorldDirection(level: Level, pos: Vec3, direction: Vec3): Vec3 =
        AeronauticsCompat.toWorldDirection(level, pos, direction)

    @JvmStatic
    fun toWorldDirection(entity: Entity, direction: Vec3): Vec3 =
        toWorldDirection(entity.level(), entity.position(), direction)

    /** Degrees, or null if no platform owns the position or entity. */
    @JvmStatic
    fun platformYaw(level: Level, pos: Vec3): Double? = AeronauticsCompat.platformYaw(level, pos)

    @JvmStatic
    fun platformYaw(entity: Entity): Float? = platformYaw(entity.level(), entity.position())?.toFloat()

    /** Nearest platform block hit in world coordinates. Vanilla hit selection stays with the caller. */
    @JvmStatic
    fun rayTraceBlocks(
        level: Level, from: Vec3, to: Vec3, ignore: Predicate<BlockState>
    ): Pair<Vec3, BlockPos>? = AeronauticsCompat.rayTraceBlocks(level, from, to, ignore)?.let { it.location to it.blockPos }

    class MuzzleLightFrame(val eye: Vec3, val muzzle: Vec3, val direction: Vec3)

    @JvmStatic
    fun muzzleLightFrame(holder: Entity, eye: Vec3, muzzle: Vec3, direction: Vec3): MuzzleLightFrame? =
        AeronauticsCompat.muzzleLightFrame(holder, eye, muzzle, direction)

    @JvmStatic
    fun muzzleLightPointToWorld(holder: Entity, point: Vec3): Vec3? =
        AeronauticsCompat.muzzleLightPointToWorld(holder, point)

    @JvmStatic
    fun muzzleLightDirectionToWorld(holder: Entity, direction: Vec3): Vec3? =
        AeronauticsCompat.muzzleLightDirectionToWorld(holder, direction)

    @JvmStatic
    fun queueExplosion(
        level: ServerLevel, center: Vec3, radius: Float, damage: Float, explosion: CustomExplosion,
        damageCalculator: ExplosionDamageCalculator, blockDestructionRadius: Float?, spherical: Boolean, dropBlocks: Boolean
    ) = AeronauticsCompat.queueExplosion(
        level, center, radius, damage, explosion, damageCalculator, blockDestructionRadius, spherical, dropBlocks
    )

    fun interface BlockTransformCache {
        /** Null leaves the original world block in use. */
        fun toLocalBlock(worldPos: BlockPos): BlockPos?
    }

    @JvmStatic
    fun blockTransforms(level: Level, bounds: AABB): BlockTransformCache =
        BlockTransformCache { null }
}
