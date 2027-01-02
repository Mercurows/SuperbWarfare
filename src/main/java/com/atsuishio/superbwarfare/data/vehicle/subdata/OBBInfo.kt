package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import com.atsuishio.superbwarfare.tools.OBB
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond

/**
 * One oriented bounding box entry of a vehicle.
 *
 * Declared as a data class so `copy()` is generated: every persisted field is an immutable value
 * ([SerializedVec3], String or enum), and all transient runtime state lives in the class body, so the
 * generated `copy()` is exactly the per-entity shallow copy vehicles need (fresh runtime objects per
 * instance, since vehicles mutate their own OBB instances).
 *
 * [bone] optionally delegates the **geometry** to a bone of the vehicle's main model. Every cube of that
 * bone becomes its own oriented box, evaluated from the bone's current pose (so boxes follow animated
 * parts such as turrets and barrels). Everything semantic ([part], [turretId]) still comes from the data
 * file; the numeric [size] / [position] / [transform] / [rotation] / [customRotate] fields only drive
 * numeric (non-bone) entries and the fallback used when the model/bone is unavailable.
 */
@Serializable
data class OBBInfo(
    @SerialName("Size")
    var size: SerializedVec3 = Vec3.ZERO,

    @SerialName("Position")
    var position: SerializedVec3 = Vec3.ZERO,

    @SerialName("Transform")
    var transform: String? = "Default",

    @SerialName("Rotation")
    var rotation: String = "Default",

    @SerialName("CustomRotate")
    var customRotate: SerializedVec3 = Vec3.ZERO,

    @SerialName("Part")
    var part: OBB.Part = OBB.Part.BODY,

    /** TURRET 的受损部件，或 INTERACTIVE 独立交互对应的炮塔 Id。 */
    @SerialName("Turret")
    var turretId: String? = null,

    /** 每个 cube 对应一个发动机 ID，单个 ID 表示所有 cube 共用一台发动机。 */
    @SerialName("EngineIds")
    val engineIds: List<String> = emptyList(),

    /**
     * 主模型中用于提供 OBB 几何的骨骼名；为空时完全使用 [size] / [position]（单盒）。
     *
     * 只作为几何来源：该骨骼绑定姿态下**每个 cube** 各自生成一个 OBB，每个 tick 按骨骼当前姿态
     * （含父级动画、炮塔/炮管转动与车体变换）刷新，因此会跟随可动部件运动。Part/Turret 等语义
     * 仍由载具数据决定。
     */
    @SerialName("Bone")
    var bone: String? = null,
    /** 仅轮式车的 WheelLeft/WheelRight：主动轮为 true，从动轮为 false，缺省继承 Physics.WheelDrive。 */
    @SerialName("Driven")
    var driven: Boolean? = null,

    /** Total tonnes across all cubes of this entry. A negative sentinel marks missing data. */
    @SerialName("Mass")
    val mass: Double = -1.0,

    /** Optional rigid body binding. Geometry-free entries use the existing physical wheel or joint box. */
    @SerialName("MassBody")
    val massBody: String? = null,
) {
    val isBodyReference: Boolean get() = massBody != null && bone == null && size == Vec3.ZERO

    /**
     * 与当前生效几何一一对应的可变 [OBB] 实例缓存。
     *
     * 与 `obbLazy` 的旧实现一样放在类体中并标记 transient：Kotlin `copy()` 不复制它（每个实体的
     * OBBInfo 副本各自持有），Gson 深拷贝/序列化也会跳过它。
     */
    @Transient
    @kotlinx.serialization.Transient
    private var obbInstances: List<OBB>? = null

    /**
     * 本条目当前生效的 [OBB] 实例：骨骼驱动时每个 cube 一个，否则为 [size] / [position] 的单盒。
     *
     * 实例由 [com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity.updateOBB] 每 tick 原地更新。
     */
    fun getOBBs(): List<OBB> {
        obbInstances?.let { return it }
        val list = listOf(createOBB())
        obbInstances = list
        return list
    }

    /**
     * 确保 [OBB] 实例数量为 [count]（骨骼驱动的 cube 数）；数量变化时才重建实例列表。
     *
     * 实例数量变化后调用方需要失效上层缓存的展平 OBB 列表。
     */
    fun ensureOBBs(count: Int): List<OBB> {
        val current = obbInstances
        if (current != null && current.size == count) return current
        val list = ArrayList<OBB>(count)
        repeat(count) { list.add(createOBB(it)) }
        obbInstances = list
        return list
    }

    private fun createOBB(index: Int = 0): OBB = OBB(
        OBB.vec3ToVector3d(Vec3.ZERO),
        OBB.vec3ToVector3d(size),
        Quaterniond(),
        part,
        turretId,
        engineIds.singleOrNull() ?: engineIds.getOrNull(index)
    )

    fun limit() {
        if (this.transform == null || this.transform!!.isBlank()) this.transform = "Vehicle"
        if (this.bone.isNullOrBlank()) this.bone = null
    }
}
