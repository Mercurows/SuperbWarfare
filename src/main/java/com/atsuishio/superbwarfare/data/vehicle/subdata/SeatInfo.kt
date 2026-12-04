package com.atsuishio.superbwarfare.data.vehicle.subdata

import com.atsuishio.superbwarfare.data.SingleOrList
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
    @SerialName("Transform")
    var transform: String = "Default"

    @JvmField
    @SerialName("Pose")
    var pose: String = "Default"

    @SerialName("Position")
    var position: SerializedVec3 = Vec3.ZERO

    @SerialName("Orientation")
    var orientation: Float = 0f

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

    /** 本座位可控制的武器站 Id 列表 */
    @SerialName("WeaponStations")
    private var weaponStations: SingleOrList<String>? = SingleOrList()

    fun weaponStations(): List<String> = weaponStations?.list ?: mutableListOf()

    /** 第一人称时需要隐藏的武器站 Id（仅对本地该座位玩家生效） */
    @SerialName("HideWeaponStationsInFirstPerson")
    private var hideWeaponStationsInFirstPerson: SingleOrList<String>? = SingleOrList()

    fun hideWeaponStationsInFirstPerson(): List<String> =
        hideWeaponStationsInFirstPerson?.list?.mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } } ?: emptyList()

    /** 瞄准（zoom）时需要隐藏的武器站 Id（仅对本地该座位玩家生效） */
    @SerialName("HideWeaponStationsInAiming")
    private var hideWeaponStationsInAiming: SingleOrList<String>? = SingleOrList()

    fun hideWeaponStationsInAiming(): List<String> =
        hideWeaponStationsInAiming?.list?.mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } } ?: emptyList()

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

    @SerialName("CameraBone")
    var cameraBone: CameraBone? = null

    @SerialName("BanHand")
    var banHand: Boolean = false

    @SerialName("Sensitivity")
    var sensitivity: SerializedVec3 = Vec3(1.0, 1.0, 1.0)

    @SerialName("DismountInfo")
    var dismountInfo: DismountInfo? = null

    @SerialName("DamageAbsorbRate")
    var damageAbsorbRate: Float = 0.7f
}
