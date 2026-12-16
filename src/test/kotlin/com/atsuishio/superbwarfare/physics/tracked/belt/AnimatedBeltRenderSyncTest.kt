package com.atsuishio.superbwarfare.physics.tracked.belt

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.entity.TrackedBeltRenderer
import com.atsuishio.superbwarfare.physics.tracked.AnimatedBeltRenderData
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.atsuishio.superbwarfare.physics.tracked.TrackedWheelRenderPose
import com.atsuishio.superbwarfare.physics.tracked.TrackWrap
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.serialization.ByteBufDecoder
import com.atsuishio.superbwarfare.serialization.ByteBufEncoder
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import io.netty.buffer.Unpooled
import kotlinx.serialization.json.Json
import net.minecraft.network.FriendlyByteBuf
import net.minecraftforge.fml.ModList
import org.joml.Quaterniond
import org.joml.Vector3d
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs

/**
 * N4 verification: shipped 99A AnimatedBelt compilation, ByteBuf network
 * round-trip, 20 Hz -> 60 Hz interpolation, and full 79-shoe rendering on the
 * actual baked `ztz_99a.geo.json` model (including terrain crest lifting).
 */
class AnimatedBeltRenderSyncTest {
    private val resources = File("src/main/resources")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun compile99A(): TrackedVehicleSpec {
        val definition = json.decodeFromString(
            TrackedVehicleDefinition.serializer(),
            File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText(),
        )
        val model = File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()
        return TrackedVehicleCompiler.compile("superbwarfare:ztz_99a", definition, model).requireSpec()
    }

    private fun bakedModel(): BakedBedrockModel {
        val pojo = GsonUtil.CLIENT_GSON.fromJson(
            File(resources, "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText(),
            BedrockModelPOJO::class.java,
        )
        return BakedBedrockModel.bake(
            pojo,
            BakerOptions.defaults().withPreservedBoneRegexes(VehicleModelReloadListener.PATTERNS),
        )
    }

    private fun prepareRenderThread() {
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread()
        if (ModList.get() == null) {
            val constructor = ModList::class.java.getDeclaredConstructor(List::class.java, List::class.java)
            constructor.isAccessible = true
            val mods = constructor.newInstance(emptyList<Any>(), emptyList<Any>())
            ModList::class.java.getDeclaredField("indexedMods").apply { isAccessible = true }
                .set(mods, emptyMap<String, Any>())
            ModList::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }.set(null, mods)
        }
    }

