package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.data.ModColor
import com.atsuishio.superbwarfare.data.Prop
import com.atsuishio.superbwarfare.data.SingleOrList
import com.atsuishio.superbwarfare.data.StringOrObject
import com.atsuishio.superbwarfare.data.gun.melee.MeleeAction
import com.atsuishio.superbwarfare.data.gun.melee.MeleeHitbox
import com.atsuishio.superbwarfare.data.gun.melee.MeleeSweep
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3

/**
 * 把 PMC 的差量一次性写回一份**新的** [DefaultGunData]。
 *
 * 全部属性合并进**一次**编译器生成的 `copy(...)`——无反射、无 JSON、与差量里有几项无关。
 *
 * 只处理能忠实写回的属性（`plainProp`：结果类型 == 字段类型）。以下两类会被跳过：
 * - `leveledIntProp`（`Magazine`、`BoltActionTime` 及各种换弹时间）：结果是按弹匣等级解析出的
 *   单个 Int，而字段是等级表，写回会把多等级数据压平；
 * - 尚未列入本函数的属性。
 *
 * 跳过**不会改变行为**：读取路径是"先查 diff、再查 computed"，没被写回的值依然生效，
 * 只是这份 computed 值还不完整。
 *
 * 近战那一组（`MeleeDamage`/`MeleeRange`/`MeleeDamageTime` + 新增的
 * `MeleeComboReset`/`MeleeHitbox`/`MeleeSweep`/`MeleeActions`）已经补进本清单——
 * 它们此前被漏掉，导致「配件/弹种 override 生效过一次之后又被 computed 覆盖回去」这类隐患。
 *
 * TODO 目前跳过的属性是静默的；下一步会把"差量里有、本函数没写回"的属性名在开发环境打成日志，
 * 用来把这份清单补全（也顺手把 KSP 生成的版本替换掉本文件）。
 */
