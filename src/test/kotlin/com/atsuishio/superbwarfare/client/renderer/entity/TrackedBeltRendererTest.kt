package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.physics.tracked.TrackedBeltRenderSegment
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedWheelRenderPose
import com.atsuishio.superbwarfare.physics.tracked.TrackedNativeMechanismTest
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.systems.RenderSystem
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import net.minecraftforge.fml.ModList
import cn.solarmoon.spark_core.physics.NativePhysicsLoader
import io.netty.buffer.Unpooled
import net.minecraft.network.FriendlyByteBuf

class TrackedBeltRendererTest {
    private fun model(): BakedBedrockModel {
        val pojo = GsonUtil.CLIENT_GSON.fromJson(File(
            "src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(), BedrockModelPOJO::class.java)
        return BakedBedrockModel.bake(pojo, BakerOptions.defaults()
            .withPreservedBoneRegexes(VehicleModelReloadListener.PATTERNS))
    }

    @Test fun actualBakedModelRetainsBothIndependentShoeTemplates() {
        val model = model()
        for (name in listOf("trackRotL0", "trackRotR0")) {
            val index = model.getIndex(name)
            assertTrue(index >= 0, name)
            val chunk = model.chunks().single { it.attachBoneIndex() == index }
            assertTrue(chunk.hasQuads(), "$name must retain actual shoe geometry")
            assertEquals(6, chunk.quadCount())
        }
    }

    private fun prepareRenderThread() {
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread()
        // The plain JVM has no Forge launch. Supply its empty mod registry so
        // SBM selects its real vanilla VertexConsumer path (no rendering mocks).
        if (ModList.get() == null) {
            val constructor = ModList::class.java.getDeclaredConstructor(List::class.java, List::class.java)
            constructor.isAccessible = true
            val mods = constructor.newInstance(emptyList<Any>(), emptyList<Any>())
            ModList::class.java.getDeclaredField("indexedMods").apply { isAccessible = true }
                .set(mods, emptyMap<String, Any>())
            ModList::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, mods)
        }
    }

    @Test fun hiddenAuthoredTracksStillEmitBothPhysicalBelts() {
        prepareRenderThread()
        val instance = VehicleModelInstance(model())
        fun side(left: Boolean) = TrackedSideRenderState(
            visibleCount = 80, restPitch = .2, templateBone = if (left) "trackRotL0" else "trackRotR0",
            wheels = listOf(TrackedWheelRenderPose(index = 0), TrackedWheelRenderPose(index = 1)),
            segments = listOf(TrackedBeltRenderSegment("span_0", x = if (left) 1.8 else -1.8, length = 4.0)),
        )
        val tracked = TrackedRenderState(left = side(true), right = side(false))
        TrackedBeltRenderer.prepare(instance, tracked)
        for (belt in listOf(tracked.left, tracked.right)) {
            val vertices = Vertices()
            TrackedBeltRenderer.drawSide(instance, PoseStack(), vertices, 0xf000f0, tracked, belt)
            println("belt_render template=${belt.templateBone} vertices=${vertices.points.size} points=${vertices.points.take(4)}")
            assertTrue(vertices.points.size >= belt.visibleCount * 4, "each physical shoe must emit visible geometry")
            assertTrue(vertices.points.all { it.isFinite })
            assertFalse(instance.getBone(belt.templateBone)!!.visible, "template must stay hidden in the base model")
        }
    }

    @Test fun solvedZeroHalvesSurviveTransportAndRenderInTheVehicleFrame() {
        prepareRenderThread()
        NativePhysicsLoader.load()
        TrackedNativeMechanismTest.Rig(height = 20f).use { rig ->
            val turn = com.jme3.math.Quaternion().fromAngleNormalAxis(.73f, com.jme3.math.Vector3f.UNIT_Y)
            val translation = com.jme3.math.Vector3f(123.125f, 64f, -243.375f)
            for (body in rig.bodies) {
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null), com.jme3.math.Vector3f()).addLocal(translation))
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null), com.jme3.math.Quaternion()))
            }
            rig.step()
            fun side(side: TrackedSide): TrackedSideRenderState {
                val template = rig.spec.renders.getValue(side)
                val compiled = rig.spec.side(side)
                val inverse = rig.hull.getPhysicsRotation(null).inverse().toRotationMatrix()
                return TrackedSideRenderState(
                    templateBone = template.linkTemplateBone, visibleCount = template.visibleCount,
                    restPitch = template.restPitchM, thickness = template.thicknessM,
                    seatAlong = template.seatAlongM, seatNormal = template.seatNormalM, seatAngle = template.seatAngleRad,
                    wheels = compiled.wheels.mapIndexed { index, wheel ->
                        val point = inverse.mult(rig.wheels.getValue(side)[index].getPhysicsLocation(null)
                            .subtract(rig.hull.getPhysicsLocation(null)), com.jme3.math.Vector3f())
                        TrackedWheelRenderPose(index = wheel.index, bone = wheel.bone,
                            x = point.x.toDouble(), y = point.y.toDouble(), z = point.z.toDouble(), radius = wheel.radius,
                            suspended = wheel.isSuspended)
                    }, segments = rig.views.getValue(side).renderSegments(rig.hull),
                )
            }
            val state = TrackedRenderState(originX = rig.spec.chassisOriginX, originY = rig.spec.chassisOriginY,
                originZ = rig.spec.chassisOriginZ, renderScale = rig.spec.renderScale,
                left = side(TrackedSide.LEFT), right = side(TrackedSide.RIGHT))
            val buffer = FriendlyByteBuf(Unpooled.buffer())
            val decoded = try {
                ByteBufEncoder(buffer).encodeSerializableValue(TrackedRenderState.serializer(), state)
                ByteBufDecoder(buffer).decodeSerializableValue(TrackedRenderState.serializer())
            } finally { buffer.release() }
            assertEquals(state, decoded)
            assertTrue(decoded.finite())
            val instance = VehicleModelInstance(model())
            TrackedBeltRenderer.prepare(instance, decoded)
            for (belt in listOf(decoded.left, decoded.right)) {
                assertEquals(5, belt.segments.count { it.length == 0.0 }, "each flat wheel interval retains one zero half")
                for (phase in listOf(0.0, .37, 9.8)) {
                    val vertices = Vertices()
                    TrackedBeltRenderer.drawSide(instance, PoseStack(), vertices, 0xf000f0, decoded, belt.copy(phase = phase))
                    assertTrue(vertices.points.size >= belt.visibleCount * 4)
                    assertTrue(vertices.points.all { it.isFinite && kotlin.math.abs(it.x) < 4 && kotlin.math.abs(it.y) < 4 && kotlin.math.abs(it.z) < 7 },
                        "shoes must remain at the vehicle, not its far-away world origin")
                    assertTrue(vertices.points.maxOf { it.z } - vertices.points.minOf { it.z } > 6, "complete belt must cover the vehicle length")
                    println("solved_belt_render template=${belt.templateBone} count=${belt.visibleCount} phase=$phase vertices=${vertices.points.size}")
                }
            }
        }
    }

    @Test
    fun articulatedSpansRenderACompleteLoopWithTheActualShoeTemplate() {
        prepareRenderThread()
        var draws = 0
        val instance = object : VehicleModelInstance(model()) {
            override fun renderSingleBonePass(
                poseStack: PoseStack,
                boneIndex: Int,
                buffer: VertexConsumer,
                packedLight: Int,
                packedOverlay: Int,
                red: Float,
                green: Float,
                blue: Float,
                alpha: Float,
                quadsPass: Boolean,
                skipNormalVisibilityCull: Boolean,
            ) {
                draws++
                super.renderSingleBonePass(poseStack, boneIndex, buffer, packedLight, packedOverlay,
                    red, green, blue, alpha, quadsPass, skipNormalVisibilityCull)
            }
        }
        val sides = listOf(
            1.8 to "trackRotL0",
            -1.8 to "trackRotR0",
        ).map { (x, template) ->
            val radius = 0.5
            val thickness = 0.1
            val lowerY = -(radius + thickness / 2)
            TrackedSideRenderState(
                visibleCount = 60,
                restPitch = .26,
                planeX = x,
                thickness = thickness,
                templateBone = template,
                wheels = listOf(
                    TrackedWheelRenderPose(x = x, z = 3.0, radius = radius),
                    TrackedWheelRenderPose(x = x, z = -3.0, radius = radius),
                ),
                segments = listOf(
                    TrackedBeltRenderSegment("material_front_incline", x, lowerY, 1.5, qx = 1.0, qw = 0.0, length = 3.0),
                    TrackedBeltRenderSegment("material_rear_incline", x, lowerY, -1.5, qx = 1.0, qw = 0.0, length = 3.0),
                ),
            )
        }
        val tracked = TrackedRenderState(left = sides[0], right = sides[1])
        TrackedBeltRenderer.prepare(instance, tracked)
        for (side in sides) {
            draws = 0
            val vertices = Vertices()
            TrackedBeltRenderer.drawSide(instance, PoseStack(), vertices, 0xf000f0, tracked, side)
            // The model library culls faces by viewing direction, so count
            // submitted shoes separately from the visible vertices.
            assertEquals(side.visibleCount, draws, side.templateBone)
            assertTrue(vertices.points.size >= side.visibleCount * 4, side.templateBone)
            assertTrue(vertices.points.all { it.isFinite })
            assertTrue(vertices.points.maxOf { it.y } - vertices.points.minOf { it.y } > 1.0,
                "The top and bottom runs must both emit geometry")
        }
    }

    private class Vertices : VertexConsumer {
        val points = arrayListOf<Vector3d>()
        override fun vertex(x: Double, y: Double, z: Double): VertexConsumer = apply { points += Vector3d(x, y, z) }
        override fun color(r: Int, g: Int, b: Int, a: Int): VertexConsumer = this
        override fun uv(u: Float, v: Float): VertexConsumer = this
        override fun overlayCoords(u: Int, v: Int): VertexConsumer = this
        override fun uv2(u: Int, v: Int): VertexConsumer = this
        override fun normal(x: Float, y: Float, z: Float): VertexConsumer = this
        override fun endVertex() {}
        override fun defaultColor(r: Int, g: Int, b: Int, a: Int) {}
        override fun unsetDefaultColor() {}
    }
}
