package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.event.ClientGunFireEvent
import com.atsuishio.superbwarfare.api.event.ClientVehicleFireEvent
import com.atsuishio.superbwarfare.capability.living.RadiationCapability
import com.atsuishio.superbwarfare.client.ClientRenderHandler
import com.atsuishio.superbwarfare.client.ClientSyncedEntityHandler
import com.atsuishio.superbwarfare.client.animation.AnimationCurves
import com.atsuishio.superbwarfare.client.animation.gun.GeoGunAnimationInstance
import com.atsuishio.superbwarfare.client.animation.gun.GunDrawAnimation
import com.atsuishio.superbwarfare.client.animation.gun.GunSprintAnimation
import com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera
import com.atsuishio.superbwarfare.client.gun.*
import com.atsuishio.superbwarfare.client.lighting.*
import com.atsuishio.superbwarfare.client.overlay.*
import com.atsuishio.superbwarfare.client.renderer.entity.VehicleMuzzleFlash
import com.atsuishio.superbwarfare.client.renderer.gun.GeoGunRenderer
import com.atsuishio.superbwarfare.client.renderer.gun.MuzzleFlashRenderer
import com.atsuishio.superbwarfare.client.renderer.projectile.ReforgingBallRenderer
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeLensPostProcessor
import com.atsuishio.superbwarfare.client.renderer.special.NuclearExplosionRenderer
import com.atsuishio.superbwarfare.client.shader.RadiationShaderHandler
import com.atsuishio.superbwarfare.client.shader.VehicleCameraShaderHandler
import com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder
import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.config.server.MiscConfig
import com.atsuishio.superbwarfare.data.attachment.AttachmentDefinition
import com.atsuishio.superbwarfare.data.attachment.SubWeaponInfo
import com.atsuishio.superbwarfare.data.gun.*
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.Type63Entity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCameraUtils
import com.atsuishio.superbwarfare.init.*
import com.atsuishio.superbwarfare.item.LungeMineItem
import com.atsuishio.superbwarfare.item.attachment.SubWeaponItem
import com.atsuishio.superbwarfare.item.gun.GunItem
import com.atsuishio.superbwarfare.network.message.send.*
import com.atsuishio.superbwarfare.perk.Perk
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.gun.GunResource
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.world.saveddata.TDMSavedData
import com.github.mcmodderanchor.simplebedrockmodel.v1.client.handler.FirstPersonRenderHandler
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.math.Axis
import net.minecraft.ChatFormatting
import net.minecraft.client.CameraType
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ReceivingLevelScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.*
import net.minecraft.world.entity.npc.AbstractVillager
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.*
import net.neoforged.neoforge.client.gui.VanillaGuiLayers
import net.neoforged.neoforge.common.util.TriState
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.joml.Vector3f
import org.lwjgl.glfw.GLFW
import top.theillusivec4.curios.api.CuriosApi
import java.util.*
import kotlin.experimental.or
import kotlin.math.*

@EventBusSubscriber(Dist.CLIENT)
object ClientEventHandler {
    internal var activeHandwheel: Int? = null

    @JvmField
    var zoomTime: Double = 0.0

    /**
     * 把 `zoomTime`（0 腰射 → 1 完全瞄准）换算成真正用于插值的值，走 `EASE_IN_OUT_QUINT`
     */
    @JvmStatic
    fun aimingProgress(rawProgress: Double): Float =
        AnimationCurves.EASE_IN_OUT_QUINT.apply(rawProgress.coerceIn(0.0, 1.0)).toFloat()

    @JvmStatic
    fun lensZoomWorldScale(zoom: Double): Double {
        val ratio = DisplayConfig.LENS_ZOOM_RATIO.get()
        if (ratio <= 0.0) return zoom
        return zoom.pow(1.0 - ratio)
    }

    @JvmField
    var bipodViewTime: Double = 0.0


    internal const val BIPOD_VIEW_DURATION_SECONDS = 0.35f
    private const val TICKS_PER_SECOND = 20f

    private const val BIPOD_RECOIL_POSE = 0.1f


    private const val DEPLOYED_RECOIL_POSE = BIPOD_RECOIL_POSE * 0.1f

    @JvmStatic
    fun bipodViewStep(): Double = getDelta().toDouble() / (BIPOD_VIEW_DURATION_SECONDS * TICKS_PER_SECOND)

    @JvmField
    var swayTime: Double = 0.0

    @JvmField
    var swayX: Double = 0.0

    @JvmField
    var swayY: Double = 0.0

    // 行走样张的相位（秒）
    @JvmField
    var walkTime: Double = 0.0

    // 奔跑样张的相位（秒）
    @JvmField
    var sprintTime: Double = 0.0

    @JvmField
    var movePosX: Double = 0.0

    @JvmField
    var movePosY: Double = 0.0

    @JvmField
    var moveRotZ: Double = 0.0

    // 奔跑姿势的旋转/位移权重（0..1）
    @JvmField
    var sprintRotWeight: Double = 0.0

    @JvmField
    var sprintPosWeight: Double = 0.0

    // 当前过渡按哪支淡出片段走：枪型是手枪（`GunType` = Handgun）用样张里的手枪淡出
    @JvmField
    var sprintHandgun: Boolean = false

    private val sprintRotTransition = SprintTransition(rot = true)
    private val sprintPosTransition = SprintTransition(rot = false)

    // 滞空权重：0 = 只留基准姿势（详见 [GunSprintAnimation.BASE_POSITION] / [GunSprintAnimation.BASE_ROTATION]）
    @JvmField
    var sprintAirFade: Double = 0.0

    // 奔跑姿势的缓入缓出时长
    // 标准重量：这个重量的枪不缩放，就是 SPRINT_EASE_IN_SECONDS / SPRINT_EASE_OUT_SECONDS
    const val SPRINT_EASE_WEIGHT_STANDARD = 6.0

    // 重量对时长的缩放指数：越小越"轻重枪一样快"（0.25 = 四次方根，重量 1~20 只差 0.64~1.35 倍）
    const val SPRINT_EASE_WEIGHT_POWER = 0.25

    // 标准枪的过渡整段时长（秒）：进
    const val SPRINT_EASE_IN_SECONDS = 0.5f

    // 标准枪的过渡整段时长（秒）：出
    const val SPRINT_EASE_OUT_SECONDS = 0.8f

    // 奔跑样张的相位推进速率
    const val SPRINT_ANIM_RATE = 0.06f

    // 行走样张的相位推进速率（同一支样张文件里的 `walk_simple`，照旧正弦的步频取的数）
    const val WALK_ANIM_RATE = 0.06f

    // 摆动相位与滞空淡入淡出的时间尺度：3.7 * deltaFrameTime
    const val SPRINT_EASE_TIMES = 3.7f

    // 单帧 delta 的上限（tick）：掉帧时不要一步跳完
    const val SPRINT_EASE_MAX_DELTA_TICKS = 0.8f

    // 过渡片段和循环段互淡的那一段占整段的比例（两头各留，缓动衔接）
    const val SPRINT_CLIP_BLEND = 0.3f

    // 过渡中途掉头（进 ↔ 出）时上一帧的姿势跟新片段互淡的时长（tick）：要抹的缝只跟样张有关，跟枪重无关
    const val SPRINT_FLIP_TICKS = 4.0f

    // 这一帧走了几个 tick
    @JvmStatic
    fun sprintDelta(deltaFrameTime: Float): Float =
        deltaFrameTime.coerceAtMost(SPRINT_EASE_MAX_DELTA_TICKS)

    // 奔跑姿势缓动的时间尺度
    @JvmStatic
    fun sprintEaseTimes(deltaFrameTime: Float): Float =
        SPRINT_EASE_TIMES * sprintDelta(deltaFrameTime)

    // 过渡的整段时长（tick）：标准时长 × 重量比 ^ SPRINT_EASE_WEIGHT_POWER ÷ 疾跑切换速度
    @JvmStatic
    fun sprintEaseDuration(incoming: Boolean, weight: Double, switchSpeed: Double): Double {
        val seconds = if (incoming) SPRINT_EASE_IN_SECONDS else SPRINT_EASE_OUT_SECONDS
        val ratio = (weight / SPRINT_EASE_WEIGHT_STANDARD).coerceAtLeast(0.0).pow(SPRINT_EASE_WEIGHT_POWER)
        return seconds * TICKS_PER_SECOND * ratio / switchSpeed.coerceAtLeast(0.1)
    }

    // 奔跑过渡的一条通道：相位沿样张的进出片段推进，权重取曲线的值
    class SprintTransition(private val rot: Boolean) {
        private var phase = 0.0

        // 当前相位所在的是进曲线还是出曲线
        private var entering = true

        // 上一帧报出去的权重：出曲线尾巴不单调，照它走停跑那一下会抖两下
        private var lastWeight = 0.0

        // 相位没走完：这时的姿势该取样张的进出片段，不是「循环姿势 × 权重」
        val inFlight: Boolean
            get() = phase < 1.0

        val incoming: Boolean
            get() = entering

        val progress: Float
            get() = phase.toFloat()

        // 片段自己的姿势占多少：进片段的尾巴、出片段的开头各留 SPRINT_CLIP_BLEND 跟循环段互淡
        val clipWeight: Float
            get() {
                if (phase >= 1.0) return 1f
                val edge = SPRINT_CLIP_BLEND.toDouble()
                val x = ((if (entering) phase - (1.0 - edge) else phase) / edge).coerceIn(0.0, 1.0)
                val fade = (x * x * (3.0 - 2.0 * x)).toFloat()
                return if (entering) 1f - fade else fade
            }

        // 掉头互淡的另一侧（渲染路径上一帧真画出来的姿势）由渲染路径自己冻，这里只管时钟
        private var flipPhase = 1.0
        private var stamp = 0

        val hasFlip: Boolean
            get() = flipPhase < 1.0

        // 掉一次头加一：渲染路径拿它认「这一帧该重新冻上一帧的姿势了」
        val flipStamp: Int
            get() = stamp

        // 掉头后新姿势占多少：0 = 还完全是掉头前那一帧
        val flipFade: Float
            get() {
                val x = flipPhase.coerceIn(0.0, 1.0)
                return (x * x * (3.0 - 2.0 * x)).toFloat()
            }

        fun weight(
            wantEnter: Boolean,
            handgun: Boolean,
            deltaTicks: Float,
            weight: Double,
            switchSpeed: Double
        ): Double {
            val inCurve = if (rot) GunSprintAnimation.IN_ROTATION else GunSprintAnimation.IN_POSITION
            val outCurve = if (rot) GunSprintAnimation.outRotation(handgun) else GunSprintAnimation.outPosition(handgun)

            val duration = sprintEaseDuration(wantEnter, weight, switchSpeed)
            val ticks = sprintDelta(deltaTicks).toDouble()
            val flipped = wantEnter != entering

            // 只有过渡走到一半时换源才需要互淡：相位 1 上姿势是「循环段 × 权重」，权重本来就从头淡起
            val inFlightBefore = phase < 1.0

            // 掉头时换到另一条曲线上相位相同的点，权重才不会跳
            if (flipped) {
                val from = (if (entering) inCurve else outCurve).at(phase.toFloat())
                if (inFlightBefore) {
                    stamp++
                    flipPhase = 0.0
                }
                phase = (if (wantEnter) inCurve else outCurve).phaseFor(from).toDouble()
                entering = wantEnter
            } else if (flipPhase < 1.0) {
                flipPhase = (flipPhase + ticks / SPRINT_FLIP_TICKS).coerceAtMost(1.0)
            }

            phase = if (duration <= 0.0) 1.0 else (phase + ticks / duration).coerceAtMost(1.0)

            val curve = if (wantEnter) inCurve else outCurve
            lastWeight =
                if (flipped) curve.at(phase.toFloat()).toDouble()
                else curve.atMonotone(phase.toFloat(), lastWeight.toFloat()).toDouble()
            return lastWeight
        }
    }

    @JvmField
    var movePosHorizon: Double = 0.0

    @JvmField
    var velocityY: Double = 0.0

    @JvmField
    var turnRot = doubleArrayOf(0.0, 0.0, 0.0)

    @JvmField
    var cameraRot = doubleArrayOf(0.0, 0.0, 0.0)

    @JvmField
    var fireRecoilTime: Double = 0.0

    @JvmField
    var firePosTimer: Double = 0.0

    @JvmField
    var fireRotTimer: Double = 0.0

    private const val SUB_WEAPON_FLASH_START = 0.001

    private const val SUB_WEAPON_RECOIL_START = 0.001

    @JvmField
    var subWeaponFireRotTimer: Double = 0.0

    @JvmField
    var subWeaponRecoilTimer: Double = 0.0

    @JvmField
    var boltMove: Double = 0.0

    @JvmField
    var firePosZ: Double = 0.0

    @JvmField
    var customAnimSpeed: Double = 1.0

    @JvmField
    var recoilHorizon: Double = 0.0

    @JvmField
    var recoilY: Double = 0.0

    @JvmField
    var recoilForce: Double = 0.0

    /**
     * 上一发**充能射击**覆写后的后坐
     */
    private var chargedRecoilX: Double? = null
    private var chargedRecoilY: Double? = null

    private fun chargedRecoilActive() = fireRecoilTime > 0.0

    /** 本发实际生效的 `RECOIL_X`：主武器充能射击取开火时记下的值，否则取枪械数据。 */
    private fun effectiveRecoilX(data: GunData): Double {
        val charged = chargedRecoilX
        return if (charged != null && chargedRecoilActive()) charged else data.get(GunProp.RECOIL_X)
    }

    /** 本发实际生效的 `RECOIL_Y`：主武器充能射击取开火时记下的值，否则取枪械数据。 */
    private fun effectiveRecoilY(data: GunData): Double {
        val charged = chargedRecoilY
        return if (charged != null && chargedRecoilActive()) charged else data.get(GunProp.RECOIL_Y)
    }

    @JvmField
    var currentFov: Double = 0.0

    @JvmField
    var gunSpread: Double = 0.0

    @JvmField
    var fireSpread: Double = 0.0

    @JvmField
    var fireCooldown: Double = 0.0

    @JvmField
    var lookDistance: Double = 0.0

    @JvmField
    var cameraLocation: Double = 0.6

    // 切换载具武器的冷却时间
    @JvmField
    var switchVehicleWeaponCooldown: Int = 0

    @JvmField
    var drawTime: Double = 1.0

    @JvmField
    var customZoom: Double = 0.0

    @JvmField
    var artilleryIndicatorZoom: Double = 1.0

    @JvmField
    var artilleryIndicatorCustomZoom: Double = 0.0

    @JvmField
    var clientTimer: MillisTimer = MillisTimer()

    @JvmField
    var clientTimerVehicle: MillisTimer = MillisTimer()

    // 正在按住开火键
    @JvmField
    var holdingFireKey: Boolean = false

    @JvmField
    var chargeActive: Boolean = false

    /**
     * 这一次扣扳机是否还欠一发：按下扳机置位，真的打出一发后清零。
     *
     * 蓄力枪必须"一次扣扳机 = 一次蓄力 = 一发"，不能靠 `holdingFireKeyTicks` 的残留值
     * 直接判定（残留的满蓄力会让后续快速点击一按就出膛，跳过击锤行程）。
     */
    @JvmField
    var chargeArmed: Boolean = false

    @JvmField
    var chargeProgress: Double = 0.0

    @JvmField
    var chargePower: Double = 1.0

    @JvmField
    var zoom: Boolean = false

    @JvmField
    var breath: Boolean = false

    @JvmField
    var stamina: Float = 0f

    @JvmField
    var switchTime: Double = 0.0

    @JvmField
    var moveFadeTime: Double = 0.0

    @JvmField
    var exhaustion: Boolean = false

    @JvmField
    var holdFireVehicle: Boolean = false

    @JvmField
    var zoomVehicle: Boolean = false

    @JvmField
    var burstFireAmount: Int = 0

    /** Only the first shot of a trigger request is cancellable by releasing during sprint recovery.
     * An RPM-buffered semi click survives release until its deadline; started bursts finish normally.
     */
    internal class PendingFireInput {
        companion object {
            // 半自动预输入：射击间隔的 25%，最长 100ms；将上限改为 0 即取消预输入。
            private const val SEMI_BUFFER_CYCLE_FRACTION = 0.25
            private const val SEMI_BUFFER_MAX_MS = 100L
        }

        private var waitingForFirstShot = false
        private var blockedBySprint = false
        private var expiresAtMs: Long? = null

        fun queue(sprintBlocked: Boolean) {
            waitingForFirstShot = true
            blockedBySprint = sprintBlocked
            expiresAtMs = null
        }

        fun queueBuffered(
            sprintBlocked: Boolean, rpm: Int, cycleProgressMs: Long, nowMs: Long
        ): Boolean {
            val cycleMs = (60000.0 / rpm.coerceAtLeast(1)).roundToLong()
            val windowMs = (cycleMs * SEMI_BUFFER_CYCLE_FRACTION).roundToLong().coerceIn(0L, SEMI_BUFFER_MAX_MS)
            if (windowMs == 0L || cycleMs - cycleProgressMs > windowMs) return false
            queue(sprintBlocked)
            expiresAtMs = nowMs + windowMs
            return true
        }

        fun discardExpired(nowMs: Long): Boolean {
            val deadline = expiresAtMs ?: return false
            if (!waitingForFirstShot || nowMs < deadline) return false
            reset()
            return true
        }

        fun discardReleased(held: Boolean, sprintBlocked: Boolean): Boolean {
            if (!waitingForFirstShot) return false
            blockedBySprint = blockedBySprint || sprintBlocked
            if (held || !blockedBySprint) return false
            reset()
            return true
        }

        fun reset() {
            waitingForFirstShot = false
            blockedBySprint = false
            expiresAtMs = null
        }
    }

    private val pendingFireInput = PendingFireInput()

    private fun sprintBlocksFire(player: Player): Boolean = player.isSprinting || fireCooldown > 0.0 ||
            sprintRotWeight >= GunSprintAnimation.FIRE_READY_WEIGHT

    fun queueFireInput(player: Player, amount: Int) {
        burstFireAmount = amount
        // Read before the input handler stops sprinting; readiness may change before mouse release.
        pendingFireInput.queue(sprintBlocksFire(player))
    }

    fun queueBufferedSemiFireInput(player: Player, data: GunData): Boolean {
        if (!pendingFireInput.queueBuffered(
                sprintBlocksFire(player), effectiveRpm(data), clientTimer.progress, System.nanoTime() / 1_000_000L
            )
        ) return false
        burstFireAmount = 1
        return true
    }

    fun expireBufferedFireInput() {
        if (burstFireAmount == 0) {
            pendingFireInput.reset()
            return
        }
        if (pendingFireInput.discardExpired(System.nanoTime() / 1_000_000L)) {
            burstFireAmount = 0
            // SEMI also accepts holdingFireKey: clear both paths so an expired click cannot fire
            // merely because the mouse is still down. A new press is required after expiration.
            holdingFireKey = false
        }
    }

    fun releaseQueuedFireInput(player: Player) {
        if (pendingFireInput.discardReleased(false, sprintBlocksFire(player))) burstFireAmount = 0
    }

    @JvmField
    var customRpm: Int = 0

    // YSM联动保留字段，不要删除
    @JvmField
    @Deprecated("Use GunActionLock / ClientEventHandler.isGunMeleeActive instead")
    var gunMelee: Int = 0

    // YSM联动保留字段，不要删除
    @JvmField
    @Deprecated("YSM 2.6.5 compat")
    var lungeSprint: Int = 0

    // YSM联动保留字段，不要删除
    @JvmField
    @Deprecated("YSM 2.6.5 compat")
    var lungeDraw: Int = 0

    // YSM联动保留字段，不要删除
    @JvmField
    @Deprecated("YSM 2.6.5 compat")
    var lungeAttack: Int = 0

