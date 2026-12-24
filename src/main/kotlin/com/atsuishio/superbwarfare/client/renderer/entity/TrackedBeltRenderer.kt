package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.debug.VehicleRenderTransform
import com.atsuishio.superbwarfare.physics.tracked.TrackedRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide
import com.atsuishio.superbwarfare.physics.tracked.render.BeltShape
import com.atsuishio.superbwarfare.physics.tracked.render.ClientBeltTrack
import com.atsuishio.superbwarfare.physics.tracked.TrackedSideRenderState
import com.atsuishio.superbwarfare.physics.tracked.TrackedWheelRenderPose
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltCircle
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSolver
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltLoopSpec
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltObstacles
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltPoint
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltTautLoop
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltTerrainProbe
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltVisualBuilder
import com.atsuishio.superbwarfare.physics.tracked.belt.BeltVisualLoop
import com.atsuishio.superbwarfare.physics.tracked.render.BeltContactBaseline
import com.atsuishio.superbwarfare.physics.tracked.render.TrackedBeltPath
import com.atsuishio.superbwarfare.physics.tracked.render.RigidBeltPath
import com.atsuishio.superbwarfare.tools.mc
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BoneState
import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import net.minecraftforge.api.distmarker.Dist
import net.minecraftforge.api.distmarker.OnlyIn
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Inserts visible track plates on the shared wheel envelope.
 *
 * The plates are not Bullet bodies. The old continuous ring geometry is hidden
 * rather than used as the belt.
 */
@OnlyIn(Dist.CLIENT)
internal object TrackedBeltRenderer {
    private val legacyRings = arrayOf("ring_l", "ring_l2", "ring_r", "ring_r2")

    fun prepare(instance: VehicleModelInstance, tracked: TrackedRenderState) {
        hideLegacy(instance, tracked)
        placeWheels(instance, tracked)
    }

    fun draw(
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        texture: ResourceLocation,
        packedLight: Int,
        tracked: TrackedRenderState,
        history: ClientBeltTrack?,
        partialTick: Float,
    ) {
        val left = history?.shape(TrackedSide.LEFT, partialTick) { solveAnimatedLoop(it)?.second?.path }
        val right = history?.shape(TrackedSide.RIGHT, partialTick) { solveAnimatedLoop(it)?.second?.path }
        val consumer = buffer.getBuffer(RenderType.entityTranslucent(texture))
        drawSide(instance, poseStack, consumer, packedLight, tracked, tracked.left, left)
        drawSide(instance, poseStack, consumer, packedLight, tracked, tracked.right, right)
        if (mc.entityRenderDispatcher.shouldRenderHitBoxes()) {
            val lines = buffer.getBuffer(RenderType.lines())
            drawPhysicsOverlay(poseStack, lines, tracked, tracked.left, left)
            drawPhysicsOverlay(poseStack, lines, tracked, tracked.right, right)
        }
    }

    /** Hide compile-only marker bones, such as belt envelope anchors. */
    fun hideMarkers(instance: VehicleModelInstance, names: Iterable<String>) {
        for (name in names) instance.getBone(name)?.visible = false
    }

    private fun hideLegacy(instance: VehicleModelInstance, tracked: TrackedRenderState) {
        hideMarkers(instance, tracked.left.hiddenBones)
        hideMarkers(instance, tracked.right.hiddenBones)
        for (name in legacyRings) instance.getBone(name)?.visible = false
        instance.boneGroups.legacyTrackBones.forEach { it.visible = false }
    }

    private fun placeWheels(instance: VehicleModelInstance, tracked: TrackedRenderState) {
        placeSideWheels(instance, tracked, tracked.left)
        placeSideWheels(instance, tracked, tracked.right)
    }

    internal fun wheelBoneSpin(side: TrackedSideRenderState, wheel: TrackedWheelRenderPose): Float {
        // AnimatedBeltRuntime 与固定包络路径均已按模型坐标系的 rotationX 约定输出负前向滚转角
        //（-travel / radius）；仅历史 material_ 链条保留物理正向角，需要经 Ry(pi) 共轭取反。
        val invertPhysicalSpin = side.animated == null &&
            side.segments.firstOrNull()?.id?.startsWith("material_") == true
        return (if (invertPhysicalSpin) -wheel.spin else wheel.spin).toFloat()
    }

