package com.atsuishio.superbwarfare.compat.sable

import com.atsuishio.superbwarfare.compat.aeronautics.rigid
import com.atsuishio.superbwarfare.compat.sable.SableCompatHandler.MuzzleLightFrame
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection
import com.atsuishio.superbwarfare.tools.CustomExplosion
import dev.ryanhcode.sable.companion.SableCompanion
import dev.ryanhcode.sable.companion.math.BoundingBox3d
import dev.ryanhcode.sable.sublevel.SubLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.Position
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.ClipContext.Block
import net.minecraft.world.level.ClipContext.Fluid
import net.minecraft.world.level.ExplosionDamageCalculator
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import org.joml.Vector3d
import java.util.function.Predicate

object SableQueries {

    /** 枪口到持枪者眼睛的合理上限。 */
    private const val MAX_MUZZLE_DISTANCE = 32.0

    /**
     * 把枪口、眼睛和视线换算到 sublevel 的 plot 空间，供结构内部的方块碰撞检测使用。
     *
     * 实体/相机位于逻辑世界空间，而 sublevel 的方块位于 plot 空间。枪口采样点可能来自
     * 任一空间（第三人称模型矩阵、服务端同步等来源不同），这里按“离眼睛更近”判定实际空间；
     * 两个候选都远离眼睛时返回 null，让调用方回退到安全的默认路径。
     */
    @JvmStatic
    fun muzzleLightFrame(holder: Entity, eye: Vec3, muzzle: Vec3, direction: Vec3): MuzzleLightFrame? {
        val subLevel = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(holder) ?: return null
        val pose = subLevel.logicalPose() ?: return null

        val eyePlot = pose.transformPositionInverse(eye)
        val muzzleAsLogical = pose.transformPositionInverse(muzzle)
        val plotMuzzle = if (muzzleAsLogical.distanceToSqr(eyePlot) <= muzzle.distanceToSqr(eyePlot)) {
            muzzleAsLogical
        } else {
            muzzle
        }
        if (plotMuzzle.distanceToSqr(eyePlot) > MAX_MUZZLE_DISTANCE * MAX_MUZZLE_DISTANCE) return null

        val plotDirection = pose.transformNormalInverse(direction)
        if (plotDirection.lengthSqr() < 1.0E-8) return null
        return MuzzleLightFrame(eyePlot, plotMuzzle, plotDirection.normalize())
    }

    /** 把 plot 空间中的点转回渲染用的逻辑世界空间。 */
    @JvmStatic
    fun muzzleLightPointToWorld(holder: Entity, point: Vec3): Vec3? {
        val pose = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(holder)?.logicalPose() ?: return null
        return pose.transformPosition(point)
    }

    /** 把 plot 空间中的方向转回渲染用的逻辑世界空间。 */
    @JvmStatic
    fun muzzleLightDirectionToWorld(holder: Entity, direction: Vec3): Vec3? {
        val pose = SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(holder)?.logicalPose() ?: return null
        val worldDirection = pose.transformNormal(direction)
        return if (worldDirection.lengthSqr() < 1.0E-8) null else worldDirection.normalize()
    }

