package com.atsuishio.superbwarfare.client.particle

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModParticleTypes
import com.atsuishio.superbwarfare.physics.GroundVehicleLayouts
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.SpritePixelHelper
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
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
 * - 轮式轮心：与服务端 `GroundVehicleLayouts` 同源的静态轮位 + 同步的悬挂行程；
 * - 车辆速度：`VehicleSnapshot.rigid.velocity`。
 *
 * 因此这里没有精确的接触法线/逐轮载荷/`DriveSpin.slipGain`：沙雪/方块碎屑按旧版规则只依赖
 * 位置、地面方块类型与车速，已足够复刻；履带火花沿用旧版输入位 `drift()` 的语义。
 */
object ClientGroundDust {
    private const val MAX_DISTANCE_SQR = 128.0 * 128.0
    private const val SAMPLE_INSET = 0.06
    private const val SURFACE_SEARCH_STEP = 0.05
    private const val SURFACE_SEARCH_DEPTH = 0.35

    private data class WheelAnchor(
        val hubX: Double,
        val hubY: Double,
        val hubZ: Double,
        val radius: Double,
    )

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
        if (velocity.horizontalDistanceSqr() <= 0.01) return
        if (!pose.render.grounded && !rigid.grounded) return

        val speed = min(velocity.length(), 0.5).toFloat()
        val rotation = rigid.rotation
        val up = rotate(rotation, 0.0, 1.0, 0.0)
        val forward = rotate(rotation, 0.0, 0.0, 1.0)
        val forwardSpeed = velocity.dot(forward)
        val render = pose.render
        val tracked = render.tracked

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
                    emitAt(entity, level, sample, velocity, speed, isTracked = true)
                }
            }
            return
        }

        // 轮式：复用与服务端同源的静态轮位，避免多同步一份 hubLocal。
        val anchors = wheelAnchors(entity, data) ?: return
        // 旧 wheelEngine 的手刹黑烟：upInputDown 是制动/手刹键；另外前进中按后退、
        // 倒车中按前进时新控制器也走反向制动，一并喷烟以避免“踩刹车没烟”的割裂感。
        val braking = data.engineType == EngineType.WHEEL && (
            entity.upInputDown ||
                (forwardSpeed > 0.25 && entity.backInputDown) ||
                (forwardSpeed < -0.25 && entity.forwardInputDown)
            )
        for (state in render.wheels) {
            if (!state.grounded) continue
            val anchor = anchors[wheelKey(state.side, state.index)] ?: continue
            val hub = rigid.position.add(rotate(rotation, anchor.hubX, anchor.hubY, anchor.hubZ))
            val center = hub.add(up.scale(state.suspensionTravel.toDouble()))
            val sample = center.subtract(up.scale(anchor.radius + SAMPLE_INSET))
            emitAt(entity, level, sample, velocity, speed, isTracked = false, brakeSmoke = braking)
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
        brakeSmoke: Boolean = false,
    ) {
        val (state, point) = findSurface(level, sample) ?: return

        if (brakeSmoke) {
            // 旧 wheelEngine 的纯手刹胎烟：黑色 CustomCloud, life 200, size 1.5, gravity 0, 无初速度。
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

        if (state.`is`(BlockTags.SAND) || state.`is`(BlockTags.SNOW)) {
            val model = Minecraft.getInstance().modelManager.blockModelShaper.getBlockModel(state)
            val color = SpritePixelHelper.getRandomPixelRGB(model.particleIcon, 0)
            val cloud = CustomCloudOption(
                color,
                70,
                1f + 7f * speed + Math.random().toFloat() * 2,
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
            return
        }

        entity.addRandomParticle(
            BlockParticleOption(ParticleTypes.BLOCK, state),
            point.add(0.0, 0.1, 0.0),
            0.2f,
            level,
            0f,
            1,
        )

        // 旧版语义：履带车 + 手刹/漂移键 + 水平移动 + 可镐采方块 → 火花。
        if (isTracked && entity.upInputDown && (entity.leftInputDown || entity.rightInputDown) &&
            velocity.horizontalDistanceSqr() > 0.0004 &&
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
