package com.atsuishio.superbwarfare.compat.movingplatform

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.platform.PlatformFrame
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.DeckMotion
import com.atsuishio.superbwarfare.physics.VehicleRigidBody
import com.atsuishio.superbwarfare.physics.terrain.SmoothTerrainContactMath
import com.atsuishio.superbwarfare.physics.wheeled.ContactSum
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Vector3f
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3

/** 物理线程按求解后的法向载荷混合车轮和整车的支撑速度。普通地形也计入分母。 */
internal class BodySupport(val assembly: PlatformAssembly, val body: PhysicsRigidBody, private val hull: Boolean) {
    val sum = ContactSum()
    var deckContact = false
        private set
    private var surface: PlatformFrame? = null
    private var previous: PlatformFrame? = null
    private var strongest = 0.0
    private val position = Vec3d()
    val supported get() = sum.impulseNs > 0.0

    fun clear() {
        previous = surface
        surface = null
        strongest = 0.0
        deckContact = false
        sum.clear()
    }

    /** Spark 在全部刚体 POST 前统一分发。只在此回调中借用流形点。 */
    fun observe(event: PhysicsBodyEvent.Collide.Solved) {
        val other = event.o2
        val owner = other.owner
        val frame = event.otherSurface?.frame
        val carrier = if (owner is VehicleEntity && owner !== body.owner) other as? PhysicsRigidBody else null
        if (frame == null && carrier == null && owner !is PhysicsChunkSection) return
        val distance = event.otherPoint.distance
        if (!distance.isFinite() || distance > SmoothTerrainContactMath.WHEEL_SUPPORT_MAX_DISTANCE) return
        assembly.beginContacts()
        // 侧壁也会置 isColliding。只要接触到甲板，就用所有来源的有效承托判断接地。
        if (frame != null || carrier != null) deckContact = true
        val impulse = event.normalImpulse.toDouble()
        if (!impulse.isFinite() || impulse <= 0.0) return
        val y = event.getNormalOnSelf(assembly.normal).y
        val bearing = if (carrier != null) DeckMotion.isSupport(y) else y >= 0.5f
        if (!bearing) return
        val deck = when {
            frame != null -> assembly.deck.read(frame)
            carrier != null -> assembly.deck.read(carrier)
            else -> null
        }
        sum.add(impulse, deck)
        assembly.total.add(impulse, deck)
        // 同一块甲板上的多点接触参与载荷叠加。主支撑只用于轮毂位移的坐标变换。
        val score = if (sameSurface(previous, frame)) impulse * 1.15 else impulse
        if (score > strongest) {
            strongest = score
            surface = frame
        }
    }

    private fun sameSurface(a: PlatformFrame?, b: PlatformFrame?): Boolean =
        if (a == null || b == null) a === b else a.samePlatform(b)

    val motion get() = if (hull) assembly.total else sum

    /** 返回本刚体独享的临时向量，使用后不可留存。 */
    fun velocity(at: PhysicsRigidBody = body): Vec3d {
        if (motion.deckImpulseNs <= 0.0) return position.set(0.0, 0.0, 0.0)
        return motion.velocityAt(at.getPhysicsLocationDp(position))
    }

    /** 用同一平台相邻两步的实测位姿输运轮毂，排除甲板本身的平移与转动。 */
    fun transport(point: Vec3): Vec3? {
        val before = previous ?: return null
        val after = surface ?: return null
        if (!after.samePlatform(before)) return null
        return after.toWorld(before.toLocal(point))
    }

    val changedSurface get() = !sameSurface(previous, surface)
    val onDeck get() = surface != null
}

/** 物理线程每套装配独享。PRE 读取上一步，首个求解后回调开始本步，无接触时在车身 POST 清空。 */
internal class PlatformAssembly(bodies: List<PhysicsRigidBody>) {
    val parts = bodies.mapIndexed { i, body ->
        BodySupport(this, body, i == 0).also { (body as VehicleRigidBody).platformSupport = it }
    }
    val driveDirection = Vec3d()
    val total = ContactSum()
    val deck = DeckMotion()
    val hullMotion = DeckMotion()
    val normal = Vector3f()
    val point = Vec3d()
    val block = BlockPos.MutableBlockPos()
    private var reading = false

    fun beginContacts() {
        if (reading) return
        reading = true
        total.clear()
        for (i in parts.indices) parts[i].clear()
    }

    fun finishStep() {
        if (!reading) beginContacts()
        hullMotion.clear()
        deck.clear()
        reading = false
    }
}
