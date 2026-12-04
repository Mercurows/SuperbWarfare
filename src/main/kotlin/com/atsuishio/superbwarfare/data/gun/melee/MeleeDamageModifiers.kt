package com.atsuishio.superbwarfare.data.gun.melee

/** Damage adjustments captured once for all targets in a melee hit frame. */
class MeleeDamageModifiers {
    var bonusDamage = 0.0
        private set

    var multiplier = 1.0
        private set

    fun addBonusDamage(amount: Double) {
        val total = bonusDamage + amount
        if (total.isFinite()) bonusDamage = total
    }

    fun multiplyDamage(factor: Double) {
        val total = multiplier * factor
        if (total.isFinite() && factor >= 0.0) multiplier = total
    }
}
