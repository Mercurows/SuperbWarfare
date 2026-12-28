package com.atsuishio.superbwarfare.compat.valkyrienskies

import com.mojang.logging.LogUtils
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4dc
import org.joml.Vector3dc
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/** Resolve individual descriptors without enumerating VSGameUtilsKt's client-only overloads. */
internal class VSBindings(
    private val type: (String) -> Class<*> = { Class.forName(it, false, VSBindings::class.java.classLoader) },
    private val report: (String, Throwable) -> Unit = { name, error ->
        LogUtils.getLogger().warn("Disabled VS binding {}: {}", name, error.toString())
    }
) {
    private val lookup = MethodHandles.lookup()

    // A valid descriptor may still link a missing dependency on its first invocation.
    private inner class Binding(val name: String, @Volatile var handle: MethodHandle?) {
        inline fun <T> call(action: (MethodHandle) -> T): T? {
            val target = handle ?: return null
            return try {
                action(target)
            } catch (error: LinkageError) {
                synchronized(this) {
                    if (handle != null) {
                        handle = null
                        report(name, error)
                    }
                }
                null
            } catch (_: Exception) {
                // Keep the legacy fallbacks for transient world/ship lookup failures.
                null
            }
        }
    }

    private fun bind(name: String, resolve: () -> MethodHandle): Binding? {
        try {
            return Binding(name, resolve())
        } catch (error: ReflectiveOperationException) {
            report(name, error)
        } catch (error: LinkageError) {
            report(name, error)
        }
        return null
    }

    private fun utility(name: String, result: () -> Class<*>, vararg args: Class<*>) = bind(name) {
        lookup.findStatic(type("org.valkyrienskies.mod.common.VSGameUtilsKt"), name,
            MethodType.methodType(result(), args.toList()))
    }

    private fun getter(name: String, result: () -> Class<*>) = bind(name) {
        lookup.findVirtual(type("org.valkyrienskies.core.api.ships.Ship"), name, MethodType.methodType(result()))
    }

    private val managing = utility("getLoadedShipManagingPos",
        { type("org.valkyrienskies.core.api.ships.LoadedShip") }, Level::class.java, Integer.TYPE, Integer.TYPE)
    private val intersecting = utility("getShipsIntersecting", { Iterable::class.java }, Level::class.java, AABB::class.java)
    private val levelFor = utility("getLevelFromDimensionId", { ServerLevel::class.java },
        MinecraftServer::class.java, String::class.java)
    private val dimension = getter("getChunkClaimDimension") { String::class.java }
    private val forward = getter("getShipToWorld") { Matrix4dc::class.java }
    private val renderForward by lazy {
        bind("getRenderTransform") {
            val pose = type("org.valkyrienskies.core.api.ships.properties.ShipTransform")
            val render = lookup.findVirtual(type("org.valkyrienskies.core.api.ships.ClientShip"),
                "getRenderTransform", MethodType.methodType(pose))
            val matrix = lookup.findVirtual(pose, "getShipToWorld", MethodType.methodType(Matrix4dc::class.java))
            MethodHandles.filterReturnValue(render, matrix)
        }
    }
    private val inverse = getter("getWorldToShip") { Matrix4dc::class.java }
    private val id = getter("getId") { java.lang.Long.TYPE }
    private val velocity = getter("getVelocity") { Vector3dc::class.java }
    private val omega = getter("getAngularVelocity") { Vector3dc::class.java }
    private val transform = getter("getTransform") { type("org.valkyrienskies.core.api.ships.properties.ShipTransform") }
    private val pivot = bind("getPositionInShip") {
        lookup.findVirtual(type("org.valkyrienskies.core.api.ships.properties.ShipTransform"),
            "getPositionInShip", MethodType.methodType(Vector3dc::class.java))
    }

    val supportsPlatforms get() = listOf(managing, intersecting, id, velocity, omega, transform, pivot,
        forward, inverse).all { it?.handle != null }

    fun id(ship: Any) = id?.call { it.invoke(ship) as Long }
    fun velocity(ship: Any) = velocity?.call { it.invoke(ship) as Vector3dc }
    fun omega(ship: Any) = omega?.call { it.invoke(ship) as Vector3dc }
    fun pivot(ship: Any): Vector3dc? {
        val pose = transform?.call { it.invoke(ship) } ?: return null
        return pivot?.call { it.invoke(pose) as Vector3dc }
    }
    private val bounds = getter("getWorldAABB") { type("org.joml.primitives.AABBdc") }
    private val contains = bind("AABBdc.containsPoint") {
        lookup.findVirtual(type("org.joml.primitives.AABBdc"), "containsPoint",
            MethodType.methodType(java.lang.Boolean.TYPE, java.lang.Double.TYPE, java.lang.Double.TYPE, java.lang.Double.TYPE))
    }
    private val adjust = bind("adjustEntityMovementForShipCollisions") {
        val owner = type("org.valkyrienskies.mod.common.util.EntityShipCollisionUtils")
        val method = lookup.findVirtual(owner, "adjustEntityMovementForShipCollisions",
            MethodType.methodType(Vec3::class.java, Entity::class.java, Vec3::class.java, AABB::class.java, Level::class.java))
        // Resolve both symbols now without initializing VS's collision singleton during setup.
        MethodHandles.collectArguments(method, 0, lookup.findStaticGetter(owner, "INSTANCE", owner))
    }

    fun managing(level: Level, x: Int, z: Int): Any? = managing?.call { it.invoke(level, x, z) }
    fun intersecting(level: Level, box: AABB) = intersecting?.call { it.invoke(level, box) } as? Iterable<*>
    fun toWorld(ship: Any) = forward?.call { it.invoke(ship) } as? Matrix4dc
    fun renderToWorld(ship: Any) = renderForward?.call { it.invoke(ship) as Matrix4dc } ?: toWorld(ship)
    fun toLocal(ship: Any) = inverse?.call { it.invoke(ship) } as? Matrix4dc
    fun bounds(ship: Any): Any? = if (contains == null) null else bounds?.call { it.invoke(ship) }
    fun contains(box: Any, x: Double, y: Double, z: Double) = contains?.call { it.invoke(box, x, y, z) } == true

    fun dimension(ship: Any) = dimension?.call { it.invoke(ship) } as? String

    fun level(server: MinecraftServer, ship: Any): ServerLevel? {
        val id = dimension(ship) ?: return null
        return levelFor?.call { it.invoke(server, id) } as? ServerLevel
    }

    fun adjust(entity: Entity, delta: Vec3, box: AABB, level: Level) =
        adjust?.call { it.invoke(entity, delta, box, level) } as? Vec3 ?: delta
}
