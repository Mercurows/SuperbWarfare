package com.atsuishio.superbwarfare.tools

import cn.solarmoon.spark_core.api.terrain.TerrainVoxelDamage
import cn.solarmoon.spark_core.api.terrain.VoxelCarveProfile
import cn.solarmoon.spark_core.api.terrain.VoxelCarveResult
import cn.solarmoon.spark_core.api.terrain.VoxelRaySlice
import cn.solarmoon.spark_core.api.terrain.VoxelSliceVisitor
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.RenderShape
import net.minecraft.world.level.block.SoundType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * SuperbWarfare 与 Spark-Core 16³ 地形微体素破坏系统的桥接与弹道/爆炸/光束几何换算层。
 *
 * 仅在服务端主线程调用 [TerrainVoxelDamage] 公开 API；纯数学换算方法不依赖 Minecraft 运行时，便于 JUnit 单元测试。
 */
object TerrainVoxelDestruction {

    /** 仅当爆炸破坏水平触达半径 <= 此值且非核爆长时程模式时启用外圈微体素削切（覆盖至 Mk82 r≈22）。 */
    const val MAX_EXPLOSION_VOXEL_REACH: Double = 14.0

    /** 单次爆炸最多参与微体素外圈削切的方块数上限，防止打满单区块 512 上限或引发客户端重建抖动。 */
    const val MAX_EXPLOSION_VOXEL_BLOCKS: Int = 512

    /** 启用微体素削切时，爆炸游标额外向外扩展的薄壳厚度（水平 / 垂直，单位：格）。 */
    const val EXPLOSION_RIM_EXTENSION: Double = 0.85
    const val EXPLOSION_RIM_VERTICAL_EXTENSION: Double = 0.65

    /** 冲量/抗性比高于该阈值但未触发整块破坏的方块将被削切面向爆心的球壳缺口。 */
    const val EXPLOSION_RIM_THRESHOLD: Float = 0.22f
    const val EXPLOSION_ROUGHNESS: Float = 0.45f

    /** AP 炮弹/火箭单次碰撞允许连续穿行的最大距离（与旧版 30×0.5m 一致）。 */
    const val AP_PENETRATION_MAX_DISTANCE: Double = 15.0

    /** AP 弹进入实心墙体后遇到超过该长度的连续空气段，视为已穿出墙体背面并立即恢复自由飞行。 */
    const val AP_EXIT_AIR_GAP: Double = 0.35
    const val AP_ROUGHNESS: Float = 0.40f

    /** 光束连续体素段合并容差（相邻实心段空隙 <= 此值合并为一次 carveTunnel）。 */
    private const val BEAM_SEGMENT_MERGE_GAP: Double = 0.25

    /** AP 穿甲微体素穿深结算结果。 */
    data class ApPenetrationResult(
        /** 是否在装甲/不可破坏方块内部停滞（`true` 表示未击穿并应原地引爆）。 */
        val stopped: Boolean,
        /** 穿行结束后剩余的穿甲耐久值。 */
        val remainingDurability: Int,
        /** 停滞位置（盲孔末端）或穿出墙体背面后的恢复飞行起点。 */
        val endPosition: Vec3,
        /** 速度与直击/爆炸伤害的综合保留倍率（`0..1`）。 */
        val speedAndDamageRetention: Double,
        /** 本次穿甲新雕刻出的微体素数量。 */
        val carvedVoxels: Int,
        /** 因雕刻触发整块崩塌的数量。 */
        val collapsedBlocks: Int,
        /** 本次扫描是否实际进入过实心体素。 */
        val penetratedSolid: Boolean
    )

    /** 高能光束微体素烧蚀结算结果。 */
    data class BeamAblationResult(
        /** 烧蚀推进后的光束最终终点（可能停在块内、不可破坏面或最大射程末端）。 */
        val endPosition: Vec3,
        /** 是否因能量耗尽、遇不可破坏方块或方块实体而在实心处截断。 */
        val stoppedInSolid: Boolean,
        /** 截断处的方块命中信息；若光束烧穿全部掩体直达射程末端则为 `null`。 */
        val stopBlockHit: BlockHitResult?,
        /** 本次烧蚀新移除的微体素数量。 */
        val carvedVoxels: Int,
        /** 因烧蚀触发整块崩塌的数量。 */
        val collapsedBlocks: Int
    ) {
        /** 是否实际对地形产生了雕刻或崩塌破坏。 */
        val carved: Boolean get() = carvedVoxels > 0 || collapsedBlocks > 0
    }

