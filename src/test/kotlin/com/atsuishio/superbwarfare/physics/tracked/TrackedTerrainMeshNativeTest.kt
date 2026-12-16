package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.event.NeedsCollisionEvent
import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.body.PhysicsJoints
import cn.solarmoon.spark_core.physics.body.owner
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.jme3.bullet.PhysicsSpace
import com.jme3.bullet.RotationOrder
import com.jme3.bullet.collision.PhysicsCollisionObject
import com.jme3.bullet.collision.shapes.BoxCollisionShape
import com.jme3.bullet.collision.shapes.CylinderCollisionShape
import com.jme3.bullet.collision.shapes.MeshCollisionShape
import com.jme3.bullet.collision.shapes.SphereCollisionShape
import com.jme3.bullet.collision.shapes.infos.IndexedMesh
import com.jme3.bullet.joints.New6Dof
import com.jme3.bullet.objects.PhysicsRigidBody
import com.jme3.math.Matrix3f
import com.jme3.math.Vector3f
import net.minecraftforge.common.MinecraftForge
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Native proof that the generated terrain geometry is the collision surface.
 *
 * The ray heights are authored from the same boxes the planner consumes:
 * low platform at y=1, ramp top at y=1.5 halfway through the run, high platform
 * at y=2. No raw block AABB body exists in this space.
 */
class TrackedTerrainMeshNativeTest {

    private fun box(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) =
        TerrainBox(x0.toDouble(), y0.toDouble(), z0.toDouble(), x1.toDouble(), y1.toDouble(), z1.toDouble())

