package com.atsuishio.superbwarfare.physics.terrain

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection
import cn.solarmoon.spark_core.physics.terrain.climb.TerrainSamples
import com.atsuishio.superbwarfare.init.ModTags
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos

interface VehicleTerrainSampler {
    fun superbwarfareIgnorePassThrough()
}

internal fun vehicleTerrainSamples(level: PhysicsLevel) = TerrainSamples(level).apply {
    @Suppress("CAST_NEVER_SUCCEEDS") // Implemented by TerrainSamplesMixin.
    (this as VehicleTerrainSampler).superbwarfareIgnorePassThrough()
}

internal fun PhysicsBodyEvent.Collide.isPassThroughContact(): Boolean {
    val section = o2.owner as? PhysicsChunkSection ?: return false
    // Probe just inside the terrain face. The vehicle point can be deep inside
    // another block when the vehicle is already passing through foliage.
    val point = o2Point.getPositionWorld(Vector3f())
    val normal = o2Point.getNormalWorld(Vector3f())
    val pos = terrainFaceBlock(point, normal)
    if (SectionPos.of(pos) != section.sectionPos) return false
    return section.getBlockSnapshot(pos)?.state?.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH) == true
}

internal fun terrainFaceBlock(point: Vector3f, normal: Vector3f): BlockPos =
    BlockPos.containing(point.x - normal.x * 0.01, point.y - normal.y * 0.01, point.z - normal.z * 0.01)