    private fun buildRenderState(
        spec: TrackedVehicleSpec,
        travelM: Double = 0.0,
        chassisWorld: Vector3d = Vector3d(10.0, 65.0, -20.0),
        chassisYawRad: Double = 0.4,
        worldCrestsBySide: Map<TrackedSide, List<Double>> = emptyMap(),
    ): TrackedRenderState {
        val config = checkNotNull(spec.animatedBelt)
        val rot = Quaterniond().rotationY(chassisYawRad)
        fun sideState(side: TrackedSide): TrackedSideRenderState {
            val compiled = spec.side(side)
            val template = checkNotNull(spec.renders[side])
            val centers = checkNotNull(compiled.envelope).wheelCenters
            val loopSpec = checkNotNull(
                BeltLoopSpecs.of(compiled, template.visibleCount, config.restSagM, config.maxSagM, centers),
            )
            val refs = compiled.wheelReferences.associateBy { it.bone }
            val roads = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
            val offsetY = roads.map { refs.getValue(it.bone).let { r -> r.center.y - r.wheelPivot.y } }
            val offsetZ = roads.map { refs.getValue(it.bone).let { r -> r.center.z - r.wheelPivot.z } }
            val supportYZ = loopSpec.supports.flatMap { listOf(it.y, it.z) }
            val wheels = compiled.wheels.map { w ->
                val c = centers.getValue(w.index)
                TrackedWheelRenderPose(
                    index = w.index,
                    bone = w.bone,
                    x = c.x,
                    y = c.y,
                    z = c.z,
                    radius = w.radius,
                    outside = compiled.members.first { it.wheelIndex == w.index }.wrap == TrackWrap.OUTSIDE,
                    suspended = w.isSuspended,
                    suspension = c.subtract(w.bindCenter).dot(compiled.mount(w.index).axis),
                    spin = (-travelM / w.radius) % (2.0 * PI),
                    boneOffsetX = w.renderOffset.x,
                    boneOffsetY = w.renderOffset.y,
                    boneOffsetZ = w.renderOffset.z,
                    halfWidth = config.contactHalfWidthM,
                )
            }
            val count = template.visibleCount
            val pitch = loopSpec.pitch
            val phase = (((template.initialPhase + travelM / pitch) % count) + count) % count
            return TrackedSideRenderState(
                phase = phase,
                beltSpeed = 5.0,
                planeX = compiled.belt.centerPlaneX,
                visibleCount = count,
                restPitch = pitch,
                templateBone = template.linkTemplateBone,
                thickness = compiled.belt.thicknessM,
                seatAlong = template.seatAlongM,
                seatNormal = template.seatNormalM,
                seatAngle = template.seatAngleRad,
                wheels = wheels,
                hiddenBones = template.hiddenBones,
                travelM = travelM,
                widthM = compiled.belt.widthM,
                animated = AnimatedBeltRenderData(
                    beltLengthM = loopSpec.beltLength,
                    restSagM = config.restSagM,
                    maxSagM = config.maxSagM,
                    crestContactMarginM = config.crestContactMarginM,
                    anchorOffsetY = offsetY,
                    anchorOffsetZ = offsetZ,
                    supportYZ = supportYZ,
                    chassisWorldX = chassisWorld.x,
                    chassisWorldY = chassisWorld.y,
                    chassisWorldZ = chassisWorld.z,
                    chassisQx = rot.x,
                    chassisQy = rot.y,
                    chassisQz = rot.z,
                    chassisQw = rot.w,
                    worldCrestXYZ = worldCrestsBySide[side].orEmpty(),
                ),
            )
        }
        return TrackedRenderState(
            frame = 100L,
            originX = spec.chassisOriginX,
            originY = spec.chassisOriginY,
            originZ = spec.chassisOriginZ,
            renderScale = spec.renderScale,
            left = sideState(TrackedSide.LEFT),
            right = sideState(TrackedSide.RIGHT),
            update = 100L,
            simulationSeconds = 1.666,
            revision = 1L,
        )
    }

    @Test
    fun shipped99ACompilesWithAnimatedBeltAndRoundTripsThroughByteBuf() {
        val spec = compile99A()
        val animated = spec.animatedBelt
        assertNotNull(animated, "ztz_99a.json must compile with Track.AnimatedBelt enabled")
        assertEquals(0.03, animated!!.restSagM, 1.0e-9)
        assertEquals(0.39, animated.contactHalfWidthM, 1.0e-9)

        val state = buildRenderState(spec, travelM = 3.25)
        assertTrue(state.finite())

        val buf = FriendlyByteBuf(Unpooled.buffer())
        val decoded = try {
            ByteBufEncoder(buf).encodeSerializableValue(TrackedRenderState.serializer(), state)
            ByteBufDecoder(buf).decodeSerializableValue(TrackedRenderState.serializer())
        } finally {
            buf.release()
        }
        assertEquals(state, decoded)
        assertTrue(decoded.finite())
    }

