package com.atsuishio.superbwarfare.compat.valkyrienskies

import com.atsuishio.superbwarfare.compat.movingplatform.PlatformWorld
import com.mojang.logging.LogUtils
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import org.joml.Vector3dc
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.util.function.Consumer

/** Optional VS physics event API. Never pass a PhysShip to the server or Spark thread. */
internal class VSReactions(private val worlds: Collection<PlatformWorld>) {
    private val lookup = MethodHandles.lookup()
    private fun core(name: String) = Class.forName("org.valkyrienskies.core.api.$name")
    private fun method(owner: String, name: String, result: Class<*>, vararg args: Class<*>) =
        lookup.findVirtual(core(owner), name, MethodType.methodType(result, args.toList()))

    private val ship = core("ships.PhysShip")
    private val world = method("events.PhysTickEvent", "getWorld", core("world.PhysLevel"))
    private val delta = method("events.PhysTickEvent", "getDelta", java.lang.Double.TYPE)
    private val dimension = method("world.PhysLevel", "getDimension", String::class.java)
    private val find = method("world.PhysLevel", "getShipById", ship, java.lang.Long.TYPE)
    private val fixed = method("ships.PhysShip", "isStatic", java.lang.Boolean.TYPE)
    private val force = method("ships.PhysShip", "applyWorldForceToBodyPos", Void.TYPE,
        Vector3dc::class.java, Vector3dc::class.java)
    private val torque = method("ships.PhysShip", "applyWorldTorque", Void.TYPE, Vector3dc::class.java)
    @Volatile private var disabled = false

    fun register() {
        val api = lookup.findStatic(Class.forName("org.valkyrienskies.mod.api.ValkyrienSkies"), "api",
            MethodType.methodType(Class.forName("org.valkyrienskies.mod.api.VsApi"))).invoke()
        val event = method("VsCoreApi", "getPhysTickEvent", core("event.ListenableEvent")).invoke(api)
        method("event.ListenableEvent", "on", core("event.RegisteredListener"), Consumer::class.java)
            .invoke(event, Consumer<Any> { tick(it) })
    }

    private fun Vec3.rate(dt: Double) = Vector3d(x, y, z).div(dt)

    private fun tick(event: Any) {
        if (disabled || worlds.isEmpty()) return
        try {
            val level = world.invoke(event)
            val id = dimension.invoke(level) as String
            val dt = delta.invoke(event) as Double
            if (!dt.isFinite() || dt <= 0.0) return
            for (manager in worlds) {
                for ((key, impulse) in manager.reactions.drain(id)) {
                    val body = find.invoke(level, key.id) ?: continue
                    if (fixed.invoke(body) as Boolean) continue
                    val f = impulse.linear.rate(dt)
                    val t = impulse.angular.rate(dt)
                    if (!f.isFinite || !t.isFinite) continue
                    force.invoke(body, f, Vector3d())
                    torque.invoke(body, t)
                }
            }
        } catch (error: LinkageError) {
            disable(error)
        } catch (error: Exception) {
            disable(error)
        }
    }

    private fun disable(error: Throwable) {
        disabled = true
        LogUtils.getLogger().warn("Disabled VS vehicle forces", error)
    }
}
