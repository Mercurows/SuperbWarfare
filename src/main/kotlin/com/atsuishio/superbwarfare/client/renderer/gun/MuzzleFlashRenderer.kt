package com.atsuishio.superbwarfare.client.renderer.gun

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightHandler
import com.atsuishio.superbwarfare.client.model.gun.GeoGunModel
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.client.renderer.gun.MuzzleFlashRenderer.MAX_VISIBLE_TIME
import com.atsuishio.superbwarfare.compat.acceleratedrendering.AcceleratedRenderingCompat
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.data.gun.ActiveGun
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.isBarrelSilenced
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.item.gun.GunItem
import com.atsuishio.superbwarfare.resource.gun.DefaultGunResource
import com.atsuishio.superbwarfare.resource.gun.GunResource
import com.google.common.collect.MapMaker
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3f
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

object MuzzleFlashRenderer {

    private val FLARE_TEXTURE = Mod.loc("textures/particle/flare.png")

    private const val FLARE_BONE = "flare"
    private const val MUZZLE_FLASH_BONE = "muzzle_flash"
    private const val MAX_VISIBLE_TIME = 0.3
    private const val SHOT_LIFETIME_TICKS = 2.0
    private const val PEAK_BRIGHTNESS_PHASE = 0.5f

    /**
     * 开火窗口（枪口焰可见的那一小段）：主武器看 `fireRotTimer`，副武器看
     * `subWeaponFireRotTimer`，阈值共用 [MAX_VISIBLE_TIME]（见各自的 KDoc），两者都归 0 时不在窗口里。
     *
     * 子弹的"虚拟出膛点"也按这个窗口采样 —— 只有刚开过枪的那一小段里，枪口才代表弹体该出现的位置。
     */
    fun isFiring(): Boolean {
        val timer = if (ClientEventHandler.subWeaponFireRotTimer > 0.0) {
            ClientEventHandler.subWeaponFireRotTimer
        } else {
            ClientEventHandler.fireRotTimer
        }
        return timer > 0.0 && timer < MAX_VISIBLE_TIME
    }

    fun resolveFlareTransform(
        model: GeoGunModel,
        stack: ItemStack,
        attachmentMuzzleTransform: Matrix4f? = null,
        subWeaponFlareTransform: Matrix4f? = null,
        subWeapon: Boolean = ClientEventHandler.subWeaponFireRotTimer > 0.0,
    ): Matrix4f? {
        // 副武器开火：挂点只能是**副武器模型自己的** `flare`。解析不到就返回 `null`（调用方什么都别画），
        // 绝不退回主武器的枪口（榴弹从下挂筒里出去，枪管前端不该喷火），也不叠 `FlarePosition`
        if (subWeapon) {
            return subWeaponFlareTransform?.let { Matrix4f(it) }
        }

        val flarePosition = GunResource.compute(stack).flarePosition
        val flareBone = model.getBone(FLARE_BONE) ?: model.getBone(MUZZLE_FLASH_BONE)
        if (attachmentMuzzleTransform == null && flareBone == null && flarePosition == null) return null

        // 拷贝一份再叠 `FlarePosition`：SBM 目前每次调用都新建矩阵，但别赌它以后不改
        val transform = attachmentMuzzleTransform?.let { Matrix4f(it) }
            ?: flareBone?.let { Matrix4f(model.getGlobalTransform(it.index())) }
            ?: Matrix4f()
        flarePosition?.let {
            transform.translate(it.x.toFloat(), (it.y + 0.02).toFloat(), (-it.z).toFloat())
        }
        return transform
    }

    private val atlas = Mod.loc("textures/particle/muzzle/flash.png")
    // Entity.equals 按 ID 比较，重生或重新追踪时同一 ID 可以属于新的实体实例。
    private val shots = MapMaker().weakKeys().makeMap<LivingEntity, ArrayDeque<Shot>>()

