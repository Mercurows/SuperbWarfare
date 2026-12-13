package com.atsuishio.superbwarfare.client.lighting

import com.atsuishio.superbwarfare.client.overlay.OverlayTraceHandler
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer
import com.atsuishio.superbwarfare.compat.sable.SableCompatHandler
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.data.attachment.AttachmentDefinition
import com.atsuishio.superbwarfare.data.gun.ActiveGun
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.value.AttachmentType
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.resource.gun.GunResource
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.TreeModelInstance
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.vertex.VertexFormat
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.core.BlockPos
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.api.distmarker.OnlyIn
import org.joml.Matrix4f
import org.joml.Vector3f
import java.lang.ref.WeakReference
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 枪械专用的短时渲染光源；不写入方块光照，也不触发区块更新。 */
@OnlyIn(Dist.CLIENT)
object GunMuzzleLightHandler {

    private const val MAX_SOURCES = 64
    private const val WALL_CLEARANCE = 0.12
    private const val MODEL_LIGHT_RADIUS = 2.5
    private const val NEAR_SHADOW_TESTS = 72
    private const val FAR_SHADOW_TESTS = 16
    private const val MODEL_HIGHLIGHT_GAIN = 3.2
    private const val MODEL_SHADOW_VISIBILITY = 0.0

    /** 枪口到持枪者眼睛的合理上限；超过说明取到了别的坐标空间里的枪口位置。 */
    private const val MAX_MUZZLE_DISTANCE = 32.0

    private data class SourceKey(val holder: Int, val barrel: Any)
    private data class MuzzleSample(
        val holder: WeakReference<LivingEntity>, val position: Vec3, val direction: Vec3, val time: Double,
    )

    class Light(
        val holder: LivingEntity,
        val start: Double,
        val duration: Double,
        val strength: Float,
        val radius: Float,
        var position: Vec3,
        var direction: Vec3,
        val color: Vec3 = Vec3(1.0, 0.64, 0.28),
        val coneCosOuter: Float = -2f,
        val coneCosInner: Float = -2f,
        val steady: Boolean = false,
        val shadowThickness: Float = 0.65f,
        val selfMask: Float = 0f,
        val flashlight: FlashlightHandler.Emitter? = null,
        val muzzleFlash: Boolean = false,
        val sourceKey: Any,
    ) {
        var blocked = false

        fun intensity(time: Double): Float =
            if (steady) strength else strength * envelope(time - start, duration)
    }

    private var world: ClientLevel? = null
    private val lights = linkedMapOf<SourceKey, Light>()
    private val samples = linkedMapOf<SourceKey, MuzzleSample>()
    private var firstPersonShot: Pair<SourceKey, Light>? = null
    private var modelLight: ModelLight? = null

    /** 同一枪管连射刷新同一个脉冲，亮度不会随弹丸或渲染次数累加。时间单位为 tick。 */
    @JvmStatic
    fun envelope(age: Double, duration: Double): Float {
        if (age < 0.0 || duration <= 0.0 || age >= duration) return 0f
        // 短暂保持峰值后再衰减，避免在常见帧率下只有一帧很弱的环境光。
        val hold = minOf(duration * 0.2, 0.3)
        val remaining = (1.0 - ((age - hold) / (duration - hold)).coerceIn(0.0, 1.0)).toFloat()
        return remaining * remaining * (3f - 2f * remaining)
    }

    private fun identity(stack: ItemStack): Any = GunData.from(stack).uuid ?: stack

    private fun time(): Double {
        val mc = Minecraft.getInstance()
        return (mc.level?.gameTime ?: 0L).toDouble() + mc.timer.getGameTimeDeltaPartialTick(true)
    }

    private fun syncWorld() {
        val current = Minecraft.getInstance().level
        if (world !== current) {
            lights.clear()
            samples.clear()
            firstPersonShot = null
            world = current
        }
    }

