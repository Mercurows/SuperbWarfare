package com.atsuishio.superbwarfare.compat.aeronautics

import com.atsuishio.superbwarfare.compat.sable.SableQueries
import com.atsuishio.superbwarfare.tools.OBB
import dev.ryanhcode.sable.sublevel.ClientSubLevel
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.joml.Quaterniond
import org.joml.Vector3d

@OnlyIn(Dist.CLIENT)
object SablePreview {
    @JvmStatic
    fun bounds(level: Level, pos: BlockPos, bounds: AABB): OBB? {
        val owner = SableQueries.owner(level, pos) as? ClientSubLevel ?: return null
        val pose = owner.renderPose(Minecraft.getInstance().timer.getGameTimeDeltaPartialTick(true))
        if (!pose.rigid()) return null
        val center = pose.transformPosition(bounds.center)
        return OBB(Vector3d(center.x, center.y, center.z),
            Vector3d(bounds.xsize, bounds.ysize, bounds.zsize).mul(.5),
            Quaterniond(pose.orientation()).normalize(), OBB.Part.EMPTY)
    }
}
