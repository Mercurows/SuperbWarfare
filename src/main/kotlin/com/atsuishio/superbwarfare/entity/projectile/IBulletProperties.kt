package com.atsuishio.superbwarfare.entity.projectile

import com.atsuishio.superbwarfare.tools.CustomExplosion
import net.minecraft.world.effect.MobEffectInstance

/**
 * 子弹属性接口 — 定义投射物的核心数据的 getter/setter 方法。
 *
 * 实现类需覆盖对应方法。部分方法提供默认实现。
 */
interface IBulletProperties {
    // 伤害值
    fun getDamage(): Float
    fun setDamage(value: Float)

    // 命中队友时将伤害转为治疗的倍率，0 表示关闭
    fun getAllyHealRatio(): Float = 0f
    fun setAllyHealRatio(value: Float) {}

    // 爆炸伤害
    fun getExplosionDamage(): Float = 0f
    fun setExplosionDamage(value: Float) {}

    // 爆炸半径
    fun getExplosionRadius(): Float = 0f
    fun setExplosionRadius(value: Float) {}

    // 爆炸的掩体穿透比例（百分比）：躲在掩体后仍会受到的爆炸伤害比例
    fun getExplosionPenetrationRatio(): Float = CustomExplosion.DEFAULT_PENETRATION_RATIO
    fun setExplosionPenetrationRatio(value: Float) {}

    // 弹射物存活时间
    fun getLife(): Int = 40
    fun setLife(value: Int) {}

    // 爆头倍率
    fun getHeadShot(): Float = 1f
    fun setHeadShot(value: Float) {}

    // 打腿倍率
    fun getLegShot(): Float = 0.5f
    fun setLegShot(value: Float) {}

    // 穿甲倍率
    fun getBypassArmorRate(): Float = 0.0f
    fun setBypassArmorRate(value: Float) {}

    // 击退力度
    fun getKnockback(): Float = 0.05f
    fun setKnockback(value: Float) {}

    // 发射初速度
    fun getVelocity(): Float = 1f
    fun setVelocity(value: Float) {}

    // 是否为野兽弹
    fun isBeast(): Boolean = false
    fun setBeast(value: Boolean) {}

    // 是否属于瞄准发射
    fun isZoom(): Boolean = false
    fun setZoom(value: Boolean) {}

    // 是否强制击退
    fun isForceKnockback(): Boolean = false
    fun setForceKnockback(value: Boolean) {}

    // 造成的燃烧等级
    fun getFireLevel(): Int = 0
    fun setFireLevel(value: Int) {}

    // 是否为龙息弹
    fun isDragonBreath(): Boolean = false
    fun setDragonBreath(value: Boolean) {}

    // 是否能穿墙
    fun isPenetrating(): Boolean = false
    fun setPenetrating(value: Boolean) {}

    // 颜色
    fun setRGB(rgb: FloatArray) {}
    fun getRGB(): FloatArray = floatArrayOf(DEFAULT_R, DEFAULT_G, DEFAULT_B)

    fun setEffects(effects: List<MobEffectInstance>) {}
    fun getEffects(): Set<MobEffectInstance> = hashSetOf()

    fun getCustomGravity(): Float = 0f
    fun setCustomGravity(gravity: Float) {}

    // 水下动量系数
    fun getUnderwaterMotionScale(): Float = 0.75f
    fun setUnderwaterMotionScale(value: Float) {}

    // 是否造成爆炸破坏
    fun hasExplosionDestroy(): Boolean = true
    fun setExplosionDestroy(value: Boolean) {}

    // 投射物分裂次数，爆炸消失后分裂出的产物再减一，0 表示不分裂
    fun getProjectileSplitCount(): Int = 0
    fun setProjectileSplitCount(value: Int) {}

    // 每次分裂出的产物个数
    fun getProjectileSplitAmount(): Int = 4
    fun setProjectileSplitAmount(value: Int) {}

    // tickCount 小于这个值时，不触发 onHit 判定
    fun getNoHitTicks(): Int = 0
    fun setNoHitTicks(value: Int) {}

    // 发射后的前 SafeTicks 个 tick 内不会爆炸，但仍会进行正常的命中判定
    fun getSafeTicks(): Int = 0
    fun setSafeTicks(value: Int) {}

    companion object {
        const val DEFAULT_R: Float = 1.0f
        const val DEFAULT_G: Float = 222 / 255f
        const val DEFAULT_B: Float = 39 / 255f
    }
}