    fun recordShot(holder: LivingEntity, barrel: ItemStack) {
        syncWorld()
        if (!holder.isAlive || holder.level() !== world || !DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get()) return
        // 修理工具的持续焊接光仍由旧工具光效入口管理，避免重复照明。
        if (barrel.`is`(ModItems.REPAIR_TOOL.get())) return
        val params = MuzzleFlashHelper.calculateFromStack(barrel) ?: return
        val muzzleScale = GunData.from(barrel).attachment.id(AttachmentType.MUZZLE)
            ?.let(AttachmentDefinition::from)?.muzzleFlashScale ?: 1f
        if (muzzleScale <= 0f) return
        val resource = GunResource.compute(barrel)
        if (resource.muzzleFx?.flash?.enabled == false) return
        val now = time()
        lights.entries.removeIf { it.value.intensity(now) <= 0f }
        val key = SourceKey(holder.id, identity(barrel))
        val previous = lights[key]
        if (previous == null && lights.size >= MAX_SOURCES) {
            // 本地枪口永远优先；远处射手不会挤掉近处的光源。
            val camera = Minecraft.getInstance().gameRenderer.mainCamera.position
            val furthest = lights.maxByOrNull { it.value.position.distanceToSqr(camera) } ?: return
            if (holder !== Minecraft.getInstance().player &&
                holder.position().distanceToSqr(camera) >= furthest.value.position.distanceToSqr(camera)) return
            lights.remove(furthest.key)
        }
        val level = params.maxLevel.coerceIn(1, 15)
        val sample = freshSample(key, holder, now)
        val direction = sample?.direction ?: holder.lookAngle.normalize()
        val light = Light(holder, now,
            // 环境补光比枪口焰贴图稍长；QBZ 的 41ms 火焰不应限制房间照明的可见时间。
            ((resource.muzzleFx?.flash?.duration?.toDouble() ?: 0.045) + 0.055).coerceIn(0.09, 0.14) * 20.0,
            (level / 12f * muzzleScale.coerceAtMost(1f)).coerceIn(0.02f, 1f), (2f + level * 0.25f),
            sample?.position ?: holder.eyePosition.add(direction.scale(0.6)), direction,
            color = params.color, muzzleFlash = true, sourceKey = key)
        lights[key] = light
        if (holder === Minecraft.getInstance().player) firstPersonShot = key to light
    }

    /** 模型渲染只更新挂点，不生成新光源。阴影 pass 不允许覆盖可见场景的挂点。 */
    fun sample(holder: LivingEntity, barrel: ItemStack, position: Vec3, direction: Vec3) {
        if (ShaderCompat.isRenderingShadowPass()) return
        syncWorld()
        if (!holder.isAlive || holder.level() !== world || !DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get() || barrel.isEmpty) return
        val key = SourceKey(holder.id, identity(barrel))
        val previous = samples[key]
        if (previous == null && samples.size >= MAX_SOURCES) samples.remove(samples.keys.first())
        val reference = previous?.holder?.takeIf { it.get() === holder } ?: WeakReference(holder)
        samples[key] = MuzzleSample(reference, position, direction, time())
    }

    private fun freshSample(key: SourceKey, holder: LivingEntity, now: Double): MuzzleSample? =
        samples[key]?.takeIf { it.holder.get() === holder && now - it.time in 0.0..1.0 }