    // ==================== 纯数学换算（无 MC 世界依赖，供单元测试直接覆盖） ====================

    /** 根据世界坐标生成稳定的 32-bit 空间种子，保证爆炸跨 tick 分批雕刻的毛刺连续。 */
    @JvmStatic
    fun deterministicSeed(x: Double, y: Double, z: Double, salt: Int = 0): Int {
        var h = salt * 0x9E3779B9.toInt()
        h = mix32(h xor floor(x * 16.0).toInt())
        h = mix32(h xor floor(y * 16.0).toInt())
        h = mix32(h xor floor(z * 16.0).toInt())
        return h
    }

    private fun mix32(v: Int): Int {
        var x = v
        x = (x xor (x ushr 16)) * 0x7FEB352D
        x = (x xor (x ushr 15)) * 0x846CA68B.toInt()
        return x xor (x ushr 16)
    }

    /**
     * 计算爆炸边缘未整块摧毁方块的逐块球壳雕刻半径（传给 `TerrainVoxelDamage.carveSpherePerBlock`）。
     *
     * 采用爆心到目标方块 unit AABB 的最近欧氏距离 `dMin` 叠加按 `force / resistance` 映射的咬入深度，
     * 同时兼容扁椭球弹坑（`verticalScale = 3.0`）与混合材质墙体，确保切面稳定朝向爆心凹陷。
     */
    @JvmStatic
    fun computeExplosionCarveRadius(
        originX: Double,
        originY: Double,
        originZ: Double,
        bx: Int,
        by: Int,
        bz: Int,
        force: Float,
        resistance: Float,
        rimThreshold: Float = EXPLOSION_RIM_THRESHOLD
    ): Float? {
        if (!force.isFinite() || !resistance.isFinite() || force <= 0f || resistance < 0f) return null
        val denom = max(resistance, 0.25f)
        val ratio = force / denom
        if (ratio <= rimThreshold) return null

        val clamped = ((ratio - rimThreshold) / (1f - rimThreshold)).coerceIn(0f, 1f)
        val curved = clamped.toDouble().pow(0.85)
        val biteDepth = 0.10 + curved * 0.62

        val cx = originX.coerceIn(bx.toDouble(), bx + 1.0)
        val cy = originY.coerceIn(by.toDouble(), by + 1.0)
        val cz = originZ.coerceIn(bz.toDouble(), bz + 1.0)
        val dx = originX - cx
        val dy = originY - cy
        val dz = originZ - cz
        val dMin = sqrt(dx * dx + dy * dy + dz * dz)

        return (dMin + biteDepth).toFloat()
    }

    /**
     * 计算位于整块破坏半径之外 `[effectiveRadius, effectiveRadius + rimExtension]` 过渡唇边上的等效削切力。
     */
    @JvmStatic
    fun computeOuterLipForce(
        baseForceAtCenter: Float,
        ellipsoidalDistance: Double,
        effectiveRadius: Double,
        rimExtension: Double = EXPLOSION_RIM_EXTENSION
    ): Float {
        if (rimExtension <= 1e-6 || ellipsoidalDistance < effectiveRadius) return 0f
        val excess = ellipsoidalDistance - effectiveRadius
        if (excess >= rimExtension) return 0f
        val lipFactor = (1.0 - excess / rimExtension).coerceIn(0.0, 1.0)
        // 外圈唇边从内边界的 0.35 平滑衰减至 0，仅够削出参差凹口而不会越界删整块
        return (baseForceAtCenter * 0.35 * lipFactor).toFloat()
    }

    /**
     * 计算 AP 穿甲弹穿过某材质时每米（1 方块实心厚度）的穿甲耐久消耗。
     * 数值量级与旧版 `CannonShellEntity` / `MediumRocketEntity` 的整块消耗保持兼容。
     */
    @JvmStatic
    fun armorCostPerMeter(
        destroyTime: Float,
        canOcclude: Boolean,
        isGlass: Boolean,
        isStone: Boolean,
        isMetal: Boolean
    ): Double {
        val hardness = max(0.0, destroyTime.toDouble())
        var cost = if (canOcclude || isGlass) 5.0 + hardness else 3.0 + hardness
        if (isStone) cost += 5.0
        if (isMetal) cost += 25.0
        return max(2.0, cost)
    }

