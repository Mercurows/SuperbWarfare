package com.atsuishio.superbwarfare.client.renderer.special

import com.atsuishio.superbwarfare.client.debug.VehicleRenderTransform
import com.atsuishio.superbwarfare.client.renderer.ModRenderTypes
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.OBB
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Quaterniond
import org.joml.Quaternionf
import org.joml.Vector3d
import org.lwjgl.opengl.GL11

/**
 * Codes based on @AnECanSaiTin's [HitboxAPI](https://github.com/AnECanSaiTin/HitboxAPI)
 */
object OBBRenderer {
    private val markers = MultiBufferSource.immediate(BufferBuilder(4096))
    private val markerProjection = Matrix4f()
    private val markerModelView = Matrix4f()
    private var markersPending = false

    // GameRendererMixin calls this after world compositing, before the hand pass.
    @JvmStatic
    fun drawMassMarkers() {
        if (!markersPending) return
        markersPending = false
        val projection = Matrix4f(RenderSystem.getProjectionMatrix())
        val sorting = RenderSystem.getVertexSorting()
        val shader = RenderSystem.getShader()
        val depthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST)
        val stack = RenderSystem.getModelViewStack()
        stack.pushPose()
        try {
            stack.last().pose().set(markerModelView)
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(markerProjection, sorting)
            RenderSystem.disableDepthTest()
            markers.endBatch(ModRenderTypes.VEHICLE_MASS_MARKERS)
        } finally {
            if (depthEnabled) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
            stack.popPose()
            RenderSystem.applyModelViewMatrix()
            RenderSystem.setProjectionMatrix(projection, sorting)
            RenderSystem.setShader { shader }
        }
    }

    fun render(
        entity: VehicleEntity,
        obbList: MutableList<OBB>,
        poseStack: PoseStack,
        buffer: VertexConsumer,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float,
        pPartialTicks: Float
    ) {
        val partial = pPartialTicks.toDouble()
        val renderOrigin = Vector3d(
            Mth.lerp(partial, entity.xOld, entity.x),
            Mth.lerp(partial, entity.yOld, entity.y),
            Mth.lerp(partial, entity.zOld, entity.z),
        )
        val shadowPass = ShaderCompat.isRenderingShadowPass()
        fun marker(x: Double, y: Double, z: Double, size: Double, r: Float, g: Float, b: Float) {
            if (shadowPass) return
            if (!markersPending) {
                markerProjection.set(RenderSystem.getProjectionMatrix())
                markerModelView.set(RenderSystem.getModelViewMatrix())
            }
            val lines = markers.getBuffer(ModRenderTypes.VEHICLE_MASS_MARKERS)
            renderOBB(poseStack, lines, x, y, z, Quaterniond(), size, size, size, r, g, b, 1f)
            markersPending = true
        }
        VehiclePhysics.renderState(entity, pPartialTicks).massCenters?.let { c ->
            marker(c.hullX.toDouble(), c.hullY.toDouble(), c.hullZ.toDouble(), 0.09, 0f, 1f, 0f)
            marker(c.totalX.toDouble(), c.totalY.toDouble(), c.totalZ.toDouble(), 0.06, 1f, 0f, 0f)
            marker(c.totalX.toDouble(), 0.0, c.totalZ.toDouble(), 0.04, 0.8f, 0f, 1f)
        }
        val snapshot = VehiclePhysics.renderSnapshot(entity, pPartialTicks)
        val currentTransform = entity.getVehicleTransform(1f)
        val partialVehicleTransform = entity.getVehicleTransform(pPartialTicks)
        val targetTransform = snapshot?.let {
            VehicleRenderTransform.fromPose(it.rigid.position, it.rigid.rotation, 0.0)
        }
        val obbInfos = entity.obb
        val boneNames = obbInfos.mapNotNull { it.bone }.distinct()
        val liveBoneCubes = if (boneNames.isNotEmpty()) {
            entity.boneRuntime.worldCubes(boneNames, pPartialTicks)
        } else {
            emptyMap()
        }

        // 按 OBBInfo 逐条渲染：
        // - 骨骼 OBB（支持单 cube 与多 cube 展开）：直接用本帧 pPartialTicks 的 60 Hz 骨架姿态实时绘制，零帧滞后；
        // - 数值可动部件（Turret / Barrel / WeaponStation）：直接用本帧 pPartialTicks 的物理炮塔/炮管矩阵实时绘制；
        // - 固定车体数值 OBB：重投影到本帧 60 Hz 渲染快照，避免车体运动时 OBB 抖动或错位。
        if (obbInfos.isNotEmpty()) {
            val transformCache = HashMap<String?, org.joml.Matrix4d>(4)
            val rotationCache = HashMap<String?, Quaterniond>(4)
            for (info in obbInfos) {
                val bone = info.bone
                if (bone != null) {
                    val liveBoxes = liveBoneCubes[bone]
                    if (!liveBoxes.isNullOrEmpty()) {
                        val storedObbs = info.getOBBs()
                        if (info.mass > 0.0) {
                            val center = Vector3d()
                            var volume = 0.0
                            for (box in liveBoxes) {
                                val weight = box.halfExtents.run { x * y * z }
                                center.add(weight * box.center.x, weight * box.center.y, weight * box.center.z)
                                volume += weight
                            }
                            if (volume > 0.0) {
                                center.div(volume).sub(renderOrigin)
                                val mount = info.massBody?.let { it.startsWith("Turret:") || it.startsWith("Barrel:") } == true
                                if (mount) marker(center.x, center.y, center.z, 0.045, 0f, 0.5f, 1f)
                                else marker(center.x, center.y, center.z, 0.03, 1f, 1f, 0f)
                            }
                        }
                        for (i in liveBoxes.indices) {
                            val stored = storedObbs.getOrNull(i)
                            if (stored != null && stored.extents.lengthSquared() <= 1.0e-10) continue
                            val box = liveBoxes[i]
                            val relative = Vector3d(box.center.x, box.center.y, box.center.z)
                                .sub(renderOrigin, Vector3d())
                            drawColoredOBB(
                                poseStack, buffer, info.part, relative, box.rotation,
                                box.halfExtents.x, box.halfExtents.y, box.halfExtents.z,
                                red, green, blue, alpha
                            )
                        }
                        continue
                    }
                }
                val obb = info.getOBBs().firstOrNull() ?: continue
                if (obb.extents.lengthSquared() <= 1.0e-10) continue
                val articulatedPart = isArticulatedTransformKey(info.transform, info.rotation)
                val rawCenter: Vector3d
                val rawRotation: Quaterniond
                val rebaseFrom = if (articulatedPart) partialVehicleTransform else currentTransform
                if (articulatedPart) {
                    val partTransform = transformCache.getOrPut(info.transform) {
                        entity.getTransformFromString(info.transform, pPartialTicks)
                    }
                    val worldPos = entity.transformPosition(
                        partTransform, info.position.x, info.position.y, info.position.z
                    )
                    rawCenter = Vector3d(worldPos.x, worldPos.y, worldPos.z)
                    val baseRot = rotationCache.getOrPut(info.rotation) {
                        entity.getRotationFromString(info.rotation, pPartialTicks)
                    }
                    val rot = Quaterniond(baseRot)
                    val customRotate = info.customRotate
                    rot.mul(Quaterniond(Axis.YP.rotationDegrees(customRotate.y.toFloat())))
                    rot.mul(Quaterniond(Axis.XP.rotationDegrees(customRotate.x.toFloat())))
                    rot.mul(Quaterniond(Axis.ZP.rotationDegrees(customRotate.z.toFloat())))
                    rawRotation = rot
                } else {
                    rawCenter = Vector3d(obb.center)
                    rawRotation = obb.rotation
                }
                val center = if (targetTransform == null) rawCenter else
                    VehicleRenderTransform.rebasePosition(rawCenter, rebaseFrom, targetTransform)
                val halfExtents = obb.extents
                val rotation = if (targetTransform == null) rawRotation else
                    VehicleRenderTransform.rebaseRotation(rawRotation, rebaseFrom, targetTransform)
                val relative = center.sub(renderOrigin, Vector3d())
                if (info.mass > 0.0) marker(relative.x, relative.y, relative.z, 0.03, 1f, 1f, 0f)
                drawColoredOBB(
                    poseStack, buffer, obb.part, relative, rotation,
                    halfExtents.x(), halfExtents.y(), halfExtents.z(),
                    red, green, blue, alpha
                )
            }
            return
        }

        // 兜底：若调用方直接传入未绑定 OBBInfo 的 OBB 列表
        for (obb in obbList) {
            val rawCenter = Vector3d(obb.center)
            val rawRotation = obb.rotation
            val center = if (targetTransform == null) rawCenter else
                VehicleRenderTransform.rebasePosition(rawCenter, currentTransform, targetTransform)
            val halfExtents = obb.extents
            val rotation = if (targetTransform == null) rawRotation else
                VehicleRenderTransform.rebaseRotation(rawRotation, currentTransform, targetTransform)
            val relative = center.sub(renderOrigin, Vector3d())
            drawColoredOBB(
                poseStack, buffer, obb.part, relative, rotation,
                halfExtents.x(), halfExtents.y(), halfExtents.z(),
                red, green, blue, alpha
            )
        }
    }

    private fun drawColoredOBB(
        poseStack: PoseStack,
        buffer: VertexConsumer,
        part: OBB.Part,
        relative: Vector3d,
        rotation: Quaterniond,
        halfX: Double,
        halfY: Double,
        halfZ: Double,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float,
    ) {
        when (part) {
            OBB.Part.INTERACTIVE -> renderOBB(
                poseStack, buffer, relative.x, relative.y, relative.z, rotation,
                halfX, halfY, halfZ, 1f, 0.8f, 0f, 1f
            )
            else -> renderOBB(
                poseStack, buffer, relative.x, relative.y, relative.z, rotation,
                halfX, halfY, halfZ, red, green, blue, alpha
            )
        }
    }

    fun renderOBB(
        poseStack: PoseStack,
        buffer: VertexConsumer,
        centerX: Double,
        centerY: Double,
        centerZ: Double,
        rotation: Quaterniond,
        halfX: Double,
        halfY: Double,
        halfZ: Double,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float
    ) {
        poseStack.pushPose()
        poseStack.translate(centerX, centerY, centerZ)
        poseStack.mulPose(Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w))
        LevelRenderer.renderLineBox(
            poseStack,
            buffer,
            -halfX,
            -halfY,
            -halfZ,
            halfX,
            halfY,
            halfZ,
            red,
            green,
            blue,
            alpha
        )
        poseStack.popPose()
    }

    private fun isArticulatedTransformKey(transform: String?, rotation: String?): Boolean {
        fun isArticulated(key: String?): Boolean = key != null && (
            key.equals("Turret", ignoreCase = true) ||
                key.startsWith("Turret:", ignoreCase = true) ||
                key.equals("Barrel", ignoreCase = true) ||
                key.startsWith("Barrel:", ignoreCase = true) ||
                key.equals("WeaponStation", ignoreCase = true) ||
                key.startsWith("WeaponStation:", ignoreCase = true) ||
                key.equals("WeaponStationBarrel", ignoreCase = true) ||
                key.startsWith("WeaponStationBarrel:", ignoreCase = true)
            )
        return isArticulated(transform) || isArticulated(rotation)
    }
}
