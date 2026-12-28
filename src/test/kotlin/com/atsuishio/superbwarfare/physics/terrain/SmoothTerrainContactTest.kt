package com.atsuishio.superbwarfare.physics.terrain

import cn.solarmoon.spark_core.physics.terrain.climb.ClimbWall
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField
import com.jme3.math.Vector3f
import com.simsilica.mathd.Quatd
import com.simsilica.mathd.Vec3d
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class SmoothTerrainContactTest {
    @Test
    fun `terrain face probe distinguishes adjacent blocks on section boundaries`() {
        val point = Vector3f(-16f, 64.5f, 0.5f)
        assertEquals(BlockPos(-17, 64, 0), terrainFaceBlock(point, Vector3f(1f, 0f, 0f)))
        assertEquals(BlockPos(-16, 64, 0), terrainFaceBlock(point, Vector3f(-1f, 0f, 0f)))
    }

    @Test
    fun `terrain face probe selects the supporting block under a wheel`() {
        val point = Vector3f(0.5f, 64f, -0.5f)
        assertEquals(BlockPos(0, 63, -1), terrainFaceBlock(point, Vector3f(0f, 1f, 0f)))
        assertEquals(BlockPos(0, 64, -1), terrainFaceBlock(point, Vector3f(0f, -1f, 0f)))
    }

    @Test
    fun `computeManifoldRewrite flips normalWorldOnB based on A vs B object order`() {
        val actionPoint = Vector3f(10f, 64f, -5f)
        val normalTowardWheel = Vector3f(0f, 1f, 0f)
        val bodyLoc = Vec3d(10.0, 64.50, -5.0)
        val terrainLoc = Vec3d(8.0, 72.0, -8.0)
        val identity = Quatd(0.0, 0.0, 0.0, 1.0)

        val asA = SmoothTerrainContactMath.computeManifoldRewrite(
            bodyIsObjectA = true,
            actionPointWorld = actionPoint,
            normalTowardBody = normalTowardWheel,
            distance = -0.02f,
            bodyLocation = bodyLoc,
            bodyRotation = identity,
            terrainLocation = terrainLoc,
            terrainRotation = identity,
        )
        assertNotNull(asA)
        asA!!
        assertEquals(0f, asA.normalWorldOnB.x, 1e-5f)
        assertEquals(1f, asA.normalWorldOnB.y, 1e-5f)
        assertEquals(0f, asA.normalWorldOnB.z, 1e-5f)
        assertEquals(-0.02f, asA.distance, 1e-6f)
        assertEquals(64.0f, asA.positionWorldOnTerrain.y, 1e-5f)
        assertEquals(64.0f, asA.positionWorldOnBody.y, 1e-5f)
        assertEquals(-0.50f, asA.localPointOnBody.y, 1e-5f)
        assertEquals(2.0f, asA.localPointOnTerrain.x, 1e-5f)
        assertEquals(-8.0f, asA.localPointOnTerrain.y, 1e-5f)
        assertEquals(3.0f, asA.localPointOnTerrain.z, 1e-5f)

        val asB = SmoothTerrainContactMath.computeManifoldRewrite(
            bodyIsObjectA = false,
            actionPointWorld = actionPoint,
            normalTowardBody = normalTowardWheel,
            distance = -0.02f,
            bodyLocation = bodyLoc,
            bodyRotation = identity,
            terrainLocation = terrainLoc,
            terrainRotation = identity,
        )
        assertNotNull(asB)
        asB!!
        assertEquals(0f, asB.normalWorldOnB.x, 1e-5f)
        assertEquals(-1f, asB.normalWorldOnB.y, 1e-5f)
        assertEquals(0f, asB.normalWorldOnB.z, 1e-5f)
        assertEquals(-0.02f, asB.distance, 1e-6f)
    }

    @Test
    fun `computeManifoldRewrite projects world point into rotated wheel local coordinates`() {
        val half = PI / 4.0
        val rotY90 = Quatd(0.0, sin(half), 0.0, cos(half))
        val bodyLoc = Vec3d(0.0, 1.0, 0.0)
        val actionPoint = Vector3f(1.0f, 0.9f, 0.0f)
        val rewrite = SmoothTerrainContactMath.computeManifoldRewrite(
            bodyIsObjectA = true,
            actionPointWorld = actionPoint,
            normalTowardBody = Vector3f(0f, 1f, 0f),
            distance = -0.03f,
            bodyLocation = bodyLoc,
            bodyRotation = rotY90,
            terrainLocation = Vec3d(0.0, 0.0, 0.0),
            terrainRotation = Quatd(0.0, 0.0, 0.0, 1.0),
        )
        assertNotNull(rewrite)
        rewrite!!
        assertEquals(0f, rewrite.localPointOnBody.x, 1e-4f)
        assertEquals(-0.1f, rewrite.localPointOnBody.y, 1e-4f)
        assertEquals(1.0f, rewrite.localPointOnBody.z, 1e-4f)
    }

    @Test
    fun `computeManifoldRewrite rejects degenerate normal or non-finite distance`() {
        val id = Quatd(0.0, 0.0, 0.0, 1.0)
        assertNull(
            SmoothTerrainContactMath.computeManifoldRewrite(
                true, Vector3f(0f, 0f, 0f), Vector3f(0f, 1f, 0f), Float.NaN,
                Vec3d(0.0, 0.5, 0.0), id, Vec3d(0.0, 0.0, 0.0), id,
            )
        )
        assertNull(
            SmoothTerrainContactMath.computeManifoldRewrite(
                true, Vector3f(0f, 0f, 0f), Vector3f(0f, 0f, 0f), -0.02f,
                Vec3d(0.0, 0.5, 0.0), id, Vec3d(0.0, 0.0, 0.0), id,
            )
        )
    }

    @Test
    fun `evaluateGroundContact rewrites climbable step side face into vertical low-penetration lift pad`() {
        val emptyField = LocalHeightField(3)
        // 可爬台阶竖直侧面（含硬软交界处高度场返回 -Infinity 的场景）：应转为竖直 +Y 抬升垫
        val pad = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(0.5f, 0.5f, 13.52f),
            wheelVelocity = Vector3f(0f, 0f, 4f),
            radiusM = 0.5f,
            worldContactPoint = Vector3f(0.5f, 0.45f, 14.0f),
            rawNormalTowardBody = Vector3f(0f, 0f, -1f),
            distance = -0.02f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = null,
            erpRate = 12f,
            liftPenetrationM = 0.039f,
        )
        assertEquals(GroundContactResponse.PAD, pad.response)
        assertTrue(pad.grounded)
        assertTrue(pad.clearImpulses)
        assertTrue(pad.zeroRestitution)
        assertEquals(0f, pad.normalTowardBody!!.x, 1e-5f)
        assertEquals(1f, pad.normalTowardBody!!.y, 1e-5f)
        assertEquals(0f, pad.normalTowardBody!!.z, 1e-5f)
        assertEquals(-0.039f, pad.distance, 1e-5f)
        // 作用点从轮底 (0.5, 0.0, 13.52) 向侧面接触点 (0.5, 0.45, 14.0) 插值 0.3
        assertEquals(0.45f * 0.3f, pad.actionPointWorld!!.y, 1e-4f)
        assertEquals(13.52f + (14.0f - 13.52f) * 0.3f, pad.actionPointWorld!!.z, 1e-4f)
    }

    @Test
    fun `evaluateGroundContact preserves near-contact supporting floor and clamps deep penetration`() {
        val emptyField = LocalHeightField(3)
        // 微米级近接触正距离支撑面绝不被取消
        val nearFloor = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(0.5f, 0.500001f, 0.5f),
            wheelVelocity = Vector3f(0f, 0f, 0f),
            radiusM = 0.5f,
            worldContactPoint = Vector3f(0.5f, 0f, 0.5f),
            rawNormalTowardBody = Vector3f(0f, 1f, 0f),
            distance = 0.000001f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = null,
            erpRate = 12f,
            liftPenetrationM = 0.039f,
        )
        assertEquals(GroundContactResponse.ORIGINAL, nearFloor.response)
        assertTrue(nearFloor.grounded)
        assertTrue(nearFloor.distance.isNaN())

        // 过深承载面侵入被钳到 liftPenetrationM，避免越过 splitImpulse 阈值弹射
        val deepFloor = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(0.5f, 0.35f, 0.5f),
            wheelVelocity = Vector3f(0f, 0f, 0f),
            radiusM = 0.5f,
            worldContactPoint = Vector3f(0.5f, 0f, 0.5f),
            rawNormalTowardBody = Vector3f(0f, 1f, 0f),
            distance = -0.15f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = null,
            erpRate = 12f,
            liftPenetrationM = 0.039f,
        )
        assertEquals(GroundContactResponse.ORIGINAL, deepFloor.response)
        assertEquals(-0.039f, deepFloor.distance, 1e-5f)
        assertTrue(deepFloor.clearImpulses)
    }

    @Test
    fun `evaluateGroundContact blocks tall ClimbWall side impact without breaking floor support`() {
        val emptyField = LocalHeightField(3)
        val wall = ClimbWall(BlockPos(1, 0, 0), Vector3f(-1f, 0f, 0f), 0.03f, 2.0f, false)

        val sideHit = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(0.53f, 0.5f, 0.5f),
            wheelVelocity = Vector3f(3f, 0f, 0f),
            radiusM = 0.5f,
            worldContactPoint = Vector3f(1.0f, 0.5f, 0.5f),
            rawNormalTowardBody = Vector3f(-1f, 0f, 0f),
            distance = -0.03f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = wall,
            erpRate = 12f,
            liftPenetrationM = 0.039f,
        )
        assertEquals(GroundContactResponse.WALL, sideHit.response)
        assertFalse(sideHit.grounded)
        assertEquals(-1f, sideHit.normalTowardBody!!.x, 1e-5f)
        assertEquals(-0.03f, sideHit.distance, 1e-5f)

        val floorHit = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(0.53f, 0.49f, 0.5f),
            wheelVelocity = Vector3f(3f, 0f, 0f),
            radiusM = 0.5f,
            worldContactPoint = Vector3f(0.53f, 0f, 0.5f),
            rawNormalTowardBody = Vector3f(0f, 1f, 0f),
            distance = -0.01f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = wall,
            erpRate = 12f,
            liftPenetrationM = 0.039f,
        )
        assertEquals(GroundContactResponse.ORIGINAL, floorHit.response)
        assertTrue(floorHit.grounded)
    }

    @Test
    fun `evaluateGroundContact hull GROUND mode ignores sharp step corner above smooth ramp and blocks tall walls`() {
        val rampNormal = Vector3f(0f, 0.85f, -0.52678f).normalize()
        // 车体前保险杠在可爬台阶上高于平滑高度场表面（penetration <= 0），应返回 IGNORE 跳过尖角卡阻
        val aboveRamp = SmoothTerrainContactMath.evaluateClimbableFieldResult(
            wheelCenter = Vector3f(3.5f, 1.2f, 2.5f),
            wheelVelocity = Vector3f(0f, 0f, 5f),
            radiusM = 0f,
            worldContactPoint = Vector3f(3.5f, 0.95f, 4.0f),
            rawNormalTowardBody = Vector3f(0f, 0f, -1f),
            distance = -0.02f,
            field = LocalHeightField.ContactResult(Vector3f(3.5f, 0.55f, 4.0f), rampNormal, -0.40f),
            erpRate = 0f,
            liftPenetrationM = 0.039f,
            climbAssist = false,
        )
        assertEquals(GroundContactResponse.IGNORE, aboveRamp.response)
        assertTrue(aboveRamp.clearImpulses)
        assertTrue(aboveRamp.zeroRestitution)
        assertTrue(aboveRamp.zeroFriction)
        assertEquals(SmoothTerrainContactMath.DISABLED_CONTACT_DISTANCE, aboveRamp.distance, 1e-3f)

        // 若车体压入平滑面下方（penetration > 0），应转为 HEIGHT_FIELD 沿平滑坡面滑上
        val intoRamp = SmoothTerrainContactMath.evaluateClimbableFieldResult(
            wheelCenter = Vector3f(3.5f, 0.8f, 2.5f),
            wheelVelocity = Vector3f(0f, 0f, 5f),
            radiusM = 0f,
            worldContactPoint = Vector3f(3.5f, 0.10f, 4.0f),
            rawNormalTowardBody = Vector3f(0f, 0f, -1f),
            distance = -0.05f,
            field = LocalHeightField.ContactResult(Vector3f(3.5f, 0.55f, 4.0f), rampNormal, 0.45f),
            erpRate = 0f,
            liftPenetrationM = 0.039f,
            climbAssist = false,
        )
        assertEquals(GroundContactResponse.HEIGHT_FIELD, intoRamp.response)
        assertTrue(intoRamp.normalTowardBody!!.y > 0.5f)
        assertEquals(-0.039f, intoRamp.distance, 1e-5f)
        assertEquals(.45f, intoRamp.slopeDepthM)
        assertEquals(0f, SmoothTerrainContactMath.slopeClearance(1f))
        assertEquals(0f, SmoothTerrainContactMath.slopeClearance(0f))
        assertEquals(.025f, SmoothTerrainContactMath.slopeClearance(.707f), 1e-5f)

        // 跨硬软交界（高度场无效）但属于可爬方块侧面：车体走竖直 PAD（保留原接触点），不被侧面卡死
        val emptyField = LocalHeightField(3)
        val crossSurfaceSide = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(3.5f, 1.0f, 2.5f),
            wheelVelocity = Vector3f(0f, 0f, 5f),
            radiusM = 0f,
            worldContactPoint = Vector3f(3.5f, 0.6f, 4.0f),
            rawNormalTowardBody = Vector3f(0f, 0f, -1f),
            distance = -0.02f,
            inClimbableSet = true,
            heightField = emptyField,
            wall = null,
            erpRate = 0f,
            liftPenetrationM = 0.039f,
            climbAssist = false,
        )
        assertEquals(GroundContactResponse.PAD, crossSurfaceSide.response)
        assertEquals(1f, crossSurfaceSide.normalTowardBody!!.y, 1e-5f)
        assertNull(crossSurfaceSide.actionPointWorld)

        // 超高墙（不在 inClimbableSet 内）：车体保持 ORIGINAL 实体阻挡
        val tallWall = SmoothTerrainContactMath.evaluateGroundContact(
            wheelCenter = Vector3f(3.5f, 1.0f, 2.5f),
            wheelVelocity = Vector3f(0f, 0f, 5f),
            radiusM = 0f,
            worldContactPoint = Vector3f(3.5f, 1.2f, 4.0f),
            rawNormalTowardBody = Vector3f(0f, 0f, -1f),
            distance = -0.02f,
            inClimbableSet = false,
            heightField = emptyField,
            wall = null,
            erpRate = 0f,
            liftPenetrationM = 0.039f,
            climbAssist = false,
        )
        assertEquals(GroundContactResponse.ORIGINAL, tallWall.response)
        assertFalse(tallWall.grounded)
    }

    @Test
    fun `interpolateTiltedSupportY extrapolates uphill overhang without weakening flat wall or downhill valley`() {
        // 1. 截图场景：后轴在 z=0, y=0；前轴在 z=4, y=1；车头外伸到 z=5.2 碰 y=2 台阶
        val noseUphill = SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = 0.0, rearZ = 0.0, rearBottomY = 0.0f,
            frontX = 0.0, frontZ = 4.0, frontBottomY = 1.0f,
            queryWorldX = 0.0f, queryWorldZ = 5.2f,
        )
        // t = 5.2 / 4.0 = 1.30 -> refBottomY = 1.30（上限 1.30 + 1.05 = 2.35 >= 2.0，且 < 3.0 挡住真 2 格墙）
        assertEquals(1.30f, noseUphill, 1e-4f)

        // 2. 极远外推受 maxExtrapolationRatio 封顶（t 最多 1.45）
        val farNose = SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = 0.0, rearZ = 0.0, rearBottomY = 0.0f,
            frontX = 0.0, frontZ = 4.0, frontBottomY = 1.0f,
            queryWorldX = 0.0f, queryWorldZ = 10.0f,
        )
        assertEquals(1.45f, farNose, 1e-4f)

        // 3. 平地行驶（rear=0, front=0）：车头外推严格保持 0.0，绝不放行 2 格实墙
        val flatNose = SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = 0.0, rearZ = 0.0, rearBottomY = 0.0f,
            frontX = 0.0, frontZ = 4.0, frontBottomY = 0.0f,
            queryWorldX = 0.0f, queryWorldZ = 5.5f,
        )
        assertEquals(0.0f, flatNose, 1e-5f)

        // 4. 下坡进谷底（rear=1, front=0）：车头不往地下外推，保持 0.0，防止谷底 1 格台阶卡住车头
        val downhillNose = SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = 0.0, rearZ = 0.0, rearBottomY = 1.0f,
            frontX = 0.0, frontZ = 4.0, frontBottomY = 0.0f,
            queryWorldX = 0.0f, queryWorldZ = 5.2f,
        )
        assertEquals(0.0f, downhillNose, 1e-5f)

        // 5. 倒车上坡（rear=1, front=0）：车尾 z=-1.0 允许对称抬头外推
        val reverseTail = SmoothTerrainContactMath.interpolateTiltedSupportY(
            rearX = 0.0, rearZ = 0.0, rearBottomY = 1.0f,
            frontX = 0.0, frontZ = 4.0, frontBottomY = 0.0f,
            queryWorldX = 0.0f, queryWorldZ = -1.0f,
        )
        assertEquals(1.25f, reverseTail, 1e-4f)
    }

    @Test
    fun `isRawTerrainGrounded accepts upward shallow or penetrating contacts and rejects walls ceilings or wide gaps`() {
        assertTrue(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, 1f, 0f), -0.01f))
        assertTrue(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, 1f, 0f), 0.005f))
        assertFalse(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(1f, 0f, 0f), -0.01f))
        assertFalse(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, -1f, 0f), -0.01f))
        assertFalse(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, 1f, 0f), 0.05f))
        assertFalse(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, Float.NaN, 0f), -0.01f))
        assertFalse(SmoothTerrainContactMath.isRawTerrainGrounded(Vector3f(0f, 1f, 0f), Float.NaN))
    }
}
