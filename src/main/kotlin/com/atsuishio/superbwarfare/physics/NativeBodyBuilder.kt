package com.atsuishio.superbwarfare.physics

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.owner
import com.atsuishio.superbwarfare.compat.movingplatform.BodySupport
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CollisionShape
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Quaternion
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.core.SectionPos
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.floor

/** 每个装配刚体直接持有自己的支撑数据，随装配释放。物理线程独占。 */
internal class VehicleRigidBody(shape: CollisionShape, mass: Float) : PhysicsRigidBody(shape, mass) {
    var platformSupport: BodySupport? = null
}

/** 单个原生刚体的底层 Bullet 材质与求解参数（固定在运行时内部，不对外暴露为车型配置）。 */
internal data class RigidBodyTuning(
    val friction: Float,
    val restitution: Float,
    val linearDamping: Float,
    val angularDamping: Float,
    val linearSleepingThreshold: Float,
    val angularSleepingThreshold: Float,
    val ccdMotionThreshold: Float,
    val ccdSweptSphereRadius: Float,
)

/** 地形预约与就绪探测单元。 */
internal data class ReadyProbe(val chunk: ChunkPos, val yMin: Double, val yMax: Double)

/** 地形包围球探测项（供车轮等非盒体部件补足地形预约范围）。 */
internal data class TerrainFootprintSphere(val centerLocal: Vector3d, val radiusM: Double)

/**
 * 载具原生物理装配共享的刚体构造、地形探测、根位姿回读与四元数/轴角数学工具。
 */
internal object NativeBodyBuilder {
    private const val MAX_TERRAIN_FOOTPRINT_M = 128.0

    /**
     * 按绑定盒列表构造复合刚体，默认以 `part.massCenter` 为刚体局部原点；
     * 若提供了 [poseCenterLocal] / [poseRotationLocal]（例如炮塔预旋转初始角），则按其放置世界位姿。
     */
    fun buildCompoundBoxBody(
        name: String,
        part: NativeHullPlan,
        host: PhysicsHost,
        tuning: RigidBodyTuning,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
        poseCenterLocal: Vector3d = part.massCenter,
        poseRotationLocal: Quaterniond? = null,
    ): PhysicsRigidBody {
        val centerLocal = part.massCenter
        val compound = CompoundCollisionShape(part.boxes.size)
        var minHalfExtent = Double.POSITIVE_INFINITY
        for (box in part.boxes) {
            val half = box.halfExtents
            val center = box.center
            val boxMinHalf = minOf(half.x, half.y, half.z)
            minHalfExtent = minOf(minHalfExtent, boxMinHalf)
            val child = BoxCollisionShape(half.x.toFloat(), half.y.toFloat(), half.z.toFloat())
            if (boxMinHalf < 0.04) {
                child.margin = (boxMinHalf * 0.25).toFloat().coerceIn(0.002f, 0.04f)
            }
            val rotation = Quaternion(
                box.rotation.x.toFloat(),
                box.rotation.y.toFloat(),
                box.rotation.z.toFloat(),
                box.rotation.w.toFloat(),
            )
            val qLen = rotation.x * rotation.x + rotation.y * rotation.y +
                rotation.z * rotation.z + rotation.w * rotation.w
            if (!rotation.x.isFinite() || !rotation.y.isFinite() || !rotation.z.isFinite() ||
                !rotation.w.isFinite() || qLen < 1.0e-8f
            ) {
                rotation.set(0f, 0f, 0f, 1f)
            }
            rotation.normalizeLocal()
            val matrix = Matrix3f()
            rotation.toRotationMatrix(matrix)
            val offset = Vector3f(
                (center.x - centerLocal.x).toFloat(),
                (center.y - centerLocal.y).toFloat(),
                (center.z - centerLocal.z).toFloat(),
            )
            compound.addChildShape(child, offset, matrix)
        }

        val native = VehicleRigidBody(compound, part.massKg)
        // Bullet exposes local diagonal inertia. Preserve the model axes used by joints and render poses.
        val tensor = part.massBoxes.inertiaAt(centerLocal)
        val inverse = Vector3f((1.0 / tensor.m00()).toFloat(), (1.0 / tensor.m11()).toFloat(), (1.0 / tensor.m22()).toFloat())
        require(inverse.x.isFinite() && inverse.y.isFinite() && inverse.z.isFinite() &&
            minOf(inverse.x, inverse.y, inverse.z) > 0f) { "Invalid OBB inertia for $name" }
        native.setInverseInertiaLocal(inverse)
        configureCommonRigidBody(native, name, host, tuning)
        val safeRadius = if (minHalfExtent.isFinite() && minHalfExtent > 0.0) {
            minOf(tuning.ccdSweptSphereRadius, (minHalfExtent * 0.5).toFloat().coerceAtLeast(0.01f))
        } else {
            tuning.ccdSweptSphereRadius
        }
        native.ccdMotionThreshold = tuning.ccdMotionThreshold
        native.ccdSweptSphereRadius = safeRadius

        val rotatedCenter = initialRootRotation.rotate(
            Vec3(poseCenterLocal.x, poseCenterLocal.y, poseCenterLocal.z)
        )
        val worldCenter = initialRootPosition.add(rotatedCenter)
        val worldRotation = Quaterniond(
            initialRootRotation.x.toDouble(),
            initialRootRotation.y.toDouble(),
            initialRootRotation.z.toDouble(),
            initialRootRotation.w.toDouble(),
        ).apply {
            if (poseRotationLocal != null) mul(poseRotationLocal)
            normalize()
        }
        native.setPhysicsLocationDp(Vec3d(worldCenter.x, worldCenter.y, worldCenter.z))
        native.setPhysicsRotation(
            Quaternion(
                worldRotation.x.toFloat(),
                worldRotation.y.toFloat(),
                worldRotation.z.toFloat(),
                worldRotation.w.toFloat(),
            )
        )
        return native
    }