    private fun updatePosition(light: Light, position: Vec3, direction: Vec3) {
        val level = world ?: return
        light.direction = direction.normalize()
        val mc = Minecraft.getInstance()
        val camera = mc.gameRenderer.mainCamera
        val firstPerson = light.holder === mc.player && camera.entity === light.holder && mc.options.cameraType.isFirstPerson
        val eye = if (firstPerson) camera.position else light.holder.getEyePosition(mc.timer.getGameTimeDeltaPartialTick(true))
        val viewDirection = if (firstPerson) Vec3(camera.lookVector).normalize()
            else light.holder.getViewVector(mc.timer.getGameTimeDeltaPartialTick(true)).normalize()

        // Sable 适配
        val sableFrame = if (SableCompatHandler.hasMod()) {
            SableCompatHandler.muzzleLightFrame(light.holder, eye, position, viewDirection)
        } else {
            null
        }
        val clipEye = sableFrame?.eye ?: eye
        val clipMuzzle = sableFrame?.muzzle ?: position
        val clipDirection = sableFrame?.direction ?: viewDirection
        if (sableFrame != null) {
            light.direction = SableCompatHandler.muzzleLightDirectionToWorld(light.holder, clipDirection) ?: clipDirection
        }

        val muzzleOffset = clipMuzzle.subtract(clipEye)
        if (!muzzleOffset.x.isFinite() || !muzzleOffset.y.isFinite() || !muzzleOffset.z.isFinite() ||
            muzzleOffset.lengthSqr() > MAX_MUZZLE_DISTANCE * MAX_MUZZLE_DISTANCE
        ) {
            light.blocked = true
            return
        }

        val muzzleDepth = muzzleOffset.dot(clipDirection)
        val viewHit = OverlayTraceHandler.traceViewBlocks(light.holder, clipEye, clipDirection, muzzleDepth)
        val limited = clampToViewDistance(clipEye, clipMuzzle, clipDirection, viewHit)
        // 视线与偏在一侧的模型枪口不在同一条射线上，缩回之后仍需检查侧墙。
        val hit = level.clip(ClipContext(clipEye, limited, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, light.holder))
        val candidate = if (hit.type == HitResult.Type.MISS) limited else offsetFromWall(clipEye, hit)
        // 射线只验证中心；再验证光源周围的体积，覆盖斜墙、墙角与半砖边缘。
        val point = retreatToClearPosition(clipEye, candidate) { center ->
            val box = AABB(center.x - WALL_CLEARANCE, center.y - WALL_CLEARANCE, center.z - WALL_CLEARANCE,
                center.x + WALL_CLEARANCE, center.y + WALL_CLEARANCE, center.z + WALL_CLEARANCE)
            !level.getBlockCollisions(light.holder, box).iterator().hasNext()
        }
        light.blocked = point == null
        if (point != null) {
            light.position = if (sableFrame != null) {
                SableCompatHandler.muzzleLightPointToWorld(light.holder, point) ?: point
            } else {
                point
            }
        }
    }

    /** 按视线深度取最小值；侧向和高度偏移同比缩回，保持原枪口方向上的位置关系。 */
    private fun clampToViewDistance(eye: Vec3, muzzle: Vec3, viewDirection: Vec3, hit: BlockHitResult): Vec3 {
        if (hit.type == HitResult.Type.MISS) return muzzle
        val offset = muzzle.subtract(eye)
        val muzzleDepth = offset.dot(viewDirection)
        if (muzzleDepth <= 0.0) return muzzle
        val wallDepth = hit.location.subtract(eye).dot(viewDirection)
        val depth = minOf(muzzleDepth, (wallDepth - WALL_CLEARANCE).coerceAtLeast(0.0))
        var fraction = depth / muzzleDepth
        // 斜视墙面时，视线距离不等于垂直墙面的距离；侧向偏移也必须受命中平面约束。
        val normal = Vec3.atLowerCornerOf(hit.direction.normal)
        val towardsWall = -offset.dot(normal)
        if (towardsWall > 1e-8) {
            val clearance = eye.subtract(hit.location).dot(normal)
            fraction = minOf(fraction, ((clearance - WALL_CLEARANCE) / towardsWall).coerceIn(0.0, 1.0))
        }
        return if (fraction >= 1.0) muzzle else eye.add(offset.scale(fraction))
    }