    @JvmStatic
    fun collectSubLevelBlockCollisions(level: Level, worldSearchBox: AABB, targetList: MutableList<AABB>) {
        try {
            val searchBounds = BoundingBox3d(
                worldSearchBox.minX, worldSearchBox.minY, worldSearchBox.minZ,
                worldSearchBox.maxX, worldSearchBox.maxY, worldSearchBox.maxZ
            )
            val subLevels = SableCompanion.INSTANCE.getAllIntersecting(level, searchBounds)
            for (subLevelAccess in subLevels) {
                val subLevel = subLevelAccess as? SubLevel ?: continue
                val subLevelWorld = subLevel.level ?: continue
                val pose = subLevelAccess.logicalPose()

                val localCenter = JOMLConversion.toJOML(worldSearchBox.center).let {
                    pose.transformPositionInverse(it)
                }
                val hw = worldSearchBox.xsize / 2.0
                val hh = worldSearchBox.ysize / 2.0
                val hd = worldSearchBox.zsize / 2.0
                val localSearchBox = AABB(
                    localCenter.x - hw, localCenter.y - hh, localCenter.z - hd,
                    localCenter.x + hw, localCenter.y + hh, localCenter.z + hd
                )

                for (shape in subLevelWorld.getBlockCollisions(null, localSearchBox)) {
                    for (aabb in shape.toAabbs()) {
                        targetList.add(transformAabbToWorld(pose, aabb))
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun owner(level: Level, pos: BlockPos): SubLevel? {
        val ship = SableCompanion.INSTANCE.getContaining(level, pos) as? SubLevel ?: return null
        return ship.takeIf { it.level === level && !it.isRemoved && it.logicalPose().rigid() }
    }

    @JvmStatic
    fun pose(level: Level, anchor: Vec3) = owner(level, BlockPos.containing(anchor))?.logicalPose()

    @JvmStatic
    fun rayTracePlatforms(world: Level, from: Vec3, to: Vec3, ignore: Predicate<BlockState>): BlockHitResult? {
        val ray = AABB(from, to).inflate(1e-6)
        val bounds = BoundingBox3d(ray.minX, ray.minY, ray.minZ, ray.maxX, ray.maxY, ray.maxZ)
        var nearest: BlockHitResult? = null
        var distance = Double.POSITIVE_INFINITY
        for (candidate in SableCompanion.INSTANCE.getAllIntersecting(world, bounds)) {
            val ship = candidate as? SubLevel ?: continue
            if (ship.isRemoved || ship.level !== world) continue
            val pose = ship.logicalPose()
            if (!pose.rigid()) continue
            val context = ClipContext(pose.transformPositionInverse(from), pose.transformPositionInverse(to),
                Block.COLLIDER, Fluid.NONE, CollisionContext.empty())
            val plot = ship.plot
            val hit = IAdvancedHitDetection.performRayTrace<BlockHitResult?>(context, { rayContext, pos ->
                val chunkPos = ChunkPos(pos)
                val chunk = plot.getChunk(plot.toLocal(chunkPos)) ?: return@performRayTrace null
                val state = chunk.getBlockState(pos)
                if (state.isAir || ignore.test(state)) return@performRayTrace null
                val shape = rayContext.getBlockShape(state, world, pos)
                world.clipWithInteractionOverride(rayContext.from, rayContext.to, pos.immutable(), shape, state)
            }, { null }) ?: continue
            val point = pose.transformPosition(hit.location)
            val d = from.distanceToSqr(point)
            if (d >= distance) continue
            val normal = pose.transformNormal(Vec3.atLowerCornerOf(hit.direction.normal))
            nearest = BlockHitResult(point, Direction.getNearest(normal.x, normal.y, normal.z), hit.blockPos, hit.isInside)
            distance = d
        }
        return nearest
    }

    /**
     * 对Sable物理结构（SubLevel等）上的方块执行爆炸破坏处理。
     *
     * 工作原理：
     * 1. 查找爆炸范围内所有相交的SubLevel
     * 2. 对每个SubLevel，将爆炸中心变换到局部空间
     * 3. 在局部空间内遍历方块，变换回世界空间检查扁平化距离
     * 4. 复用与CustomExplosion一致的抗力/伤害计算公式
     * 5. 对通过判定的方块，调用onExplosionHit在SubLevel世界中摧毁并生成掉落物
     * 6. 将掉落物位置变换到世界空间，在主世界中生成物品实体
     *
     * @param world 主世界Level（用于查找SubLevel和生成掉落物）
     * @param center 爆炸中心的世界坐标
     * @param radius 爆炸半径
     * @param damage 爆炸伤害值（影响方块破坏力度计算）
     * @param explosion 爆炸实例（用于shouldBlockExplode和onExplosionHit回调）
     * @param damageCalculator 爆炸伤害计算器
     */
    @JvmStatic
    fun processExplosionOnSubLevels(
        world: Level,
        center: Vec3,
        radius: Float,
        damage: Float,
        explosion: CustomExplosion,
        damageCalculator: ExplosionDamageCalculator,
        blockDestructionRadius: Float?,
        spherical: Boolean,
        dropBlocks: Boolean
    ) {
        try {
            val reach = blockDestructionRadius ?: (0.6f * radius)
            val verticalScale = if (spherical) 1f else 3f
            val searchAABB = AABB(
                center.x - reach, center.y - reach, center.z - reach,
                center.x + reach, center.y + reach, center.z + reach
            )
            val searchBounds = BoundingBox3d(
                searchAABB.minX, searchAABB.minY, searchAABB.minZ,
                searchAABB.maxX, searchAABB.maxY, searchAABB.maxZ
            )
            val subLevels = SableCompanion.INSTANCE.getAllIntersecting(world, searchBounds)

            for (subLevelAccess in subLevels) {
                val subLevel = subLevelAccess as? SubLevel ?: continue
                val subLevelWorld = subLevel.level ?: continue
                val pose = subLevelAccess.logicalPose()

                // 将爆炸中心变换到SubLevel的局部空间
                val localCenterJOML = pose.transformPositionInverse(
                    Vector3d(center.x, center.y, center.z)
                )
                val localCenter = Vec3(localCenterJOML.x, localCenterJOML.y, localCenterJOML.z)

                // Intersect the explosion bounds with this plot before reading any block states.
                val bounds = subLevel.plot.boundingBox ?: continue
                val min = BlockPos.containing(localCenter.x - reach, localCenter.y - reach, localCenter.z - reach)
                val max = BlockPos.containing(localCenter.x + reach, localCenter.y + reach, localCenter.z + reach)
                val minX = maxOf(min.x, bounds.minX())
                val minY = maxOf(min.y, bounds.minY())
                val minZ = maxOf(min.z, bounds.minZ())
                val maxX = minOf(max.x, bounds.maxX())
                val maxY = minOf(max.y, bounds.maxY())
                val maxZ = minOf(max.z, bounds.maxZ())
                if (minX > maxX || minY > maxY || minZ > maxZ) continue

                val random = subLevelWorld.random
                val qualified = mutableListOf<BlockPos>()
                for (localBlockPos in BlockPos.betweenClosed(minX, minY, minZ, maxX, maxY, maxZ)) {
                    val blockState = subLevelWorld.getBlockState(localBlockPos)
                    if (blockState.isAir) continue
                    var resistance = blockState.block.defaultDestroyTime()
                    if (resistance < 0f) continue
                    val soundType = blockState.getSoundType(subLevelWorld, localBlockPos, explosion.directSourceEntity)
                    if (soundType === SoundType.METAL || soundType === SoundType.COPPER ||
                        soundType === SoundType.NETHERITE_BLOCK) resistance *= 3f

                    val worldBlockCenter = pose.transformPosition(
                        Vector3d(localBlockPos.x + 0.5, localBlockPos.y + 0.5, localBlockPos.z + 0.5)
                    )
                    val dx = worldBlockCenter.x - center.x
                    val dy = worldBlockCenter.y - center.y
                    val dz = worldBlockCenter.z - center.z
                    val distanceSquared = dx * dx + dy * dy + dz * dz
                    val blockDistanceSquared = distanceSquared + (verticalScale - 1f) * dy * dy
                    val effectiveRadius = blockDestructionRadius?.toDouble() ?: run {
                        var legacy = 0.4 * radius
                        if (distanceSquared > radius * radius * 0.15) {
                            legacy += (random.nextDouble() - 0.5) * radius * 0.2
                        }
                        legacy * 1.2
                    }
                    val falloff = 1.0 - blockDistanceSquared / (effectiveRadius * effectiveRadius)
                    if (falloff <= 0.0) continue
                    val force = (radius * (0.25f + random.nextFloat() * 0.15f) * 0.02f * damage * falloff).toFloat()
                    if (force > resistance && damageCalculator.shouldBlockExplode(
                            explosion, subLevelWorld, localBlockPos, blockState, force
                        )) {
                        qualified.add(localBlockPos.immutable())
                    }
                }

                // 摧毁SubLevel上的方块，并将掉落物生成在主世界中
                for (localBlockPos in qualified) {
                    val blockState = subLevelWorld.getBlockState(localBlockPos)
                    if (blockState.isAir) continue
                    if (!dropBlocks) {
                        explosion.removeBlockWithoutDrops(subLevelWorld, localBlockPos, blockState)
                        continue
                    }

                    // 计算掉落物应生成的世界坐标
                    val localDropCenter = Vector3d(
                        localBlockPos.x + 0.5, localBlockPos.y + 0.5, localBlockPos.z + 0.5
                    )
                    val worldDropCenter = pose.transformPosition(localDropCenter)
                    val worldDropPos = BlockPos.containing(
                        worldDropCenter.x, worldDropCenter.y, worldDropCenter.z
                    )

                    // 收集掉落物，然后在主世界中生成
                    val dropList = mutableListOf<Pair<ItemStack, BlockPos>>()
                    blockState.onExplosionHit(subLevelWorld, localBlockPos, explosion) { stack, _ ->
                        addOrAppendStack(dropList, stack, worldDropPos)
                    }

                    for ((stack, pos) in dropList) {
                        net.minecraft.world.level.block.Block.popResource(world, pos, stack)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    /**
     * 合并可堆叠的掉落物，与CustomExplosion.addOrAppendStack逻辑一致
     */
    private fun addOrAppendStack(
        drops: MutableList<Pair<ItemStack, BlockPos>>,
        stack: ItemStack,
        pos: BlockPos
    ) {
        for (i in drops.indices) {
            val pair = drops[i]
            val itemstack = pair.first
            if (ItemEntity.areMergable(itemstack, stack)) {
                drops[i] = Pair(
                    ItemEntity.merge(itemstack, stack, 16),
                    pair.second
                )
                if (stack.isEmpty) {
                    return
                }
            }
        }
        drops.add(Pair(stack, pos))
    }

    @JvmStatic
    fun isOnSubLevelGround(level: Level, testObbAabb: AABB): Boolean {
        return try {
            val searchBounds = BoundingBox3d(
                testObbAabb.minX, testObbAabb.minY, testObbAabb.minZ,
                testObbAabb.maxX, testObbAabb.maxY, testObbAabb.maxZ
            )
            val subLevels = SableCompanion.INSTANCE.getAllIntersecting(level, searchBounds)
            for (subLevelAccess in subLevels) {
                val subLevel = subLevelAccess as? SubLevel ?: continue
                val subLevelWorld = subLevel.level ?: continue
                val pose = subLevelAccess.logicalPose()

                val localCenter = JOMLConversion.toJOML(testObbAabb.center).let {
                    pose.transformPositionInverse(it)
                }
                val localBox = AABB(
                    localCenter.x - testObbAabb.xsize / 2.0,
                    localCenter.y - testObbAabb.ysize / 2.0,
                    localCenter.z - testObbAabb.zsize / 2.0,
                    localCenter.x + testObbAabb.xsize / 2.0,
                    localCenter.y + testObbAabb.ysize / 2.0,
                    localCenter.z + testObbAabb.zsize / 2.0
                )

                for (pos in BlockPos.betweenClosedStream(
                    BlockPos.containing(localBox.minX, localBox.minY, localBox.minZ),
                    BlockPos.containing(localBox.maxX, localBox.maxY, localBox.maxZ)
                )) {
                    val state = subLevelWorld.getBlockState(pos)
                    if (!state.isAir) {
                        val shape = state.getCollisionShape(subLevelWorld, pos)
                        if (!shape.isEmpty) return true
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun transformAabbToWorld(pose: dev.ryanhcode.sable.companion.math.Pose3dc, local: AABB): AABB {
        val corners = arrayOf(
            Vector3d(local.minX, local.minY, local.minZ),
            Vector3d(local.minX, local.minY, local.maxZ),
            Vector3d(local.minX, local.maxY, local.minZ),
            Vector3d(local.minX, local.maxY, local.maxZ),
            Vector3d(local.maxX, local.minY, local.minZ),
            Vector3d(local.maxX, local.minY, local.maxZ),
            Vector3d(local.maxX, local.maxY, local.minZ),
            Vector3d(local.maxX, local.maxY, local.maxZ),
        )
        var wxMin = Double.MAX_VALUE
        var wyMin = Double.MAX_VALUE
        var wzMin = Double.MAX_VALUE
        var wxMax = -Double.MAX_VALUE
        var wyMax = -Double.MAX_VALUE
        var wzMax = -Double.MAX_VALUE
        for (c in corners) {
            val w = pose.transformPosition(c)
            if (w.x < wxMin) wxMin = w.x
            if (w.y < wyMin) wyMin = w.y
            if (w.z < wzMin) wzMin = w.z
            if (w.x > wxMax) wxMax = w.x
            if (w.y > wyMax) wyMax = w.y
            if (w.z > wzMax) wzMax = w.z
        }
        return AABB(wxMin, wyMin, wzMin, wxMax, wyMax, wzMax)
    }

    private object JOMLConversion {
        fun toJOML(pos: Position): Vector3d {
            return Vector3d(pos.x(), pos.y(), pos.z())
        }
    }
}
