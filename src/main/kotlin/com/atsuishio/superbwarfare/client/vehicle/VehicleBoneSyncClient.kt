package com.atsuishio.superbwarfare.client.vehicle

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.model.SyncedBonePose
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleBoneSync
import com.atsuishio.superbwarfare.network.message.send.VehicleBoneSyncMessage
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.player.Player
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent

/**
 * 客户端侧骨骼同步：
 * - [record] 在渲染线程把主模型渲染姿态里 `SyncedBones` 的**局部姿态**写入实体的
 *   [VehicleEntity.clientSyncedBones]，客户端自己的骨架/OBB 也会读取它；
 * - 客户端 tick 汇总最新快照并发送给服务端（只有驾驶员或无人载具附近的本地玩家发送）。
 */
@net.minecraftforge.fml.common.Mod.EventBusSubscriber(
    modid = Mod.MODID,
    value = [Dist.CLIENT],
    bus = net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus.FORGE
)
object VehicleBoneSyncClient {
    private const val MAX_DISTANCE_SQR = VehicleBoneSync.MAX_BONE_DISTANCE_SQR
    private const val SNAPSHOT_FRESH_TICKS = 3

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return
        val player = mc.player ?: return

        for (entity in level.entitiesForRendering()) {
            if (entity !is VehicleEntity || !entity.isAlive) continue
            if (entity.distanceToSqr(player) > MAX_DISTANCE_SQR) continue
            // 有玩家驾驶时只由驾驶员同步，避免多个客户端互相覆盖。
            val playerDriver = entity.passengers.firstOrNull { it is Player } as? Player
            if (playerDriver != null && playerDriver !== player) continue

            val allowed = entity.boneRuntime.allowedSyncedBones()
            entity.clientBoneSyncNames = if (allowed.isEmpty()) emptyList() else allowed.toList()
            if (allowed.isEmpty()) continue

            val snapshot = entity.clientSyncedBones
            if (snapshot.isEmpty()) continue
            if (entity.tickCount - entity.clientSyncedBoneTick > SNAPSHOT_FRESH_TICKS) continue

            val bones = ArrayList<SyncedBonePose>(allowed.size)
            for (name in allowed) {
                bones.add(snapshot[name] ?: continue)
            }
            if (bones.isEmpty()) continue
            sendPacketToServer(VehicleBoneSyncMessage(entity.uuid, bones))
        }
    }

    /**
     * 在主模型渲染姿态计算完成后调用（渲染线程）：记录 `SyncedBones` 的局部姿态。
     *
     * [VehicleEntity.clientBoneSyncNames] 由客户端 tick 预计算，避免在渲染线程访问载具数据。
     */
    @JvmStatic
    fun record(entity: VehicleEntity, instance: VehicleModelInstance) {
        val names = entity.clientBoneSyncNames
        if (names.isEmpty()) return
        val snapshot = entity.clientSyncedBones
        val fresh = HashMap<String, SyncedBonePose>(names.size)
        for (name in names) {
            val index = instance.getIndex(name)
            if (index < 0) continue
            val bone = instance.getBone(index) ?: continue
            val definition = bone.definition()
            fresh[name] = SyncedBonePose(
                name = name,
                // 相对绑定姿态的平移增量，像素 -> 方块
                tx = (bone.x - definition.bindX()) / 16.0,
                ty = (bone.y - definition.bindY()) / 16.0,
                tz = (bone.z - definition.bindZ()) / 16.0,
                qx = bone.rotation.x.toDouble(),
                qy = bone.rotation.y.toDouble(),
                qz = bone.rotation.z.toDouble(),
                qw = bone.rotation.w.toDouble(),
                sx = bone.xScale.toDouble(),
                sy = bone.yScale.toDouble(),
                sz = bone.zScale.toDouble()
            )
        }
        // 整体替换：模型里不存在的骨骼不会残留上一帧/上一次的旧姿态
        snapshot.clear()
        snapshot.putAll(fresh)
        if (fresh.isNotEmpty()) {
            entity.clientSyncedBoneTick = entity.tickCount
        }
    }
}
