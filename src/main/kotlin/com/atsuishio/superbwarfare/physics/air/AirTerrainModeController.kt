package com.atsuishio.superbwarfare.physics.air

import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.query.sweepBody
import com.jme3.bullet.CollisionSpace
import com.jme3.bullet.MultiBody
import com.jme3.bullet.collision.shapes.SphereCollisionShape
import com.jme3.bullet.objects.MultiBodyCollider
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import net.minecraft.world.phys.AABB
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 空中载具局部地形管理与高速防隧穿护栏。
 *
 * 与地面履带/轮式不同，空中载具不构建私有三角形建坡网格，而是直接使用 SparkCore
 * 原生 [CollisionGroups.DRIVABLE] 动态体素合并碰撞盒：高空几乎零性能开销，贴近地面或
 * 长翼掠山时由核心引擎自动按 `velocity * 0.5s` 前瞻加载周围地形；并在超过 ~35 m/s
 * 俯冲/撞墙前利用预分配球形 [sweepBody] 防止单帧跨过 1 m 厚方块的物理隧穿。
 */
internal class AirTerrainModeController(
    private val level: PhysicsLevel,
    private val spec: AirPhysicsSpec,
) {
    private val probeRadius = min(
        0.75f,
        max(
            0.22f,
            min(
                spec.chassisHalfExtents.x.toFloat(),
                min(spec.chassisHalfExtents.y.toFloat(), spec.chassisHalfExtents.z.toFloat()),
            ) * 0.6f,
        ),
    )
    private val sweepShape = SphereCollisionShape(probeRadius)
    private val sweepFrom = Vector3f()
    private val sweepTo = Vector3f()
    private val sweepRot = Quaternion()
    private val sweepVel = Vector3f()
    private val hitNormal = Vector3f()

    var initialTerrainReady: Boolean = false
        private set

    var unloadedChunkAhead: Boolean = false
        private set

    /**
     * 检查出生点下方与前沿区块的加载就绪度；出生时未就绪则返回 false 让物理暂停等待，
     * 已就绪后进入正常飞行态，仅汇报前方是否存在未加载区块。
     */
    fun checkTerrainReadiness(centerPos: Vector3f, velocity: Vector3f): Boolean {
        // 将初始地形就绪检测盒限制在核心机身周边（最大 ±6 m），避免 64 m 级巨型飞艇/重型运输机
        // 因尾翼一角跨入未激活远端区块而永久卡在地形等待态。
        val hx = spec.chassisHalfExtents.x.coerceIn(1.0, 6.0) + 0.5
        val hy = spec.chassisHalfExtents.y.coerceIn(1.0, 6.0) + 1.5
        val hz = spec.chassisHalfExtents.z.coerceIn(1.0, 6.0) + 0.5

        if (!initialTerrainReady) {
            val spawnBox = AABB(
                centerPos.x - hx, centerPos.y - hy - 1.0, centerPos.z - hz,
                centerPos.x + hx, centerPos.y + hy, centerPos.z + hz,
            )
            if (!level.terrainManager.isReady(spawnBox)) {
                unloadedChunkAhead = true
                return false
            }
            initialTerrainReady = true
        }

        val vx = velocity.x.toDouble()
        val vy = velocity.y.toDouble()
        val vz = velocity.z.toDouble()
        val lookaheadBox = AABB(
            centerPos.x - hx, centerPos.y - hy, centerPos.z - hz,
            centerPos.x + hx, centerPos.y + hy, centerPos.z + hz,
        ).expandTowards(vx * LOOKAHEAD_SECONDS, vy * LOOKAHEAD_SECONDS, vz * LOOKAHEAD_SECONDS)

        unloadedChunkAhead = level.terrainManager.readinessIssue(lookaheadBox) != null
        return true
    }

    /**
     * 高速俯冲或接近实体方块防穿墙护栏。
     *
     * 若单步移动距离超过单方块厚度门槛，使用中心球做前瞻扫掠；发现近距离阻挡时，
     * 将冲击法向速度微调为确保在步末精准侵入阻挡层 [TARGET_PENETRATION_M] 而不跳过实体方块，
     * 从而保留完整的碰撞接触点与伤害冲量。
     */
    fun guardHighSpeedTunneling(
        space: CollisionSpace,
        tree: MultiBody,
        chassis: MultiBodyCollider,
        dt: Double,
        impacts: AirImpactAccumulator,
    ) {
        if (dt <= 0.0) return
        tree.baseVelocity(sweepVel)
        val speedSq = sweepVel.lengthSquared().toDouble()
        val stepLimit = MAX_SAFE_STEP_DISTANCE_M
        if (speedSq * dt * dt <= stepLimit * stepLimit) return

        chassis.getPhysicsLocation(sweepFrom)
        chassis.getPhysicsRotation(sweepRot)
        val dx = (sweepVel.x * dt).toFloat()
        val dy = (sweepVel.y * dt).toFloat()
        val dz = (sweepVel.z * dt).toFloat()
        sweepTo.set(sweepFrom.x + dx, sweepFrom.y + dy, sweepFrom.z + dz)

        val result = sweepBody(
            space,
            sweepShape,
            sweepFrom,
            sweepTo,
            sweepRot,
            chassis,
            CollisionGroups.DRIVABLE,
        ) ?: return

        val frac = result.hitFraction.toDouble()
        if (!frac.isFinite() || frac >= 0.96) return

        result.getHitNormalLocal(hitNormal)
        val len = hitNormal.length()
        if (len < 1.0e-5f) return
        hitNormal.multLocal(1f / len)

        val closingSpeed = -sweepVel.dot(hitNormal).toDouble()
        if (closingSpeed <= 1.0) return

        val stepDist = sqrt(speedSq) * dt
        val clearDist = frac * stepDist
        val maxClosingSpeed = (clearDist + TARGET_PENETRATION_M) / dt
        if (closingSpeed > maxClosingSpeed) {
            impacts.sweptTerrain(
                net.minecraft.world.phys.Vec3(hitNormal.x.toDouble(), hitNormal.y.toDouble(), hitNormal.z.toDouble()),
                closingSpeed,
                net.minecraft.world.phys.Vec3(sweepFrom.x + dx * frac, sweepFrom.y + dy * frac, sweepFrom.z + dz * frac),
            )
            val reduction = (closingSpeed - maxClosingSpeed).toFloat()
            sweepVel.x += hitNormal.x * reduction
            sweepVel.y += hitNormal.y * reduction
            sweepVel.z += hitNormal.z * reduction
            tree.setBaseVelocity(sweepVel)
        }
    }

    private companion object {
        const val LOOKAHEAD_SECONDS = 0.45
        const val MAX_SAFE_STEP_DISTANCE_M = 0.65
        const val TARGET_PENETRATION_M = 0.08
    }
}