    private class Shot(val start: Double, val host: Any, val barrel: Any, val firstPerson: Boolean) {
        val variant = Random.nextInt(8)
        val angle = Random.nextFloat() * 6.283185f
        val size = 0.8f + Random.nextFloat() * 0.4f
        val sparks = Random.nextFloat()
        var presented = false
    }

    private fun identity(stack: ItemStack): Any = GunData.from(stack).uuid ?: stack

    private fun shotTime(holder: LivingEntity, partialTick: Float): Double =
        holder.level().gameTime.toDouble() + partialTick

    private fun activeShots(holder: LivingEntity, partialTick: Float): ArrayDeque<Shot>? {
        val queue = shots[holder] ?: return null
        if (holder.isAlive && holder.level() === Minecraft.getInstance().level) {
            val now = shotTime(holder, partialTick)
            while (queue.isNotEmpty() && now - queue.first().start > SHOT_LIFETIME_TICKS) queue.removeFirst()
            if (queue.isNotEmpty()) return queue.takeIf { now >= it.first().start }
        }
        shots.remove(holder)
        return null
    }

    fun hasShot(holder: LivingEntity, partialTick: Float): Boolean = activeShots(holder, partialTick) != null

    fun clear(holder: LivingEntity) {
        shots.remove(holder)
        GunMuzzleLightHandler.clear(holder)
    }

    fun clear() {
        shots.clear()
        GunMuzzleLightHandler.clear()
    }

    fun recordShot(holder: LivingEntity, barrel: ItemStack) {
        val mc = Minecraft.getInstance()
        if (!holder.isAlive || holder.level() !== mc.level) return
        val queue = shots.getOrPut(holder) { ArrayDeque() }
        val time = shotTime(holder, mc.timer.getGameTimeDeltaPartialTick(true))
        if (queue.isNotEmpty() && time < queue.last().start) queue.clear()
        while (queue.isNotEmpty() && (time - queue.first().start > SHOT_LIFETIME_TICKS || queue.size >= 8)) queue.removeFirst()
        queue.addLast(Shot(time, identity(holder.mainHandItem), identity(barrel),
            holder === mc.player && mc.options.cameraType.isFirstPerson))
        GunMuzzleLightHandler.recordShot(holder, barrel)
    }

    fun remoteShot(id: Int, weapon: String, subWeapon: Boolean) {
        val mc = Minecraft.getInstance()
        val holder = mc.level?.getEntity(id) as? LivingEntity ?: return
        if (!holder.isAlive || holder === mc.player ||
            mc.gameRenderer.mainCamera.position.distanceToSqr(holder.position()) > 96.0 * 96.0
        ) return
        val active = ActiveGun.stackOf(holder)
        if (active.isEmpty || active.item !is GunItem) return
        val data = GunData.from(active)
        if (data.id != weapon || ActiveGun.isSubWeapon(data) != subWeapon) return
        recordShot(holder, active)
    }

