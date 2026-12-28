package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.jme3.math.Vector3f
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** Collect pre-solve hull speeds across all rigid bodies and substeps of a server tick. */
internal class TerrainImpacts {
    data class Hit(val speed: Double, val verticalSpeed: Double?) {
        fun damage(unsafeLanding: Boolean, roll: Float): Float {
            val vertical = verticalSpeed ?: return wallDamage(speed)
            return landingDamage(speed, vertical, unsafeLanding, roll)
        }
    }

    companion object {
        fun wallDamage(speed: Double): Float {
            val excess = (speed - 0.2).coerceAtLeast(0.0)
            return (18 * excess * excess).toFloat()
        }

        fun landingDamage(speed: Double, vertical: Double, unsafeLanding: Boolean, roll: Float): Float {
            val excess = (speed - 0.4).coerceAtLeast(0.0)
            val factor = if (unsafeLanding) 8 + abs(roll.toDouble()) * 0.2
                else 24 * (abs(vertical) - 0.4).coerceAtLeast(0.0)
            return (factor * excess * excess).toFloat()
        }
    }

    private val wall = AtomicReference<Hit?>()
    private val landing = AtomicReference<Hit?>()
    private val scrape = AtomicReference(0f)
    private var nextScrapeTick = 0

    fun observe(velocityMps: Vec3, normal: Vector3f, distance: Float, aircraft: Boolean,
                helicopterHull: Quaternionf? = null) {
        if (!distance.isFinite() || distance > SmoothTerrainContactMath.WHEEL_SUPPORT_MAX_DISTANCE) return
        // Sliding can have zero closing speed. Check only the helicopter fuselage against
        // supporting terrain, before filtering out contacts parallel to the ground.
        if (helicopterHull != null && normal.y >= SmoothTerrainContactMath.CLIMB_SUPPORT_NORMAL_Y) {
            val up = helicopterHull.rotate(Vec3(0.0, 1.0, 0.0))
            val ground = normal.minecraft().normalize()
            if (up.dot(ground) <= 0.5) { // tipped at least 60 degrees relative to the surface
                val sliding = velocityMps.cross(ground).length()
                if (sliding.isFinite() && sliding > 1.0) {
                    val damage = (0.15 * (sliding - 1.0)).toFloat()
                    scrape.getAndUpdate { maxOf(it, damage) }
                }
            }
        }
        // Contact normals point from terrain toward the body. Only classify an incoming
        // contact here. Damage uses the entire hull's linear speed, never wheel or bone speed.
        val vertical = abs(normal.y) >= SmoothTerrainContactMath.CLIMB_SUPPORT_NORMAL_Y
        val closing = -(velocityMps.x * normal.x + velocityMps.y * normal.y + velocityMps.z * normal.z)
        val ticks = VehiclePhysicsUnits.TICKS_PER_SECOND
        if (!closing.isFinite()) return
        if (vertical) {
            // Downhill travel can have high vertical speed while remaining tangent to the road.
            if (closing <= 0.05 * ticks || velocityMps.y * normal.y >= 0.0) return
            if (!aircraft && abs(velocityMps.y) <= 0.4 * ticks) return
        } else if (closing <= 0.2 * ticks) return
        val speed = velocityMps.length() / ticks
        if (!speed.isFinite() || vertical && speed <= 0.4) return
        val peak = if (vertical) landing else wall
        val hit = Hit(speed, if (vertical) velocityMps.y / ticks else null)
        val damage = hit.damage(false, 0f)
        peak.getAndUpdate { old ->
            val previous = old?.damage(false, 0f) ?: -1f
            if (old == null || damage > previous || damage == previous && speed > old.speed) hit else old
        }
    }

    /** At most one scrape per half second. Never defer a contact after leaving the ground. */
    fun drainScrape(tick: Int): Float {
        val damage = scrape.getAndSet(0f)
        if (damage <= 0f || tick < nextScrapeTick) return 0f
        nextScrapeTick = tick + 10
        return damage
    }

    /** Consume even during cooldown so an old impact cannot be replayed later. */
    fun drain(unsafeLanding: Boolean, roll: Float): Hit? {
        val side = wall.getAndSet(null)
        val end = landing.getAndSet(null) ?: return side
        val damage = end.damage(unsafeLanding, roll)
        return if (damage > (side?.damage(false, roll) ?: 0f)) end else side
    }
}
