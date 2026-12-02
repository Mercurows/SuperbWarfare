function modifyProperty(pmc, level, perkTag) {
    if (!perkTag) return
    const multiplier = perkTag.getBoolean("FairMeans") ? 1.5 + 0.225 * level : 0.2 + 0.04 * level
    pmc.mul("Damage", multiplier)
    pmc.mul("MeleeDamage", multiplier)
}

function onHurtEntity(damage, perkTag, level, gunData, targetProxy, sourceProxy) {
    if (!perkTag) return
    const hit = gunData.getBypassesArmor() > 0 ? sourceProxy.isProjectileAbsolute() : sourceProxy.isProjectile()
    if (hit) {
        advanceFairMeans(perkTag, gunData)
    }
}

function onMeleeAttack(perkTag, level, gunData, targetProxy) {
    if (!perkTag) return
    const tick = targetProxy.getGameTime()
    if (perkTag.has("FairMeansSwingTick") && perkTag.getInt("FairMeansSwingTick") === tick) return
    perkTag.putInt("FairMeansSwingTick", tick)
    advanceFairMeans(perkTag, gunData)
}

function advanceFairMeans(perkTag, gunData) {
    perkTag.putBoolean("FairMeans", !perkTag.getBoolean("FairMeans"))
    gunData.invalidateProperties()
}