    /** 只沿已经通过射线检测的线段缩回；找不到安全眼位时跳过这一帧环境光。 */
    private fun retreatToClearPosition(eye: Vec3, desired: Vec3, isClear: (Vec3) -> Boolean): Vec3? {
        if (isClear(desired)) return desired
        if (!isClear(eye)) return null
        var safe = 0.0
        var blocked = 1.0
        val offset = desired.subtract(eye)
        repeat(8) {
            val middle = (safe + blocked) * 0.5
            if (isClear(eye.add(offset.scale(middle)))) safe = middle else blocked = middle
        }
        return eye.add(offset.scale(safe))
    }

    /** 沿命中面的法线留出间隙，避免斜着贴墙时沿射线回退仍然太靠近表面。 */
    private fun offsetFromWall(eye: Vec3, hit: BlockHitResult): Vec3 {
        if (hit.isInside) return eye
        val clearance = minOf(WALL_CLEARANCE, eye.distanceTo(hit.location))
        return hit.location.add(Vec3.atLowerCornerOf(hit.direction.normal).scale(clearance))
    }

    fun visibleLights(): List<Light> {
        syncWorld()
        if (!DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get()) {
            lights.clear()
            return emptyList()
        }
        val mc = Minecraft.getInstance()
        val now = time()
        lights.entries.removeIf { (_, light) -> !light.holder.isAlive || light.intensity(now) <= 0f }
        val camera = mc.gameRenderer.mainCamera.position
        // 开火和模型渲染只提交挂点，入选的光源在世界补光时各做一次方块检测。
        return lights.entries.sortedBy { (_, light) ->
            if (light.holder === mc.player) -1.0 else light.position.distanceToSqr(camera)
        }
            .take(DisplayConfig.MUZZLE_LIGHT_LIMIT.get())
            .mapNotNull { (key, light) ->
                val sample = freshSample(key, light.holder, now)
                val direction = sample?.direction ?: light.holder.lookAngle
                val position = sample?.position ?: light.holder.eyePosition.add(direction.scale(0.6))
                updatePosition(light, position, direction)
                light.takeUnless { it.blocked }
            }
    }

    @JvmStatic
    private fun firstPersonStrength(): Float {
        val mc = Minecraft.getInstance()
        if (!DisplayConfig.ENABLE_FIRE_FLASH_LIGHT.get() || !mc.options.cameraType.isFirstPerson ||
            ShaderCompat.isRenderingShadowPass() || ScopeThermalRenderer.isFullScreenActive()) return 0f
        val player = mc.player ?: return 0f
        if (!player.isAlive || mc.cameraEntity !== player || player.level() !== world) return 0f
        val (key, light) = firstPersonShot ?: return 0f
        if (light.holder !== player) return 0f
        val age = time() - light.start
        if (age !in 0.0..<3.0) return 0f
        val active = ActiveGun.stackOf(player)
        if (active.isEmpty || key != SourceKey(player.id, identity(active))) return 0f
        // 枪身补光略晚于火焰贴图熄灭，夜间也能看清受光的前端零件。
        val fade = ((3.0 - age) / 2.35).coerceIn(0.0, 1.0).toFloat()
        return light.strength * fade * fade * (3f - 2f * fade) * DisplayConfig.MUZZLE_LIGHT_STRENGTH.get().toFloat()
    }

    @JvmStatic
    fun beginFirstPersonModelLight(model: TreeModelInstance, pose: Matrix4f, anchor: Matrix4f?): AutoCloseable {
        val previous = modelLight
        modelLight = null
        val strength = firstPersonStrength()
        if (anchor != null && strength > 0f) {
            val muzzle = Matrix4f(pose).mul(anchor)
            val tip = muzzle.getTranslation(Vector3f())
            val forward = muzzle.transformDirection(0f, 0f, -1f, Vector3f())
            if (forward.lengthSquared() > 1e-8f) tip.add(forward.normalize(0.055f))
            // 第一人称模型补光：真实枪口经常偏在屏幕一侧，只有前端受光。
            // 把光源的相机 x/y 移到屏幕中心（保留枪口深度），让枪身受光分布更接近"枪口火球"而不是点光源。
            val centered = Vector3f(0f, 0f, tip.z)
            modelLight = ModelLight(Vec3(centered), strength).also { it.addOccluder(model, pose) }
        }
        return AutoCloseable {
            modelLight = previous
        }
    }

