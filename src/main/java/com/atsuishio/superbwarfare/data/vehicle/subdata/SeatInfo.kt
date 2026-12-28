package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.data.SingleOrList
import com.atsuishio.superbwarfare.serialization.kserializer.BoneNameSerializer
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3

@Serializable
class SeatInfo {
    @SerialName("HidePassenger")
    var hidePassenger: Boolean = false

    @SerialName("IsEnclosed")
    var isEnclosed: Boolean? = null

    @JvmField
    @SerialName("Pose")
    var pose: String = "Default"

    /** Main-model bone pivot; its local -Z axis supplies the passenger's default facing. */
    @SerialName("Position")
    @Serializable(with = BoneNameSerializer::class)
    var position: String = ""

    @SerialName("CanRotateBody")
    var canRotateBody: Boolean = false

    @SerialName("CanRotateHead")
    var canRotateHead: Boolean = true

    @SerialName("RotateWithVehicle")
    var rotateWithVehicle: Boolean = false

    @JvmField
    @SerialName("HasThermalImaging")
    var hasThermalImaging: Boolean = false

    @SerialName("MinPitch")
    var minPitch: Float = -89f

    @SerialName("MaxPitch")
    var maxPitch: Float = 89f

    @SerialName("MinYaw")
    var minYaw: Float = -514f

    @SerialName("MaxYaw")
    var maxYaw: Float = 514f

    @SerialName("Weapons")
    private var weapons: SingleOrList<String>? = SingleOrList()

    fun weapons() = weapons?.list ?: mutableListOf()

    /** 本座位可同时控制的炮塔 Id 列表（旧数据为空时由 TurretControllerIndex 合成 main） */
    @SerialName("Turrets")
    private var turrets: SingleOrList<String>? = SingleOrList()

    fun turrets(): List<String> = turrets?.list ?: mutableListOf()


    /** 第一人称时需要隐藏的炮塔 Id（仅对本地该座位玩家生效） */
    @SerialName("HideTurretsInFirstPerson")
    private var hideTurretsInFirstPerson: SingleOrList<String>? = SingleOrList()

    fun hideTurretsInFirstPerson(): List<String> =
        hideTurretsInFirstPerson?.list?.mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } } ?: emptyList()

    /** 瞄准（zoom）时需要隐藏的炮塔 Id（仅对本地该座位玩家生效） */
    @SerialName("HideTurretsInAiming")
    private var hideTurretsInAiming: SingleOrList<String>? = SingleOrList()

    fun hideTurretsInAiming(): List<String> =
        hideTurretsInAiming?.list?.mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } } ?: emptyList()

    @SerialName("CameraPos")
    var cameraPos: CameraPos? = null

    /** 该座位第三人称相机位置 `[x, y, z]`。 */
    @SerialName("ThirdPersonCameraPos")
    var thirdPersonCameraPos: SerializedVec3 = Vec3(0.0, 1.0, 3.0)

    @SerialName("BanHand")
    var banHand: Boolean = false

    @SerialName("Sensitivity")
    var sensitivity: SerializedVec3 = Vec3(1.0, 1.0, 1.0)

    /** 索降出口骨骼，未指定时沿用本座位下车点 */
    @SerialName("FastRopePosition")
    @Serializable(with = BoneNameSerializer::class)
    var fastRopePosition: String? = null

    fun resolveFastRopePosition(): String? {
        val info = dismountInfo
        if (info?.canFastRope == false) return null
        // 兼容早期写在 DismountInfo 内的索降点
        val name = fastRopePosition ?: info?.fastRopePosition
        return name?.trim()?.takeIf { it.isNotEmpty() }
            ?: info?.position?.trim()?.takeIf { it.isNotEmpty() }
    }

    @SerialName("DismountInfo")
    var dismountInfo: DismountInfo? = null

    @SerialName("DamageAbsorbRate")
    var damageAbsorbRate: Float = 0.7f
}
