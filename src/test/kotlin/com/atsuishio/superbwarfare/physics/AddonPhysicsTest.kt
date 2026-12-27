package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.event.RegisterVehiclePhysicsEvent
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsApi
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsRegistry
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.physics.tracked.TrackWheelDefinition
import kotlinx.serialization.json.Json
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

class AddonPhysicsTest {
    private val policies = listOf(WheeledPhysicsPolicy, TrackedPhysicsPolicy, AirPhysicsPolicy,
        ShipPhysicsPolicy, StaticTurretPhysicsPolicy)

    @Test
    fun `foreign namespace registration selects exactly one native profile or none`() {
        val event = RegisterVehiclePhysicsEvent()
        val id = "example:prototype"
        try {
            for (model in VehiclePhysicsModel.entries) {
                event.register(id, model)
                assertEquals(model, VehiclePhysicsApi.resolveModel(id))
                val profiles = policies.mapNotNull { it.profileFor(id, 1f) }
                assertEquals(if (model.isEnabled) 1 else 0, profiles.size, model.name)
                if (model.isAir) assertEquals(model, (profiles.single() as AirPhysicsProfile).model)
            }
            event.disable(id)
            assertFalse(VehiclePhysicsRegistry.enabledIds().contains(id))
        } finally {
            VehiclePhysicsRegistry.unregister(id)
        }
    }

    @Test
    fun `all templates load as addon data without registration and the wheel template builds a native plan`() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
        val json = Json { ignoreUnknownKeys = true }
        val files = File(System.getProperty("sbw.projectDir", "."), "docs/vehicle-physics/templates").listFiles { file -> file.extension == "json" }!!
        val definitions = files.associate { file ->
            "example:" + file.nameWithoutExtension.lowercase() to
                json.decodeFromString(DefaultVehicleData.serializer(), file.readText())
        }
        assertEquals(8, definitions.size)
        val tracked = definitions.getValue("example:tracked")
        val rollerMasses = tracked.obb.trackMassesKg(requireNotNull(tracked.physics.tracked))
        assertEquals(16, rollerMasses.size)
        assertEquals(8880f, rollerMasses.sum(), .01f)
        assertEquals(47f, tracked.mass, .001f)
        VehiclePhysicsRegistry.updateVehicleData(definitions)
        try {
            assertEquals(definitions.keys, VehiclePhysicsRegistry.enabledIds())
            val models = definitions.map { (id, data) ->
                assertFalse(VehiclePhysicsRegistry.isExplicitlyRegistered(id))
                val model = checkNotNull(VehiclePhysicsApi.resolveModel(id))
                assertEquals(model, VehiclePhysicsRegistry.inferModelFromData(data))
                assertEquals(1, policies.count { it.profileFor(id, data.mass) != null })
                model
            }
            assertEquals(VehiclePhysicsModel.entries.filter { it.isEnabled }.toSet(), models.toSet())
            val id = "example:wheeled"
            val data = definitions.getValue(id)
            val profile = checkNotNull(WheeledPhysicsPolicy.profileFor(id, data.mass))
            val origin = Vec3(0.0, 0.9, 0.0)
            val layout = checkNotNull(GroundVehicleLayouts.resolve(data, null, origin).layout)
            val center = checkNotNull(data.physics.fallbackHullCenter)
            val half = checkNotNull(data.physics.fallbackHullSize)
            val hull = NativeHullBox(Vector3d(center.x, center.y, center.z), Vector3d(half.x, half.y, half.z), Quaterniond())
            val root = origin.add(data.physics.centerOfMassOffset)
            val plan = checkNotNull(NativeWheeledPlan.build(profile, listOf(hull.copy(massKg = 2760.0)), layout.stations,
                Vector3d(root.x, root.y, root.z), data.obb.wheelMassesKg(), data.physics))
            assertEquals(5, plan.bodyCount)
            assertEquals(4, plan.jointCount)
            assertEquals(3000f, plan.totalMassKg, 0.01f)
        } finally {
            VehiclePhysicsRegistry.updateVehicleData(null)
        }
    }

    @Test
    fun `addon data inference and explicit model precedence`() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
        val id = "example:scout"
        val data = Json.decodeFromString(DefaultVehicleData.serializer(),
            """{"EngineType":"Wheel","OBB":[{"Mass":4.2}],"Physics":{"StepHeightM":1.25}}""")
        VehiclePhysicsRegistry.updateVehicleData(mapOf(id to data))
        try {
            assertFalse(VehiclePhysicsRegistry.isExplicitlyRegistered(id))
            assertEquals(VehiclePhysicsModel.WHEEL_JOINT, VehiclePhysicsApi.resolveModel(id))
            val profile = WheeledPhysicsPolicy.profileFor(id, data.mass)!!
            assertEquals(4200f, profile.massKg, 0.001f)
            assertEquals(1.25f, profile.stepHeightM)
            VehiclePhysicsRegistry.register(id, VehiclePhysicsModel.SHIP_MULTIBODY)
            assertEquals(VehiclePhysicsModel.SHIP_MULTIBODY, VehiclePhysicsApi.resolveModel(id, data))
            data.physics = VehiclePhysicsSettings(model = VehiclePhysicsModel.STATIC_TURRET)
            assertEquals(VehiclePhysicsModel.STATIC_TURRET, VehiclePhysicsApi.resolveModel(id, data))
        } finally {
            VehiclePhysicsRegistry.unregister(id)
            VehiclePhysicsRegistry.updateVehicleData(null)
        }
    }

    @Test
    fun `authored masses use tonnes and custom tuning works without a built in id`() {
        val recoil = WeaponRecoilFormula.deriveBarrelRecoil(10.0, recoilMassTonnesOverride = 0.4)
        assertEquals(0.4, recoil.recoilMassTonnes, 1e-9)
        val defaults = VehicleBody.wheeledHullTuning(0.7f)
        assertEquals(defaults, VehiclePhysicsSettings().hullTuning(defaults))
        assertEquals(0.21f, VehiclePhysicsSettings(linearDamping = 0.21f).hullTuning(defaults).linearDamping)
        val settings = Json.decodeFromString(VehiclePhysicsSettings.serializer(), """
            {"StepHeightM":1.3,"TrackFriction":0.95,
             "Mounts":{"main":{"YawTorqueNm":500}},
             "StaticTurret":{"Recoil":{"Bone":"slide"},"YawTorqueNm":1200,"PitchTorqueNm":850}}
        """)
        assertEquals(500f, settings.mounts.getValue("main").yawTorqueNm)
        val tracked = TrackedPhysicsPolicy.profileFor("addon:tank", 23f, VehiclePhysicsModel.TRACK_RUN, settings)!!
        assertEquals(23000f, tracked.massKg)
        assertEquals(1.3f, tracked.stepHeightM)
        val gun = StaticTurretPhysicsPolicy.profileFor("addon:gun", 3f, VehiclePhysicsModel.STATIC_TURRET, settings)!!
        assertEquals("slide", gun.recoilConfig?.recoilBone)
        assertEquals(1200f to 850f, StaticTurretPhysicsPolicy.resolveServoTorquesNm(gun, 2.0, 2.0))
    }
}
