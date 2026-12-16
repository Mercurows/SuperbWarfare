package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.network.message.send.AircraftAxes
import com.atsuishio.superbwarfare.network.message.send.VehicleMovementMessage
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehicleSnapshot
import com.atsuishio.superbwarfare.physics.VehicleSnapshotTimeline
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * W1 回归测试：锁定固定翼质心/翼展基线、FPV 编解码与空格防抖、无人机配置以及呈现时间轴插值区间。
 */
class AirAndDroneRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun readVehicleJson(id: String): JsonObject {
        val candidates = listOf(
            File("src/main/resources/data/superbwarfare/sbw/vehicles/$id.json"),
            File("../src/main/resources/data/superbwarfare/sbw/vehicles/$id.json"),
        )
        val file = candidates.first { it.isFile }
        return json.parseToJsonElement(file.readText()).jsonObject
    }

    @Test
    fun fixedWingReferenceComAndTom6WingSpanMatchBaselineWithoutCollisionObb() {
        val ju87 = AirLandingGearNativePhysicsTest.loadFromResources("ju_87").spec
        assertEquals(1.469, ju87.bodyLocalCenter.y, 1.0e-3)
        assertEquals(-0.344, ju87.bodyLocalCenter.z, 1.0e-3)
        assertTrue(ju87.chassisHalfExtents.y < 2.05, "ju_87 wheel spats must be clipped before extent: ${ju87.chassisHalfExtents}")

        val a10a = AirLandingGearNativePhysicsTest.loadFromResources("a_10a").spec
        assertEquals(1.78, a10a.bodyLocalCenter.y, 1.0e-3)

        val ac130h = AirLandingGearNativePhysicsTest.loadFromResources("ac_130h").spec
        assertEquals(8.219, ac130h.bodyLocalCenter.y, 1.0e-3)

        val kv16 = AirLandingGearNativePhysicsTest.loadFromResources("kv_16").spec
        assertEquals(0.591, kv16.bodyLocalCenter.y, 1.0e-3)
        assertEquals(-0.109, kv16.bodyLocalCenter.z, 1.0e-3)

        val tom6 = AirLandingGearNativePhysicsTest.loadFromResources("tom_6").spec
        assertEquals(1.28, tom6.aero.wingSpanM, 1.0e-3)
    }

    @Test
    fun fpvDroneAxesCodecIsUnityAndActionKeyToggleHasRisingEdgeOnly() {
        val heli = true
        val rawYaw = 0.65
        val rawPitch = -0.42
        val encodedYaw = AircraftAxes.encode(rawYaw * AircraftAxes.yawScale(heli))
        val encodedPitch = AircraftAxes.encode(rawPitch * AircraftAxes.pitchScale(heli))
        assertEquals(rawYaw, AircraftAxes.decode(encodedYaw) / AircraftAxes.yawScale(heli), 0.015)
        assertEquals(rawPitch, AircraftAxes.decode(encodedPitch) / AircraftAxes.pitchScale(heli), 0.015)

        // 连续按住空格 10 个 tick，仅第 1 个 tick 产生上升沿，绝不 20Hz 反复翻转悬停模式
        val actionBit = VehicleMovementMessage.ACTION_KEY.toShort()
        var held = false
        var pending = false
        var rises = 0
        repeat(10) {
            val effective = VehicleMovementMessage.toggleKeys(actionBit, held, pending)
            val down = (effective.toInt() and VehicleMovementMessage.ACTION_KEY) != 0
            if (down) rises++
            held = true
            pending = false
        }
        assertEquals(1, rises, "holding space must trigger exactly one hover toggle edge")
    }

    @Test
    fun droneDecouplesVanillaTurnAndFpvKeepsBothShadersEnabled() {
        val drone = readVehicleJson("drone")
        assertEquals(0.25, drone["MouseSensitivity"]!!.jsonPrimitive.doubleOrNull!!, 1.0e-6)
        val seat0 = drone["Seats"]!!.jsonArray[0].jsonObject
        val sens = (seat0["Sensitivity"] as JsonArray).map { it.jsonPrimitive.doubleOrNull ?: -1.0 }
        assertEquals(listOf(0.0, 0.0, 0.0), sens)
        assertFalse(seat0["CameraPos"]!!.jsonObject["HasThirdPersonFreeCamera"]!!.jsonPrimitive.booleanOrNull!!)

        val fpv = readVehicleJson("fpv_drone")
        assertEquals(0.24, fpv["MouseSensitivity"]!!.jsonPrimitive.doubleOrNull!!, 1.0e-6)
        // 用户明确要求：不关闭 fpv_drone 原有的 1P/3P 故障着色器
        assertEquals("superbwarfare:drone", fpv["FirstPersonShader"]!!.jsonPrimitive.content)
        assertEquals("superbwarfare:drone", fpv["ThirdPersonShader"]!!.jsonPrimitive.content)
    }

    @Test
    fun presentationTimelineExposesDistinctTickStartAndEndForContinuousInterpolation() {
        val timeline = VehicleSnapshotTimeline()
        for (i in 0..4) {
            timeline.accept(
                VehicleSnapshot(
                    RigidState(i.toLong(), 0, Vec3(i * 1.0, 10.0, 0.0), Quaternionf(), Vec3(20.0, 0.0, 0.0), Vec3.ZERO, false),
                    VehiclePhysicsRenderState(physicsFrame = i.toLong()),
                )
            )
        }
        timeline.advanceTick(0.05)
        val start = timeline.sample(0f)!!.rigid.position
        val mid = timeline.sample(0.5f)!!.rigid.position
        val end = timeline.sample(1f)!!.rigid.position
        assertTrue(end.x > start.x + 0.5, "start=$start end=$end must span a non-zero interpolation interval")
        assertEquals((start.x + end.x) * 0.5, mid.x, 1.0e-6)
    }
}
