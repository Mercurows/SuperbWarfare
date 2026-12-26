package com.atsuishio.superbwarfare.compat.valkyrienskies

import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.compat.movingplatform.MovingPlatformCompat.BlockTransformCache
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.fml.ModList
import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Vector3d
import java.util.function.Predicate
import kotlin.math.atan2
import kotlin.math.hypot

object ValkyrienSkiesCompat {
    @Volatile
    internal var api: VSBindings? = null
        private set

    internal fun initialize() {
        if (hasMod() && api == null) api = VSBindings()
    }

    @JvmStatic
    fun hasMod() = ModList.get().isLoaded(CompatHolder.VALKYRIEN_SKIES)

    private fun Vec3.vector() = Vector3d(x, y, z)
    private fun Vector3d.minecraft() = Vec3(x, y, z)

    // Keep the old BlockPos(toInt(), ...) semantics, including negative fractional positions.
    private fun VSBindings.ship(level: Level, pos: Vec3) =
        managing(level, pos.x.toInt() shr 4, pos.z.toInt() shr 4)

    private fun entityTransform(entity: Entity): Matrix4dc? {
        val vs = api ?: return null
        val ship = vs.managing(entity.level(), entity.blockX shr 4, entity.blockZ shr 4) ?: return null
        return vs.toWorld(ship)
    }

    @JvmStatic
    fun adjustMovementForShipCollisions(entity: Entity, movement: Vec3, boundingBox: AABB, level: Level) =
        api?.adjust(entity, movement, boundingBox, level) ?: movement

    @JvmStatic
    fun toWorldSpace(level: Level, pos: Vec3): Vec3 {
        val vs = api ?: return pos
        if (level !is ServerLevel) return pos
        val ship = vs.ship(level, pos) ?: return pos
        return vs.toWorld(ship)?.transformPosition(pos.vector())?.minecraft() ?: pos
    }

    @JvmStatic
    fun toWorldSpace(entity: Entity) = toWorldPos(entity.position(), entity)

    @JvmStatic
    fun toWorldPos(pos: Vec3, entity: Entity) =
        entityTransform(entity)?.transformPosition(pos.vector())?.minecraft() ?: pos

    @JvmStatic
    fun toWorldDirection(entity: Entity, localDir: Vec3) =
        entityTransform(entity)?.transformDirection(localDir.vector())?.minecraft() ?: localDir

    @JvmStatic
    fun toShipSpace(level: Level, pos: Vec3): Vec3 {
        val vs = api ?: return pos
        if (level !is ServerLevel) return pos
        val ship = vs.ship(level, pos) ?: return pos
        return vs.toLocal(ship)?.transformPosition(pos.vector())?.minecraft() ?: pos
    }

    @JvmStatic
    fun getShipYaw(level: Level, pos: Vec3): Double? {
        val vs = api ?: return null
        if (level !is ServerLevel) return null
        val ship = vs.ship(level, pos) ?: return null
        val forward = vs.toWorld(ship)?.transformDirection(Vector3d(0.0, 0.0, -1.0)) ?: return null
        return Math.toDegrees(atan2(-forward.x, forward.z)) + 180.0
    }

    @JvmStatic
    fun getShipYaw(entity: Entity): Float? {
        val forward = entityTransform(entity)?.transformDirection(Vector3d(0.0, 0.0, 1.0)) ?: return null
        return Math.toDegrees(atan2(-forward.x, forward.z)).toFloat()
    }

    @JvmStatic
    fun getShipPitch(entity: Entity): Float? {
        val forward = entityTransform(entity)?.transformDirection(Vector3d(0.0, 0.0, 1.0)) ?: return null
        return Math.toDegrees(atan2(-forward.y, hypot(forward.x, forward.z))).toFloat()
    }

    @JvmStatic
    fun getShipRoll(entity: Entity): Float? {
        val up = entityTransform(entity)?.transformDirection(Vector3d(0.0, 1.0, 0.0)) ?: return null
        return Math.toDegrees(atan2(up.x, up.y)).toFloat()
    }

    @JvmStatic
    fun toWorldDirection(level: Level, pos: Vec3, localDir: Vec3): Vec3 {
        val vs = api ?: return localDir
        val ship = vs.ship(level, pos) ?: return localDir
        return vs.toWorld(ship)?.transformDirection(localDir.vector())?.minecraft() ?: localDir
    }

    @JvmStatic
    fun toShipDirection(level: Level, pos: Vec3, worldDir: Vec3): Vec3 {
        val vs = api ?: return worldDir
        val ship = vs.ship(level, pos) ?: vs.intersecting(level, AABB(pos, pos).inflate(2.0))?.firstOrNull()
            ?: return worldDir
        return vs.toLocal(ship)?.transformDirection(worldDir.vector())?.minecraft() ?: worldDir
    }

    class ShipTransformCache private constructor(private val entries: List<Pair<Matrix4dc, Any>>) : BlockTransformCache {
        val isEmpty get() = entries.isEmpty()

