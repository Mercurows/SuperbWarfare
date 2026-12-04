package com.atsuishio.superbwarfare.client.shader

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.PostChain
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.server.packs.resources.ResourceManagerReloadListener
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent
import net.minecraftforge.client.event.RenderLevelStageEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod.EventBusSubscriber

/**
 * 应用载具数据里配置的第一/第三人称视角后处理：
 * [com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData.firstPersonShader] /
 * [com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData.thirdPersonShader]。
 *
 * 数据里的资源名对应 `assets/<namespace>/shaders/post/<path>.json` 的 PostChain。
 * 第三人称下瞄准（zoomVehicle）时按本模组规则等同于第一人称，因此同样使用 FirstPersonShader。
 *
 * 正常 GUI 可见时在 RenderGuiEvent.Pre（世界和手都画完、GUI 尚未画）处理，这样 HUD 不会被滤镜影响；
 * F1 隐藏 GUI 时不会触发 RenderGuiEvent，退回 RenderLevelStageEvent.AFTER_LEVEL。
 */
@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(value = [Dist.CLIENT], bus = EventBusSubscriber.Bus.MOD)
object VehicleCameraShaderHandler : ResourceManagerReloadListener {
    private val chains = mutableMapOf<ResourceLocation, PostChain>()
    private val unavailable = mutableSetOf<ResourceLocation>()
    private var lastWidth = 0
    private var lastHeight = 0

    override fun onResourceManagerReload(resourceManager: ResourceManager) {
        cleanup()
    }

    @SubscribeEvent
    fun onRegisterReloadListeners(event: RegisterClientReloadListenersEvent) {
        event.registerReloadListener(this)
    }

    /** GUI 可见时使用：世界渲染完成、GUI 尚未开始绘制。 */
    fun renderGui(partialTick: Float) {
        val minecraft = Minecraft.getInstance()
        if (minecraft.options.hideGui && minecraft.screen == null) return
        // 热成像全屏在 renderLevel 末尾绘制，本阶段在其之后：
        // 载具滤镜会作用在热成像画面上（热成像 -> 无人机风格化滤镜），二者叠加。
        apply(minecraft, partialTick)
    }

    /** F1 隐藏 GUI 时使用：RenderGuiEvent 不会触发，退回这个阶段。 */
    fun renderHiddenGui(event: RenderLevelStageEvent) {
        if (event.stage !== RenderLevelStageEvent.Stage.AFTER_LEVEL) return
        val minecraft = Minecraft.getInstance()
        if (!(minecraft.options.hideGui && minecraft.screen == null)) return
        // AFTER_LEVEL 在热成像全屏绘制之前，顺序不对（滤镜会被热成像盖掉）；
        // 热成像 + F1 时先不在这个阶段应用，避免出现“滤镜在热成像之下”的错误顺序。
        if (ClientEventHandler.activeThermalImaging) return
        apply(minecraft, event.partialTick)
    }

    private fun apply(minecraft: Minecraft, partialTick: Float) {
        val player = minecraft.player ?: return
        val vehicle = player.vehicle as? VehicleEntity ?: return
        if (minecraft.gameRenderer.currentEffect() != null) return
        // 光影包会接管世界渲染管线，自定义 PostChain 不再适用
        if (ShaderCompat.isShaderPackActive() || ShaderCompat.isRenderingShadowPass()) return

        val data = vehicle.computed()
        val firstPerson =
            minecraft.options.cameraType == CameraType.FIRST_PERSON ||
                ClientEventHandler.zoomVehicle || ClientEventHandler.isNacelleControl(player)
        val shader = (if (firstPerson) data.firstPersonShader else data.thirdPersonShader) ?: return

        // 窗口尺寸变化后需要同步 resize 已缓存的 PostChain
        if (minecraft.window.width != lastWidth || minecraft.window.height != lastHeight) {
            lastWidth = minecraft.window.width
            lastHeight = minecraft.window.height
            if (chains.isNotEmpty()) {
                chains.values.forEach { chain -> runCatching { chain.resize(lastWidth, lastHeight) } }
            }
        }

        val chain = chainFor(minecraft, shader) ?: return

        RenderSystem.setShaderGameTime(0, partialTick)
        try {
            chain.process(partialTick)
        } catch (exception: Exception) {
            com.atsuishio.superbwarfare.Mod.LOGGER.warn("Failed to process vehicle camera post shader {}", shader, exception)
            cleanup()
            return
        }
        minecraft.mainRenderTarget.bindWrite(true)
        // 保存最后一帧（含滤镜），用于载具被摧毁时的图传丢失效果
        FpvFeedLostEffect.capture(minecraft, vehicle)
    }

    private fun chainFor(minecraft: Minecraft, shader: ResourceLocation): PostChain? {
        val postId = Mod.rl(shader.namespace, "shaders/post/${shader.path}.json")
        chains[postId]?.let { return it }
        if (postId in unavailable) return null

        return try {
            val chain = PostChain(
                minecraft.textureManager,
                minecraft.resourceManager,
                minecraft.mainRenderTarget,
                postId
            )
            chain.resize(minecraft.window.width, minecraft.window.height)
            chains[postId] = chain
            chain
        } catch (exception: Exception) {
            com.atsuishio.superbwarfare.Mod.LOGGER.warn("Failed to load vehicle camera post shader {}", postId, exception)
            unavailable += postId
            null
        }
    }

    private fun cleanup() {
        chains.values.forEach { chain -> runCatching { chain.close() } }
        chains.clear()
        unavailable.clear()
        lastWidth = 0
        lastHeight = 0
    }
}
