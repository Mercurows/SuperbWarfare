package com.atsuishio.superbwarfare.client.particle

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModParticleTypes
import com.atsuishio.superbwarfare.physics.GroundVehicleLayouts
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.wheelChassisOwner
import com.atsuishio.superbwarfare.physics.chassisTransform
import com.atsuishio.superbwarfare.physics.ground.GroundRunningSound
import com.atsuishio.superbwarfare.tools.SpritePixelHelper
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Vector3d
import org.joml.Quaternionf
import org.joml.Vector3f
import java.util.WeakHashMap
import kotlin.math.min

/**
 * 纯客户端地面行驶粒子（沙雪云尘、方块碎屑、履带火花）。
 *
 * 数据全部来自客户端已有的 [VehiclePhysics] 快照与载具静态数据，不向服务端发任何请求：
 * - 车轮接地/悬挂位移：`VehiclePhysicsRenderState.wheels`；
 * - 履带轮心/半径/是否负重轮：`TrackedRenderState.wheels`（根坐标系，y 已含悬挂）；
 * - 轮式轮心：与服务端 `GroundVehicleLayouts` 同源的静态轮位 + 所属车体姿态 + 同步的悬挂行程；
 * - 车辆速度：`VehicleSnapshot.rigid.velocity`。
 *
 * 因此这里没有精确的接触法线/逐轮载荷/`DriveSpin.slipGain`：沙雪/方块碎屑按旧版规则只依赖
 * 位置、地面方块类型与车速；摩擦烟尘/履带火花则统一读取 `VehiclePhysicsRenderState.skidGain`
 * （服务端 `GroundContactMotion.skidGain` 的同源投影），与轮胎/履带摩擦音效使用同一滑移条件。
 */
object ClientGroundDust {
    private const val MAX_DISTANCE_SQR = 128.0 * 128.0
    private const val SAMPLE_INSET = 0.06
    private const val SURFACE_SEARCH_STEP = 0.05
    private const val SURFACE_SEARCH_DEPTH = 0.35

    internal data class WheelAnchor(
        val hubX: Double,
        val hubY: Double,
        val hubZ: Double,
        val radius: Double,
        val chassisId: String,
    ) {
        fun contact(transform: Matrix4d, travel: Float): Vec3 {
            // Suspension and tyre radius are measured along this section's local up axis.
            val p = transform.transformPosition(Vector3d(hubX, hubY + travel - radius - SAMPLE_INSET, hubZ))
            return Vec3(p.x, p.y, p.z)
        }
    }

    /** 客户端主线程独占；实体卸载后自动释放。 */
    private val anchorCache = WeakHashMap<VehicleEntity, Map<Long, WheelAnchor>>()

    /** 由 [com.atsuishio.superbwarfare.client.VehiclePresentationTick] 在快照推进后每客户端 tick 调用。 */
    fun tick(minecraft: Minecraft) {
        val player = minecraft.player ?: return
        val level = minecraft.level ?: return
        for (entity in level.entitiesForRendering()) {
            if (entity !is VehicleEntity || !entity.isAlive) continue
            if (entity.distanceToSqr(player) > MAX_DISTANCE_SQR) continue
            tickVehicle(entity, level)
        }
    }

    private fun tickVehicle(entity: VehicleEntity, level: ClientLevel) {
        val data = entity.computed()
        if (!data.engineType.usesGroundMotor) return

        val pose = VehiclePhysics.clientPose(entity) ?: return
        val rigid = pose.rigid
        val velocity = rigid.velocity
        if (!pose.render.grounded && !rigid.grounded) return

        val speed = min(velocity.length(), 0.5).toFloat()
        val rotation = rigid.rotation
        val up = rotate(rotation, 0.0, 1.0, 0.0)
        val render = pose.render
        val tracked = render.tracked
        // 与 GroundRunningSound 的摩擦层共用 contactMotion.skidGain 与起始阈值。
        val skidActive = rigid.grounded && render.skidGain >= GroundRunningSound.LOOP_START
        val moving = velocity.horizontalDistanceSqr() > 0.01
        if (!moving && !skidActive) return

        if (tracked != null) {
            // TrackedWheelRenderPose.x/y/z 已是根坐标系（y 含悬挂行程），且 suspended 即 SUPPORT 负重轮。
            val states = render.wheels.associateBy { wheelKey(it.side, it.index) }
            for ((side, sideState) in listOf(WheelSide.LEFT to tracked.left, WheelSide.RIGHT to tracked.right)) {
                for (wheel in sideState.wheels) {
                    if (!wheel.suspended) continue
                    val state = states[wheelKey(side, wheel.index)] ?: continue
                    if (!state.grounded) continue
                    val hub = rigid.position.add(
                        rotate(
                            rotation,
                            wheel.x + tracked.originX,
                            wheel.y + tracked.originY,
                            wheel.z + tracked.originZ,
                        )
                    )
                    // visualRadius 比物理 contactRadius 少了履带厚度；findSurface 会向下补搜，
                    // 避免在履带车/雪层上从视觉半径起算时命中空气。
                    val sample = hub.subtract(up.scale(wheel.radius + SAMPLE_INSET))
                    emitAt(entity, level, sample, velocity, speed, isTracked = true,
                        skidActive = skidActive, emitDust = moving)
                }
            }
            return
        }

        // 轮式：复用与服务端同源的静态轮位，避免多同步一份 hubLocal。
        val anchors = wheelAnchors(entity, data) ?: return
        val root = Matrix4d().translation(rigid.position.x, rigid.position.y, rigid.position.z).rotate(rotation)
        val frames = if (render.chassis.isEmpty()) null else HashMap<String, Matrix4d>()
        for (state in render.wheels) {
            if (!state.grounded) continue
            val anchor = anchors[wheelKey(state.side, state.index)] ?: continue
            val frame = if (anchor.chassisId == "Hull") root else frames?.getOrPut(anchor.chassisId) {
                entity.chassisTransform(Matrix4d(root), anchor.chassisId, render.chassis)
            } ?: continue
            val sample = anchor.contact(frame, state.suspensionTravel)
            emitAt(entity, level, sample, velocity, speed, isTracked = false,
                skidActive = skidActive, emitDust = moving)
        }
    }