    private fun plan(): TerrainMeshPlan {
        val terrain = CompiledTerrain(
            rampsEnabled = true,
            maxClimbM = 1.0,
            stepM = 1.0,
            windowRadiusBlocks = 8,
            verticalAboveBlocks = 6,
            verticalBelowBlocks = 8,
        )
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 2)
        boxes += box(3, 0, 0, 4, 2, 2)
        return TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 1L,
        )
    }

    @Test
    fun theMeshRampIsTheTerrainSurface() {        NativePhysicsLoader.load()
        val plan = plan()
        val points = Array(plan.vertices.size / 3) { i ->
            Vector3f(plan.vertices[i * 3], plan.vertices[i * 3 + 1], plan.vertices[i * 3 + 2])
        }
        val shape = MeshCollisionShape(true, IndexedMesh(points, plan.indices)).apply { margin = .001f }
        val body = PhysicsRigidBody(shape, 0f)
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        try {
            space.add(body)
            fun down(x: Float): Float {
                val hits = space.rayTest(Vector3f(x, 4f, 1f), Vector3f(x, -1f, 1f))
                assertTrue(hits.isNotEmpty(), "terrain mesh must be hit at x=$x")
                return hits.first().hitFraction.let { 4f + (-1f - 4f) * it }
            }
            assertEquals(1f, down(1.5f), .02f, "low platform")
            assertEquals(1.5f, down(2.5f), .03f, "the ramp top is a plane from y=1 to y=2")
            assertEquals(2f, down(3.5f), .02f, "high platform")
        } finally {
            space.destroy()
        }
    }

    @Test
    fun bulletSupportsBothSidesOfAStaggeredSeamWithoutAnExposedSideWall() {
        NativePhysicsLoader.load()
        val terrain = CompiledTerrain(true, 2.0, 2.0, 8, 6, 8, runPerRise = 2.0, maxGrade = 2.0)
        val boxes = listOf(box(-6, -1, -6, 6, 0, 6), box(-2, 0, 0, 0, 1, 4), box(0, 0, 1, 2, 1, 4))
        val gate = RampGate.forVehicleMotion(0.0, 0.0, 0.0, -5.0, 0.0, 1.0, 0.0, 0.0,
            TerrainEnvelope(-0.75, 0.75, -0.5, 1.0, -1.0, 1.0), 3.0)
        val plan = TrackedTerrainMeshPlanner.build(boxes, terrain, 0.0, 0.0, 0.0, 1L, rampGate = gate)
        val points = Array(plan.vertices.size / 3) { i ->
            Vector3f(plan.vertices[i * 3], plan.vertices[i * 3 + 1], plan.vertices[i * 3 + 2])
        }
        val shape = MeshCollisionShape(true, IndexedMesh(points, plan.indices)).apply { margin = .001f }
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        try {
            space.add(PhysicsRigidBody(shape, 0f))
            for (step in 1..15) {
                val z = -2.0f + step / 8.0f
                val want = 1.0f + z * 0.5f
                for (x in listOf(-0.01f, 0.01f)) {
                    val hits = space.rayTest(Vector3f(x, 3f, z), Vector3f(x, -0.5f, z))
                    val y = 3f - 3.5f * hits.minOf { it.hitFraction }
                    assertEquals(want, y, .02f, "x=$x z=$z")
                }
            }
            val shoulder = space.rayTest(Vector3f(0.1f, 0.8f, 0.5f), Vector3f(-0.1f, 0.8f, 0.5f))
            assertTrue(shoulder.isEmpty(), "the raised side wall must be inside the joining ramp")
        } finally {
            space.destroy()
        }
    }

    @Test
    fun aRoadWheelCylinderRestsOnTheRampRatherThanTheFloor() {
        NativePhysicsLoader.load()
        val terrain = CompiledTerrain(true, 1.0, 3.0, 8, 6, 8)
        val boxes = ArrayList<TerrainBox>()
        for (z in 0..2) boxes += box(0, 0, z, 2, 1, z + 1)
        boxes += box(0, 0, 3, 2, 2, 4)
        val plan = TrackedTerrainMeshPlanner.build(
            boxes = boxes,
            terrain = terrain,
            originX = 0.0,
            originY = 0.0,
            originZ = 0.0,
            contentHash = 2L,
        )
        val ramp = plan.ramps.single()
        assertEquals(RampDirection.SOUTH, ramp.direction)
        assertEquals(3.0, ramp.runM, 1.0e-6)
        val radius = 0.53125f
        val space = PhysicsSpace(PhysicsSpace.BroadphaseType.DBVT)
        try {
            space.setGravity(Vector3f(0f, -9.81f, 0f))
            val points = Array(plan.vertices.size / 3) { i ->
                Vector3f(plan.vertices[i * 3], plan.vertices[i * 3 + 1], plan.vertices[i * 3 + 2])
            }
            val ground = PhysicsRigidBody(
                MeshCollisionShape(true, IndexedMesh(points, plan.indices)).apply { margin = .001f },
                0f,
            )
            ground.friction = 1.2f
            space.add(ground)
            val wheel = PhysicsRigidBody(
                CylinderCollisionShape(Vector3f(0.2f, radius, radius), PhysicsSpace.AXIS_X).apply { margin = .001f },
                900f,
            )
            wheel.friction = 1.2f
            wheel.setDamping(0.2f, 0.2f)
            wheel.setSleepingThresholds(0f, 0f)
            // Middle of the 3 m ramp: surface y = 1.5. A miss falls to the floor at y = 1.
            val contactX = 1f
            val contactZ = 1.5f
            wheel.setPhysicsLocation(Vector3f(contactX, 1.5f + radius + 0.05f, contactZ))
            space.add(wheel)
            // A free cylinder rolls off a slope even when the slope is solid.
            // The slider removes that motion so the measured height is the contact.
            val rail = PhysicsRigidBody(BoxCollisionShape(0.05f), 0f)
            rail.setPhysicsLocation(Vector3f(contactX, 6f, contactZ))
            space.add(rail)
            val joint = New6Dof(
                rail, wheel,
                Vector3f(0f, -6f + 1.5f + radius + 0.05f, 0f),
                Vector3f(),
                Matrix3f(), Matrix3f(),
                RotationOrder.XYZ,
            )
            PhysicsJoints.lock(joint, PhysicsJoints.LIN_X)
            PhysicsJoints.free(joint, PhysicsJoints.LIN_Y)
            PhysicsJoints.lock(joint, PhysicsJoints.LIN_Z)
            PhysicsJoints.lock(joint, PhysicsJoints.ANG_X)
            PhysicsJoints.lock(joint, PhysicsJoints.ANG_Y)
            PhysicsJoints.lock(joint, PhysicsJoints.ANG_Z)
            space.addJoint(joint)
            repeat(240) { space.update(1f / 60f, 0, false, true, false) }
            val at = wheel.getPhysicsLocation(null)
            assertEquals(1.5f + radius, at.y, 0.08f, "the road wheel must rest on the ramp, not the floor under it")
            assertEquals(contactZ, at.z, 0.02f, "the slider must keep the wheel over the ramp")
            assertTrue(abs(wheel.getLinearVelocity(null).y) < 0.15f, "it must settle")
        } finally {
            space.destroy()
        }
    }

    private class StubHost(val id: String) : PhysicsHost {
        override val physicsLevel: PhysicsLevel
            get() = throw UnsupportedOperationException("unused in native pool test")
        override val allPhysicsBodies: MutableMap<String, PhysicsCollisionObject> = HashMap()
        override fun toString(): String = id
    }

    private class SpaceTileWorld(private val space: PhysicsSpace) : SharedTerrainTileWorld {
        var refreshCount = 0
        override fun addBody(body: PhysicsRigidBody) {
            space.addCollisionObject(body)
        }

        override fun removeBody(body: PhysicsRigidBody) {
            if (body.isInWorld) space.removeCollisionObject(body)
        }

        override fun refreshBroadphasePairs(body: PhysicsRigidBody) {
            if (!body.isInWorld) return
            refreshCount++
            space.removeCollisionObject(body)
            space.addCollisionObject(body)
        }
    }

    @Test
    fun sameSlopeRatioVehiclesShareOneRampTileWhileDifferentRatiosAndStationaryVehiclesStayIsolated() {
        NativePhysicsLoader.load()
        val boxes = ArrayList<TerrainBox>()
        for (x in 0..2) boxes += box(x, 0, 0, x + 1, 1, 2)
        boxes += box(3, 0, 0, 4, 2, 2)

        val flatPlan = TrackedTerrainMeshPlanner.build(
            boxes, CompiledTerrain(false, 1.0, 2.0, 8, 6, 8), 0.0, 0.0, 0.0, 1L,
        )
        val trackedPlan = TrackedTerrainMeshPlanner.build(
            boxes, CompiledTerrain(true, 1.0, 2.0, 8, 6, 8, runPerRise = 0.90), 0.0, 0.0, 0.0, 2L,
        )
        val pickupPlan = TrackedTerrainMeshPlanner.build(
            boxes, CompiledTerrain(true, 1.0, 2.0, 8, 6, 8, runPerRise = 1.20), 0.0, 0.0, 0.0, 3L,
        )

        val key = TrackedTerrainTiles.Key(0, 0, 0)
        val flatTile = flatPlan.tiles.getValue(key)
        val trackedTile = trackedPlan.tiles.getValue(key)
        val pickupTile = pickupPlan.tiles.getValue(key)
        assertFalse(flatTile.hasRamps)
        assertTrue(trackedTile.hasRamps)
        assertTrue(pickupTile.hasRamps)

        val hostTank1 = StubHost("tank_1")
        val hostTank2 = StubHost("tank_2")
        val hostPickup = StubHost("pickup")
        val hostParked = StubHost("parked")

        val space = object : PhysicsSpace(BroadphaseType.DBVT) {
            override fun needsCollision(a: PhysicsCollisionObject?, b: PhysicsCollisionObject?): Boolean {
                if (a == null || b == null) return false
                if (a.isStatic && b.isStatic) return false
                if (!a.isStatic && !b.isStatic) return false
                return TrackedTerrainCollision.allowsPair(a, b)
            }
        }
        val world = SpaceTileWorld(space)
        val pool = SharedTrackedTerrainTilePool(world)
        val dynamicProbes = ArrayList<PhysicsRigidBody>()
        // Forge constructs this bus stopped until game startup. JUnit runs without a game.
        MinecraftForge.EVENT_BUS.start()
        try {
            space.setGravity(Vector3f(0f, -9.81f, 0f))

            // 1. Two vehicles on flat ground share one unisolated body (zero EventBus overhead).
            val flatTank1 = pool.acquire(flatTile, true, hostTank1) { TrackedTerrainMeshProxyRuntime.createTileBody(it) }
            val flatParked = pool.acquire(flatTile, true, hostParked) { TrackedTerrainMeshProxyRuntime.createTileBody(it) }
            assertSame(flatTank1, flatParked, "identical flat tiles must share one variant")
            assertEquals(1, pool.variantCount(key))
            assertEquals(0, TrackedTerrainCollision.isolatedBodyCount(), "sole flat variant must not register collision filters")
            assertFalse(TrackedTerrainCollision.isRegistered())

            fun makeProbe(host: PhysicsHost, x: Float, y: Float, z: Float): PhysicsRigidBody {
                // Constrain X/Z translation so a small vertical probe measures exact surface height
                // on steep slopes instead of sliding down to the bottom of the ramp.
                val probe = PhysicsRigidBody(SphereCollisionShape(0.02f), 20f).apply {
                    // A 4 cm probe falls 6.54 cm in the last 60 Hz step from 1.8 m.
                    ccdMotionThreshold = 0.02f
                    ccdSweptSphereRadius = 0.019f
                    owner = host
                    collisionGroup = cn.solarmoon.spark_core.physics.body.CollisionGroups.CHASSIS
                    setCollideWithGroups(TrackedTerrainCollision.TERRAIN_MESH)
                    setLinearFactor(Vector3f(0f, 1f, 0f))
                    setAngularFactor(Vector3f.ZERO)
                    setSleepingThresholds(0f, 0f)
                    setPhysicsLocation(Vector3f(x, y, z))
                }
                space.addCollisionObject(probe)
                dynamicProbes += probe
                return probe
            }

            // Place probes at x=2.55 (0.45 m before the wall at x=3.0) BEFORE switching tank1 onto a ramp,
            // so Bullet's broadphase already holds cached (tank1, flatBody) overlapping pairs.
            val tank1Probe = makeProbe(hostTank1, 2.55f, 1.10f, 1.0f)
            val parkedProbe = makeProbe(hostParked, 2.55f, 1.10f, 1.0f)
            // Standalone JUnit lacks ModLauncher's generated no-arg event constructor.
            // Let Forge initialise the listener list from a real flat-ground event.
            val flatContact = NeedsCollisionEvent(tank1Probe, flatTank1.body, true)
            MinecraftForge.EVENT_BUS.post(flatContact)
            assertTrue(flatContact.shouldCollide)
            repeat(30) { space.update(1f / 60f, 0, false, true, false) }
            assertEquals(1.02f, tank1Probe.getPhysicsLocation(null).y, 0.04f, "tank1 starts on flat floor")
            assertEquals(1.02f, parkedProbe.getPhysicsLocation(null).y, 0.04f, "parked starts on flat floor")

            // 2. Tank1 transitions from flat to 0.90 m ramp while Parked stays on flat, Pickup acquires 1.20 m ramp,
            //    and Tank2 (same 0.90 ratio) adopts Tank1's exact ramp body!
            pool.release(flatTank1, hostTank1)
            val tank1Ramp = pool.acquire(trackedTile, true, hostTank1) { TrackedTerrainMeshProxyRuntime.createTileBody(it) }
            val tank2Ramp = pool.acquire(trackedTile, true, hostTank2) { TrackedTerrainMeshProxyRuntime.createTileBody(it) }
            val pickupRamp = pool.acquire(pickupTile, true, hostPickup) { TrackedTerrainMeshProxyRuntime.createTileBody(it) }

            assertSame(tank1Ramp, tank2Ramp, "vehicles with identical slope ratio and geometry must share ONE ramp rigid body")
            assertNotSame(tank1Ramp, pickupRamp, "different slope ratios must get distinct variants")
            assertNotSame(tank1Ramp, flatParked, "ramp variant must stay separate from stationary flat wall")
            assertEquals(3, pool.variantCount(key))
            assertEquals(3, TrackedTerrainCollision.isolatedBodyCount())
            assertTrue(TrackedTerrainCollision.isRegistered())
            assertEquals(setOf(hostTank1, hostTank2), TrackedTerrainCollision.allowedOwnersOf(tank1Ramp.body.nativeId()))
            assertEquals(setOf(hostPickup), TrackedTerrainCollision.allowedOwnersOf(pickupRamp.body.nativeId()))
            assertEquals(setOf(hostParked), TrackedTerrainCollision.allowedOwnersOf(flatParked.body.nativeId()))
            assertTrue(world.refreshCount > 0, "transitioning shared variants must refresh Bullet broadphase pairs")
            val ownRamp = NeedsCollisionEvent(tank1Probe, tank1Ramp.body, true)
            val unrelatedRamp = NeedsCollisionEvent(pickupRamp.body, tank1Probe, true)
            MinecraftForge.EVENT_BUS.post(ownRamp)
            MinecraftForge.EVENT_BUS.post(unrelatedRamp)
            assertTrue(ownRamp.shouldCollide)
            assertFalse(unrelatedRamp.shouldCollide)

            // Verify true Bullet 60 Hz settling at x=2.55 (0.45 m from x=3.0 wall):
            // - Tank1 & Tank2 (0.90 m ramp): surface y = 1 + (2.55 - 2.10)/0.90 = 1.50 m (+ r/cos(48 deg) ≈ 1.53 m)
            // - Pickup (1.20 m ramp): surface y = 1 + (2.55 - 1.80)/1.20 = 1.625 m (+ r/cos(40 deg) ≈ 1.65 m)
            // - Parked (flat wall): surface y = 1.00 m (+ r = 1.02 m, NOT lifted by nearby ramps!)
            tank1Probe.setPhysicsLocation(Vector3f(2.55f, 2.2f, 1.0f))
            tank1Probe.setLinearVelocity(Vector3f.ZERO)
            val tank2Probe = makeProbe(hostTank2, 2.55f, 2.2f, 1.0f)
            val pickupProbe = makeProbe(hostPickup, 2.55f, 2.2f, 1.0f)
            parkedProbe.setPhysicsLocation(Vector3f(2.55f, 1.8f, 1.0f))
            parkedProbe.setLinearVelocity(Vector3f.ZERO)

            repeat(90) { space.update(1f / 60f, 0, false, true, false) }
            val yTank1 = tank1Probe.getPhysicsLocation(null).y
            val yTank2 = tank2Probe.getPhysicsLocation(null).y
            val yPickup = pickupProbe.getPhysicsLocation(null).y
            val yParked = parkedProbe.getPhysicsLocation(null).y
            assertEquals(1.53f, yTank1, 0.05f, "tank1 must rest on shared 0.90 m ramp: y=$yTank1")
            assertEquals(1.53f, yTank2, 0.05f, "tank2 must rest on the exact same shared 0.90 m ramp: y=$yTank2")
            assertEquals(1.65f, yPickup, 0.05f, "pickup must rest on its 1.20 m ramp without cross-talk: y=$yPickup")
            assertEquals(1.02f, yParked, 0.05f, "parked vehicle must rest on flat ground, never lifted by teammates' ramps: y=$yParked")

            // 3. Releasing all ramp variants collapses back to the sole unisolated flat tile with 0 EventBus filters.
            pool.release(tank1Ramp, hostTank1)
            assertEquals(setOf(hostTank2), TrackedTerrainCollision.allowedOwnersOf(tank2Ramp.body.nativeId()))
            pool.release(tank2Ramp, hostTank2)
            pool.release(pickupRamp, hostPickup)
            assertEquals(1, pool.variantCount(key))
            assertEquals(0, TrackedTerrainCollision.isolatedBodyCount(), "sole remaining flat tile must exit isolation")
            assertFalse(TrackedTerrainCollision.isRegistered(), "EventBus listener must unregister once no isolated tiles remain")
            pool.release(flatParked, hostParked)
            assertEquals(0, pool.totalBodyCount())
        } finally {
            MinecraftForge.EVENT_BUS.shutdown()
            pool.clear()
            dynamicProbes.forEach { if (it.isInWorld) space.removeCollisionObject(it) }
            space.destroy()
        }
    }
}
