package com.atsuishio.superbwarfare.entity.vehicle.model

import com.atsuishio.superbwarfare.data.gun.ShootPos

/** Infer weapon ownership from the same active muzzle that is used for firing. */
object VehicleShootPosBinding {
    data class TurretBones(val id: String, val yawBone: String, val pitchBone: String)

    /** Null means a hull weapon or an unavailable attachment, not implicitly the first turret.
     * Explicit firing/HUD directions never change the muzzle's physical attachment.
     */
    fun turretIndex(
        config: ShootPos,
        fireIndex: Int,
        ammo: Int,
        turrets: List<TurretBones>,
        closestAncestor: (String, Collection<String>) -> String?,
    ): Int? {
        val bone = config.boneAt(fireIndex, ammo) ?: return null
        val candidates = turrets.flatMap { listOf(it.yawBone, it.pitchBone) }.filter { it.isNotBlank() }
        if (candidates.isEmpty()) return null
        val ancestor = closestAncestor(bone, candidates) ?: return null
        return turrets.indexOfFirst { it.yawBone == ancestor || it.pitchBone == ancestor }.takeIf { it >= 0 }
    }
}
