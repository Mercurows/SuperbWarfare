package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.client.renderer.laser.VehicleLaserGeometry
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.receive.VehicleLaserMessage
import com.atsuishio.superbwarfare.tools.clientLevel
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.ParticleStatus
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.bus.api.SubscribeEvent

/** A beam can cross the frustum even when its source model was culled. */
@EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object VehicleLaserEffect {
    private data class Anchor(val position: Vec3, val up: Vec3, val end: Vec3)
    private class Beam(val source: VehicleEntity, var shot: VehicleLaserMessage, val born: Double) {
        var refreshed = born
        var frozen: Anchor? = null

        fun anchor(partialTick: Float): Anchor {
            frozen?.let { return it }
            val m = source.getBoneTransform(shot.bone, partialTick)
            val anchor = if (m == null) Anchor(shot.start, Vec3(0.0, 1.0, 0.0), shot.end) else {
                val start = Vec3(m.m30(), m.m31(), m.m32())
                // Same interpolated pose for translation, roll and local -Z. Never blend stale world endpoints.
                val end = if (shot.effect.followBone) {
                    val forward = Vec3(-m.m20(), -m.m21(), -m.m22())
                    if (forward.lengthSqr() > 1e-8) start.add(forward.normalize().scale(shot.start.distanceTo(shot.end)))
                    else shot.end
                } else shot.end
                Anchor(start, Vec3(m.m10(), m.m11(), m.m12()), end)
            }
            if (!shot.effect.followBone && shot.effect.mode != "Continuous") frozen = anchor
            return anchor
        }
    }

    private val beams = ArrayDeque<Beam>()
    private var world: ClientLevel? = null

    private fun switchWorld(level: ClientLevel?) {
        if (world !== level) {
            beams.clear()
            world = level
        }
    }

    @SubscribeEvent
    fun logout(event: ClientPlayerNetworkEvent.LoggingOut) = switchWorld(null)

    fun record(shot: VehicleLaserMessage) {
        val level = clientLevel ?: return
        switchWorld(level)
        val source = level.getEntity(shot.vehicleId) as? VehicleEntity ?: return
        if (!shot.effect.enabled || !shot.start.distanceToSqr(shot.end).isFinite()) return
        val now = level.gameTime + mc.timer.getGameTimeDeltaPartialTick(false).toDouble()
        if (shot.effect.mode == "Continuous") {
            val previous = beams.lastOrNull {
                it.source === source && it.shot.weapon == shot.weapon && it.shot.slot == shot.slot &&
                    it.shot.instance == shot.instance && it.shot.effect == shot.effect && now >= it.refreshed && now - it.refreshed < shot.effect.duration
            }
            if (shot.stop) {
                if (previous != null) previous.refreshed = minOf(previous.refreshed, now - shot.effect.duration + shot.effect.fadeOut)
                return
            }
            if (previous != null) {
                previous.shot = shot
                previous.refreshed = now
                return
            }
        }
        if (beams.size >= 256) beams.removeFirst()
        beams.addLast(Beam(source, shot, now))
    }

    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.LOWEST)
    fun render(event: RenderLevelStageEvent) {
        if (event.stage != ShaderCompat.worldGlowStage) return
        val level = clientLevel ?: return
        switchWorld(level)
        if (beams.isEmpty() || ShaderCompat.isRenderingShadowPass()) return
        val partialTick = event.partialTick.getGameTimeDeltaPartialTick(false)
        val now = level.gameTime + partialTick.toDouble()
        val camera = event.camera.position
        val buffers = mc.renderBuffers().bufferSource()
        val quality = when (mc.options.particles().get()) {
            ParticleStatus.MINIMAL -> 0
            ParticleStatus.DECREASED -> 1
            else -> 2
        }
        var drawn = false
        val iterator = beams.iterator()
        while (iterator.hasNext()) {
            val beam = iterator.next()
            val shot = beam.shot
            val fx = shot.effect
            val remaining = fx.duration - (now - beam.refreshed).toFloat()
            if (remaining <= 0f || now < beam.refreshed - 1 || beam.source.isRemoved) {
                iterator.remove()
                continue
            }
            val firstPerson = mc.player?.vehicle === beam.source && mc.options.cameraType.isFirstPerson
            val anchor = beam.anchor(partialTick)
            if (firstPerson && !fx.showInFirstPerson) continue
            val width = maxOf(fx.width, fx.height ?: 0f) * maxOf(fx.startScale, fx.endScale)
            val margin = maxOf(width * maxOf(1f, fx.glowScale, fx.energyRing?.size ?: 0f, fx.helix?.radiusScale ?: 0f),
                fx.muzzleGlow?.size ?: 0f, fx.impactGlow?.size ?: 0f)
            if (!event.frustum.isVisible(AABB(anchor.position, anchor.end).inflate(margin.toDouble()))) continue
            VehicleLaserGeometry.draw(buffers, event.poseStack.last().pose(), anchor.position.subtract(camera),
                anchor.end.subtract(camera), anchor.up, fx, (now - beam.born).toFloat().coerceAtLeast(0f),
                remaining, shot.impact, !firstPerson, quality)
            drawn = true
        }
        if (drawn && event.stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            buffers.endBatch(ModRenderTypes.REFORGING_GLOW)
        }
    }
}
