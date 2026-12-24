package com.atsuishio.superbwarfare.item.gun

import cn.solarmoon.spark_core.api.terrain.TerrainVoxelDamage
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.api.event.ShootEvent
import com.atsuishio.superbwarfare.capability.energy.ItemEnergyProvider
import com.atsuishio.superbwarfare.capability.energy.ItemEnergyStorage
import com.atsuishio.superbwarfare.client.TooltipTool
import com.atsuishio.superbwarfare.client.particle.BulletDecalOption
import com.atsuishio.superbwarfare.client.screens.WeaponEditScreen
import com.atsuishio.superbwarfare.client.tooltip.component.GunImageComponent
import com.atsuishio.superbwarfare.data.CustomData
import com.atsuishio.superbwarfare.data.PMC
import com.atsuishio.superbwarfare.data.PropertyModifier
import com.atsuishio.superbwarfare.data.gun.*
import com.atsuishio.superbwarfare.data.gun.melee.MeleeHarvest
import com.atsuishio.superbwarfare.data.gun.melee.ProjectileMarker
import com.atsuishio.superbwarfare.data.gun.melee.isEngineProjectileMarker
import com.atsuishio.superbwarfare.data.gun.melee.normalizeProjectileMarker
import com.atsuishio.superbwarfare.data.gun.value.AttachmentType
import com.atsuishio.superbwarfare.data.launchable.LaunchableEntityTool
import com.atsuishio.superbwarfare.data.launchable.ShootData
import com.atsuishio.superbwarfare.entity.mixin.ICustomKnockback
import com.atsuishio.superbwarfare.entity.projectile.*
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.event.DeployedWeaponHandler
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.init.ModPerks
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.item.ItemScreenProvider
import com.atsuishio.superbwarfare.item.gun.GunItem.Companion.HANDLING_WEIGHT_SCALE
import com.atsuishio.superbwarfare.item.gun.GunItem.Companion.resolveShootDirection
import com.atsuishio.superbwarfare.item.gun.vehicle.VehicleSalvoHandler
import com.atsuishio.superbwarfare.network.message.receive.ClientIndicatorMessage
import com.atsuishio.superbwarfare.network.message.receive.GunMuzzleFxMessage
import com.atsuishio.superbwarfare.network.message.receive.MountedGunSoundMessage
import com.atsuishio.superbwarfare.perk.AutoAimHelper
import com.atsuishio.superbwarfare.perk.Perk
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.resource.gun.GunResource
import com.atsuishio.superbwarfare.tools.*
import com.atsuishio.superbwarfare.world.phys.EntityResult
import com.google.common.collect.HashMultimap
import com.google.common.collect.Multimap
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundStopSoundPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.util.RandomSource
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attribute
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.ProjectileUtil
import net.minecraft.world.inventory.tooltip.TooltipComponent
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.TooltipFlag
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import net.minecraftforge.common.TierSortingRegistry
import net.minecraftforge.common.capabilities.ForgeCapabilities
import net.minecraftforge.common.capabilities.ICapabilityProvider
import net.minecraftforge.common.util.LazyOptional
import net.minecraftforge.energy.IEnergyStorage
import org.joml.Math
import java.util.*
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

