package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.data.StringOrVec3
import com.atsuishio.superbwarfare.physics.ground.SuspensionPartConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

/**
 * One wheel or track station of a vehicle.
 *
 * [position] is the wheel centre in the vehicle's local frame, in the same
 * space as `OBB.Position` (X left, Y up, Z forward). It accepts either a
 * coordinate triple (`[x, y, z]`) or a main-model bone name; a bone name
 * resolves to that bone's bind-pose pivot in vehicle-local coordinates.
 *
 * [Side] groups contact/load reporting and drive commands. Every SUPPORT
 * wheel has its own contact, spring/damper and force application point. [Role] is
 * `DriveGuide` or `IdlerGuide` for the end wheels of a track. Guide wheels do
 * not contribute to the suspension-height calculation; only `Support` stations
 * define the side's spring plane.
 */
@Serializable
data class WheelInfo(
    @SerialName("Side")
    var side: WheelSide = WheelSide.LEFT,

    @SerialName("Role")
    var role: WheelRole = WheelRole.SUPPORT,

    @SerialName("Position")
    var position: StringOrVec3 = StringOrVec3(Vec3.ZERO),

    /** Wheel radius in blocks; also used as the vertical half extent. */
    @SerialName("Radius")
    var radius: Double = 0.4,

    /** Lateral half width of the wheel or track shoe. */
    @SerialName("Width")
    var width: Double = 0.3,
    /** Explicit side-local model wheel id; not the JSON array offset. */
    @SerialName("Index")
    var index: Int? = null,
    /** Contact envelope includes the belt/shoe below a TRACK road wheel. */
    @SerialName("ContactRadius")
    var contactRadius: Double? = null,
    /** 可选悬挂部位名称（如 `wheelL0` / `front_left`），供 `Physics.SuspensionParts` 精确匹配；缺省时若 `Position` 为骨骼名则自动继承骨骼名。 */
    @SerialName("Name")
    var name: String? = null,
    /** 是否将该车轮单独锁定为硬性悬挂（硬性悬挂不允许调整阻尼/硬度）。 */
    @SerialName("Rigid")
    var rigid: Boolean = false,
    /** 该车轮内联悬挂调参（硬度、阻尼、行程等）；若整车或本轮为硬性悬挂将被锁定拒绝。 */
    @SerialName("Suspension")
    var suspension: SuspensionPartConfig? = null,
    /** 轮式车：主动轮为 true，从动轮为 false，缺省继承 Physics.WheelDrive。 */
    @SerialName("Driven")
    var driven: Boolean? = null,
) {
    companion object {
        // A half-pixel-wide caster needs a quarter pixel on each side of its axle.
        const val MIN_HALF_WIDTH = 1.0 / 64.0
    }

    fun limit() {
        if (radius <= 0.0 || !radius.isFinite()) radius = 0.4
        if (width <= 0.0 || !width.isFinite()) width = 0.3
        radius = radius.coerceIn(0.05, 2.0)
        width = width.coerceIn(MIN_HALF_WIDTH, 2.0)
    }

    /** 解析轮心位置：坐标输入直接使用；骨骼名通过 [bonePosition] 取得绑定姿态下的局部坐标。 */
    fun resolvePosition(bonePosition: (String) -> Vec3?): Vec3? {
        position.vec3?.let { return it }
        val bone = position.string?.trim().orEmpty()
        if (bone.isEmpty()) return null
        return bonePosition(bone)
    }
}

@Serializable
enum class WheelSide {
    @SerialName("Left")
    LEFT,

    @SerialName("Right")
    RIGHT,
}

@Serializable
enum class WheelRole {
    @SerialName("Support")
    SUPPORT,

    /** Driven sprocket at the end of a track. */
    @SerialName("DriveGuide")
    DRIVE_GUIDE,

    /** Passive idler at the opposite end of a track. */
    @SerialName("IdlerGuide")
    IDLER_GUIDE,
}