    /** 构造沿局部 X 轴对齐的独立圆柱车轮刚体。 */
    fun buildCylinderWheelBody(
        name: String,
        wheelPlan: NativeWheelPlan,
        host: PhysicsHost,
        tuning: RigidBodyTuning,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): PhysicsRigidBody = buildCylinderWheelBody(
        name = name,
        hubLocal = wheelPlan.hubLocal,
        radiusM = wheelPlan.radiusM,
        halfWidthM = wheelPlan.halfWidthM,
        massKg = wheelPlan.massKg,
        host = host,
        tuning = tuning,
        initialRootPosition = initialRootPosition,
        initialRootRotation = initialRootRotation,
    )

    /** 构造沿局部 X 轴对齐的独立圆柱轮体刚体（轮式车轮与履带负重轮/主动轮/诱导轮共用）。 */
    fun buildCylinderWheelBody(
        name: String,
        hubLocal: Vector3d,
        radiusM: Float,
        halfWidthM: Float,
        massKg: Float,
        host: PhysicsHost,
        tuning: RigidBodyTuning,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
    ): PhysicsRigidBody {
        val shape = CylinderCollisionShape(
            radiusM,
            halfWidthM * 2f,
            PhysicsSpace.AXIS_X,
        )
        val native = VehicleRigidBody(shape, massKg)
        configureCommonRigidBody(native, name, host, tuning)
        val safeRadius = minOf(tuning.ccdSweptSphereRadius, (radiusM * 0.45f).coerceAtLeast(0.02f))
        native.ccdMotionThreshold = tuning.ccdMotionThreshold
        native.ccdSweptSphereRadius = safeRadius

        val rotatedHub = initialRootRotation.rotate(
            Vec3(hubLocal.x, hubLocal.y, hubLocal.z)
        )
        val worldHub = initialRootPosition.add(rotatedHub)
        native.setPhysicsLocationDp(Vec3d(worldHub.x, worldHub.y, worldHub.z))
        native.setPhysicsRotation(
            Quaternion(
                initialRootRotation.x,
                initialRootRotation.y,
                initialRootRotation.z,
                initialRootRotation.w,
            )
        )
        return native
    }