    /** 计算高能光束烧蚀某材质时每米（1 方块实心厚度）的能量消耗。 */
    @JvmStatic
    fun beamAblationCostPerMeter(
        destroyTime: Float,
        isStone: Boolean,
        isMetal: Boolean
    ): Double {
        val hardness = max(0.0, destroyTime.toDouble())
        return when {
            isMetal -> 24.0 + hardness * 3.0
            isStone -> 8.0 + hardness * 2.0
            else -> 4.0 + hardness
        }
    }

    /** 计算 AP 炮弹穿行 `totalSolidThickness` 米（平均硬度 `avgHardness`）后的速度与伤害保留倍率。 */
    @JvmStatic
    fun computeApRetention(totalSolidThickness: Double, avgHardness: Float): Double {
        if (totalSolidThickness <= 1e-6) return 1.0
        val retainPerMeter = (0.95 - (avgHardness.toDouble() / 100.0).coerceIn(0.0, 0.5)).coerceIn(0.40, 0.96)
        return retainPerMeter.pow(totalSolidThickness)
    }

    /** 计算 20~40mm 机炮（`SmallCannonShellEntity`）撞击不同硬度方块时的定向弹坑深度（米）。 */
    @JvmStatic
    fun computeAutocannonConeDepth(destroyTime: Float): Double {
        val hardness = max(0.0, destroyTime.toDouble())
        return (0.85 / (1.0 + hardness * 0.28)).coerceIn(0.16, 0.85)
    }

    /** 将载具/手持光束的伤害换算为单次或单 tick 烧蚀能量预算（带合理上限防止单 tick 瞬穿百格山体）。 */
    @JvmStatic
    fun computeBeamEnergyBudget(damage: Float, sustained: Boolean, power: Float = 1f): Double {
        if (!damage.isFinite() || damage <= 0f) return 0.0
        val effective = damage.toDouble() * (0.6 + 0.4 * power.coerceIn(0f, 1f))
        return if (sustained) {
            // 持续光束（如歼灭者 Damage=1000, Duration=10）按单 tick 平滑推进约 1.5~4 格石墙
            (sqrt(effective) * 1.45).coerceIn(4.0, 48.0)
        } else {
            // 单发脉冲激光（如汉阳造激光 Damage=40、激光塔 Damage=15）
            (effective * 0.45).coerceIn(3.5, 42.0)
        }
    }

    // ==================== 服务端主线程微体素操作入口 ====================

    /** 判断音效材质是否属于金属/装甲类（与旧版 AP 穿甲与爆炸抗性规则保持一致）。 */
    fun isMetalLike(soundType: SoundType): Boolean =
        soundType === SoundType.METAL ||
            soundType === SoundType.COPPER ||
            soundType === SoundType.NETHERITE_BLOCK ||
            soundType === SoundType.ANVIL ||
            soundType === SoundType.CHAIN

    /** 按方块状态查表换算 AP 弹每米穿甲消耗。 */
    private fun armorCostForState(state: BlockState): Double {
        val sound = state.soundType
        return armorCostPerMeter(
            destroyTime = state.block.defaultDestroyTime(),
            canOcclude = state.canOcclude(),
            isGlass = sound === SoundType.GLASS,
            isStone = sound === SoundType.STONE,
            isMetal = isMetalLike(sound)
        )
    }

    /** 按方块状态查表换算高能光束每米烧蚀能耗。 */
    private fun beamCostForState(state: BlockState): Double {
        val sound = state.soundType
        return beamAblationCostPerMeter(
            destroyTime = state.block.defaultDestroyTime(),
            isStone = sound === SoundType.STONE,
            isMetal = isMetalLike(sound)
        )
    }

    /** 判断方块是否满足 Spark-Core 微体素雕刻前置条件（非空气、无方块实体且使用常规模型渲染）。 */
    private fun isSparkCarvable(state: BlockState): Boolean =
        !state.isAir && !state.hasBlockEntity() && state.renderShape == RenderShape.MODEL

    /** 批量提交爆炸边缘逐块球壳雕刻（4 B/块确定性原语）。 */
    @JvmStatic
    fun carveExplosionRimBatch(
        level: ServerLevel,
        origin: Vec3,
        blockRadii: Map<BlockPos, Float>,
        seed: Int
    ): VoxelCarveResult {
        if (blockRadii.isEmpty()) return VoxelCarveResult.EMPTY
        return TerrainVoxelDamage.carveSpherePerBlock(
            level,
            origin,
            blockRadii,
            VoxelCarveProfile.rough(EXPLOSION_ROUGHNESS, seed)
        )
    }

