package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.data.StringOrObject
import com.atsuishio.superbwarfare.data.gun.*
import com.atsuishio.superbwarfare.network.decodeFrom
import com.atsuishio.superbwarfare.network.encodeTo
import com.atsuishio.superbwarfare.network.message.receive.GravityGripMessage
import com.atsuishio.superbwarfare.network.message.send.ContinuousFireMessage
import io.netty.buffer.Unpooled
import kotlinx.serialization.json.Json
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

class GravityGunTest {
    private val zero = Vec3.ZERO
    private val arm = Vec3(2.0, 0.0, 0.0)
    private val up = Vec3(0.0, 1.0, 0.0)
    private val tuning = FireActionInfo.Physics()

    @Test
    fun gunPreset() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
        val json = File(System.getProperty("sbw.projectDir", "."), "src/main/resources/data/superbwarfare/sbw/guns/gravity_gun.json").readText()
        val gun = Json.decodeFromString<DefaultGunData>(json)
        val mode = gun.fireModes.single()
        assertEquals(FireMode.AUTO, mode.mode)
        assertEquals(AmmoConsumer.AmmoConsumeType.INFINITE, gun.ammoConsumers.list.single().value.type)
        assertEquals(mode.name, gun.defaultFireMode)
        assertFalse(mode.isChargeMode())
        assertEquals(RightClickAction.MODIFIER, gun.rightClickAction)
        assertEquals(0, gun.maxEnergy)
        assertEquals(0, gun.ammoCostPerShoot)
        val preset = Json.decodeFromString<StringOrObject<FireActionInfo>>("""{"Type":"superbwarfare:gravity"}""").value
        assertEquals(preset, gun.fireAction?.value)
        assertFalse(preset.target.allowOccupied)
        assertEquals(FireActionInfo.Anchor.HitPoint, preset.primary.anchor)
        assertEquals(FireActionInfo.Rotation.KeepRotation, preset.secondary.rotation)
    }

    @Test
    fun packetRoundTrip() {
        val input = ContinuousFireMessage(14, ContinuousFireMessage.Action.UPDATE, true, -1)
        val grip = GravityGripMessage(2, 14, 6, arm, true)
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            encodeTo(buffer, input)
            encodeTo(buffer, grip)
            assertEquals(input, decodeFrom<ContinuousFireMessage>(buffer))
            assertEquals(grip, decodeFrom<GravityGripMessage>(buffer))
            assertEquals(0, buffer.readableBytes())
        } finally {
            buffer.release()
        }
    }

    @Test
    fun invalidParameters() {
        assertThrows(IllegalArgumentException::class.java) { FireActionInfo("test", maxDistance = 1.0) }
        assertThrows(IllegalArgumentException::class.java) { tuning.copy(maxForce = Double.POSITIVE_INFINITY) }
    }

    @Test
    fun overturnedHullRemainsSelectableBelowRoot() {
        val box = NativeHullBox(Vector3d(0.0, 1.5, 0.0), Vector3d(1.0, 0.5, 2.0), Quaterniond())
        val plan = NativeHullPlan.fromBindBoxes(listOf(box), 1000f)!!
        val root = Vec3(128.0, 66.0, -50.0)
        val pose = NativeRootSample(root, Quaternionf().rotateZ(Math.PI.toFloat()), zero, zero, true, false, 1)
        val eye = root.add(0.0, -1.5, -5.0)
        val center = root.add(0.0, -1.5, 0.0)
        val hit = plan.clipHull(pose, eye, center)!!
        assertEquals(3.0, eye.distanceTo(hit), 1e-5)
        assertNull(plan.clipHull(pose, eye, eye.add(0.0, 0.0, 2.0)))
        assertNull(plan.clipHull(pose, eye.add(0.0, 3.0, 0.0), center.add(0.0, 3.0, 0.0)))
    }

    @Test
    fun cornerPullAndDamping() {
        val grip = VehicleGrip(tuning, arm, null, zero)
        val pull = grip.pullAcceleration(up, zero, zero, zero, arm)
        assertEquals(tuning.maxAcceleration, pull.length(), 1e-6)
        assertTrue(arm.cross(pull).z > 0)
        val spin = Vec3(0.0, 0.0, 1.0)
        assertTrue(grip.pullAcceleration(zero, zero, zero, spin, arm).y < 0)
        assertNull(grip.rotationCorrection(Quaternionf(), spin))
        assertEquals(0.0, grip.pullAcceleration(up.scale(10.0), zero, up.scale(tuning.maxSpeed), zero, arm).length(), 1e-6)
    }

    @Test
    fun orientationUsesShortestArc() {
        val grip = VehicleGrip(tuning, zero, Quaternionf(), zero)
        val q = Quaternionf().rotateY(0.3f)
        val correction = grip.rotationCorrection(q, zero)!!
        assertTrue(correction.y < 0)
        assertEquals(correction.y, grip.rotationCorrection(q.mul(-1f), zero)!!.y, 1e-6)
        assertTrue(grip.rotationCorrection(Quaternionf(), up)!!.y < 0)
    }
}
