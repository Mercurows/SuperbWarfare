package com.atsuishio.superbwarfare.event

import com.atsuishio.superbwarfare.block.ShelfBlock
import com.atsuishio.superbwarfare.client.gun.GunAction
import com.atsuishio.superbwarfare.client.gun.GunActionLock
import com.atsuishio.superbwarfare.client.gun.GunChargeHandler
import com.atsuishio.superbwarfare.client.gun.MeleeClientHandler
import com.atsuishio.superbwarfare.client.lighting.FlashlightHandler
import com.atsuishio.superbwarfare.client.overlay.OverlayTraceHandler
import com.atsuishio.superbwarfare.client.overlay.ammo.AmmoBarHud
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer
import com.atsuishio.superbwarfare.client.screens.LoiterConfigScreen
import com.atsuishio.superbwarfare.client.screens.MissilePosInputScreen
import com.atsuishio.superbwarfare.client.screens.TacticalMapScreen
import com.atsuishio.superbwarfare.client.screens.WeaponEditScreen
import com.atsuishio.superbwarfare.compat.CompatHolder
import com.atsuishio.superbwarfare.compat.clothconfig.ClothConfigHelper
import com.atsuishio.superbwarfare.compat.controllable.ControllableCompatHolder
import com.atsuishio.superbwarfare.config.client.ControlConfig
import com.atsuishio.superbwarfare.config.client.ReloadConfig
import com.atsuishio.superbwarfare.config.server.MapConfig
import com.atsuishio.superbwarfare.data.attachment.AttachmentSlots
import com.atsuishio.superbwarfare.data.gun.*
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.fastrope.FastRopeEntity
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModKeyMappings
import com.atsuishio.superbwarfare.init.ModMobEffects
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.ItemScreenProvider
import com.atsuishio.superbwarfare.item.curio.TacticalTerminalItem
import com.atsuishio.superbwarfare.item.gun.GunItem
import com.atsuishio.superbwarfare.item.misc.MonitorItem
import com.atsuishio.superbwarfare.network.message.send.*
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.gun.GunResource
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.tools.*
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.ChatFormatting
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.client.event.InputEvent
import net.minecraftforge.client.settings.KeyConflictContext
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.ModList
import net.minecraftforge.fml.common.Mod
import org.lwjgl.glfw.GLFW
import top.theillusivec4.curios.api.CuriosApi

@Mod.EventBusSubscriber(
    bus = Mod.EventBusSubscriber.Bus.FORGE,
    value = [Dist.CLIENT]
)
object ClickEventHandler {
    @JvmField
    var switchZoom: Boolean = false

    private var modifierHeld = false
    private var continuousRequest = 0
    private var continuousTrigger: ContinuousFireMessage? = null
    private var pulse = 0

    fun endContinuousFire(request: Int) {
        if (continuousTrigger?.request == request) continuousTrigger = null
    }

    private fun releaseContinuous(released: Boolean = false): Boolean {
        val trigger = continuousTrigger ?: return false
        continuousTrigger = null
        val action = if (released) ContinuousFireMessage.Action.STOP else ContinuousFireMessage.Action.CANCEL
        if (mc.connection != null) sendPacketToServer(trigger.copy(action = action))
        return true
    }

    private fun updateContinuous(scroll: Int = 0) {
        val trigger = continuousTrigger ?: return
        sendPacketToServer(trigger.copy(action = ContinuousFireMessage.Action.UPDATE, modifier = modifierHeld, scroll = scroll))
    }

    /** 手柄右扳机上一 tick 是否按下（Controllable，可选依赖）。 */
    private var controllerFireDown: Boolean = false

    /** 手柄左扳机上一 tick 是否按下（Controllable，可选依赖）。 */
    private var controllerZoomDown: Boolean = false

    /**
     * 手柄下车键上一 tick 是否按下。Controllable 绑定的控制器按钮只写
     * `KeyMapping` / `ButtonBinding` 状态、不产生原生按键事件，普通下车分支收不到，必须轮询。
     */
    private var controllerDismountDown: Boolean = false

    /** 手柄切换载具武器与热成像按键上一 tick 状态。 */
    private var controllerPrevWeaponDown: Boolean = false
    private var controllerNextWeaponDown: Boolean = false
    private var controllerThermalDown: Boolean = false

    /** 右键是否按着；枪械会 cancel 掉这个按键，`KeyMapping.isDown()` 之后就不再更新了 */
    var useKeyHeld: Boolean = false
        private set

    /** 手电/激光键的长按判定阈值（tick）。 */
    private const val LIGHT_LONG_PRESS_TICKS = 9
    private var lightKeyDown = false
    private var lightPressTicks = 0
    private var lightLongFired = false
    private var mountedTrigger: VehicleMountActionMessage? = null
    private var mountedTriggerPulse = 0

    private fun isUseMouseButton(button: Int): Boolean =
        (ModKeyMappings.HOLD_ZOOM.key.type == InputConstants.Type.MOUSE
                && ModKeyMappings.HOLD_ZOOM.key.value == button) ||
                (ModKeyMappings.SWITCH_ZOOM.key.type == InputConstants.Type.MOUSE
                        && ModKeyMappings.SWITCH_ZOOM.key.value == button)

    @SubscribeEvent
    fun onButtonReleased(event: InputEvent.MouseButton.Pre) {
        if (notInGame) {
            useKeyHeld = false
            return
        }
        if (event.action != InputConstants.RELEASE) return

        val button = event.button
        if (isUseMouseButton(button)) useKeyHeld = false

        val player = localPlayer ?: return
        if (player.hasEffect(ModMobEffects.SHOCK.get())) return

        if (button == ModKeyMappings.FIRE.key.value) {
            handleWeaponFireRelease()
        }

        if (button == ModKeyMappings.HOLD_ZOOM.key.value) {
            handleWeaponUseRelease()
        } else if (button == ModKeyMappings.SWITCH_ZOOM.key.value) {
            // 切换开镜模式下松开不收镜，但蓄势重击仍要收尾
            if (switchZoom) {
                MeleeClientHandler.releaseHeavyHold(player, ActiveGun.stackOf(player))
            } else {
                handleWeaponUseRelease()
            }
        }
    }