    /** 机炮（`SmallCannonShellEntity`）命中方块时沿入射方向雕刻紧凑弹坑，连射可自动崩塌拆块。 */
    @JvmStatic
    fun carveAutocannonImpact(
        level: ServerLevel,
        hitResult: BlockHitResult,
        direction: Vec3,
        entryRadius: Float = 0.22f
    ): VoxelCarveResult {
        val pos = hitResult.blockPos
        val state = level.getBlockState(pos)
        val destroySpeed = state.getDestroySpeed(level, pos)
        if (destroySpeed < 0f || state.isAir) return VoxelCarveResult.EMPTY

        val lenSq = direction.lengthSqr()
        val dir = if (lenSq > 1e-10) direction.scale(1.0 / sqrt(lenSq))
        else Vec3.atLowerCornerOf(hitResult.direction.opposite.normal)
        val depth = computeAutocannonConeDepth(state.block.defaultDestroyTime())
        val start = hitResult.location.subtract(dir.scale(0.05))
        val end = hitResult.location.add(dir.scale(depth))
        val seed = deterministicSeed(hitResult.location.x, hitResult.location.y, hitResult.location.z, 0xA10)
        return TerrainVoxelDamage.carveCone(
            level,
            start,
            end,
            entryRadius,
            entryRadius * 0.65f,
            VoxelCarveProfile.rough(0.45f, seed)
        )
    }