    private fun configureCommonRigidBody(
        native: PhysicsRigidBody,
        name: String,
        host: PhysicsHost,
        tuning: RigidBodyTuning,
    ) {
        native.name = name
        // SparkCore 的 owner setter 会自动把刚体登记到 host.allPhysicsBodies[name]。
        native.owner = host
        native.collisionGroup = CollisionGroups.PHYSICS_BODY
        native.collideWithGroups = CollisionGroups.TERRAIN or CollisionGroups.PHYSICS_BODY
        native.friction = tuning.friction
        native.restitution = tuning.restitution
        native.setDamping(tuning.linearDamping, tuning.angularDamping)
        native.setSleepingThresholds(tuning.linearSleepingThreshold, tuning.angularSleepingThreshold)
        native.setEnableSleep(true)
    }

    /** 计算覆盖整车全部盒体与附加探测球的世界区块地形预约列表。 */
    fun buildTerrainProbes(
        boxes: List<NativeHullBox>,
        spheres: List<TerrainFootprintSphere>,
        initialRootPosition: Vec3,
        initialRootRotation: Quaternionf,
        padXZ: Double,
        padY: Double,
    ): List<ReadyProbe> {
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY
        for (box in boxes) {
            val world = initialRootRotation.rotate(Vec3(box.center.x, box.center.y, box.center.z))
            val cx = initialRootPosition.x + world.x
            val cy = initialRootPosition.y + world.y
            val cz = initialRootPosition.z + world.z
            val r = box.halfExtents.length()
            if (!cx.isFinite() || !cy.isFinite() || !cz.isFinite() || !r.isFinite()) continue
            minX = minOf(minX, cx - r); maxX = maxOf(maxX, cx + r)
            minY = minOf(minY, cy - r); maxY = maxOf(maxY, cy + r)
            minZ = minOf(minZ, cz - r); maxZ = maxOf(maxZ, cz + r)
        }
        for (sphere in spheres) {
            val world = initialRootRotation.rotate(Vec3(sphere.centerLocal.x, sphere.centerLocal.y, sphere.centerLocal.z))
            val cx = initialRootPosition.x + world.x
            val cy = initialRootPosition.y + world.y
            val cz = initialRootPosition.z + world.z
            val r = sphere.radiusM
            if (!cx.isFinite() || !cy.isFinite() || !cz.isFinite() || !r.isFinite()) continue
            minX = minOf(minX, cx - r); maxX = maxOf(maxX, cx + r)
            minY = minOf(minY, cy - r); maxY = maxOf(maxY, cy + r)
            minZ = minOf(minZ, cz - r); maxZ = maxOf(maxZ, cz + r)
        }
        if (!minX.isFinite() || !maxX.isFinite() || !minY.isFinite() || !maxY.isFinite() ||
            !minZ.isFinite() || !maxZ.isFinite() ||
            maxX - minX > MAX_TERRAIN_FOOTPRINT_M || maxZ - minZ > MAX_TERRAIN_FOOTPRINT_M
        ) return emptyList()

        val yMin = floor(minY - padY)
        val yMax = floor(maxY + padY)
        val minChunkX = SectionPos.blockToSectionCoord(floor(minX - padXZ).toInt())
        val maxChunkX = SectionPos.blockToSectionCoord(floor(maxX + padXZ).toInt())
        val minChunkZ = SectionPos.blockToSectionCoord(floor(minZ - padXZ).toInt())
        val maxChunkZ = SectionPos.blockToSectionCoord(floor(maxZ + padXZ).toInt())
        val result = ArrayList<ReadyProbe>()
        for (cx in minChunkX..maxChunkX) {
            for (cz in minChunkZ..maxChunkZ) {
                result += ReadyProbe(ChunkPos(cx, cz), yMin, yMax)
            }
        }
        return result
    }