    @Test
    fun interpolationUnwrapsTravelAndDeduplicatesWorldCrests() {
        val spec = compile99A()
        val a = buildRenderState(
            spec,
            travelM = 1.0,
            chassisWorld = Vector3d(0.0, 64.0, 0.0),
            chassisYawRad = 0.0,
            worldCrestsBySide = mapOf(TrackedSide.LEFT to listOf(1.8, 63.5, 0.2)),
        )
        val b = buildRenderState(
            spec,
            travelM = 3.0, // > 8 shoes of travel between snapshots
            chassisWorld = Vector3d(0.0, 64.0, 2.0),
            chassisYawRad = 0.2,
            worldCrestsBySide = mapOf(
                TrackedSide.LEFT to listOf(1.8, 63.5, 0.2, 1.8, 63.6, -1.0),
            ),
        )
        val mid = a.interpolate(b, 0.5f)
        assertTrue(mid.finite())
        assertEquals(2.0, mid.left.travelM, 1.0e-9)
        val expectedPhase = (((a.left.phase + 1.0 / a.left.restPitch) % a.left.visibleCount) + a.left.visibleCount) % a.left.visibleCount
        assertEquals(expectedPhase, mid.left.phase, 1.0e-6)
        assertEquals(1.0, mid.left.animated!!.chassisWorldZ, 1.0e-9)
        // Duplicate crest (1.8, 63.5, 0.2) must not be doubled; 2 unique crests = 6 scalars.
        assertEquals(6, mid.left.animated!!.worldCrestXYZ.size)
    }

    @Test
    fun animatedBeltRendererDrawsAll79ShoesAndLiftsOverTerrainCrest() {
        prepareRenderThread()
        val spec = compile99A()
        val compiledLeft = spec.side(TrackedSide.LEFT)
        val centers = checkNotNull(compiledLeft.envelope).wheelCenters
        val roads = compiledLeft.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }
        // Place a terrain crest 0.14 m above the flat belt outer bottom midway between wheels 3 and 4.
        val w3 = centers.getValue(roads[2].index)
        val w4 = centers.getValue(roads[3].index)
        val ref = compiledLeft.wheelReferences.first { it.bone == roads[2].bone }
        val anchorY = w3.y + (ref.center.y - ref.wheelPivot.y)
        val ridgeLocalY = anchorY - compiledLeft.belt.halfThicknessM + 0.14
        val ridgeLocalZ = 0.5 * (w3.z + w4.z)

        val yaw = 0.35
        val rot = Quaterniond().rotationY(yaw)
        val chassisWorld = Vector3d(25.0, 70.0, -15.0)
        val ridgeWorld = rot.transform(Vector3d(compiledLeft.belt.centerPlaneX, ridgeLocalY, ridgeLocalZ)).add(chassisWorld)

        val flatState = buildRenderState(spec, travelM = 0.0, chassisWorld = chassisWorld, chassisYawRad = yaw)
        val ridgeState = buildRenderState(
            spec,
            travelM = 0.0,
            chassisWorld = chassisWorld,
            chassisYawRad = yaw,
            worldCrestsBySide = mapOf(TrackedSide.LEFT to listOf(ridgeWorld.x, ridgeWorld.y, ridgeWorld.z)),
        )

        val flatSolved = checkNotNull(TrackedBeltRenderer.solveAnimatedLoop(flatState.left))
        val ridgeSolved = checkNotNull(TrackedBeltRenderer.solveAnimatedLoop(ridgeState.left))
        assertEquals(0, flatSolved.first.crests.size)
        assertEquals(1, ridgeSolved.first.crests.size, "Client must reconstruct the terrain crest from worldCrestXYZ")
        val crest = ridgeSolved.first.crests.single()
        assertEquals(ridgeLocalY + compiledLeft.belt.halfThicknessM + spec.animatedBelt!!.crestContactMarginM, crest.point.y, 1.0e-6, "Crest centre-line height must match the 0.14 m ridge")
        assertTrue(crest.depth > 0.11, "Crest depth above wrapped wheel tangent chord must exceed 0.11 m, was ${crest.depth}")
        // Verify constant shoe pitch when belt length fits within sag capacity.
        assertEquals(flatState.left.animated!!.beltLengthM, flatSolved.second.path.length, 1.0e-9)

