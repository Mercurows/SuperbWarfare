package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.entity.GunMountPose
import com.atsuishio.superbwarfare.client.renderer.entity.GunMountPoseInput
import com.atsuishio.superbwarfare.network.message.receive.VehiclePhysicsStateMessage
import com.atsuishio.superbwarfare.physics.ArticulationRenderState
import com.atsuishio.superbwarfare.physics.RigidState
import com.atsuishio.superbwarfare.physics.VehiclePhysicsRenderState
import com.atsuishio.superbwarfare.physics.VehicleSnapshot
import com.atsuishio.superbwarfare.physics.VehicleSnapshotTimeline
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockAnimationFile
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import io.netty.buffer.Unpooled
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import org.joml.Quaternionf
import org.joml.Vector3f
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs

/**
 * Server-solved gun mount from packet to bones: wire round trip, presentation sampling,
 * and the shipped 99A model posed by the same code the renderer calls.
 */
class TurretArticulationRenderSyncTest {
    private val assets = File("src/main/resources/assets/superbwarfare")

    private val mount = ArticulationRenderState(
        turretYawRad = 1.25f,
        barrelPitchRad = -0.2f,
        barrelRecoilM = 0.42f,
        barrelRecoilVelMps = -1.5f,
        recoilBone = "barrel_action",
        turretBlockedDirection = 1,
        barrelBlockedDirection = -1,
    )

    private fun rigid(frame: Long) = RigidState(
        frame, frame, Vec3(0.0, 64.0, 0.0), Quaternionf(), Vec3.ZERO, Vec3.ZERO, true,
    )

    private fun roundTrip(message: VehiclePhysicsStateMessage): VehiclePhysicsStateMessage {
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        try {
            ByteBufEncoder(buffer).encodeSerializableValue(VehiclePhysicsStateMessage.serializer(), message)
            val decoded = ByteBufDecoder(buffer).decodeSerializableValue(VehiclePhysicsStateMessage.serializer())
            assertEquals(0, buffer.readableBytes(), "decoder must consume the whole packet")
            return decoded
        } finally {
            buffer.release()
        }
    }