    fun renderShot(
        holder: LivingEntity, host: ItemStack, firstPerson: Boolean, poseStack: PoseStack,
        buffers: MultiBufferSource, anchor: Matrix4f?, flashScale: Float, partialTick: Float,
        emit: (DefaultGunResource, Boolean, Boolean) -> Unit,
    ) {
        val queue = activeShots(holder, partialTick) ?: return
        if (anchor == null || ShaderCompat.isRenderingShadowPass()) return
        val now = shotTime(holder, partialTick)
        val barrel = ActiveGun.stackOf(holder)
        if (barrel.isEmpty) return
        val hostId = identity(host)
        val barrelId = identity(barrel)
        val resource = GunResource.compute(barrel)
        val fx = resource.muzzleFx
        val duration = (fx?.flash?.duration ?: 0.045f).coerceIn(0.015f, 0.09f)
        val silenced = GunData.from(barrel).isBarrelSilenced()
        val matrix = Matrix4f(poseStack.last().pose()).mul(anchor)
        // 第三人称的 PoseStack 已经是“相机相对世界坐标”：位置直接加上相机坐标即可。
        // 这里以前用了 viewPointToWorld/viewPointToWorldOffset，它们会再套一次相机逆旋转，
        // 导致枪口光点随视角绕圈偏移（第一人称的手部 PoseStack 才是 view 空间，不能混用）。
        val billboard = if (firstPerson) {
            null
        } else {
            val camera = Minecraft.getInstance().gameRenderer.mainCamera
            val point = matrix.getTranslation(Vector3f())
            val axis = matrix.transformDirection(0f, 0f, -1f, Vector3f())
            GunMuzzleLightHandler.sample(
                holder, barrel,
                camera.position.add(point.x.toDouble(), point.y.toDouble(), point.z.toDouble()),
                Vec3(axis.x.toDouble(), axis.y.toDouble(), axis.z.toDouble())
            )
            // 枪口焰的正面片需要面向相机；第三人称的世界矩阵没有相机旋转，得单独补上。
            Matrix4f().rotation(camera.rotation())
        }
        for (shot in queue) {
            if (now < shot.start) break
            if (shot.firstPerson != firstPerson || shot.host != hostId || shot.barrel != barrelId) continue
            val age = ((now - shot.start) * 0.05).toFloat()
            if (age > duration && (shot.presented || age > 0.065f)) continue
            val firstFrame = !shot.presented
            if (firstFrame) {
                shot.presented = true
                emit(resource, !firstPerson || fx?.trigger == "shot",
                    !silenced && shot.sparks < (fx?.sparks?.probability ?: 0f).coerceIn(0f, 1f))
            }
            if (silenced || fx?.flash?.enabled == false || flashScale <= 0f) continue
            val phase = if (firstFrame && age >= duration) 0.45f else (age / duration).coerceIn(0f, 1f)
            // Entity-format effects must stay in the current hand/stencil pass with AR too.
            val vanillaAcceleration = AcceleratedRenderingCompat.shouldAccelerate
            if (vanillaAcceleration) AcceleratedRenderingCompat.beginVanillaAcceleration()
            try {
                drawFlash(buffers, matrix, billboard, resource, flashScale, shot, phase, firstFrame)
            } finally {
                if (vanillaAcceleration) AcceleratedRenderingCompat.endVanillaAcceleration()
            }
        }
    }

    private fun drawFlash(
        buffers: MultiBufferSource, matrix: Matrix4f, billboard: Matrix4f?, resource: DefaultGunResource,
        flashScale: Float, shot: Shot, phase: Float, firstFrame: Boolean,
    ) {
        val fx = resource.muzzleFx
        val size = resource.flareSize * shot.size * flashScale * (1f - 0.35f * phase)
        if (size <= 0f) return
        drawFlashQuads(
            buffers = buffers,
            matrix = matrix,
            size = size,
            variant = shot.variant,
            angle = shot.angle,
            phase = phase,
            firstFrame = firstFrame,
            legacy = fx == null && !resource.hasSmoke,
            variants = (fx?.flash?.variants ?: 8).coerceIn(1, 8),
            billboard = billboard,
            lengthScale = (fx?.flash?.length ?: 0.85f).coerceIn(0f, 3f),
        )
    }

    /**
     * 载具武器的枪口火光：与手持枪械共用同一套贴图、寿命与淡出曲线。
     *
     * 是否播放、大小倍率由载具武器数据 `HasMuzzleFlash` / `MuzzleFlashSize` 控制，
     * 调用方负责把 `matrix` 摆到武器射击骨骼的位置/朝向上。
     */
    fun drawVehicleFlash(
        buffers: MultiBufferSource, matrix: Matrix4f, size: Float,
        variant: Int, angle: Float, phase: Float, firstFrame: Boolean,
    ) {
        if (size <= 0f) return
        drawFlashQuads(
            buffers = buffers,
            matrix = matrix,
            size = size,
            variant = variant,
            angle = angle,
            phase = phase,
            firstFrame = firstFrame,
            legacy = false,
            variants = 8,
            lengthScale = 0.85f,
            billboard = Matrix4f().rotation(Minecraft.getInstance().gameRenderer.mainCamera.rotation()),
        )
    }

