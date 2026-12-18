package com.atsuishio.superbwarfare.network

import net.minecraft.server.level.ServerPlayer
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.fml.DistExecutor
import net.minecraftforge.network.NetworkEvent
import java.util.function.Supplier

typealias PayloadContext = Supplier<NetworkEvent.Context>

sealed class PacketPayload {
    abstract fun handleInternal(message: PacketPayload, context: PayloadContext)
    abstract fun PayloadContext.handler()
}

abstract class ServerPacketPayload : PacketPayload() {
    fun PayloadContext.sender() = get().sender as ServerPlayer

    override fun handleInternal(
        message: PacketPayload,
        context: PayloadContext,
    ) {
        with(context.get()) {
            if (message is com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage)
                message.receivedNanos = System.nanoTime()
            enqueueWork {
                with(message) { context.handler() }
            }
            packetHandled = true
        }
    }
}

abstract class ClientPacketPayload : PacketPayload() {
    override fun handleInternal(message: PacketPayload, context: PayloadContext) {
        with(context.get()) {
            if (message is com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage) {
                message.receivedNanos = System.nanoTime()
                com.atsuishio.superbwarfare.physics.VehiclePhysics.enqueueInboundSnapshot(message)
                enqueueWork {
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT) {
                        DistExecutor.SafeRunnable {
                            com.atsuishio.superbwarfare.physics.VehiclePhysics.drainInboundSnapshots()
                        }
                    }
                }
                packetHandled = true
                return
            }
            enqueueWork {
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT) {
                    DistExecutor.SafeRunnable { with(message) { context.handler() } }
                }
            }
            packetHandled = true
        }
    }
}