    @JvmStatic
    fun renderLitModel(
        source: MultiBufferSource, model: TreeModelInstance?, pose: Matrix4f,
        texture: ResourceLocation, first: RenderType, second: RenderType,
        immediate: Boolean = false,
        draw: (MultiBufferSource) -> Unit,
    ) {
        val light = modelLight
        if (light == null) {
            draw(source)
            return
        }
        if (model != null) light.addOccluder(model, pose)

        val consumers = mutableMapOf<RenderType, ModelLightConsumer>()
        val litSource = MultiBufferSource { type ->
            val original = source.getBuffer(type)
            val mode = type.mode()
            if ((type !== first && type !== second) || type.format() != DefaultVertexFormat.NEW_ENTITY ||
                (mode != VertexFormat.Mode.QUADS && mode != VertexFormat.Mode.TRIANGLES)
            ) {
                return@MultiBufferSource original
            }
            val consumer = consumers.getOrPut(type) {
                ModelLightConsumer(light)
            }
            consumer.target = original
            consumer
        }
        draw(litSource)
    }

    /** 保留旧调用点；灯光贴图方案不需要额外 flush。 */
    @JvmStatic
    fun flushFirstPersonModelLight() = Unit

    private class ModelOccluder(val model: TreeModelInstance, val pose: Matrix4f)

    private class ModelLight(private val muzzle: Vec3, private val strength: Float) {
        private val occluders = mutableListOf<ModelOccluder>()
        private val shadows = Long2DoubleOpenHashMap()
        private var nearTests = 0
        private var farTests = 0

        fun addOccluder(model: TreeModelInstance, pose: Matrix4f) {
            if (occluders.none { it.model === model && it.pose == pose }) {
                occluders.add(ModelOccluder(model, Matrix4f(pose)))
            }
        }

        fun exposure(x: Double, y: Double, z: Double, nx: Float, ny: Float, nz: Float): Double {
            val dx = muzzle.x - x
            val dy = muzzle.y - y
            val dz = muzzle.z - z
            val distanceSquared = dx * dx + dy * dy + dz * dz
            if (distanceSquared >= MODEL_LIGHT_RADIUS * MODEL_LIGHT_RADIUS) return 0.0
            val normalSquared = nx * nx + ny * ny + nz * nz
            if (normalSquared < 1e-6f) return 0.0
            val distance = sqrt(distanceSquared)
            val facing = (nx * dx + ny * dy + nz * dz) / (distance * sqrt(normalSquared)).coerceAtLeast(0.001)
            val angular = ((facing + 0.25) / 1.25).coerceIn(0.0, 1.0)
            val range = 1.0 - distance / MODEL_LIGHT_RADIUS
            // 局部光：只照亮朝向枪口、距离足够近的面；不额外加环境项，让背光面保持暗，形成对比。
            // 用 range^1.5 而不是 range²：枪口附近保持更亮，同时中段不会掉得太快。
            return strength * angular * range * sqrt(range) * 8.0
        }

        fun visibility(x: Double, y: Double, z: Double, nx: Float, ny: Float, nz: Float): Double {
            val near = muzzle.distanceToSqr(x, y, z) < 0.8 * 0.8
            val cell = BlockPos.asLong((x * 6).roundToInt(), (y * 6).roundToInt(), (z * 6).roundToInt())
            val previous = shadows.getOrDefault(cell, -1.0)
            if (previous >= 0.0) return previous
            val used = if (near) nearTests else farTests
            val limit = if (near) NEAR_SHADOW_TESTS else FAR_SHADOW_TESTS
            // 额度按实际模型检测计数，整把枪、配件和双臂共用。
            if (used + occluders.size > limit) return 0.5
            val normal = Vec3(nx.toDouble(), ny.toDouble(), nz.toDouble()).normalize()
            val start = Vec3(x, y, z).add(normal.scale(0.018))
            val edge = muzzle.add(normal.scale(0.15))
            for (occluder in occluders) {
                if (near) nearTests++ else farTests++
                val hit = occluder.model.rayTrace(occluder.pose, Vec3.ZERO, start, edge)?.t()
                if (hit != null && hit in 0.04..0.97) {
                    shadows.put(cell, MODEL_SHADOW_VISIBILITY)
                    return MODEL_SHADOW_VISIBILITY
                }
            }
            shadows.put(cell, 1.0)
            return 1.0
        }

