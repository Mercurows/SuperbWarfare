package com.atsuishio.superbwarfare.physics.terrain

import cn.solarmoon.spark_core.physics.body.PhysicsBodyEvent
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection
import cn.solarmoon.spark_core.physics.terrain.climb.TerrainSamples
import com.atsuishio.superbwarfare.init.ModTags
import com.jme3.bullet.collision.shapes.CompoundCollisionShape
import com.jme3.math.Vector3f
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import java.util.WeakHashMap

interface VehicleTerrainSampler {
    fun superbwarfareIgnorePassThrough()
}

internal fun vehicleTerrainSamples(level: PhysicsLevel) = TerrainSamples(level).apply {
    @Suppress("CAST_NEVER_SUCCEEDS") // Implemented by TerrainSamplesMixin.
    (this as VehicleTerrainSampler).superbwarfareIgnorePassThrough()
}

// Spark places the section body at its center. BlockShapeManagerMixin keeps each tagged
// block out of merged terrain, so its child's center identifies the block even at edges.
// Cache only local coordinates, never the shape/body/section or a reloadable tag result.
private val childPositions = ThreadLocal.withInitial { WeakHashMap<CompoundCollisionShape, Array<BlockPos>>() }

internal fun terrainChildBlock(shape: CompoundCollisionShape, index: Int, origin: BlockPos): BlockPos? {
    if (index < 0) return null
    val positions = childPositions.get().getOrPut(shape) {
        val children = shape.listChildren()
        val offset = Vector3f()
        Array(children.size) { i ->
            children[i].copyOffset(offset)
            BlockPos.containing(8.0 + offset.x, 8.0 + offset.y, 8.0 + offset.z)
        }
    }
    return positions.getOrNull(index)?.offset(origin)
}

internal fun PhysicsBodyEvent.Collide.passThroughBlock(): BlockPos? {
    val section = o2.owner as? PhysicsChunkSection ?: return null
    val shape = o2.collisionShape as? CompoundCollisionShape
    val pos = shape?.let { terrainChildBlock(it, o2Point.triangleIndex, section.sectionPos.origin()) }
        ?: terrainFaceBlock(o2Point.getPositionWorld(Vector3f()), o2Point.getNormalWorld(Vector3f()))
    if (SectionPos.of(pos) != section.sectionPos) return null
    return pos.takeIf { section.getBlockSnapshot(it)?.state?.`is`(ModTags.Blocks.VEHICLE_PASS_THROUGH) == true }
}

internal fun terrainFaceBlock(point: Vector3f, normal: Vector3f): BlockPos =
    BlockPos.containing(point.x - normal.x * 0.01, point.y - normal.y * 0.01, point.z - normal.z * 0.01)
