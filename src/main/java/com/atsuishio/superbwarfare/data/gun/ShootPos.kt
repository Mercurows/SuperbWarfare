package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.data.StringOrVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

@Serializable
data class ShootPos(
    @SerialName("Transform")
    val transform: String = "Default",

    // TODO 后续替换成kt序列化和kt List

    // 每一项为旧式局部坐标，或主模型骨骼名（pivot 位置及局部 -Z 发射方向）。
    // TODO 允许普通枪使用Positions
    @SerialName("Positions")
    val positions: java.util.ArrayList<StringOrVec3> = arrayListOf(StringOrVec3(Vec3.ZERO)),

    // TODO 允许普通枪使用Directions
    @SerialName("Directions")
    val directions: java.util.ArrayList<StringOrVec3> = arrayListOf(StringOrVec3("Default")),

    @SerialName("ShootPositionForHud")
    val shootPositionForHud: StringOrVec3? = null,

    @SerialName("ShootDirectionForHud")
    val shootDirectionForHud: StringOrVec3? = null,

    @SerialName("BoundUpWithAmmoAmount")
    val boundUpWithAmmoAmount: Boolean = false,

    @SerialName("ViewPosition")
    val viewPosition: StringOrVec3? = null,

    @SerialName("ViewDirection")
    val viewDirection: StringOrVec3? = null,

    @SerialName("DefaultTransform")
    val defaultTransform: String = "Default",
) {
    fun positionCount(): Int = positions.size

    fun positionAt(fireIndex: Int, ammo: Int): StringOrVec3? =
        positions.getOrNull(positionIndex(fireIndex, ammo))

    /** Bone slots and coordinate slots share the same firing index, including mixed lists. */
    fun hasBonePositions(): Boolean = positions.any { !it.string.isNullOrBlank() }

    fun positionIndex(fireIndex: Int, ammo: Int): Int {
        val count = positionCount()
        if (count == 0) return 0
        return if (boundUpWithAmmoAmount) (ammo - 1).coerceIn(0, count - 1)
        else Math.floorMod(fireIndex, count)
    }

    fun boneAt(fireIndex: Int, ammo: Int): String? =
        positionAt(fireIndex, ammo)?.string?.takeIf { it.isNotBlank() }

    /** Explicit HUD direction wins; otherwise use the HUD anchor's axis before the active muzzle's. */
    fun hudDirectionBones(fireIndex: Int, ammo: Int): List<String> {
        if (shootDirectionForHud != null) return emptyList()
        return listOfNotNull(
            shootPositionForHud?.string?.takeIf { it.isNotBlank() },
            boneAt(fireIndex, ammo)
        ).distinct()
    }
}
