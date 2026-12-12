package com.atsuishio.superbwarfare.item.gun.vehicle

import com.atsuishio.superbwarfare.data.gun.AmmoConsumer.AmmoConsumeType
import com.atsuishio.superbwarfare.data.gun.AmmoSource
import com.atsuishio.superbwarfare.data.gun.GunData
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity

/** Resolve all model anchors against one pose, before any projectile callbacks or ammo writes. */
internal object VehicleSalvoHandler {
    class Plan(val positions: List<ShootParameters>, val perPosition: Boolean)

    /** null keeps the ordinary single-position path; an empty plan cancels the trigger. */
    fun plan(parameters: ShootParameters, chargeCost: Int): Plan? {
        val vehicle = parameters.ammoSupplier as? VehicleEntity ?: return null
        val data = parameters.data
        val salvo = data.get(GunProp.SALVO)
        if (!salvo.enabled || parameters.vehicleSlot != null) return null
        val config = data.get(GunProp.SHOOT_POS)
        val size = config.positionCount()
        if (size == 0) return null
        val perPosition = salvo.ammoConsumption.equals("PerPosition", ignoreCase = true)
        val paid = affordable(data, vehicle, if (perPosition) size else 1, chargeCost)
        val limit = if (perPosition || paid == 0) paid else size
        val positions = ArrayList<ShootParameters>(limit)
        val first = config.positionIndex(data.fireIndex.get(), data.ammo.get())
        val seat = parameters.shooter?.let { vehicle.getSeatIndex(it) }?.takeIf { it >= 0 }
        for (offset in 0 until size) {
            if (positions.size == limit) break
            val slot = Math.floorMod(first + if (config.boundUpWithAmmoAmount) -offset else offset, size)
            val bone = config.positions[slot].trim()
            val origin = vehicle.getBonePosition(bone, 1f) ?: continue
            val source = config.directionAt(slot)
            val direction = if (source == null) vehicle.getBoneDirection(bone, 1f)
                else vehicle.resolveShootDirection(source, 1f, seat)
            positions.add(parameters.copy(shootPosition = origin, shootDirection = direction ?: parameters.shootDirection,
                vehicleSlot = slot))
        }
        return Plan(positions, perPosition)
    }

    // The HUD backup count can lag another weapon using the same inventory. Read actual raw units
    // once per source; magazine rounds and virtual ammo are not part of the shared inventory.
    private fun affordable(data: GunData, vehicle: VehicleEntity, maximum: Int, chargeCost: Int): Int {
        val consumer = data.selectedAmmoConsumer()
        val cost = data.primaryAmmoCostPerShoot().coerceAtLeast(0)
        val backpack = data.useBackpackAmmo()
        var limit = maximum
        if (!backpack && cost > 0) limit = minOf(limit, data.ammo.get().coerceAtLeast(0) / cost)
        if (limit == 0 || data.hasInfiniteBackupAmmo(vehicle)) return limit

        // All FE aliases draw from one store. Reserve the once-per-trigger charge before converting
        // to ammo units; extras use raw units, while primary supply packs can cover multiple shots.
        fun key(source: AmmoSource) = if (source.type == AmmoConsumeType.ENERGY) "fe"
            else source.ammo.trimStart { it.isDigit() || it.isWhitespace() }.trimEnd()
        val primary = consumer.primary
        val primaryKey = if (backpack && cost > 0) key(primary) else null
        val sources = consumer.extraSources.groupBy(::key).toMutableMap()
        if (primaryKey != null) sources.putIfAbsent(primaryKey, emptyList())
        for ((name, extras) in sources) {
            val source = extras.firstOrNull() ?: primary
            val available = if (source.type == AmmoConsumeType.ENERGY) {
                val fe = data.getEnergyProvider(vehicle).map { it.energyStored }.orElseGet { 0 }
                (fe - chargeCost.coerceAtLeast(0)).coerceAtLeast(0) / data.get(GunProp.FUEL_PER_AMMO).coerceAtLeast(1)
            } else source.count(data, vehicle)
            val extraCost = extras.sumOf { it.loadAmount.toLong() }
            if (extraCost > 0) limit = minOf(limit, (available / extraCost).toInt())
            if (name == primaryKey) {
                val pack = primary.loadAmount.coerceAtLeast(1)
                val virtual = data.virtualAmmo.get().coerceAtLeast(0)
                // Extras cannot draw on virtual ammo. Within their cap, reserve their raw units
                // before converting the remaining primary packs to rounds (all arithmetic is Long).
                while (limit > 0) {
                    val rounds = virtual + (available - limit * extraCost) * pack
                    if (limit.toLong() * cost <= rounds) break
                    limit--
                }
            }
        }
        return limit
    }
}
