package com.atsuishio.superbwarfare.physics.air

import com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera
import com.atsuishio.superbwarfare.tools.CAMERA_CLIP_MARGIN
import com.atsuishio.superbwarfare.tools.clipCameraRay
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.floor

/**
 * 固定翼在地面停放/滑跑/机腹着地时的第三人称摄像机防卡地下回归测试。
 *
 * 复现并锁定三类根因：
 * 1. 起落架受静载压缩导致实体脚底原点 y < groundY 时，遮挡射线起点陷入地面方块；
 * 2. 旧 CameraTool.getMaxZoom 命中起点方块后盲目沿 -dir 倒退 1.0 m，把相机踹入地下；
 * 3. tom_6 走数值偏移路径时未叠加座位/机身枢轴高度导致相机贴地。
 */
class AircraftGroundCameraClipTest {

    /** 模拟平坦实心地面（y < groundY 全部为实心方块）的精确 Minecraft 风格体素射线检测。 */
    private fun flatGroundClip(groundY: Double): (Vec3, Vec3) -> Vec3? = { start, end ->
        when {
            start.y < groundY -> start
            end.y < groundY -> {
                val dy = start.y - end.y
                if (dy <= 1.0e-12) start
                else {
                    val t = ((start.y - groundY) / dy).coerceIn(0.0, 1.0)
                    start.add(end.subtract(start).scale(t))
                }
            }
            else -> null
        }
    }

    @Test
    fun groundedFixedWingsWithCompressedGearNeverClipUnderground() {
        val groundY = 64.0
        data class FixedWingGroundCase(
            val name: String,
            val bbHeight: Double,
            val footSinkM: Double,
            val camera3pModelOffset: Vec3,
        )

        val cases = listOf(
            FixedWingGroundCase("a_10a", 2.625, 0.08, Vec3(0.0, 4.65, 10.075)),
            FixedWingGroundCase("a_10a_belly", 2.625, 0.70, Vec3(0.0, 4.65, 10.075)),
            FixedWingGroundCase("ac_130h", 6.8125, 0.12, Vec3(0.0, 13.9, 37.45)),
            FixedWingGroundCase("ju_87", 2.5, 0.05, Vec3(0.0, 4.65, 10.075)),
            FixedWingGroundCase("kv_16", 1.0, 0.05, Vec3(0.0, 2.6, 5.625)),
        )

        val identityModelToWorld = Matrix4f()
        val groundClip = flatGroundClip(groundY)

        for (case in cases) {
            val worldOrigin = Vec3(0.5, groundY - case.footSinkM, 0.5)
            val desiredCamera = worldOrigin.add(case.camera3pModelOffset)
            val pivot = VehicleBoneCamera.thirdPersonClipPivot(worldOrigin, identityModelToWorld, case.bbHeight)

            assertTrue(
                pivot.y > groundY + 0.1,
                "${case.name}: clip pivot must stay above ground, got pivot.y=${pivot.y}",
            )

            val clipped = clipCameraRay(pivot, desiredCamera, clip = groundClip)
            assertEquals(desiredCamera.x, clipped.x, 1.0e-6, "${case.name}: x must stay unclipped on open runway")
            assertEquals(desiredCamera.y, clipped.y, 1.0e-6, "${case.name}: y must stay unclipped on open runway")
            assertEquals(desiredCamera.z, clipped.z, 1.0e-6, "${case.name}: z must stay unclipped on open runway")
            assertTrue(clipped.y > groundY + 1.0, "${case.name}: camera must never drop underground")
        }
    }

    @Test
    fun legacyFootOriginEmbeddedInGroundStillEscapesWithoutBacktrackingUnderground() {
        val groundY = 64.0
        val groundClip = flatGroundClip(groundY)

        // 即使旧调用方把起点放在地面以下 5 cm 且紧贴方块 Z 边界（跨两个同高草方块才出地面）
        val embeddedOrigin = Vec3(0.5, groundY - 0.05, 0.995)
        val desired = Vec3(0.5, groundY + 4.60, 11.07)

        val clipped = clipCameraRay(embeddedOrigin, desired, clip = groundClip)
        assertEquals(desired.x, clipped.x, 1.0e-6)
        assertEquals(desired.y, clipped.y, 1.0e-6)
        assertEquals(desired.z, clipped.z, 1.0e-6)
        assertTrue(clipped.y > groundY, "camera must escape start ground voxel instead of backtracking underground")
    }