abstract class GunItem(properties: Properties) : Item(properties.stacksTo(1)), ItemScreenProvider,
    PropertyModifier<GunData, DefaultGunData> {
    protected val random: RandomSource = RandomSource.create()

    private var isDamageable = false

    override fun modifyProperty(modifier: PMC<GunData, DefaultGunData>) = with(GunProp.Companion) {
        val data = modifier.data

        modifier[DAMAGE] += getCustomDamage(data)
        modifier[HEADSHOT] += getCustomHeadshot(data)
        modifier[BYPASSES_ARMOR] += getCustomBypassArmor(data)
        modifier[DEFAULT_ZOOM] += getCustomZoom(data)
        modifier[RPM] += getCustomRPM(data)
        // WEIGHT 不在这里累加：配件等来源的重量加成已经通过各自的 Modifier 进入总重，
        // getCustomWeight 只用来读取「总重 - 枪身基础重量」的差值，加进来会重复计算
        modifier[VELOCITY] += getCustomVelocity(data)
        modifier[SOUND_RADIUS] *= getCustomSoundRadius(data)
        modifier[BOLT_ACTION_TIME] += getCustomBoltActionTime(data)
    }

    override fun initCapabilities(stack: ItemStack, nbt: CompoundTag?): ICapabilityProvider? {
        return if (stack.item !is GunItem) {
            ItemEnergyProvider(
                stack,
                LazyOptional.of {
                    ItemEnergyStorage(
                        stack,
                        { _ -> 0 },
                        { _ -> -1 },
                        { _ -> -1 }
                    )
                }
            )
        } else {
            ItemEnergyProvider(stack, LazyOptional.of {
                ItemEnergyStorage(
                    stack,
                    { _ -> GunData.get(stack, GunProp.MAX_ENERGY) },
                    { _ -> GunData.get(stack, GunProp.MAX_RECEIVE_ENERGY) },
                    { _ -> GunData.get(stack, GunProp.MAX_EXTRACT_ENERGY) }
                )
            })
        }
    }

    override fun isBarVisible(stack: ItemStack): Boolean {
        val data = GunData.from(stack)
        if (data.get(GunProp.MAX_DURABILITY) > 0) return super.isBarVisible(stack)

        return stack.getCapability(ForgeCapabilities.ENERGY)
            .map { cap -> cap.energyStored > 0 && cap.maxEnergyStored > 0 }
            .orElseGet { false }
    }

    override fun getBarWidth(stack: ItemStack): Int {
        val data = GunData.from(stack)
        if (data.get(GunProp.MAX_DURABILITY) > 0) {
            return super.getBarWidth(stack)
        }

        if (data.get(GunProp.MAX_ENERGY) > 0) {
            val energy = stack.getCapability(ForgeCapabilities.ENERGY)
                .map { obj -> obj.energyStored }
                .orElseGet { 0 }
            return Math.round(energy * 13f / GunData.get(stack, GunProp.MAX_ENERGY)).coerceIn(0, 13)
        }

        return super.getBarWidth(stack)
    }

    override fun getBarColor(stack: ItemStack): Int {
        val data = GunData.from(stack)
        if (data.get(GunProp.MAX_DURABILITY) > 0) {
            return super.getBarColor(stack)
        }

        val resource = GunResource.from(stack)
        if (data.get(GunProp.MAX_ENERGY) > 0) {
            return this.getEnergyBarColor(resource)
        }

        return super.getBarColor(stack)
    }

    open fun getEnergyBarColor(resource: GunResource): Int {
        return resource.compute().energyBarColor.get()
    }

    open fun init(data: GunData) {
        if (isInitialized(data)) return

        data.update { it.copy(uuid = UUID.randomUUID(), createdTime = System.currentTimeMillis()) }
    }

    /**
     * 是否已完成初始化
     *
     * 读取 [GunData.state] 而不是 tag：状态快照始终是当前值，批量写入期间也不会看到半更新的数据。
     */
    open fun isInitialized(data: GunData) = data.uuid != null

    internal fun canHarvest(data: GunData): Boolean =
        data.get(GunProp.CAN_HARVEST) && useAsWeaponInHand() && hasMeleeAttack(data) && !isBroken(data.stack)

    private fun isHarvestToolFor(data: GunData, state: BlockState): Boolean =
        canHarvest(data) && data.get(GunProp.MINEABLE_BLOCK_TAGS).any { state.`is`(it) }

    override fun canAttackBlock(state: BlockState, level: Level, pos: BlockPos, player: Player): Boolean =
        MeleeHarvest.isFinishing(player, pos, this)

    override fun mineBlock(stack: ItemStack, level: Level, state: BlockState, pos: BlockPos, miner: LivingEntity): Boolean {
        if (!canHarvest(GunData.from(stack))) return false
        if (!level.isClientSide && state.getDestroySpeed(level, pos) != 0f) {
            stack.hurtAndBreak(1, miner) { it.broadcastBreakEvent(InteractionHand.MAIN_HAND) }
        }
        return true
    }

    override fun getDestroySpeed(stack: ItemStack, state: BlockState): Float {
        val data = GunData.from(stack)
        return if (isHarvestToolFor(data, state)) data.get(GunProp.MINE_SPEED) else 1f
    }

    override fun isCorrectToolForDrops(stack: ItemStack, state: BlockState): Boolean {
        val data = GunData.from(stack)
        if (!isHarvestToolFor(data, state)) return false

        val tierId = data.get(GunProp.HARVEST_TIER) ?: return false
        val tier = TierSortingRegistry.byName(tierId) ?: return false
        return TierSortingRegistry.isCorrectTierForDrops(tier, state)
    }

    override fun inventoryTick(stack: ItemStack, level: Level, entity: Entity, slot: Int, selected: Boolean) {
        // 副武器物品（`useAsWeaponInHand() == false`）躺在背包/手上时不跑枪械状态机：
        // 它只有装在正常枪械上才生效，那时由主武器的 gun tick 顺带 tick（`SubWeaponRuntime.tick`）。
        if (stack.item !is GunItem || !useAsWeaponInHand() || level.isClientSide) return

        val data = GunData.from(stack)

        val inMainHand = entity is LivingEntity && entity.mainHandItem == stack
        data.tick(entity, inMainHand)
    }

    override fun onDroppedByPlayer(stack: ItemStack, player: Player): Boolean {
        player.inventory.removeItem(stack)
        player.drop(stack, true)
        return false
    }

    override fun shouldCauseReequipAnimation(oldStack: ItemStack, newStack: ItemStack, slotChanged: Boolean) = false

    override fun getAttributeModifiers(
        slot: EquipmentSlot,
        stack: ItemStack
    ): Multimap<Attribute?, AttributeModifier?> {
        var map = super.getAttributeModifiers(slot, stack)
        val uuid = UUID(slot.toString().hashCode().toLong(), 0)
        if (slot != EquipmentSlot.MAINHAND) return map
        // 手持副武器时只返回 super：不加移速惩罚（按 Weight）
        if (!useAsWeaponInHand()) return map

        val data = GunData.from(stack)
        map = HashMultimap.create<Attribute?, AttributeModifier?>(map)

        // 移速
        map.put(
            Attributes.MOVEMENT_SPEED, AttributeModifier(
                uuid, Mod.ATTRIBUTE_MODIFIER,
                -heldMovementSpeedPenalty(data),
                AttributeModifier.Operation.MULTIPLY_BASE
            )
        )

        // 近战伤害不写进 `ATTACK_DAMAGE` 属性：枪械近战是数据驱动的独立结算（`MeleeAttackMessage`），
        // 属性里只保留玩家自身的攻击伤害，近战伤害 = 面板 + `ATTACK_DAMAGE` - 1（基础攻击伤害修正）。
        return map
    }

    override fun getTooltipImage(pStack: ItemStack): Optional<TooltipComponent> {
        return Optional.of(GunImageComponent(pStack))
    }

    override fun appendHoverText(
        stack: ItemStack,
        level: Level?,
        list: MutableList<Component>,
        flag: TooltipFlag
    ) {
        super.appendHoverText(stack, level, list, flag)

        val resource = GunResource.compute(stack)
        val description = resource.description
        if (description.isNotEmpty()) {
            list.add(Component.empty())
            for (info in description) {
                if (info.hidden) {
                    TooltipTool.addHideText(list, info.asComponent())
                } else {
                    list.add(info.asComponent())
                }
            }
        }

        resource.sponsor?.let { list.add(it.tooltipLine()) }
    }

    open fun getGunIcon(stack: ItemStack) = getGunIcon(GunData.from(stack))

    open fun getGunIcon(data: GunData) = data.get(GunProp.ICON)

    override fun isFoil(stack: ItemStack) = false

    override fun isEnchantable(stack: ItemStack) = false

    override fun canApplyAtEnchantingTable(stack: ItemStack?, enchantment: Enchantment?) = false

    override fun getMaxDamage(stack: ItemStack): Int {
        val maxDurability = GunData.from(stack).get(GunProp.MAX_DURABILITY)
        isDamageable = maxDurability > 0
        return maxDurability
    }

    override fun isDamageable(stack: ItemStack?) = isDamageable

    // 扣到最后一格就停住：原版 `hurt` 到 `maxDamage` 会把物品 shrink 掉
    override fun <T : LivingEntity> damageItem(
        stack: ItemStack,
        amount: Int,
        entity: T,
        onBroken: Consumer<T>,
    ): Int {
        damageWithoutBreaking(stack, amount)
        return 0
    }

    private fun damageWithoutBreaking(stack: ItemStack, amount: Int) {
        val max = getMaxDamage(stack)
        if (max <= 0) return
        stack.damageValue = (stack.damageValue + amount).coerceAtMost(max - 1)
    }

    /** 耐久耗尽：物品还在，但既不能开火也不能近战 */
    open fun isBroken(stack: ItemStack): Boolean {
        val max = getMaxDamage(stack)
        return max > 0 && stack.damageValue >= max - 1
    }

    /**
     * 开膛待击
     */
    open fun isOpenBolt(data: GunData) = data.get(GunProp.OPEN_BOLT)

    /**
     * 是否允许额外往枪管里塞入一发子弹
     */
    open fun hasBulletInBarrel(data: GunData) = data.get(GunProp.HAS_BARREL_BULLET)

    /**
     * 是否允许战术换弹
     */
    open fun allowTacticalReload(data: GunData) = data.get(GunProp.TACTICAL_RELOAD)

    /**
     * 武器在 [type] 槽位上是否有可更换的配件。
     *
     * 注册表驱动的统一入口：任意槽位都用它判断，不用为每个槽位再加一个 `hasCustomXxx`。
     */
    open fun hasCustomAttachment(data: GunData, type: AttachmentType) =
        data.availableAttachments(type).isNotEmpty()

    /**
     * 武器是否能更换枪口配件（消音器 / 制退器）
     */
    open fun hasCustomMuzzle(data: GunData) =
        hasCustomAttachment(data, AttachmentType.MUZZLE)

    /**
     * 武器是否能更换枪托配件
     */
    open fun hasCustomGrip(data: GunData) =
        hasCustomAttachment(data, AttachmentType.GRIP)

    /**
     * 武器是否能更换弹匣配件
     */
    open fun hasCustomMagazine(data: GunData) =
        hasCustomAttachment(data, AttachmentType.MAGAZINE)

    /**
     * 武器是否能更换瞄具配件
     */
    open fun hasCustomScope(data: GunData) =
        hasCustomAttachment(data, AttachmentType.SCOPE)

    /**
     * 武器是否能更换枪托配件
     */
    open fun hasCustomStock(data: GunData) =
        hasCustomAttachment(data, AttachmentType.STOCK)

    /**
     * 武器是否有脚架
     */
    open fun hasBipod(data: GunData) = data.get(GunProp.HAS_BIPOD)

    open fun deployable(data: GunData) = data.get(GunProp.DEPLOYABLE)

    /** 右键行为（`RightClickAction`）按下 / 抬起；返回 `true` 表示本枪完全接管，默认分发不再执行 */
    open fun onUseActionPress(player: Player, stack: ItemStack, data: GunData): Boolean = false

    open fun onUseActionRelease(player: Player, stack: ItemStack, data: GunData): Boolean = false

    /**
     * 武器是否能进行近战攻击
     */
    open fun hasMeleeAttack(data: GunData) = data.get(GunProp.MELEE_DAMAGE) > 0

    /**
     * 手持时是否按"枪械"处理（渲染/视角/输入/属性/HUD）。
     *
     * 副武器类配件（`SubWeaponItem`）覆盖为 `false` —— 它只有装在正常枪械上才生效，
     * 拿在手里时应当按普通物品处理（三期使用；一期恒为 `true`）。
     */
    open fun useAsWeaponInHand(): Boolean = true

    /**
     * 获取额外伤害加成
     */
    open fun getCustomDamage(data: GunData) = 0.0

    /**
     * 获取额外爆头伤害加成
     */
    open fun getCustomHeadshot(data: GunData) = 0.0

    /**
     * 获取额外护甲穿透加成
     */
    open fun getCustomBypassArmor(data: GunData) = 0.0

    /**
     * 获取额外弹匣容量加成
     */
    open fun getCustomMagazine(data: GunData) = 0

    /**
     * 获取额外拉栓时间加成
     */
    open fun getCustomBoltActionTime(data: GunData) = 0

    /**
     * 获取额外缩放倍率加成
     */
    open fun getCustomZoom(data: GunData) = 0.0

    /**
     * 获取额外RPM加成
     */
    open fun getCustomRPM(data: GunData) = 0

    /**
     * 获取额外变化的重量，即计算后的总重与枪身基础重量的差值（默认来自配件等的重量加成）
     *
     * 只用来读取差值（比如开镜/持枪展开的手感），不要再累加回 [GunProp.Companion.WEIGHT]，
     * 也不能在 [modifyProperty] 里调用，否则会在 PMC 计算中递归读取属性
     */
    open fun getCustomWeight(data: GunData): Double = data.get(GunProp.WEIGHT) - data.getDefault().weight

    /**
     * 配件重量已缩到 1/5，手感计算用的等效配件重量在这里换算回原值
     */
    open fun getHandlingCustomWeight(data: GunData): Double = HANDLING_WEIGHT_SCALE * getCustomWeight(data)

    /**
     * 手感计算用的等效总重：枪身基础重量不变，配件带来的部分按 [HANDLING_WEIGHT_SCALE] 放大
     */
    open fun getHandlingWeight(data: GunData): Double =
        data.get(GunProp.WEIGHT) + (HANDLING_WEIGHT_SCALE - 1.0) * getCustomWeight(data)

    internal fun heldMovementSpeedPenalty(data: GunData): Double = 0.01f + 0.005f * data.get(GunProp.WEIGHT)

    internal fun handlingDrawDuration(data: GunData): Double =
        data.get(GunProp.DRAW_TIME).coerceAtLeast(1) + 0.5 * getHandlingCustomWeight(data)

    /**
     * 获取额外弹速加成
     */
    open fun getCustomVelocity(data: GunData) = 0.0

    /**
     * 获取音效半径倍率；没有配件时为 1.0
     */
    open fun getCustomSoundRadius(data: GunData): Double {
        var multiplier = 1.0
        for (instance in data.attachment.installed()) {
            multiplier *= instance.definition.soundRadiusMultiplier
        }
        return multiplier
    }

    /**
     * 是否允许缩放
     */
    open fun canAdjustZoom(data: GunData) = false

    /**
     * 是否允许切换瞄具
     */
    open fun canSwitchScope(data: GunData) = false

    /**
     * 判断武器能否开火
     */
    open fun canShoot(data: GunData, shooter: Entity?): Boolean {
        if (isBroken(data.stack())) return false
        return data.get(GunProp.PROJECTILE_AMOUNT) > 0
                && !data.overHeat.get()
                && data.get(GunProp.HEAT_PER_SHOOT) <= (100 + data.get(GunProp.HEAT_PER_SHOOT) - data.heat.get())
                && !data.reloading()
                // 只有当前射击模式带枪机动作时才需要「拉栓」：换到无枪机的模式（激光/能量等）后，
                // 旧模式留下的 `BoltNeeded` 永远清不掉，会把枪锁死
                && (data.get(GunProp.BOLT_ACTION_TIME) <= 0 || !data.bolt.needed.get())
                // 含附加弹药来源（如泰瑟枪的电量）
                && data.hasEnoughAmmoToShoot(shooter)
    }

    open fun useSpecialFireProcedure(data: GunData) = false

    /**
     * 这次开火打出去的算不算「子弹」。
     *
     * 判据是 [GunProp.Companion.PROJECTILE] 解析出来的实体类型就是 [com.atsuishio.superbwarfare.init.ModEntities.PROJECTILE]
     * （`superbwarfare:projectile`，也就是 [com.atsuishio.superbwarfare.entity.projectile.ProjectileEntity]，SBW 枪械的常规弹丸）：
     * 榴弹、火箭弹、炮弹、泰瑟针、超星弹这些「打出去的是别的东西」的武器不算，
     * `@empty` / `@ray` / `@melee` 这类压根没有实体的引擎标记也不算。
     *
     * 解析方式和 [shootBullet] 保持一致（`EntityType.byString`）而不是比字符串，是为了跟真正生成的那个
     * 实体对齐；同理读 [GunProp.Companion.PROJECTILE] 而不读 `DefaultGunData`，因为配件/弹药可以改弹种。
     */
    open fun isBulletProjectile(data: GunData): Boolean {
        val projectileType = data.get(GunProp.PROJECTILE).itemId
        if (projectileType.isEngineProjectileMarker()) return false
        return EntityType.byString(projectileType).orElse(null) == ModEntities.PROJECTILE.get()
    }

    open fun isShatterShot(data: GunData): Boolean = data.get(GunProp.PROJECTILE_AMOUNT) > 1

    open fun resolveFire1PSounds(data: GunData, stack: ItemStack): List<LocalSound> {
        val sounds = ArrayList<LocalSound>(3)

        val pitch = if (data.heat.get() <= 75) 1f else (1 - 0.02 * Math.abs(75 - data.heat.get())).toFloat()

        if (data.perk.get(Perk.Type.AMMO) === ModPerks.BEAST_BULLET.get()) {
            sounds += LocalSound(ModSounds.HENG.get(), 1f, ((2 * Math.random() - 1) * 0.1f + pitch).toFloat())
        }

        val isSilent = data.isBarrelSilenced()
        val fire1p = resolveFire1PSound(data, data.get(GunProp.SOUND_INFO), isSilent)
        val volumeMultiplier = getCustomSoundRadius(data).coerceAtLeast(1.0)

        if (fire1p != null) {
            sounds += LocalSound(
                fire1p,
                0.5f * volumeMultiplier.toFloat(),
                ((2 * Math.random() - 1) * 0.05f + pitch).toFloat()
            )

            val resource = GunResource.compute(stack)

            if (!isSilent && isBulletProjectile(data) && resource.hasReflectionSound) {
                sounds += LocalSound(
                    ModSounds.REFLECTIONS.get(),
                    0.25f * volumeMultiplier.toFloat(),
                    ((2 * Math.random() - 1) * 0.05f + pitch).toFloat()
                )
            }
        }

        return sounds
    }

    protected open fun resolveFire1PSound(data: GunData, soundInfo: SoundInfo, isSilent: Boolean): SoundEvent? = when {
        isSilent -> soundInfo.fire1PSilent
        isShatterShot(data) -> soundInfo.fire1PShatter ?: soundInfo.fire1P
        else -> soundInfo.fire1P
    }

    /**
     * 服务端在开火前的额外行为
     */
    open fun beforeShoot(parameters: ShootParameters) {
        val data = parameters.data
        val ammoSupplier = parameters.ammoSupplier

        postEvent(ShootEvent.Pre(parameters))

        // 判断是否为栓动武器（BoltActionTime > 0），并在开火后给一个需要上膛的状态
        if (data.get(GunProp.BOLT_ACTION_TIME) > 0 && data.hasEnoughAmmoToShoot(ammoSupplier)) {
            data.bolt.needed.set(true)
        }

        // 打完这一发，弹链就不再是换弹动画里刚换上的那一条了：渲染那边重新按剩余弹量画
        // （弹量够时这个状态本来就藏不了任何一发，所以这里不需要判阈值）。
        data.hideBulletChain.set(true)
    }

    private fun consumeShotAmmo(data: GunData, ammoSupplier: Entity?) {
        // 弹匣分支按主来源口径扣（弹匣型能量武器一发只扣 1 发，而不是 AmmoCostPerShoot 点 FE）；
        // 背包分支没有弹匣，每发就是直接扣 AmmoCostPerShoot 点 FE
        if (!data.useBackpackAmmo()) {
            data.ammo.set(data.ammo.get() - data.primaryAmmoCostPerShoot())
        } else {
            data.consumeBackupAmmo(ammoSupplier, data.primaryAmmoCostPerShoot())
        }

        // 消耗每发附加弹药来源（如泰瑟枪的电量）
        data.selectedAmmoConsumer().consumeExtraAmmo(data, ammoSupplier)
    }

    /**
     * 服务端在开火后的额外行为
     */
    open fun afterShoot(parameters: ShootParameters) {
        val data = parameters.data
        val shooter = parameters.shooter
        val ammoSupplier = parameters.ammoSupplier

        postEvent(ShootEvent.Post(parameters))
        consumeShotAmmo(data, ammoSupplier)

        if (!data.hasEnoughAmmoToShoot(ammoSupplier)) {
            data.burstAmount.reset()
        }

        val stack = data.stack()
        if (this.getMaxDamage(stack) > 0) {
            if (shooter is LivingEntity) {
                stack.hurtAndBreak(
                    data.get(GunProp.DURABILITY_PER_SHOOT),
                    shooter
                ) { p -> p!!.broadcastBreakEvent(shooter.usedItemHand) }
            } else {
                damageWithoutBreaking(stack, data.get(GunProp.DURABILITY_PER_SHOOT))
            }
        }

        if (data.get(GunProp.BOLT_ACTION_TIME) > 0) {
            data.closeStrike.set(true)
        }

        if (shooter != null && data.get(GunProp.RECOIL) != 0.0 &&
            !(shooter is Player && DeployedWeaponHandler.isDeployed(shooter))
        ) {
            shooter.deltaMovement =
                shooter.deltaMovement.add(shooter.getViewVector(1f).scale(-data.get(GunProp.RECOIL)))
        }

        val size = data.get(GunProp.SHOOT_POS).positionCount()
        if (size > 0 && !data.get(GunProp.SHOOT_POS).boundUpWithAmmoAmount) {
            data.fireIndex.set((data.fireIndex.get() + 1) % size)
        } else {
            data.fireIndex.reset()
        }

        // TODO 这样搞会在远程遥控火炮的时候，无论隔多远都会摇晃屏幕（恼
//        data.shakePlayers(shooter);
        data.clearTempModifications()

        // 通知所有已装备的 perk：这一发已经打出去了（"每发叠层"类 perk 用）
        for (type in GunData.PERK_TYPES) {
            val instance = data.perk.getInstances(type)
            instance.forEach {
                it.perk.afterShoot(data, it, shooter)
            }
        }
    }

    fun shoot(
        level: ServerLevel,
        shootPosition: Vec3,
        shootDirection: Vec3,
        data: GunData,
        spread: Double,
        zoom: Boolean,
        uuid: UUID?
    ) {
        shoot(ShootParameters(null, null, level, shootPosition, shootDirection, data, spread, zoom, uuid, null))
    }

    fun shoot(data: GunData, shooter: Entity, spread: Double, zoom: Boolean, uuid: UUID?) {
        val server = shooter.level() as? ServerLevel ?: return

        shoot(
            ShootParameters(
                shooter,
                shooter,
                server,
                Vec3(shooter.x, shooter.eyeY, shooter.z),
                shooter.lookAngle,
                data,
                spread,
                zoom,
                uuid,
                null
            )
        )
    }

    fun shoot(data: GunData, shooter: Entity, spread: Double, zoom: Boolean, uuid: UUID?, power: Double) {
        val server = shooter.level() as? ServerLevel ?: return

        shoot(
            ShootParameters(
                shooter,
                shooter,
                server,
                Vec3(shooter.x, shooter.eyeY, shooter.z),
                shooter.lookAngle,
                data,
                spread,
                zoom,
                uuid,
                null,
                power
            )
        )
    }

    fun shoot(data: GunData, shooter: Entity, spread: Double, zoom: Boolean, uuid: UUID?, pos: Vec3?) {
        val server = shooter.level() as? ServerLevel ?: return

        shoot(
            ShootParameters(
                shooter,
                shooter,
                server,
                Vec3(shooter.x, shooter.eyeY, shooter.z),
                shooter.lookAngle,
                data,
                spread,
                zoom,
                uuid,
                pos
            )
        )
    }

    fun shoot(data: GunData, shooter: Entity, spread: Double, zoom: Boolean, uuid: UUID?, pos: Vec3?, power: Double) =
        shoot(data, shooter, spread, zoom, uuid, pos, power, null)

    fun shoot(
        data: GunData,
        shooter: Entity,
        spread: Double,
        zoom: Boolean,
        uuid: UUID?,
        pos: Vec3?,
        power: Double,
        muzzleDirection: Vec3?
    ) {
        val server = shooter.level() as? ServerLevel ?: return

        shoot(
            ShootParameters(
                shooter,
                shooter,
                server,
                Vec3(shooter.x, shooter.eyeY, shooter.z),
                resolveShootDirection(muzzleDirection, shooter),
                data,
                spread,
                zoom,
                uuid,
                pos,
                power
            )
        )
    }

    /**
     * 服务端处理单次开火
     *
     * @param parameters 开火参数
     */
    open fun shoot(parameters: ShootParameters) {
        // One shot writes ammo, bolt/close-strike state, the burst counter and the fire index; batching
        // them into one revision bump instead of one per field. Reads stay immediate (they go through
        // GunData.state).
        parameters.data.batch {
            shootInternal(parameters)
        }
    }

    /**
     * 服务端开火的外层：先过 [GunData.canShoot]，再决定本发要不要走充能射击。
     *
     * 充能档位（`ChargeAction`）只在这一个调用栈里有效，用完立刻复位，因此不会写进 NBT，
     * 也不会污染之后的属性计算。
     */
    private fun shootInternal(parameters: ShootParameters) {
        val data = parameters.data

        if (!data.canShoot(parameters.ammoSupplier)) return

        // 电量够（且按数据要求开着镜）时选中一档充能射击；选不中就是 null，走普通射击
        val chargeAction = data.chargeActionFor(parameters.zoom, parameters.ammoSupplier)
        data.setChargeAction(chargeAction)
        try {
            val correctedDirection = AutoAimHelper.compensatedDirection(parameters)
            val shot = if (correctedDirection == null) parameters else parameters.copy(shootDirection = correctedDirection)
            doShoot(shot, chargeAction)
        } finally {
            data.setChargeAction(null)
        }
    }

    private fun doShoot(parameters: ShootParameters, chargeAction: ChargeAction?) {
        val data = parameters.data
        val shooter = parameters.shooter
        val ammoSupplier = parameters.ammoSupplier
        val zoom = parameters.zoom

        val salvo = VehicleSalvoHandler.plan(parameters, chargeAction?.cost ?: 0)
        if (salvo != null && salvo.positions.isEmpty()) return

        // 开火前事件
        data.item.beforeShoot(parameters)

        val projectileAmount = data.get(GunProp.PROJECTILE_AMOUNT)

        // 生成所有子弹
        val spreadPattern = data.get(GunProp.SPREAD_PATTERN)
        val spreadRotation = data.attachment.getRotation(AttachmentType.MUZZLE)
        val vehicle = ammoSupplier as? VehicleEntity
        val recoilBody = if (parameters.mounted) shooter?.vehicle as? VehicleEntity else vehicle
        fun firePosition(shot: ShootParameters): Boolean {
            val directions = ProjectileSpreadTool.generateDirections(
                this.random, shot.shootDirection, shot.spread, projectileAmount, spreadPattern, spreadRotation
            )
            var fired = 0
            for (index in 0 until projectileAmount) {
                if (!shootBullet(shot.copy(shootDirection = directions[index]))) break
                fired++
            }
            // Use the live muzzle and corrected barrel axis, before the ammo or fire index advances.
            if (recoilBody != null && fired > 0) {
                VehiclePhysics.fireRecoil(recoilBody, data, shot.shootDirection, shot.shootPosition, fired)
            }
            return fired == projectileAmount || (salvo != null && fired > 0)
        }

        if (salvo == null) {
            if (!firePosition(parameters)) return
        } else {
            var fired = 0
            for (shot in salvo.positions) {
                if (!firePosition(shot)) break
                fired++
            }
            if (fired == 0) return
            // afterShoot pays for the first position. Only repeat resource debits, never trigger hooks.
            if (salvo.perPosition) repeat(fired - 1) { consumeShotAmmo(data, ammoSupplier) }
        }

        if (!parameters.mounted && shooter is LivingEntity && parameters.ammoSupplier === shooter && shooter.mainHandItem.item is GunItem) {
            shooter.sendPacketToTrackingThis(GunMuzzleFxMessage(shooter.id, data.id, ActiveGun.isSubWeapon(data)))
        }

        // n连发模式开火数据设置
        if (data.selectedFireModeInfo().mode == FireMode.BURST) {
            val amount = data.burstAmount.get()
            data.burstAmount.set(if (amount == 0) data.get(GunProp.BURST_AMOUNT) - 1 else Math.max(0, amount - 1))
        }

        // 添加热量
        data.update { it.withShotHeat(data.get(GunProp.HEAT_PER_SHOOT), data.get(GunProp.HEAT_COOLDOWN_DELAY)) }

        if (data.item.enableShootTimer()) {
            // 载具射击后的一个特殊记时器
            data.shootTimer.set(Math.min(data.shootTimer.get() + 3, 5))
        }

        // 过热
        if (data.heat.get() >= 100 && !data.overHeat.get()) {
            data.overHeat.set(true)
            if (shooter is ServerPlayer) {
                shooter.playLocalSound(ModSounds.OVERHEAT.get(), 2f, 1f)
            }
        }

        if (parameters.mounted) playMountedFireSounds(parameters) else playFireSounds(data, shooter, zoom)

        // 开火后事件
        vehicle?.afterShoot(data, parameters.shootDirection)
        data.item.afterShoot(parameters)

        // 充能射击成功后才扣电：能走到这里说明子弹确实打出去了
        // （`shootBullet` 返回 false 会在上面的循环里提前 return，那种情况不扣）。
        // 每次扣扳机只算一发，不随 ProjectileAmount 放大。
        if (chargeAction != null) {
            data.getEnergyProvider(ammoSupplier)
                .ifPresent { it.extractEnergy(chargeAction.cost, false) }
        }

        data.save()
    }

    /**
     * 播放开火音效
     */
    open fun playFireSounds(data: GunData, shooter: Entity?, zoom: Boolean) {
        if (shooter == null) return
        playFireSoundsAt(data, shooter, shooter.position(), false)
    }

    open fun playMountedFireSounds(parameters: ShootParameters) {
        val shooter = parameters.shooter ?: return
        playFireSoundsAt(parameters.data, shooter, parameters.shootPosition, true)
    }

    private fun playFireSoundsAt(data: GunData, shooter: Entity, soundPos: Vec3, mounted: Boolean) {
        val serverLevel = shooter.level() as? ServerLevel ?: return

        val pitch = if (data.heat.get() <= 75) 1f else (1 - 0.02 * Math.abs(75 - data.heat.get())).toFloat()

        val perk = data.perk.get(Perk.Type.AMMO)
        if (perk === ModPerks.BEAST_BULLET.get()) {
            val sound = ModSounds.HENG.get()
            if (mounted) serverLevel.playSound(null, soundPos.x, soundPos.y, soundPos.z, sound, SoundSource.PLAYERS, 4f, pitch)
            else shooter.playSound(sound, 4f, pitch)
        }

        val soundRadius = data.get(GunProp.SOUND_RADIUS).toFloat()
        val soundInfo = data.get(GunProp.SOUND_INFO)
        val isSilent = data.isBarrelSilenced()

        val sound3p = when {
            isSilent -> soundInfo.fire3PSilent
            isShatterShot(data) -> soundInfo.fire3PShatter ?: soundInfo.fire3P
            else -> soundInfo.fire3P
        }

        val excludeShooter = shooter as? ServerPlayer
        val thirdPersonVolume = soundRadius * 0.4f

        if (sound3p != null) {
            if (mounted) {
                serverLevel.playSound(
                    excludeShooter, soundPos.x, soundPos.y, soundPos.z, sound3p, SoundSource.PLAYERS, thirdPersonVolume, pitch
                )
            } else {
                SoundTool.playDistantSound(serverLevel, sound3p, soundPos, thirdPersonVolume, pitch, shooter, excludeShooter)
            }
        }

        if (mounted && excludeShooter != null) {
            val sound1p = resolveFire1PSound(data, soundInfo, isSilent)
            if (sound1p != null || sound3p != null) {
                sendPacketTo(
                    excludeShooter,
                    MountedGunSoundMessage(
                        shooter.vehicle?.id ?: -1,
                        soundPos,
                        sound1p?.location,
                        sound3p?.location,
                        0.5f * getCustomSoundRadius(data).coerceAtLeast(1.0).toFloat(),
                        thirdPersonVolume,
                        pitch,
                    )
                )
            }
        }

        if (!isSilent) {
            soundInfo.fire3PFar?.let {
                SoundTool.playDistantSound(
                    serverLevel, it, soundPos, soundRadius * 0.7f, pitch, shooter, excludeShooter
                )
            }

            soundInfo.fire3PVeryFar?.let {
                SoundTool.playDistantSound(
                    serverLevel, it, soundPos, soundRadius, pitch, shooter, excludeShooter
                )
            }
        }
    }

    /**
     * 服务端处理按下开火按键时的额外行为
     */
    fun onFireKeyPress(data: GunData, player: Player, zoom: Boolean) {
        if (data.reload.prepareTimer.get() == 0 && data.reloading() && data.hasEnoughAmmoToShoot(player)) {
            data.forceStop.set(true)
        }
        if (player is ServerPlayer) {
            val dischargeSound = GunResource.compute(data.stack).dischargeSound
            if (dischargeSound != null) {
                player.connection.send(
                    ClientboundStopSoundPacket(dischargeSound.location, SoundSource.PLAYERS)
                )
            }
        }
    }

    /**
     * 服务端处理松开开火按键时的额外行为
     */
    open fun onFireKeyRelease(data: GunData, player: Player, power: Double, zoom: Boolean) {
        if (player is ServerPlayer && data.get(GunProp.SEEK_TYPE) == SeekType.HOLD_FIRE) {
            val stack = data.stack
            val origin = stack.item.descriptionId
            val name = origin.substring(origin.lastIndexOf(".") + 1)
            player.connection.send(ClientboundStopSoundPacket(Mod.loc(name + "_lock"), SoundSource.PLAYERS))
        }
        if (player is ServerPlayer && data.selectedFireModeInfo().isChargeMode()) {
            val chargeSound = GunResource.compute(data.stack).chargeSound
            if (chargeSound != null) {
                player.connection.send(
                    ClientboundStopSoundPacket(chargeSound.location, SoundSource.PLAYERS)
                )
            }
        }
    }

    /**
     * 弹射物实体建好之后、进世界之前的最后一道定制点。
     *
     * 默认什么都不做。留给那些**在标准配置之外还需要设一个自家字段**的枪：走这里而不是整个
     * 重写 [shootBullet]，才能原样拿到弹种解析、`IBulletProperties` 那一串标准属性、perk 回调
     * 与发射逻辑（`javelin` 的顶攻标记就是这么设的 —— 它的 `isTop` 只服务于那一把枪，
     * 不适合塞进上面的 `if (entity is ...)` 链里）。
     *
     * ⚠ 调用点在 `setPos` / `shoot` **之后**、`addFreshEntity` **之前**，此时实体尚未进世界。
     */
    open fun onProjectileCreated(data: GunData, entity: Entity) {}

    /** Shot-aware customization, with the original hook retained for existing weapons. */
    open fun onProjectileCreated(parameters: ShootParameters, entity: Entity) {
        onProjectileCreated(parameters.data, entity)
        if (entity is LaserBeamEntity) {
            entity.prepareShot(parameters.data.get(GunProp.RANGE).toDouble(), parameters.power)
        }
    }

    /**
     * 服务端发射单发子弹
     */
    open fun shootBullet(parameters: ShootParameters): Boolean {
        val data = parameters.data
        val level = parameters.level
        val shootPosition = parameters.shootPosition
        val shootDirection = parameters.shootDirection
        val shooter = parameters.shooter
        val zoom = parameters.zoom
        val uuid = parameters.targetEntityUUID
        val targetPos = parameters.targetPos

        val stack = data.stack

        val projectileInfo = data.get(GunProp.PROJECTILE)
        val projectileType = projectileInfo.itemId
        // `@` 前缀统一：`@empty`/`@ray`/`@melee` 是引擎保留标记，`trim().lowercase().removePrefix("@")`
        // 归一化后，旧数据里的裸写法（`"empty"`/`"ray"`）继续作为兼容别名
        val projectileTypeStr = projectileType.normalizeProjectileMarker()

        if (projectileTypeStr == ProjectileMarker.EMPTY) {
            return true
        } else if (projectileTypeStr == ProjectileMarker.RAY) {
            return this.shootRay(parameters)
        } else if (projectileTypeStr == ProjectileMarker.MELEE) {
            // 近战专属枪械（`"Projectile": "@melee"`）：不开火。
            // 左键在 `ClickEventHandler` 里已经直通近战输入，这里只是防御性早退，
            // 免得其它入口（脚本 / 载具 / 生物用枪）把它当成"未知弹种"静默吞掉。
            return false
        }

        val headshot = data.get(GunProp.HEADSHOT)
        val damage = data.get(GunProp.DAMAGE) * parameters.power.coerceAtLeast(0.0)
        val airVelocity = (data.get(GunProp.VELOCITY) * parameters.power.coerceAtLeast(0.0)).toFloat()
        val bypassArmorRate = data.get(GunProp.BYPASSES_ARMOR)
        val inLiquid = VectorTool.isInLiquid(level, shootPosition)
        val launchSpeedMultiplier = if (inLiquid) {
            data.get(GunProp.UNDERWATER_LAUNCH_SPEED_MULTIPLIER)?.coerceIn(0f, 1f)
        } else null
        val initialVelocity = when {
            launchSpeedMultiplier != null -> airVelocity * launchSpeedMultiplier
            inLiquid -> 2 + 0.05f * airVelocity
            else -> airVelocity
        }

        val entityHolder = AtomicReference<Entity?>()

        EntityType.byString(projectileType).ifPresent { entityType ->
            val entity = entityType.create(level)
            if (entity == null) {
                Mod.LOGGER.warn("Failed to create projectile entity {}", projectileType)
                return@ifPresent
            }

            if (entity is Projectile) {
                entity.owner = shooter
            }

            // SBW子弹弹射物专属属性
            if (entity is ProjectileEntity) {
                entity.setGunItemId(stack)
                entity.aimAssist = data.get(GunProp.AIM_ASSIST)
            }

            // SBW弹射物专属属性
            if (entity is IBulletProperties) {
                with(entity) {
                    setDamage(damage.toFloat())
                    setAllyHealRatio(data.get(GunProp.ALLY_HEAL_RATIO).toFloat())
                    setCustomGravity(data.get(GunProp.GRAVITY).toFloat())
                    setExplosionDamage(data.get(GunProp.EXPLOSION_DAMAGE).toFloat())
                    setExplosionRadius(data.get(GunProp.EXPLOSION_RADIUS).toFloat())
                    setExplosionPenetrationRatio(data.get(GunProp.EXPLOSION_PENETRATION_RATIO).toFloat())
                    setLife(data.get(GunProp.PROJECTILE_LIFE))
                    setHeadShot(headshot.toFloat())
                    setZoom(zoom)
                    setBypassArmorRate(bypassArmorRate.toFloat())
                    setVelocity(initialVelocity)
                    setKnockback(data.get(GunProp.KNOCKBACK))
                    setUnderwaterMotionScale(data.get(GunProp.UNDERWATER_MOTION_SCALE))
                    setPenetrating(data.get(GunProp.PROJECTILE_PENETRATING))
                    setExplosionDestroy(data.get(GunProp.EXPLOSION_DESTROY))
                    setProjectileSplitCount(data.get(GunProp.PROJECTILE_SPLIT_COUNT))
                    setProjectileSplitAmount(data.get(GunProp.PROJECTILE_SPLIT_AMOUNT))
                    setNoHitTicks(data.get(GunProp.NO_HIT_TICKS))
                    setSafeTicks(data.get(GunProp.SAFE_TICKS))
                }
            }

            if (entity is WireGuideMissileEntity && shooter != null && shooter.vehicle != null) {
                entity.setLauncherVehicle(shooter.vehicle!!.getUUID())
            }

            if (entity is SmallCannonShellEntity && data.get(GunProp.SHELL_TYPE) == "AA") {
                entity.antiAir(true)
            }

            if (entity is CannonShellEntity) {
                val type = data.get(GunProp.SHELL_TYPE)
                when (type) {
                    "AP" -> {
                        entity.setType(CannonShellEntity.Type.AP)
                        entity.durability(data.get(GunProp.AP_DURABILITY))
                    }

                    "HE" -> {
                        entity.setType(CannonShellEntity.Type.HE)
                    }

                    "CM" -> {
                        entity.setType(CannonShellEntity.Type.CM)
                        entity.setSpreadAmount(data.get(GunProp.SPREAD_AMOUNT))
                        entity.setSpreadAngle(data.get(GunProp.SPREAD_ANGLE))
                    }

                    "WP" -> {
                        entity.setType(CannonShellEntity.Type.WP)
                        entity.setSpreadAmount(data.get(GunProp.SPREAD_AMOUNT))
                        entity.setSpreadAngle(data.get(GunProp.SPREAD_ANGLE))
                    }
                }
            }

            if (entity is MediumRocketEntity) {
                val type = data.get(GunProp.SHELL_TYPE)
                when (type) {
                    "AP" -> {
                        entity.setType(MediumRocketEntity.Type.AP)
                        entity.durability(data.get(GunProp.AP_DURABILITY))
                    }

                    "HE" -> {
                        entity.setType(MediumRocketEntity.Type.HE)
                    }

                    "CM" -> {
                        entity.setType(MediumRocketEntity.Type.CM)
                        entity.setSpreadAmount(data.get(GunProp.SPREAD_AMOUNT))
                        entity.setSpreadAngle(data.get(GunProp.SPREAD_ANGLE))
                    }
                }
            }

            if (entity is MissileProjectile && shooter != null) {
                val target = EntityFindUtil.findEntity(shooter.level(), uuid.toString())
                if (target != null) {
                    entity.setGuideType(0)
                    entity.setTargetUuid(uuid.toString())
                } else if (targetPos != null) {
                    entity.setGuideType(1)
                    entity.setTargetVec(targetPos)
                }
            }

            val vehicle = shooter?.vehicle as? VehicleEntity
            if (entity is SwarmDroneEntity && vehicle != null) {
                entity.setRotate(vehicle.getTurretVector(0, 1f))
            }

            // 填充其他自定义NBT数据
            if (projectileInfo.data != null) {
                val tag = LaunchableEntityTool.getModifiedTag(
                    projectileInfo,
                    ShootData(
                        shooter?.getUUID(),
                        damage,
                        data.get(GunProp.EXPLOSION_DAMAGE),
                        data.get(GunProp.EXPLOSION_RADIUS),
                        data.get(GunProp.SPREAD)
                    )
                )
                if (tag != null) {
                    entity.load(tag)
                }
            } else if (CustomData.LAUNCHABLE_ENTITY.containsKey(projectileType)) {
                val newInfo = ProjectileInfo(
                    data = CustomData.LAUNCHABLE_ENTITY[projectileType]!!.data
                ).apply {
                    itemId = projectileType
                }

                val tag = LaunchableEntityTool.getModifiedTag(
                    newInfo,
                    ShootData(
                        shooter?.uuid,
                        damage,
                        data.get(GunProp.EXPLOSION_DAMAGE),
                        data.get(GunProp.EXPLOSION_RADIUS),
                        data.get(GunProp.SPREAD)
                    )
                )
                if (tag != null) {
                    entity.load(tag)
                }
            }
            entityHolder.set(entity)
        }

        val entity = entityHolder.get()
        if (entity == null) {
            Mod.LOGGER.warn("Failed to create projectile entity {}", projectileType)
            return false
        }

        if (entity is PerkAwareProjectile) entity.captureShotPerks(data)
        for (type in GunData.PERK_TYPES) {
            val instance = data.perk.getInstances(type)
            instance.forEach {
                it.perk.modifyProjectile(data, it, entity)
            }
        }

        val vehicle = shooter?.rootVehicle
        val velocity = if (vehicle != null && data.get(GunProp.ADD_SHOOTER_DELTA_MOVEMENT)) {
            val vehicleVelocity = (vehicle.deltaMovement.length() * data.get(GunProp.VELOCITY)).toFloat()
            vehicleVelocity * (launchSpeedMultiplier ?: 1f)
        } else {
            initialVelocity
        }

        // 发射任意实体
        val direction = Vec3(shootDirection.x, shootDirection.y, shootDirection.z).normalize()

        entity.setPos(
            shootPosition.x,
            shootPosition.y,
            shootPosition.z
        )

        if (entity is Projectile) {
            entity.shoot(direction.x, direction.y, direction.z, velocity, 0f)
        } else {
            val vec3 = direction.scale(velocity.toDouble())

            entity.deltaMovement = vec3
            entity.hasImpulse = true
            val d0 = vec3.horizontalDistance()
            entity.yRot = (Mth.atan2(vec3.x, vec3.z) * 180f / Math.PI.toFloat()).toFloat()
            entity.xRot = (Mth.atan2(vec3.y, d0) * 180f / Math.PI.toFloat()).toFloat()
            entity.yRotO = entity.yRot
            entity.xRotO = entity.xRot
        }

        // 进世界前的最后一道定制点，见 [onProjectileCreated]
        onProjectileCreated(parameters, entity)

        level.addFreshEntity(entity)
        return true
    }

    open fun shootRay(parameters: ShootParameters): Boolean {
        val shooter = parameters.shooter
        val level = parameters.level
        val data = parameters.data
        val shootPosition = parameters.shootPosition
        val shootDirection = parameters.shootDirection

        if (shooter == null) {
            return false
        }

        val range = data.get(GunProp.RANGE)

        var target: Entity? = null

        val distance = (range * range).toDouble()

        val blockHitResult = shooter.level().clip(
            ClipContext(
                shootPosition, shootPosition.add(shootDirection.scale(range.toDouble())),
                ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, shooter
            )
        )

        val blockPos = blockHitResult.blockPos
        val state = level.getBlockState(blockPos)

        var pos: Vec3? = null

        if (state.canOcclude()) {
            pos = blockHitResult.location
        }

        val toVec = shootPosition.add(shootDirection.x * range, shootDirection.y * range, shootDirection.z * range)
        val aabb = shooter.boundingBox.expandTowards(shootDirection.scale(range.toDouble())).inflate(1.0)
        val entityHitResult = ProjectileUtil.getEntityHitResult(
            shooter,
            shootPosition,
            toVec,
            aabb,
            { p -> !p.isSpectator && p.isAlive && p != shooter && p != shooter.vehicle },
            distance
        )

        var hitPos: Vec3? = null

        if (entityHitResult != null) {
            hitPos = entityHitResult.location
            target = entityHitResult.entity
        }

        if (pos != null && (hitPos == null || shootPosition.distanceToSqr(pos) < shootPosition.distanceToSqr(hitPos))) {
            this.onRayHitBlock(shooter, level, target, data, shootDirection, blockHitResult, pos)
        } else if (hitPos != null) {
            this.rayHitEntity(shooter, target, level, data, hitPos, shootPosition, shootDirection)
        }

        return true
    }

    protected fun rayHitEntity(
        shooter: Entity?,
        target: Entity?,
        level: ServerLevel,
        data: GunData,
        hitPos: Vec3,
        shootPosition: Vec3?,
        shootDirection: Vec3?
    ) {
        if (target != null && target.isAlive) {
            val hitBoxPos = hitPos.subtract(target.position())
            val res: EntityResult = getEntityResult(target, hitBoxPos, hitPos)
            this.onRayHitEntity(shooter, level, data, res, shootPosition, shootDirection)
        }
    }

    open fun onRayHitBlock(
        shooter: Entity?,
        level: ServerLevel,
        target: Entity?,
        data: GunData,
        shootDirection: Vec3?,
        result: BlockHitResult,
        pos: Vec3
    ) {
        val blockPos = result.blockPos
        // 已有微体素损伤的方块不再贴平面弹孔贴花，避免贴花浮空在凹坑/穿孔上方
        if (target == null && !TerrainVoxelDamage.hasDamage(level, blockPos)) {
            val bulletDecalOption = BulletDecalOption(result.direction, blockPos)
            ParticleTool.sendParticle(
                level,
                bulletDecalOption,
                pos.x,
                pos.y,
                pos.z,
                1,
                0.0,
                0.0,
                0.0,
                0.0,
                true
            )
        }
        level.playSound(
            null,
            pos.x,
            pos.y,
            pos.z,
            this.getRayHitBlockSound(data),
            SoundSource.BLOCKS,
            0.7f,
            ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
        )
    }

    open fun getRayHitBlockSound(data: GunData): SoundEvent = SoundEvents.EMPTY

    open fun getRayHitEntitySound(data: GunData): SoundEvent = SoundEvents.EMPTY

    open fun onRayHitEntity(
        shooter: Entity?,
        level: ServerLevel,
        data: GunData,
        result: EntityResult,
        shootPosition: Vec3?,
        shootDirection: Vec3?
    ) {
        val target = result.entity

        val damage = data.get(GunProp.DAMAGE).toFloat()
        val headshot = data.get(GunProp.HEADSHOT).toFloat()

        var type = 0

        if (target is LivingEntity) {
            val iCustomKnockback = ICustomKnockback.getInstance(target)
            iCustomKnockback.`superbWarfare$setKnockbackStrength`(0.0)

            if (result.headshot) {
                target.forceHurt(
                    ModDamageTypes.causeLaserHeadshotDamage(level.registryAccess(), null, shooter),
                    damage * headshot
                )
                type = 1
            } else if (result.legShot) {
                target.forceHurt(
                    ModDamageTypes.causeLaserDamage(level.registryAccess(), null, shooter),
                    damage * 0.5f
                )
            } else {
                target.forceHurt(
                    ModDamageTypes.causeLaserDamage(level.registryAccess(), null, shooter),
                    damage
                )
            }

            target.invulnerableTime = 0

            iCustomKnockback.`superbWarfare$resetKnockbackStrength`()
        } else {
            if (result.headshot) {
                target.forceHurt(
                    ModDamageTypes.causeLaserHeadshotDamage(level.registryAccess(), null, shooter),
                    damage * headshot
                )
                type = 1
            } else if (result.legShot) {
                target.forceHurt(
                    ModDamageTypes.causeLaserDamage(level.registryAccess(), null, shooter),
                    damage * 0.5f
                )
            } else {
                target.forceHurt(
                    ModDamageTypes.causeLaserDamage(level.registryAccess(), null, shooter),
                    damage
                )
            }

            if (target is VehicleEntity) {
                type = 3
            }
        }

        if (shooter is ServerPlayer) {
            shooter.level().playSound(
                null,
                shooter.blockPosition(),
                if (result.headshot) ModSounds.HEADSHOT.get() else ModSounds.INDICATION.get(),
                SoundSource.VOICE,
                0.1f,
                1f
            )
            shooter.sendPacket(ClientIndicatorMessage(type, 5))
        }

        level.playSound(
            null,
            result.hitVec.x,
            result.hitVec.y,
            result.hitVec.z,
            this.getRayHitEntitySound(data),
            SoundSource.PLAYERS,
            0.7f,
            ((2 * Math.random() - 1) * 0.05f + 1.0f).toFloat()
        )
    }

    protected fun randomVec(vec3: Vec3, spread: Double): Vec3 =
        VectorTool.randomSpreadVec(this.random, vec3, spread)

    open fun canEditAttachments(data: GunData) = true

    open fun enableShootTimer() = false

    /**
     * 在切枪之后触发
     */
    open fun onChangeSlot(data: GunData, ammoSupplier: Entity) {
        if (data.get(GunProp.WITHDRAW_AMMO_WHEN_CHANGE_SLOT)) {
            data.withdrawAmmo(ammoSupplier)
        }
    }

    @OnlyIn(Dist.CLIENT)
    override fun getItemScreen(stack: ItemStack, player: Player, hand: InteractionHand): Screen? {
        if (ClientEventHandler.canOpenEditScreen(stack, hand)
            && isHeldWeapon(stack)
            && canEditAttachments(GunData.from(stack))
        ) {
            return WeaponEditScreen(stack)
        }
        return null
    }

    open fun tick(shooter: Entity?, data: GunData, inMainHand: Boolean) {}

    open fun getDefaultData(data: GunData) = GunData.getDefault(data.id)

    open fun getEnergyProvider(data: GunData, ammoSupplier: Entity?): LazyOptional<IEnergyStorage> {
        return data.stack.getCapability(ForgeCapabilities.ENERGY)
    }

    companion object {
        /**
         * 这个物品算不算一把枪
         */
        @JvmStatic
        fun isHeldWeapon(stack: ItemStack?): Boolean {
            if (stack == null || stack.isEmpty) return false
            return (stack.item as? GunItem)?.useAsWeaponInHand() == true
        }

        /**
         * 这个物品现在能不能被当成一把枪来操作
         */
        @JvmStatic
        fun isOperable(stack: ItemStack?): Boolean {
            if (stack == null || stack.isEmpty) return false
            return stack.item is GunItem
        }

        @JvmStatic
        fun resolveShootDirection(muzzleDirection: Vec3?, shooter: Entity): Vec3 {
            val aim = shooter.lookAngle
            if (muzzleDirection == null) return aim
            if (!muzzleDirection.x.isFinite() || !muzzleDirection.y.isFinite() || !muzzleDirection.z.isFinite()) return aim
            if (muzzleDirection.lengthSqr() < 1e-8) return aim

            val direction = muzzleDirection.normalize()
            return if (direction.dot(aim) < MIN_MUZZLE_ALIGNMENT) aim else direction
        }

        /** 配件重量在 json 里缩小的倍数；手感计算按原值算，移速惩罚除外 */
        private const val HANDLING_WEIGHT_SCALE = 5.0

        /** [resolveShootDirection] 的夹角上限（度）：只是"样本是不是疯了"的兜底，见那边的注释 */
        private const val MAX_MUZZLE_DEVIATION_DEGREES = 60.0

        /** 上面那个角度换算成的余弦阈值（`lookAngle` 是单位向量，点积就是夹角余弦） */
        private val MIN_MUZZLE_ALIGNMENT = Math.cos(Math.toRadians(MAX_MUZZLE_DEVIATION_DEGREES))

        protected fun getEntityResult(target: Entity, hitBoxPos: Vec3, hitPos: Vec3): EntityResult {
            var headshot = false
            var legShot = false
            val eyeHeight = target.eyeHeight
            val bodyHeight = target.bbHeight

            if (target is LivingEntity) {
                if (eyeHeight - 0.25 < hitBoxPos.y && hitBoxPos.y < eyeHeight + 0.3) {
                    headshot = true
                }
                if (hitBoxPos.y < 0.33 * bodyHeight) {
                    legShot = true
                }
            }

            return EntityResult(target, hitPos, headshot, legShot)
        }
    }
}