fun DefaultGunData.withOverrides(diff: Map<out Prop<*, *, *, *, *>, Any?>): DefaultGunData {
    if (diff.isEmpty()) return this

    fun num(prop: Prop<*, *, *, *, *>, fallback: Double): Double = (diff[prop] as? Number)?.toDouble() ?: fallback
    fun int(prop: Prop<*, *, *, *, *>, fallback: Int): Int = (diff[prop] as? Number)?.toInt() ?: fallback
    fun flt(prop: Prop<*, *, *, *, *>, fallback: Float): Float = (diff[prop] as? Number)?.toFloat() ?: fallback
    fun bool(prop: Prop<*, *, *, *, *>, fallback: Boolean?): Boolean? =
        if (diff.containsKey(prop)) diff[prop] as? Boolean else fallback

    return copy(
        maxDurability = int(GunProp.MAX_DURABILITY, maxDurability),
        durabilityPerShoot = int(GunProp.DURABILITY_PER_SHOOT, durabilityPerShoot),
        maxEnergy = int(GunProp.MAX_ENERGY, maxEnergy),
        maxReceiveEnergy = int(GunProp.MAX_RECEIVE_ENERGY, maxReceiveEnergy),
        maxExtractEnergy = int(GunProp.MAX_EXTRACT_ENERGY, maxExtractEnergy),
        energyRegeneration = int(GunProp.ENERGY_REGENERATION, energyRegeneration),
        recoilX = num(GunProp.RECOIL_X, recoilX),
        recoilY = num(GunProp.RECOIL_Y, recoilY),
        sneakKnockbackResistance = num(GunProp.SNEAK_KNOCKBACK_RESISTANCE, sneakKnockbackResistance),
        crawlKnockbackResistance = num(GunProp.CRAWL_KNOCKBACK_RESISTANCE, crawlKnockbackResistance),
        shootShake = if (diff.containsKey(GunProp.SHOOT_SHAKE)) diff[GunProp.SHOOT_SHAKE] as? SerializedVec3 else shootShake,
        spread = num(GunProp.SPREAD, spread),
        damage = num(GunProp.DAMAGE, damage),
        headshot = num(GunProp.HEADSHOT, headshot),
        velocity = num(GunProp.VELOCITY, velocity),
        projectileMass = (diff.getOrDefault(GunProp.PROJECTILE_MASS, projectileMass) as? Number)?.toDouble(),
        meleeDuration = int(GunProp.MELEE_DURATION, meleeDuration),
        meleeAngle = int(GunProp.MELEE_ANGLE, meleeAngle),
        meleeDamage = num(GunProp.MELEE_DAMAGE, meleeDamage),
        canHarvest = (diff[GunProp.CAN_HARVEST] as? Boolean) ?: canHarvest,
        mineSpeed = flt(GunProp.MINE_SPEED, mineSpeed),
        meleeRange = num(GunProp.MELEE_RANGE, meleeRange),
        meleeHeadshot = num(GunProp.MELEE_HEADSHOT, meleeHeadshot),
        meleeLegshot = num(GunProp.MELEE_LEGSHOT, meleeLegshot),
        meleeDamageTime = int(GunProp.MELEE_DAMAGE_TIME, meleeDamageTime),
        meleeComboReset = int(GunProp.MELEE_COMBO_RESET, meleeComboReset),
        meleeChainWindow = int(GunProp.MELEE_CHAIN_WINDOW, meleeChainWindow),
        meleeHitbox = if (diff.containsKey(GunProp.MELEE_HITBOX)) {
            diff[GunProp.MELEE_HITBOX] as? MeleeHitbox
        } else {
            meleeHitbox
        },
        meleeSweep = if (diff.containsKey(GunProp.MELEE_SWEEP)) {
            diff[GunProp.MELEE_SWEEP] as? MeleeSweep
        } else {
            meleeSweep
        },
        meleeActions = if (diff.containsKey(GunProp.MELEE_ACTIONS)) {
            (diff[GunProp.MELEE_ACTIONS] as? List<MeleeAction>)?.let { SingleOrList(it.toMutableList()) }
                ?: meleeActions
        } else {
            meleeActions
        },
        zoomSpreadRate = num(GunProp.ZOOM_SPREAD_RATE, zoomSpreadRate),
        range = int(GunProp.RANGE, range),
        ammoCostPerShoot = int(GunProp.AMMO_COST_PER_SHOOT, ammoCostPerShoot),
        fuelPerAmmo = int(GunProp.FUEL_PER_AMMO, fuelPerAmmo),
        projectileAmount = int(GunProp.PROJECTILE_AMOUNT, projectileAmount),
        fireAction = (diff[GunProp.FIRE_ACTION] as? FireActionInfo)?.let(::StringOrObject) ?: fireAction,
        projectilePenetrating = (diff[GunProp.PROJECTILE_PENETRATING] as? Boolean) ?: projectilePenetrating,
        aimAssist = int(GunProp.AIM_ASSIST, aimAssist),
        autoAim = (diff[GunProp.AUTO_AIM] as? Boolean) ?: autoAim,
        autoAimRange = num(GunProp.AUTO_AIM_RANGE, autoAimRange),
        allyHealRatio = num(GunProp.ALLY_HEAL_RATIO, allyHealRatio),
        projectileSplitCount = int(GunProp.PROJECTILE_SPLIT_COUNT, projectileSplitCount),
        projectileSplitAmount = int(GunProp.PROJECTILE_SPLIT_AMOUNT, projectileSplitAmount),
        noHitTicks = int(GunProp.NO_HIT_TICKS, noHitTicks),
        safeTicks = int(GunProp.SAFE_TICKS, safeTicks),
        spreadPattern = if (diff.containsKey(GunProp.SPREAD_PATTERN)) {
            diff[GunProp.SPREAD_PATTERN] as? ProjectileSpreadPattern
        } else {
            spreadPattern
        },
        weight = num(GunProp.WEIGHT, weight),
        autoReload = bool(GunProp.AUTO_RELOAD, autoReload),
        defaultZoom = num(GunProp.DEFAULT_ZOOM, defaultZoom),
        minZoom = num(GunProp.MIN_ZOOM, minZoom),
        maxZoom = num(GunProp.MAX_ZOOM, maxZoom),
        burstAmount = int(GunProp.BURST_AMOUNT, burstAmount),
        bypassesArmor = num(GunProp.BYPASSES_ARMOR, bypassesArmor),
        soundRadius = num(GunProp.SOUND_RADIUS, soundRadius),
        rpm = int(GunProp.RPM, rpm),
        rpmMultiplier = num(GunProp.RPM_MULTIPLIER, rpmMultiplier),
        rpmAddAfterShoot = int(GunProp.RPM_ADD_AFTER_SHOOT, rpmAddAfterShoot),
        minCustomRpm = int(GunProp.CUSTOM_RPM_MIN, minCustomRpm),
        maxCustomRpm = int(GunProp.CUSTOM_RPM_MAX, maxCustomRpm),
        explosionDamage = num(GunProp.EXPLOSION_DAMAGE, explosionDamage),
        explosionRadius = num(GunProp.EXPLOSION_RADIUS, explosionRadius),
        explosionPenetrationRatio = num(GunProp.EXPLOSION_PENETRATION_RATIO, explosionPenetrationRatio),
        heatPerShoot = num(GunProp.HEAT_PER_SHOOT, heatPerShoot),
        naturalCooldown = num(GunProp.NATURAL_COOLDOWN, naturalCooldown),
        heatCooldownDelay = int(GunProp.HEAT_COOLDOWN_DELAY, heatCooldownDelay),
        drawTime = int(GunProp.DRAW_TIME, drawTime),
        zoomTime = int(GunProp.ZOOM_TIME, zoomTime),
        underwaterMotionScale = flt(GunProp.UNDERWATER_MOTION_SCALE, underwaterMotionScale),
        underwaterLaunchSpeedMultiplier = (
            diff.getOrDefault(GunProp.UNDERWATER_LAUNCH_SPEED_MULTIPLIER, underwaterLaunchSpeedMultiplier) as? Number
        )?.toFloat(),
        soundInfo = if (diff.containsKey(GunProp.SOUND_INFO)) {
            diff[GunProp.SOUND_INFO] as? SoundInfo ?: soundInfo
        } else {
            soundInfo
        },
        railInfo = if (diff.containsKey(GunProp.RAIL_INFO)) {
            diff[GunProp.RAIL_INFO] as? RailInfo ?: railInfo
        } else {
            railInfo
        },
        shootAnimation = if (diff.containsKey(GunProp.SHOOT_ANIMATION)) {
            diff[GunProp.SHOOT_ANIMATION] as? String
        } else {
            shootAnimation
        },
        meleeSound = if (diff.containsKey(GunProp.MELEE_SOUND)) {
            diff[GunProp.MELEE_SOUND] as? MeleeSound ?: meleeSound
        } else {
            meleeSound
        },
        expMultiplier = num(GunProp.EXP_MULTIPLIER, expMultiplier),
        projectileLifesteal = num(GunProp.PROJECTILE_LIFESTEAL, projectileLifesteal),
        meleeLifesteal = num(GunProp.MELEE_LIFESTEAL, meleeLifesteal),
        meleeDamageType = if (diff.containsKey(GunProp.MELEE_DAMAGE_TYPE)) {
            diff[GunProp.MELEE_DAMAGE_TYPE] as? String ?: meleeDamageType
        } else {
            meleeDamageType
        },
        meleeHeadshotDamageType = if (diff.containsKey(GunProp.MELEE_HEADSHOT_DAMAGE_TYPE)) {
            diff[GunProp.MELEE_HEADSHOT_DAMAGE_TYPE] as? String ?: meleeHeadshotDamageType
        } else {
            meleeHeadshotDamageType
        },
        rightClickAction = if (diff.containsKey(GunProp.RIGHT_CLICK_ACTION)) {
            diff[GunProp.RIGHT_CLICK_ACTION] as? RightClickAction ?: rightClickAction
        } else {
            rightClickAction
        },
        muzzleLightColor = if (diff.containsKey(GunProp.MUZZLE_LIGHT_COLOR)) {
            diff[GunProp.MUZZLE_LIGHT_COLOR] as? ModColor
        } else muzzleLightColor,
        laserEffect = if (diff.containsKey(GunProp.LASER_EFFECT)) {
            (diff[GunProp.LASER_EFFECT] as? LaserEffectInfo)?.bounded()
        } else laserEffect,
        salvo = (diff[GunProp.SALVO] as? SalvoInfo)?.bounded() ?: salvo,
        ray = (diff[GunProp.RAY] as? RayInfo)?.bounded() ?: ray,
        bayonetCharge = if (diff.containsKey(GunProp.BAYONET_CHARGE)) {
            diff[GunProp.BAYONET_CHARGE] as? BayonetChargeInfo ?: bayonetCharge
        } else {
            bayonetCharge
        },
    )
}
