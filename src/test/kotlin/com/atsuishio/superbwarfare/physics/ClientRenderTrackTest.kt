package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

class ClientRenderTrackTest {
    private fun state(t: Double, render: VehiclePhysicsRenderState = VehiclePhysicsRenderState(
        wheels = listOf(WheelRenderState(0, WheelSide.LEFT, spin = (160 * t).toFloat())),
        mounts = mapOf("main" to ArticulationRenderState(turretYawRad = t.toFloat())),
    )) = VehicleSnapshot(
        RigidState((60 * t).toLong(), 0, Vec3(t, 0.0, 0.0), Quaternionf().rotationY(t.toFloat()),
            Vec3.ZERO, Vec3.ZERO, true),
        render, simulationSeconds = t,
    )

    @Test
    fun aircraftSurfacesAndPropellerUseTickEndpointsAcrossPacketBursts() {
        fun plane(t: Double, angle: Float) = state(t, VehiclePhysicsRenderState(air = AirRenderState(
            rotorRpm = 1f, flapAileronL = angle, flapElevatorR = -angle,
            flapRudder = angle, airbrakeDeg = angle * 2,
        )))
        val track = ClientRenderTrack(plane(0.0, 0f))
        track.receive(plane(.05, 10f))
        track.receive(plane(.10, 20f))
        track.advance()
        assertEquals(2.1f, track.aircraftPropellerStep())
        val air = track.sample(.5f).air!!
        assertEquals(5f, air.flapAileronL)
        assertEquals(-5f, air.flapElevatorR)
        assertEquals(5f, air.flapRudder)
        assertEquals(10f, air.airbrakeDeg)
        track.receive(plane(.15, 25f))
        assertEquals(10f, track.sample(1f).air!!.flapAileronL)
        repeat(4) {
            track.advance()
            assertEquals(2.1f, track.aircraftPropellerStep())
        }
        repeat(5) { track.advance() }
        assertEquals(0f, track.aircraftPropellerStep())
    }

    @Test
    fun helicopterRotorAdvancesOncePerTickAcrossBatchedAndMissingPackets() {
        fun helicopter(t: Double, rpm: Float) = state(t, VehiclePhysicsRenderState(air = AirRenderState(rotorRpm = rpm)))
        val track = ClientRenderTrack(helicopter(0.0, 0f))
        track.receive(helicopter(.05, 0.5f))
        track.receive(helicopter(.10, 1f))
        assertEquals(0f, track.helicopterRotorStep())
        track.advance()
        assertEquals(0.45f, track.helicopterRotorStep(), 1e-5f)
        track.receive(helicopter(.15, 1f))
        assertEquals(0.45f, track.helicopterRotorStep(), 1e-5f)
        track.advance()
        assertEquals(1.35f, track.helicopterRotorStep(), 1e-5f)
        repeat(3) {
            track.advance()
            assertEquals(1.8f, track.helicopterRotorStep(), 1e-5f)
        }
        repeat(5) { track.advance() }
        assertEquals(0f, track.helicopterRotorStep())
    }

    @Test
    fun shipPropellerKeepsTurningThroughLateAndBatchedPacketsInBothDirections() {
        for (rpm in listOf(-1f, 1f)) {
            fun boat(t: Double) = state(t, VehiclePhysicsRenderState(air = AirRenderState(rotorRpm = rpm)))
            val track = ClientRenderTrack(boat(0.0))
            val step = rpm * ShipPropellerSpin.CLIENT_TICK_RADIANS
            track.advance()
            assertEquals(step, track.shipPropellerStep())
            track.receive(boat(.05))
            track.receive(boat(.10))
            track.advance()
            assertEquals(step, track.shipPropellerStep())
            track.receive(boat(.15))
            assertEquals(step, track.shipPropellerStep())
            repeat(3) {
                track.advance()
                assertEquals(step, track.shipPropellerStep())
            }
            repeat(5) { track.advance() }
            assertEquals(0f, track.shipPropellerStep())
        }
    }

    @Test
    fun midTickPacketDoesNotMoveEndpointsAndMissingPacketDoesNotReplaySpin() {
        val track = ClientRenderTrack(state(0.0))
        track.receive(state(.05))
        track.receive(state(.10))
        track.advance()
        assertEquals(2f, track.sample(.25f).wheels.single().spin, 1e-5f)
        track.receive(state(.15))
        assertEquals(6f, track.sample(.75f).wheels.single().spin, 1e-5f)
        repeat(4) { track.advance() }
        assertEquals(24f, track.sample(0f).wheels.single().spin)
        assertEquals(24f, track.sample(.5f).wheels.single().spin)
        repeat(4) { track.advance() }
        assertNull(track.pose())
    }

    @Test
    fun unevenPhysicsStepsAndLatePacketsKeepHullAndTurretMovingTogether() {
        val track = ClientRenderTrack(state(0.0))
        track.receive(state(.05))
        var last = 0.0
        for (tick in 2..60) {
            if (tick != 20) track.receive(state(tick * .05 + (tick % 2) / 60.0))
            track.advance()
            val pose = track.pose()!!
            val x = pose.rigid.position.x
            assertTrue(x - last in .039.. .061)
            assertEquals(x, pose.render.mounts.getValue("main").turretYawRad.toDouble(), 1e-5)
            assertEquals(x * 160, pose.render.wheels.single().spin.toDouble(), 1e-3)
            assertEquals(1f, pose.rigid.rotation.lengthSquared(), 1e-5f)
            last = x
        }
    }

    @Test
    fun packetPreservesMountsAndRejectsInconsistentTrackFrames() {
        val snapshot = state(.25)
        val render = snapshot.render.copy(
            tracked = TrackedRenderState(frame = snapshot.rigid.frame),
            mounts = snapshot.render.mounts + ("hmg" to ArticulationRenderState(barrelPitchRad = .3f)),
        )
        val packet = VehiclePhysicsStateMessage.of(1, snapshot.rigid, render, simulationSeconds = .25)
        val codec = VehiclePhysicsStateMessage.serializer()
        val decoded = Json.decodeFromString(codec, Json.encodeToString(codec, packet))
        assertTrue(decoded.isWellFormed())
        assertEquals(render.mounts, decoded.mounts)
        assertTrue(!decoded.copy(frame = decoded.frame + 1).isWellFormed())
        assertTrue(!decoded.copy(mounts = mapOf("main" to ArticulationRenderState(Float.NaN))).isWellFormed())
    }

    @Test
    fun longGapAndBodyReplacementResetTheBuffer() {
        val track = ClientRenderTrack(state(0.0))
        for (i in 1..10) track.receive(state(i * .05))
        track.advance()
        assertEquals(.5, track.pose()!!.seconds)
        track.receive(state(.01).copy(bodyGeneration = 2))
        track.advance()
        assertEquals(.01, track.pose()!!.seconds)
    }

    @Test
    fun beltCrossesPhaseBoundaryInBothDirections() {
        fun belt(phase: Double) = VehiclePhysicsRenderState(tracked = TrackedRenderState(
            left = TrackedSideRenderState(phase = phase, visibleCount = 20),
            right = TrackedSideRenderState(phase = 20 - phase, visibleCount = 20),
        ))
        val track = ClientRenderTrack(state(0.0, belt(19.0)))
        track.receive(state(.05, belt(1.0)))
        track.receive(state(.10, belt(3.0)))
        track.advance()
        val pose = track.sample(.75f)
        assertSame(pose, track.sample(.75f))
        assertEquals(.5, pose.tracked!!.left.phase, 1e-6)
        assertEquals(19.5, pose.tracked!!.right.phase, 1e-6)
    }
}