    /** YSM 兼容：上一 tick 是否处于冲锋刺击段，用于检测结束并补 draw 恢复窗口 */
    private var ysmLungeAttacking = false
    private var meleePlayer: Player? = null
    private var meleeLevel: Level? = null

    // 按住开火键的持续tick
    @JvmField
    var holdingFireKeyTicks: Int = 0

    @JvmField
    var holdingFireKeyTicks0: Float = 0f

    private var lastSentBarrelSpin = false
    private var lastBarrelSpinPlayer: Player? = null
    private var lastBarrelSpinLevel: Level? = null

    @JvmField
    var shouldPlayDischargeSound: Boolean = true

    @JvmField
    var shakeTime: Double = 0.0

    @JvmField
    var shakeRadius: Double = 0.0

    @JvmField
    var shakeAmplitude: Double = 0.0

    @JvmField
    var shakePos = doubleArrayOf(0.0, 0.0, 0.0)

    @JvmField
    var shakeType: Double = 0.0

    @JvmField
    var lerpShake: Double = 0.0

    // 自瞄锁定的实体
    @JvmField
    var lockedEntity: Entity? = null

    @JvmField
    var dismountCountdown: Int = 0

    @JvmField
    var aimVillagerCountdown: Int = 0

    private var playerPerspective: CameraType? = null
    private var vehiclePerspective: CameraType? = null
    private var usingVehiclePerspective = false

    @JvmField
    var linkedMonitorIds: Set<UUID> = emptySet()

    @JvmField
    var cameraPitch: Float = 0f

    @JvmField
    var cameraYaw: Float = 0f

    @JvmField
    var cameraRoll: Float = 0f

    // Tracks the PoseStack that received the vehicle push in bobHurt.
    @JvmField
    var vehiclePoseStack: PoseStack? = null

    @JvmStatic
    fun firstPersonCameraRotation(): Quaternionf? {
        val options = Minecraft.getInstance().options
        if (!options.bobView().get() || !options.cameraType.isFirstPerson) return null
        return FirstPersonRenderHandler.getActiveAnimationInstanceForCamera()?.cameraRotation
    }

    // 禁止冲刺♿时长tick
    @JvmField
    var noSprintTicks: Float = 0f

    @JvmField
    var canDoubleJump: Boolean = false

    @JvmField
    var holdArtilleryIndicator: Int = 0

    @JvmField
    var holdToEjection: Int = 0

    @JvmField
    var isEditing: Boolean = false

    /**
     * 改装状态下当前正在编辑的配件槽位
     */
    @JvmField
    var editingAttachmentType: Int = -1

    /**
     * 改装时视线聚焦的平滑偏移量
     */
    @JvmField
    var editFocusOffset: Vector3f = Vector3f()

    /**
     * 改装未聚焦时浮动预览绕 Y 轴的旋转角（弧度）
     */
    @JvmField
    var editFocusYaw: Float = 0f

    /**
     * 改装未聚焦时浮动预览绕 X 轴的旋转角（弧度）
     */
    @JvmField
    var editFocusPitch: Float = 0f

    /**
     * 改装镜头从配件聚焦回退到浮动预览的剩余缓动时长（秒）
     */
    @JvmField
    var editFocusReturnTime: Float = 0f

    @JvmField
    var shootCoolDown: Int = 0

    // 锁定类武器用
    @JvmField
    var nearestEntity: Entity? = null

    @JvmField
    var seekingEntity: Entity? = null

    @JvmField
    var lockingEntity: Entity? = null

    @JvmField
    var seekingPos: Vec3? = null

    @JvmField
    var lockingPos: Vec3? = null

    @JvmField
    var seekingTime: Int = 0

    @JvmField
    var guideType: Int = 0

    @JvmField
    var lockOn: Boolean = false

    // 锁定类载具用
    @JvmField
    var nearestEntityVehicle: Entity? = null

    @JvmField
    var seekingEntityVehicle: Entity? = null

    @JvmField
    var lockingEntityVehicle: Entity? = null

    @JvmField
    var seekingPosVehicle: Vec3? = null

    @JvmField
    var lockingPosVehicle: Vec3? = null

    @JvmField
    var seekingTimeVehicle: Int = 0

    @JvmField
    var lockOnVehicle: Boolean = false

    @JvmField
    var lastOperatingGunUUID: UUID? = null

    @JvmField
    var keysCache: Short = 0
    private var movementVehicle: VehicleEntity? = null

    /** 自动盘旋双击夺回操控权：上次按下前进键的tick */
    @JvmField
    var loiterLastForwardTapTick: Int = -20

    /** 自动盘旋双击夺回操控权：前进键连击计数 */
    @JvmField
    var loiterForwardTapCount: Int = 0

    /** 卸载乘客按住：按住卸载乘客键的持续tick，每20tick(1秒)卸载一位乘客 */
    @JvmField
    var unloadPassengersHoldTicks: Int = 0

    /** 卸载乘客双击：上次按下卸载乘客键的tick */
    @JvmField
    var unloadPassengersLastTapTick: Int = -20

    /** 卸载乘客双击：卸载乘客键连击计数 */
    @JvmField
    var unloadPassengersTapCount: Int = 0

    /** 卸载乘客双击：上一帧卸载乘客键是否按下，用于检测上升沿 */
    @JvmField
    var wasUnloadPassengersDown: Boolean = false

    /** 断开牵引双击：上次按下断开牵引键的tick */
    @JvmField
    var disconnectTowingLastTapTick: Int = -20

    /** 断开牵引双击：断开牵引键连击计数 */
    @JvmField
    var disconnectTowingTapCount: Int = 0

    /** 断开牵引双击：上一帧断开牵引键是否按下，用于检测上升沿 */
    @JvmField
    var wasDisconnectTowingDown: Boolean = false

    /** 刺刀冲锋：上一 tick 冲锋键是否按下，用于检测上升沿 */
    @JvmField
    var wasChargeKeyDown: Boolean = false

    @JvmField
    var tdmSavedData: TDMSavedData = TDMSavedData()

    @JvmField
    var activeThermalImaging: Boolean = false

    @JvmField
    var scopeThermalEnabled: Boolean = true

    // 原VectorUtil的属性
    @JvmField
    var fov: Double = 70.0

    @JvmField
    var handFov: Double = 70.0

    @JvmField
    var modelViewMatrix: Matrix4f? = null

    @JvmField
    var projectionMatrix: Matrix4f? = null

    private var lastX: Float = 0f
    private var lastY: Float = 0f

    @JvmField
    var bombHitPosO: Vec3 = Vec3.ZERO

    @JvmField
    var bombHitPos: Vec3 = Vec3.ZERO

    private var bombHitVehicle: VehicleEntity? = null
    private var bombHitWeapon: GunData? = null

    @JvmField
    var missileLockingPos: BlockPos? = null

    @JvmField
    var movingZoom: Double = 1.25

    @SubscribeEvent
    fun handleWeaponTurn(event: ViewportEvent.ComputeFov) {
        val player = localPlayer ?: return
        if (DeployedWeaponHandler.isDeployed(player)) return
        val xRotOffset = Mth.lerp(event.partialTick.toFloat(), player.xBobO, player.xBob)
        val yRotOffset = Mth.lerp(event.partialTick.toFloat(), player.yBobO, player.yBob)
        val xRot = player.getViewXRot(event.partialTick.toFloat()) - xRotOffset
        val yRot = player.getViewYRot(event.partialTick.toFloat()) - yRotOffset
        turnRot[0] = (0.05 * xRot).coerceIn(-20.0, 20.0) * (1 - 0.05 * zoomTime)
        turnRot[1] = (0.025 * yRot).coerceIn(-20.0, 20.0) * (1 - 0.05 * zoomTime)
        turnRot[2] = (0.05 * yRot).coerceIn(-20.0, 20.0) * (1 - 0.5 * zoomTime)
    }

    @JvmStatic
    fun isFreeCam(player: Player): Boolean {
        if (isNacelleControl(player)) return false
        val vehicle = player.vehicle as? VehicleEntity ?: return false
        if (!vehicle.allowFreeCam()) return false
        val standard = ManualAircraftControls.active(player)
        val key = if (standard) ModKeyMappings.FLIGHT_FREELOOK else ModKeyMappings.FREE_CAMERA
        val pressed = key.isDown ||
                (ControlConfig.CONTROLLABLE_COMPAT.get() && ControllableCompatHolder.isControllerInUse() &&
                        if (standard) ControllableCompatHolder.flightFreelookDown() else ControllableCompatHolder.vehicleFreeCameraDown())
        if (!pressed) return false
        val seatIndex = vehicle.getSeatIndex(player)
        if (seatIndex < 0) return true
        // 第一人称（含载具瞄准）与第三人称的自由视角能力分别由座位 CameraPos 的开关控制
        return if (mc.options.cameraType == CameraType.FIRST_PERSON || zoomVehicle) {
            VehicleCameraUtils.hasFirstPersonFreeCamera(vehicle, seatIndex)
        } else {
            VehicleCameraUtils.hasThirdPersonFreeCamera(vehicle, seatIndex)
        }
    }

    /**
     * 是否允许按自由视角键调整相机距离：
     * - 配置了自由视角的载具（AllowFreeCam）遵循座位 CameraPos 的视角开关；
     * - 未配置自由视角的载具保留旧的“按 C + 滚轮调整第三人称距离”行为。
     */
    @JvmStatic
    fun canAdjustCameraDistance(player: Player): Boolean {
        if (isNacelleControl(player)) return false
        val vehicle = player.vehicle as? VehicleEntity ?: return false
        val standard = ManualAircraftControls.active(player)
        val key = if (standard) ModKeyMappings.FLIGHT_FREELOOK else ModKeyMappings.FREE_CAMERA
        val pressed = key.isDown ||
                (ControlConfig.CONTROLLABLE_COMPAT.get() && ControllableCompatHolder.isControllerInUse() &&
                        if (standard) ControllableCompatHolder.flightFreelookDown() else ControllableCompatHolder.vehicleFreeCameraDown())
        if (!pressed) return false
        return if (!vehicle.allowFreeCam()) true else isFreeCam(player)
    }

    /** 吊舱相机兼容别名（与上游 isNacelleControl 一致）。 */
    @JvmStatic
    fun isNacelleCam(player: Player): Boolean = isNacelleControl(player)

    /** 当前武器启用吊舱相机且正在右键瞄准：鼠标被炮塔劫持，飞机操控禁用。 */
    @JvmStatic
    fun isNacelleControl(player: Player): Boolean = nacelleWeapon(player) != null

    private fun nacelleWeapon(player: Player): GunData? {
        if (!zoomVehicle) return null
        val vehicle = player.vehicle as? VehicleEntity ?: return null
        if (!vehicle.isAerialVehicle) return null
        val data = vehicle.getGunData(player) ?: return null
        if (!data.get(GunProp.USE_NACELLE_CAMERA)) return null
        return data.takeIf { vehicle.controlledTurretIds(vehicle.getSeatIndex(player)).isNotEmpty() }
    }

    private var nacelleZoom: Double? = null

    private fun GunData.nacelleMagnification(scroll: Double = 0.0): Double {
        val min = get(GunProp.MIN_ZOOM)
        val max = get(GunProp.MAX_ZOOM)
        // Unspecified MinZoom and MaxZoom both inherit DefaultZoom.
        val customRange = min > 0.0 && max > min && max.isFinite()
        val lower = if (customRange) min else 1.0
        val upper = if (customRange) max else 3.0
        val current = nacelleZoom ?: get(GunProp.DEFAULT_ZOOM).coerceIn(lower, upper)
        return (current + scroll * 0.25).coerceIn(lower, upper)
    }

    fun scrollNacelle(player: Player, scroll: Double): Boolean {
        val data = nacelleWeapon(player) ?: return false
        if (scroll.isFinite()) nacelleZoom = data.nacelleMagnification(scroll)
        return true
    }

    fun resetNacelleZoom() {
        nacelleZoom = null
    }

    private fun isMoving(): Boolean {
        val player = localPlayer ?: return false
        return mc.options.keyLeft.isDown
                || mc.options.keyRight.isDown
                || mc.options.keyUp.isDown
                || mc.options.keyDown.isDown
                || player.isSprinting
    }

    @SubscribeEvent
    fun renderRadiationShader(event: RenderGuiEvent.Post) {
        RadiationShaderHandler.render(event)
    }

    @SubscribeEvent
    fun renderVehicleCameraShader(event: RenderGuiEvent.Pre) {
        VehicleCameraShaderHandler.renderGui(event.partialTick.getGameTimeDeltaPartialTick(true))
    }

