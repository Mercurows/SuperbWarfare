package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.client.MouseMovementHandler
import com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder
import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.data.gun.ActiveGun
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleCameraUtils
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.item.gun.GunItem
import com.atsuishio.superbwarfare.network.message.send.MouseMoveMessage
import com.atsuishio.superbwarfare.network.message.send.TurretAngleMessage
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.atsuishio.superbwarfare.tools.notInGame
import com.atsuishio.superbwarfare.tools.sendPacketToServer
import net.minecraft.client.CameraType
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec2
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.ViewportEvent
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@EventBusSubscriber(Dist.CLIENT)
object ClientMouseHandler {
    var controllerMovement: Vec2 = Vec2.ZERO
    @JvmField
    var posO: Vec2 = Vec2(0f, 0f)

    @JvmField
    var posN: Vec2 = Vec2(0f, 0f)

    @JvmField
    var lerpSpeedX: Double = 0.0

    @JvmField
    var lerpSpeedY: Double = 0.0

    @JvmField
    var speedX: Double = 0.0

    @JvmField
    var speedY: Double = 0.0

    @JvmField
    var freeCameraPitch: Double = 0.0

    @JvmField
    var freeCameraYaw: Double = 0.0

    @JvmField
    var custom3pDistance: Double = 0.0

    @JvmField
    var custom3pDistanceLerp: Double = 0.0

    @JvmField
    var mouseXMoveTick: Double = 0.0

    @JvmField
    var mouseYMoveTick: Double = 0.0

    private var pendingControllerTurretYawDeg: Double = 0.0
    private var pendingControllerTurretPitchDeg: Double = 0.0

    /** 由 Controllable 相机事件在载具直接炮塔模式（含第一人称、开镜、骨骼 3P、无人机云台）下投递本 tick 角度增量。 */
    @JvmStatic
    fun recordControllerDirectLook(yawDeg: Double, pitchDeg: Double) {
        if (yawDeg.isFinite()) pendingControllerTurretYawDeg += yawDeg
        if (pitchDeg.isFinite()) pendingControllerTurretPitchDeg += pitchDeg
    }

    /** 由 Controllable 相机事件在载具自由视角下投递本 tick 角度增量（地面/水面/空中通用）。 */
    @JvmStatic
    fun recordControllerFreeLook(yawDeg: Double, pitchDeg: Double) {
        if (yawDeg.isFinite()) freeCameraYaw -= yawDeg
        if (pitchDeg.isFinite()) freeCameraPitch += pitchDeg
    }

    /** 判定当前本地玩家是否处于“由输入直接驱动载具炮塔/云台”的模式（第一人称、瞄准、骨骼 3P 或无人机）。 */
    @JvmStatic
    fun isDirectTurretControlActive(player: Player?): Boolean {
        val vehicle = player?.vehicle as? VehicleEntity ?: return false
        if (vehicle.isWreck || notInGame || ClientEventHandler.isFreeCam(player)) return false
        val seatIndex = vehicle.getSeatIndex(player)
        if (seatIndex < 0) return false
        val isStandardDrone = vehicle.computed().engineType == EngineType.DRONE
        val directMode = isStandardDrone ||
            mc.options.cameraType == CameraType.FIRST_PERSON ||
            ClientEventHandler.zoomVehicle ||
            vehicle.seatHasThirdPersonBone(seatIndex)
        if (!directMode) return false
        val pilot = seatIndex == 0 && !vehicle.isDroneEngine && vehicle.isAerialVehicle && !vehicle.pilotCanControlTurrets
        val canUseTurrets = !pilot || ClientEventHandler.isNacelleControl(player)
        if (!canUseTurrets) return false
        return vehicle.controlledTurretIds(seatIndex).any { vehicle.turretRuntime(it) != null }
    }


    internal fun manualMouseGain(helicopter: Boolean): Double =
        (if (helicopter) 0.16 else 0.24) * ControlConfig.MOUSE_SENSITIVITY.get() / 100.0

