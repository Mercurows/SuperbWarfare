package com.atsuishio.superbwarfare.block

import com.atsuishio.superbwarfare.client.model.entity.ClientVehicleSkeletonResources
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.model.ServerVehicleModelResources
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 载具集装箱的「安全空间」。
 *
 * 旧实现直接读 [EntityType] 注册时填写的 `dimensions`（也就是 `bbWidth`/`bbHeight`）来算所需空间，
 * 但载具现在的真实包围盒是每 tick 由动态 OBB 合并出的外接 AABB
 * （[VehicleEntity.getCombinedAABB]，车身、炮塔、炮管姿态都会参与），两者经常对不上。
 *
 * 这里改为：完全按 [ContainerBlockEntity][com.atsuishio.superbwarfare.block.entity.ContainerBlockEntity]
 * 开箱部署时的位置和朝向（方块中心 + 集装箱的 FACING）生成一个临时实体，必要时加载保存的 NBT，
 * 算出它真正的动态 AABB，再**向外取整到完整方块**。检查、预览和提示文本都只使用这一份结果。
 */
object ContainerSpace {
    private const val CACHE_SIZE = 64

    /**
     * @property bounds 载具放置后的动态包围盒（世界坐标，未经取整）
     * @property min 取整后安全空间包含的最小方块坐标（含）
     * @property max 取整后安全空间包含的最大方块坐标（含）
     */
    data class Space(
        val bounds: AABB,
        val min: BlockPos,
        val max: BlockPos,
    ) {
        val sizeX: Int get() = max.x - min.x + 1
        val sizeY: Int get() = max.y - min.y + 1
        val sizeZ: Int get() = max.z - min.z + 1

        /** 长、宽（水平两轴取大/小值，避免朝向旋转 90° 时数字来回互换） */
        val length: Int get() = max(sizeX, sizeZ)
        val width: Int get() = min(sizeX, sizeZ)
        val height: Int get() = sizeY

        /** 安全空间覆盖的完整方块范围（世界坐标）。 */
        val blockBounds: AABB
            get() = AABB(
                min.x.toDouble(), min.y.toDouble(), min.z.toDouble(),
                (max.x + 1).toDouble(), (max.y + 1).toDouble(), (max.z + 1).toDouble(),
            )

        /** 提示文本使用的“长 x 宽 x 高”。 */
        val displaySize: String get() = "$length x $width x $height"
    }

    private data class SpaceKey(
        val clientSide: Boolean,
        val generation: Long,
        val entityType: EntityType<*>,
        val tag: CompoundTag?,
        val facing: Direction,
        val pos: BlockPos,
    )

    // 预览 / Jade 每帧都会询问同一个集装箱；缓存住算好的结果，避免反复构建临时实体和骨架。
    // 资源代际参与 key，资源重载后会自动重新计算。
    private val cache = object : LinkedHashMap<SpaceKey, Space>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SpaceKey, Space>?): Boolean =
            size > CACHE_SIZE
    }

    private fun modelGeneration(level: Level): Long =
        if (level.isClientSide) ClientVehicleSkeletonResources.generation
        else ServerVehicleModelResources.generation

    /**
     * 计算把集装箱放在 [pos]（朝 [facing]）并打开后，其中载具所需的安全空间。
     *
     * @param tag 集装箱保存的 `Entity` 复合标签（可为 null，此时只按实体类型计算）
     * @return 取整后的安全空间；实体类型无法创建时返回 null
     */
    @JvmStatic
    @JvmOverloads
    fun compute(
        level: Level,
        pos: BlockPos,
        entityType: EntityType<*>,
        tag: CompoundTag?,
        facing: Direction = Direction.NORTH,
    ): Space? {
        val key = SpaceKey(level.isClientSide, modelGeneration(level), entityType, tag, facing, pos)
        synchronized(cache) {
            cache[key]?.let { return it }
        }

        val space = measure(level, pos, entityType, tag, facing) ?: return null
        synchronized(cache) {
            cache[key] = space
        }
        return space
    }

    private fun measure(
        level: Level,
        pos: BlockPos,
        entityType: EntityType<*>,
        tag: CompoundTag?,
        facing: Direction,
    ): Space? {
        val entity = entityType.create(level) ?: return null
        if (tag != null) entity.load(tag)

        // 与 ContainerBlockEntity.serverTick 的部署位置/朝向保持一致（随机偏移只是装饰，不影响取整后的方块范围）。
        val yaw = facing.toYRot()
        val x = pos.x + 0.5
        val y = pos.y + 0.5
        val z = pos.z + 0.5
        entity.setPos(x, y, z)
        entity.yRot = yaw
        entity.yRotO = yaw
        entity.xRotO = entity.xRot
        entity.xo = x
        entity.yo = y
        entity.zo = z

        val bounds = if (entity is VehicleEntity) {
            entity.serverYaw = yaw
            // 四元数载具的 OBB 用的是 bodyQuat：物理载具部署后的根朝向由 yRot/xRot/roll 重新生成；
            // 没有保存过本体四元数的空集装箱载具，首 tick 也会用欧拉角初始化。
            // 已保存本体四元数的非物理载具会保留自己的姿态，这里同样不覆盖，保证与真正“放出来”的一致。
            val savedBodyRotation = tag?.contains("BodyQX") == true
            if (entity.usesQuaternionBody() && (VehiclePhysics.supportsPhysics(entity) || !savedBodyRotation)) {
                entity.setBodyRotationFromEuler(yaw, entity.xRot, entity.roll)
            }
            entity.updateOBB()
            entity.getCombinedAABB()
        } else {
            entity.boundingBox
        }

        return roundOut(bounds)
    }

    /** 把世界坐标 AABB 向外取整到完整方块。 */
    @JvmStatic
    fun roundOut(bounds: AABB): Space {
        val minX = floor(bounds.minX).toInt()
        val minY = floor(bounds.minY).toInt()
        val minZ = floor(bounds.minZ).toInt()
        val maxX = max(minX, ceil(bounds.maxX).toInt() - 1)
        val maxY = max(minY, ceil(bounds.maxY).toInt() - 1)
        val maxZ = max(minZ, ceil(bounds.maxZ).toInt() - 1)
        return Space(bounds, BlockPos(minX, minY, minZ), BlockPos(maxX, maxY, maxZ))
    }

    /** 检查 [space] 范围内的方块（集装箱自身除外）是否都允许载具出现。 */
    @JvmStatic
    fun hasEnoughSpace(level: Level, pos: BlockPos, space: Space): Boolean {
        val cursor = BlockPos.MutableBlockPos()
        for (x in space.min.x..space.max.x) {
            for (y in space.min.y..space.max.y) {
                for (z in space.min.z..space.max.z) {
                    if (x == pos.x && y == pos.y && z == pos.z) continue
                    val state = level.getBlockState(cursor.set(x, y, z))
                    if (state.canOcclude() && !state.`is`(Blocks.SNOW)) return false
                }
            }
        }
        return true
    }
}