    private fun wheelAnchors(entity: VehicleEntity, data: DefaultVehicleData): Map<Long, WheelAnchor>? {
        anchorCache[entity]?.let { return it }

        val fallbackOrigin = Vec3(0.0, entity.bbHeight.toDouble() * 0.5, 0.0)
        val layout = GroundVehicleLayouts.resolve(
            data = data,
            model = VehiclePhysicsModel.WHEEL_JOINT,
            referencePoint = null,
            fallbackOrigin = fallbackOrigin,
            boneCubes = { bone -> runCatching { entity.boneRuntime.bindCubes(bone) }.getOrNull() },
            bonePosition = { bone -> runCatching { entity.boneRuntime.bindPivotData(bone) }.getOrNull() },
        ).layout
        if (layout == null) {
            // 客户端骨架尚未就绪或该车型不是轮式布局：本实体不再反复重建布局。
            anchorCache[entity] = emptyMap()
            return null
        }

        val com = data.physics.centerOfMassOffset
        val referenceRootX = fallbackOrigin.x + com.x
        val referenceRootY = fallbackOrigin.y + com.y
        val referenceRootZ = fallbackOrigin.z + com.z
        val anchors = HashMap<Long, WheelAnchor>(layout.stations.size)
        for (station in layout.stations) {
            anchors[wheelKey(station.side, station.index)] = WheelAnchor(
                hubX = station.center.x + referenceRootX,
                hubY = station.center.y + referenceRootY,
                hubZ = station.center.z + referenceRootZ,
                radius = station.contactRadius,
                chassisId = entity.wheelChassisOwner(station.sourceIndex),
            )
        }
        anchorCache[entity] = anchors
        return anchors
    }

    /**
     * 从轮底点向下找第一块非空气方块。轮式通常第一发就命中；履带视觉半径与物理接触半径差
     * （履带厚度）或雪层/台阶的薄碰撞高度由这段补搜覆盖。
     */
    private fun findSurface(level: ClientLevel, sample: Vec3): Pair<BlockState, Vec3>? {
        var depth = 0.0
        while (depth <= SURFACE_SEARCH_DEPTH + 1.0e-6) {
            val y = sample.y - depth
            val state = level.getBlockState(BlockPos.containing(sample.x, y, sample.z))
            if (!state.isAir) return state to Vec3(sample.x, y, sample.z)
            depth += SURFACE_SEARCH_STEP
        }
        return null
    }

    private fun emitAt(
        entity: VehicleEntity,
        level: ClientLevel,
        sample: Vec3,
        velocity: Vec3,
        speed: Float,
        isTracked: Boolean,
        skidActive: Boolean,
        emitDust: Boolean,
    ) {
        val (state, point) = findSurface(level, sample) ?: return

        if (skidActive && !isTracked) {
            // 摩擦胎烟仅属于轮式橡胶轮胎；履带打滑只保留下方的金属摩擦火花。
            // 与 GroundRunningSound 共用 skidGain 条件；参数沿用旧 wheelEngine。
            val option = CustomCloudOption(0x000000, 200, 1.5f, 0f, cooldown = false, light = false)
            level.addParticle(
                option,
                point.x,
                point.y + 0.1,
                point.z,
                0.0,
                0.0,
                0.0,
            )
        }

        val sandOrSnow = state.`is`(BlockTags.SAND) || state.`is`(BlockTags.SNOW)
        if (emitDust) {
            if (sandOrSnow) {
                val model = Minecraft.getInstance().modelManager.blockModelShaper.getBlockModel(state)
                val color = SpritePixelHelper.getRandomPixelRGB(model.particleIcon, 0)
                val cloud = CustomCloudOption(
                    color,
                    70,
                    0.2f + 10f * speed + Math.random().toFloat() * 2,
                    Math.random().toFloat() * -0.12f,
                    cooldown = false,
                    light = false,
                )
                entity.addRandomParticle(
                    cloud,
                    point.add(0.0, 0.2, 0.0).subtract(velocity.scale(0.05)),
                    speed,
                    level,
                    1,
                    velocity.scale(0.05),
                )
            } else {
                entity.addRandomParticle(
                    BlockParticleOption(ParticleTypes.BLOCK, state),
                    point.add(0.0, 0.1, 0.0),
                    0.2f,
                    level,
                    0f,
                    1,
                )
            }
        }

        // 履带滑移火花也由 skidGain 驱动，不再读取制动键。
        if (isTracked && skidActive && !sandOrSnow &&
            state.`is`(BlockTags.MINEABLE_WITH_PICKAXE)
        ) {
            entity.addRandomParticle(
                ModParticleTypes.FIRE_STAR.get(),
                point.add(0.0, 0.1, 0.0),
                0.25f,
                level,
                0.08f,
                1,
            )
        }
    }

    private fun rotate(q: Quaternionf, x: Double, y: Double, z: Double): Vec3 {
        val v = Vector3f(x.toFloat(), y.toFloat(), z.toFloat())
        q.transform(v)
        return Vec3(v.x.toDouble(), v.y.toDouble(), v.z.toDouble())
    }

    private fun wheelKey(side: WheelSide, index: Int): Long =
        (side.ordinal.toLong() shl 32) or (index.toLong() and 0xFFFF_FFFFL)
}
