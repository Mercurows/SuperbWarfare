package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.data.PMC
import com.atsuishio.superbwarfare.data.Prop
import com.atsuishio.superbwarfare.data.SingleOrList
import com.atsuishio.superbwarfare.data.gun.GunData.Companion.getPerkPriority
import com.atsuishio.superbwarfare.data.gun.melee.isMeleeProjectileMarker
import com.atsuishio.superbwarfare.init.ModPerks
import com.atsuishio.superbwarfare.perk.Perk
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceLocation
import net.minecraft.tags.TagKey
import net.minecraftforge.registries.RegistryManager
import kotlin.math.min
import kotlin.reflect.KProperty1

@Suppress("UNUSED")
class GunProp<T, R>(
    prop: KProperty1<DefaultGunData, T>,
    transform: (T) -> R,
    contextTransform: ((GunData, T) -> R)? = null,
) : Prop<GunData, DefaultGunData, T, R, GunProp<T, R>>(prop, transform, contextTransform) {

    override fun toString() = "GunProp[$serializationName]"

    companion object {
        val entries = mutableListOf<GunProp<*, *>>()

        inline fun <reified T> plainProp(
            prop: KProperty1<DefaultGunData, T>,
        ): GunProp<T, T> {
            return GunProp(prop = prop, transform = { it }).also { entries.add(it) }
        }

        inline fun <reified T, R> complexProp(
            prop: KProperty1<DefaultGunData, T>,
            noinline transform: (T) -> R
        ): GunProp<T, R> {
            return GunProp(prop = prop, transform = transform).also { entries.add(it) }
        }

        fun leveledIntProp(
            prop: KProperty1<DefaultGunData, SingleOrList<Int>>,
        ): GunProp<SingleOrList<Int>, Int> {
            return GunProp(
                prop,
                { it.firstOrNull() ?: 0 },
                { data, values -> values.atMagazineLevel(data.magazineLevel()) }
            ).also { entries.add(it) }
        }

        @JvmField
        val MAX_DURABILITY = plainProp(DefaultGunData::maxDurability)

        @JvmField
        val DURABILITY_PER_SHOOT = plainProp(DefaultGunData::durabilityPerShoot)

        @JvmField
        val MAX_ENERGY = plainProp(DefaultGunData::maxEnergy)

        @JvmField
        val MAX_RECEIVE_ENERGY = plainProp(DefaultGunData::maxReceiveEnergy)

        @JvmField
        val MAX_EXTRACT_ENERGY = plainProp(DefaultGunData::maxExtractEnergy)

        @JvmField
        val ENERGY_REGENERATION = plainProp(DefaultGunData::energyRegeneration)

        @JvmField
        val RECOIL_X = plainProp(DefaultGunData::recoilX)

        @JvmField
        val RECOIL_Y = plainProp(DefaultGunData::recoilY)

        @JvmField
        val RECOIL = plainProp(DefaultGunData::recoil)

        @JvmField
        val RECOIL_FORCE = plainProp(DefaultGunData::recoilForce)

        @JvmField
        val RECOIL_FACTOR = plainProp(DefaultGunData::recoilFactor)

        @JvmField
        val SNEAK_KNOCKBACK_RESISTANCE = plainProp(DefaultGunData::sneakKnockbackResistance)

        @JvmField
        val CRAWL_KNOCKBACK_RESISTANCE = plainProp(DefaultGunData::crawlKnockbackResistance)

        @JvmField
        val SHOOT_SHAKE = plainProp(DefaultGunData::shootShake)

        @JvmField
        val SWAY = plainProp(DefaultGunData::sway)

        @JvmField
        val SPRINT_TRANSITION_SPEED = plainProp(DefaultGunData::sprintTransitionSpeed)

        @JvmField
        val SPREAD = plainProp(DefaultGunData::spread)

        @JvmField
        val DAMAGE = plainProp(DefaultGunData::damage)

        @JvmField
        val HEADSHOT = plainProp(DefaultGunData::headshot)

        @JvmField
        val VELOCITY = plainProp(DefaultGunData::velocity)

        @JvmField
        val PROJECTILE_MASS = plainProp(DefaultGunData::projectileMass)

        @JvmField
        val MELEE_DAMAGE = plainProp(DefaultGunData::meleeDamage)

        @JvmField
        val CAN_HARVEST = plainProp(DefaultGunData::canHarvest)

        @JvmField
        val MINE_SPEED = plainProp(DefaultGunData::mineSpeed)

        @JvmField
        val MINEABLE_BLOCK_TAGS = complexProp(DefaultGunData::mineableBlockTags) { tags ->
            tags.mapNotNull { ResourceLocation.tryParse(it.removePrefix("#")) }
                .map { TagKey.create(Registries.BLOCK, it) }
        }

        @JvmField
        val HARVEST_TIER = complexProp(DefaultGunData::harvestTier, ResourceLocation::tryParse)

        @JvmField
        val MELEE_DURATION = plainProp(DefaultGunData::meleeDuration)

        @JvmField
        val MELEE_RANGE = plainProp(DefaultGunData::meleeRange)

        @JvmField
        val MELEE_HEADSHOT = plainProp(DefaultGunData::meleeHeadshot)

        @JvmField
        val MELEE_LEGSHOT = plainProp(DefaultGunData::meleeLegshot)

        @JvmField
        val MELEE_ANGLE = plainProp(DefaultGunData::meleeAngle)

        @JvmField
        val MELEE_COMBO_RESET = plainProp(DefaultGunData::meleeComboReset)

        @JvmField
        val MELEE_CHAIN_WINDOW = plainProp(DefaultGunData::meleeChainWindow)

        @JvmField
        val MELEE_HITBOX = plainProp(DefaultGunData::meleeHitbox)

        @JvmField
        val MELEE_SWEEP = plainProp(DefaultGunData::meleeSweep)

        @JvmField
        val MELEE_ACTIONS = complexProp(DefaultGunData::meleeActions) { it.list }

        @JvmField
        val MELEE_SOUND = complexProp(DefaultGunData::meleeSound) { it }

        @JvmField
        val ZOOM_SPREAD_RATE = plainProp(DefaultGunData::zoomSpreadRate)

        @JvmField
        val SEEK_TIME = plainProp(DefaultGunData::seekTime)

        @JvmField
        val SEEK_ANGLE = plainProp(DefaultGunData::seekAngle)

        @JvmField
        val SEEK_RANGE = plainProp(DefaultGunData::seekRange)

        @JvmField
        val MAX_GUIDED_RANGE = plainProp(DefaultGunData::maxGuidedRange)

        @JvmField
        val CAN_GUIDED_BY_RADAR = plainProp(DefaultGunData::canGuidedByRadar)

        @JvmField
        val AFFECTED_BY_STEALTH_TARGET = plainProp(DefaultGunData::affectedByStealthTarget)

        @JvmField
        val MIN_TARGET_HEIGHT = plainProp(DefaultGunData::minTargetHeight)

        @JvmField
        val MAX_TARGET_HEIGHT = plainProp(DefaultGunData::maxTargetHeight)

        @JvmField
        val RANGE = plainProp(DefaultGunData::range)

        @JvmField
        val MELEE_DAMAGE_TIME =
            plainProp(DefaultGunData::meleeDamageTime)

        @JvmField
        val PROJECTILE = complexProp(DefaultGunData::projectile) { it.value }

        @JvmField
        val PROJECTILE_BONE = plainProp(DefaultGunData::projectileBone)

        @JvmField
        val AMMO_COST_PER_SHOOT = plainProp(DefaultGunData::ammoCostPerShoot)

        @JvmField
        val FUEL_PER_AMMO = plainProp(DefaultGunData::fuelPerAmmo)

        @JvmField
        val PROJECTILE_AMOUNT = plainProp(DefaultGunData::projectileAmount)

        @JvmField
        val SPREAD_PATTERN = plainProp(DefaultGunData::spreadPattern)

        @JvmField
        val WEIGHT = plainProp(DefaultGunData::weight)

        @JvmField
        val DEFAULT_FIRE_MODE =
            complexProp(DefaultGunData::defaultFireMode) { it.ifEmpty { FireMode.SEMI.typeName } }

        @JvmField
        val AVAILABLE_FIRE_MODES =
            complexProp(DefaultGunData::availableFireModes) { it.list.map { l -> l.value } }

        @JvmField
        val FIRE_ACTION = complexProp(DefaultGunData::fireAction) { it?.value }

        @JvmField
        val MAGAZINE = GunProp(
            DefaultGunData::magazine,
            { it.firstOrNull() ?: 0 },
            { data, values ->
                if (values.list.isEmpty() || values.firstOrNull() == 0) {
                    // 第一档为 0 = 这把枪没有弹匣（背包型），与有几档扩容弹匣无关
                    0
                } else if (values.list.size <= 1) {
                    (values.firstOrNull() ?: 0) + data.item.getCustomMagazine(data)
                } else {
                    values.atMagazineLevel(data.magazineLevel())
                }
            }
        ).also { entries.add(it) }

        @JvmField
        val DRUM_LEVELS = complexProp(DefaultGunData::drumLevels) { it }

        @JvmField
        val RELOAD_TYPES = complexProp(DefaultGunData::reloadTypes) { it }

        @JvmField
        val RELOAD_TYPES_WITH_ATTACHMENT = complexProp(DefaultGunData::reloadTypesWithAttachment) { it }

        @JvmField
        val SEEK_TYPE = complexProp(DefaultGunData::seekType) { it ?: SeekType.NONE }

        @JvmField
        val GUN_TYPE = complexProp(DefaultGunData::gunType) { it }

        @JvmField
        val ARM_POSE = plainProp(DefaultGunData::armPose)

        // 注意Nullable
        @JvmField
        val AUTO_RELOAD = plainProp(DefaultGunData::autoReload)

        @JvmField
        val WITHDRAW_AMMO_WHEN_CHANGE_SLOT = plainProp(DefaultGunData::withdrawAmmoWhenChangeSlot)

        @JvmField
        val ZOOM_RELOAD = plainProp(DefaultGunData::zoomReload)

        @JvmField
        val CLEAR_HOLD_PROGRESS_AFTER_SHOOT = plainProp(DefaultGunData::clearHoldProgressAfterShoot)

        @JvmField
        val DEFAULT_ZOOM = plainProp(DefaultGunData::defaultZoom)

        @JvmField
        val MIN_ZOOM = plainProp(DefaultGunData::minZoom)

        @JvmField
        val MAX_ZOOM = plainProp(DefaultGunData::maxZoom)

        @JvmField
        val BURST_AMOUNT = plainProp(DefaultGunData::burstAmount)

        @JvmField
        val BYPASSES_ARMOR = plainProp(DefaultGunData::bypassesArmor)

        @JvmField
        val AMMO_CONSUMER = complexProp(
            DefaultGunData::ammoConsumers
        ) { it.list.map { l -> l.value } }

        @JvmField
        val CHARGE_ACTION = complexProp(
            DefaultGunData::chargeActions
        ) { it.list }

        @JvmField
        val NORMAL_RELOAD_TIME = leveledIntProp(DefaultGunData::normalReloadTime)

        @JvmField
        val EMPTY_RELOAD_TIME = leveledIntProp(DefaultGunData::emptyReloadTime)

        @JvmField
        val BOLT_ACTION_TIME = leveledIntProp(DefaultGunData::boltActionTime)

        @JvmField
        val PREPARE_TIME = leveledIntProp(DefaultGunData::prepareTime)

        @JvmField
        val PREPARE_LOAD_TIME = leveledIntProp(DefaultGunData::prepareLoadTime)

        @JvmField
        val PREPARE_AMMO_LOAD_TIME = leveledIntProp(DefaultGunData::prepareAmmoLoadTime)

        @JvmField
        val PREPARE_EMPTY_TIME = leveledIntProp(DefaultGunData::prepareEmptyTime)

        @JvmField
        val ITERATIVE_TIME = leveledIntProp(DefaultGunData::iterativeTime)

        @JvmField
        val ITERATIVE_AMMO_LOAD_TIME = leveledIntProp(DefaultGunData::iterativeAmmoLoadTime)

        @JvmField
        val ITERATIVE_LOAD_AMOUNT = plainProp(DefaultGunData::iterativeLoadAmount)

        @JvmField
        val FINISH_TIME = leveledIntProp(DefaultGunData::finishTime)

        @JvmField
        val BURST_COOLDOWN = plainProp(DefaultGunData::burstCooldown)

        @JvmField
        val RPM_ADD_AFTER_SHOOT = plainProp(DefaultGunData::rpmAddAfterShoot)

        @JvmField
        val CUSTOM_RPM_MIN = plainProp(DefaultGunData::minCustomRpm)

        @JvmField
        val CUSTOM_RPM_MAX = plainProp(DefaultGunData::maxCustomRpm)

        @JvmField
        val SOUND_RADIUS = plainProp(DefaultGunData::soundRadius)

        @JvmField
        val RPM = plainProp(DefaultGunData::rpm)

        /** 同时作用于最终射速与近战挥击的时长、命中时间。 */
        @JvmField
        val RPM_MULTIPLIER = plainProp(DefaultGunData::rpmMultiplier)

        @JvmField
        val EXPLOSION_DAMAGE = plainProp(DefaultGunData::explosionDamage)

        @JvmField
        val EXPLOSION_RADIUS = plainProp(DefaultGunData::explosionRadius)

        @JvmField
        val EXPLOSION_PENETRATION_RATIO = plainProp(DefaultGunData::explosionPenetrationRatio)

        @JvmField
        val GRAVITY = plainProp(DefaultGunData::gravity)

        @JvmField
        val SHOOT_DELAY = plainProp(DefaultGunData::shootDelay)

        @JvmField
        val SHOOT_DELAY_TIME = plainProp(DefaultGunData::shootDelayTime)

        @JvmField
        val HEAT_PER_SHOOT = plainProp(DefaultGunData::heatPerShoot)

        @JvmField
        val NATURAL_COOLDOWN = plainProp(DefaultGunData::naturalCooldown)

        @JvmField
        val HEAT_COOLDOWN_DELAY = plainProp(DefaultGunData::heatCooldownDelay)

        @JvmField
        val IN_WATER_COOLDOWN_RATE = plainProp(DefaultGunData::inWaterCooldownRate)

        @JvmField
        val IN_SNOW_COOLDOWN_RATE = plainProp(DefaultGunData::inSnowCooldownRate)

        @JvmField
        val IN_FIRE_COOLDOWN_RATE = plainProp(DefaultGunData::inFireCooldownRate)

        @JvmField
        val IN_LAVA_COOLDOWN_RATE = plainProp(DefaultGunData::inLavaCooldownRate)

        @JvmField
        val USE_NACELLE_CAMERA = plainProp(DefaultGunData::useNacelleCamera)

        @JvmField
        val OPEN_BOLT = plainProp(DefaultGunData::openBolt)

        @JvmField
        val HAS_BARREL_BULLET = plainProp(DefaultGunData::hasBarrelBullet)

        @JvmField
        val TACTICAL_RELOAD = plainProp(DefaultGunData::tacticalReload)

        @JvmField
        val DRAW_TIME = plainProp(DefaultGunData::drawTime)

        @JvmField
        val HAS_BIPOD = plainProp(DefaultGunData::hasBipod)

        @JvmField
        val DEPLOYABLE = plainProp(DefaultGunData::deployable)

        @JvmField
        val STAND_BEHIND = plainProp(DefaultGunData::standBehind)

        @JvmField
        val ZOOM_TIME = plainProp(DefaultGunData::zoomTime)

        @JvmField
        val AVAILABLE_PERKS = complexProp(DefaultGunData::availablePerks) {
            val availablePerks = mutableListOf<Perk>()
            val perkNames = it.list.ifEmpty { return@complexProp availablePerks }

            val sortedNames = perkNames.distinct().sortedWith { s1, s2 ->
                val p1 = getPerkPriority(s1)
                val p2 = getPerkPriority(s2)
                if (p1 != p2) {
                    return@sortedWith p1.compareTo(p2)
                } else {
                    return@sortedWith s1.compareTo(s2)
                }
            }

            val perks = RegistryManager.ACTIVE.getRegistry(ModPerks.PERK_KEY).getEntries()

            val perkValues = perks.mapNotNull { obj -> obj?.value }
            val perkKeys = perks.mapNotNull { perk -> perk?.key?.location().toString() }

            for (name in sortedNames) {
                if (name.startsWith("@")) {
                    when (name.substring(1)) {
                        "Ammo" -> Perk.Type.AMMO
                        "Functional" -> Perk.Type.FUNCTIONAL
                        "Damage" -> Perk.Type.DAMAGE
                        else -> null
                    }?.let { type ->
                        availablePerks.addAll(perkValues.filter { perk -> perk.type == type })
                    }
                } else if (name.startsWith("!")) {
                    val n = name.substring(1)
                    val index = perkKeys.indexOf(n)
                    if (index != -1) {
                        availablePerks.remove(perkValues[index])
                    } else {
                        Mod.LOGGER.info("Perk {} not found", n)
                    }
                } else {
                    val index = perkKeys.indexOf(name)
                    if (index != -1) {
                        availablePerks.add(perkValues[index])
                    } else {
                        Mod.LOGGER.info("Perk {} not found", name)
                    }
                }
            }
            return@complexProp availablePerks.toList()
        }

        @JvmField
        val ICON = complexProp(DefaultGunData::icon) { it }

        @JvmField
        val CROSSHAIR = complexProp(DefaultGunData::crosshair) { it.ifEmpty { "@GunDefault" } }

        @JvmField
        val CROSSHAIR_ZOOMING = complexProp(DefaultGunData::crosshairZooming) { it.ifEmpty { "@Empty" } }

        @JvmField
        val CROSSHAIR_COLOR = complexProp(DefaultGunData::crosshairColor) { it }

        // 注意Nullable
        @JvmField
        val NAME = plainProp(DefaultGunData::name)

        @JvmField
        val SHOOT_POS = complexProp(DefaultGunData::shootPos) { it }

        @JvmField
        val CAMERA_POS = plainProp(DefaultGunData::cameraPos)

        @JvmField
        val SEEK_WEAPON_INFO = plainProp(DefaultGunData::seekWeaponInfo)

        @JvmField
        val PROJECTILE_DUMMY_INFO = plainProp(DefaultGunData::projectileDummyInfo)

        @JvmField
        val SOUND_INFO = complexProp(DefaultGunData::soundInfo) { it }

        @JvmField
        val RAIL_INFO = complexProp(DefaultGunData::railInfo) { it }

        @JvmField
        val SHOOT_ANIMATION = plainProp(DefaultGunData::shootAnimation)

        /** 载具武器动画配置（开火动画等） */
        @JvmField
        val ANIMATIONS = plainProp(DefaultGunData::animations)

        /** 载具武器：是否在射击点播放枪口火光 */
        @JvmField
        val HAS_MUZZLE_FLASH = plainProp(DefaultGunData::hasMuzzleFlash)

        /** 载具武器：枪口火光大小倍率 */
        @JvmField
        val MUZZLE_FLASH_SIZE = plainProp(DefaultGunData::muzzleFlashSize)

        @JvmField
        val MUZZLE_LIGHT_COLOR = complexProp(DefaultGunData::muzzleLightColor) { it }

        @JvmField
        val LASER_EFFECT = complexProp(DefaultGunData::laserEffect) { it?.bounded() }

        @JvmField
        val SALVO = complexProp(DefaultGunData::salvo) { it.bounded() }

        @JvmField
        val RAY = complexProp(DefaultGunData::ray) { it.bounded() }

        @JvmField
        val SPREAD_AMOUNT = plainProp(DefaultGunData::spreadAmount)

        @JvmField
        val SPREAD_ANGLE = plainProp(DefaultGunData::spreadAngle)

        @JvmField
        val ADD_SHOOTER_DELTA_MOVEMENT = plainProp(DefaultGunData::addShooterDeltaMovement)

        @JvmField
        val SHELL_TYPE = plainProp(DefaultGunData::shellType)

        @JvmField
        val PROJECTILE_LIFE = plainProp(DefaultGunData::projectileLife)

        @JvmField
        val PROJECTILE_PENETRATING = plainProp(DefaultGunData::projectilePenetrating)

        @JvmField
        val AIM_ASSIST = plainProp(DefaultGunData::aimAssist)

        @JvmField
        val AUTO_AIM = plainProp(DefaultGunData::autoAim)

        @JvmField
        val AUTO_AIM_RANGE = plainProp(DefaultGunData::autoAimRange)

        @JvmField
        val ALLY_HEAL_RATIO = plainProp(DefaultGunData::allyHealRatio)

        @JvmField
        val PROJECTILE_SPLIT_COUNT = plainProp(DefaultGunData::projectileSplitCount)

        @JvmField
        val PROJECTILE_SPLIT_AMOUNT = plainProp(DefaultGunData::projectileSplitAmount)

        @JvmField
        val NO_HIT_TICKS = plainProp(DefaultGunData::noHitTicks)

        @JvmField
        val SAFE_TICKS = plainProp(DefaultGunData::safeTicks)

        @JvmField
        val AP_DURABILITY = plainProp(DefaultGunData::apDurability)

        @JvmField
        val UNDERWATER_MOTION_SCALE = plainProp(DefaultGunData::underwaterMotionScale)

        @JvmField
        val UNDERWATER_LAUNCH_SPEED_MULTIPLIER = plainProp(DefaultGunData::underwaterLaunchSpeedMultiplier)

        @JvmField
        val EXPLOSION_DESTROY = plainProp(DefaultGunData::explosionDestroy)

        @JvmField
        val KNOCKBACK = plainProp(DefaultGunData::knockback)

        @JvmField
        val EXP_MULTIPLIER = plainProp(DefaultGunData::expMultiplier)

        @JvmField
        val PROJECTILE_LIFESTEAL = plainProp(DefaultGunData::projectileLifesteal)

        @JvmField
        val MELEE_LIFESTEAL = plainProp(DefaultGunData::meleeLifesteal)

        @JvmField
        val MELEE_DAMAGE_TYPE = plainProp(DefaultGunData::meleeDamageType)

        @JvmField
        val MELEE_HEADSHOT_DAMAGE_TYPE = plainProp(DefaultGunData::meleeHeadshotDamageType)

        @JvmField
        val RIGHT_CLICK_ACTION = plainProp(DefaultGunData::rightClickAction)

        @JvmField
        val BAYONET_CHARGE = plainProp(DefaultGunData::bayonetCharge)

        @JvmField
        val CONSUME_ON_MELEE_HIT = plainProp(DefaultGunData::consumeOnMeleeHit)

        // TODO 会不会有点屎...
        fun modifyProperty(modifier: PMC<GunData, DefaultGunData>) = with(modifier) {
            modify(MAX_DURABILITY) { it.coerceAtLeast(0) }
            modify(DURABILITY_PER_SHOOT) { it.coerceAtLeast(0) }
            modify(MAX_ENERGY) { it.coerceAtLeast(0) }
            modify(MAX_RECEIVE_ENERGY) {
                val maxEnergy = modifier[MAX_ENERGY]
                val value = it.coerceIn(-1, maxEnergy)
                if (value < 0) maxEnergy else value
            }
            modify(MAX_EXTRACT_ENERGY) {
                val maxEnergy = modifier[MAX_ENERGY]
                val value = it.coerceIn(-1, maxEnergy)
                if (value < 0) maxEnergy else value
            }
            modify(ENERGY_REGENERATION) { it.coerceAtLeast(0) }

            modify(MELEE_DURATION) { it.coerceAtLeast(1) }
            modify(MELEE_ANGLE) { it.coerceIn(1, 180) }
            modify(MELEE_RANGE) { it.coerceAtLeast(0.0) }
            modify(MELEE_COMBO_RESET) { it.coerceAtLeast(0) }
            modify(MELEE_CHAIN_WINDOW) { it.coerceAtLeast(0) }
            modify(MELEE_HEADSHOT) { it.coerceAtLeast(0.0) }
            modify(MELEE_LEGSHOT) { it.coerceAtLeast(0.0) }
            modify(ZOOM_SPREAD_RATE) { it.coerceIn(0.0, 1.0) }
            modify(NO_HIT_TICKS) { it.coerceAtLeast(0) }
            modify(SAFE_TICKS) { it.coerceAtLeast(0) }
            modify(RANGE) { it.coerceAtLeast(1) }
            modify(MELEE_DAMAGE_TIME) { min(modifier[MELEE_DURATION] - 1, it) }
            modify(AMMO_COST_PER_SHOOT) { it.coerceAtLeast(0) }
            modify(FUEL_PER_AMMO) { it.coerceAtLeast(0) }
            modify(PROJECTILE_AMOUNT) { it.coerceAtLeast(0) }
            modify(AIM_ASSIST) { it.coerceIn(-100, 100) }
            modify(AUTO_AIM_RANGE) { if (it.isFinite()) it.coerceAtLeast(0.0) else 0.0 }
            modify(ALLY_HEAL_RATIO) { if (it.isFinite()) it.coerceAtLeast(0.0) else 0.0 }
            modify(PROJECTILE_SPLIT_COUNT) { it.coerceAtLeast(0) }
            modify(PROJECTILE_SPLIT_AMOUNT) { it.coerceAtLeast(0) }
            modify(WEIGHT) { it.coerceAtLeast(1.0) }
            modify(SWAY) { it.coerceAtLeast(0.0) }
            modify(SPRINT_TRANSITION_SPEED) { it.coerceIn(0.1, 10.0) }
            modify(SNEAK_KNOCKBACK_RESISTANCE) { it.coerceIn(0.0, 1.0) }
            modify(CRAWL_KNOCKBACK_RESISTANCE) { it.coerceIn(0.0, 1.0) }
            modify(STAND_BEHIND) { it.coerceAtLeast(0.0) }

            modify(MAGAZINE) {
                if (modifier[PROJECTILE].itemId.isMeleeProjectileMarker() ||
                    (modifier[PROJECTILE_AMOUNT] <= 0 && modifier[MELEE_DAMAGE] > 0)
                ) {
                    0
                } else {
                    it.coerceAtLeast(0)
                }
            }

            modify(BURST_AMOUNT) { it.coerceAtLeast(0) }
            modify(RPM) { it.coerceIn(1, 114514) }
            modify(RPM_MULTIPLIER) { it.coerceAtLeast(0.0) }
            modify(EXPLOSION_PENETRATION_RATIO) { it.coerceIn(0.0, 100.0) }
            modify(UNDERWATER_MOTION_SCALE) { it.coerceIn(0.0f, 1.0f) }
            modify(KNOCKBACK) { it.coerceIn(-10.0f, 10.0f) }

            modify(DRAW_TIME) { it.coerceAtLeast(1) }
            modify(ZOOM_TIME) { it.coerceAtLeast(1) }

            modify(EXP_MULTIPLIER) { it.coerceAtLeast(0.0) }
            modify(PROJECTILE_LIFESTEAL) { it.coerceAtLeast(0.0) }
            modify(MELEE_LIFESTEAL) { it.coerceAtLeast(0.0) }

            modify(BAYONET_CHARGE) {
                it.copy(
                    duration = it.duration.coerceAtLeast(0),
                    speed = it.speed.coerceAtLeast(0),
                    cooldown = it.cooldown.coerceAtLeast(0),
                    // 负数是"跟随动作表"的哨兵值，只把更负的压回来
                    strikeDuration = it.strikeDuration.coerceAtLeast(-1),
                    strikeHitTime = it.strikeHitTime.coerceAtLeast(-1),
                    strikeDamage = it.strikeDamage.coerceAtLeast(-1.0),
                )
            }
        }
    }
}
