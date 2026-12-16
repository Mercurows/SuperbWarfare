package com.atsuishio.superbwarfare.physics.wheeled

import com.atsuishio.superbwarfare.physics.VehiclePhysicsSpec
import com.atsuishio.superbwarfare.physics.tracked.BulletRampDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDefinition

/** Local-terrain policy of the wheeled multibody. */
internal object WheeledTerrain {
    /** Heavy/armoured wheeled vehicles & trucks (LAVs, FH-77BW, Truck): ~43.6 deg slope (1.05 m run for 1 m rise). */
    const val ARMORED_RUN_PER_RISE: Double = 1.05
    /** Light low-slung wheeled vehicles (pickups, wheelchair): ~39.8 deg slope (1.20 m run for 1 m rise) to avoid bumper grounding. */
    const val LIGHT_RUN_PER_RISE: Double = 1.20
    /** Vehicles below this mass with 4 or fewer wheels use the gentler light-vehicle slope profile. */
    const val LIGHT_MASS_THRESHOLD_KG: Float = 6_000f

    /**
     * Default wheeled policy (armoured/heavy profile): block rises up to 1 m become compact
     * proportional planar ramps (`RunPerRise = 1.05`, capped by `Step = 2.0`) inside an expanded
     * vertical field (`VerticalAbove = 8`, `VerticalBelow = 10`).
     */
    val DEFINITION: TrackedTerrainDefinition
        get() = definitionFor(ARMORED_RUN_PER_RISE)

    val LIGHT_DEFINITION: TrackedTerrainDefinition
        get() = definitionFor(LIGHT_RUN_PER_RISE)

    fun definitionFor(spec: VehiclePhysicsSpec): TrackedTerrainDefinition =
        definitionFor(spec.massKg, spec.wheelStations.size)

    fun definitionFor(massKg: Float, wheelCount: Int): TrackedTerrainDefinition =
        definitionFor(
            if (massKg < LIGHT_MASS_THRESHOLD_KG && wheelCount <= 4) LIGHT_RUN_PER_RISE else ARMORED_RUN_PER_RISE,
        )

    private fun definitionFor(runPerRise: Double): TrackedTerrainDefinition = TrackedTerrainDefinition(
        bulletRamps = BulletRampDefinition(enabled = true, maxClimbM = 1.0, stepM = 2.0, runPerRise = runPerRise),
        verticalAboveBlocks = 8,
        verticalBelowBlocks = 10,
    )
}