    private fun placeSideWheels(
        instance: VehicleModelInstance,
        tracked: TrackedRenderState,
        side: TrackedSideRenderState,
    ) {
        for (wheel in side.wheels) {
            val bone = instance.getBone(wheel.bone) ?: continue
            place(
                instance, bone, tracked,
                wheel.x + wheel.boneOffsetX, wheel.y + wheel.boneOffsetY, wheel.z + wheel.boneOffsetZ,
            )
            bone.rotation.rotationX(wheelBoneSpin(side, wheel))
        }
    }

    internal fun drawSide(
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        consumer: com.mojang.blaze3d.vertex.VertexConsumer,
        packedLight: Int,
        tracked: TrackedRenderState,
        side: TrackedSideRenderState,
        shape: BeltShape? = null,
    ) {
        if (side.visibleCount <= 0 || side.restPitch <= 1.0e-6 || side.templateBone.isBlank() || side.wheels.size < 2) return
        val animatedPath = shape?.current ?: side.animated?.let { solveAnimatedLoop(side)?.second?.path }
        // Articulated material snapshots name both inclines and only publish
        // the open run between the guides. A closed shoe chain uses material_<index>.
        val openMaterialRun = animatedPath == null &&
            side.segments.firstOrNull()?.id == "material_front_incline" &&
            side.segments.last().id == "material_rear_incline"
        if (animatedPath == null && side.segments.isNotEmpty() && !openMaterialRun) {
            drawRigidSide(instance, poseStack, consumer, packedLight, tracked, side)
            return
        }
        val wheels = if (animatedPath != null) emptyList() else side.wheels.map {
            TrackedBeltPath.Wheel(it.y, it.z, it.radius, it.outside)
        }
        val envelope = if (animatedPath != null || openMaterialRun) null else TrackedBeltPath.solve(wheels, side.thickness)
        val physical = when {
            animatedPath != null -> animatedPath
            openMaterialRun -> TrackedBeltPath.closeLowerRun(side.segments, wheels.first(), wheels.last(), side.thickness)
            else -> TrackedBeltPath.polyline(side.beltY, side.beltZ, envelope)
        }
        val path = physical ?: envelope ?: return
        val link = instance.getBone(side.templateBone) ?: return
        val move = instance.getBone(link.parentIndex()) ?: link
        val boneIndex = instance.getIndex(side.templateBone)
        if (boneIndex < 0) return
        link.visible = true
        val definition = link.definition()
        // Samples `(phase + index) * currentLength / count`. Phase itself
        // advances by belt speed over the fixed rest pitch. The road-wheel
        // baseline only shifts the plate onto that centre line; it does not
        // move the idler or freeze the scroll.
        val spacing = path.length / side.visibleCount
        val travel = side.phase * spacing
        // Pins are already the belt centre line; only the envelope needs the
        // road-wheel seat correction.
        val seatNormal = if (physical != null) side.seatNormal else seatOnRoadWheels(path, side)
        for (plate in 0 until side.visibleCount) {
            val sample = shape?.sample((side.phase + plate) / side.visibleCount, 1.0 / side.visibleCount)
                ?: path.plateAt(travel + plate * spacing, spacing)
            val pose = TrackedBeltPath.linkPose(sample, side.seatAlong, seatNormal, side.seatAngle)
            place(instance, move, tracked, side.planeX, pose.y, pose.z)
            link.x = definition.bindX()
            link.y = definition.bindY()
            link.z = definition.bindZ()
            link.rotation.rotationX(pose.rotationX)
            instance.renderSingleBonePass(
                poseStack,
                boneIndex,
                consumer,
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                true,
                false,
            )
        }
        link.visible = false
    }

