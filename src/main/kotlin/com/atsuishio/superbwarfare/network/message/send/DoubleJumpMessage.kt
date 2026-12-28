package com.atsuishio.superbwarfare.network.message.send

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.network.ServerPacketPayload
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import net.minecraft.core.BlockPos
import net.minecraft.sounds.SoundSource
import net.minecraft.world.phys.Vec3

@RegisterPacket
object DoubleJumpMessage : ServerPacketPayload() {

    override fun PayloadContext.handler() {
        val player = sender()

        val level = player.level()
        val x = player.x
        val y = player.y
        val z = player.z

        val vehicle = player.rootVehicle
        if (vehicle !== player) {
            val target = Vec3(vehicle.lookAngle.x, 0.8, vehicle.lookAngle.z)
            if (vehicle is VehicleEntity && VehiclePhysics.supportsPhysics(vehicle)) {
                if (!vehicle.canJumpFromPad) return
                val body = VehiclePhysics.readyBody(vehicle) ?: return
                vehicle.canJumpFromPad = false
                val delta = VehiclePhysicsUnits.velocity(target).subtract(VehiclePhysics.worldVelocityMps(vehicle))
                VehiclePhysics.impulse(vehicle, delta.scale(body.massKg.toDouble()))
            } else {
                vehicle.deltaMovement = target
            }
        }
        level.playSound(null, BlockPos.containing(x, y, z), ModSounds.DOUBLE_JUMP.get(), SoundSource.BLOCKS, 1f, 1f)
    }
}
