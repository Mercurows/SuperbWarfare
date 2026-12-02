function modifyProperty(pmc, level) {
    pmc.mul("ExpMultiplier", 1 + 0.1 * (level + 1))
}

function onPlayerXpGain(amount, perkTag, level, gunData) {
    const repairPerXp = 1 + Math.floor(level / 4)
    const repair = Math.min(gunData.getDurabilityDamage(), amount * repairPerXp)
    const repaired = gunData.repairDurability(repair)
    return amount - Math.ceil(repaired / repairPerXp)
}