        // Verify zero belt clipping at the exact ridge Z coordinate on the drawn path.
        val ridgeCenterLineY = ridgeLocalY + compiledLeft.belt.halfThicknessM + spec.animatedBelt!!.crestContactMarginM
        val path = ridgeSolved.second.path
        var bestS = 0.0
        var bestDz = Double.POSITIVE_INFINITY
        for (i in 0 until 2000) {
            val s = path.length * i / 2000.0
            val p = path.at(s)
            if (p.y < w3.y) {
                val dz = abs(p.z - ridgeLocalZ)
                if (dz < bestDz) {
                    bestDz = dz
                    bestS = s
                }
            }
        }
        var lo = bestS - path.length / 1000.0
        var hi = bestS + path.length / 1000.0
        repeat(40) {
            val mid = 0.5 * (lo + hi)
            if (path.at(mid).z > ridgeLocalZ) lo = mid else hi = mid
        }
        val yAtRidge = path.at(0.5 * (lo + hi)).y
        assertTrue(yAtRidge >= ridgeCenterLineY - 1.0e-4, "Rendered belt must not clip ridge: y=$yAtRidge vs $ridgeCenterLineY")

        // Render both sides on the actual baked 99A model and count draw calls.
        var draws = 0
        val instance = object : VehicleModelInstance(bakedModel()) {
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
                super.renderSingleBonePass(
                    poseStack, boneIndex, buffer, packedLight, packedOverlay,
                    red, green, blue, alpha, quadsPass, skipNormalVisibilityCull,
                )
            }
        }
        TrackedBeltRenderer.prepare(instance, ridgeState)
        for (side in listOf(ridgeState.left, ridgeState.right)) {
            draws = 0
            val consumer = Vertices()
            TrackedBeltRenderer.drawSide(instance, PoseStack(), consumer, 0xf000f0, ridgeState, side)
            assertEquals(79, draws, "Each side must draw all 79 visible shoes")
            assertTrue(consumer.points.size >= 79 * 4)
            assertTrue(consumer.points.all { it.isFinite })
            assertFalse(instance.getBone(side.templateBone)!!.visible)
        }
    }

    @Test
    fun everyTrackedVehicleStripsLegacyStaticTrackBandAndSeatsRenderedPlatesFlushOnWheels() {
        prepareRenderThread()
        val trackedIds = listOf(
            "superbwarfare:ztz_99a",
            "superbwarfare:bmp_2",
            "superbwarfare:bradley",
            "superbwarfare:m_1a_2",
            "superbwarfare:plz_05",
            "superbwarfare:prism_tank",
            "superbwarfare:t_90a",
            "superbwarfare:yx_100",
        )
        for (id in trackedIds) {
            val shortId = id.substringAfter(':')
            val defText = File(resources, "data/superbwarfare/sbw/tracked/$shortId.json").readText()
            val modelText = File(resources, "assets/superbwarfare/models/bedrock/vehicle/$shortId.geo.json").readText()
            val definition = json.decodeFromString(TrackedVehicleDefinition.serializer(), defText)
            val spec = TrackedVehicleCompiler.compile(id, definition, modelText).requireSpec()

            // 1. Verify prepareRenderModel removes every legacy static track-band cube baked into TrackL/TrackR.
            val rawJson = com.google.gson.JsonParser.parseString(modelText).asJsonObject
            val prepared = com.atsuishio.superbwarfare.physics.tracked.TrackedModelMarkers.prepareRenderModel(rawJson, definition)
            val baked = BakedBedrockModel.bake(
                GsonUtil.CLIENT_GSON.fromJson(prepared, BedrockModelPOJO::class.java),
                BakerOptions.defaults().withPreservedBoneRegexes(VehicleModelReloadListener.preservedBones(definition)),
            )
            for (container in listOf("TrackL", "TrackR")) {
                val idx = baked.getIndex(container)
                if (idx >= 0) {
                    val containerQuads = baked.chunks().filter { it.attachBoneIndex() == idx }.sumOf { it.quadCount() }
                    assertEquals(0, containerQuads, "$id $container must contain 0 static black track-band quads after prepareRenderModel")
                }
            }
            for (side in TrackedSide.entries) {
                val tmpl = checkNotNull(spec.renders[side])
                val tmplIdx = baked.getIndex(tmpl.linkTemplateBone)
                assertTrue(tmplIdx >= 0, "$id missing baked template bone ${tmpl.linkTemplateBone}")
                val tmplQuads = baked.chunks().filter { it.attachBoneIndex() == tmplIdx }.sumOf { it.quadCount() }
                assertTrue(tmplQuads > 0, "$id template bone ${tmpl.linkTemplateBone} must retain its visible shoe quads")
            }

            // 2. Verify seated plate cube centre coincides with the belt centre line (no wheel clipping on BMP-2 etc.).
            val geo = com.atsuishio.superbwarfare.physics.tracked.BedrockModelGeometry.parse(modelText)
            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                val tmpl = checkNotNull(spec.renders[side])
                val loopSpec = checkNotNull(BeltLoopSpecs.of(compiled, tmpl.visibleCount, spec.animatedBelt!!.restSagM, spec.animatedBelt!!.maxSagM))
                val visual = checkNotNull(BeltVisualBuilder.build(BeltLoopSolver.taut(loopSpec, DoubleArray(loopSpec.anchors.size), BeltObstacles.NONE)))
                val bone = checkNotNull(geo.bones[tmpl.linkTemplateBone])
                val xf = geo.localTransform(tmpl.linkTemplateBone)
                val cubeCornerLists = bone.cubes.map { c -> geo.localCubeCorners(c).map { xf.transformPosition(it, org.joml.Vector3d()) } }
                val rawWidth = cubeCornerLists.maxOf { c -> c.maxOf { it.x } } - cubeCornerLists.minOf { c -> c.minOf { it.x } }
                val plateCorners = if (cubeCornerLists.size > 1) {
                    cubeCornerLists.filter { c -> (c.maxOf { it.x } - c.minOf { it.x }) >= rawWidth * 0.5 }.flatten()
                } else cubeCornerLists.flatten()
                val pivot = geo.toPhysicsLocal(geo.worldPivot(tmpl.linkTemplateBone), definition.renderScale)
                val cubeCenterY = (plateCorners.minOf { it.y } + plateCorners.maxOf { it.y }) * 0.5 * definition.renderScale / 16.0
                val localOffsetY = cubeCenterY - pivot.y

                // Sample a flat lower-run plate directly under a middle road wheel at its settled rest centre
                // (rotationX = PI flips localOffsetY).
                val restCenters = compiled.envelope?.wheelCenters ?: compiled.wheels.associate { it.index to it.bindCenter }
                val midRoad = compiled.wheels.filter { it.isSuspended }.sortedByDescending { it.bindCenter.z }.let { it[it.size / 2] }
                val midRest = restCenters.getValue(midRoad.index)
                val expectedCenterLineY = midRest.y - (midRoad.radius + compiled.belt.halfThicknessM)
                val lowerSample = (0 until 500).map { visual.path.at(visual.path.length * it / 500.0) }
                    .filter { it.tangentZ < -0.9 }
                    .minBy { abs(it.z - midRest.z) }
                val pose = com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath.linkPose(
                    lowerSample, tmpl.seatAlongM, tmpl.seatNormalM, tmpl.seatAngleRad,
                )
                val drawnCubeCenterY = pose.y + localOffsetY * kotlin.math.cos(pose.rotationX.toDouble())
                val errorMm = abs(drawnCubeCenterY - expectedCenterLineY) * 1000.0
                println(
                    "[all-tracked-render] $id $side seatNormal=${"%.4f".format(tmpl.seatNormalM)}m " +
                        "drawnY=${"%.4f".format(drawnCubeCenterY)} expectedY=${"%.4f".format(expectedCenterLineY)} " +
                        "err=${"%.3f".format(errorMm)}mm",
                )
                assertTrue(
                    errorMm < 2.0,
                    "$id $side lower shoe centre must lie flush on R+t/2 without clipping road wheel: " +
                        "drawnY=$drawnCubeCenterY expectedY=$expectedCenterLineY err=${"%.2f".format(errorMm)}mm seatNormal=${tmpl.seatNormalM}",
                )
            }
        }
    }

    private class Vertices : VertexConsumer {
        val points = ArrayList<Vector3d>()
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