    private fun drawRigidSide(
        instance: VehicleModelInstance, poseStack: PoseStack,
        consumer: com.mojang.blaze3d.vertex.VertexConsumer, packedLight: Int,
        tracked: TrackedRenderState, side: TrackedSideRenderState,
    ) {
        val path = RigidBeltPath(side.segments, side.wheels, side.thickness)
        val link = instance.getBone(side.templateBone) ?: return
        val move = instance.getBone(link.parentIndex()) ?: link
        val index = instance.getIndex(side.templateBone)
        if (index < 0) return
        val definition = link.definition()
        val spacing = path.length / side.visibleCount
        val material = side.segments.all { it.id.startsWith("material_") }
        link.visible = true
        val samples = if (material) side.segments.map { RigidBeltPath(listOf(it)).at(it.length / 2) }
            else (0 until side.visibleCount).map { path.at(side.phase * spacing + it * spacing) }
        for (sample in samples) {
            val p = sample.position(side.seatAlong, side.seatNormal)
            place(instance, move, tracked, p.x, p.y, p.z)
            link.x = definition.bindX()
            link.y = definition.bindY()
            link.z = definition.bindZ()
            // Chassis -> baker is a half-turn about Y. The loop frame's X/Y
            // point opposite to the template axes; its Z follows belt travel.
            val s = sample.segment
            link.rotation.rotationY(Math.PI.toFloat())
                .mul(Quaternionf(s.qx.toFloat(), s.qy.toFloat(), s.qz.toFloat(), s.qw.toFloat()))
                .rotateZ(Math.PI.toFloat()).rotateX(if (material) 0f else side.seatAngle.toFloat())
            instance.renderSingleBonePass(poseStack, index, consumer, packedLight,
                OverlayTexture.NO_OVERLAY, 1f, 1f, 1f, 1f, true, false)
        }
        link.visible = false
    }

    /** F3+B: same interpolated poses as the shoes, with each pin gap drawn in red. */
    private fun drawPhysicsOverlay(
        stack: PoseStack, lines: com.mojang.blaze3d.vertex.VertexConsumer,
        tracked: TrackedRenderState, side: TrackedSideRenderState, shape: BeltShape?,
    ) {
        fun edge(a: org.joml.Vector3d, b: org.joml.Vector3d, red: Float, green: Float, blue: Float) {
            val p = chassisToPixels(tracked, a.x, a.y, a.z).div(16f)
            val q = chassisToPixels(tracked, b.x, b.y, b.z).div(16f)
            val n = Vector3f(q).sub(p)
            if (n.lengthSquared() < 1e-12f) return
            n.normalize()
            for (v in listOf(p, q)) lines.vertex(stack.last().pose(), v.x, v.y, v.z)
                .color(red, green, blue, 1f).normal(stack.last().normal(), n.x, n.y, n.z).endVertex()
        }
        if (side.animated != null) {
            val solved = solveAnimatedLoop(side)
            if (solved != null) {
                val (taut, visual) = solved
                val path = visual.path
                val samples = 96
                var previous = shape?.sample(0.0) ?: path.at(0.0)
                for (i in 1..samples) {
                    val current = shape?.sample(i.toDouble() / samples) ?: path.at(path.length * i / samples)
                    edge(
                        org.joml.Vector3d(side.planeX, previous.y, previous.z),
                        org.joml.Vector3d(side.planeX, current.y, current.z),
                        0.1f, 0.9f, 1f,
                    )
                    previous = current
                }
                for (crest in taut.crests) {
                    val p = crest.point
                    edge(
                        org.joml.Vector3d(side.planeX - side.widthM * 0.5, p.y, p.z),
                        org.joml.Vector3d(side.planeX + side.widthM * 0.5, p.y, p.z),
                        1f, 0.9f, 0.1f,
                    )
                }
                for (wheel in side.wheels) {
                    val radius = wheel.radius + side.thickness
                    val hw = if (wheel.halfWidth > 0.0) wheel.halfWidth else side.widthM * 0.5
                    val xLeft = side.planeX - hw
                    val xRight = side.planeX + hw
                    val ring = 12
                    for (k in 0 until ring) {
                        val a0 = 2.0 * PI * k / ring
                        val a1 = 2.0 * PI * (k + 1) / ring
                        val y0 = wheel.y + sin(a0) * radius
                        val z0 = wheel.z + cos(a0) * radius
                        val y1 = wheel.y + sin(a1) * radius
                        val z1 = wheel.z + cos(a1) * radius
                        edge(org.joml.Vector3d(xLeft, y0, z0), org.joml.Vector3d(xLeft, y1, z1), 0.2f, 1f, 0.3f)
                        edge(org.joml.Vector3d(xRight, y0, z0), org.joml.Vector3d(xRight, y1, z1), 0.2f, 1f, 0.3f)
                        if (k % 3 == 0) {
                            edge(org.joml.Vector3d(xLeft, y0, z0), org.joml.Vector3d(xRight, y0, z0), 0.2f, 1f, 0.3f)
                        }
                    }
                }
            }
            return
        }
        val segments = side.segments
        for ((index, segment) in segments.withIndex()) {
            val a = segment.point(-segment.length / 2)
            val b = segment.point(segment.length / 2)
            edge(a, b, 0.1f, 0.9f, 1f)
            val next = segments[(index + 1) % segments.size].point(-segments[(index + 1) % segments.size].length / 2)
            edge(b, next, 1f, 0.1f, 0.1f)
            if (!segment.id.startsWith("bottom_") && !segment.id.startsWith("material_") &&
                !segment.id.startsWith("span_")) continue
            fun point(x: Double, y: Double, z: Double) = segment.rotation()
                .transform(org.joml.Vector3d(x, y, z)).add(segment.x, segment.y, segment.z)
            val corners = Array(8) { i -> point(
                (if (i and 1 == 0) -1 else 1) * side.widthM / 2,
                (if (i and 2 == 0) -1 else 1) * side.thickness / 2,
                (if (i and 4 == 0) -1 else 1) * segment.length / 2 +
                    (if (i and 2 == 0) -1 else 1) * side.thickness / 2 *
                    (if (i and 4 == 0) segment.startShear else segment.endShear)) }
            for (i in 0..7) for (axis in listOf(1, 2, 4)) if (i and axis == 0)
                edge(corners[i], corners[i or axis], 0.2f, 1f, 0.3f)
            for (z in listOf(-segment.length / 2, segment.length / 2))
                edge(point(-side.widthM / 2, 0.0, z), point(side.widthM / 2, 0.0, z), 1f, 0.7f, 0.1f)
        }
    }