    @SubscribeEvent
    fun renderRadiationShaderOnHiddenGui(event: RenderLevelStageEvent) {
        RadiationShaderHandler.renderLevel(event)
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun renderWorldPostEffects(event: RenderLevelStageEvent) {
        if (event.stage === RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            ReforgingBallRenderer.endFrame(Minecraft.getInstance().level)
        }
        VehicleCameraShaderHandler.renderHiddenGui(event)
    }

    @SubscribeEvent
    fun preloadVehicleHud(event: ClientPlayerNetworkEvent.LoggingIn) {
        VehicleHudOverlay.preload()
    }

    @SubscribeEvent
    fun warmVehicleHud(event: ScreenEvent.Render.Pre) {
        if (event.screen is ReceivingLevelScreen) VehicleHudOverlay.warmUp(event.guiGraphics)
    }

    @SubscribeEvent
    fun clearClientEffects(event: ClientPlayerNetworkEvent.LoggingOut) {
        VehicleHudOverlay.close()
        if (usingVehiclePerspective) updateCameraPerspective(false)
        linkedMonitorIds = emptySet()
        movementVehicle = null
        FlashbangOverlay.clear()
        MuzzleFlashRenderer.clear()
        VehicleMuzzleFlash.clear()
        resetLocalShotState()
        resetMeleeOnDeath()
        meleePlayer = null
        meleeLevel = null
        // 退出世界后热融合开关回到默认开启，避免把上一个存档里关掉的状态带过来
        scopeThermalEnabled = true
        ReforgingBallRenderer.endFrame(null)
        NuclearExplosionRenderer.clear()
        ScopeLensPostProcessor.close()
        GunMuzzleLightRenderer.close()
        FlashlightHandler.clear()
        com.atsuishio.superbwarfare.client.lighting.VehicleLightHandler.clear()
        WorldLightHandler.clear()
        com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer.close()
    }

    @SubscribeEvent
    fun resetClientStateOnRespawn(event: ClientPlayerNetworkEvent.Clone) {
        FlashbangOverlay.clear()
        // 立即复活可能完全跳过客户端的死亡 tick，不能只靠 isDeadOrDying 清理。
        MuzzleFlashRenderer.clear(event.oldPlayer)
        resetLocalShotState()
        FirstPersonRenderHandler.reset()
        resetMeleeOnDeath()
        meleePlayer = event.newPlayer
        meleeLevel = event.newPlayer.level()
    }

    internal fun syncVehiclePerspective() {
        val player = localPlayer ?: return
        updateCameraPerspective(player.vehicle is VehicleEntity)
    }

    private fun updateCameraPerspective(inVehicle: Boolean) {
        if (!ControlConfig.SEPARATE_VEHICLE_PERSPECTIVE.get()) {
            playerPerspective = null
            vehiclePerspective = null
            usingVehiclePerspective = false
            return
        }
        if (inVehicle == usingVehiclePerspective) return

        val current = options.cameraType
        val restored = if (inVehicle) {
            playerPerspective = current
            vehiclePerspective
        } else {
            vehiclePerspective = current
            playerPerspective
        }
        usingVehiclePerspective = inVehicle
        if (restored == null || restored == current) return

        options.cameraType = restored
        if (current.isFirstPerson != restored.isFirstPerson) {
            mc.gameRenderer.checkEntityPostEffect(if (restored.isFirstPerson) mc.cameraEntity else null)
        }
        mc.levelRenderer.needsUpdate()
    }

    @SubscribeEvent
    fun handleClientTick(event: ClientTickEvent.Post) {
        FlashbangOverlay.tick()
        NuclearExplosionRenderer.tick()
        val player = localPlayer ?: run {
            activeHandwheel = null
            ManualAircraftControls.releaseControls()
            syncMeleePlayer(null)
            calculateBombHitPos(null)
            RadiationShaderHandler.setDosage(0f)
            return
        }
        updateCameraPerspective(player.vehicle is VehicleEntity)
        activeHandwheel?.let { id ->
            val launcher = player.level().getEntity(id) as? Type63Entity
            val held = mc.screen == null && mc.options.keyUse.isDown && player.mainHandItem.isEmpty &&
                    launcher != null && launcher.lookingAtHandwheel(player)
            sendPacketToServer(HandwheelInputMessage(id, held))
            if (!held) activeHandwheel = null
        }
        syncMeleePlayer(player)

        RadiationShaderHandler.setDosage(
            if (mc.options.cameraType == CameraType.FIRST_PERSON) RadiationCapability.getDosage(player) else 0f
        )

        if (mc.fps <= 20) {
            handleGunShoot()
            handleVehicleGunShoot()
        }

        val stack = player.mainHandItem
        if (notInGame && !ClickEventHandler.switchZoom) {
            zoom = false
        }

        if (player.onGround() && canDoubleJump) {
            canDoubleJump = false
        }

        recoilForce *= 0.55

        ClientSyncedEntityHandler.clean()
        isProne(player)
        DeployedWeaponHandler.clientTick(player)
        handleVariableDecrease(stack)
        aimAtVillager(player)
        CrossHairOverlay.handleRenderDamageIndicator()
        staminaSystem()
        handlePlayerSprint()
        if (!player.isAlive || player.isRemoved || player.isSpectator) {
            MuzzleFlashRenderer.clear(player)
            resetLocalShotState()
            resetMeleeOnDeath()
        } else {
            handleGunMelee(player, stack)
        }
        weaponZooming(stack)
        lockWeaponSeeking(player, stack)
        vehicleWeaponSeeking(player)
        handleThermalImaging(player)
        handleHandsomeGoggles(player)
        handleShootDelay(player, stack)
        // 手柄扳机不产生原生鼠标／键盘事件，开火与瞄准要每 tick 轮询（未安装 Controllable 时无操作）
        ClickEventHandler.handleControllerTriggers(player, stack)
        ClientMouseHandler.sampleMouse()
        handleControlVehicle(player, stack)
        handleArtilleryIndicator(player, stack)
        calculateBombHitPos(player)
    }

    @JvmStatic
    fun hasThermalImagingGoggles(): Boolean {
        return CuriosApi.getCuriosInventory(localPlayer).map {
            it.findFirstCurio(ModItems.THERMAL_IMAGING_GOGGLES.get()).isPresent
        }.orElseGet { false }
    }

    fun handleThermalImaging(player: Player) {
        var hasThermalImagingGoggles = hasThermalImagingGoggles()
        val vehicle = player.vehicle

        if (vehicle is VehicleEntity) {
            val index = vehicle.getSeatIndex(player)
            if (index != -1) {
                val seat = vehicle.computed().seats().getOrNull(index)
                if (seat != null && seat.hasThermalImaging) {
                    hasThermalImagingGoggles = true
                }
            }
        }

        if (!activeThermalImaging || !hasThermalImagingGoggles) {
            activeThermalImaging = false
        }
    }

    private val HANDSOME_GOGGLES_EFFECT = Mod.loc("shaders/post/handsome_goggles.json")

    @JvmStatic
    var handsomeGogglesActive: Boolean = false

    @JvmStatic
    fun isWearingHandsomeGoggles(player: Player): Boolean {
        return player.getItemBySlot(EquipmentSlot.HEAD).`is`(ModItems.HANDSOME_GOGGLES.get())
    }

    @JvmStatic
    fun handleHandsomeGoggles(player: Player) {
        val wearing = isWearingHandsomeGoggles(player)
        val isFirstPerson = mc.options.cameraType == CameraType.FIRST_PERSON
        val shouldBeActive = wearing && isFirstPerson && !DisplayConfig.ANTI_FLASH_MODE.get()

        if (shouldBeActive && !handsomeGogglesActive) {
            turnOnHandsomeGoggles()
        } else if (!shouldBeActive && handsomeGogglesActive) {
            turnOffHandsomeGoggles()
        }
    }

    @JvmStatic
    fun turnOnHandsomeGoggles() {
        if (DisplayConfig.ANTI_FLASH_MODE.get()) return
        handsomeGogglesActive = true
        mc.gameRenderer.loadEffect(HANDSOME_GOGGLES_EFFECT)
    }

    @JvmStatic
    fun turnOffHandsomeGoggles() {
        handsomeGogglesActive = false
        if (mc.gameRenderer.currentEffect()?.name == HANDSOME_GOGGLES_EFFECT.toString()) {
            mc.gameRenderer.shutdownEffect()
        }
    }

    fun isBarrelSpinTriggered(stack: ItemStack): Boolean {
        return holdingFireKey || (zoom && stack.`is`(ModItems.MINIGUN.get()))
    }

    fun hasBarrelSpin(stack: ItemStack): Boolean =
        GunItem.isHeldWeapon(stack) && GunResource.compute(stack).animation?.hold != null

    fun handleShootDelay(player: Player, stack: ItemStack) {
        val item = stack.item as? GunItem
        // 手持副武器时按普通物品处理
        if (item != null && GunItem.isHeldWeapon(stack)) {
            val data = GunData.from(stack)

            var uuid: UUID? = null
            try {
                uuid = data.gunDataTag.getUUID("UUID")
            } catch (_: Exception) {
            }

            if (notInGame) {
                burstFireAmount = 0
            }

            if (uuid == null || uuid != lastOperatingGunUUID) {
                resetGunStatus()
                resetUseActionStatus()
            }
            lastOperatingGunUUID = uuid

            val spinTriggered = isBarrelSpinTriggered(stack)
            syncBarrelSpin(player, spinTriggered && hasBarrelSpin(stack))

            if (spinTriggered && stack.`is`(ModItems.MINIGUN.get())) {
                val rpm = data.get(GunProp.RPM) / 3600F
                player.playSound(ModSounds.MINIGUN_ROTATE.get(), 1f, 0.7f + rpm)
            }

            if (spinTriggered && (hasBarrelSpin(stack) || item.canShoot(data, player))) {
                val maxHoldTicks = data.selectedFireModeInfo().chargeConfig()?.effectiveDuration
                    ?: data.get(GunProp.SHOOT_DELAY)
                holdingFireKeyTicks = (holdingFireKeyTicks + 1).coerceAtMost(maxHoldTicks + 1)
            }

            if (spinTriggered && item.canShoot(data, player)) {
                MuzzleFlashHelper.spawnToolFlash(player, stack)
            }
        } else {
            lastOperatingGunUUID = null
            syncBarrelSpin(player, false)
        }
    }

    private fun syncBarrelSpin(player: Player, spinning: Boolean) {
        val level = player.level()
        if (player !== lastBarrelSpinPlayer || level !== lastBarrelSpinLevel) {
            lastBarrelSpinPlayer = player
            lastBarrelSpinLevel = level
            lastSentBarrelSpin = false
        }
        if (spinning == lastSentBarrelSpin) return

        lastSentBarrelSpin = spinning
        sendPacketToServer(WeaponSpinMessage(spinning))
    }

    fun handleArtilleryIndicator(player: Player, stack: ItemStack) {
        if (stack.`is`(ModItems.ARTILLERY_INDICATOR.get()) && holdingFireKey) {
            holdArtilleryIndicator = (holdArtilleryIndicator + 1).coerceIn(0, 20)
            if (holdArtilleryIndicator >= 19 && shootCoolDown == 0) {
                sendPacketToServer(ArtilleryIndicatorFireMessage)
                shootCoolDown = 10
            }
        } else {
            holdArtilleryIndicator = 0
        }

        if (shootCoolDown > 0) {
            shootCoolDown--
        }
    }

    fun calculateBombHitPos(player: Player?) {
        val vehicle = player?.vehicle as? VehicleEntity
        val weapon = vehicle?.getGunData(player)?.takeIf { it.get(GunProp.CROSSHAIR) == "@AirBomb" }
        val nextPos = if (vehicle != null && weapon != null) vehicle.bombHitPos(player) else Vec3.ZERO

        bombHitPosO = if (vehicle === bombHitVehicle && weapon === bombHitWeapon) bombHitPos else nextPos
        bombHitPos = nextPos
        bombHitVehicle = if (weapon != null) vehicle else null
        bombHitWeapon = weapon
    }

    fun interpolatedBombHitPos(partialTick: Float): Vec3 =
        bombHitPosO.lerp(bombHitPos, partialTick.toDouble())

    fun cachedBombHitPos(vehicle: VehicleEntity, player: Player, partialTick: Float): Vec3? {
        if (player !== localPlayer || player.vehicle !== vehicle || vehicle !== bombHitVehicle) return null
        val weapon = bombHitWeapon ?: return null
        if (vehicle.getGunData(player) !== weapon) return null
        return interpolatedBombHitPos(partialTick)
    }

    /**
     * 手柄（Controllable，可选依赖）折算出的载具输入位。
     *
     * 摇杆与载具专属按钮不会写 `KeyMapping`，所以手柄必须在这里单独折算；键盘路径不受任何影响。
     * 空中载具采用主机飞行游戏习惯（布局 A）：左摇杆上下控油门/总距，右摇杆左右控滚转（左摇杆左右留给偏航舵）；
     * 地面载具保持左摇杆上下前进后退、左右转向。
     */
    private fun controllerVehicleBits(player: Player, vehicle: Entity?, keyboardRoll: Boolean): Int {
        if (!ControlConfig.CONTROLLABLE_COMPAT.get()) return 0
        if (!ControllableCompatHolder.isControllerInUse()) return 0

        val isAirVehicle = vehicle is VehicleEntity &&
                (vehicle.vehicleType == VehicleType.AIRPLANE ||
                        vehicle.vehicleType == VehicleType.HELICOPTER ||
                        vehicle.computed().engineType == EngineType.FPV_DRONE)
        val isTomFirstPerson = vehicle is VehicleEntity &&
                vehicle.computed().engineType == EngineType.TOM6 &&
                mc.options.cameraType == CameraType.FIRST_PERSON
        val airLayoutA = isAirVehicle && !isTomFirstPerson
        val cameraOnlyRightStick = isFreeCam(player) || isNacelleCam(player)

        val managedRoll = airLayoutA && VehiclePhysics.managesAirRender(vehicle)
        val rightStickX = ControllableCompatHolder.rightStickX()
        val bits = ControllableCompatHolder.computeVehicleInputBits(
            ControllableCompatHolder.leftStickX(),
            ControllableCompatHolder.leftStickY(),
            if (managedRoll) 0f else rightStickX,
            airLayoutA,
            isTomFirstPerson,
            cameraOnlyRightStick,
            ControllableCompatHolder.vehicleSpaceDown(),
            ControllableCompatHolder.vehicleBrakeDown(),
            ControllableCompatHolder.vehicleDecoyDown(),
            ControllableCompatHolder.vehicleBoostDown(),
        )
        if (!managedRoll || keyboardRoll || cameraOnlyRightStick) return bits
        val axis = ControllableCompatHolder.shapeFlightAxis(rightStickX, ControllableCompatHolder.FLIGHT_AXIS_DEADZONE)
        return bits or VehicleMovementMessage.analogRollBits(axis)
    }

    fun handleControlVehicle(player: Player, stack: ItemStack) {
        val tag = NBTTool.getTag(stack)

        var keys: Short = 0
        val vehicle = player.vehicle
        val drivenVehicle = (vehicle as? VehicleEntity)?.takeIf { it.firstPassenger === player }

        val flight = if (drivenVehicle != null && ManualAircraftControls.active(player)) {
            ManualAircraftControls.sample(drivenVehicle, player)
        } else {
            ManualAircraftControls.releaseControls()
            null
        }
        // 正在游戏内控制载具
        if (flight != null) {
            keys = flight.keys
        } else if (!notInGame && drivenVehicle != null) {
            if (ModKeyMappings.MOVE_LEFT.isDown) {
                keys = keys or 0b000000001
            }
            if (ModKeyMappings.MOVE_RIGHT.isDown) {
                keys = keys or 0b000000010
            }
            if (ModKeyMappings.MOVE_FORWARD.isDown) {
                keys = keys or 0b000000100
            }
            if (ModKeyMappings.MOVE_BACKWARD.isDown) {
                keys = keys or 0b000001000
            }
            if (ModKeyMappings.MOVE_SPACE.isDown) {
                keys = keys or 0b000010000
            }
            if (ModKeyMappings.MOVE_SHIFT.isDown) {
                keys = keys or 0b000100000
            }
            if (ModKeyMappings.RELEASE_DECOY.isDown) {
                keys = keys or 0b001000000
            }
            if (holdFireVehicle) {
                keys = keys or 0b010000000
            }
            if (ModKeyMappings.MOVE_CTRL.isDown) {
                keys = keys or 0b100000000
            }
            // 手柄摇杆与载具功能按键叠加到同一套输入位；未安装 Controllable 时恒为 0
            val keyboardRoll = (keys.toInt() and 3) != 0
            keys = (keys.toInt() or controllerVehicleBits(player, drivenVehicle, keyboardRoll)).toShort()
        }

        if (keys != keysCache || drivenVehicle != null || drivenVehicle !== movementVehicle) {
            // 盘旋模式下阻止操控包发往服务端，但检测双击前进键夺回操控权
            val blockLoiter = drivenVehicle?.loiterControlsFlight == true
            if (!blockLoiter) {
                if (drivenVehicle != null) {
                    val sampledNanos = System.nanoTime()
                    val sequence = VehiclePhysics.localInput(drivenVehicle, keys, sampledNanos, flight?.axes)
                    sendPacketToServer(
                        VehicleMovementMessage(
                            keys,
                            drivenVehicle.id,
                            sequence,
                            sampledNanos,
                            flight?.axes,
                            invertTrackedSteering = ControlConfig.INVERT_TRACKED_STEERING.get(),
                        )
                    )
                } else {
                    sendPacketToServer(VehicleMovementMessage(keys, 0))
                }
            } else {
                // 检测双击前进键(W)在0.5s(10tick)内夺回操控权
                val forwardBit = 0b000000100
                val forwardJustPressed = (keys.toInt() and forwardBit) != 0 && (keysCache.toInt() and forwardBit) == 0
                if (forwardJustPressed) {
                    val currentTick = player.tickCount
                    if (currentTick - loiterLastForwardTapTick <= 10) {
                        sendPacketToServer(LoiterOverrideMessage)
                        loiterForwardTapCount = 0
                        loiterLastForwardTapTick = -20
                    } else {
                        loiterForwardTapCount = 1
                        loiterLastForwardTapTick = currentTick
                        player.displayClientMessage(
                            Component.translatable(
                                "tips.superbwarfare.loiter_override_hint",
                                ModKeyMappings.MOVE_FORWARD.key.displayName.string
                            ), true
                        )
                    }
                }
            }
            keysCache = keys
            movementVehicle = drivenVehicle
        }

        val dismountHeld = ModKeyMappings.DISMOUNT.isDown() ||
                (ControlConfig.CONTROLLABLE_COMPAT.get() && ControllableCompatHolder.isControllerInUse() && ControllableCompatHolder.vehicleDismountDown())
        if (vehicle is VehicleEntity && vehicle.allowEjection(vehicle.getSeatIndex(player)) && dismountHeld) {
            holdToEjection = (holdToEjection + 1).coerceIn(0, 10)
            if (holdToEjection >= 10) {
                sendPacketToServer(PlayerStopRidingMessage(true))
                stopVehicleReloadSound(player)
            }
        } else {
            holdToEjection = 0
        }

        // 卸载乘客：按住每隔1秒卸载最后一位，双击卸载全部
        if (vehicle is VehicleEntity && vehicle.firstPassenger == player && vehicle.passengers.size > 1) {
            val unloadDown = ModKeyMappings.UNLOAD_PASSENGERS.isDown
            val unloadJustPressed = unloadDown && !wasUnloadPassengersDown
            wasUnloadPassengersDown = unloadDown

            if (unloadDown) {
                // 按住：每隔1秒(20tick)卸载序号最靠后的一位乘客
                unloadPassengersHoldTicks++
                if (unloadPassengersHoldTicks >= 20) {
                    sendPacketToServer(VehicleUnloadPassengersMessage(false))
                    unloadPassengersHoldTicks = 0
                }
            } else {
                unloadPassengersHoldTicks = 0
            }

            // 双击：在0.5s(10tick)内检测两次按下，卸载全部乘客
            if (unloadJustPressed) {
                val currentTick = player.tickCount
                if (currentTick - unloadPassengersLastTapTick <= 10) {
                    sendPacketToServer(VehicleUnloadPassengersMessage(true))
                    unloadPassengersTapCount = 0
                    unloadPassengersLastTapTick = -20
                    unloadPassengersHoldTicks = 0
                } else {
                    unloadPassengersTapCount = 1
                    unloadPassengersLastTapTick = currentTick
                    player.displayClientMessage(
                        Component.translatable(
                            "tips.superbwarfare.unload_passengers_hint",
                            ModKeyMappings.UNLOAD_PASSENGERS.key.displayName.string,
                            ModKeyMappings.UNLOAD_PASSENGERS.key.displayName.string
                        ), true
                    )
                }
            }
        } else {
            wasUnloadPassengersDown = false
            unloadPassengersHoldTicks = 0
        }

        // 检测双击断开牵引键在0.5s(10tick)内，断开载具的牵引关系
        if (vehicle is VehicleEntity && vehicle.firstPassenger == player) {
            val towingDown = ModKeyMappings.DISCONNECT_TOWING.isDown
            val towingJustPressed = towingDown && !wasDisconnectTowingDown
            wasDisconnectTowingDown = towingDown
            if (towingJustPressed) {
                val currentTick = player.tickCount
                if (currentTick - disconnectTowingLastTapTick <= 10) {
                    sendPacketToServer(VehicleDisconnectTowingMessage)
                    disconnectTowingTapCount = 0
                    disconnectTowingLastTapTick = -20
                } else {
                    disconnectTowingTapCount = 1
                    disconnectTowingLastTapTick = currentTick
                    player.displayClientMessage(
                        Component.translatable(
                            "tips.superbwarfare.disconnect_towing_hint",
                            ModKeyMappings.DISCONNECT_TOWING.key.displayName.string
                        ), true
                    )
                }
            }
        } else {
            wasDisconnectTowingDown = false
        }
    }

    fun lockWeaponSeeking(player: Player, stack: ItemStack) {
        // 手持武器的 seekFailure 也会清空载具目标，跟踪期间只处理吊舱武器
        if (isNacelleTrackingActive(player)) return

        // 当前操控的枪（部署中的副武器也算）—— 锁定参数读的是**正在操作那把**的数据
        if (GunItem.isOperable(stack)) {
            val data = GunData.from(stack)
            val lockTime = data.get(GunProp.SEEK_TIME)
            // 搜寻角度
            val fovAdjust = mc.options.fov().get() / 80f
            val seekAngle = data.get(GunProp.SEEK_ANGLE) * fovAdjust
            val range = data.get(GunProp.SEEK_RANGE)
            val maxGuidedRange = data.get(GunProp.MAX_GUIDED_RANGE)
            val canGuidedByRadar = data.get(GunProp.CAN_GUIDED_BY_RADAR)
            val affectedByStealthTarget = data.get(GunProp.AFFECTED_BY_STEALTH_TARGET)
            val cameraPos = mc.gameRenderer.mainCamera.position

            if (zoomTime > 0.7) {
                nearestEntity = SeekTool.Builder(player)
                    .withinRangeSeekWeapon(range, maxGuidedRange, affectedByStealthTarget, canGuidedByRadar)
                    .withinAngle(seekAngle)
                    .baseFilter()
                    .heightRange(data.get(GunProp.MIN_TARGET_HEIGHT), data.get(GunProp.MAX_TARGET_HEIGHT))
                    .smokeFilter()
                    .noVehicle()
                    .noClip()
                    .buildWithClosestSeekWeapon(canGuidedByRadar)

                val decoy = TraceTool.findLookDecoy(player, cameraPos, player.getViewVector(1f), range)
                if (decoy != null && decoy.type.`is`(ModTags.EntityTypes.DECOY)) {
                    nearestEntity = decoy
                    seekFailure(player)
                }

                if (data.get(GunProp.SEEK_TYPE) == SeekType.HOLD_FIRE) {
                    if (nearestEntity == null || player.isShiftKeyDown) {
                        // 锁定方块
                        val result = player.level().clip(
                            ClipContext(
                                player.eyePosition,
                                player.eyePosition.add(player.getViewVector(1f).scale(512.0)),
                                ClipContext.Block.VISUAL,
                                ClipContext.Fluid.ANY,
                                player
                            )
                        )
                        seekingPos = result.location

                        if (seekingTime > lockTime + 2 && !lockOn) {
                            lockOn = true
                        }

                        //锁定失败
                        if (lockingPos != null &&
                            (player.lookAngle.angleTo(
                                player.eyePosition.vectorTo(lockingPos!!)
                            ) > seekAngle || !noClip(player, lockingPos!!))
                        ) {
                            seekingTime = 0
                            seekFailure(player)
                        }

                        if (holdingFireKey) {
                            if (seekingPos != null && seekingPos!!.distanceToSqr(player.eyePosition) < range * range) {
                                seekingTime++
                                if (seekingTime == 1) {
                                    lockingPos = seekingPos
                                }
                            } else {
                                seekingTime = 0
                                lockingPos = null
                            }
                            guideType = 1
                        } else {
                            if (lockOn) {
                                if (lockingPos != null) {
                                    sendPacketToServer(
                                        ShootMessage(
                                            gunSpread, zoom, null, lockingPos!!.toVector3f(),
                                            direction = ClientRenderHandler.freshMuzzleDirection()
                                        )
                                    )
                                }
                                lockOn = false
                            }
                            seekFailure(player)
                        }
                    } else {
                        // 锁定实体
                        if (seekingTime > lockTime + 2 && !lockOn) {
                            lockingEntity = seekingEntity
                            lockOn = true
                        }

                        //锁定失败
                        if (seekingEntity != null && (
                                    player.lookAngle.angleTo(
                                        player.eyePosition.vectorTo(
                                            VectorTool.lerpGetEntityBoundingBoxCenter(
                                                seekingEntity!!,
                                                1f
                                            )
                                        )
                                    ) > seekAngle || !SeekTool.NOT_IN_SMOKE.test(seekingEntity) || !noClip(
                                        player,
                                        seekingEntity!!
                                    ))
                        ) {
                            seekFailure(player)
                        }

                        if (holdingFireKey) {
                            if (seekingEntity == null) {
                                seekingEntity = nearestEntity
                            }
                            if (nearestEntity != null && lockingPos == null) {
                                seekingTime++
                                if ((!seekingEntity!!.passengers.isEmpty() || seekingEntity is VehicleEntity)
                                    && player.tickCount % 3 == 0 && !lockOn
                                ) {
                                    sendPacketToServer(
                                        SeekingWeaponWarningMessage(
                                            false,
                                            seekingEntity!!.uuid
                                        )
                                    )
                                }
                                guideType = 0
                            }
                        } else {
                            if (lockOn) {
                                if (lockingEntity != null) {
                                    sendPacketToServer(
                                        ShootMessage(
                                            gunSpread,
                                            zoom,
                                            lockingEntity!!.uuid,
                                            lockingEntity!!.eyePosition.toVector3f(),
                                            direction = ClientRenderHandler.freshMuzzleDirection()
                                        )
                                    )
                                }
                                lockOn = false
                            }
                            seekFailure(player)
                        }
                    }
                } else if (data.get(GunProp.SEEK_TYPE) == SeekType.HOLD_ZOOM) {
                    // 瞄准锁定只能锁实体
                    if (seekingTime > lockTime + 2 && !lockOn) {
                        lockingEntity = seekingEntity
                        lockOn = true
                    }

                    // 锁定失败
                    if (seekingEntity != null && (player.lookAngle.angleTo(
                            player.eyePosition
                                .vectorTo(VectorTool.lerpGetEntityBoundingBoxCenter(seekingEntity!!, 1f))
                        ) > seekAngle || !SeekTool.NOT_IN_SMOKE.test(seekingEntity) || !noClip(
                            player,
                            seekingEntity!!
                        ))
                    ) {
                        seekFailure(player)
                    }

                    if (zoomTime > 0.7) {
                        if (seekingEntity == null) {
                            seekingEntity = nearestEntity
                        }
                        if (nearestEntity != null && data.hasEnoughAmmoToShoot(player)) {
                            seekingTime++
                            if ((!seekingEntity!!.passengers.isEmpty()
                                        || seekingEntity is VehicleEntity) && player.tickCount % 3 == 0 && !lockOn
                            ) {
                                sendPacketToServer(SeekingWeaponWarningMessage(false, seekingEntity!!.getUUID()))
                            }
                        }
                    } else {
                        seekFailure(player)
                    }

                    if (lockOn && holdingFireKey && lockingEntity != null) {
                        sendPacketToServer(
                            ShootMessage(
                                gunSpread,
                                zoom,
                                lockingEntity!!.getUUID(),
                                lockingEntity!!.eyePosition.toVector3f(),
                                direction = ClientRenderHandler.freshMuzzleDirection()
                            )
                        )
                        holdingFireKey = false
                    }
                }
            } else {
                seekFailure(player)
            }

            if (nearestEntity != null && nearestEntity!!.type.`is`(ModTags.EntityTypes.DECOY)) {
                seekFailure(player)
            }

            if (lockingEntity != null && !lockingEntity!!.isAlive) {
                seekFailure(player)
            }

            if (seekingTime == 2) {
                playLockingSound(data, player)
            }

            if (seekingTime > lockTime) {
                playLockedSound(data, player)
                if (guideType == 0 && lockingEntity != null && (!lockingEntity!!.passengers.isEmpty()
                            || lockingEntity is VehicleEntity) && player.tickCount % 2 == 0
                ) {
                    sendPacketToServer(
                        SeekingWeaponWarningMessage(
                            true,
                            lockingEntity!!.uuid
                        )
                    )
                }
            }
        }
    }

    private fun isNacelleTrackingActive(player: Player): Boolean =
        zoomVehicle && ControlConfig.NACELLE_TARGET_TRACKING.get() && ModKeyMappings.VEHICLE_SEEK.isDown &&
                !notInGame && isNacelleControl(player)

    fun nacelleTrackingDirection(vehicle: VehicleEntity): Vec3? {
        val player = localPlayer ?: return null
        if (player.vehicle !== vehicle || !isNacelleTrackingActive(player)) return null

        val seek = vehicle.getGunData(player)?.get(GunProp.SEEK_WEAPON_INFO) ?: return null
        val target = when {
            seek.onlyLockBlock -> lockingPosVehicle
            seek.onlyLockEntity -> seekingEntityVehicle?.takeIf { it.isAlive && it.level() === player.level() }
                ?.let { VectorTool.lerpGetEntityBoundingBoxCenter(it, 1f) }
            else -> null
        } ?: return null
        return vehicle.getZoomPos(player, 1f).vectorTo(target).takeIf { it.lengthSqr() > 1.0e-10 }
    }

    fun vehicleWeaponSeeking(player: Player) {
        val vehicle = player.vehicle as? VehicleEntity ?: return
        val data = vehicle.getGunData(player) ?: return
        val seekWeaponInfo = data.get(GunProp.SEEK_WEAPON_INFO) ?: return

        // 锁定所需时间
        val lockTime = seekWeaponInfo.seekTime
        // 搜寻角度
        val seekAngle = seekWeaponInfo.seekAngle
        // 搜索范围
        val seekRange = seekWeaponInfo.seekRange
        // 视角位置
        val cameraPos = mc.gameRenderer.mainCamera.position
        // 搜寻方向
        val seekVec = vehicle.getSeekVec(player, 1f) ?: return
        // 最小目标高度
        val minTargetHeight = seekWeaponInfo.minTargetHeight
        // 最大目标高度
        val maxTargetHeight = seekWeaponInfo.maxTargetHeight
        // 最小目标碰撞箱大小
        val minTargetSize = seekWeaponInfo.minTargetSize
        // 能被友方雷达引导的最大锁定范围
        val maxGuidedRange = seekWeaponInfo.maxGuidedRange
        // 能否友方雷达引导
        val canGuidedByRadar = seekWeaponInfo.canGuidedByRadar
        // 是否能被隐身目标影响
        val affectedByStealthTarget = seekWeaponInfo.affectedByStealthTarget

        nearestEntityVehicle = SeekTool.Builder(player)
            .withinRangeSeekWeapon(seekRange, maxGuidedRange, affectedByStealthTarget, canGuidedByRadar)
            .withinAngle(cameraPos, seekVec, seekAngle)
            .baseFilter()
            .heightRange(minTargetHeight, maxTargetHeight)
            .sizeBiggerThan(minTargetSize)
            .smokeFilter()
            .noVehicle()
            .noClip()
            .notFriendly()
            .buildWithClosest(cameraPos, seekVec, canGuidedByRadar)

        val decoy = TraceTool.findLookDecoy(player, cameraPos, seekVec, seekRange)
        if (decoy != null && decoy.type.`is`(ModTags.EntityTypes.DECOY)) {
            nearestEntityVehicle = decoy
            seekFailure(player)
        }

        if (seekWeaponInfo.onlyLockBlock) {
            // 锁定方块
            val result = player.level().clip(
                ClipContext(
                    cameraPos, cameraPos.add(seekVec.scale(seekRange)),
                    ClipContext.Block.VISUAL, ClipContext.Fluid.ANY, player
                )
            )
            seekingPosVehicle = result.location

            if (seekingTimeVehicle > lockTime + 2 && !lockOnVehicle) {
                lockOnVehicle = true
            }

            // 锁定失败
            if (lockingPosVehicle != null && (seekVec.angleTo(cameraPos.vectorTo(lockingPosVehicle!!)) > seekAngle
                        || !noClip(player, lockingPosVehicle!!))
            ) {
                seekFailure(player)
            }

            if (ModKeyMappings.VEHICLE_SEEK.isDown) {
                if (seekingPosVehicle != null && seekingPosVehicle!!.distanceToSqr(cameraPos) < seekRange * seekRange) {
                    seekingTimeVehicle++
                    if (seekingTimeVehicle == 1) {
                        lockingPosVehicle = seekingPosVehicle
                    }
                } else {
                    seekFailure(player)
                }
            } else {
                seekFailure(player)
            }
        } else if (seekWeaponInfo.onlyLockEntity) {
            // 锁定实体
            if (seekingTimeVehicle > lockTime + 2 && !lockOnVehicle) {
                lockingEntityVehicle = seekingEntityVehicle
                lockOnVehicle = true
            }

            if (ModKeyMappings.VEHICLE_SEEK.isDown()) {
                if (seekingEntityVehicle == null) {
                    seekingEntityVehicle = nearestEntityVehicle
                }
                if (seekingEntityVehicle != null && lockingPosVehicle == null) {
                    seekingTimeVehicle++
                    if ((!seekingEntityVehicle!!.getPassengers()
                            .isEmpty() || seekingEntityVehicle is VehicleEntity) && player.tickCount % 3 == 0 && !lockOnVehicle
                    ) {
                        sendPacketToServer(
                            SeekingWeaponWarningMessage(
                                false,
                                seekingEntityVehicle!!.getUUID()
                            )
                        )
                    }
                }
            } else {
                seekFailure(player)
            }
        }

        // 锁定失败
        if (seekingEntityVehicle != null &&
            (seekVec.angleTo(
                cameraPos.vectorTo(
                    VectorTool.lerpGetEntityBoundingBoxCenter(
                        seekingEntityVehicle!!,
                        1f
                    )
                )
            ) > seekAngle
                    || !SeekTool.NOT_IN_SMOKE.test(seekingEntityVehicle)
                    || !noClip(player, seekingEntityVehicle!!))
        ) {
            seekFailure(player)
        }

        if (lockingEntityVehicle != null && !lockingEntityVehicle!!.isAlive) {
            seekFailure(player)
        }

        if (seekingTimeVehicle == 2) {
            playLockingSound(data, player)
        }

        if (seekingTimeVehicle > lockTime) {
            playLockedSound(data, player)
            if (seekWeaponInfo.onlyLockEntity && lockingEntityVehicle != null && (!lockingEntityVehicle!!.passengers.isEmpty()
                        || lockingEntityVehicle is VehicleEntity) && player.tickCount % 2 == 0
            ) {
                sendPacketToServer(
                    SeekingWeaponWarningMessage(
                        true,
                        lockingEntityVehicle!!.getUUID()
                    )
                )
            }
        }
    }

    fun seekFailure(player: Player) {
        seekingTimeVehicle = 0
        lockOnVehicle = false
        lockingEntityVehicle = null
        seekingEntityVehicle = null
        lockingPosVehicle = null
        seekingTime = 0
        lockOn = false
        lockingEntity = null
        seekingEntity = null
        lockingPos = null
        VehicleMainWeaponHudOverlay.lock = false
        stopVehicleSeekSound(player)
    }

    fun playLockingSound(data: GunData, player: Player) {
        val soundInfo = data.get(GunProp.SOUND_INFO)
        val sound = soundInfo.locking
        player.playSound(sound, 2f, 1f)
    }

    fun playLockedSound(data: GunData, player: Player) {
        val soundInfo = data.get(GunProp.SOUND_INFO)
        val sound = soundInfo.locked
        player.playSound(sound, 2f, 1f)
    }

    fun noClip(entity: Entity, e: Entity): Boolean {
        return entity.level()
            .clip(
                ClipContext(
                    entity.eyePosition,
                    e.eyePosition,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    entity
                )
            )
            .type != HitResult.Type.BLOCK
    }

    fun noClip(entity: Entity, pos: Vec3): Boolean {
        return entity.level()
            .clip(
                ClipContext(
                    entity.eyePosition,
                    pos,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    entity
                )
            )
            .type != HitResult.Type.BLOCK
    }

    fun weaponZooming(stack: ItemStack) {
        if (GunItem.isOperable(stack)) {
            sendPacketToServer(WeaponZoomingMessage(zoomTime >= 0.7))
        }
    }

    // 耐力
    fun staminaSystem() {
        if (mc.isPaused) return
        if (localPlayer == null) return

        if (breath) {
            stamina += 0.5f
        } else if (stamina > 0) {
            stamina = (stamina - 0.5f).coerceAtLeast(0f)
        }

        if (stamina >= 100) {
            exhaustion = true
            breath = false
        }

        if (exhaustion && stamina <= 0) {
            exhaustion = false
        }

        if ((ModKeyMappings.BREATH.isDown() && zoom)) {
            switchTime = (switchTime + 0.65).coerceAtMost(5.0)
        } else if (switchTime > 0 && stamina == 0f) {
            switchTime = (switchTime - 0.15).coerceAtLeast(0.0)
        }
    }

    /**
     * 禁止玩家奔跑
     */
    fun handlePlayerSprint() {
        val player = localPlayer ?: return

        if (player.isShiftKeyDown
            || player.isPassenger
            || player.isInWater
            || zoom
        ) {
            noSprintTicks = 3f
        }

        if (noSprintTicks > 0) {
            noSprintTicks--
        }

        if (zoom || holdingFireKey) {
            player.isSprinting = false
        }
    }

    private fun handleVariableDecrease(stack: ItemStack) {
        if (holdingFireKeyTicks > 0 && !isBarrelSpinTriggered(stack)) {
            holdingFireKeyTicks--
            if (holdingFireKeyTicks == 0) {
                holdingFireKeyTicks0 = 0f
            }
        }

        if (dismountCountdown > 0) {
            dismountCountdown--
        }

        if (aimVillagerCountdown > 0) {
            aimVillagerCountdown--
        }

        if (switchVehicleWeaponCooldown > 0) {
            switchVehicleWeaponCooldown--
        }

        // 冲锋冷却是玩家级的变量，和手里拿什么无关
        GunChargeHandler.tickCooldown()
    }

    @JvmStatic
    fun isProne(player: Player): Boolean {
        val level = player.level()
        if (DeployedWeaponHandler.isDeployed(player)) return true
        if (player.pose == Pose.SWIMMING && !player.isSwimming) return true
        val forward = Vec3(player.lookAngle.x, 0.0, player.lookAngle.z).normalize()
        return player.isCrouching && level.getBlockState(
            BlockPos.containing(
                player.x + 0.7 * forward.x,
                player.y + 0.5,
                player.z + 0.7 * forward.z
            )
        ).canOcclude()
                && !level.getBlockState(
            BlockPos.containing(
                player.x + 0.7 * forward.x,
                player.y + 1.5,
                player.z + 0.7 * forward.z
            )
        ).canOcclude()
    }

    private fun isGunSupported(player: Player, data: GunData, item: GunItem): Boolean {
        return DeployedWeaponHandler.isDeployed(player) || data.attachment.hasBipod() || item.hasBipod(data)
    }

    private fun syncMeleePlayer(player: Player?) {
        if (meleePlayer === player && meleeLevel === player?.level()) return
        resetMeleeOnDeath()
        meleePlayer = player
        meleeLevel = player?.level()
    }

    private fun resetMeleeOnDeath() {
        GunActionLock.clearAll()
        MeleeClientHandler.clear()
        GunChargeHandler.clear()
        wasChargeKeyDown = false
        holdingFireKey = false
        fireCooldown = 0.0
        clearYsmCompatState()
    }

    /**
     * 近战入口
     */
    fun handleGunMelee(player: Player, stack: ItemStack) {
        syncMeleePlayer(player)
        if (!player.isAlive || player.isRemoved || player.isSpectator) {
            resetMeleeOnDeath()
            return
        }
        // 动作锁计时：只要有活跃的动作状态就推进（帧率无关，每客户端 tick 一次）
        val gunData = if (GunItem.isHeldWeapon(stack)) GunData.from(stack) else null
        GunActionLock.updateHeld(gunData)

        if (gunData == null) {
            // 手里换成别的东西也要把窗口收掉（状态得立刻同步回去）
            GunChargeHandler.cancelIfItemChanged(stack)
            clearYsmCompatState()
            return
        }

        val actionState = GunActionLock.of(gunData)
        actionState.tick()
        val operated = ActiveGun.dataOf(gunData, player.level().isClientSide)
        if (operated !== gunData) GunActionLock.of(operated).tick()

        // 切换请求的兜底超时（丢一次包不该把 G 永久锁死，也不能让动作锁一直挂着）
        SubWeaponClientHandler.tick(gunData)

        val canOperate = !holdFireVehicle
                && !notInGame
                && !isEditing
                && !(player.vehicle is VehicleEntity && (player.vehicle as VehicleEntity).banHand(player))

        if (actionState.heavyStrikeBufferTicks > 0 &&
            (!canOperate || operated.get(GunProp.RIGHT_CLICK_ACTION) != RightClickAction.HEAVY_STRIKE)
        ) {
            actionState.heavyStrikeBufferTicks = 0
        }

        // 右键行为：重击指定段，冲锋撞到东西时打第 0 段（撞上的那个目标会被强行算进命中）
        val heavyStrike = actionState.heavyStrikeBufferTicks > 0
        val chargeTarget = if (heavyStrike) null else GunChargeHandler.tick(player, stack)
        val bayonetCharge = chargeTarget != null
        val heavyIndex = if (heavyStrike) MeleeClientHandler.indexOfHeavy(gunData) else -1
        val requestedIndex = when {
            heavyStrike -> heavyIndex
            bayonetCharge -> GunChargeHandler.STRIKE_ACTION_INDEX
            else -> -1
        }

        // 疾跑中单击冲锋键起刺刀冲锋（只在地面上、不在载具里）
        val chargeKeyDown = ModKeyMappings.BAYONET_CHARGE.isDown()
        if (chargeKeyDown && !wasChargeKeyDown && !GunChargeHandler.isCharging() &&
            !zoom && player.vehicle == null && player.isSprinting && player.onGround() &&
            drawTime < 0.01 && canOperate &&
            !gunData.reloading() && gunData.bolt.actionTimer.get() <= 0
        ) {
            GunChargeHandler.start(stack, gunData)
        }
        wasChargeKeyDown = chargeKeyDown

        val swung = MeleeClientHandler.tick(
            player = player,
            stack = stack,
            // 冲锋窗口里 V 不再挥击。标准飞控模式下避免与自由视角热键冲突。
            meleeKeyDown = ModKeyMappings.MELEE.isDown() && !GunChargeHandler.isCharging() &&
                    !(ModKeyMappings.MELEE.key == ModKeyMappings.FLIGHT_FREELOOK.key && ManualAircraftControls.active(
                        player
                    )),
            subWeaponFireKeyDown = ModKeyMappings.SUBWEAPON_SWITCH.isDown(),
            holdingFireKey = holdingFireKey,
            drawTime = drawTime,
            canOperate = canOperate,
            skipStateTick = true,
            requestedIndex = requestedIndex,
            chargeStrike = bayonetCharge,
            chargeTarget = chargeTarget,
            useKeyDown = ClickEventHandler.useKeyHeld
                    || ModKeyMappings.HOLD_ZOOM.isDown() || ModKeyMappings.SWITCH_ZOOM.isDown(),
        )

        // 一次冲锋只出一击：真正打出去了才收窗口
        if (swung && bayonetCharge) {
            GunChargeHandler.reset()
        }

        // 缓冲的重击只消费一次，截止 tick 仍允许尝试出招。
        if (heavyStrike) {
            actionState.heavyStrikeBufferTicks =
                if (swung) 0 else (actionState.heavyStrikeBufferTicks - 1).coerceAtLeast(0)
        }

        // 把新状态同步给 YSM 读取的兼容字段
        updateYsmCompatState(stack)
    }

    /**
     * 把新版刺刀冲锋/近战状态同步到 YSM 读取的兼容字段
     */
    @Suppress("DEPRECATION")
    private fun updateYsmCompatState(stack: ItemStack) {
        val state = if (GunItem.isHeldWeapon(stack)) GunActionLock.of(stack) else null

        // YSM 的近战分支读 gunMelee > 5，沿用“剩余 tick”的旧语义
        gunMelee = state?.meleeTicks ?: 0

        // 先按上一 tick 的状态递减 draw；刚补的 15 tick 不会在同一 tick 被减掉
        if (lungeDraw > 0 && lungeSprint == 0 && lungeAttack == 0) {
            lungeDraw--
        }

        if (stack.item !is LungeMineItem) {
            lungeSprint = 0
            lungeDraw = 0
            lungeAttack = 0
            ysmLungeAttacking = false
            return
        }

        val charging = GunChargeHandler.isCharging()
        val attacking = state != null && state.meleeTicks > 0 && state.meleeFromBayonetCharge

        lungeSprint = if (charging) GunChargeHandler.chargeTicks else 0
        lungeAttack = if (attacking) state.meleeTicks else 0

        if (charging || attacking) {
            lungeDraw = 0
        }

        if (!attacking && ysmLungeAttacking) {
            lungeDraw = 15
        }
        ysmLungeAttacking = attacking
    }

    @Suppress("DEPRECATION")
    private fun clearYsmCompatState() {
        gunMelee = 0
        lungeSprint = 0
        lungeDraw = 0
        lungeAttack = 0
        ysmLungeAttacking = false
    }

    /**
     * 这把枪当前是否正在挥击近战（动画状态机用）。
     *
     * 旧实现读全局的 `gunMelee` 计数器，现在读按枪隔离的动作状态。
     */
    @JvmStatic
    fun isGunMeleeActive(stack: ItemStack): Boolean {
        val player = localPlayer ?: return false
        if (!GunItem.isHeldWeapon(stack)) return false
        val state = GunActionLock.of(stack)
        return (state.meleeTicks > 0 || state.meleeHolding) && state.isMeleeValidFor(player)
    }

    /** 这把枪当前是否在右键蓄势（抬起保持）中 */
    @JvmStatic
    fun isGunMeleeHoldActive(stack: ItemStack): Boolean {
        if (!GunItem.isHeldWeapon(stack)) return false
        return GunActionLock.of(stack).meleeHolding
    }

    /** 当前这一段挥击是不是蓄势松开打出来的（解析 clip 名用） */
    @JvmStatic
    fun currentMeleeHeavyRelease(stack: ItemStack): Boolean {
        if (!GunItem.isHeldWeapon(stack)) return false
        return GunActionLock.of(stack).meleeHeavyRelease
    }

    /** 当前这一段挥击的时长（动画按它拉伸） */
    @JvmStatic
    fun currentMeleeDuration(stack: ItemStack): Int {
        if (!GunItem.isHeldWeapon(stack)) return 0
        return GunActionLock.of(stack).meleeDuration
    }

    /** 当前这一段挥击锁存的下标（解析 clip 名用） */
    @JvmStatic
    fun currentMeleeIndex(stack: ItemStack): Int {
        if (!GunItem.isHeldWeapon(stack)) return 0
        return GunActionLock.of(stack).meleeActionIndex
    }

    /** 当前这一段挥击是不是刺刀冲锋的撞人那一下（解析 clip 名用） */
    @JvmStatic
    fun currentMeleeFromBayonetCharge(stack: ItemStack): Boolean {
        if (!GunItem.isHeldWeapon(stack)) return false
        return GunActionLock.of(stack).meleeFromBayonetCharge
    }

    fun requestHeavyStrike(player: Player) {
        if (!player.isAlive || player.isRemoved || player.isSpectator || drawTime >= 0.01) return
        val data = ActiveGun.mainGun(player) ?: return
        syncMeleePlayer(player)
        val state = GunActionLock.of(data)
        if (state.heavyStrikeBufferTicks == 0) {
            state.heavyStrikeBufferTicks = state.meleeInputBufferTicks(data.get(GunProp.MELEE_CHAIN_WINDOW))
        }
    }

    @SubscribeEvent
    fun handleWeaponFire(@Suppress("unused") event: RenderFrameEvent.Pre) {
        if (mc.fps > 20) {
            handleVehicleGunShoot()
            handleGunShoot()
        }
    }

    /**
     * 当前实际射速：`(基础 RPM + 每发累加值) * 全局倍率`
     */
    fun effectiveRpm(data: GunData): Int =
        ((data.get(GunProp.RPM) + customRpm) * data.get(GunProp.RPM_MULTIPLIER)).roundToInt().coerceIn(1, 114514)

    fun handleGunShoot() {
        if (clientLevel == null) return
        val player = localPlayer ?: return
        if (!player.isAlive || player.isSpectator) return

        if (notInGame) {
            holdingFireKey = false
        }

        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem
        // 主手不是枪或拿着副武器物品本身时什么都不做
        if (item == null || !GunItem.isOperable(stack)) {
            clientTimer.stop()
            fireSpread = 0.0
            gunSpread = 0.0
            return
        }

        val data = GunData.from(stack)
        val resource = GunResource.compute(stack)
        val fireModeInfo = data.selectedFireModeInfo()
        val mode = fireModeInfo.mode
        val chargeConfig = fireModeInfo.chargeConfig()
        val singleShotMode = mode == FireMode.SEMI
        if (data.usesContinuousFire(mode)) {
            clientTimer.stop()
            holdingFireKey = false
            burstFireAmount = 0
            return
        }

        // 动作互斥：近战/副武器/换弹占用期间不开火。
        // 这里刻意放在最前面：被拒绝的入口不该产生任何副作用（包括后面的计时器推进）。
        if (GunActionLock.of(data).blocks(GunAction.FIRING)) {
            clientTimer.stop()
            // SEMI 排着的那一发被其它动作打断
            if (singleShotMode) burstFireAmount = 0
            fireSpread = 0.0
            return
        }

        // 冲锋窗口里不许开火（左键在起冲锋之前就按着的情况也要挡）
        if (GunChargeHandler.isCharging()) {
            clientTimer.stop()
            if (singleShotMode) burstFireAmount = 0
            fireSpread = 0.0
            return
        }

        val chargeDelay = chargeConfig?.effectiveDuration?.toDouble()
            ?: data.get(GunProp.SHOOT_DELAY).toDouble()

        val partialHoldingFireKeyTicks =
            Mth.lerp(getDelta().toDouble(), holdingFireKeyTicks0.toDouble(), holdingFireKeyTicks.toDouble())
        holdingFireKeyTicks0 = holdingFireKeyTicks.toFloat()

        if (partialHoldingFireKeyTicks > holdingFireKeyTicks
            && partialHoldingFireKeyTicks > chargeDelay * 0.25 && shouldPlayDischargeSound
        ) {
            val dischargeSound = resource.dischargeSound
            if (dischargeSound != null) {
                player.playSound(
                    dischargeSound,
                    partialHoldingFireKeyTicks.toFloat() * 0.03f,
                    0.6f + partialHoldingFireKeyTicks.toFloat() * 0.02f
                )
            }

            shouldPlayDischargeSound = false
            // SEMI 排着的那一发不能被这段收尾清掉
            if (!singleShotMode) burstFireAmount = 0
        }

        // 精准度
        val times = getDelta().coerceAtMost(0.8f)

        val basicDev = data.get(GunProp.SPREAD)

        val walk = if (isMoving()) 0.3 * basicDev else 0.0
        val sprint = if (player.isSprinting) 0.25 * basicDev else 0.0
        val crouching = if (player.isCrouching) -0.15 * basicDev else 0.0
        val prone = if (isProne(player)) -0.3 * basicDev else 0.0
        val jump = if (player.onGround()) 0.0 else 0.35 * basicDev
        val ride = if (player.onGround()) -0.25 * basicDev else 0.0
        val deployed = if (DeployedWeaponHandler.isDeployed(player)) -0.75 * basicDev else 0.0

        val zoomSpread = 1 - (1 - data.zoomSpreadRateFor(zoom, player)) * zoomTime
        val spread =
            if (data.isShotgun) 1.2 * zoomSpread * (basicDev + 0.2 * (walk + sprint + crouching + prone + jump + ride + deployed) + fireSpread)
            else zoomSpread * (0.7 * basicDev + walk + sprint + crouching + prone + jump + ride + deployed + 0.8 * fireSpread)

        gunSpread = Mth.lerp(0.5 * times, gunSpread, spread)

        // 冲刺后恢复开火的快慢按**主武器**的重量（`ActiveGun.handlingData`）与「疾跑切换速度」—— 这一项是手感不是弹道
        // 蓄力模式也必须推进恢复计时，否则近战或切枪留下的冷却会永久挡住瞄准。
        val handling = ActiveGun.handlingData(player) ?: data
        val switchSpeed = handling.get(GunProp.SPRINT_TRANSITION_SPEED)
        val speed = 5 / (handling.item.getHandlingWeight(handling) + 4) * switchSpeed

        fireCooldown = if (noSprintTicks == 0f && player.isSprinting && !zoom && !holdingFireKey) {
            (fireCooldown + 3 * times).coerceIn(0.0, 24.0)
        } else {
            (fireCooldown - 6 * speed * times).coerceIn(0.0, 40.0)
        }

        if (fireModeInfo.isChargeMode()) {
            updateChargeFireState(player, data, fireModeInfo)
            return
        }

        if (!item.canShoot(data, player)) {
            burstFireAmount = 0
        }

        expireBufferedFireInput()
        // Do not retain a released click across sprint recovery, including one originally buffered
        // during the RPM cycle that became blocked by sprinting before its first shot.
        if (burstFireAmount == 0) pendingFireInput.reset()
        else if (pendingFireInput.discardReleased(holdingFireKey, sprintBlocksFire(player))) burstFireAmount = 0

        // 开火部分
        val rpm = effectiveRpm(data)
        val rps = rpm / 60.0

        // cooldown in ms
        val cooldown = (1000 / rps).roundToInt()

        val vehicle = player.vehicle
        if (((holdingFireKey || burstFireAmount > 0) && holdingFireKeyTicks >= data.get(GunProp.SHOOT_DELAY))
            && !(vehicle is VehicleEntity && vehicle.banHand(player))
            && !holdFireVehicle
            && item.canShoot(data, player)
            && !item.useSpecialFireProcedure(data)
            && fireCooldown == 0.0
            && sprintRotWeight < GunSprintAnimation.FIRE_READY_WEIGHT
            && drawTime < 0.01
            && !notInGame
            && !isEditing
        ) {
            if (singleShotMode) {
                // 周期走完的这一帧就补发，不再多等一帧
                if (clientTimer.started() && clientTimer.progress >= cooldown) {
                    clientTimer.stop()
                }
                if (clientTimer.progress == 0L) {
                    clientTimer.start()
                    shootClient(player)
                }
            } else {
                if (!clientTimer.started()) {
                    clientTimer.start()
                    // 首发瞬间发射
                    clientTimer.progress = cooldown.toLong() + 1L
                }

                if (clientTimer.progress >= cooldown) {
                    var newProgress = clientTimer.progress

                    // 低帧率下的开火次数补偿
                    do {
                        shootClient(player)
                        newProgress -= cooldown
                    } while (newProgress - cooldown > 0)

                    clientTimer.progress = newProgress
                }
            }

            if (notInGame) {
                clientTimer.stop()
            }
        } else {
            if (!singleShotMode && clientTimer.progress >= cooldown) {
                clientTimer.stop()
            }
            fireSpread = 0.0
        }

        if (singleShotMode && clientTimer.progress >= cooldown) {
            clientTimer.stop()
        }

        if (GunData.from(stack).reload.normal() || GunData.from(stack).reload.empty()) {
            customRpm = 0
        }
    }

    private fun updateChargeFireState(player: Player, data: GunData, fireModeInfo: FireModeInfo) {
        val chargeConfig = fireModeInfo.chargeConfig() ?: return
        val item = data.item
        val vehicle = player.vehicle
        chargeActive = holdingFireKey
                && !notInGame
                && !isEditing
                && !holdFireVehicle
                && !(vehicle is VehicleEntity && vehicle.banHand(player))
                && item.canShoot(data, player)

        if (!chargeActive) {
            chargeProgress = 0.0
            chargePower = 0.0
            return
        }

        val progress = (holdingFireKeyTicks.toDouble() / chargeConfig.effectiveDuration.toDouble()).coerceIn(0.0, 1.0)
        chargeProgress = progress
        chargePower = chargeConfig.powerForProgress(progress)

        // `chargeArmed` 保证"一次扣扳机只打一发、且每一发都要重新蓄力满"：
        // 只按下扳机时置位，打完立刻清零，残留的满蓄力不会让下一次点击直接出膛。
        if (chargeConfig.trigger == ChargeTrigger.AUTO_AT_FULL
            && chargeArmed
            && progress >= 1.0
            && clientTimer.progress == 0L
            && fireCooldown == 0.0
            && drawTime < 0.01
        ) {
            chargeArmed = false
            holdingFireKeyTicks = 0
            holdingFireKeyTicks0 = 0f
            clientTimer.start()
            shootClient(player, chargePower)
            clientTimer.stop()
            chargeActive = false
            chargeProgress = 0.0
            chargePower = 0.0
        }
    }

    fun shootClient(player: Player, chargePower: Double = 1.0) {
        if (!player.isAlive || player.isSpectator) return
        // 冲锋窗口里不许开火（蓄力满了松开左键的那一发也算）
        if (GunChargeHandler.isCharging()) return

        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return

        val data = GunData.from(stack)
        if (!item.canShoot(data, player) || item.useSpecialFireProcedure(data)) return

        pendingFireInput.reset()
        val mode = data.selectedFireModeInfo().mode
        if (mode != FireMode.AUTO) {
            holdingFireKey = false
        }

        if (data.get(GunProp.CLEAR_HOLD_PROGRESS_AFTER_SHOOT)) {
            holdingFireKeyTicks = 0
        }

        if (mode == FireMode.BURST && burstFireAmount == 1) {
            fireCooldown = data.get(GunProp.BURST_COOLDOWN).toDouble()
        }

        val cycleTicks = if (mode == FireMode.BURST && burstFireAmount > 0) {
            data.get(GunProp.BURST_COOLDOWN)
        } else {
            val rpm = effectiveRpm(data)
            ((60000.0 / rpm.coerceAtLeast(1)) / 50.0).toInt()
        }
        GunActionLock.of(data).force(GunAction.FIRING, cycleTicks.coerceAtLeast(1))

        if (burstFireAmount > 0) {
            burstFireAmount--
        }

        for (type in Perk.Type.entries) {
            val instance = data.perk.getInstances(type)
            customRpm = instance.maxOfOrNull { it.perk.getModifiedCustomRPM(customRpm, data, it) } ?: customRpm
        }

        val minCustomRpm = data.get(GunProp.CUSTOM_RPM_MIN)
        val maxCustomRpm = data.get(GunProp.CUSTOM_RPM_MAX)
        customRpm = Mth.clamp(customRpm + data.get(GunProp.RPM_ADD_AFTER_SHOOT), minCustomRpm, maxCustomRpm)

        if (data.get(GunProp.BOLT_ACTION_TIME) > 0 && data.hasEnoughAmmoToShoot(player)) {
            data.updateLocal { it.copy(needBoltAction = true) }
        }

        val chargeAction = data.chargeActionFor(zoom, player)
        data.setChargeAction(chargeAction)
        try {
            chargedRecoilX = if (chargeAction != null) data.get(GunProp.RECOIL_X) else null
            chargedRecoilY = if (chargeAction != null) data.get(GunProp.RECOIL_Y) else null

            playGunClientSounds(player)
            handleClientShoot(chargePower)
        } finally {
            data.setChargeAction(null)
        }
    }

    fun handleClientShoot(chargePower: Double = 1.0) {
        val player = localPlayer ?: return
        if (!player.isAlive || player.isSpectator) return
        val stack = ActiveGun.stackOf(player)
        if (!GunItem.isOperable(stack)) return
        val data = GunData.from(stack)
        val autoAimTarget = lockedEntity?.takeIf {
            it.isAlive && data.get(GunProp.AUTO_AIM) && player.distanceTo(it) <= data.get(GunProp.AUTO_AIM_RANGE)
        }

        sendPacketToServer(
            ShootMessage(
                gunSpread,
                zoom,
                autoAimTarget?.getUUID(),
                null,
                chargePower,
                ClientRenderHandler.freshMuzzleDirection()
            )
        )

        if (ActiveGun.isSubWeapon(data)) {
            subWeaponFireRotTimer = SUB_WEAPON_FLASH_START
            subWeaponRecoilTimer = SUB_WEAPON_RECOIL_START
            fireRecoilTime = 0.0
        } else {
            subWeaponFireRotTimer = 0.0
            subWeaponRecoilTimer = 0.0
            fireRecoilTime = 10.0
        }

        // 真实后坐（
        if (data.get(GunProp.RECOIL) != 0.0 && !DeployedWeaponHandler.isDeployed(player)) {
            val resistance = when {
                isProne(player) -> data.get(GunProp.CRAWL_KNOCKBACK_RESISTANCE)
                player.isCrouching -> data.get(GunProp.SNEAK_KNOCKBACK_RESISTANCE)
                else -> 0.0
            }

            player.deltaMovement =
                player.deltaMovement.add(player.getViewVector(1f).scale(-data.get(GunProp.RECOIL) * (1.0 - resistance)))
        }

        val gunRecoilY = data.get(GunProp.RECOIL_Y) * 10

        recoilY = (2 * Math.random() - 1).toFloat() * gunRecoilY
        noSprintTicks = 10f

        MuzzleFlashRenderer.recordShot(player, stack)
        postEvent(ClientGunFireEvent(player, stack))
    }

    fun playGunClientSounds(player: Player) {
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem
        if (item == null || !GunItem.isOperable(stack)) return
        val data = GunData.from(stack)
        playGunFire1PSound(player, data, stack)

        val shooterHeight = player.eyePosition.distanceTo(
            (Vec3.atLowerCornerOf(
                player.level().clip(
                    ClipContext(
                        player.eyePosition,
                        player.eyePosition.add(
                            Vec3(0.0, -1.0, 0.0).scale(10.0)
                        ),
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player
                    )
                ).blockPos
            ))
        )

        queueClientWorkIfDelayed((1 + 1.5 * shooterHeight).toInt()) {
            if (GunResource.compute(stack).ejectShell) {
                if (data.selectedAmmoConsumer().type == AmmoConsumer.AmmoConsumeType.PLAYER_AMMO) {
                    val ammoType: Ammo = data.selectedAmmoConsumer().playerAmmoType!!
                    when (ammoType) {
                        Ammo.SHOTGUN ->
                            player.playSound(
                                ModSounds.SHELL_CASING_SHOTGUN.get(),
                                (0.75 - 0.12 * shooterHeight).coerceAtLeast(0.0).toFloat(),
                                ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
                            )

                        Ammo.SNIPER, Ammo.HEAVY ->
                            player.playSound(
                                ModSounds.SHELL_CASING_50CAL.get(),
                                (1 - 0.15 * shooterHeight).coerceAtLeast(0.0).toFloat(),
                                ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
                            )

                        else ->
                            player.playSound(
                                ModSounds.SHELL_CASING_NORMAL.get(),
                                (1.5 - 0.2 * shooterHeight).coerceAtLeast(0.0).toFloat(),
                                ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
                            )
                    }
                } else {
                    player.playSound(
                        ModSounds.SHELL_CASING_NORMAL.get(),
                        (1.5 - 0.2 * shooterHeight).coerceAtLeast(0.0).toFloat(),
                        ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
                    )
                }
            }
        }
    }

    @JvmStatic
    fun playGunFire1PSound(player: Player, data: GunData, stack: ItemStack) {
        for (sound in data.item.resolveFire1PSounds(data, stack)) {
            player.playSound(sound.sound, sound.volume, sound.pitch)
        }
    }

    fun handleVehicleGunShoot() {
        if (clientLevel == null) return
        val player = localPlayer ?: return

        if (notInGame) {
            clientTimerVehicle.stop()
            holdFireVehicle = false
        }

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.hasWeapon(vehicle.getSeatIndex(player))) {
            val gunData = vehicle.getGunData(vehicle.getSeatIndex(player)) ?: return

            if (!vehicle.canShoot(player)) {
                holdFireVehicle = false
                return
            }

            // 武器切入动画尚未播放完毕时，客户端禁止射击（可通过武器数据关闭）。
            // 停止计时器而不清按住状态：动画结束后按住开火键可以立即继续射击，且不会补射。
            if (vehicle.isWeaponSwitchBlockingShoot(vehicle.getSeatIndex(player))) {
                clientTimerVehicle.stop()
                return
            }

            var rpm = vehicle.vehicleWeaponRpm(player)
            if (rpm == 0) {
                rpm = 240
            }

            val rps = rpm / 60.0
            val cooldown = (1000 / rps).roundToInt()

            if (holdFireVehicle) {
                if (gunData.get(GunProp.DEFAULT_FIRE_MODE) == "Semi") {
                    if (clientTimerVehicle.progress == 0L) {
                        clientTimerVehicle.start()
                        clientShootVehicle(player, vehicle, gunData)
                    }
                } else {
                    if (!clientTimerVehicle.started()) {
                        clientTimerVehicle.start()
                        // 首发瞬间发射
                        clientTimerVehicle.progress = cooldown.toLong() + 1L
                    }

                    if (clientTimerVehicle.progress >= cooldown) {
                        var newProgress = clientTimerVehicle.progress

                        // 低帧率下的开火次数补偿
                        do {
                            clientShootVehicle(player, vehicle, gunData)
                            newProgress -= cooldown
                        } while (newProgress - cooldown > 0)

                        clientTimerVehicle.progress = newProgress
                    }
                }

                if (notInGame) {
                    clientTimerVehicle.stop()
                }
            } else if (clientTimerVehicle.progress >= cooldown) {
                clientTimerVehicle.stop()
            }
        } else {
            clientTimerVehicle.stop()
        }
    }

