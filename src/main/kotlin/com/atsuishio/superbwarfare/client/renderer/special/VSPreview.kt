package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import org.joml.Quaterniond
import org.joml.Vector3d
import org.valkyrienskies.core.api.ships.ClientShip
import org.valkyrienskies.mod.common.getLoadedShipManagingPos

/** 渲染线程用集装箱所在船的插值姿态绘制整块预览，包括伸出船厂区块的部分。 */
internal object VSPreview {
    fun bounds(level: Level, pos: BlockPos, bounds: AABB): OBB? {
        val ship = level.getLoadedShipManagingPos(pos.x shr 4, pos.z shr 4) as? ClientShip ?: return null
        val transform = ship.renderTransform.shipToWorld
        val center = bounds.center
        val position = transform.transformPosition(Vector3d(center.x, center.y, center.z))
        val extent = transform.getScale(Vector3d()).mul(bounds.xsize * .5, bounds.ysize * .5, bounds.zsize * .5)
        val rotation = transform.getUnnormalizedRotation(Quaterniond()).normalize()
        if (!position.isFinite || !extent.isFinite || !rotation.isFinite) return null
        return OBB(position, extent, rotation, OBB.Part.EMPTY)
    }
}
