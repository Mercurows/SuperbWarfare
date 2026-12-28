package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.world.level.levelgen.Heightmap
import kotlin.math.*

/** 只在服务端主线程采样已加载的地形，物理预判由固定翼飞控提供。 */
internal object AircraftTerrainScanner {

    private const val OA_SCAN_INTERVAL = 5
    private const val OA_SCAN_RANGE = 360.0

    private fun VehicleEntity.validAircraftFlightCache(): AircraftTerrainAvoidance.Cache? {
        val dimension = level().dimension().location().toString()
        return aircraftTerrainAvoidanceCache?.takeIf {
            tickCount == it.lastTick + 1 && it.dimension == dimension &&
                (x - it.lastX).pow(2) + (y - it.lastY).pow(2) + (z - it.lastZ).pow(2) < 64.0 * 64.0
        }
    }

    internal fun VehicleEntity.terrainAvoidanceGuidance(
        state: AircraftLoiterController.State, config: AircraftLoiterController.Config,
        predict: (AircraftLoiterController.State, AircraftTerrainAvoidance.Guidance?) -> AircraftLoiterController.State,
    ): AircraftTerrainAvoidance.Guidance? {
        val cached = validAircraftFlightCache()
        val level = level()
        val dimension = level.dimension().location().toString()
        val scanNow = cached == null || tickCount - cached.lastScanTick >= OA_SCAN_INTERVAL
        val horizontalSpeed = hypot(state.vx, state.vz)
        val margin = 10.0 + horizontalSpeed * 0.15 + boundingBox.ysize
        // Origin-centred bounding sphere remains conservative while the aircraft rolls/pitches.
        val bodyX = maxOf(abs(boundingBox.minX - x), abs(boundingBox.maxX - x))
        val bodyY = maxOf(abs(boundingBox.minY - y), abs(boundingBox.maxY - y))
        val bodyZ = maxOf(abs(boundingBox.minZ - z), abs(boundingBox.maxZ - z))
        val bodyRadius = sqrt(bodyX * bodyX + bodyY * bodyY + bodyZ * bodyZ)
        fun terrainHeight(bx: Int, bz: Int): Double? {
            // Never load a chunk just to scan it. Unknown cannot clear a known passage.
            return if (!level.hasChunk(bx shr 4, bz shr 4)) null
            else level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz).toDouble()
        }
        val previous = cached?.guidance
        val observations = if (scanNow) {
            AircraftTerrainAvoidance.scanFlightPath(state, config, previous, margin, OA_SCAN_RANGE, bodyRadius, predict, ::terrainHeight)
        } else emptyList()
        val tailClearance = maxOf(20.0, bodyRadius + horizontalSpeed * OA_SCAN_INTERVAL / 20.0)
        val guidance = AircraftTerrainAvoidance.update(previous, state, observations, tailClearance) {
            previous == null || AircraftTerrainAvoidance.isPassageClear(state, previous, bodyRadius, ::terrainHeight)
        }
        aircraftTerrainAvoidanceCache = AircraftTerrainAvoidance.Cache(guidance, tickCount,
            if (scanNow) tickCount else cached!!.lastScanTick, dimension, x, y, z)
        return guidance
    }
}