    /** 将 Bullet 质心系位姿还原为实体脚底原点系的 [NativeRootSample]。 */
    fun sampleHullRoot(
        hull: PhysicsRigidBody,
        hullPlan: NativeHullPlan,
        grounded: Boolean,
        frame: Long,
        fallback: NativeRootSample,
    ): NativeRootSample {
        val loc = hull.getPhysicsLocationDp(Vec3d())
        val rot = hull.getPhysicsRotationDp(Quatd())
        val q = Quaternionf(rot.x.toFloat(), rot.y.toFloat(), rot.z.toFloat(), rot.w.toFloat())
        if (!q.isFinite || q.lengthSquared() < 1.0e-8f) q.identity()
        q.normalize()
        val localCom = hullPlan.massCenter
        val rotatedCom = q.rotate(Vec3(localCom.x, localCom.y, localCom.z))
        val root = Vec3(
            loc.x - rotatedCom.x,
            loc.y - rotatedCom.y,
            loc.z - rotatedCom.z,
        )
        val lin = hull.getLinearVelocityDp(Vec3d())
        val ang = hull.getAngularVelocityDp(Vec3d())
        val finite = root.x.isFinite() && root.y.isFinite() && root.z.isFinite() &&
            lin.x.isFinite() && lin.y.isFinite() && lin.z.isFinite() &&
            ang.x.isFinite() && ang.y.isFinite() && ang.z.isFinite()
        if (!finite) return fallback.copy(frame = frame)
        return NativeRootSample(
            position = root,
            rotation = q,
            linearVelocity = Vec3(lin.x, lin.y, lin.z),
            angularVelocity = Vec3(ang.x, ang.y, ang.z),
            grounded = grounded,
            active = hull.isActive,
            frame = frame,
        )
    }

    fun toJmeVector(v: Vector3d): Vector3f = Vector3f(v.x.toFloat(), v.y.toFloat(), v.z.toFloat())

    fun Quatd.toJoml(): Quaterniond = Quaterniond(x, y, z, w).normalize()

    /** 单位四元数旋转三维向量。 */
    fun rotateVector(q: Quaterniond, x: Double, y: Double, z: Double): Vector3d {
        val tx = 2.0 * (q.y * z - q.z * y)
        val ty = 2.0 * (q.z * x - q.x * z)
        val tz = 2.0 * (q.x * y - q.y * x)
        return Vector3d(
            x + q.w * tx + (q.y * tz - q.z * ty),
            y + q.w * ty + (q.z * tx - q.x * tz),
            z + q.w * tz + (q.x * ty - q.y * tx),
        )
    }

    fun rotationAboutXRad(parent: Quatd, child: Quatd): Float {
        val rel = parent.toJoml().conjugate().mul(child.toJoml())
        val x = rel.x
        val y = rel.y
        val z = rel.z
        val w = rel.w
        return atan2(2.0 * (w * x + y * z), 1.0 - 2.0 * (x * x + y * y)).toFloat()
    }

    /** 将子刚体局部 +X 投影到父刚体水平 XZ 平面读取绕 +Y 转角（不受绕 X 滚动影响）。 */
    fun rotationAboutYRad(parent: Quatd, child: Quatd): Float {
        val rel = parent.toJoml().conjugate().mul(child.toJoml())
        val axleInParent = rotateVector(rel, 1.0, 0.0, 0.0)
        return atan2(-axleInParent.z, axleInParent.x).toFloat()
    }

    /** 从父子相对旋转中扣除转向 `Ry(steerRad)` 后提取绕 X 轴的滚动角（前进 +Z 为正）。 */
    fun rotationAboutSteeredXRad(parent: Quatd, child: Quatd, steerRad: Float): Float {
        val rel = parent.toJoml().conjugate().mul(child.toJoml())
        val unsteered = Quaterniond().rotateY(-steerRad.toDouble()).mul(rel).normalize()
        val up = rotateVector(unsteered, 0.0, 1.0, 0.0)
        return atan2(up.z, up.y).toFloat()
    }

    fun fmt(value: Float): String = String.format(Locale.ROOT, "%.3f", value)
}