    fun clientShootVehicle(player: Player, vehicle: VehicleEntity, gunData: GunData) {
        // 同一渲染帧成对采样枪口世界位置和方向，包含骨骼及模型惯性姿态。
        // 固定武器也需要视觉姿态修正，不仅限于直接控制炮塔的座位。
        val shotPose = if (vehicle.getSeatIndex(player) >= 0) {
            com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera
                .renderedShotPose(vehicle, player, mc.timer.getGameTimeDeltaPartialTick(true), gunData)
        } else null
        val shootDirection = shotPose?.direction?.let { v ->
            Vector3f(v.x.toFloat(), v.y.toFloat(), v.z.toFloat()).normalize()
        }
        sendPacketToServer(
            VehicleFireMessage(
                if (lockingEntityVehicle != null) lockingEntityVehicle!!.uuid else null,
                if (lockingPosVehicle != null) lockingPosVehicle!!.toVector3f() else (if (gunData.get(GunProp.SEEK_WEAPON_INFO)?.inputBlockPos == true) missileLockingPos?.center?.toVector3f() else null),
                shootDirection = shootDirection,
                shootPosition = shotPose?.position,
                shootVelocity = vehicle.getShotVelocityCorrection().toVector3f()
            )
        )
        if (mc.options.cameraType == CameraType.FIRST_PERSON || zoomVehicle) {
            playVehicleClientSounds(player, vehicle)
        }
    }