    /**
     * AP 穿甲炮弹/火箭连续体素穿深：
     * - 沿 `direction` 调用 [TerrainVoxelDamage.walkSolidSlices] 逐 1/16 格积分剩余实心厚度与材质阻力；
     * - 遇到不可破坏方块或穿深耗尽时精确停于块内，雕刻盲孔并标记 `stopped = true`；
     * - 穿出墙体背面进入开阔空气（空隙 > [AP_EXIT_AIR_GAP]）时立即停止扫描，调用 `carveCone`
     *   雕刻“紧致入孔 + 背面崩落扩口”的通孔，并把弹体送至穿出点继续飞行。
     */
    @JvmStatic
    fun penetrateArmor(
        level: ServerLevel,
        hitLocation: Vec3,
        direction: Vec3,
        durability: Int,
        entryRadius: Float = 0.15f,
        exitRadius: Float = 0.30f,
        maxDistance: Double = AP_PENETRATION_MAX_DISTANCE,
        onTraverseBlock: ((BlockPos) -> Unit)? = null
    ): ApPenetrationResult {
        val lenSq = direction.lengthSqr()
        if (lenSq < 1e-10 || durability <= 0) {
            return ApPenetrationResult(
                stopped = true,
                remainingDurability = 0,
                endPosition = hitLocation,
                speedAndDamageRetention = 1.0,
                carvedVoxels = 0,
                collapsedBlocks = 0,
                penetratedSolid = false
            )
        }
        val dir = direction.scale(1.0 / sqrt(lenSq))
        val nudgeBack = 0.06
        val traceStart = hitLocation.subtract(dir.scale(nudgeBack))
        val traceEnd = hitLocation.add(dir.scale(maxDistance))

        var remaining = durability.toDouble()
        var firstEntryDist = -1.0
        var lastSolidExitDist = -1.0
        var totalSolidThickness = 0.0
        var weightedHardness = 0.0
        var stoppedByWall = false
        var stopDist = nudgeBack
        val uncarvableTraversed = LinkedHashSet<BlockPos>()
        val particleBlocks = LinkedHashSet<BlockPos>()

        TerrainVoxelDamage.walkSolidSlices(level, traceStart, traceEnd, entryRadius, VoxelSliceVisitor { slice: VoxelRaySlice ->
            // 已穿入实心后遇到足够宽的空气间隙 → 已穿出当前墙体背面，停止遍历让弹体恢复正常飞行
            if (firstEntryDist >= 0.0 && slice.startDistance() - lastSolidExitDist > AP_EXIT_AIR_GAP) {
                return@VoxelSliceVisitor false
            }

            val footprint = slice.footprintVoxelCount().coerceAtLeast(1).toDouble()
            var sliceArmorPerMeter = 0.0
            var sliceHardness = 0.0
            val entryCount = slice.entryCount()

            for (i in 0 until entryCount) {
                val pos = slice.blockPos(i)
                val state = slice.blockState(i)
                val destroySpeed = state.getDestroySpeed(level, pos)
                if (destroySpeed < 0f) {
                    stoppedByWall = true
                    stopDist = slice.startDistance()
                    return@VoxelSliceVisitor false
                }
                val frac = slice.solidVoxelCount(i).toDouble() / footprint
                sliceArmorPerMeter += armorCostForState(state) * frac
                sliceHardness += max(0.0, state.block.defaultDestroyTime().toDouble()) * frac
            }

            val thickness = slice.thickness()
            val sliceCost = sliceArmorPerMeter * thickness
            if (firstEntryDist < 0.0) {
                firstEntryDist = slice.startDistance()
            }

            if (sliceCost >= remaining) {
                val partialFrac = if (sliceCost > 1e-9) (remaining / sliceCost).coerceIn(0.0, 1.0) else 0.0
                stopDist = slice.startDistance() + thickness * partialFrac
                lastSolidExitDist = stopDist
                totalSolidThickness += thickness * partialFrac
                weightedHardness += sliceHardness * thickness * partialFrac
                remaining = 0.0
                stoppedByWall = true
                return@VoxelSliceVisitor false
            }

            remaining -= sliceCost
            lastSolidExitDist = slice.endDistance()
            totalSolidThickness += thickness
            weightedHardness += sliceHardness * thickness

            for (i in 0 until entryCount) {
                val pos = slice.blockPos(i)
                val state = slice.blockState(i)
                if (!isSparkCarvable(state)) {
                    uncarvableTraversed.add(pos.immutable())
                }
                if (onTraverseBlock != null && particleBlocks.size < 5) {
                    particleBlocks.add(pos.immutable())
                }
            }
            true
        })

        if (firstEntryDist < 0.0) {
            return ApPenetrationResult(
                stopped = true,
                remainingDurability = durability,
                endPosition = hitLocation,
                speedAndDamageRetention = 1.0,
                carvedVoxels = 0,
                collapsedBlocks = 0,
                penetratedSolid = false
            )
        }

        // 不可微体素雕刻的已击穿方块（如箱子/方块实体）沿用旧版整块破坏，避免炮弹无痕穿箱
        for (pos in uncarvableTraversed) {
            val state = level.getBlockState(pos)
            if (!state.isAir && state.getDestroySpeed(level, pos) >= 0f) {
                level.destroyBlock(pos, true)
            }
        }

        var carvedVoxels = 0
        var collapsedBlocks = 0
        if (lastSolidExitDist > firstEntryDist + 1e-4) {
            val carveStart = traceStart.add(dir.scale(firstEntryDist))
            val carveEnd = traceStart.add(dir.scale(lastSolidExitDist))
            val endR = if (stoppedByWall) entryRadius * 0.75f else exitRadius
            val seed = deterministicSeed(carveStart.x, carveStart.y, carveStart.z, 0xA9F)
            val res = TerrainVoxelDamage.carveCone(
                level,
                carveStart,
                carveEnd,
                entryRadius,
                endR,
                VoxelCarveProfile.rough(AP_ROUGHNESS, seed)
            )
            carvedVoxels = res.newlyCarvedVoxels()
            collapsedBlocks = res.collapsedBlocks()
        }

        if (onTraverseBlock != null) {
            for (pos in particleBlocks) {
                onTraverseBlock(pos)
            }
        }

        val avgHardness = if (totalSolidThickness > 1e-6) (weightedHardness / totalSolidThickness).toFloat() else 1f
        val retention = computeApRetention(totalSolidThickness, avgHardness)
        val endPos = if (stoppedByWall) {
            traceStart.add(dir.scale(stopDist))
        } else {
            // 穿出墙体背面后略微向前推离出口表面，避免下一 tick 立刻复判出口边缘
            traceStart.add(dir.scale(lastSolidExitDist + 0.08))
        }

        return ApPenetrationResult(
            stopped = stoppedByWall,
            remainingDurability = floor(remaining).toInt().coerceAtLeast(0),
            endPosition = endPos,
            speedAndDamageRetention = retention,
            carvedVoxels = carvedVoxels,
            collapsedBlocks = collapsedBlocks,
            penetratedSolid = true
        )
    }

