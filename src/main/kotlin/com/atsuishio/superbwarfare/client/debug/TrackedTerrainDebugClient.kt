package com.atsuishio.superbwarfare.client.debug

import com.atsuishio.superbwarfare.network.message.receive.TrackedCollisionDebugMessage
import com.atsuishio.superbwarfare.network.message.receive.TrackedTerrainDebugMeshMessage
import com.atsuishio.superbwarfare.physics.tracked.TrackedCollisionDebug
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugMesh
import java.util.concurrent.ConcurrentHashMap

/**
 * Client copy of a Bullet terrain mesh.
 *
 * Nothing here is collision. A missing packet means the line view is empty,
 * not that the server mesh was rebuilt.
 */
object TrackedTerrainDebugClient {
    private class Partial(
        val requestId: Long,
        val contentHash: Long,
        val chunkCount: Int,
        val truncated: Boolean,
        val totalTriangles: Int,
        val chunks: Array<FloatArray?>,
    ) {
        fun complete(): Boolean = chunks.all { it != null }

        fun build(): RenderMesh {
            val width = TrackedTerrainDebugMesh.FLOATS_PER_TRIANGLE
            val count = chunks.sumOf { (it?.size ?: 0) / width }
            val packed = FloatArray(count * width)
            var cursor = 0
            for (chunk in chunks) {
                if (chunk == null) continue
                chunk.copyInto(packed, cursor)
                cursor += chunk.size
            }
            return RenderMesh(requestId, contentHash, truncated, totalTriangles, packed)
        }
    }

    class RenderMesh(
        val requestId: Long,
        val contentHash: Long,
        val truncated: Boolean,
        val totalTriangles: Int,
        val triangles: FloatArray,
    ) {
        val triangleCount: Int get() = triangles.size / TrackedTerrainDebugMesh.FLOATS_PER_TRIANGLE
    }

    private class ShapePartial(
        val epoch: Long,
        val update: Long,
        val chunkCount: Int,
        val truncated: Boolean,
        val chunks: Array<FloatArray?>,
        val origin: FloatArray,
    ) {
        fun complete(): Boolean = chunks.all { it != null }

        fun build(): ShapeView {
            val width = TrackedCollisionDebug.FLOATS_PER_SEGMENT
            val count = chunks.sumOf { (it?.size ?: 0) / width }
            val packed = FloatArray(count * width)
            var cursor = 0
            for (chunk in chunks) {
                if (chunk == null) continue
                chunk.copyInto(packed, cursor)
                cursor += chunk.size
            }
            return ShapeView(epoch, update, truncated, packed, entityId = -1, origin = origin)
        }
    }

    /**
     * Chassis-local edges of one vehicle. [origin] is the chassis body origin in
     * the vehicle data frame; the renderer applies the vehicle's own interpolated
     * transform, so the edges move with the drawn model.
     */
    class ShapeView(
        val epoch: Long,
        val update: Long,
        val truncated: Boolean,
        val segments: FloatArray,
        val entityId: Int = -1,
        val origin: FloatArray = FloatArray(3),
    ) {
        val segmentCount: Int get() = segments.size / TrackedCollisionDebug.FLOATS_PER_SEGMENT
    }

    private val partials = ConcurrentHashMap<Int, Partial>()
    private val ready = ConcurrentHashMap<Int, RenderMesh>()
    private val shapePartials = ConcurrentHashMap<Int, ShapePartial>()
    private val shapes = ConcurrentHashMap<Int, ShapeView>()
    private val shapeHistory = ConcurrentHashMap<Int, ArrayDeque<ShapeView>>()
    private val lastShapeUpdate = ConcurrentHashMap<Int, Long>()
    private val lastShapeEpoch = ConcurrentHashMap<Int, Long>()
    private const val MAX_SHAPE_HISTORY = 16

    fun accept(message: TrackedTerrainDebugMeshMessage) {
        if (message.clear) {
            partials.remove(message.entityId)
            ready.remove(message.entityId)
            return
        }
        if (message.chunkCount <= 0 || message.chunkIndex !in 0 until message.chunkCount) return
        val current = partials[message.entityId]
        val partial = if (
            current == null ||
            current.requestId != message.requestId ||
            current.contentHash != message.contentHash ||
            current.chunkCount != message.chunkCount
        ) {
            Partial(
                message.requestId,
                message.contentHash,
                message.chunkCount,
                message.truncated,
                message.totalTriangles,
                arrayOfNulls(message.chunkCount),
            ).also { partials[message.entityId] = it }
        } else {
            current
        }
        if (message.chunkIndex < partial.chunks.size) partial.chunks[message.chunkIndex] = message.triangles
        if (partial.complete()) {
            ready[message.entityId] = partial.build()
            partials.remove(message.entityId)
        }
    }