    /**
     * Reconstruct the animated belt path on the client using the exact same
     * [BeltLoopSolver] and [BeltVisualBuilder] the server physics uses.
     */
    internal fun solveAnimatedLoop(side: TrackedSideRenderState): Pair<BeltTautLoop, BeltVisualLoop>? {
        val animated = side.animated ?: return null
        if (side.visibleCount <= 0 || animated.beltLengthM <= 0.0) return null
        val guides = side.wheels.filter { !it.suspended }
        if (guides.size < 2) return null
        val front = guides.maxByOrNull { it.z } ?: return null
        val rear = guides.minByOrNull { it.z } ?: return null
        if (front.z <= rear.z) return null
        val roads = side.wheels.filter { it.suspended }.sortedByDescending { it.z }
        if (roads.size < 2 || roads.size != animated.anchorOffsetY.size || roads.size != animated.anchorOffsetZ.size) {
            return null
        }
        val halfThickness = side.thickness * 0.5
        val anchors = ArrayList<BeltPoint>(roads.size)
        for (i in roads.indices) {
            anchors += BeltPoint(roads[i].y + animated.anchorOffsetY[i], roads[i].z + animated.anchorOffsetZ[i])
        }
        if (!anchors.zipWithNext().all { (a, b) -> a.z > b.z }) return null
        val supports = ArrayList<BeltPoint>(animated.supportYZ.size / 2)
        for (i in 0 until animated.supportYZ.size - 1 step 2) {
            supports += BeltPoint(animated.supportYZ[i], animated.supportYZ[i + 1])
        }
        val spec = BeltLoopSpec(
            frontGuide = BeltCircle(BeltPoint(front.y, front.z), front.radius + halfThickness),
            rearGuide = BeltCircle(BeltPoint(rear.y, rear.z), rear.radius + halfThickness),
            anchors = anchors,
            anchorWrapRadius = roads.first().radius + halfThickness,
            supports = supports,
            linkCount = side.visibleCount,
            restSagM = animated.restSagM,
            maxSagM = animated.maxSagM,
            fixedBeltLengthM = animated.beltLengthM,
        )
        val zeros = DoubleArray(anchors.size)
        val obstacles = if (animated.worldCrestXYZ.size >= 3) {
            val worldPoints = ArrayList<Vec3>(animated.worldCrestXYZ.size / 3)
            for (i in 0 until animated.worldCrestXYZ.size - 2 step 3) {
                worldPoints += Vec3(
                    animated.worldCrestXYZ[i],
                    animated.worldCrestXYZ[i + 1],
                    animated.worldCrestXYZ[i + 2],
                )
            }
            val basePos = Vec3(animated.chassisWorldX, animated.chassisWorldY, animated.chassisWorldZ)
            val rot = Quaterniond(animated.chassisQx, animated.chassisQy, animated.chassisQz, animated.chassisQw).normalize()
            BeltTerrainProbe.fromWorldPoints(
                spec, zeros, basePos, rot, halfThickness, animated.crestContactMarginM, worldPoints,
            )
        } else {
            BeltObstacles.NONE
        }
        val taut = BeltLoopSolver.taut(spec, zeros, obstacles)
        val visual = BeltVisualBuilder.build(taut) ?: return null
        return taut to visual
    }