        fun blockLight(x: Double, y: Double, z: Double, nx: Float, ny: Float, nz: Float, original: Int): Int {
            if (original >= LightTexture.FULL_BLOCK) return original
            val exposure = exposure(x, y, z, nx, ny, nz)
            if (exposure <= 1e-5) return maxOf(original, 0)
            val energy = (exposure * visibility(x, y, z, nx, ny, nz) * MODEL_HIGHLIGHT_GAIN).coerceIn(0.0, 1.0)
            val level = (sqrt(energy) * 15.0).roundToInt()
            return maxOf(original, level * 16)
        }
    }

    /** 只提升 UV2 的方块光分量，保留天空光和模型原有的亮度下限。 */
    private class ModelLightConsumer(private val light: ModelLight) : VertexConsumer {
        lateinit var target: VertexConsumer
        private var x = 0.0
        private var y = 0.0
        private var z = 0.0
        private var nx = 0f
        private var ny = 0f
        private var nz = 0f
        private var blockLight = 0
        private var skyLight = 0
        private var hasNormal = false
        private var hasLight = false

        override fun addVertex(
            x: Float, y: Float, z: Float, color: Int, u: Float, v: Float,
            overlay: Int, packedLight: Int, nx: Float, ny: Float, nz: Float,
        ) {
            val block = light.blockLight(x.toDouble(), y.toDouble(), z.toDouble(), nx, ny, nz, packedLight and 0xFFFF)
            val lit = (packedLight and -0x10000) or block
            target.addVertex(x, y, z, color, u, v, overlay, lit, nx, ny, nz)
        }

        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer {
            target.addVertex(x, y, z)
            this.x = x.toDouble()
            this.y = y.toDouble()
            this.z = z.toDouble()
            hasNormal = false
            hasLight = false
            return this
        }

        override fun setColor(r: Int, g: Int, b: Int, a: Int): VertexConsumer {
            target.setColor(r, g, b, a)
            return this
        }

        override fun setUv(u: Float, v: Float): VertexConsumer {
            target.setUv(u, v)
            return this
        }

        override fun setUv1(u: Int, v: Int): VertexConsumer {
            target.setUv1(u, v)
            return this
        }

        override fun setUv2(u: Int, v: Int): VertexConsumer {
            blockLight = u
            skyLight = v
            hasLight = true
            if (hasNormal) writeLighting()
            return this
        }

        override fun setNormal(x: Float, y: Float, z: Float): VertexConsumer {
            nx = x
            ny = y
            nz = z
            hasNormal = true
            if (hasLight) writeLighting()
            return this
        }

        // 1.21 没有 endVertex，收到 UV2 和法线后即可合并补光。
        private fun writeLighting() {
            target.setUv2(light.blockLight(x, y, z, nx, ny, nz, blockLight), skyLight)
            target.setNormal(nx, ny, nz)
        }
    }

    @JvmStatic
    fun clear(holder: LivingEntity) {
        lights.values.removeIf { it.holder === holder }
        samples.values.removeIf { it.holder.get() === holder }
        if (firstPersonShot?.second?.holder === holder) firstPersonShot = null
    }

    @JvmStatic
    fun clear() {
        lights.clear()
        samples.clear()
        firstPersonShot = null
        modelLight = null
        world = null
    }
}
