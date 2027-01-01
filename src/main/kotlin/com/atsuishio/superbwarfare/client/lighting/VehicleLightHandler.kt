package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.model.entity.ClientVehicleSkeletonResources
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.resource.vehicle.LightCone
import com.atsuishio.superbwarfare.resource.vehicle.VehicleLight
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.tools.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.RenderLevelStageEvent
import net.minecraftforge.event.TickEvent
import net.minecraftforge.event.entity.EntityJoinLevelEvent
import net.minecraftforge.event.entity.EntityLeaveLevelEvent
import net.minecraftforge.event.level.LevelEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber
import org.joml.Matrix4d

@EventBusSubscriber(modid = Mod.MODID, value = [Dist.CLIENT])
object VehicleLightHandler {
    private class Lamp(vehicle: VehicleEntity, val definition: VehicleLight) {
        val key = "vehicle|${vehicle.stringUUID}|${definition.id}"
        private val rgb = definition.colorRgb()
        val color = Vec3((rgb shr 16) / 255.0, (rgb shr 8 and 255) / 255.0, (rgb and 255) / 255.0)
        private val cone = if (definition.shape == VehicleLight.Shape.SPOT) definition.cone ?: LightCone() else null
        val outer = cone?.outerCos() ?: -2f
        val inner = cone?.innerCos() ?: -2f
        val beam = if (cone?.beam == true) FlashlightHandler.Emitter(key, true, vehicleLamp = true) else null
    }

    private class Tracked(vehicle: VehicleEntity, val controller: VehicleLightController) {
        val lamps = controller.resource.lights.map { Lamp(vehicle, it) }
        val anchors = mutableMapOf<String, Matrix4d?>()
    }

    private val tracked = mutableMapOf<VehicleEntity, Tracked>()
    private var world: ClientLevel? = null
    private var generation = -1L
    private var frame = -1L
    private val samples = ArrayList<GunMuzzleLightHandler.Light>()

    private fun track(vehicle: VehicleEntity) {
        val resource = VehicleResource.getDefault(vehicle)
        if (resource.lights.isNotEmpty()) tracked[vehicle] = Tracked(vehicle, VehicleLightController(resource))
    }

    @SubscribeEvent
    fun joined(event: EntityJoinLevelEvent) {
        val vehicle = event.entity as? VehicleEntity ?: return
        if (event.level is ClientLevel && event.level === world) track(vehicle)
    }

    @SubscribeEvent
    fun left(event: EntityLeaveLevelEvent) {
        val vehicle = event.entity as? VehicleEntity ?: return
        if (event.level is ClientLevel && tracked.remove(vehicle) != null) frame = -1L
    }

    @SubscribeEvent
    fun unload(event: LevelEvent.Unload) {
        if (event.level is ClientLevel && event.level === world) clear()
    }

    @JvmStatic
    fun clear() {
        tracked.clear()
        samples.clear()
        frame = -1L
        world = null
    }

    @SubscribeEvent
    fun tick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        val level = mc.level ?: return
        if (level !== world || generation != ClientVehicleSkeletonResources.generation) {
            clear()
            world = level
            generation = ClientVehicleSkeletonResources.generation
            level.entitiesForRendering().filterIsInstance<VehicleEntity>().forEach(::track)
        }
        if (mc.isPaused) return
        val antiFlash = DisplayConfig.ANTI_FLASH_MODE.get()
        for ((vehicle, entry) in tracked) {
            if (vehicle.isAlive && !vehicle.isWreck) entry.controller.tick(vehicle, antiFlash)
        }
    }

    /** Shared by the dynamic pass and the visible lamp cores, even when the vehicle itself was culled. */
    @JvmStatic
    fun visibleLights(): List<GunMuzzleLightHandler.Light> {
        if (world !== mc.level || generation != ClientVehicleSkeletonResources.generation) return emptyList()
        if (frame == GunMuzzleLightRenderer.renderFrameId) return samples
        frame = GunMuzzleLightRenderer.renderFrameId
        samples.clear()
        for ((vehicle, entry) in tracked) {
            if (!vehicle.isAlive || vehicle.isWreck) continue
            val anchors = entry.anchors
            anchors.clear()
            for ((i, lamp) in entry.lamps.withIndex()) {
                val strength = entry.controller.strength(i)
                if (strength <= 0f) continue
                val light = lamp.definition
                val bone = light.bone
                if (bone !in anchors) anchors[bone] = vehicle.getBoneTransform(bone, mc.frameTime)
                val m = anchors[bone] ?: continue
                if (!m.isFinite) continue
                val direction = if (light.shape == VehicleLight.Shape.POINT) Vec3(0.0, 0.0, -1.0) else {
                    val axis = Vec3(-m.m20(), -m.m21(), -m.m22())
                    if (axis.lengthSqr() < 1e-8) continue
                    axis.normalize()
                }
                samples += GunMuzzleLightHandler.Light(
                    vehicle, 0.0, 1.0, strength, light.range, Vec3(m.m30(), m.m31(), m.m32()),
                    direction, lamp.color, lamp.outer, lamp.inner, steady = true,
                    flashlight = lamp.beam, sourceKey = lamp.key
                )
            }
        }
        return samples
    }

    @SubscribeEvent
    fun render(event: RenderLevelStageEvent) {
        if (event.stage != ShaderCompat.worldGlowStage || ShaderCompat.isRenderingShadowPass() ||
            !DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get() || ScopeThermalRenderer.isFullScreenActive()) return
        val lights = visibleLights()
        if (lights.isEmpty()) return
        val pose = event.poseStack
        val camera = event.camera
        val buffers = mc.renderBuffers().bufferSource()
        val buffer = buffers.getBuffer(ModRenderTypes.REFORGING_GLOW)
        for (light in lights) {
            val offset = light.position.subtract(camera.position)
            val distance = offset.length()
            if (distance < 0.06) continue
            val facing = if (light.coneCosOuter == -2f) 1f else
                (-offset.dot(light.direction) / distance * 3.0).coerceIn(0.0, 1.0).toFloat()
            if (facing <= 0f) continue
            // Lift only the visible lens out of the lamp housing. Keep its screen center
            // and angular size fixed, and leave the actual illumination at the bone.
            val scale = 1.0 - minOf(0.125 / distance, 0.1)
            val lens = offset.scale(scale)
            val hit = GunMuzzleLightRenderer.clipFlashlight(light, camera.position.add(lens))
            if (hit.type != HitResult.Type.MISS) continue
            pose.pushPose()
            pose.translate(lens.x, lens.y, lens.z)
            pose.mulPose(camera.rotation())
            pose.scale(scale.toFloat(), scale.toFloat(), 1f)
            val matrix = pose.last().pose()
            val color = light.color
            fun quad(size: Float, alpha: Float) {
                fun vertex(x: Float, y: Float) {
                    buffer.vertex(matrix, x, y, 0f)
                        .color(color.x.toFloat(), color.y.toFloat(), color.z.toFloat(), alpha).endVertex()
                }
                vertex(-size, -size)
                vertex(size, -size)
                vertex(size, size)
                vertex(-size, size)
            }
            val alpha = light.strength.coerceAtMost(1f) * facing
            quad(0.055f, alpha)
            quad(0.09f, alpha * 0.18f)
            pose.popPose()
        }
        if (event.stage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) buffers.endBatch(ModRenderTypes.REFORGING_GLOW)
    }
}