    fun cancelFireKey(player: Player, stack: ItemStack): Boolean {
        val vehicle = player.vehicle
        // 手持副武器时按普通物品处理
        return GunItem.isHeldWeapon(stack) || stack.`is`(ModItems.MONITOR.get())
                || stack.`is`(ModItems.ARTILLERY_INDICATOR.get()) || player.hasEffect(ModMobEffects.SHOCK.get())
                || (vehicle is VehicleEntity && vehicle.banHand(player))
    }

    fun cancelZoomKey(player: Player, stack: ItemStack): Boolean {
        val vehicle = player.vehicle
        // 手持副武器时按普通物品处理
        return GunItem.isHeldWeapon(stack) ||
                (vehicle is VehicleEntity && vehicle.banHand(player) && !stack.item.isEdible)
    }

    /**
     * 鼠标左右键（以及手柄扳机）适用「开火／瞄准」的条件。
     */
    private fun canUseHandKeys(player: Player, stack: ItemStack): Boolean {
        return GunItem.isHeldWeapon(stack)
                || player.vehicle is VehicleEntity
                || stack.`is`(ModItems.MONITOR.get())
                || stack.`is`(ModItems.LUNGE_MINE.get())
                || (stack.`is`(Items.SPYGLASS) && player.isScoping && player.offhandItem.`is`(ModItems.FIRING_PARAMETERS.get()))
                || stack.`is`(ModItems.ARTILLERY_INDICATOR.get())
    }

    @SubscribeEvent
    fun onButtonPressed(event: InputEvent.MouseButton.Pre) {
        if (notInGame) {
            useKeyHeld = false
            return
        }
        if (event.action != InputConstants.PRESS) return

        if (isUseMouseButton(event.button)) useKeyHeld = true

        val player = localPlayer ?: return
        if (player.isSpectator) return

        if (player.hasEffect(ModMobEffects.SHOCK.get())) {
            event.isCanceled = true
            return
        }

        if (mc.options.keyAttack.matchesMouse(event.button) && handleShelfAttack(true)) {
            event.isCanceled = true
            return
        }

        val stack = player.mainHandItem
        val button = event.button
        if (isUseMouseButton(button) && MonitorItem.isCarrierMonitor(player, stack)) return

        val fireKey = ModKeyMappings.FIRE.key
        if (fireKey.type == InputConstants.Type.MOUSE
            && fireKey.value == button
            && cancelFireKey(player, stack)
        ) {
            event.isCanceled = true
        }

        val zoomKey = ModKeyMappings.HOLD_ZOOM.key
        if (zoomKey.type == InputConstants.Type.MOUSE
            && zoomKey.value == button
            && cancelZoomKey(player, stack)
        ) {
            event.isCanceled = true
        }

        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            if (stack.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                event.isCanceled = true
            }
            if (stack.`is`(ModItems.MONITOR.get()) && player.offhandItem.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                event.isCanceled = true
            }
        }

        if (button == ModKeyMappings.MARK.key.value) {
            if (stack.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                sendPacketToServer(SetFiringParametersMessage)
            }
        }

        // 手持副武器时按普通物品处理
        if (canUseHandKeys(player, stack)) {
            if (button == ModKeyMappings.FIRE.key.value) {
                handleWeaponFirePress(player, stack)
            }

            if (button == ModKeyMappings.HOLD_ZOOM.key.value) {
                handleWeaponUsePress(player, stack)
                switchZoom = false
            } else if (button == ModKeyMappings.SWITCH_ZOOM.key.value) {
                handleWeaponUsePress(player, stack)
                switchZoom = !modifierHeld && !switchZoom
            }
        }

