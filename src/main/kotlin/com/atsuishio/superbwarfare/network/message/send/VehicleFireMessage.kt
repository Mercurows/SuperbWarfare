package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleShotPoseValidation
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedUUID
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVector3f
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

@Serializable
@RegisterPacket
data class VehicleFireMessage(
    val uuid: SerializedUUID?,
    val targetPos: SerializedVector3f?,
    val weaponName: String? = null,
    /** 非骑乘遥控发射时，指定发射载具的实体 ID */
    val shooterVehicleId: Int? = null,
    val shootDirection: SerializedVector3f? = null,
    // World coordinates need double precision, especially far from the world origin.
    val shootPosition: SerializedVec3? = null,
    /** 客户端载具用于修正视觉滞后的速度（方块/tick），y 轴已去掉重力分量。 */
    val shootVelocity: SerializedVector3f? = null,
) : ServerPacketPayload() {
    override fun PayloadContext.handler() {
        val player = sender()
        val vehicle = if (shooterVehicleId != null) {
            player.level().getEntity(shooterVehicleId) as? VehicleEntity
        } else {
            player.vehicle as? VehicleEntity
        } ?: return

        vehicle.clientShotPose = validatedClientShotPose(vehicle, player)
        try {
            if (targetPos != null) {
                // Map strike: fire a specific weapon by name
                if (weaponName != null) {
                    vehicle.vehicleShoot(player, weaponName, uuid, Vec3(targetPos))
                } else {
                    vehicle.vehicleShoot(player, uuid, Vec3(targetPos))
                }
            } else {
                vehicle.vehicleShoot(player, uuid, null)
            }
        } finally {
            vehicle.clientShotPose = null
        }
    }

    private fun validatedClientShotPose(vehicle: VehicleEntity, player: Player): VehicleEntity.ClientShotPose? {
        // Only the seated player's selected weapon can use a client origin. Remote map strikes and
        // other server/AI fire keep their authoritative origin. Never accept half of a pose.
        if (player.vehicle !== vehicle) return null
        val seatIndex = vehicle.getSeatIndex(player)
        if (seatIndex < 0) return null
        val selectedWeapon = vehicle.getGunName(seatIndex) ?: return null
        if (weaponName != null && weaponName != selectedWeapon) return null
        val pos = shootPosition ?: return null
        val dir = shootDirection ?: return null
        val direction = Vec3(dir.x.toDouble(), dir.y.toDouble(), dir.z.toDouble())
        val expectedPosition = vehicle.getShootPos(player, 1f)
        val expectedDirection = vehicle.getShootVec(player, 1f)
        fun vector(v: Vec3) = Vector3d(v.x, v.y, v.z)
        if (!VehicleShotPoseValidation.isPlausible(
                vector(pos), vector(direction), vector(expectedPosition), vector(expectedDirection),
                vector(vehicle.position()), vehicle.deltaMovement.length()
            )
        ) return null

        // Velocity is used only to offset the spawn origin; validate it against the server vehicle
        // so a modified client cannot teleport the projectile origin arbitrarily far.
        val expectedVelocity = Vec3(
            vehicle.deltaMovement.x,
            vehicle.deltaMovement.y + vehicle.computed().gravity,
            vehicle.deltaMovement.z
        ).scale(2.0)
        val rawVelocity = shootVelocity?.let {
            Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble())
        }
        val velocity = if (rawVelocity != null &&
            rawVelocity.x.isFinite() && rawVelocity.y.isFinite() && rawVelocity.z.isFinite() &&
            rawVelocity.distanceToSqr(expectedVelocity) <= 16.0
        ) {
            rawVelocity
        } else {
            expectedVelocity
        }
        return VehicleEntity.ClientShotPose(
            player.uuid, selectedWeapon, pos, direction.normalize(), velocity
        )
    }
}