    fun acceptShapes(message: TrackedCollisionDebugMessage) {
        if (message.clear) {
            shapePartials.remove(message.entityId)
            shapes.remove(message.entityId)
            shapeHistory.remove(message.entityId)
            lastShapeUpdate.remove(message.entityId)
            lastShapeEpoch.remove(message.entityId)
            return
        }
        if (message.chunkCount <= 0 || message.chunkIndex !in 0 until message.chunkCount) return
        val current = shapePartials[message.entityId]
        val partial = if (
            current == null ||
                current.epoch != message.epoch ||
            current.update != message.update ||
            current.chunkCount != message.chunkCount
        ) {
            ShapePartial(
                message.epoch,
                message.update,
                message.chunkCount,
                message.truncated,
                arrayOfNulls(message.chunkCount),
                floatArrayOf(message.originX, message.originY, message.originZ),
            ).also { shapePartials[message.entityId] = it }
        } else {
            current
        }
        if (message.chunkIndex < partial.chunks.size) partial.chunks[message.chunkIndex] = message.segments
        if (partial.complete()) {
            val built = partial.build()
            val prevUpdate = lastShapeUpdate[message.entityId] ?: Long.MIN_VALUE
            val prevEpoch = lastShapeEpoch[message.entityId] ?: Long.MIN_VALUE
            if (built.update > prevUpdate || (built.update == prevUpdate && built.epoch > prevEpoch)) {
                val view = ShapeView(
                    built.epoch, built.update, built.truncated, built.segments, message.entityId, built.origin,
                )
                shapes[message.entityId] = view
                val queue = shapeHistory.computeIfAbsent(message.entityId) { ArrayDeque(MAX_SHAPE_HISTORY) }
                synchronized(queue) {
                    if (queue.isNotEmpty() && queue.last().update == view.update) {
                        queue.removeLast()
                    }
                    queue.addLast(view)
                    while (queue.size > MAX_SHAPE_HISTORY) queue.removeFirst()
                }
                lastShapeUpdate[message.entityId] = built.update
                lastShapeEpoch[message.entityId] = built.epoch
            }
            shapePartials.remove(message.entityId)
        }
    }

    fun meshCount(): Int = ready.size

    fun shapeCount(): Int = shapes.size

    fun shapesVisible(entityId: Int): Boolean = shapes.containsKey(entityId)

    fun shapesFor(entityId: Int, update: Long): ShapeView? = shapes[entityId]?.takeIf { it.update == update }

    /** 返回任意非履带多体载具已收到的最新非空碰撞箱线框，供 [com.atsuishio.superbwarfare.client.renderer.entity.GeoVehicleRenderer] 渲染。 */
    fun latestShapesFor(entityId: Int): ShapeView? = shapes[entityId]?.takeIf { it.segmentCount > 0 }

    /**
     * 按当前渲染帧的物理帧号 [targetUpdate] 对非履带多体载具 F6 碰撞箱做时间轴对齐与平滑插值，
     * 避免炮塔/炮管/起落架线框与已插值的渲染模型脱节。
     */
    fun sampleShapesFor(entityId: Int, targetUpdate: Double?): ShapeView? {
        if (targetUpdate == null || targetUpdate <= 0.0) return latestShapesFor(entityId)
        val queue = shapeHistory[entityId] ?: return latestShapesFor(entityId)
        val snapshotList = synchronized(queue) {
            if (queue.isEmpty()) return latestShapesFor(entityId)
            queue.toList()
        }
        if (snapshotList.size == 1) return snapshotList[0].takeIf { it.segmentCount > 0 }
        var before: ShapeView? = null
        var after: ShapeView? = null
        for (item in snapshotList) {
            if (item.segmentCount <= 0) continue
            if (item.update <= targetUpdate) {
                before = item
            } else {
                after = item
                break
            }
        }
        if (before != null && after != null && after.update > before.update) {
            if (targetUpdate == before.update.toDouble()) return before
            val alpha = ((targetUpdate - before.update) / (after.update - before.update))
                .coerceIn(0.0, 1.0)
            val fromSnap = TrackedCollisionDebug.Snapshot(
                before.epoch, before.segments, before.truncated,
                before.origin[0], before.origin[1], before.origin[2], before.update,
            )
            val toSnap = TrackedCollisionDebug.Snapshot(
                after.epoch, after.segments, after.truncated,
                after.origin[0], after.origin[1], after.origin[2], after.update,
            )
            val blended = fromSnap.interpolate(toSnap, alpha)
            return ShapeView(
                blended.epoch, blended.update, blended.truncated, blended.segments, entityId,
                floatArrayOf(blended.originX, blended.originY, blended.originZ),
            )
        }
        return (before ?: after ?: latestShapesFor(entityId))?.takeIf { it.segmentCount > 0 }
    }

    fun forEach(draw: (RenderMesh) -> Unit) {
        for (mesh in ready.values) draw(mesh)
    }

    fun forEachShape(draw: (ShapeView) -> Unit) {
        for (shape in shapes.values) draw(shape)
    }

    fun clearAll() {
        partials.clear()
        ready.clear()
        shapePartials.clear()
        shapes.clear()
        shapeHistory.clear()
        lastShapeUpdate.clear()
        lastShapeEpoch.clear()
    }
}