    @Test
    fun theStatePacketCarriesTheGunMountAndRejectsNonFiniteJoints() {
        val render = VehiclePhysicsRenderState(physicsFrame = 7, articulation = mount)
        val sent = VehiclePhysicsStateMessage.of(5, rigid(7), render)
        val received = roundTrip(sent)
        assertEquals(sent, received)
        assertEquals(mount, received.articulation)
        assertTrue(received.isWellFormed())

        val without = roundTrip(VehiclePhysicsStateMessage.of(5, rigid(7)))
        assertNull(without.articulation)
        assertTrue(without.isWellFormed())

        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            val corrupted = listOf(
                mount.copy(turretYawRad = bad),
                mount.copy(barrelPitchRad = bad),
                mount.copy(barrelRecoilM = bad),
                mount.copy(barrelRecoilVelMps = bad),
            )
            for (state in corrupted) {
                assertFalse(received.copy(articulation = state).isWellFormed(), "accepted $state")
            }
        }
    }

    @Test
    fun yawTakesTheShortArcWhilePitchAndStrokeInterpolateLinearly() {
        val degree = (PI / 180.0).toFloat()
        val from = VehiclePhysicsRenderState(
            articulation = ArticulationRenderState(179f * degree, 0.10f, 0.0f, 0.0f, "barrel_action"),
        )
        val to = VehiclePhysicsRenderState(
            articulation = ArticulationRenderState(-179f * degree, -0.30f, 0.48f, 2.0f, "barrel_action"),
        )

        val quarter = checkNotNull(from.interpolate(to, 0.25f).articulation)

        // Short arc: 179 -> 181 degrees, never back through zero.
        assertEquals((179.5 * PI / 180.0), quarter.turretYawRad.toDouble(), 1.0e-5)
        assertEquals(0.0, quarter.barrelPitchRad.toDouble(), 1.0e-6)
        assertEquals(0.12, quarter.barrelRecoilM.toDouble(), 1.0e-6)
        assertEquals(0.5, quarter.barrelRecoilVelMps.toDouble(), 1.0e-6)
        assertEquals("barrel_action", quarter.recoilBone)
    }

    @Test
    fun theGunMountSamplesTheSameInstantAsTheWholeSnapshot() {
        val timeline = VehicleSnapshotTimeline()
        for (frame in 0L..30L step 3L) {
            val state = ArticulationRenderState(
                turretYawRad = frame * 0.05f,
                barrelPitchRad = -frame * 0.004f,
                barrelRecoilM = frame * 0.01f,
                barrelRecoilVelMps = 0.6f,
            )
            timeline.accept(
                VehicleSnapshot(rigid(frame), VehiclePhysicsRenderState(physicsFrame = frame, articulation = state)),
            )
        }
        var compared = 0
        repeat(8) {
            timeline.advanceTick()
            for (partial in listOf(0f, 0.3f, 0.7f, 1f)) {
                val whole = checkNotNull(timeline.sample(partial)).render.articulation
                assertNotNull(whole)
                assertEquals(whole, timeline.sampleArticulation(partial))
                compared++
            }
        }
        assertEquals(32, compared)
    }

    private fun definition(): TrackedVehicleDefinition = Json { ignoreUnknownKeys = true; isLenient = true }
        .decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )

    private fun animationFile(): BedrockAnimationFile = GsonUtil.CLIENT_GSON.fromJson(
        File(assets, "animations/bedrock/vehicle/ztz_99a.animation.json").readText(),
        BedrockAnimationFile::class.java,
    )

    /** Baked the way the reload listener bakes it; [options] can drop the animation file. */
    private fun bakedInstance(
        options: BakerOptions = BakerOptions.ofAnimationFile(animationFile()),
    ): VehicleModelInstance {
        val pojo = GsonUtil.CLIENT_GSON.fromJson(
            File(assets, "models/bedrock/vehicle/ztz_99a.geo.json").readText(),
            BedrockModelPOJO::class.java,
        )
        val preserved = VehicleModelReloadListener.preservedBones(definition())
        return VehicleModelInstance(BakedBedrockModel.bake(pojo, options.withPreservedBoneRegexes(preserved)))
    }

    private fun input(state: ArticulationRenderState?, physicalRecoil: Boolean) = GunMountPoseInput(
        mount = state,
        physicalRecoil = physicalRecoil,
        commandedTurretYawDeg = 33f,
        commandedTurretPitchDeg = -4f,
        minBarrelDeg = -5f,
        maxBarrelDeg = 20f,
        shipYawDeg = 0f,
        yawWhileShootDeg = 40f,
        recoilShake = 3f,
    )

    /** Posed pivot of a bone. The global transform maps authored model coordinates, in blocks. */
    private fun VehicleModelInstance.position(name: String): Vector3f {
        val bone = checkNotNull(getBone(name)) { "model has no bone $name" }
        val authored = bone.definition()
        return bone.getGlobalTransform(this)
            .transformPosition(Vector3f(authored.pivotX(), authored.pivotY(), authored.pivotZ()))
    }

    @Test
    fun theRecoilBoneSurvivesBakingWithoutAnyAnimationClipReferencingIt() {
        assertEquals("barrel_action", definition().barrelRecoil?.recoilBone)
        assertNotNull(bakedInstance(BakerOptions.defaults()).getBone("barrel_action"))
    }

    @Test
    fun theSolvedMountPosesTheShippedModelAndAddsNoCosmeticHullShake() {
        val instance = bakedInstance()
        val base = checkNotNull(instance.getBone("base"))
        val action = checkNotNull(instance.getBone("barrel_action"))
        val restBase = Vector3f(base.x, base.y, base.z)
        val restBaseRotation = Quaternionf(base.rotation)
        val restAction = Vector3f(action.x, action.y, action.z)

        val shownYaw = GunMountPose.apply(instance, input(mount, physicalRecoil = true))

        assertEquals(mount.turretYawRad, shownYaw)
        assertRotation(Quaternionf().rotationY(mount.turretYawRad), instance.getBone("turret")!!.rotation)
        // Joint pitch -0.2 rad raises the muzzle, which is +X on the bone.
        assertRotation(Quaternionf().rotationX(0.2f), instance.getBone("barrel")!!.rotation)
        assertEquals(restAction.x, action.x, 1.0e-6f)
        assertEquals(restAction.y, action.y, 1.0e-6f)
        assertEquals(action.definition().bindZ() + mount.barrelRecoilM * 16f, action.z, 1.0e-5f)
        assertEquals(restBase, Vector3f(base.x, base.y, base.z), "hull bone must not shake")
        assertRotation(restBaseRotation, base.rotation)
    }

    @Test
    fun theRecoilStrokeMovesTheBarrelTowardItsTrunnion() {
        for (yaw in listOf(0f, (PI / 2.0).toFloat())) {
            val posed = ArticulationRenderState(yaw, -0.25f, 0f, 0f, "barrel_action")
            val instance = bakedInstance()
            GunMountPose.apply(instance, input(posed, physicalRecoil = true))
            val trunnion = instance.position("barrel")
            val rest = instance.position("barrel_action")

            GunMountPose.apply(instance, input(posed.copy(barrelRecoilM = 0.5f), physicalRecoil = true))
            val recoiled = instance.position("barrel_action")

            val towardTrunnion = Vector3f(trunnion).sub(rest)
            val moved = Vector3f(recoiled).sub(rest)
            // The two pivots are 110.94 px apart in the file, 6.93 m.
            assertEquals(110.9385f / 16f, towardTrunnion.length(), 0.01f)
            // The muzzle-side pivot sits 0.47 px off the tube axis, hence not exactly parallel.
            assertTrue(
                Vector3f(moved).normalize().dot(Vector3f(towardTrunnion).normalize()) > 0.999f,
                "yaw=$yaw moved=$moved toward=$towardTrunnion",
            )
            assertEquals(0.5f, moved.length(), 0.001f)
        }
    }

    @Test
    fun withoutASimulatedMountTheCommandedAnglesAndHullShakeRemain() {
        val instance = bakedInstance()
        val base = checkNotNull(instance.getBone("base"))
        val action = checkNotNull(instance.getBone("barrel_action"))
        val restZ = base.z
        val restActionZ = action.z

        val shownYaw = GunMountPose.apply(instance, input(null, physicalRecoil = false))

        assertEquals((33.0 * PI / 180.0), shownYaw.toDouble(), 1.0e-6)
        assertRotation(Quaternionf().rotationX((4.0 * PI / 180.0).toFloat()), instance.getBone("barrel")!!.rotation)
        assertEquals(restActionZ, action.z)
        assertTrue(abs(base.z - restZ) > 0.1f, "legacy shake must still run: ${base.z}")
    }

    /**
     * The renderer drops the whole cannon clip for a simulated recoil. That is only safe while
     * the clip holds nothing but the canned stroke, and other clips leave the barrel alone.
     */
    @Test
    fun theDroppedCannonClipHoldsOnlyTheCannedStroke() {
        val file = Json.parseToJsonElement(File(assets, "animations/bedrock/vehicle/ztz_99a.animation.json").readText())
        val clips = file.jsonObject.getValue("animations").jsonObject
        fun bones(clip: String) = clips.getValue(clip).jsonObject["bones"]?.jsonObject?.keys ?: emptySet()

        assertEquals(setOf("barrel_action", "barrelRot", "driver_camera"), bones("animation.cannon.fire"))
        assertNull(clips.getValue("animation.cannon.fire").jsonObject["sound_effects"])
        for (other in clips.keys - "animation.cannon.fire") {
            assertFalse("barrel_action" in bones(other), "$other also moves the recoil bone")
        }
    }

    private fun assertRotation(expected: Quaternionf, actual: Quaternionf) {
        assertTrue(abs(expected.dot(actual)) > 1.0f - 1.0e-6f, "expected $expected, was $actual")
    }
}