    /**
     * Seat the template so a plate under a road wheel lies on the belt centre line.
     *
     * The idler is not a reference: it is fixed and is not a suspension station.
     * One probe step resolves the sign of the path-frame normal, then the mean
     * radial error of the sprung wheels is applied to every plate.
     */
    private fun seatOnRoadWheels(path: TrackedBeltPath.Path, side: TrackedSideRenderState): Double {
        val roads = side.wheels.filter { it.suspended && it.radius > 0.0 }
        if (roads.isEmpty()) return side.seatNormal
        val probe = roads[roads.size / 2]
        val nearest = BeltContactBaseline.nearest(path, probe.y, probe.z) ?: return side.seatNormal
        val sample = path.at(nearest.distance)
        fun radiusAt(normal: Double): Double? {
            val pose = TrackedBeltPath.linkPose(sample, side.seatAlong, normal, side.seatAngle)
            val gap = kotlin.math.hypot(pose.y - probe.y, pose.z - probe.z)
            return gap.takeIf { it.isFinite() }
        }
        val current = radiusAt(side.seatNormal) ?: return side.seatNormal
        val nudged = radiusAt(side.seatNormal + 0.01) ?: return side.seatNormal
        val sign = if (nudged >= current) 1.0 else -1.0
        var error = 0.0
        var counted = 0
        for (wheel in roads) {
            val point = BeltContactBaseline.nearest(path, wheel.y, wheel.z) ?: continue
            val pose = TrackedBeltPath.linkPose(path.at(point.distance), side.seatAlong, side.seatNormal, side.seatAngle)
            val radial = BeltContactBaseline.radialError(
                wheel.y, wheel.z, wheel.radius, side.thickness, pose.y, pose.z,
            ) ?: continue
            error += radial
            counted++
        }
        if (counted == 0) return side.seatNormal
        return side.seatNormal + sign * (error / counted)
    }

    private fun place(
        instance: VehicleModelInstance,
        bone: BoneState,
        tracked: TrackedRenderState,
        x: Double,
        y: Double,
        z: Double,
    ) {
        val desired = chassisToPixels(tracked, x, y, z)
        val definition = bone.definition()
        val delta = Vector3f(
            desired.x - definition.pivotX() * 16f,
            desired.y - definition.pivotY() * 16f,
            desired.z - definition.pivotZ() * 16f,
        )
        val parent = instance.getBone(bone.parentIndex())
        if (parent != null) {
            val rotation = Quaternionf()
            parent.getGlobalTransform(instance).getNormalizedRotation(rotation)
            if (rotation.lengthSquared() > 1.0e-8f) rotation.normalize().invert().transform(delta)
        }
        bone.x = definition.bindX() + delta.x
        bone.y = definition.bindY() + delta.y
        bone.z = definition.bindZ() + delta.z
    }

    /**
     * Chassis metres to baker pixels.
     *
     * The baker stores `pivotX = -rawX / 16` and `pivotZ = rawZ / 16`. Physics
     * local Z is already `-rawZ / 16`, so only X needs another negation here.
     */
    private fun chassisToPixels(tracked: TrackedRenderState, x: Double, y: Double, z: Double): Vector3f {
        val scale = if (tracked.renderScale == 0.0) 1.0 else tracked.renderScale
        val model = VehicleRenderTransform.toBakedModelPixels(x + tracked.originX, y + tracked.originY, z + tracked.originZ, scale)
        return Vector3f(model.x.toFloat(), model.y.toFloat(), model.z.toFloat())
    }
}
