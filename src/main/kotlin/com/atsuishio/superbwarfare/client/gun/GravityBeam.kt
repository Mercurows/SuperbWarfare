package com.atsuishio.superbwarfare.client.gun

import com.atsuishio.superbwarfare.client.ClientRenderHandler
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.client.renderer.laser.VehicleLaserGeometry
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.data.gun.LaserEffectInfo
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClickEventHandler
import com.atsuishio.superbwarfare.network.message.receive.GravityGripMessage
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.rotate
import com.atsuishio.superbwarfare.tools.clientLevel
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import org.lwjgl.opengl.GL11

@EventBusSubscriber(value = [Dist.CLIENT])
object GravityBeam {
    private val primary = LaserEffectInfo(mode = "Continuous", color = 0x43DFFF, width = 0.045f, fadeOut = 0f)
    private val secondary = primary.copy(color = 0xB478FF)
    private class Beam(val message: GravityGripMessage, val expires: Long)
    private val beams = mutableMapOf<Int, Beam>()

    fun receive(message: GravityGripMessage) {
        val level = clientLevel ?: return
        if (message.vehicleId < 0) {
            if (message.playerId == localPlayer?.id) ClickEventHandler.endContinuousFire(message.request)
            if (beams[message.playerId]?.message?.request == message.request) beams.remove(message.playerId)
        } else {
            beams[message.playerId] = Beam(message, level.gameTime + 24)
        }
    }

    @SubscribeEvent
    fun logout(event: ClientPlayerNetworkEvent.LoggingOut) = beams.clear()

    @SubscribeEvent
    fun render(event: RenderLevelStageEvent) {
        if (beams.isEmpty() || event.stage != ShaderCompat.worldGlowStage || ShaderCompat.isRenderingShadowPass()) return
        val level = clientLevel ?: return
        val buffers = mc.renderBuffers().bufferSource()
        val camera = event.camera.position
        val partial = event.partialTick.getGameTimeDeltaPartialTick(true)
        val iterator = beams.values.iterator()
        while (iterator.hasNext()) {
            val beam = iterator.next()
            if (beam.expires < level.gameTime || beam.expires > level.gameTime + 24) {
                iterator.remove()
                continue
            }
            val message = beam.message
            val player = level.getEntity(message.playerId) as? Player ?: continue
            val vehicle = level.getEntity(message.vehicleId) as? VehicleEntity ?: continue
            val end = VehiclePhysics.interpolatedWorldPosition(vehicle, partial)
                .add(vehicle.getBodyRotation(partial).rotate(message.anchor))
            val firstPerson = player === localPlayer && mc.options.cameraType.isFirstPerson
            val forward = player.getViewVector(partial)
            val muzzle = if (firstPerson) ClientRenderHandler.muzzleOffset else null
            val start = if (muzzle != null) camera.add(muzzle)
                else player.getEyePosition(partial).add(forward.scale(0.55)).add(0.0, -0.24, 0.0)
            val effect = if (message.secondary) secondary else primary
            fun visible(point: Vec3) = level.clip(ClipContext(camera, point, ClipContext.Block.VISUAL,
                ClipContext.Fluid.NONE, event.camera.entity)).type == HitResult.Type.MISS
            val foreground = visible(end) && (firstPerson || visible(start))
            val type = if (foreground) ModRenderTypes.GRAVITY_BEAM else ModRenderTypes.REFORGING_GLOW
            VehicleLaserGeometry.draw(buffers, event.poseStack.last().pose(), start.subtract(camera),
                end.subtract(camera), Vec3(0.0, 1.0, 0.0), effect, partial, effect.duration, false, !firstPerson, 1, type)
            if (foreground) {
                val depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
                try {
                    RenderSystem.disableDepthTest()
                    buffers.endBatch(type)
                } finally {
                    if (depth) RenderSystem.enableDepthTest()
                }
            } else if (event.stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
                buffers.endBatch(type)
            }
        }
    }
}