    fun playVehicleClientSounds(player: Player, vehicle: VehicleEntity) {
        val gunData = vehicle.getGunData(vehicle.getSeatIndex(player)) ?: return
        val soundInfo = gunData.get(GunProp.SOUND_INFO)
        val sound = soundInfo.fire1P ?: return

        val pitch =
            if (vehicle.getWeaponHeat(player) <= 60) 1f else (1 - 0.011 * abs(60 - vehicle.getWeaponHeat(player))).toFloat()
        player.playSound(sound, 1f, pitch)
    }

    @SubscribeEvent
    fun handleWeaponBreathSway(@Suppress("unused") event: RenderFrameEvent.Pre) {
        if (isEditing) return
        val player = localPlayer ?: return
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return
        val vehicle = player.vehicle

        if (vehicle is VehicleEntity && player == vehicle.firstPassenger && vehicle.hidePassenger(player)) return

        val data = GunData.from(stack)

        val times = 2 * getDelta().coerceAtMost(0.8f)

        val pose: Float = if (player.isCrouching && player.bbHeight >= 1 && !isProne(player)) {
            0.85f
        } else if (isProne(player)) {
            if (isGunSupported(player, data, item)) 0f else 0.25f
        } else {
            1f
        }

        // 气息摇摆的幅度按**主武器**的重量（`ActiveGun.handlingData`）：手里那把枪是主武器
        val handling = ActiveGun.handlingData(player) ?: data
        val customWeight = handling.item.getHandlingWeight(handling).toFloat().coerceIn(1f, 30f)

        if (!breath && zoom) {
            val newPitch = (
                    player.xRot - 0.01f * sin(0.03 * player.tickCount) * pose * Mth.nextDouble(
                        RandomSource.create(),
                        0.1,
                        1.0
                    ) * times * (1 - 0.033 * customWeight)
                    ).toFloat()
            player.xRot = newPitch
            player.xRotO = player.xRot

            val newYaw = (
                    player.yRot - 0.005f * cos(0.025 * (player.tickCount + 2 * Math.PI)) * pose * Mth.nextDouble(
                        RandomSource.create(),
                        0.05,
                        1.25
                    ) * times * (1 - 0.033 * customWeight)
                    ).toFloat()
            player.yRot = newYaw
            player.yRotO = player.yRot
        }
    }

