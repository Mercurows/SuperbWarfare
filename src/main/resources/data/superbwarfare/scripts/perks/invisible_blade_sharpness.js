function lightAttackMultiplier(level, maxLevel) {
    const steps = Math.max(1, maxLevel - 1)
    return 0.5 + 0.5 * Math.max(0, Math.min(level - 1, steps)) / steps
}

function modifyMeleeActionDamage(modifiers, perkTag, level, maxLevel, heavy, chargeStrike) {
    if (heavy) {
        if (!chargeStrike) modifiers.addBonusDamage(perkTag.getDouble("Charge"))
    } else {
        modifiers.multiplyDamage(lightAttackMultiplier(level, maxLevel))
    }
}

function onDirectMeleeHit(damage, perkTag, level, maxLevel, heavy, chargeStrike) {
    const charge = perkTag.getDouble("Charge")
    if (heavy) {
        if (!chargeStrike && charge > 0) perkTag.putDouble("Charge", 0)
        return
    }

    const maximum = 1200 + 200 * (level - 1)
    const gain = damage * lightAttackMultiplier(level, maxLevel)
    perkTag.putDouble("Charge", Math.max(0, Math.min(maximum, charge + gain)))
}