    /**
     * 光束逐片能量预算烧蚀切割：
     * - 沿 `origin → maxEnd` 调用 [TerrainVoxelDamage.walkSolidSlices] 扣减能量预算；
     * - 将途经的连续实心段按段调用 [TerrainVoxelDamage.carveTunnel] 烧出平整通道（`VoxelCarveProfile.CLEAN` 或低毛刺）；
     * - 遇到不可破坏方块、方块实体或能量耗尽时精确截断并返回新的光束终点。
     */
    @JvmStatic
    fun ablateBeam(
        level: ServerLevel,
        origin: Vec3,
        maxEnd: Vec3,
        beamRadius: Float,
        energyBudget: Double,
        roughness: Float = 0f
    ): BeamAblationResult {
        val delta = maxEnd.subtract(origin)
        val totalLen = delta.length()
        if (totalLen < 1e-6 || energyBudget <= 0.0) {
            return BeamAblationResult(maxEnd, false, null, 0, 0)
        }
        val dir = delta.scale(1.0 / totalLen)
        val carveRadius = beamRadius.coerceIn(0.05f, 0.45f)

        var remaining = energyBudget
        var stoppedInSolid = false
        var stopDist = totalLen
        var stopPos: BlockPos? = null
        var stopFace: Direction = Direction.getNearest(-dir.x, -dir.y, -dir.z)

        // 分段记录连续实心烧蚀区间，避免跨越长距离空气时对中间无关方块做无效扫描
        val segments = ArrayList<Pair<Double, Double>>(4)
        var segStart = -1.0
        var segEnd = -1.0

        fun recordSolidSpan(spanStart: Double, spanEnd: Double) {
            if (spanEnd <= spanStart + 1e-5) return
            if (segStart < 0.0) {
                segStart = spanStart
                segEnd = spanEnd
            } else if (spanStart - segEnd <= BEAM_SEGMENT_MERGE_GAP) {
                segEnd = max(segEnd, spanEnd)
            } else {
                segments.add(segStart to segEnd)
                segStart = spanStart
                segEnd = spanEnd
            }
        }

        TerrainVoxelDamage.walkSolidSlices(level, origin, maxEnd, carveRadius, VoxelSliceVisitor { slice: VoxelRaySlice ->
            val footprint = slice.footprintVoxelCount().coerceAtLeast(1).toDouble()
            var sliceCostPerMeter = 0.0
            val entryCount = slice.entryCount()

            for (i in 0 until entryCount) {
                val pos = slice.blockPos(i)
                val state = slice.blockState(i)
                val destroySpeed = state.getDestroySpeed(level, pos)
                if (destroySpeed < 0f || !isSparkCarvable(state)) {
                    stoppedInSolid = true
                    stopDist = slice.startDistance()
                    stopPos = pos.immutable()
                    stopFace = slice.entryFace()
                    return@VoxelSliceVisitor false
                }
                val frac = slice.solidVoxelCount(i).toDouble() / footprint
                sliceCostPerMeter += beamCostForState(state) * frac
            }

            val thickness = slice.thickness()
            val sliceCost = sliceCostPerMeter * thickness
            if (sliceCost >= remaining) {
                val partialFrac = if (sliceCost > 1e-9) (remaining / sliceCost).coerceIn(0.0, 1.0) else 0.0
                stopDist = slice.startDistance() + thickness * partialFrac
                recordSolidSpan(slice.startDistance(), stopDist)
                stoppedInSolid = true
                if (entryCount > 0) {
                    stopPos = slice.blockPos(0).immutable()
                    stopFace = slice.entryFace()
                }
                remaining = 0.0
                return@VoxelSliceVisitor false
            }

            remaining -= sliceCost
            recordSolidSpan(slice.startDistance(), slice.endDistance())
            true
        })

        if (segStart >= 0.0) {
            segments.add(segStart to segEnd)
        }

        var totalCarved = 0
        var totalCollapsed = 0
        val profile = if (roughness <= 1e-4f) {
            VoxelCarveProfile.CLEAN
        } else {
            VoxelCarveProfile.rough(roughness, deterministicSeed(origin.x, origin.y, origin.z, 0xBEA))
        }

        for ((s0, s1) in segments) {
            val p0 = origin.add(dir.scale(s0))
            val p1 = origin.add(dir.scale(s1))
            val res = TerrainVoxelDamage.carveTunnel(level, p0, p1, carveRadius, profile)
            totalCarved += res.newlyCarvedVoxels()
            totalCollapsed += res.collapsedBlocks()
        }

        val endPos = origin.add(dir.scale(min(stopDist, totalLen)))
        val hit = if (stoppedInSolid && stopPos != null) {
            BlockHitResult(endPos, stopFace, stopPos!!, false)
        } else {
            null
        }

        return BeamAblationResult(
            endPosition = endPos,
            stoppedInSolid = stoppedInSolid,
            stopBlockHit = hit,
            carvedVoxels = totalCarved,
            collapsedBlocks = totalCollapsed
        )
    }
}