        companion object {
            private val EMPTY = ShipTransformCache(emptyList())

            @JvmStatic
            fun create(level: Level, explosionAABB: AABB): ShipTransformCache {
                val vs = api ?: return EMPTY
                if (level !is ServerLevel) return EMPTY
                val ships = vs.intersecting(level, explosionAABB) ?: return EMPTY
                return ShipTransformCache(ships.mapNotNull { ship ->
                    ship ?: return@mapNotNull null
                    val matrix = vs.toLocal(ship) ?: return@mapNotNull null
                    val box = vs.bounds(ship) ?: return@mapNotNull null
                    matrix to box
                })
            }
        }

        override fun toLocalBlock(worldPos: BlockPos) = toShipSpace(worldPos)

        fun toShipSpace(worldPos: BlockPos): BlockPos? {
            val vs = api ?: return null
            if (isEmpty) return null
            val point = Vec3.atCenterOf(worldPos)
            for ((matrix, box) in entries) {
                if (vs.contains(box, point.x, point.y, point.z)) {
                    return BlockPos.containing(matrix.transformPosition(point.vector()).minecraft())
                }
            }
            return null
        }
    }

    @JvmStatic
    fun rayTraceShipBlocks(
        level: Level,
        startVec: Vec3,
        endVec: Vec3,
        ignorePredicate: Predicate<BlockState>
    ): Pair<Vec3, BlockPos>? {
        val vs = api ?: return null
        if (level !is ServerLevel) return null
        val ships = vs.intersecting(level, AABB(startVec, endVec).inflate(1.0)) ?: return null
        var closestDistSqr = Double.MAX_VALUE
        var closestHit: Pair<Vec3, BlockPos>? = null
        for (ship in ships) {
            ship ?: continue
            val matrix = vs.toLocal(ship) ?: continue
            val shipLevel = vs.level(level.server, ship) ?: continue
            val hit = rayTraceSingleShip(matrix, shipLevel, startVec, endVec, ignorePredicate) ?: continue
            val distance = startVec.distanceToSqr(hit.first)
            if (distance < closestDistSqr) {
                closestDistSqr = distance
                closestHit = hit
            }
        }
        return closestHit
    }

    /**
     * 对单个船舶进行射线检测。
     * 将射线转换到船舶空间，在船舶维度中使用与原版世界相同的 DDA 方块遍历进行射线追踪，
     * 然后将命中转换回世界空间。
     *
     * 使用 [com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection.Companion.performRayTrace]
     * 在船舶维度上进行射线追踪，以避免 VS 对 Level.clip() 的 mixin 拦截产生递归。
     */
    private fun rayTraceSingleShip(
        worldToShip: Matrix4dc,
        shipLevel: ServerLevel,
        startVec: Vec3,
        endVec: Vec3,
        ignorePredicate: Predicate<BlockState>
    ): Pair<Vec3, BlockPos>? {
        return try {
            // 将射线转换到船舶空间
            val shipStart = startVec.vector().also { worldToShip.transformPosition(it) }.minecraft()
            val shipEnd = endVec.vector().also { worldToShip.transformPosition(it) }.minecraft()

            // 在船舶维度中进行方块射线追踪（使用与原版世界相同的 DDA 遍历逻辑）
            val shipContext = ClipContext(
                shipStart, shipEnd,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                null
            )
            val shipResult = IAdvancedHitDetection.performRayTrace(
                shipContext,
                { rayTraceContext, blockPos ->
                    val blockState: BlockState = shipLevel.getBlockState(blockPos)
                    if (ignorePredicate.test(blockState)) return@performRayTrace null
                    val fluidState = shipLevel.getFluidState(blockPos)
                    val blockShape = rayTraceContext.getBlockShape(blockState, shipLevel, blockPos)
                    val blockResult = shipLevel.clipWithInteractionOverride(
                        rayTraceContext.from, rayTraceContext.to, blockPos, blockShape, blockState
                    )
                    val fluidShape = rayTraceContext.getFluidShape(fluidState, shipLevel, blockPos)
                    val fluidResult = fluidShape.clip(rayTraceContext.from, rayTraceContext.to, blockPos)
                    val blockDistance = blockResult?.let { rayTraceContext.from.distanceToSqr(it.location) }
                        ?: Double.MAX_VALUE
                    val fluidDistance = fluidResult?.let { rayTraceContext.from.distanceToSqr(it.location) }
                        ?: Double.MAX_VALUE
                    if (blockDistance <= fluidDistance) blockResult else fluidResult
                },
                { rayTraceContext ->
                    val vec3 = rayTraceContext.from.subtract(rayTraceContext.to)
                    BlockHitResult.miss(
                        rayTraceContext.to,
                        net.minecraft.core.Direction.getNearest(vec3.x, vec3.y, vec3.z),
                        BlockPos.containing(rayTraceContext.to)
                    )
                }
            )

            if (shipResult.type == HitResult.Type.MISS) return null

            // 将命中位置转换回世界空间
            // 使用 worldToShip 的逆矩阵而不是 shipToWorld，确保使用完全一致的坐标系统
            val worldPos = worldToShip
                .invert(Matrix4d())
                .transformPosition(shipResult.location.vector())
            val worldHitPos = Vec3(worldPos.x, worldPos.y, worldPos.z)
            val worldBlockPos = BlockPos.containing(worldHitPos)

            Pair(worldHitPos, worldBlockPos)
        } catch (_: Exception) {
            null
        }
    }
}
