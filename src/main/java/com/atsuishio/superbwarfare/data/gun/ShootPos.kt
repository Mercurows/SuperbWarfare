package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ShootPos(
    // 每一项仅为主模型骨骼名（pivot 位置及局部 -Z 发射方向），不接受坐标。
    // TODO 允许普通枪使用Positions
    @SerialName("Positions")
    val positions: java.util.ArrayList<@Serializable(with = BoneNameSerializer::class) String> = arrayListOf(),

    // 空列表使用发射位置骨骼方向；非空时命名方向或方向骨骼优先。
    @SerialName("Directions")
    val directions: java.util.ArrayList<@Serializable(with = BoneNameSerializer::class) String> = arrayListOf(),

    @SerialName("ShootPositionForHud")
    @Serializable(with = BoneNameSerializer::class)
    val shootPositionForHud: String = "",

    @SerialName("ShootDirectionForHud")
    @Serializable(with = BoneNameSerializer::class)
    val shootDirectionForHud: String = "",

    @SerialName("BoundUpWithAmmoAmount")
    val boundUpWithAmmoAmount: Boolean = false,

) {
    fun positionCount(): Int = positions.size

    fun positionAt(fireIndex: Int, ammo: Int): String? =
        positions.getOrNull(positionIndex(fireIndex, ammo))

    /** Empty/unconfigured slots do not enable model-derived shooting. */
    fun hasBonePositions(): Boolean = positions.any { it.isNotBlank() }

    fun positionIndex(fireIndex: Int, ammo: Int): Int {
        val count = positionCount()
        if (count == 0) return 0
        return if (boundUpWithAmmoAmount) (ammo - 1).coerceIn(0, count - 1)
        else Math.floorMod(fireIndex, count)
    }

    fun boneAt(fireIndex: Int, ammo: Int): String? =
        positionAt(fireIndex, ammo)?.trim()?.takeIf { it.isNotEmpty() }

    /** Directions cycle by firing index, independently of ammo-bound position slots. */
    fun directionAt(fireIndex: Int): String? =
        if (directions.isEmpty()) null
        else directions[Math.floorMod(fireIndex, directions.size)].trim().takeIf { it.isNotEmpty() }

    /** Explicit HUD/weapon directions win; otherwise use the HUD anchor before the active muzzle. */
    fun hudDirectionBones(fireIndex: Int, ammo: Int): List<String> {
        if (shootDirectionForHud.isNotBlank() || directions.isNotEmpty()) return emptyList()
        return listOfNotNull(
            shootPositionForHud.trim().takeIf { it.isNotEmpty() },
            boneAt(fireIndex, ammo)
        ).distinct()
    }

    companion object {
        private val NAMED_DIRECTIONS = setOf("Default", "Up", "DeltaMovement", "Bomb", "Passenger", "ClientCamera")

        /** Built-in named directions retain priority over equally named model bones. */
        fun directionBone(source: String): String? {
            val name = source.trim()
            if (name.isEmpty() || name in NAMED_DIRECTIONS ||
                name.startsWith("Barrel:") || name.startsWith("Turret:")) return null
            return name
        }
    }
}
