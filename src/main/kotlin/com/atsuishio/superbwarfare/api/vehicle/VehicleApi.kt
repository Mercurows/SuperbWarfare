package com.atsuishio.superbwarfare.api.vehicle

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.CustomData
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.entity.projectile.BasicProjectileEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.TestLoader
import com.atsuishio.superbwarfare.item.container.ContainerBlockItem
import com.atsuishio.superbwarfare.resource.vehicle.DefaultVehicleResource
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.ItemStack
import org.jetbrains.annotations.ApiStatus
import java.util.Collections

/**
 * 面向附属模组开放的载具数据、实体构建与扩展包查询门面 API（Java / Kotlin 双友好）。
 */
@ApiStatus.AvailableSince("0.8.10")
object VehicleApi {

    /** 获取载具实体的规范注册 ID（如 `myaddon:leopard_2a7`）。 */
    @JvmStatic
    fun getRegistryId(entity: Entity): String = VehicleData.getRegistryId(entity.type)

    /** 获取实体类型的规范注册 ID。 */
    @JvmStatic
    fun getRegistryId(type: EntityType<*>): String = VehicleData.getRegistryId(type)

    /** 获取已加载的全部数据包载具 ID 集合（含附属模组命名空间）。 */
    @JvmStatic
    fun getAllVehicleIds(): Set<String> = Collections.unmodifiableSet(VehiclePhysicsRegistry.vehicleIds())

    /** 读取指定 ID 的数据包默认载具配置。 */
    @JvmStatic
    fun getDefaultVehicleData(vehicleId: String): DefaultVehicleData? = VehiclePhysicsRegistry.vehicleData(vehicleId)

    /** 读取指定 ID 的数据包默认载具配置。 */
    @JvmStatic
    fun getDefaultVehicleData(id: ResourceLocation): DefaultVehicleData? = getDefaultVehicleData(id.toString())

    /** 读取指定载具实例当前生效的 [VehicleData]。 */
    @JvmStatic
    fun getVehicleData(vehicle: VehicleEntity): VehicleData = vehicle.data()

    /** 读取指定 ID 的客户端默认载具资源定义。 */
    @JvmStatic
    fun getDefaultVehicleResource(vehicleId: String): DefaultVehicleResource? = CustomData.VEHICLE_RESOURCE[vehicleId]

    /** 读取指定载具实例的客户端 [VehicleResource]。 */
    @JvmStatic
    fun getVehicleResource(vehicle: VehicleEntity): VehicleResource = VehicleResource.from(vehicle)

    /** 为指定载具实体类型创建一个打包好的载具集装箱物品堆（用于创造物品栏、战利品或配方）。 */
    @JvmStatic
    fun <T : Entity> createContainer(type: EntityType<T>): ItemStack = ContainerBlockItem.createInstance(type)

    /** 为指定载具实体实例创建携带其 NBT 数据的集装箱物品堆。 */
    @JvmStatic
    fun createContainer(entity: Entity): ItemStack = ContainerBlockItem.createInstance(entity)

    /** 创建与 SuperbWarfare 载具追踪参数一致的标准通用载具 `EntityType.Builder`。 */
    @JvmStatic
    fun vehicleEntityBuilder(): EntityType.Builder<VehicleEntity> = ModEntities.vehicle()

    /** 使用自定义子类工厂创建标准载具 `EntityType.Builder`。 */
    @JvmStatic
    fun <T : VehicleEntity> vehicleEntityBuilder(factory: EntityType.EntityFactory<T>): EntityType.Builder<T> =
        ModEntities.vehicle { type, level -> factory.create(type, level) }

    /** 创建标准高速投射物 `EntityType.Builder`（适用于附属模组新增炮弹/火箭弹）。 */
    @JvmStatic
    @JvmOverloads
    fun <T : BasicProjectileEntity> projectileEntityBuilder(
        factory: EntityType.EntityFactory<T>,
        receiveVelocityUpdates: Boolean = false,
    ): EntityType.Builder<T> =
        ModEntities.fastProjectile({ type, level -> factory.create(type, level) }, receiveVelocityUpdates)

    /** 获取通过 `META-INF/sbw/registry.json` 代注册的全部扩展包载具类型。 */
    @JvmStatic
    fun getLoaderRegisteredVehicles(): List<EntityType<VehicleEntity>> =
        Collections.unmodifiableList(TestLoader.registeredVehicles)

    /** 获取通过 `META-INF/sbw/registry.json` 代注册的全部扩展包投射物类型。 */
    @JvmStatic
    fun getLoaderRegisteredProjectiles(): List<EntityType<BasicProjectileEntity>> =
        Collections.unmodifiableList(TestLoader.registeredProjectiles)
}
