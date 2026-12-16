package com.atsuishio.superbwarfare.api.event

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.world.entity.Entity
import net.minecraftforge.eventbus.api.Cancelable
import net.minecraftforge.eventbus.api.Event
import org.jetbrains.annotations.ApiStatus

/**
 * 载具物理生命周期与碰撞事件族（发布于 Forge 事件总线 `MinecraftForge.EVENT_BUS`）。
 */
@ApiStatus.AvailableSince("0.8.10")
abstract class VehiclePhysicsEvent(
    val entity: Entity,
) : Event() {

    /** 若触发实体是 [VehicleEntity] 则返回之，否则为 null（如残骸等其他物理实体）。 */
    val vehicle: VehicleEntity?
        get() = entity as? VehicleEntity

    /**
     * 在实体首次创建并接入物理体之前触发。
     * 取消此事件将阻止物理系统为该实体创建物理体（回退原版逻辑或由附属模组接管）。
     */
    @Cancelable
    class RegisterBody(
        entity: Entity,
        val vehicleId: String,
        val model: VehiclePhysicsModel?,
    ) : VehiclePhysicsEvent(entity)

    /**
     * 在服务端物理体检测到显著碰撞撞击、尚未结算默认撞击扣血前触发。
     * 取消此事件可屏蔽 SuperbWarfare 默认撞击伤害，改由附属模组自定义处理。
     */
    @Cancelable
    class Impact(
        entity: Entity,
        val effectiveImpactMps: Double,
        val closingSpeedMps: Double,
        val contactNormalY: Double,
        val chassisUpY: Double,
        val otherEntity: Entity?,
    ) : VehiclePhysicsEvent(entity)

    /**
     * 在实体从物理系统移除并启动物理体回收后触发。
     */
    class RemoveBody(
        entity: Entity,
    ) : VehiclePhysicsEvent(entity)
}