    private fun drawFlashQuads(
        buffers: MultiBufferSource, matrix: Matrix4f, size: Float,
        variant: Int, angle: Float, phase: Float, firstFrame: Boolean,
        legacy: Boolean, variants: Int, lengthScale: Float, billboard: Matrix4f?,
    ) {
        // 第一帧可能已落在淡出区间，先让玩家看到完整的闪光。
        val remaining = ((1f - phase) / (1f - PEAK_BRIGHTNESS_PHASE)).coerceAtMost(1f)
        val alpha = if (firstFrame) 255 else (255 * remaining * remaining * (3f - 2f * remaining)).roundToInt()
        if (alpha == 0) return
        val consumer = buffers.getBuffer(ModRenderTypes.MUZZLE_FLASH_TYPE.apply(if (legacy) FLARE_TEXTURE else atlas))
        val index = variant % variants
        val u = if (legacy) 0f else index / 8f
        val du = if (legacy) 1f else 0.125f
        val center = matrix.getTranslation(Vector3f())
        val radius = size * matrix.getScale(Vector3f()).x * (if (legacy) 0.5f else 0.26f)
        val core = Matrix4f().translation(center)
        // 第一人称的矩阵已经带相机旋转，正面片天然面向相机；
        // 第三人称不加这一下的话，正面片永远朝向世界 +Z，换角度就看不见了。
        if (billboard != null) core.mul(billboard)
        core.rotateZ(angle).scale(radius)
        fun quadPoint(m: Matrix4f, x: Float, y: Float, z: Float, tx: Float, ty: Float, opacity: Int,
                      nx: Float = 0f, ny: Float = 0f, nz: Float = 1f) {
            consumer.addVertex(m, x, y, z).setColor(255, 255, 255, opacity).setUv(tx, ty)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(LightTexture.FULL_BRIGHT)
                .setNormal(nx, ny, nz)
        }
        val v = if (legacy) 1f else 0.5f
        quadPoint(core, -1f, -1f, 0f, u, v, alpha)
        quadPoint(core, 1f, -1f, 0f, u + du, v, alpha)
        quadPoint(core, 1f, 1f, 0f, u + du, 0f, alpha)
        quadPoint(core, -1f, 1f, 0f, u, 0f, alpha)
        if (legacy) return
        val length = size * lengthScale
        val facing = Vector3f(center).negate()
        if (facing.lengthSquared() < 1e-8f) return
        facing.normalize()
        repeat(2) { i ->
            val tongue = Matrix4f(matrix).rotateZ(angle + i * 1.5707963f)
            val side = tongue.transformDirection(1f, 0f, 0f, Vector3f())
            val axis = tongue.transformDirection(0f, 0f, -1f, Vector3f())
            val normal = side.cross(axis)
            if (normal.lengthSquared() < 1e-10f) return@repeat
            val fade = ((abs(normal.normalize().dot(facing)) - 0.08f) / 0.32f).coerceIn(0f, 1f)
            val opacity = (alpha * fade * 0.88f).toInt()
            if (opacity == 0) return@repeat
            val w = size * 0.20f
            quadPoint(tongue, -w, 0f, 0f, u, 1f, opacity, normal.x, normal.y, normal.z)
            quadPoint(tongue, w, 0f, 0f, u + du, 1f, opacity, normal.x, normal.y, normal.z)
            quadPoint(tongue, w, 0f, -length, u + du, 0.5f, opacity, normal.x, normal.y, normal.z)
            quadPoint(tongue, -w, 0f, -length, u, 0.5f, opacity, normal.x, normal.y, normal.z)
        }
    }
}