    @SubscribeEvent
    fun handleClientTickStart(event: ClientTickEvent.Pre) {
        val player = localPlayer ?: return
        this.accumulateDirectTurretInput(player)
    }

    fun sampleMouse() {
        val player = localPlayer ?: return
        val controllerMove = controllerMovement
        controllerMovement = Vec2.ZERO

        posO = posN
        posN = MouseMovementHandler.getMousePos()
        val speed = 256f
        val moveSpeedX = Mth.clamp(posN.x - posO.x, -speed, speed)
        val moveSpeedY = Mth.clamp(posN.y - posO.y, -speed, speed)

        if (!notInGame) {
            // 若 Controllable 的 UPDATE_CAMERA 在 ClientTickEvent.START 中晚于 handleClientTickStart 触发，
            // 在广播 TurretAngleMessage 前同步消费本 tick 的手柄直控输入，做到零 tick 延迟。
            consumeControllerDirectTurretInput(player)
            val directVehicle = player.vehicle as? VehicleEntity
            if (directVehicle != null) {
                val seatIndex = directVehicle.getSeatIndex(player)
                val pilot = !directVehicle.isDroneEngine && seatIndex == 0 && directVehicle.isAerialVehicle &&
                        !directVehicle.pilotCanControlTurrets
                val nacelleControl = ClientEventHandler.isNacelleControl(player)
                val canUseTurrets = !pilot || nacelleControl
                val controlled = if (seatIndex >= 0 && canUseTurrets) directVehicle.controlledTurretIds(seatIndex) else emptyList()
                val freeCam = ClientEventHandler.isFreeCam(player)
                val directMode = canUseTurrets && (freeCam ||
                        mc.options.cameraType == CameraType.FIRST_PERSON ||
                        ClientEventHandler.zoomVehicle ||
                        directVehicle.seatHasThirdPersonBone(seatIndex) ||
                        directVehicle.computed().engineType == EngineType.DRONE)
                for (extra in directVehicle.turrets) {
                    if (controlled.any { it == extra.def.id }) {
                        val sendYaw = if (directMode && extra.servoTargetActive) extra.servoTargetYaw else extra.yaw
                        val sendPitch = if (directMode && extra.servoTargetActive) extra.servoTargetPitch else extra.pitch
                        val aim = if (directMode) extra.worldAimDir else null
                        sendPacketToServer(
                            TurretAngleMessage(
                                active = directMode,
                                yRot = sendYaw,
                                xRot = sendPitch,
                                turretId = extra.def.id,
                                worldAimX = aim?.x?.toFloat() ?: Float.NaN,
                                worldAimY = aim?.y?.toFloat() ?: Float.NaN,
                                worldAimZ = aim?.z?.toFloat() ?: Float.NaN,
                            )
                        )
                    }
                }
            }
        }

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.isAerialVehicle) {
            if (ClientEventHandler.isNacelleControl(player)) {
                // 吊舱模式：鼠标完全交给炮塔，飞机操控暂停且不更新 lerp，退出时不会带回积压输入
                sendPacketToServer(MouseMoveMessage(0.0, 0.0))
                return
            }
            val standardFlight = ManualAircraftControls.active(player)
            val useControllerFlight = ControlConfig.CONTROLLABLE_COMPAT.get() && ControllableCompatHolder.isControllerInUse()
            if (useControllerFlight) {
                val engineType = vehicle.computed().engineType
                val isFirstPerson = mc.options.cameraType == CameraType.FIRST_PERSON
                val freeCam = ClientEventHandler.isFreeCam(player)

                if (freeCam) {
                    // 自由视角已由 ControllableCompatHolderInner.UPDATE_CAMERA 经 recordControllerFreeLook 精确驱动，
                    // 此处清零 lerpSpeed 避免叠加双倍速度或退出自由视角时带回残余速度。
                    lerpSpeedX = 0.0
                    lerpSpeedY = 0.0
                }

                if (standardFlight) return

                // 盘旋模式下禁止操控
                if (vehicle.loiterActive && engineType == EngineType.AIRCRAFT) {
                    return
                }
                if (player != vehicle.firstPassenger || vehicle.getSeatIndex(player) != 0) return

                if (notInGame || freeCam) {
                    sendPacketToServer(MouseMoveMessage(0.0, 0.0))
                } else if (engineType == EngineType.DRONE) {
                    // 普通四旋翼无人机：左摇杆控制前后左右平移，右摇杆左右控机身偏航，右摇杆上下控稳像云台俯仰
                    val yaw = ControllableCompatHolder.shapeFlightAxis(
                        ControllableCompatHolder.rightStickX(),
                        ControllableCompatHolder.FLIGHT_AXIS_DEADZONE,
                    ) * 1.7
                    lerpSpeedX = yaw
                    lerpSpeedY = 0.0
                    sendPacketToServer(MouseMoveMessage(yaw, 0.0))
                } else if (!(isFirstPerson && engineType == EngineType.TOM6)) {
                    // 布局 A：左摇杆左右控方向舵/尾桨偏航，右摇杆上下控俯仰，机身本地坐标直发
                    val stick = ControllableCompatHolder.computeAirStickMouseSpeed(
                        ControllableCompatHolder.leftStickX(),
                        ControllableCompatHolder.rightStickY(),
                        vehicle.vehicleType == VehicleType.HELICOPTER || vehicle.isDroneEngine,
                        ControlConfig.INVERT_AIRCRAFT_CONTROL.get(),
                    )
                    lerpSpeedX = stick[0]
                    lerpSpeedY = stick[1]
                    sendPacketToServer(MouseMoveMessage(stick[0], stick[1]))
                }
                return
            }

            val y = if (ControlConfig.INVERT_AIRCRAFT_CONTROL.get()) -1 else 1
            val sensitivity = vehicle.mouseSensitivity

            speedX = sensitivity * moveSpeedX * (if (ClientEventHandler.zoomVehicle) 0.3 else 1.0)
            speedY =
                y * sensitivity * moveSpeedY * (if (ClientEventHandler.zoomVehicle) 0.4 else 1.0)

            mouseXMoveTick = Mth.lerp(0.1, mouseXMoveTick, speedX)
            mouseYMoveTick = Mth.lerp(0.1, mouseYMoveTick, speedY)

            if (vehicle.vehicleType == VehicleType.AIRPLANE) {
                lerpSpeedX = Mth.lerp((0.006 * abs(mouseXMoveTick)).coerceAtLeast(0.12), lerpSpeedX, speedX)
                lerpSpeedY = Mth.lerp((0.005 * abs(mouseYMoveTick)).coerceAtLeast(0.12), lerpSpeedY, speedY)
            } else {
                lerpSpeedX = Mth.lerp((0.0045 * abs(mouseXMoveTick)).coerceAtLeast(0.1), lerpSpeedX, speedX * 0.5)
                lerpSpeedY = Mth.lerp((0.0035 * abs(mouseYMoveTick)).coerceAtLeast(0.1), lerpSpeedY, speedY * 0.5)
            }

            if (standardFlight) return

            // 盘旋模式下禁止操控
            if (vehicle.loiterActive && vehicle.computed().engineType == EngineType.AIRCRAFT) {
                return
            }

            if (player != vehicle.firstPassenger || vehicle.getSeatIndex(player) != 0) return

            if (notInGame || ClientEventHandler.isFreeCam(player)) {
                sendPacketToServer(MouseMoveMessage(0.0, 0.0))
            } else {
                val engineType = vehicle.computed().engineType
                val isFirstPerson = mc.options.cameraType == CameraType.FIRST_PERSON
                if (isFirstPerson && engineType == EngineType.TOM6) {
                    // TOM6 在第一人称沿用玩家视线跟踪模式，不经由鼠标位移增量发包
                } else if (VehiclePhysics.managesAirRender(vehicle)) {
                    val cameraFollowsRoll = when {
                        isFirstPerson -> ControlConfig.AIRCRAFT_CAMERA_ROLL_1P.get()
                        else -> ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get()
                    }
                    // The multibody rate controller already smooths angular motion. Send this
                    // tick's displacement so a stationary mouse immediately commands zero rate.
                    val flightSensitivity = manualMouseGain(
                        vehicle.vehicleType == VehicleType.HELICOPTER || vehicle.isDroneEngine
                    )
                    lerpSpeedX = speedX * flightSensitivity
                    lerpSpeedY = speedY * flightSensitivity
                    if (cameraFollowsRoll || vehicle.isDroneEngine) {
                        val sendY = if (engineType == EngineType.DRONE) 0.0 else lerpSpeedY
                        sendPacketToServer(MouseMoveMessage(lerpSpeedX, sendY))
                    } else {
                        val rollRad = Math.toRadians(vehicle.getAttitudeRoll(1f).toDouble())
                        val c = cos(rollRad)
                        val s = sin(rollRad)
                        sendPacketToServer(
                            MouseMoveMessage(
                                c * lerpSpeedX + s * lerpSpeedY,
                                -s * lerpSpeedX + c * lerpSpeedY,
                            )
                        )
                    }
                } else {
                    // 三轴全部本体局部操控：鼠标 X/Y 直接对应本体 yaw/pitch，
                    // 不再按 roll 做欧拉万向混合（既然引擎侧也是局部轴）。
                    sendPacketToServer(MouseMoveMessage(lerpSpeedX, lerpSpeedY))
                }
            }
        }
    }

    private var directTurretLastPos: Vec2? = null
    private var directTurretVehicle: VehicleEntity? = null

    private fun accumulateDirectTurretInput(player: Player) {
        val vehicle = player.vehicle as? VehicleEntity
        // 第一人称/瞄准，或该座位有第三人称视角定位骨时，使用鼠标直接控制
        val seatIndex = vehicle?.getSeatIndex(player) ?: -1
        val isStandardDrone = vehicle != null && vehicle.computed().engineType == EngineType.DRONE
        val directMode = isStandardDrone ||
                mc.options.cameraType == CameraType.FIRST_PERSON ||
                ClientEventHandler.zoomVehicle ||
                (vehicle != null && vehicle.seatHasThirdPersonBone(seatIndex))
        val pilot = vehicle != null && seatIndex == 0 && !vehicle.isDroneEngine && vehicle.isAerialVehicle &&
                !vehicle.pilotCanControlTurrets
        val canUseTurrets = !pilot || (vehicle != null && ClientEventHandler.isNacelleControl(player))
        val controlledIds = if (vehicle != null && seatIndex >= 0 && canUseTurrets) vehicle.controlledTurretIds(seatIndex) else emptyList()
        val extraControlled = if (vehicle != null) {
            controlledIds.mapNotNull { vehicle.turretRuntime(it) }
        } else {
            emptyList()
        }
        val active = vehicle != null &&
                directMode &&
                extraControlled.isNotEmpty() &&
                !vehicle.isWreck &&
                !notInGame &&
                !ClientEventHandler.isFreeCam(player) &&
                mc.isWindowActive

        if (!active) {
            directTurretVehicle = null
            directTurretLastPos = null
            directTurretLastPitchDelta = 0.0
            pendingControllerTurretYawDeg = 0.0
            pendingControllerTurretPitchDeg = 0.0
            return
        }

        var dx = 0.0
        var dy = 0.0
        if (mc.mouseHandler.isMouseGrabbed) {
            val current = MouseMovementHandler.getMousePos()
            val last = directTurretLastPos
            directTurretLastPos = current
            if (last != null) {
                dx = Mth.clamp(current.x - last.x, -256.0f, 256.0f).toDouble()
                dy = Mth.clamp(current.y - last.y, -256.0f, 256.0f).toDouble()
            }
        } else {
            directTurretLastPos = null
        }

        val padYawRaw = pendingControllerTurretYawDeg
        val padPitchRaw = pendingControllerTurretPitchDeg
        pendingControllerTurretYawDeg = 0.0
        pendingControllerTurretPitchDeg = 0.0
        if (dx == 0.0 && dy == 0.0 && padYawRaw == 0.0 && padPitchRaw == 0.0) return

        if (isStandardDrone) {
            // 普通四旋翼无人机：鼠标/手柄上下专门驱动单轴稳像云台俯仰，绝不与机身偏航串扰。
            val dronePitchSens = (mc.options.sensitivity().get() * 0.6 + 0.2).let { s -> s * s * s * 8.0 * 0.15 }
            val droneInvert = if (mc.options.invertYMouse().get()) -1.0 else 1.0
            val dronePitchDeg = dy * dronePitchSens * droneInvert + padPitchRaw
            if (dronePitchDeg != 0.0) {
                for (turret in extraControlled) {
                    vehicle.addTurretDirectInput(turret.def.id, 0f, dronePitchDeg.toFloat())
                }
            }
            return
        }

        val baseSensitivity = mc.options.sensitivity().get() * 0.6 + 0.2
        val sensitivity = changeSensitivity(baseSensitivity)
        if (sensitivity <= 0.0) return

        val h = sensitivity * sensitivity * sensitivity * 8.0 * 0.15
        val invert = (if (mc.options.invertYMouse().get()) -1.0 else 1.0) * invertY()
        val padScale = if (baseSensitivity > 1.0e-6) (sensitivity / baseSensitivity).coerceIn(0.0, 2.0) else 1.0

        val yawDeg = dx * h + padYawRaw * padScale
        val pitchDeg = dy * h * invert + padPitchRaw * padScale * invertY()

        // 下游 applyTurretDirectInput 本身就在已含车体 roll 的 hullUp / 相机坐标系中做 3D 旋转，
        // 不再在此处叠加一层滞后 1 tick 的欧拉 roll 混合，彻底杜绝斜坡 X/Y 串扰甩动。
        for (turret in extraControlled) {
            vehicle.addTurretDirectInput(turret.def.id, yawDeg.toFloat(), pitchDeg.toFloat())
        }
    }

    /** 仅消费尚未处理的手柄直接炮塔角度增量，不触碰鼠标光标基准点。 */
    private fun consumeControllerDirectTurretInput(player: Player) {
        val padYawRaw = pendingControllerTurretYawDeg
        val padPitchRaw = pendingControllerTurretPitchDeg
        if (padYawRaw == 0.0 && padPitchRaw == 0.0) return
        pendingControllerTurretYawDeg = 0.0
        pendingControllerTurretPitchDeg = 0.0

        if (!isDirectTurretControlActive(player) || !mc.isWindowActive) return
        val vehicle = player.vehicle as? VehicleEntity ?: return
        val seatIndex = vehicle.getSeatIndex(player)
        val extraControlled = vehicle.controlledTurretIds(seatIndex).mapNotNull { vehicle.turretRuntime(it) }
        if (extraControlled.isEmpty()) return

        if (vehicle.computed().engineType == EngineType.DRONE) {
            if (padPitchRaw != 0.0) {
                for (turret in extraControlled) {
                    vehicle.addTurretDirectInput(turret.def.id, 0f, padPitchRaw.toFloat())
                }
            }
            return
        }

        val baseSensitivity = mc.options.sensitivity().get() * 0.6 + 0.2
        val sensitivity = changeSensitivity(baseSensitivity)
        if (sensitivity <= 0.0) return
        val padScale = if (baseSensitivity > 1.0e-6) (sensitivity / baseSensitivity).coerceIn(0.0, 2.0) else 1.0
        val yawDeg = padYawRaw * padScale
        val pitchDeg = padPitchRaw * padScale * invertY()
        for (turret in extraControlled) {
            vehicle.addTurretDirectInput(turret.def.id, yawDeg.toFloat(), pitchDeg.toFloat())
        }
    }

    private var directTurretLastPitchDelta = 0.0

    @Suppress("unused")
    @SubscribeEvent
    fun handleClientTick(event: ViewportEvent.ComputeCameraAngles) {
        val player = localPlayer ?: return

        if (notInGame) {
            freeCameraYaw = 0.0
            freeCameraPitch = 0.0
            return
        }

        val times = mc.deltaFrameTime

        val vehicle = player.vehicle
        val freeCam = ClientEventHandler.isFreeCam(player)
        val isDrone = vehicle is VehicleEntity && vehicle.isDroneEngine
        if (freeCam || (!isDrone && !ManualAircraftControls.active(player))) {
            freeCameraYaw -= 0.2f * times * lerpSpeedX
            freeCameraPitch += 0.15f * times * lerpSpeedY
        }

        val hover = vehicle is VehicleEntity && vehicle.vehicleType == VehicleType.HELICOPTER && vehicle.hoverMode

        if (!freeCam) {
            var s = if (mc.options.cameraType == CameraType.FIRST_PERSON) 0.6 else 0.2
            if (hover) {
                s *= 0.5
            }
            freeCameraYaw = Mth.lerp(s * times, freeCameraYaw, 0.0)
            freeCameraPitch = Mth.lerp(s * times, freeCameraPitch, 0.0)
        }

        while (freeCameraYaw > 180F) {
            freeCameraYaw -= 360
        }
        while (freeCameraYaw <= -180F) {
            freeCameraYaw += 360
        }
        while (freeCameraPitch > 180F) {
            freeCameraPitch -= 360
        }
        while (freeCameraPitch <= -180F) {
            freeCameraPitch += 360
        }

        custom3pDistanceLerp = Mth.lerp(times.toDouble(), custom3pDistanceLerp, custom3pDistance)


    }

    /**
     * 反转鼠标
     */
    @JvmStatic
    fun invertY(): Int {
        val player = localPlayer ?: return 1
        val vehicle = player.vehicle as? VehicleEntity ?: return 1

        if (vehicle.isAerialVehicle && vehicle.firstPassenger == player) {
            return if (ControlConfig.INVERT_AIRCRAFT_CONTROL.get()) -1 else 1
        }
        return 1
    }

    @JvmStatic
    fun changeSensitivity(original: Double): Double {
        val player = localPlayer ?: return original
        if (player.hasEffect(ModMobEffects.SHOCK) && !player.isSpectator) {
            return 0.0
        }

        if (player.vehicle is VehicleEntity) {
            val vehicle = player.vehicle as VehicleEntity
            val index = vehicle.getSeatIndex(player)
            if (ClientEventHandler.isFreeCam(player) &&
                VehicleCameraUtils.getThirdPersonBone(vehicle, index) != null
            ) {
                return 0.0
            }
        }

        if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get()) && mc.options.cameraType.isFirstPerson) {
            return original / (1 + 0.2 * ClientEventHandler.artilleryIndicatorZoom).coerceAtLeast(0.1)
        }

        if (ClientEventHandler.isNacelleControl(player)) {
            // 吊舱模式：座位的 aircraft 灵敏度通常配置为 0，炮塔直接控制改用原始鼠标灵敏度
            return original
        }

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.banHand(player)) {
            return vehicle.getSensitivity(
                original,
                ClientEventHandler.zoomVehicle,
                vehicle.getSeatIndex(player),
                vehicle.onGround()
            )
        }

        // 当前操控的枪（部署中的副武器也算）：开镜灵敏度读的是**正在操作那把**的数据
        val activeStack = ActiveGun.stackOf(player)
        if (GunItem.isOperable(activeStack)) {
            val data = GunData.from(activeStack)
            val customSens = data.sensitivity.get()
            val zoom = ClientEventHandler.customZoom.coerceAtLeast(1.0)

            if (!activeStack.isEmpty && mc.options.cameraType.isFirstPerson) {
                return original / (1 + (0.2 * (zoom - (0.3 * customSens)) * ClientEventHandler.zoomTime))
                    .coerceAtLeast(0.1) * (ControlConfig.MOUSE_SENSITIVITY.get() / 100f)
            }
        }

        return original
    }

//    @SubscribeEvent
//    fun handlePlayerTurn(event: CalculatePlayerTurnEvent) {
//        event.mouseSensitivity = changeSensitivity(event.mouseSensitivity)
//        Minecraft.getInstance().player?.displayClientMessage(Component.literal(event.mouseSensitivity.toString()), true)
//    }
}