        val fireModeKey = ModKeyMappings.FIRE_MODE.key
        if (fireModeKey.type == InputConstants.Type.MOUSE && button == fireModeKey.value) {
            val vehicle = player.vehicle
            if (vehicle is VehicleEntity) {
                val data = vehicle.getGunData(player)
                if (data != null && data.get(GunProp.AMMO_CONSUMER).size > 1) {
                    sendPacketToServer(EditMessage(5, add = true, isVehicle = true))
                }
            } else {
                sendPacketToServer(FireModeMessage(false))
            }
            ClientEventHandler.burstFireAmount = 0
        }
    }

    @SubscribeEvent
    fun onShelfAttack(event: InputEvent.InteractionKeyMappingTriggered) {
        if (!event.isAttack || !handleShelfAttack(false)) return
        event.isCanceled = true
        event.setSwingHand(false)
    }

    private fun handleShelfAttack(take: Boolean): Boolean {
        if (notInGame) return false
        val player = localPlayer ?: return false
        if (player.isSpectator || player.isUsingItem || player.isHandsBusy) return false
        val hit = mc.hitResult as? BlockHitResult ?: return false
        val state = player.level().getBlockState(hit.blockPos)
        if (state.block !is ShelfBlock || hit.direction != state.getValue(ShelfBlock.FACING)) return false
        val gameMode = mc.gameMode ?: return false
        gameMode.stopDestroyBlock()
        if (take) {
            gameMode.startDestroyBlock(hit.blockPos, hit.direction)
            player.swing(InteractionHand.MAIN_HAND)
        }
        return true
    }

    /**
     * 枪械交互时禁止挥舞手臂
     */
    @SubscribeEvent
    fun stopSwing(event: InputEvent.InteractionKeyMappingTriggered) {
        val player = localPlayer ?: return
        // 手持副武器时按普通物品处理
        val stack = player.getItemInHand(event.hand)
        if (GunItem.isHeldWeapon(stack)) {
            event.setSwingHand(false)
            if (event.isAttack && GunData.from(stack).get(GunProp.CAN_HARVEST)) event.isCanceled = true
        }
    }

    @SubscribeEvent
    fun onMouseScrolling(event: InputEvent.MouseScrollingEvent) {
        if (localPlayer?.vehicle is RCEntity) event.isCanceled = true
        if (handleScroll(event.scrollDelta)) event.isCanceled = true
    }

    fun handleScroll(scroll: Double, shiftDown: Boolean = Screen.hasShiftDown()): Boolean {
        val player = localPlayer ?: return false
        if (notInGame || player.hasEffect(ModMobEffects.SHOCK.get())) return false
        if (ClientEventHandler.scrollNacelle(player, scroll)) return true
        if (continuousTrigger != null && scroll != 0.0) {
            updateContinuous(if (scroll > 0) 1 else -1)
            return true
        }

        var handled = false
        val stack = player.mainHandItem
        val vehicle = player.vehicle

        // 按下自由视角键时，为载具调整相机距离
        if (vehicle is VehicleEntity && ClientEventHandler.canAdjustCameraDistance(player)) {
            ClientMouseHandler.custom3pDistance =
                (ClientMouseHandler.custom3pDistance - scroll).coerceIn(-3.0, 20.0)
            return true
        }

        // 未按下切座修饰键/shift时，为有武器的载具切换武器
        val seatModDown = if (ManualAircraftControls.active(player)) {
            ManualAircraftControls.seatModifier(player).isDown
        } else {
            shiftDown
        }
        if (!seatModDown && switchVehicleWeapon(player, scroll)) {
            handled = true
        }

        if (vehicle is RCEntity) return false

        if (GunItem.isHeldWeapon(stack) && ClientEventHandler.zoom) {
            val data = GunData.from(stack)
            if (data.canSwitchScope()) {
                sendPacketToServer(SwitchScopeMessage(scroll))
            } else if (data.canAdjustZoom()) {
                sendPacketToServer(AdjustZoomFovMessage(scroll))
            }
            handled = true
        }

        if (player.isUsingItem && player.useItem.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
            ClientEventHandler.artilleryIndicatorCustomZoom =
                (ClientEventHandler.artilleryIndicatorCustomZoom + 0.4 * scroll).coerceIn(-2.0, 6.0)
            handled = true
        }

        val looking = OverlayTraceHandler.playerReachEntity
        if (looking is MortarEntity && player.isShiftKeyDown) {
            sendPacketToServer(AdjustMortarAngleMessage(scroll))
            handled = true
        }
        return handled
    }

    fun switchVehicleWeapon(player: Player, scroll: Double): Boolean {
        val vehicle = player.vehicle
        if (vehicle !is VehicleEntity) return false
        val index = vehicle.getSeatIndex(player)
        if (!vehicle.hasWeapon(index) || !vehicle.banHand(player)) return false

        if (ClientEventHandler.switchVehicleWeaponCooldown <= 0) {
            sendPacketToServer(SwitchVehicleWeaponMessage(index, -scroll, true))
            ClientEventHandler.switchVehicleWeaponCooldown = 3
        }
        return true
    }

    @SubscribeEvent
    fun onClientTick(event: TickEvent.ClientTickEvent) {
        if (event.phase != TickEvent.Phase.END) return

        val mc = Minecraft.getInstance()
        val inactive = notInGame || mc.screen != null
        val owner = localPlayer
        FastRopeInput.tick(owner, !inactive && mc.isWindowActive)
        if (inactive || !mc.isWindowActive || owner == null || !owner.isAlive || owner.isSpectator ||
            owner.hasEffect(ModMobEffects.SHOCK.get())
        ) {
            modifierHeld = false
            releaseContinuous()
        } else if (modifierHeld || continuousTrigger != null || ClientEventHandler.zoom) {
            val gun = ActiveGun.dataOf(owner)
            if (gun?.get(GunProp.RIGHT_CLICK_ACTION) != RightClickAction.MODIFIER) {
                modifierHeld = false
            } else if (ClientEventHandler.zoom) {
                handleWeaponUseRelease()
                switchZoom = false
            }
            if (continuousTrigger != null) {
                if (gun?.usesContinuousFire() != true) releaseContinuous()
                else if (++pulse >= 5) {
                    pulse = 0
                    updateContinuous()
                }
            }
        }
        mountedTrigger?.let { trigger ->
            val player = localPlayer
            if (inactive || !mc.isWindowActive || player == null || player.vehicle?.id != trigger.vehicleId ||
                player.hasEffect(ModMobEffects.SHOCK.get())
            ) {
                releaseMountedTrigger()
            } else if (++mountedTriggerPulse >= 4) {
                mountedTriggerPulse = 0
                sendPacketToServer(trigger.copy(renew = true))
            }
        }
        val down = if (inactive) false else ModKeyMappings.TOGGLE_LIGHT.isDown

        if (down) {
            if (!lightKeyDown) {
                lightPressTicks = 0
                lightLongFired = false
            }
            lightPressTicks++
            if (!lightLongFired && lightPressTicks >= LIGHT_LONG_PRESS_TICKS) {
                if (FlashlightHandler.turnOffAllLocal()) {
                    localPlayer?.playSound(ModSounds.CANNON_ZOOM_OUT.get(), 1f, 1f)
                }
                lightLongFired = true
            }
        } else if (lightKeyDown && !lightLongFired && !inactive) {
            if (FlashlightHandler.cycleAllLocal()) {
                localPlayer?.playSound(ModSounds.CANNON_ZOOM_OUT.get(), 1f, 1f)
            }
        }

        lightKeyDown = down
        if (!down) lightLongFired = false
    }

    @JvmStatic
    fun handleScopeThermalKey(player: Player): Boolean {
        if (!ScopeThermalRenderer.isAimingThermalScope(player.mainHandItem)) return false

        ClientEventHandler.scopeThermalEnabled = !ClientEventHandler.scopeThermalEnabled
        if (ClientEventHandler.scopeThermalEnabled) {
            player.playSound(ModSounds.CANNON_ZOOM_OUT.get())
        } else {
            player.playSound(ModSounds.CANNON_ZOOM_OUT.get())
        }
        return true
    }

    @SubscribeEvent
    fun onKeyPressed(event: InputEvent.Key) {
        if (event.key < 0) return
        val player = localPlayer
        if (event.action == GLFW.GLFW_PRESS && player != null &&
            ManualAircraftControls.active(player) && ManualAircraftControls.handlesKey(event.key, event.scanCode)
        ) {
            return
        }
        val shelfAttack = event.action == InputConstants.PRESS && mc.options.keyAttack.matches(event.key, event.scanCode)
        handleKeyInput(event.action, { mapping ->
            event.key == mapping.key.value &&
                    (mapping != ModKeyMappings.CONFIG || mapping.keyModifier.isActive(KeyConflictContext.IN_GAME))
        }, shelfAttack)
    }

    fun handleKeyInput(mapping: KeyMapping, action: Int) {
        handleKeyInput(action, { it == mapping })
    }

    private fun handleKeyInput(action: Int, matchesKey: (KeyMapping) -> Boolean, shelfAttack: Boolean = false) {
        if (notInGame) return
        val player = localPlayer ?: return
        if (player.isSpectator || player.hasEffect(ModMobEffects.SHOCK.get())) return

        if (shelfAttack && handleShelfAttack(true)) return

        val stack = player.mainHandItem
        val vehicle = player.vehicle

        if (action == GLFW.GLFW_PRESS) {
            if (matchesKey(ModKeyMappings.ACTIVE_THERMAL_IMAGING)) {
                // 正在通过热融合瞄准镜瞄准时，K 开关镜内热融合效果，优先级高于护目镜/载具热成像
                if (handleScopeThermalKey(player)) return
                if (vehicle is VehicleEntity) {
                    val index = vehicle.getSeatIndex(player)
                    val seat = vehicle.computed().seats().getOrNull(index)
                    if (seat != null && seat.hasThermalImaging) {
                        ClientEventHandler.activeThermalImaging = !ClientEventHandler.activeThermalImaging
                        if (ClientEventHandler.activeThermalImaging) {
                            player.playSound(ModSounds.CANNON_ZOOM_IN.get())
                        } else {
                            player.playSound(ModSounds.CANNON_ZOOM_OUT.get())
                        }
                        return
                    }
                }

                CuriosApi.getCuriosInventory(player).ifPresent {
                    it.findFirstCurio(ModItems.THERMAL_IMAGING_GOGGLES.get()).ifPresent {
                        ClientEventHandler.activeThermalImaging = !ClientEventHandler.activeThermalImaging
                        if (ClientEventHandler.activeThermalImaging) {
                            player.playSound(ModSounds.NIGHT_VISION_ACTIVATE.get())
                        } else {
                            player.playSound(ModSounds.CANNON_ZOOM_OUT.get())
                        }
                    }
                }
            }

            if (matchesKey(ModKeyMappings.VEHICLE_LIGHTS) && vehicle is VehicleEntity &&
                vehicle.getActiveDriver() === player && vehicle.isAlive && !vehicle.isWreck &&
                VehicleResource.getDefault(vehicle).lights.isNotEmpty()
            ) {
                sendPacketToServer(ToggleVehicleLightsMessage(vehicle.id))
            }

            if (matchesKey(ModKeyMappings.FAST_ROPE) && vehicle is VehicleEntity) {
                FastRopeInput.toggle(player, vehicle)
            }

            if (matchesKey(ModKeyMappings.DISMOUNT)) {
                handleDismountPress(player)
            }

            if (matchesKey(ModKeyMappings.TOGGLE_TACTICAL_MAP) && MapConfig.ENABLE_TACTICAL_MAP.get()) {
                if (TacticalTerminalItem.isTerminalEquipped(player) && mc.screen == null) {
                    mc.setScreen(TacticalMapScreen())
                }
            }

            if (vehicle !is FastRopeEntity && matchesKey(Minecraft.getInstance().options.keyJump)) {
                handleDoubleJump(player)
                handleParachute()
            }

            if (matchesKey(ModKeyMappings.CONFIG)) {
                handleConfigScreen(player)
            }
            if (matchesKey(ModKeyMappings.RELOAD)) {
                releaseMountedTrigger()
                ClientEventHandler.burstFireAmount = 0
                ClientEventHandler.isEditing = false
                ClientEventHandler.seekingTime = 0
                ClientEventHandler.lockOn = false
                ClientEventHandler.lockingEntity = null
                ClientEventHandler.seekingEntity = null
                ClientEventHandler.lockingPos = null
                sendPacketToServer(ReloadMessage)
            }
            if (matchesKey(ModKeyMappings.FIRE_MODE) || matchesKey(ModKeyMappings.CHANGE_FIRE_MODE_BACKWARD)) {
                releaseMountedTrigger()
                sendPacketToServer(FireModeMessage(false))
                ClientEventHandler.burstFireAmount = 0
            }
            if (matchesKey(ModKeyMappings.CHANGE_FIRE_MODE_FORWARD)) {
                releaseMountedTrigger()
                sendPacketToServer(FireModeMessage(true))
                ClientEventHandler.burstFireAmount = 0
            }
            // 部署状态下按跳跃/潜行键直接解除部署，效果等同再按一次交互键
            if ((matchesKey(mc.options.keyJump) || matchesKey(mc.options.keyShift))
                && DeployedWeaponHandler.isDeployed(player)
            ) {
                sendPacketToServer(DeployWeaponMessage)
            }
            if (matchesKey(ModKeyMappings.INTERACT)) {
                // 手持副武器时按普通物品处理
                if (GunItem.isHeldWeapon(stack)) {
                    if (DeployedWeaponHandler.isDeployed(player) ||
                        DeployedWeaponHandler.deployTarget(player, OverlayTraceHandler.playerViewBlockResult) != null
                    ) {
                        sendPacketToServer(DeployWeaponMessage)
                    } else {
                        KeyMapping.click(mc.options.keyUse.key)
                    }
                }
            }

            // 玩家手持枪械时，处理卸弹/切换弹种
            //
            // 这两个操作服务端都是对**当前操控的枪**做的（`UnloadMessage` / `EditMessage` 用的都是
            // `ActiveGun.stackOf`）：副武器（下挂榴弹等）部署时，切换的是它自己的弹种，
            // 所以这里的"有没有多种弹"也必须看同一把枪，否则拿着只有一种弹的步枪就永远切不动下挂榴弹。
            if (GunItem.isHeldWeapon(stack)) {
                val data = ActiveGun.dataOf(player) ?: GunData.from(stack)
                if (matchesKey(ModKeyMappings.UNLOAD)) {
                    if (data.useBackpackAmmo() || data.ammo.get() + data.virtualAmmo.get() <= 0) return
                    sendPacketToServer(UnloadMessage)
                    ClientEventHandler.burstFireAmount = 0
                }
                if (data.get(GunProp.AMMO_CONSUMER).size > 1) {
                    if (matchesKey(ModKeyMappings.CHANGE_AMMO_FORWARD)) {
                        AmmoBarHud.noteAmmoSwitch(data, add = false)
                        sendPacketToServer(
                            EditMessage(AttachmentSlots.AMMO_TYPE_EDIT_INDEX, add = false, isVehicle = false, operated = true)
                        )
                        ClientEventHandler.burstFireAmount = 0
                    }
                    if (matchesKey(ModKeyMappings.CHANGE_AMMO_BACKWARD)) {
                        AmmoBarHud.noteAmmoSwitch(data, add = true)
                        sendPacketToServer(
                            EditMessage(AttachmentSlots.AMMO_TYPE_EDIT_INDEX, add = true, isVehicle = false, operated = true)
                        )
                        ClientEventHandler.burstFireAmount = 0
                    }
                }
            }

            // 玩家位于载具上时，处理切换弹种
            if (vehicle is VehicleEntity) {
                val data = vehicle.getGunData(player)
                if (data != null && data.get(GunProp.AMMO_CONSUMER).size > 1) {
                    if (matchesKey(ModKeyMappings.CHANGE_AMMO_FORWARD)) {
                        sendPacketToServer(EditMessage(5, add = false, isVehicle = true))
                        ClientEventHandler.burstFireAmount = 0
                    }
                    if (matchesKey(ModKeyMappings.CHANGE_AMMO_BACKWARD) || matchesKey(ModKeyMappings.FIRE_MODE)) {
                        sendPacketToServer(EditMessage(5, add = true, isVehicle = true))
                        ClientEventHandler.burstFireAmount = 0
                    }
                }

                if (matchesKey(ModKeyMappings.LOITER_CONFIG)) {
                    if (vehicle.supportsLoiter && mc.screen == null) {
                        mc.setScreen(LoiterConfigScreen(vehicle))
                    }
                }
            }

            if (matchesKey(ModKeyMappings.EDIT_MODE)) {
                if (DeployedWeaponHandler.isDeployed(player)) return

                if (vehicle is VehicleEntity) {
                    val data = vehicle.getGunData(player)
                    if (data != null) {
                        val input = data.get(GunProp.SEEK_WEAPON_INFO)?.inputBlockPos
                        if (input == true) {
                            Minecraft.getInstance().setScreen(MissilePosInputScreen())
                            return
                        }
                    }
                }

                val item = stack.item
                if (item is ItemScreenProvider) {
                    val screen = item.getItemScreen(stack, player, InteractionHand.MAIN_HAND)
                    if (screen != null) {
                        Minecraft.getInstance().setScreen(screen)
                        if (screen is WeaponEditScreen) {
                            ClientEventHandler.onOpenEditScreen()
                        }
                        return
                    }
                }

                val offHand = player.offhandItem
                val offHandItem = offHand.item
                if (offHandItem is ItemScreenProvider) {
                    val screen = offHandItem.getItemScreen(offHand, player, InteractionHand.OFF_HAND)
                    if (screen != null) {
                        Minecraft.getInstance().setScreen(screen)
                        return
                    }
                }
            }

            if (matchesKey(ModKeyMappings.BREATH) && !ClientEventHandler.exhaustion && ClientEventHandler.zoom) {
                ClientEventHandler.breath = true
            }
            if (matchesKey(ModKeyMappings.SENSITIVITY_INCREASE)) {
                sendPacketToServer(SensitivityMessage(true))
            }
            if (matchesKey(ModKeyMappings.SENSITIVITY_REDUCE)) {
                sendPacketToServer(SensitivityMessage(false))
            }

            // 手持副武器时按普通物品处理
            if (GunItem.isHeldWeapon(stack)
                || (vehicle is VehicleEntity && vehicle.firstPassenger == player)
                || stack.`is`(ModItems.MONITOR.get())
                || (stack.`is`(Items.SPYGLASS) && player.isScoping && player.offhandItem.`is`(ModItems.FIRING_PARAMETERS.get()))
                || (stack.`is`(ModItems.ARTILLERY_INDICATOR.get()))
            ) {
                if (matchesKey(ModKeyMappings.FIRE)) {
                    handleWeaponFirePress(player, stack)
                }

                if (matchesKey(ModKeyMappings.HOLD_ZOOM)) {
                    handleWeaponUsePress(player, stack)
                    switchZoom = false
                    return
                }

                if (matchesKey(ModKeyMappings.SWITCH_ZOOM)) {
                    handleWeaponUsePress(player, stack)
                    switchZoom = !modifierHeld && !switchZoom
                }
            }

            if (matchesKey(ModKeyMappings.MARK)) {
                if (stack.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
                    sendPacketToServer(SetFiringParametersMessage)
                }
            }
        } else {
            if (matchesKey(ModKeyMappings.FIRE)) {
                handleWeaponFireRelease()
            }

            if (matchesKey(ModKeyMappings.HOLD_ZOOM)) {
                handleWeaponUseRelease()
            } else if (matchesKey(ModKeyMappings.SWITCH_ZOOM)) {
                // 切换开镜模式下松开不收镜，但蓄势重击仍要收尾
                if (switchZoom) {
                    MeleeClientHandler.releaseHeavyHold(player, ActiveGun.stackOf(player))
                } else {
                    handleWeaponUseRelease()
                }
            }

            if (action == GLFW.GLFW_RELEASE) {
                if (matchesKey(ModKeyMappings.BREATH)) {
                    ClientEventHandler.breath = false
                }
            }
        }
    }

    /**
     * 轮询手柄扳机（Controllable，可选依赖），把开火与瞄准的按下／松开边沿转成
     * 与鼠标左右键完全相同的调用（按下与鼠标一样先判断是否手持武器／乘坐载具，
     * 松开不判断，好让边沿一定配对）。
     *
     * 手柄的扳机既不写 `KeyMapping` 也不产生原生事件，只能这样接进来。
     * 未安装 Controllable、玩家在用键鼠、或关掉了 `controllable_compat` 时什么都不做。
     */
    fun handleControllerTriggers(player: Player, stack: ItemStack) {
        if (notInGame) return
        if (!ControlConfig.CONTROLLABLE_COMPAT.get() || !ControllableCompatHolder.isLoaded()) return

        val fire = ControllableCompatHolder.rightTrigger() >= ControllableCompatHolder.TRIGGER_THRESHOLD
        if (fire != controllerFireDown) {
            controllerFireDown = fire
            if (fire) {
                if (canUseHandKeys(player, stack)) {
                    handleWeaponFirePress(player, stack)
                }
            } else {
                handleWeaponFireRelease()
            }
        }

        val zoom = ControllableCompatHolder.leftTrigger() >= ControllableCompatHolder.TRIGGER_THRESHOLD
        if (zoom != controllerZoomDown) {
            controllerZoomDown = zoom
            if (zoom) {
                if (canUseHandKeys(player, stack)) {
                    handleWeaponUsePress(player, stack)
                }
            } else {
                handleWeaponUseRelease()
            }
        }

        // 手柄下车：支持专属 B 键绑定及手动绑定至 ModKeyMappings.DISMOUNT 的按键。
        val controllerActive = ControllableCompatHolder.isControllerInUse()
        val dismount = controllerActive &&
            (ModKeyMappings.DISMOUNT.isDown || ControllableCompatHolder.vehicleDismountDown())
        if (dismount != controllerDismountDown) {
            controllerDismountDown = dismount
            if (dismount) {
                handleDismountPress(player)
            }
        }

        // 手柄 LB / RB 切换载具武器（与鼠标滚轮切换同源）
        val prevWeapon = controllerActive && ControllableCompatHolder.vehiclePrevWeaponDown()
        val nextWeapon = controllerActive && ControllableCompatHolder.vehicleNextWeaponDown()
        val vehicle = player.vehicle
        if (prevWeapon != controllerPrevWeaponDown) {
            controllerPrevWeaponDown = prevWeapon
            if (prevWeapon && vehicle is VehicleEntity && ClientEventHandler.switchVehicleWeaponCooldown <= 0) {
                val seatIndex = vehicle.getSeatIndex(player)
                if (vehicle.hasWeapon(seatIndex) && vehicle.banHand(player)) {
                    sendPacketToServer(SwitchVehicleWeaponMessage(seatIndex, -1.0, true))
                    ClientEventHandler.switchVehicleWeaponCooldown = 3
                }
            }
        }
        if (nextWeapon != controllerNextWeaponDown) {
            controllerNextWeaponDown = nextWeapon
            if (nextWeapon && vehicle is VehicleEntity && ClientEventHandler.switchVehicleWeaponCooldown <= 0) {
                val seatIndex = vehicle.getSeatIndex(player)
                if (vehicle.hasWeapon(seatIndex) && vehicle.banHand(player)) {
                    sendPacketToServer(SwitchVehicleWeaponMessage(seatIndex, 1.0, true))
                    ClientEventHandler.switchVehicleWeaponCooldown = 3
                }
            }
        }

        // 手柄热成像开关（需在 Controllable 按键设置中自行分配按键）
        val thermal = controllerActive && ControllableCompatHolder.vehicleThermalDown()
        if (thermal != controllerThermalDown) {
            controllerThermalDown = thermal
            if (thermal && vehicle is VehicleEntity) {
                val seat = vehicle.computed().seats().getOrNull(vehicle.getSeatIndex(player))
                if (seat != null && seat.hasThermalImaging) {
                    ClientEventHandler.activeThermalImaging = !ClientEventHandler.activeThermalImaging
                    player.playSound(
                        if (ClientEventHandler.activeThermalImaging) ModSounds.CANNON_ZOOM_IN.get()
                        else ModSounds.CANNON_ZOOM_OUT.get(),
                    )
                }
            }
        }
    }

    fun handleWeaponFirePress(player: Player, stack: ItemStack) {
        ClientEventHandler.isEditing = false

        if (player.hasEffect(ModMobEffects.SHOCK.get())) return

        val vehicle = player.vehicle

        if (vehicle is VehicleEntity && vehicle.banHand(player)) {
            val seat = vehicle.getSeatIndex(player)
            if (vehicle.hasWeapon(seat)) {
                ClientEventHandler.holdFireVehicle = true
            } else if (vehicle is RCEntity && vehicle.mounts.canControl(seat)) {
                val trigger = VehicleMountActionMessage(vehicle.id, true, vehicle.mounts.mountedGunData(player)?.uuid)
                if (trigger.gunId != null) {
                    mountedTrigger = trigger
                    mountedTriggerPulse = 0
                }
                sendPacketToServer(trigger)
            }
            return
        }

        if (stack.`is`(ModItems.ARTILLERY_INDICATOR.get())) {
            ClientEventHandler.holdingFireKey = true
        }

        if (stack.`is`(Items.SPYGLASS) && player.isScoping && player.offhandItem.`is`(ModItems.FIRING_PARAMETERS.get())) {
            sendPacketToServer(SetFiringParametersMessage)
        }

        // 当前操控的枪
        val gunStack = ActiveGun.stackOf(player)
        val item = gunStack.item as? GunItem ?: return
        if (!GunItem.isOperable(gunStack)) return

        // 冲锋窗口里不许开火（近战专属枪械的左键是挥击，不算开火）
        val data = GunData.from(gunStack)
        if (GunChargeHandler.isCharging() && !data.meleeOnly()) return

        if (data.usesContinuousFire()) {
            if (notInGame || continuousTrigger != null || ClientEventHandler.drawTime >= 0.01 ||
                GunActionLock.of(data).blocks(GunAction.FIRING)
            ) return
            val trigger = ContinuousFireMessage(++continuousRequest, ContinuousFireMessage.Action.START, modifierHeld)
            continuousTrigger = trigger
            pulse = 0
            sendPacketToServer(trigger)
            return
        }

        ClientEventHandler.expireBufferedFireInput()
        // 仅在射击周期末尾的短窗口内接收 SEMI 预输入；超时后不再补发。
        if (!notInGame && ClientEventHandler.clientTimer.started()) {
            if (data.selectedFireModeInfo().mode == FireMode.SEMI
                && !data.meleeOnly()
                && !item.useSpecialFireProcedure(data)
                && ClientEventHandler.drawTime < 0.01
                && ClientEventHandler.burstFireAmount == 0
                && item.canShoot(data, player)
                && ClientEventHandler.queueBufferedSemiFireInput(player, data)
            ) {
                ClientEventHandler.noSprintTicks = 3f
                ClientEventHandler.holdingFireKey = true
                player.isSprinting = false
            }
            return
        }

        if (!ClientEventHandler.clientTimer.started()
            && !notInGame
        ) {
            val resource = GunResource.compute(gunStack)
            val fireModeInfo = data.selectedFireModeInfo()
            val chargeConfig = fireModeInfo.chargeConfig()

            if (!data.meleeOnly()) {
                if (chargeConfig != null) {
                    // 空弹或装箭期间也记住按住左键；就绪后自动开始蓄力，松手仍由 release 清除。
                    ClientEventHandler.chargeActive = item.canShoot(data, player)
                    ClientEventHandler.chargeArmed = true
                    ClientEventHandler.chargeProgress = 0.0
                    ClientEventHandler.chargePower = 0.0
                    ClientEventHandler.holdingFireKeyTicks = 0
                    ClientEventHandler.holdingFireKeyTicks0 = 0f
                    ClientEventHandler.shouldPlayDischargeSound = true
                    if (ClientEventHandler.drawTime < 0.01) {
                        ClientEventHandler.holdingFireKey = true
                        player.isSprinting = false
                    }

                    val chargeSound = resource.chargeSound
                    if (chargeSound != null && ClientEventHandler.chargeActive) {
                        player.playSound(chargeSound, 1f, 1f)
                    }
                }

                val triggerSound = resource.triggerSound
                if (triggerSound != null) {
                    player.playSound(triggerSound, 1f, 1f)
                }
            }

            // 近战专属枪械（`"Projectile": "@melee"`）：左键**直通近战输入**，
            // 不走进开火/换弹分支。按住左键的连续挥击由 `handleGunMelee` 的
            // `meleeOnly() && holdingFireKey` 分支负责。
            if (data.meleeOnly()) {
                ClientEventHandler.holdingFireKey = true
                player.isSprinting = false
                return
            }

            if (!data.useBackpackAmmo() && !data.meleeOnly() && !data.hasEnoughAmmoToShoot(player) && data.reload.time() == 0) {
                if (ReloadConfig.LEFT_CLICK_RELOAD.get()) {
                    sendPacketToServer(ReloadMessage)
                    ClientEventHandler.burstFireAmount = 0
                    ClientEventHandler.seekingTime = 0
                    ClientEventHandler.lockOn = false
                    ClientEventHandler.lockingEntity = null
                    ClientEventHandler.seekingEntity = null
                    ClientEventHandler.lockingPos = null
                }
            } else {
                sendPacketToServer(FireKeyMessage(0, ClientEventHandler.chargePower, ClientEventHandler.zoom))
                if (ClientEventHandler.drawTime < 0.01) {
                    val fireMode = data.selectedFireModeInfo().mode
                    if (fireMode == FireMode.BURST) {
                        if (ClientEventHandler.burstFireAmount == 0) {
                            ClientEventHandler.noSprintTicks = 8f
                            ClientEventHandler.queueFireInput(player, data.get(GunProp.BURST_AMOUNT))
                            player.isSprinting = false
                        }
                    } else if (fireMode == FireMode.SEMI) {
                        if (ClientEventHandler.burstFireAmount == 0) {
                            ClientEventHandler.noSprintTicks = 3f
                            ClientEventHandler.queueFireInput(player, 1)
                            player.isSprinting = false
                        }
                    }

                    ClientEventHandler.holdingFireKey = true
                    player.isSprinting = false
                }
            }
        }
    }

    fun cancelWeaponFire() {
        ClientEventHandler.holdingFireKey = false
        ClientEventHandler.holdFireVehicle = false
        ClientEventHandler.holdingFireKeyTicks = 0
        ClientEventHandler.holdingFireKeyTicks0 = 0f
        ClientEventHandler.chargeActive = false
        ClientEventHandler.chargeProgress = 0.0
        ClientEventHandler.chargePower = 0.0
        ClientEventHandler.burstFireAmount = 0
        if (!releaseContinuous()) handleWeaponFireRelease()
    }

    fun handleWeaponFireRelease() {
        ClientEventHandler.holdFireVehicle = false
        if (releaseContinuous(true)) return
        val player = localPlayer ?: return
        if (player.isSpectator) return
        releaseMountedTrigger()

        val stack = player.mainHandItem
        if (ActiveGun.dataOf(player)?.usesContinuousFire() == true) return
        val data = if (GunItem.isHeldWeapon(stack)) GunData.from(stack) else null
        val fireModeInfo = data?.selectedFireModeInfo()
        val chargeConfig = fireModeInfo?.chargeConfig()
        val tickProgress = if (chargeConfig != null) {
            (ClientEventHandler.holdingFireKeyTicks.toDouble() / chargeConfig.effectiveDuration).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val releaseProgress = if (chargeConfig != null) {
            maxOf(ClientEventHandler.chargeProgress, tickProgress)
        } else {
            0.0
        }
        val chargePower = chargeConfig?.powerForProgress(releaseProgress) ?: ClientEventHandler.chargePower
        // 本次扳机行程是否还欠这一发（下面会立刻作废，松开扳机后必须重新按下）
        val armed = ClientEventHandler.chargeArmed

        if (mc.connection != null) {
            sendPacketToServer(FireKeyMessage(1, chargePower, ClientEventHandler.zoom))
        }
        ClientEventHandler.holdingFireKey = false
        ClientEventHandler.releaseQueuedFireInput(player)
        ClientEventHandler.chargeActive = false
        // 松开扳机即作废这一次蓄力：下一次开火必须重新按下扳机、重新蓄满
        ClientEventHandler.chargeArmed = false
        ClientEventHandler.chargeProgress = 0.0
        ClientEventHandler.chargePower = 0.0

        if (!ClientEventHandler.hasBarrelSpin(stack)) {
            ClientEventHandler.holdingFireKeyTicks = 0
            ClientEventHandler.holdingFireKeyTicks0 = 0f
        }
        ClientEventHandler.isEditing = false
        ClientEventHandler.customRpm = 0

        if (data != null && fireModeInfo != null) {
            val fireMode = ActiveGun.dataOf(player)?.selectedFireModeInfo()?.mode
                ?: data.selectedFireModeInfo().mode

            // 短有效期内的 SEMI 预输入与已开始的 BURST 保留；冲刺挡住的首发已在上面取消。
            if (fireMode != FireMode.BURST && fireMode != FireMode.SEMI) {
                ClientEventHandler.burstFireAmount = 0
            }

            if (chargeConfig != null) {
                val releaseAllowed = when (chargeConfig.trigger) {
                    ChargeTrigger.ON_RELEASE -> releaseProgress > 0.0
                    ChargeTrigger.ON_FULL_RELEASE -> releaseProgress >= 1.0
                    ChargeTrigger.AUTO_AT_FULL -> false
                }
                if (releaseAllowed && chargePower >= chargeConfig.effectiveMinPower) {
                    // 这里消费掉本次扳机行程，避免同一次松开被重复利用
                    if (armed) ClientEventHandler.shootClient(player, chargePower)
                }
            }

            if (data.get(GunProp.SEEK_TYPE) == SeekType.HOLD_FIRE) {
                ClientEventHandler.stopWeaponSeekSound(Minecraft.getInstance().player)
            }
        }
    }

    private fun releaseMountedTrigger() {
        val trigger = mountedTrigger ?: return
        mountedTrigger = null
        if (localPlayer != null) sendPacketToServer(trigger.copy(pressed = false))
    }

    fun handleWeaponUsePress(player: Player, stack: ItemStack) {
        if (MonitorItem.isCarrierMonitor(player, stack)) return
        ClientEventHandler.isEditing = false

        val vehicle = player.vehicle
        if (vehicle is VehicleEntity && vehicle.hasWeapon(vehicle.getSeatIndex(player)) && vehicle.banHand(player)) {
            val data = vehicle.getGunData(player)
            if (data != null) {
                val input = data.get(GunProp.SEEK_WEAPON_INFO)?.inputBlockPos
                if (input == true) {
                    Minecraft.getInstance().setScreen(MissilePosInputScreen())
                    return
                }
            }
            sendPacketToServer(ZoomMessage(0))
            ClientEventHandler.zoomVehicle = true
            return
        }

        // 当前操控的枪：`CanZoom` / `ZOOM_TIME` 全部读正在操作那把的数据
        val gunStack = ActiveGun.stackOf(player)
        if (!GunItem.isOperable(gunStack)) return

        val item = gunStack.item as? GunItem
        val data = GunData.from(gunStack)
        if (item != null && item.onUseActionPress(player, gunStack, data)) return

        when (data.get(GunProp.RIGHT_CLICK_ACTION)) {
            RightClickAction.MODIFIER -> {
                modifierHeld = true
                updateContinuous()
            }
            RightClickAction.HEAVY_STRIKE -> ClientEventHandler.requestHeavyStrike(player)
            RightClickAction.HEAVY_HOLD -> MeleeClientHandler.beginHeavyHold(player, gunStack)
            RightClickAction.BAYONET_CHARGE -> GunChargeHandler.start(gunStack, data)
            else -> handleWeaponAimPress(player, gunStack, data)
        }
    }

    private fun handleWeaponAimPress(player: Player, gunStack: ItemStack, data: GunData) {
        // 冲锋窗口里不许开镜
        if (GunChargeHandler.isCharging()) return
        if (!GunResource.compute(gunStack).canZoom) return

        sendPacketToServer(ZoomMessage(0))
        ClientEventHandler.zoom = true

        if (data.get(GunProp.AUTO_AIM) && ClientEventHandler.lockedEntity == null) {
            val range = data.get(GunProp.AUTO_AIM_RANGE)
            ClientEventHandler.lockedEntity = if (data.get(GunProp.PROJECTILE_PENETRATING)) {
                SeekTool.seekEntityThroughWall(player, range, 20.0)
            } else {
                SeekTool.seekLivingEntity(player, range, 20.0)
            }
        }
    }

    fun handleWeaponUseRelease() {
        if (modifierHeld) {
            modifierHeld = false
            updateContinuous()
        }
        val player = Minecraft.getInstance().player

        // 右键蓄势：松开即打出重击
        if (player != null && MeleeClientHandler.releaseHeavyHold(player, ActiveGun.stackOf(player))) return

        if (!ClientEventHandler.zoom && !ClientEventHandler.zoomVehicle) return

        if (player != null) {
            val gunStack = ActiveGun.stackOf(player)
            val item = gunStack.item as? GunItem
            if (item != null && item.onUseActionRelease(player, gunStack, GunData.from(gunStack))) return
        }

        if (mc.connection != null) {
            sendPacketToServer(ZoomMessage(1))
        }
        ClientEventHandler.zoom = false
        ClientEventHandler.zoomVehicle = false
        ClientEventHandler.resetNacelleZoom()
        ClientEventHandler.lockedEntity = null
        ClientEventHandler.stopWeaponSeekSound(player)
        ClientEventHandler.breath = false
    }

    fun handleDoubleJump(player: Player) {
        val level = player.level()
        val x = player.x
        val y = player.y
        val z = player.z

        if (!level.isLoaded(player.blockPosition())) {
            return
        }

        val vehicle = player.rootVehicle as? VehicleEntity
        if (vehicle != null && VehiclePhysics.isManaged(vehicle)) {
            sendPacketToServer(DoubleJumpMessage)
        } else if (ClientEventHandler.canDoubleJump) {
            player.deltaMovement = Vec3(player.lookAngle.x, 0.8, player.lookAngle.z)
            level.playLocalSound(x, y, z, ModSounds.DOUBLE_JUMP.get(), SoundSource.BLOCKS, 1f, 1f, false)
            sendPacketToServer(DoubleJumpMessage)
            ClientEventHandler.canDoubleJump = false
        }
    }

    fun handleParachute() {
        sendPacketToServer(ParachuteMessage)
    }

    fun handleConfigScreen(player: Player) {
        if (ModList.get().isLoaded(CompatHolder.CLOTH_CONFIG)) {
            CompatHolder.hasMod(
                CompatHolder.CLOTH_CONFIG
            ) { mc.setScreen(ClothConfigHelper.getConfigScreen(null)) }
        } else {
            player.displayClientMessage(
                Component.translatable("tips.superbwarfare.no_cloth_config").withStyle(ChatFormatting.RED), true
            )
        }
    }

    private fun handleDismountPress(player: Player) {
        val vehicle = player.vehicle as? VehicleEntity ?: return

        if (FastRopeInput.dismount(player, vehicle)) return

        if (vehicle !is RCEntity && (!vehicle.onGround() || vehicle.deltaMovement.length() >= 0.1)
            && ClientEventHandler.dismountCountdown <= 0
        ) {
            if (vehicle.allowEjection(vehicle.getSeatIndex(player))) {
                player.displayClientMessage(
                    Component.translatable(
                        "tips.superbwarfare.mount.onboard",
                        ModKeyMappings.DISMOUNT.translatedKeyMessage
                    ), true
                )
            } else {
                player.displayClientMessage(
                    Component.translatable(
                        "mount.onboard",
                        ModKeyMappings.DISMOUNT.translatedKeyMessage
                    ), true
                )
            }

            ClientEventHandler.dismountCountdown = 20
            return
        }
        sendPacketToServer(PlayerStopRidingMessage(false))
        ClientEventHandler.stopVehicleReloadSound(player)
    }
}