    @Test
    fun solidWallAndBuriedHullClampBetweenOriginAndDesiredWithoutBacktracking() {
        val origin = Vec3(0.5, 65.5, 0.5)
        val desired = Vec3(0.5, 68.5, 10.5)
        val toVec = desired.subtract(origin)
        val dir = toVec.normalize()

        // 1. 距起点仅 0.2 m（小于 margin）的近墙：绝不能倒退至 origin 之后
        val nearWall = origin.add(dir.scale(0.2))
        val clippedNear = clipCameraRay(origin, desired) { _, _ -> nearWall }
        assertEquals(origin.x, clippedNear.x, 1.0e-6)
        assertEquals(origin.y, clippedNear.y, 1.0e-6)
        assertEquals(origin.z, clippedNear.z, 1.0e-6)

        // 2. 距起点 4.0 m 的墙壁：拉回至 4.0 - CAMERA_CLIP_MARGIN
        val midWall = origin.add(dir.scale(4.0))
        val clippedMid = clipCameraRay(origin, desired) { _, _ -> midWall }
        val expectedMid = origin.add(dir.scale(4.0 - CAMERA_CLIP_MARGIN))
        assertEquals(expectedMid.x, clippedMid.x, 1.0e-6)
        assertEquals(expectedMid.y, clippedMid.y, 1.0e-6)
        assertEquals(expectedMid.z, clippedMid.z, 1.0e-6)

        // 3. 整机深埋在实心岩体中：每步探测都立即在起点命中，应原地停在 origin 而不是透视出墙或反向倒退
        val clippedBuried = clipCameraRay(origin, desired) { start, _ -> start }
        assertEquals(origin.x, clippedBuried.x, 1.0e-6)
        assertEquals(origin.y, clippedBuried.y, 1.0e-6)
        assertEquals(origin.z, clippedBuried.z, 1.0e-6)
    }

    @Test
    fun freeLookAimedBelowGroundStopsSafelyAboveSurface() {
        val groundY = 64.0
        val pivot = Vec3(0.5, groundY + 1.5, 0.5)
        val desiredUnderground = Vec3(0.5, groundY - 3.0, 10.5)

        val clipped = clipCameraRay(pivot, desiredUnderground, clip = flatGroundClip(groundY))
        assertTrue(clipped.y > groundY, "free-look camera pointed underground must stay above ground, got ${clipped.y}")
        assertTrue(clipped.y <= pivot.y, "camera must stay along [pivot, desired] segment")
    }

    @Test
    fun tom6NumericThirdPersonCameraStaysAboveGroundOnRunway() {
        val groundY = 64.0
        val rigidPos = Vec3(0.5, groundY - 0.03, 0.5)
        val levelRot = Quaternionf()
        // tom_6.json: ThirdPersonCameraPos = [-0.5, 0, 1] -> getThirdPersonCameraPosition = Vec3(1.0, 0.0, -0.5)
        val offset = Vec3(1.0, 0.0, -0.5)
        val pivotLocalY = 1.6 // seat_1 + rider eye height

        val (pivot, view) = VehicleBoneCamera.aircraftOffsetCameraPose(
            rigidPosition = rigidPos,
            rigidRotation = levelRot,
            pivotLocalY = pivotLocalY,
            offset = offset,
            freeYawDeg = 0.0,
            freePitchDeg = 0.0,
            followRoll = true,
        )
        assertNotNull(view)
        assertTrue(pivot.y > groundY + 1.0, "tom_6 pivot must be well above ground, got ${pivot.y}")

        val clipped = clipCameraRay(pivot, view!!.position, clip = flatGroundClip(groundY))
        assertEquals(view.position.y, clipped.y, 1.0e-6)
        assertTrue(clipped.y > groundY + 1.0, "tom_6 third-person camera must not sit on/under ground, got ${clipped.y}")
        // 验证跨多个方块边界的整数网格地板判断正常
        assertTrue(floor(clipped.y) >= groundY)
    }
}