    private fun getDelta(): Float {
        return mc.deltaFrameTime
    }

    @SubscribeEvent
    fun computeCameraAngles(event: ViewportEvent.ComputeCameraAngles) {
        if (clientLevel == null) return
        val entity = event.camera.entity as? LivingEntity ?: return
        val player = localPlayer ?: return
        val stack = entity.mainHandItem

        val yaw = event.yaw
        val pitch = event.pitch
        val roll = event.roll

        shakeTime = Mth.lerp(0.05 * getDelta(), shakeTime, 0.0)

        val vehicle = player.vehicle
        if (shakeTime > 0) {
            val shakeRadiusAmplitude =
                (1 - player.position().distanceTo(Vec3(shakePos[0], shakePos[1], shakePos[2])) / shakeRadius)
                    .toFloat().coerceIn(0f, 1f)

            val onVehicle = vehicle != null
            if (shakeType > 0) {
                event.yaw =
                    (yaw + (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude * shakeType *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
                event.pitch =
                    (pitch - (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude * shakeType *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
                cameraRoll =
                    (roll - (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
            } else {
                event.yaw =
                    (yaw - (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude * shakeType *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
                event.pitch =
                    (pitch + (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude * shakeType *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
                cameraRoll =
                    (roll + (shakeTime * sin(0.5 * Math.PI * shakeTime) * shakeAmplitude * shakeRadiusAmplitude *
                            if (onVehicle) 0.1 else 1.0)).toFloat()
            }
        }

        cameraPitch = event.pitch
        cameraYaw = event.yaw
        cameraRoll *= 0.99f

        if (vehicle is VehicleEntity && vehicle.banHand(player)) return

        // 手持副武器时按普通物品处理
        if (GunItem.isHeldWeapon(stack)) {
            handleWeaponSway(entity)
            handleWeaponMove(entity)
            handleWeaponZoom(entity)
            handleWeaponBipodView(entity)
            handleWeaponFire(event, entity)
            handleGunRecoil()
            handleWeaponDraw(entity)
            handlePlayerCamera(event)
        }

        handleShockCamera(event, entity)
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    fun onRenderHand(event: RenderHandEvent) {
        // Pop only the stack that actually received the push in bobHurt.
        if (vehiclePoseStack === event.poseStack) {
            event.poseStack.popPose()
            vehiclePoseStack = null
        }

        val player = localPlayer ?: return

        val leftHand = if (mc.options.mainHand().get() == HumanoidArm.RIGHT)
            InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND

        val rightHand = if (mc.options.mainHand().get() == HumanoidArm.RIGHT)
            InteractionHand.MAIN_HAND else InteractionHand.OFF_HAND

        val rightHandItem = player.getItemInHand(rightHand)

        if (event.hand == leftHand) {
            // 手持副武器时按普通物品处理
            if (GunItem.isHeldWeapon(rightHandItem)) {
                event.isCanceled = true
            }
            if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                event.isCanceled = true
            }
        }

        if (event.hand == rightHand) {
            // 手持副武器时按普通物品处理
            if (GunItem.isHeldWeapon(rightHandItem) && drawTime > 0.95) {
                event.isCanceled = true
            }
            if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                event.isCanceled = true
            }
        }

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && (vehicle.banHand(player) ||
                    (!zoom && mc.options.cameraType == CameraType.FIRST_PERSON && isFreeCam(player)))
        ) {
            event.isCanceled = true
        }
    }

    private fun handleWeaponSway(entity: LivingEntity) {
        // 改装时固定挂点投影，停止呼吸摇摆；退出改装后继续按原来的相位计算。
        if (isEditing) {
            swayX = 0.0
            swayY = 0.0
            return
        }
        val player = entity as? Player ?: return
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return
        val data = GunData.from(stack)

        val times = 2 * getDelta().coerceAtMost(0.8f)
        val pose =
            if (player.isShiftKeyDown && player.bbHeight >= 1 && isProne(player)) {
                0.85
            } else if (isProne(player)) {
                if (isGunSupported(player, data, item)) 0.0 else 0.25
            } else {
                1.0
            }

        val amplitude = pose * data.get(GunProp.SWAY)

        swayTime += amplitude * 0.05 * times
        swayX = amplitude * -0.008 * sin(swayTime) * (1 - 0.95 * zoomTime)
        swayY = amplitude * 0.125 * sin(swayTime - 1.585) * (1 - 0.95 * zoomTime) - 3 * moveRotZ
    }

    private fun handleWeaponMove(entity: LivingEntity) {
        val player = entity as? Player ?: return
        val stack = ActiveGun.stackOf(player)
        if (!GunItem.isOperable(stack)) return
        val data = GunData.from(stack)
        val resource = GunResource.compute(stack)

        val times = sprintEaseTimes(getDelta())
        val delta = sprintDelta(getDelta())
        val moveSpeed = entity.deltaMovement.horizontalDistance()
        val animSpeed =
            if (entity.onGround()) {
                if (entity.isSprinting) {
                    1.8
                } else {
                    2.0
                }
            } else {
                0.005
            }

        // 冲刺/行走摇摆的阻尼按**主武器**的重量与枪型（`ActiveGun.handlingData`）
        val handling = ActiveGun.handlingData(player) ?: data
        val customWeight = handling.item.getHandlingWeight(handling).coerceIn(1.0, 50.0)
        val switchSpeed = handling.get(GunProp.SPRINT_TRANSITION_SPEED)
        sprintHandgun = handling.get(GunProp.GUN_TYPE) == GunType.HANDGUN

        moveRotZ =
            if (!entity.isSprinting && mc.options.keyUp.isDown && firePosTimer == 0.0 && resource.movingTilt && !isProne(
                    player
                ) && !DeployedWeaponHandler.isDeployed(player) && !isEditing
            ) {
                Mth.lerp(0.1 * times, moveRotZ, 0.14) * (1 - zoomTime)
            } else {
                Mth.lerp(0.1 * times, moveRotZ, 0.0) * (1 - zoomTime)
            }

        // 冲锋窗口里不给程序性奔跑姿势：冲锋 clip 自己占姿势，两条层用同一个速率交叉淡入淡出
        val sprinting =
            entity.isSprinting && !data.reloading() && (firePosTimer == 0.0 || firePosTimer > 1.0) && !ModKeyMappings.FIRE.isDown &&
                    zoomTime < 0.99 && !isGunMeleeActive(stack) && !isEditing && !GunChargeHandler.isCharging() && noSprintTicks == 0f

        sprintRotWeight = sprintRotTransition.weight(sprinting, sprintHandgun, delta, customWeight, switchSpeed)
        sprintPosWeight = sprintPosTransition.weight(sprinting, sprintHandgun, delta, customWeight, switchSpeed)

        sprintAirFade = when {
            !sprinting -> Mth.lerp(0.1 * times, sprintAirFade, 0.0)
            entity.onGround() -> Mth.lerp(0.08 * times, sprintAirFade, 1.0)
            else -> Mth.lerp(0.15 * times, sprintAirFade, 0.0)
        }

        if (isMoving()) {
            // 过渡期间相位照常走：两头要跟循环段互淡，循环段那一侧得是活着的
            walkTime =
                (walkTime + WALK_ANIM_RATE * animSpeed * times * moveSpeed *
                        (if (firePosTimer != 0.0) 0.4 else 1.0)) % GunSprintAnimation.WALK_LENGTH
            sprintTime =
                (sprintTime + SPRINT_ANIM_RATE * animSpeed * times * moveSpeed *
                        (if (firePosTimer != 0.0) 0.4 else 1.0)) % GunSprintAnimation.LENGTH
            moveFadeTime = Mth.lerp(0.13 * times, moveFadeTime, 1.0)
        } else {
            moveFadeTime = Mth.lerp(0.1 * times, moveFadeTime, 0.0)
        }

        // 行走是样张里的一条纯偏移片段：位移和旋转都按同一个阻尼淡（开镜时收窄）
        val walkFade = (moveFadeTime * (1 - 0.4 * zoomTime)).toFloat()
        GunSprintAnimation.walkPositionAt(walkTime.toFloat(), walkAnimSample).mul(walkFade)
        GunSprintAnimation.walkRotationAt(walkTime.toFloat(), walkAnimRotation).mul(walkFade)
        movePosX = walkAnimSample.x.toDouble()
        movePosY = walkAnimSample.y.toDouble()

        val left = mc.options.keyLeft.isDown
        val right = mc.options.keyRight.isDown
        var pos = 0.0
        if (!DeployedWeaponHandler.isDeployed(player)) {
            if (left) {
                pos = -0.04
            }
            if (right) {
                pos = 0.04
            }
            if (left && right) {
                pos = 0.0
            }
        }

        movePosHorizon = Mth.lerp(0.1 * times, movePosHorizon, pos * (1 - 1 * zoomTime))

        val velocity = entity.deltaMovement.y + 0.078
        velocityY = (Mth.lerp(0.23 * times, velocityY, velocity) * (1 - 0.5 * zoomTime)).coerceIn(-0.8, 0.8)
    }

    private val drawAnimRotation = Vector3f()
    private val drawAnimPosition = Vector3f()

    // 行走样张采样到的偏移（已含淡出与开镜阻尼）：handleWeaponMove 每帧写，gunRootMoveV2 每帧读
    private val walkAnimSample = Vector3f()
    private val walkAnimRotation = Vector3f()

    private val sprintAnimSample = Vector3f()
    private val sprintAnimRotation = Vector3f()
    private val sprintClipSample = Vector3f()
    private val sprintClipRotation = Vector3f()
    private val sprintPoseSample = Vector3f()
    private val sprintPoseRotation = Vector3f()

    // 上一帧画出来的姿势跟当时循环段的差：掉头时冻下来当互淡的另一侧，每帧重存
    private val sprintFlipPrevSample = Vector3f()
    private val sprintFlipPrevRotation = Vector3f()
    private val sprintFlipFrozenSample = Vector3f()
    private val sprintFlipFrozenRotation = Vector3f()
    private var sprintFlipSeen = -1
    private var sprintFlipArmed = false

    private fun mixSprintPose(sample: Float, base: Float, fade: Float): Float = base + (sample - base) * fade

    @JvmStatic
    fun gunRootMoveV2(
        poseStack: PoseStack,
        customX: Float,
        customY: Float,
        customZ: Float,
        useCustomAnim: Boolean
    ) {
        val walkPosX = walkAnimSample.x
        val walkPosY = swayY.toFloat() + walkAnimSample.y
        val walkPosZ = walkAnimSample.z
        val walkRotX = swayX.toFloat() + walkAnimRotation.x
        val walkRotY = walkAnimRotation.y
        val walkRotZ = walkAnimRotation.z

        val i = if (useCustomAnim) 0 else 1

        val sprintT = (sprintTime % GunSprintAnimation.LENGTH).toFloat()
        GunSprintAnimation.rotationAt(sprintT, sprintAnimRotation)
        GunSprintAnimation.positionAt(sprintT, sprintAnimSample)

        // 循环段这一侧照旧按滞空混回 BASE（互淡时要拿它当基准，留到最后再混会跟上一帧对不上）
        val air = sprintAirFade.toFloat()
        sprintAnimRotation.set(
            mixSprintPose(sprintAnimRotation.x, GunSprintAnimation.BASE_ROTATION.x, air),
            mixSprintPose(sprintAnimRotation.y, GunSprintAnimation.BASE_ROTATION.y, air),
            mixSprintPose(sprintAnimRotation.z, GunSprintAnimation.BASE_ROTATION.z, air),
        )
        sprintAnimSample.set(
            mixSprintPose(sprintAnimSample.x, GunSprintAnimation.BASE_POSITION.x, air),
            mixSprintPose(sprintAnimSample.y, GunSprintAnimation.BASE_POSITION.y, air),
            mixSprintPose(sprintAnimSample.z, GunSprintAnimation.BASE_POSITION.z, air),
        )

        // 过渡中姿势逐轴取自样张的进出片段，只在两头跟循环段互淡；这里已经淡过，不能再乘权重叠一遍
        sprintPoseRotation.set(sprintAnimRotation)
        sprintPoseSample.set(sprintAnimSample)
        val rotFromClip = sprintRotTransition.inFlight && GunSprintAnimation.transitionRotation(
            sprintRotTransition.incoming, sprintHandgun, sprintRotTransition.progress, sprintClipRotation
        )
        if (rotFromClip) {
            val k = sprintRotTransition.clipWeight
            sprintPoseRotation.set(
                mixSprintPose(sprintClipRotation.x, sprintAnimRotation.x, k),
                mixSprintPose(sprintClipRotation.y, sprintAnimRotation.y, k),
                mixSprintPose(sprintClipRotation.z, sprintAnimRotation.z, k),
            )
        }
        val posFromClip = sprintPosTransition.inFlight && GunSprintAnimation.transitionPosition(
            sprintPosTransition.incoming, sprintHandgun, sprintPosTransition.progress, sprintClipSample
        )
        if (posFromClip) {
            val k = sprintPosTransition.clipWeight
            sprintPoseSample.set(
                mixSprintPose(sprintClipSample.x, sprintAnimSample.x, k),
                mixSprintPose(sprintClipSample.y, sprintAnimSample.y, k),
                mixSprintPose(sprintClipSample.z, sprintAnimSample.z, k),
            )
        }

        // 掉头换掉的是整个姿势源：互淡的另一侧取上一帧真画出来的姿势（存成它跟循环段的差），连着掉头也从上一帧接续
        if (sprintRotTransition.flipStamp != sprintFlipSeen) {
            if (sprintFlipSeen >= 0) {
                sprintFlipFrozenRotation.set(sprintFlipPrevRotation)
                sprintFlipFrozenSample.set(sprintFlipPrevSample)
                sprintFlipArmed = true
            }
            sprintFlipSeen = sprintRotTransition.flipStamp
        }
        if (sprintFlipArmed && sprintRotTransition.hasFlip) {
            val f = sprintRotTransition.flipFade
            sprintPoseRotation.set(
                mixSprintPose(sprintPoseRotation.x, sprintAnimRotation.x + sprintFlipFrozenRotation.x, f),
                mixSprintPose(sprintPoseRotation.y, sprintAnimRotation.y + sprintFlipFrozenRotation.y, f),
                mixSprintPose(sprintPoseRotation.z, sprintAnimRotation.z + sprintFlipFrozenRotation.z, f),
            )
        }
        if (sprintFlipArmed && sprintPosTransition.hasFlip) {
            val f = sprintPosTransition.flipFade
            sprintPoseSample.set(
                mixSprintPose(sprintPoseSample.x, sprintAnimSample.x + sprintFlipFrozenSample.x, f),
                mixSprintPose(sprintPoseSample.y, sprintAnimSample.y + sprintFlipFrozenSample.y, f),
                mixSprintPose(sprintPoseSample.z, sprintAnimSample.z + sprintFlipFrozenSample.z, f),
            )
        }
        sprintFlipPrevRotation.set(
            sprintPoseRotation.x - sprintAnimRotation.x,
            sprintPoseRotation.y - sprintAnimRotation.y,
            sprintPoseRotation.z - sprintAnimRotation.z,
        )
        sprintFlipPrevSample.set(
            sprintPoseSample.x - sprintAnimSample.x,
            sprintPoseSample.y - sprintAnimSample.y,
            sprintPoseSample.z - sprintAnimSample.z,
        )

        val zoomDamp = (1 - 0.5 * zoomTime).toFloat()
        val sprintPosFade = (if (posFromClip) 1f else sprintPosWeight.toFloat()) * i
        val sprintRotFade =
            if (rotFromClip) i * zoomDamp else sprintRotWeight.toFloat() * i * zoomDamp

        // 自定义偏移按权重淡：过渡期间 [sprintPosFade] 是 1（姿势在片段里），照它乘会在起跑那一帧整块挪过去
        val sprintCustomFade = (sprintPosWeight * i).toFloat()
        val sprintPosX = sprintPoseSample.x * sprintPosFade + customX * sprintCustomFade
        val sprintPosY = sprintPoseSample.y * sprintPosFade + customY * sprintCustomFade
        val sprintPosZ = sprintPoseSample.z * sprintPosFade + customZ * sprintCustomFade

        val sprintRotX = sprintPoseRotation.x * sprintRotFade
        val sprintRotY = sprintPoseRotation.y * sprintRotFade
        val sprintRotZ = sprintPoseRotation.z * sprintRotFade

        val drawAnimT = GunDrawAnimation.timeAt(drawTime)
        GunDrawAnimation.rotationAt(drawAnimT, drawAnimRotation)
        GunDrawAnimation.positionAt(drawAnimT, drawAnimPosition)

        val gunPosX =
            (walkPosX + sprintPosX + 9.3f * movePosHorizon - 0.5 * turnRot[1]).toFloat() * (1 - 0.5 * zoomTime).toFloat()
        val gunPosY =
            (walkPosY + sprintPosY - 2f * velocityY).toFloat() * (1 - 0.5 * zoomTime).toFloat()
        val gunPosZ = (walkPosZ + sprintPosZ) * (1 - 1 * zoomTime).toFloat()
        val gunRotX =
            ((walkRotX - 0.15f * velocityY) * (1 - 0.5 * zoomTime) + Mth.DEG_TO_RAD * turnRot[0]).toFloat()
        val gunRotY =
            (walkRotY * (1 - 0.75 * zoomTime) + Mth.DEG_TO_RAD * turnRot[1]).toFloat()
        val gunRotZ =
            ((walkRotZ + moveRotZ + 2.7f * movePosHorizon) * (1 - 0.5 * zoomTime) + Mth.DEG_TO_RAD * turnRot[2]).toFloat()

        poseStack.translate(
            -(gunPosX + drawAnimPosition.x) / 16,
            (gunPosY + drawAnimPosition.y) / 16,
            (gunPosZ + drawAnimPosition.z) / 16
        )

        poseStack.mulPose(Quaternionf().rotateZYX(drawAnimRotation.z, drawAnimRotation.y, drawAnimRotation.x))
        poseStack.mulPose(Quaternionf().rotateZYX(sprintRotZ, sprintRotY, sprintRotX))
        poseStack.mulPose(Axis.XP.rotation(gunRotX))
        poseStack.mulPose(Axis.YP.rotation(gunRotY))
        poseStack.mulPose(Axis.ZP.rotation(gunRotZ))
    }

    private fun handleWeaponZoom(entity: LivingEntity) {
        val player = entity as? Player ?: return
        val stack = ActiveGun.stackOf(player)
        val data = GunData.from(stack)
        val times = getDelta()

        val handling = ActiveGun.handlingData(player) ?: data
        val weight = handling.item.getHandlingCustomWeight(handling)
        val duration = handling.get(GunProp.ZOOM_TIME).coerceAtLeast(1) + 0.4 * weight
        val stepIn = times / duration
        val stepOut = times / (duration * 0.75f)
        val vehicle = player.vehicle

        if (zoom
            && !(vehicle is VehicleEntity && vehicle.banHand(player))
            && !notInGame
            && drawTime < 0.01
            && !isEditing
            && !(data.reloading() && !data.get(GunProp.ZOOM_RELOAD))
        ) {
            if (fireCooldown <= 10) {
                zoomTime = (zoomTime + stepIn).coerceIn(0.0, 1.0)
            }
        } else {
            zoomTime = (zoomTime - stepOut).coerceIn(0.0, 1.0)
        }

        if (zoomTime > 0.8) {
            noSprintTicks = 5f
        }
    }

    private fun handleWeaponBipodView(entity: LivingEntity) {
        val player = entity as? Player ?: return
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return
        val data = GunData.from(stack)

        val deployed = !isEditing && (
                DeployedWeaponHandler.isDeployed(player) ||
                        (isProne(player) && (data.attachment.hasBipod() || item.hasBipod(data)))
                )
        val step = bipodViewStep()

        bipodViewTime = if (deployed) {
            (bipodViewTime + step).coerceAtMost(1.0)
        } else {
            (bipodViewTime - step).coerceAtLeast(0.0)
        }
    }

    private fun handleWeaponFire(event: ViewportEvent.ComputeCameraAngles, entity: LivingEntity) {
        val times = (1.25f * customAnimSpeed * mc.deltaFrameTime.coerceAtMost(0.48f)).toFloat()
        val stack = ActiveGun.stackOf(entity)
        val data = GunData.from(stack)
        // 充能射击的后坐逐帧消费，取开火那一帧记下的值（见 chargedRecoilX / effectiveRecoilX）
        val amplitude = 25000.0 * effectiveRecoilY(data) * effectiveRecoilX(data)

        if (fireRecoilTime > 0.0) {
            firePosTimer = 0.001
            fireRotTimer = if (fireRotTimer > 0) {
                0.12
            } else {
                0.001
            }
            fireRecoilTime -= 7 * times
            fireSpread += 0.1 * times
            firePosZ += (0.8 * firePosZ + 0.4) * (4 * Math.random() + 0.85) * times
            recoilForce += 0.5
        }

        fireSpread = (fireSpread - 0.1 * (fireSpread.pow(2) * times)).coerceIn(0.0, 2.0)
        firePosZ = (firePosZ - 0.7 * (firePosZ.pow(2) * times)).coerceIn(0.0, 2.5)
        firePosZ *= 0.99

        if (0.0 < firePosTimer) {
            firePosTimer += 0.16 * times
        }
        if (0.0 < fireRotTimer) {
            fireRotTimer += 0.24 * times
        }

        if (firePosTimer >= 2.0) {
            firePosTimer = 0.0
        }
        if (fireRotTimer >= 3.0) {
            fireRotTimer = 0.0
        }

        // 副武器枪口焰：只推进计时（阈值与 fireRotTimer 一致），**不带任何枪身后坐**
        if (0.0 < subWeaponFireRotTimer) {
            subWeaponFireRotTimer += 0.24 * times
            if (subWeaponFireRotTimer >= 3.0) {
                subWeaponFireRotTimer = 0.0
            }
        }

        // 副武器的**镜头**后坐相位：与 `firePosTimer` 同一形状（+0.16/tick、2.0 归零），
        // 但它只喂下面那个 `shake` 与 `handleGunRecoil` 的抬枪 —— 枪身位形与拉栓仍属
        // `fire_sub_weapon` 动画（见 `subWeaponRecoilTimer` 的 KDoc）
        if (0.0 < subWeaponRecoilTimer) {
            subWeaponRecoilTimer += 0.16 * times
            if (subWeaponRecoilTimer >= 2.0) {
                subWeaponRecoilTimer = 0.0
            }
        }

        boltMove = if (firePosTimer > 0 && firePosTimer <= 0.5) {
            1.2 * Mth.sin(2 * Mth.PI * firePosTimer.toFloat()).toDouble()
        } else {
            0.0
        }

        if (boltMove > 1) {
            boltMove = 1.0
        }

        if (entity is Player && entity.isSpectator) return

        // 镜头后坐的两个相位**二选一**（同一时刻最多一个 > 0，开火时见 handleClientShoot）：
        // 主武器用 `firePosTimer`，副武器用 `subWeaponRecoilTimer`。
        // ⚠ 副武器那一发以前读的是 `firePosTimer` —— 它恒为 0，而 `decayingOscillation` 在
        // `elapsedTime == 0` 处**恰好**是 `sin(0) == 0`，于是整项，连同里面的 `amplitude`
        // （`25000 · RECOIL_X · RECOIL_Y`），永远是 0：`RecoilX` 一个字节都读不到。
        val recoilPhase = if (firePosTimer > 0.0) firePosTimer else subWeaponRecoilTimer

        var shake = (
                MathTool.decayingOscillation(
                    0.6f,
                    2f,
                    2f,
                    recoilPhase.toFloat()
                ) * (1 + amplitude) * (DisplayConfig.WEAPON_SCREEN_SHAKE.get() / 100.0).toFloat()
                )

        if (recoilY > 0) {
            shake = -shake
        }

        lerpShake = Mth.lerp(event.partialTick * 0.5, lerpShake, shake)

        cameraRot[2] = lerpShake
    }

    @JvmStatic
    fun handleShootAnimation(
        poseStack: PoseStack,
        x: Float,
        y: Float,
        z: Float,
        rotX: Float,
        rotY: Float,
        rotZ: Float,
        zoomMultiply: Float,
        customSpeed: Float
    ) {
        val player = localPlayer ?: return
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return

        customAnimSpeed = customSpeed.toDouble()

        val data = GunData.from(stack)

        val pose =
            if (player.isShiftKeyDown && player.bbHeight >= 1 && !isProne(player)) {
                0.85f
            } else if (isProne(player)) {
                if (data.attachment.hasBipod() || item.hasBipod(data)) {
                    0.5f
                } else {
                    0.75f
                }
            } else {
                1f
            }

        var zoomMultiply = zoomMultiply
        zoomMultiply = zoomMultiply.coerceIn(0f, 1f)

        // 开镜抑制走瞄准曲线，和枪的姿态收敛（GeoGunRenderer 里那一组 rotationScale/positionScale）同一条
        val zt = aimingProgress(zoomTime)

        val zoom = (1 - (1 - zoomMultiply) * zt) * pose

        val gunPosX = zoom * x * (recoilHorizon * (0.5f * firePosZ)).toFloat()
        val gunPosY =
            zoom * y * ((getBoneMoveY(firePosTimer.toFloat()) * 0.1 + 0.07f * firePosZ) * (1 - 0.25 * zt)).toFloat()
        val gunPosZ =
            zoom * z * (getBoneMoveZ(firePosTimer.toFloat()) * 0.03 + 1.1f * firePosZ).toFloat() * (1 - 0.75 * zt).toFloat()

        val gunRotX =
            zoom * rotX * (-getBoneRotX(fireRotTimer.toFloat()) * Mth.DEG_TO_RAD * 0.5f + 0.01f * firePosZ).toFloat() * (1 - 0.85 * zt).toFloat()
        val gunRotY =
            (3 * zoom * rotY * getBoneRotY(fireRotTimer.toFloat()) * Mth.DEG_TO_RAD * recoilHorizon * (1 - 0.3 * zt)).toFloat()
        val gunRotZ =
            (2 * zoom * rotZ * getBoneRotZ(fireRotTimer.toFloat()) * Mth.DEG_TO_RAD * recoilHorizon * (1 - 0.5 * zt)).toFloat()

        poseStack.mulPose(Axis.XP.rotation(gunRotX))
        poseStack.mulPose(Axis.YP.rotation(gunRotY))
        poseStack.mulPose(Axis.ZP.rotation(gunRotZ))

        poseStack.translate(gunPosX / 16, gunPosY / 16, gunPosZ / 16)
    }

    @JvmStatic
    fun getBoneRotX(t: Float): Float {
        return when {
            t <= 0.25f -> Mth.lerp(t / (0.25F - 0F), 0F, -5.82024F)
            t <= 0.5f -> Mth.lerp((t - 0.25F) / (0.5F - 0.25F), -5.82024F, -6.38564F)
            t <= 0.75f -> Mth.lerp((t - 0.5F) / (0.75F - 0.5F), -6.38564F, -6.0138F)
            t <= 1f -> Mth.lerp((t - 0.75F) / (1F - 0.75F), -6.0138F, -3.22698F)
            t <= 1.3333f -> Mth.lerp((t - 1F) / (1.3333F - 1F), -3.22698F, -0.42425F)
            t <= 1.75f -> Mth.lerp((t - 1.3333F) / (1.75F - 1.3333F), -0.42425F, 0.23068F)
            t <= 2.0833f -> Mth.lerp((t - 1.75F) / (2.0833F - 1.75F), 0.23068F, -0.09988F)
            t <= 2.4167f -> Mth.lerp((t - 2.0833F) / (2.4167F - 2.0833F), -0.09988F, 0.04509F)
            else -> Mth.lerp((t - 2.4167F) / (3F - 2.4167F), 0.04509F, 0F)
        }
    }

    @JvmStatic
    fun getBoneRotY(t: Float): Float {
        return when {
            t <= 0.25f -> Mth.lerp(t / (0.25F - 0F), 0F, 1.33042F)
            t <= 0.5f -> Mth.lerp((t - 0.25F) / (0.5F - 0.25F), 1.33042F, -0.61289F)
            t <= 0.75f -> Mth.lerp((t - 0.5F) / (0.75F - 0.5F), -0.61289F, -0.64862F)
            t <= 1f -> Mth.lerp((t - 0.75F) / (1F - 0.75F), -0.64862F, -0.95049F)
            t <= 1.3333f -> Mth.lerp((t - 1F) / (1.3333F - 1F), -0.95049F, 0.27786F)
            t <= 1.75f -> Mth.lerp((t - 1.3333F) / (1.75F - 1.3333F), 0.27786F, -0.21405F)
            t <= 2.0833f -> Mth.lerp((t - 1.75F) / (2.0833F - 1.75F), -0.21405F, 0.076F)
            t <= 2.4167f -> Mth.lerp((t - 2.0833F) / (2.4167F - 2.0833F), 0.076F, 0.01634F)
            else -> Mth.lerp((t - 2.4167F) / (3F - 2.4167F), 0.01634F, 0F)
        }
    }

    @JvmStatic
    fun getBoneRotZ(t: Float): Float {
        return when {
            t <= 0.25f -> Mth.lerp(t / (0.25F - 0F), 0F, 5.79388F)
            t <= 0.5f -> Mth.lerp((t - 0.25F) / (0.5F - 0.25F), 5.79388F, -1.91761F)
            t <= 0.75f -> Mth.lerp((t - 0.5F) / (0.75F - 0.5F), -1.91761F, -3.1926F)
            t <= 1f -> Mth.lerp((t - 0.75F) / (1F - 0.75F), -3.1926F, 1.89646F)
            t <= 1.3333f -> Mth.lerp((t - 1F) / (1.3333F - 1F), 1.89646F, 0.43549F)
            t <= 1.75f -> Mth.lerp((t - 1.3333F) / (1.75F - 1.3333F), 0.43549F, -0.46178F)
            t <= 2.0833f -> Mth.lerp((t - 1.75F) / (2.0833F - 1.75F), -0.46178F, 0.12379F)
            t <= 2.4167f -> Mth.lerp((t - 2.0833F) / (2.4167F - 2.0833F), 0.12379F, -0.04605F)
            else -> Mth.lerp((t - 2.4167F) / (3F - 2.4167F), -0.04605F, 0F)
        }
    }

    @JvmStatic
    fun getBoneMoveY(t: Float): Float {
        return when {
            t <= 0.1667f -> Mth.lerp(t / (0.1667F - 0F), 0F, 0.25313F)
            t <= 0.3333f -> Mth.lerp((t - 0.1667F) / (0.3333F - 0.1667F), 0.25313F, 0.69563F)
            t <= 0.5f -> Mth.lerp((t - 0.3333F) / (0.5F - 0.3333F), 0.69563F, 0.54937F)
            t <= 0.6667f -> Mth.lerp((t - 0.5F) / (0.6667F - 0.5F), 0.54937F, 0.05688F)
            t <= 0.8333f -> Mth.lerp((t - 0.6667F) / (0.8333F - 0.6667F), 0.05688F, -0.17F)
            t <= 1f -> Mth.lerp((t - 0.8333F) / (1F - 0.8333F), -0.17F, -0.28F)
            t <= 1.1667f -> Mth.lerp((t - 1F) / (1.1667F - 1F), -0.28F, -0.065F)
            t <= 1.3333f -> Mth.lerp((t - 1.1667F) / (1.3333F - 1.1667F), -0.065F, 0.05F)
            t <= 1.5833f -> Mth.lerp((t - 1.3333F) / (1.5833F - 1.3333F), 0.05F, 0.03F)
            else -> Mth.lerp((t - 1.5833F) / (2F - 1.5833F), 0.03F, 0F)
        }
    }

    @JvmStatic
    fun getBoneMoveZ(t: Float): Float {
        return when {
            t <= 0.1667f -> Mth.lerp(t / (0.1667F - 0F), 0F, 5.205F)
            t <= 0.3333f -> Mth.lerp((t - 0.1667F) / (0.3333F - 0.1667F), 5.205F, 2.775F)
            t <= 0.4167f -> Mth.lerp((t - 0.3333F) / (0.4167F - 0.3333F), 2.775F, 0.66F)
            t <= 0.5833f -> Mth.lerp((t - 0.4167F) / (0.5833F - 0.4167F), 0.66F, -0.005F)
            t <= 0.75f -> Mth.lerp((t - 0.5833F) / (0.75F - 0.5833F), -0.005F, -0.485F)
            t <= 0.9167f -> Mth.lerp((t - 0.75F) / (0.9167F - 0.75F), -0.485F, -0.095F)
            t <= 1.1667f -> Mth.lerp((t - 0.9167F) / (1.1667F - 0.9167F), -0.095F, 0.06F)
            t <= 1.3333f -> Mth.lerp((t - 1.1667F) / (1.3333F - 1.1667F), 0.06F, 0.1F)
            t <= 1.5833f -> Mth.lerp((t - 1.3333F) / (1.5833F - 1.3333F), 0.1F, -0.03F)
            else -> Mth.lerp((t - 1.5833F) / (2F - 1.5833F), -0.03F, 0F)
        }
    }

    private fun handleGunRecoil() {
        val player = localPlayer ?: return
        val stack = ActiveGun.stackOf(player)
        val item = stack.item as? GunItem ?: return
        if (!GunItem.isOperable(stack)) return
        val data = GunData.from(stack)

        val times = getDelta().coerceAtMost(1.6f)

        // 后坐的**重量阻尼**按主武器（`ActiveGun.handlingData`）：后坐是打进来之后被"手里的质量"吃掉的，
        // 而手里是整把主武器加挂在它身上的副武器。至于后坐**幅度**（`RECOIL_X`）仍然是操控的枪的 —— 那一发是谁打的。
        val handling = ActiveGun.handlingData(player) ?: data
        val customWeight = handling.item.getHandlingWeight(handling)
        // 同上：抬枪是逐帧算的，充能射击要取开火时记下的 RECOIL_X
        val gunRecoilX = effectiveRecoilX(data)

        recoilHorizon = Mth.lerp(0.2 * times, recoilHorizon, 0.0) + recoilY
        recoilY = 0.0

        // 计算后坐力
        val pose =
            if (player.isShiftKeyDown && player.bbHeight >= 1 && !isProne(player)) {
                0.7f
            } else if (isProne(player)) {
                if (DeployedWeaponHandler.isDeployed(player)) {
                    DEPLOYED_RECOIL_POSE
                } else if (data.attachment.hasBipod() || item.hasBipod(data)) {
                    BIPOD_RECOIL_POSE
                } else {
                    0.5f
                }
            } else {
                1f
            }

        // 水平后坐
        val newYaw =
            player.yRot - (0.6 * recoilHorizon * pose * times * (0.5 + fireSpread) * 3.6 * (4 / (customWeight + 4))).toFloat()
        player.yRot = newYaw
        player.yRotO = player.yRot

        // 抬枪（俯仰）的相位与 `handleWeaponFire` 里的 `shake` 同源、同一条"二选一"规则：
        // 主武器是 `firePosTimer`，副武器是 `subWeaponRecoilTimer`。
        // ⚠ 副武器那一发曾经**恒不满足** `firePosTimer > 0`（它由 `fireRecoilTime` 打开，而副武器
        // 那一发 `fireRecoilTime == 0.0`），于是 `RECOIL_X` 整项都是死代码 —— 只剩下面那条水平偏
        // 还在消费 `RECOIL_Y`。（第二项里的 `recoilForce` 对副武器仍是 0：它的 `+= 0.5` 同样挂在
        // `fireRecoilTime` 上；副武器开火的 `RecoilX` 在 0.002 这一档，这一项本就只有 ~0.004°。）
        val recoilPhase = if (firePosTimer > 0.0) firePosTimer else subWeaponRecoilTimer

        if (recoilPhase > 0.0) {
            var rotateX =
                (70 * pose * gunRecoilX * sin(recoilPhase * PI * 2) * (2.2 - recoilPhase) * 4.8 * (4 / (customWeight + 4)) + recoilForce * recoilForce * gunRecoilX * pose * 4.8 * (4 / (customWeight + 4))).toFloat() * times

            if (rotateX < 0) {
                rotateX *= 1.8f
            }

            player.xRot -= rotateX
            player.xRotO = player.xRot
        }
    }

    private fun handleShockCamera(event: ViewportEvent.ComputeCameraAngles, entity: LivingEntity) {
        val player = entity as? Player ?: return
        if (player.isSpectator) return

        if (entity.hasEffect(ModMobEffects.SHOCK) && mc.options.cameraType == CameraType.FIRST_PERSON) {
            val shakeStrength = DisplayConfig.SHOCK_SCREEN_SHAKE.get().toFloat() / 100.0f
            if (shakeStrength <= 0.0f) return
            event.yaw = mc.gameRenderer.mainCamera.yRot +
                    Mth.nextDouble(RandomSource.create(), -3.0, 3.0).toFloat() * shakeStrength
            event.pitch = mc.gameRenderer.mainCamera.xRot +
                    Mth.nextDouble(RandomSource.create(), -3.0, 3.0).toFloat() * shakeStrength
        }
    }

    @JvmStatic
    fun handleReloadShake(boneRotX: Double, boneRotY: Double, boneRotZ: Double) {
        val player = localPlayer ?: return
        if (player.isSpectator) return

        val shakeStrength = DisplayConfig.WEAPON_SCREEN_SHAKE.get().toFloat() / 100.0f
        if (shakeStrength <= 0.0f) return

        cameraRot[0] = -boneRotX * shakeStrength
        cameraRot[1] = -boneRotY * shakeStrength
        cameraRot[2] = -boneRotZ * shakeStrength
    }

    private fun handlePlayerCamera(event: ViewportEvent.ComputeCameraAngles) {
        val yaw = event.yaw
        val pitch = event.pitch
        val roll = event.roll
        val times = getDelta().coerceAtMost(0.8f)
        val player = localPlayer

        if (GLFW.glfwGetKey(mc.window.window, GLFW.GLFW_KEY_RIGHT) == GLFW.GLFW_PRESS) {
            cameraLocation = (cameraLocation - 0.05 * getDelta()).coerceIn(-0.6, 0.6)
        }

        if (GLFW.glfwGetKey(mc.window.window, GLFW.GLFW_KEY_LEFT) == GLFW.GLFW_PRESS) {
            cameraLocation = (cameraLocation + 0.05 * getDelta()).coerceIn(-0.6, 0.6)
        }

        if (player == null) return

        val lookingEntity = SeekTool.seekEntity(player, 520.0, 5.0)
        val range: Double =
            if (lookingEntity != null) {
                player.distanceTo(lookingEntity).coerceAtLeast(0.01f).toDouble()
            } else {
                player.position().distanceTo(
                    (Vec3.atLowerCornerOf(
                        player.level().clip(
                            ClipContext(
                                player.eyePosition,
                                player.eyePosition.add(player.lookAngle.scale(520.0)),
                                ClipContext.Block.OUTLINE,
                                ClipContext.Fluid.NONE,
                                player
                            )
                        ).blockPos
                    ))
                ).coerceAtLeast(0.01)
            }

        lookDistance = Mth.lerp(0.2 * times, lookDistance, range)

        val angle =
            if (lookDistance != 0.0 && cameraLocation != 0.0) {
                atan(abs(cameraLocation) / (lookDistance + 2.9)) * Mth.RAD_TO_DEG
            } else {
                0.0
            }

        event.pitch = (pitch + cameraRot[0] + 3 * velocityY).toFloat()
        if (mc.options.cameraType == CameraType.THIRD_PERSON_BACK) {
            event.yaw =
                (yaw + cameraRot[1] - angle * zoomTime).toFloat()
        } else {
            event.yaw =
                (yaw + cameraRot[1]).toFloat()
        }

        cameraRoll =
            (roll + cameraRot[2]).toFloat()
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun captureFov(event: ViewportEvent.ComputeFov) {
        if (event.usedConfiguredFov()) {
            fov = event.fov
        } else {
            handFov = event.fov
        }
    }

    @SubscribeEvent
    fun onFovUpdate(event: ViewportEvent.ComputeFov) {
        val player = localPlayer ?: return
        val times = getDelta().coerceAtMost(1.6f)

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.banHand(player) && zoomVehicle) {
            event.fov /= nacelleWeapon(player)?.nacelleMagnification() ?: vehicle.getDefaultZoom(player)
            currentFov = event.fov
            return
        }

        // 当前操控的枪（部署中的副武器也算）—— 准心的抑制规则对两者一致
        val stack = ActiveGun.stackOf(player)

        val factor: Double =
            if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get())
                && mc.options.cameraType == CameraType.FIRST_PERSON
            ) {
                4.0 + artilleryIndicatorCustomZoom
            } else {
                1.0
            }

        artilleryIndicatorZoom = Mth.lerp(0.3 * times, artilleryIndicatorZoom, factor)

        event.fov /= artilleryIndicatorZoom

        if (GunItem.isOperable(stack)) {
            if (!event.usedConfiguredFov()) {
                lastX = player.xRot
                lastY = player.yRot
                return
            }

            val p = aimingProgress(zoomTime).toDouble()

            val data = GunData.from(stack)
            val hostGun = ActiveGun.mainGun(player)
            val zoomData =
                if (ActiveGun.isSubWeapon(data) && hostGun != null && !GeoGunRenderer.subWeaponHasOwnAimPose(hostGun)) {
                    hostGun
                } else {
                    data
                }

            val baseZoom = zoomData.zoom()
            val movingZoom = zoomData.movingZoom()

            this.movingZoom = if (movingZoom != null && !player.isShiftKeyDown) Mth.lerp(
                0.1 * times,
                this.movingZoom,
                if (isMoving() || abs(turnRot[1]) > 0.1 || abs(turnRot[0]) > 0.1) movingZoom else baseZoom
            ) else baseZoom
            customZoom = Mth.lerp(0.6 * times, customZoom, this.movingZoom + if (breath) 0.75 else 0.0)

            if (mc.options.cameraType.isFirstPerson) {
                val zoom = 1 + p * (customZoom - 1)
                event.fov /= if (GeoGunRenderer.usesLensZoomSplit(zoomData)) lensZoomWorldScale(zoom) else zoom
            } else if (mc.options.cameraType == CameraType.THIRD_PERSON_BACK)
                event.fov /= (1 + p * 0.01)
            currentFov = event.fov

            if (zoom && !notInGame && drawTime < 0.01 && !isEditing && !player.isShiftKeyDown &&
                data.get(GunProp.AUTO_AIM)
            ) {
                val range = data.get(GunProp.AUTO_AIM_RANGE)
                if (lockedEntity?.isAlive != true) {
                    lockedEntity = if (data.get(GunProp.PROJECTILE_PENETRATING)) {
                        SeekTool.seekEntityThroughWall(player, range, 16 / customZoom)
                    } else {
                        SeekTool.seekLivingEntity(player, range, 16 / customZoom)
                    }
                }
                val target = lockedEntity
                if (target != null && target.isAlive) {
                    if (player.distanceTo(target) > range) {
                        lockedEntity = null
                    } else {
                        val partialTick = event.partialTick.toFloat()
                        val hasGravity = data.perk.getLevel(ModPerks.MICRO_MISSILE) <= 0
                        val toVec = RangeTool.calculateFiringSolution(
                            player.getEyePosition(partialTick),
                            target.getEyePosition(partialTick),
                            VehiclePhysics.worldMotion(target).scale(0.5),
                            data.get(GunProp.VELOCITY),
                            if (hasGravity) data.get(GunProp.GRAVITY) else 0.0
                        )
                        look(player, toVec)
                    }
                }
            } else {
                lockedEntity = null
            }


            lastX = player.xRot
            lastY = player.yRot
        }
    }

    fun look(player: Player, target: Vec3) {
        val d0 = target.x
        val d1 = target.y
        val d2 = target.z
        val d3 = sqrt(d0 * d0 + d2 * d2)

        val fromX = lastX
        val fromY = Mth.wrapDegrees(lastY)
        val toX = Mth.wrapDegrees(-(Mth.atan2(d1, d3) * 57.2957763671875)).toFloat()
        val toY = Mth.wrapDegrees((Mth.atan2(d2, d0) * 57.2957763671875) - 90F).toFloat()

        val diffY = Mth.wrapDegrees(toY - fromY)
        val finalY = Mth.wrapDegrees(fromY + diffY * 0.2F)

        player.xRot = Mth.wrapDegrees(Mth.lerp(0.2F, fromX, toX))
        player.yRot = Mth.wrapDegrees(finalY)
    }

    @SubscribeEvent
    fun setPlayerInvisible(event: RenderPlayerEvent.Pre) {
        val otherPlayer = event.entity
        val vehicle = otherPlayer.vehicle
        if (vehicle is VehicleEntity && vehicle.hidePassenger(otherPlayer)) {
            event.isCanceled = true
        }
    }

    @SubscribeEvent
    fun handleRenderCrossHair(event: RenderGuiLayerEvent.Pre) {
        if (event.name != VanillaGuiLayers.CROSSHAIR) return
        val player = localPlayer ?: return

        // When combat HUD is hidden by server, suppress vanilla crosshair in ALL views
        if (MiscConfig.HIDE_COMBAT_HUD.get()) {
            // 当前操控的枪（部署中的副武器也算）：它有自己的准心，原版准心要收掉
            val held = ActiveGun.stackOf(player)
            if (GunItem.isOperable(held)) {
                event.isCanceled = true
                return
            }
            val vehicle = player.vehicle
            if (vehicle is VehicleEntity && vehicle.hasWeapon(vehicle.getSeatIndex(player))) {
                event.isCanceled = true
                return
            }
        }

        if (!mc.options.cameraType.isFirstPerson) return

        if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
            event.isCanceled = true
        }

        val stack = ActiveGun.stackOf(player)
        // 主手拿着枪、或副武器被切了出来：都收掉原版准心
        if (GunItem.isOperable(stack)) {
            event.isCanceled = true
        }

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.hasWeapon(vehicle.getSeatIndex(player))) {
            event.isCanceled = true
        }

        if (vehicle is VehicleEntity && vehicle.banHand(player)) {
            event.isCanceled = true
        }
    }

    /** 载具 HUD 显示时隐藏原版状态条，只有禁用手持物品的座位才隐藏快捷栏 */
    @SubscribeEvent
    fun handleVehicleHud(event: RenderGuiLayerEvent.Pre) {
        val player = localPlayer ?: return
        val vehicle = player.vehicle as? VehicleEntity ?: return
        when (event.name) {
            VanillaGuiLayers.HOTBAR -> if (vehicle.banHand(player)) event.isCanceled = true
            VanillaGuiLayers.PLAYER_HEALTH,
            VanillaGuiLayers.FOOD_LEVEL,
            VanillaGuiLayers.EXPERIENCE_BAR -> if (VehicleHudOverlay.shouldRender()) event.isCanceled = true
        }
    }

    fun resetGunStatus() {
        drawTime = 1.0
        zoom = false
        resetGunTransientState()
    }

    fun resetFireInput() {
        pendingFireInput.reset()
        clientTimer.stop()
        holdingFireKeyTicks = 0
        holdingFireKeyTicks0 = 0f
        burstFireAmount = 0
        chargeActive = false
        chargeArmed = false
        chargeProgress = 0.0
        chargePower = 0.0
    }

    fun resetLocalShotState() {
        resetFireInput()
        holdingFireKey = false
        fireRecoilTime = 0.0
        firePosTimer = 0.0
        fireRotTimer = 0.0
        subWeaponFireRotTimer = 0.0
        subWeaponRecoilTimer = 0.0
        boltMove = 0.0
        firePosZ = 0.0
        fireSpread = 0.0
        chargedRecoilX = null
        chargedRecoilY = null
        ClientRenderHandler.bulletRenderOffset = null
        ClientRenderHandler.muzzleDirection = null
    }

    /**
     * 只清"上一把枪残留的运行时状态"
     */
    fun resetGunTransientState() {
        resetFireInput()
        fireCooldown = 0.0
        ClickEventHandler.switchZoom = false
        noSprintTicks = 10f
        seekingTime = 0
        lockOn = false
        lockingEntity = null
        seekingEntity = null
        lockingPos = null
        isEditing = false
        // 切枪时清掉上一把枪累积的自定义 rpm，避免加成串到新枪上
        customRpm = 0
        editingAttachmentType = -1
        editFocusOffset.set(0f, 0f, 0f)
        editFocusYaw = 0f
        editFocusPitch = 0f
        editFocusReturnTime = 0f
        zoomTime = 0.0
    }

    @Suppress("DEPRECATION")
    fun resetUseActionStatus() {
        GunChargeHandler.reset()

        // YSM联动保留字段，不要删除：旧版切枪时会把刺雷的 draw 窗口重置成 30 tick
        lungeSprint = 0
        lungeDraw = 30
        lungeAttack = 0
        ysmLungeAttacking = false
    }

    private fun handleWeaponDraw(entity: LivingEntity) {
        val times = getDelta()
        val handling = ActiveGun.handlingData(entity) ?: return
        val duration = handling.item.handlingDrawDuration(handling)
        val decay = ln(100.0) / duration
        drawTime = (drawTime - decay * times * drawTime).coerceAtLeast(0.0)
    }

    fun aimAtVillager(player: Player) {
        if (aimVillagerCountdown > 0) return

        if (zoom) {
            val entity = OverlayTraceHandler.playerReachEntity as? AbstractVillager ?: return
            val entities = SeekTool.seekLivingEntities(entity, 16.0, 120.0)
            for (e in entities) {
                if (e == player) {
                    sendPacketToServer(AimVillagerMessage(entity.id))
                    aimVillagerCountdown = 80
                }
            }
        }
    }

    /**
     * 能否开启改枪GUI，只有在当前没有待发射的子弹，且物品为武器，主手持有的情况下才能开启
     *
     * @param stack 待改装武器
     * @param hand  持有武器的手
     * @return 能否成功打开GUI
     */
    @JvmStatic
    fun canOpenEditScreen(stack: ItemStack, hand: InteractionHand?): Boolean {
        // 手持副武器时按普通物品处理
        return burstFireAmount == 0 && GunItem.isHeldWeapon(stack) && hand == InteractionHand.MAIN_HAND
    }

    @JvmStatic
    fun onOpenEditScreen() {
        val player = localPlayer ?: return
        isEditing = true
        swayX = 0.0
        swayY = 0.0
        editingAttachmentType = -1
        holdingFireKey = false
        player.playSound(ModSounds.EDIT_MODE.get(), 1f, 1f)
    }

    @JvmStatic
    fun onCloseEditScreen() {
        isEditing = false
        editingAttachmentType = -1
        editFocusReturnTime = 0f
    }

    @JvmStatic
    fun editModelShake() {
        velocityY = 0.2
    }

    @JvmStatic
    fun stopSoundEvent(location: ResourceLocation, source: SoundSource) {
        mc.soundManager.stop(location, source)
    }

    @JvmStatic
    fun stopVehicleSeekSound(player: Player?) {
        if (player == null) return
        val vehicle = player.vehicle
        if (vehicle is VehicleEntity) {
            val gunData = vehicle.getGunData(player) ?: return
            val location = gunData.get(GunProp.SOUND_INFO).locking.location
            stopSoundEvent(location, SoundSource.PLAYERS)
        }
    }

    @JvmStatic
    fun stopWeaponSeekSound(player: Player?) {
        if (player == null) return
        // 当前操控的枪：切换主/副武器时要停掉的是**正在操作那把**的锁定音
        val stack = ActiveGun.stackOf(player)
        if (GunItem.isOperable(stack)) {
            val gunData = GunData.from(stack)
            val location = gunData.get(GunProp.SOUND_INFO).locking.location
            stopSoundEvent(location, SoundSource.PLAYERS)
        }
    }

    @JvmStatic
    fun stopVehicleReloadSound(player: Player?) {
        if (player == null) return
        val vehicle = player.vehicle
        if (vehicle is VehicleEntity) {
            val gunData = vehicle.getGunData(player) ?: return
            val location = gunData.get(GunProp.SOUND_INFO).vehicleReload.location
            stopSoundEvent(location, SoundSource.PLAYERS)
        }
    }

    @SubscribeEvent
    fun onRenderNameTag(event: RenderNameTagEvent) {
        val entity = event.entity as? Player ?: return
        val self = localPlayer ?: return
        if (self == entity) return
        if (self.vehicle !is VehicleEntity) return
        if (self.isPassengerOfSameVehicle(entity)) {
            event.setCanRender(TriState.FALSE)
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    fun onPlayerLoggedIn(event: PlayerEvent.PlayerLoggedInEvent) {
        if (!DisplayConfig.ENABLE_VERSION_CHECK_WARNING.get()) return
        val player = event.entity ?: return
        if (ModVersionEventHandler.currentVersion == null || ModVersionEventHandler.previousVersion == null) return

        player.displayClientMessage(
            Component.translatable(
                "tips.superbwarfare.vehicle_reset_kit_1",
                Component.literal("" + ModVersionEventHandler.previousVersion).withStyle(ChatFormatting.YELLOW),
                Component.literal("" + ModVersionEventHandler.currentVersion).withStyle(ChatFormatting.YELLOW)
            )
                .withStyle(ChatFormatting.RED), false
        )
        player.displayClientMessage(
            Component.translatable(
                "tips.superbwarfare.vehicle_reset_kit_2",
                Component.literal("[").append(ModItems.VEHICLE_RESET_KIT.get().defaultInstance.hoverName)
                    .append("]").withStyle(ChatFormatting.GREEN)
            ), false
        )
        player.displayClientMessage(
            Component.translatable("tips.superbwarfare.vehicle_reset_kit_3")
                .withStyle(ChatFormatting.AQUA).withStyle(ChatFormatting.UNDERLINE), false
        )
    }

    @SubscribeEvent
    fun onClientVehicleFire(event: ClientVehicleFireEvent) {
        val shooter = event.shooter
        val vehicle = event.vehicle
        val index = event.index

        VehicleLightingHandler.onVehicleFire(event)

        val name = event.weaponName
            ?: vehicle.getGunName(vehicle.getSeatIndex(shooter))
            ?: return
        // 枪口火光与开火动画彼此独立：动画实例缺失时也应该有火光。
        VehicleMuzzleFlash.recordShot(vehicle, name, index)
        vehicle.getAnimationInstance()?.fire(name.camelToSnake(), index, event.animationName)
    }

    @SubscribeEvent
    fun onClientGunFire(event: ClientGunFireEvent) {
        val instance =
            FirstPersonRenderHandler.getActiveAnimationInstance(event.hand) as? GeoGunAnimationInstance ?: return

        val subWeaponInfo = subWeaponInfoOf(event.stack)
        instance.triggerFire(
            event.stack,
            subWeaponInfo?.fireAnimationCandidates() ?: emptyList(),
            subWeaponInfo?.hasExplicitFireAnimation == true,
            shootAnimationOf(event.stack),
        )
    }

    /**
     * 本发要改用哪支开火动画（`GunProp.SHOOT_ANIMATION`），没写时返回 `null`
     */
    private fun shootAnimationOf(stack: ItemStack): String? {
        if (stack.isEmpty) return null
        return GunData.from(stack).get(GunProp.SHOOT_ANIMATION)
    }

    /** 这个栈是副武器物品时返回它自己的配件定义（含 `SubWeaponInfo`），否则 `null` */
    private fun subWeaponInfoOf(stack: ItemStack): SubWeaponInfo? {
        if (stack.item !is SubWeaponItem) return null
        val id = BuiltInRegistries.ITEM.getKey(stack.item)
        return AttachmentDefinition.from(id)?.subWeapon
    }
}
