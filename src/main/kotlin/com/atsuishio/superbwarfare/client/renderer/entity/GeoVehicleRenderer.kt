package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.client.debug.TrackedTerrainDebugClient
import com.atsuishio.superbwarfare.client.debug.TrackedTerrainDebugRenderer
import com.atsuishio.superbwarfare.client.debug.VehicleRenderTransform
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelBoneGroups
import com.atsuishio.superbwarfare.client.model.entity.VehicleModelInstance
import com.atsuishio.superbwarfare.client.renderer.TextureBrightnessHandler
import com.atsuishio.superbwarfare.client.vehicle.VehicleBoneSyncClient
import com.atsuishio.superbwarfare.compat.valkyrienskies.ValkyrienSkiesCompat
import com.atsuishio.superbwarfare.config.client.DisplayConfig
import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.vehicle.subdata.SeatInfo
import com.atsuishio.superbwarfare.data.vehicle_skin.VehicleSkin
import com.atsuishio.superbwarfare.entity.projectile.FastThrowableProjectile
import com.atsuishio.superbwarfare.entity.vehicle.BasicGeoVehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.VehicleModelEntry
import com.atsuishio.superbwarfare.entity.vehicle.base.RCEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.WheelRenderState
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener
import com.atsuishio.superbwarfare.resource.vehicle.VehicleResource
import com.atsuishio.superbwarfare.script.VehicleScriptManager
import com.atsuishio.superbwarfare.tools.RenderDistanceHelper
import com.atsuishio.superbwarfare.tools.SpritePixelHelper
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.mc
import com.github.mcmodderanchor.simplebedrockmodel.v1.client.renderer.BedrockModelRenderTypes
import com.google.common.cache.CacheBuilder
import com.maydaymemory.mae.basic.ArrayPoseBuilder
import com.maydaymemory.mae.basic.ZYXBoneTransformFactory
import com.maydaymemory.mae.blend.EulerAdditiveBlender
import com.maydaymemory.mae.blend.SimpleEulerAdditiveBlender
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.client.CameraType
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.culling.Frustum
import net.minecraft.client.renderer.entity.EntityRenderer
import net.minecraft.client.renderer.entity.EntityRendererProvider
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.ResourceLocation
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Quaternionf
import com.atsuishio.superbwarfare.data.vehicle.VehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.physics.VehiclePhysicsAllowlist
import com.atsuishio.superbwarfare.physics.VehicleSnapshot
import com.atsuishio.superbwarfare.physics.air.AttitudeIndicators
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinitions

open class GeoVehicleRenderer<T>(manager: EntityRendererProvider.Context) :
    EntityRenderer<T>(manager) where T : VehicleEntity, T : BasicGeoVehicleEntity {

    var pitch = 0f
    private val CAMERA_TO_MODEL_180 = Quaternionf().rotationY(Math.PI.toFloat())

    var yaw = 0f
    var roll = 0f
    var leftWheelRot = 0f
    var rightWheelRot = 0f
    var leftTrack = 0f
    var rightTrack = 0f
    /** Resolved track phase spacing for the current model instance. */
    protected var resolvedTrackDistance = 2f
    private var wheelRenderStates: Map<Pair<Int, WheelSide>, WheelRenderState> = emptyMap()

    protected fun wheelState(side: WheelSide, ordinal: Int): WheelRenderState? =
        wheelRenderStates[ordinal to side]


    private var seatsCache: MutableList<SeatInfo>? = null
    private var framePhysics: VehicleSnapshot? = null

    private fun physicsRender(entity: T) = framePhysics?.render ?: VehiclePhysics.renderState(entity)

    private val mountRenderEntities = CacheBuilder.newBuilder().maximumSize(32).weakValues().build<ResourceLocation, Entity>()
    private val dummyRenderEntities = CacheBuilder.newBuilder().maximumSize(64).weakValues().build<String, Entity>()
    private var cameraPosedFrameId: Long = Long.MIN_VALUE
    private var cameraPosedEntityId: Int = Int.MIN_VALUE
    private var cameraPosedPartialTicks: Float = Float.NaN
    private var cameraPosedInstance: VehicleModelInstance? = null

    override fun getTextureLocation(entity: T): ResourceLocation {
        val (_, namespace, id) = entity.type.descriptionId.split(".")
        return Mod.rl(namespace, "textures/bedrock/vehicle/$id.png")
    }

    open fun getEmissiveTextureLocation(poseStack: PoseStack, entity: T): ResourceLocation? {
        return getCurrentModelEntry(poseStack, entity)?.emissiveTexture
    }

    override fun shouldShowName(pEntity: T): Boolean {
        return false
    }

    override fun render(
        entity: T,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        val entry = getCurrentModelEntry(poseStack, entity) ?: return
        val instance = entry.instance
        var texture = entry.texture

        // Apply vehicle skin (only for full-detail models, not LOD)
        val isLOD = entry.isLOD()
        if (!isLOD) {
            val skinInfo = VehicleSkin.getSkin(entity)
            if (skinInfo != null) {
                val skinTexture = ResourceLocation.tryParse(skinInfo.texture)
                if (skinTexture != null) {
                    texture = skinTexture
                }
            }
        }

        texture = if (entity.isWreck) {
            if (entity.isAerialVehicle) {
                if (entity.sympatheticDetonated) {
                    TextureBrightnessHandler.getBrightenedTexture(texture, 0.3f)
                } else {
                    texture
                }
            } else {
                TextureBrightnessHandler.getBrightenedTexture(texture, 0.3f)
            }
        } else {
            texture
        }

        val basePose = poseStack.last()
        poseStack.pushPose()

        framePhysics = VehiclePhysics.renderSnapshot(entity, partialTick)
        framePhysics?.let { snapshot ->
            val interpolated = Vec3(Mth.lerp(partialTick.toDouble(), entity.xOld, entity.x),
                Mth.lerp(partialTick.toDouble(), entity.yOld, entity.y), Mth.lerp(partialTick.toDouble(), entity.zOld, entity.z))
            val delta = snapshot.rigid.position.subtract(interpolated)
            poseStack.translate(delta.x, delta.y, delta.z)
        }
        this.rotateVehicleAxis(entity, poseStack, yaw, partialTick)

        if (cameraPosedInstance === instance) {
            cameraPosedInstance = null
        }
        this.poseModel(entity, instance, partialTick, yaw, poseStack, animate = true, isLOD = isLOD, tickAnimation = true)

        val waterMask = instance.getBone("waterMask")
        val waterFlag = waterMask != null
        if (waterFlag) {
            waterMask.visible = false
        }

        // 当前本地玩家按模式（第一人称 / 瞄准）分别取需要隐藏的炮塔；同时满足时取并集
        val hiddenTurretIds = run {
            val local = mc.player
            val seatIndex = if (local == null) -1 else entity.getSeatIndex(local)
            val seat = entity.computed().seats().getOrNull(seatIndex)
            if (seat == null) {
                emptySet()
            } else {
                buildSet {
                    if (mc.options.cameraType == CameraType.FIRST_PERSON) {
                        addAll(seat.hideTurretsInFirstPerson())
                    }
                    if (ClientEventHandler.zoomVehicle) {
                        addAll(seat.hideTurretsInAiming())
                    }
                }
            }
        }

        val boneGroups = entry.instance.boneGroups
        val dogTagBones = boneGroups.dogTagBones
        val dogTagFlag = dogTagBones.isNotEmpty()
        if (dogTagFlag) {
            dogTagBones.forEach { it.visible = false }
        }

        val flareBones = boneGroups.flareBones
        if (flareBones.isNotEmpty()) {
            // 旧炮口火光几何仍烘焙在车体模型里（部分骨骼还是火光的父级），保持隐藏；
            // 实际火光由 [VehicleMuzzleFlash] 在武器射击点绘制。
            flareBones.forEach { it.visible = false }
        }
        hideTrackInspectionArmor(instance)

        instance.renderToBuffer(
            poseStack,
            buffer,
            RenderType.entityTranslucent(texture),
            BedrockModelRenderTypes.polyMeshCutout(texture),
            packedLight,
            OverlayTexture.NO_OVERLAY
        )
        framePhysics?.let { VehiclePhysics.observeDraw(entity, it) }
        val trackedRender = physicsRender(entity).tracked
        if (trackedRender != null) {
            TrackedBeltRenderer.draw(instance, poseStack, buffer, texture, packedLight, trackedRender)
            (trackedRender.collision?.let { snapshot ->
                TrackedTerrainDebugClient.ShapeView(snapshot.epoch, snapshot.update, snapshot.truncated, snapshot.segments,
                    entity.id, floatArrayOf(snapshot.originX, snapshot.originY, snapshot.originZ))
            }?.takeIf { TrackedTerrainDebugClient.shapesVisible(entity.id) }
                ?: TrackedTerrainDebugClient.shapesFor(entity.id, trackedRender.update))?.let { shape ->
                TrackedTerrainDebugRenderer.drawShapes(poseStack, buffer.getBuffer(RenderType.lines()), trackedRender, shape)
            }
        } else {
            TrackedTerrainDebugClient.sampleShapesFor(entity.id, framePhysics?.presentationUpdate)?.let { shape ->
                TrackedTerrainDebugRenderer.drawShapeSegments(poseStack, buffer.getBuffer(RenderType.lines()), 1.0, shape)
            }
        }

        this.renderEmissive(entity, instance, yaw, partialTick, poseStack, buffer, packedLight)

        if (waterFlag) {
            waterMask.visible = true
            val waterMaskIndex = instance.getIndex("waterMask")
            instance.renderSingleBonePass(
                poseStack,
                waterMaskIndex,
                buffer.getBuffer(RenderType.waterMask()),
                packedLight,
                OverlayTexture.NO_OVERLAY,
                1f, 1f, 1f, 1f,
                true,
                false
            )
        }

        if (!isLOD && !entity.sympatheticDetonated) {
            VehicleMuzzleFlash.render(entity, buffer, partialTick, hiddenTurretIds)
        }

        // 自定义图章
        if (dogTagFlag && entity.health > 0) {
            val list = entity.dogTagIcon
            val flag = list.all { row -> row.all { it == (-1).toShort() } }
            if (DisplayConfig.DOG_TAG_ICON_VISIBLE.get() && !flag) {
                val dogTagTexture = SpritePixelHelper.getDogTagIcon(list, entity.uuid.toString())

                for (bone in dogTagBones) {
                    val size = VehicleModelBoneGroups.parseDogTagSize(bone.name()) ?: continue

                    poseStack.pushPose()
                    poseStack.mulPoseMatrix(bone.getGlobalTransform(instance))
                    val def = bone.definition()
                    poseStack.translate(def.pivotX() + bone.xScale / 2, def.pivotY() + bone.yScale / 4, def.pivotZ())

                    val pose = poseStack.last()
                    val lastMatrix = pose.pose()
                    val lastMatrix3f = pose.normal()
                    val vertexConsumer =
                        buffer.getBuffer(RenderType.entityCutoutNoCull(dogTagTexture))

                    val (xSize, ySize) = size

                    vertex(vertexConsumer, lastMatrix, lastMatrix3f, packedLight, -0.5f * xSize, -0.5f * ySize, 0, 1)
                    vertex(vertexConsumer, lastMatrix, lastMatrix3f, packedLight, 0.5f * xSize, -0.5f * ySize, 1, 1)
                    vertex(vertexConsumer, lastMatrix, lastMatrix3f, packedLight, 0.5f * xSize, 0.5f * ySize, 1, 0)
                    vertex(vertexConsumer, lastMatrix, lastMatrix3f, packedLight, -0.5f * xSize, 0.5f * ySize, 0, 0)
                    poseStack.popPose()
                }

                buffer.getBuffer(RenderType.entityTranslucent(getTextureLocation(entity)))
            }
        }

        this.renderCustomPart(entity, instance, poseStack, yaw, partialTick, buffer, packedLight)
        VehicleResource.getDefault(entity).getScript()?.let { script ->
            VehicleScriptManager.invokeRender(script, entity, instance, poseStack, yaw, partialTick, buffer, packedLight, this)
        }

        if (!isLOD && shouldRenderMounts(entity)) {
            renderMounts(entity, instance, partialTick, basePose, poseStack, buffer, packedLight)
        }
        poseStack.popPose()
        framePhysics = null
    }

    /** Temporary inspection hide. The side skirts otherwise cover the physical belt. */
    private fun hideTrackInspectionArmor(instance: VehicleModelInstance) {
        for (bone in instance.boneIndexes) {
            val name = bone.name()
            if (name.equals("wheel_armor_left", true) || name.equals("wheel_armor_right", true)) {
                bone.visible = false
                bone.xScale = 0f
                bone.yScale = 0f
                bone.zScale = 0f
            }
        }
    }

    open fun shouldRenderMounts(entity: T): Boolean {
        if (entity.entityData.get(VehicleEntity.MOUNT_STATE).isEmpty) return false

        val resource = VehicleResource.compute(entity)
        if (!resource.renderMounts) return false

        val inRemoteFirstPerson = entity is RCEntity && localPlayer?.vehicle === entity &&
                (mc.options.cameraType.isFirstPerson || ClientEventHandler.zoomVehicle)
        return resource.renderMountsInFirstPerson || !inRemoteFirstPerson
    }

    open fun renderMounts(
        entity: T,
        instance: VehicleModelInstance,
        partialTick: Float,
        basePose: PoseStack.Pose,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int,
    ) {
        val mounts = entity.mounts
        for (slot in mounts.slots()) {
            val installed = mounts.getInstalled(slot.id) ?: continue
            val definition = mounts.getDefinition(installed.definitionId)
            val display = definition?.display
            val bones = instance.getMountBones(slot.bone, mounts.capacity(slot, definition, installed.stack) > 1)
            val offset = display?.offset ?: Vec3.ZERO
            val rotation = display?.rotation ?: Vec3.ZERO
            val scale = display?.scale ?: 0.4f
            val proxy = display?.entity?.let { getMountRenderEntity(entity, it) }
            val renderer = proxy?.let { entityRenderDispatcher.getRenderer(it) }

            repeat(minOf(installed.stack.count, maxOf(1, bones.size))) { index ->
                poseStack.pushPose()
                try {
                    val bone = bones.getOrNull(index)
                    if (bone != null) {
                        val transform = bone.getGlobalTransform(instance)
                        poseStack.mulPoseMatrix(transform)
                        poseStack.last().normal().mul(transform.normal(Matrix3f()))
                        val pivot = bone.definition()
                        poseStack.translate(pivot.pivotX(), pivot.pivotY(), pivot.pivotZ())
                        poseStack.translate(offset.x, offset.y, offset.z)
                    } else {
                        poseStack.last().pose().set(basePose.pose())
                        poseStack.last().normal().set(basePose.normal())
                        val position = mounts.worldPosition(slot, offset, partialTick).subtract(entity.getPosition(partialTick))
                        poseStack.translate(position.x, position.y, position.z)
                        poseStack.mulPose(Quaternionf(entity.getRotationFromString(slot.transform, partialTick)))
                    }
                    poseStack.mulPose(Axis.XP.rotationDegrees(rotation.x.toFloat()))
                    poseStack.mulPose(Axis.YP.rotationDegrees(rotation.y.toFloat()))
                    poseStack.mulPose(Axis.ZP.rotationDegrees(rotation.z.toFloat()))
                    poseStack.scale(scale, scale, scale)

                    if (proxy != null && renderer != null) {
                        val mountBone = display.mountBone
                        if (renderer is MountDisplayRenderer) {
                            // 让显示模型里的 mounted_pos 等定位骨骼对齐到当前载具挂载骨骼原点，
                            // 长条弹体（火箭/导弹）不需要再手调 Display.Offset 的 z 偏移。
                            renderer.renderWithMountAnchor(
                                proxy, 0f, partialTick, poseStack, buffer, packedLight, mountBone
                            )
                        } else {
                            renderer.render(proxy, 0f, partialTick, poseStack, buffer, packedLight)
                        }
                    } else {
                        mc.itemRenderer.renderStatic(installed.stack, ItemDisplayContext.FIXED, packedLight,
                            OverlayTexture.NO_OVERLAY, poseStack, buffer, entity.level(), entity.id)
                    }
                } finally {
                    poseStack.popPose()
                }
            }
        }
    }

    open fun getMountRenderEntity(vehicle: T, id: ResourceLocation): Entity? {
        val level = vehicle.level()
        mountRenderEntities.getIfPresent(id)?.takeIf { it.level() === level }?.let { return it }

        val proxy = EntityType.byString(id.toString()).orElse(null)?.create(level) ?: return null
        // Like the vehicle's weapon dummies, show the model before its launch effects begin.
        proxy.tickCount = 2
        if (proxy is FastThrowableProjectile) proxy.syncedTick = proxy.tickCount
        mountRenderEntities.put(id, proxy)
        return proxy
    }

    open fun renderEmissive(
        entity: T,
        instance: VehicleModelInstance,
        yaw: Float,
        partialTick: Float,
        poseStack: PoseStack,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {
        val emissiveTexture = this.getEmissiveTextureLocation(poseStack, entity)
        if (emissiveTexture != null) {
            hideTrackInspectionArmor(instance)
            instance.renderToBuffer(
                poseStack,
                buffer,
                RenderType.eyes(emissiveTexture),
                BedrockModelRenderTypes.polyMeshCutout(emissiveTexture),
                packedLight,
                OverlayTexture.NO_OVERLAY
            )
        }
    }

    open fun tickVariables(entity: T, entityYaw: Float, partialTicks: Float) {
        pitch = entity.getPitch(partialTicks)
        yaw = entity.getYaw(partialTicks)
        roll = entity.getRoll(partialTicks)
        framePhysics?.let {
            val attitude = AttitudeIndicators
                .fromQuaternion(it.rigid.rotation, yaw, roll)
            pitch = attitude.pitchDeg
            yaw = attitude.yawDeg
            roll = attitude.rollDeg
        }

        leftWheelRot = Mth.lerp(partialTicks, entity.leftWheelRotO, entity.leftWheelRot)
        rightWheelRot = Mth.lerp(partialTicks, entity.rightWheelRotO, entity.rightWheelRot)

        val physicsRender = physicsRender(entity)
        wheelRenderStates = physicsRender.wheels.associateBy { it.index to it.side }
        leftTrack = if (VehiclePhysics.hasBody(entity)) physicsRender.leftTrackPhase
        else Mth.lerp(partialTicks, entity.leftTrackO, entity.leftTrack)
        rightTrack = if (VehiclePhysics.hasBody(entity)) physicsRender.rightTrackPhase
        else Mth.lerp(partialTicks, entity.rightTrackO, entity.rightTrack)
    }

    open fun getDummyRenderEntity(vehicle: T, projectileType: String): Entity? {
        val level = vehicle.level()
        dummyRenderEntities.getIfPresent(projectileType)?.takeIf { it.level() === level }?.let { return it }
        val entityType = EntityType.byString(projectileType).orElse(null) ?: return null
        val projectile = entityType.create(level) ?: return null
        projectile.tickCount = 1
        if (projectile is FastThrowableProjectile) {
            projectile.syncedTick = 1
        }
        dummyRenderEntities.put(projectileType, projectile)
        return projectile
    }

    open fun renderCustomPart(
        entity: T,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float,
        buffer: MultiBufferSource,
        packedLight: Int
    ) {

        if (entity.health >= 0) {
            val seats = this.seatsCache ?: entity.computed().seats().also { this.seatsCache = it }
            for ((index, seat) in seats.withIndex()) {
                for (k in seat.weapons().indices) {
                    val data = entity.getGunData(index, k) ?: continue
                    val dummyInfo = data.get(GunProp.PROJECTILE_DUMMY_INFO) ?: continue
                    val ammo = data.ammo.get()
                    if (ammo <= 0) continue

                    // Coordinate and bone-name slots both count; dummy_* remains the visual anchor.
                    val size = data.get(GunProp.SHOOT_POS).positionCount()
                    if (size <= 0) continue

                    val projectileInfo = data.get(GunProp.PROJECTILE)
                    val projectileType = projectileInfo.itemId
                    val projectile = getDummyRenderEntity(entity, projectileType) ?: continue

                    for (j in 0..<size) {
                        if (j >= ammo) continue

                        val dummyName = "dummy_${index}_${k}_${j + 1}"
                        val bone = instance.getBone(dummyName) ?: continue

                        poseStack.pushPose()
                        poseStack.mulPoseMatrix(bone.getGlobalTransform(instance))
                        val boneDef = bone.definition()
                        poseStack.translate(boneDef.pivotX(), boneDef.pivotY(), boneDef.pivotZ())

                        val scale = dummyInfo.scale
                        poseStack.scale(scale.x.toFloat(), scale.y.toFloat(), scale.z.toFloat())
                        poseStack.mulPose(Axis.YP.rotationDegrees(180f))

                        val rotate = dummyInfo.rotate
                        val quaternion = Quaternionf()
                            .rotateZ(rotate.z.toFloat() * Mth.DEG_TO_RAD)
                            .rotateX(rotate.x.toFloat() * Mth.DEG_TO_RAD)
                            .rotateY(rotate.y.toFloat() * Mth.DEG_TO_RAD)
                        poseStack.mulPose(quaternion)

                        val offset = dummyInfo.offset

                        val flag = dummyInfo.hideDummyWhileZooming && ClientEventHandler.zoomVehicle

                        if (!flag) {
                            entityRenderDispatcher.render(
                                projectile,
                                offset.x,
                                offset.y,
                                offset.z,
                                entityYaw,
                                partialTicks,
                                poseStack,
                                buffer,
                                packedLight
                            )
                        }

                        poseStack.popPose()
                    }
                }
            }
        }
    }

    open fun transformCustomModelPart(
        entity: T,
        instance: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        val boneGroups = instance.boneGroups
        // Track profile: a JSON override wins, otherwise the spacing is derived
        // from the authored track bones so every belt is covered evenly.
        resolvedTrackDistance = resolveTrackDistance(entity, boneGroups)
        val suspension = physicsRender(entity)
        val leftSuspensionOffset = suspension.leftTravel * 16f
        val rightSuspensionOffset = suspension.rightTravel * 16f
        val trackedGear = suspension.tracked
        val leftTrackRoot = instance.getBone("TrackL") ?: instance.getBone("trackL")
        val rightTrackRoot = instance.getBone("TrackR") ?: instance.getBone("trackR")

        if (trackedGear == null) {
            val trackedId = VehicleData.getRegistryId(entity.type)
            val data = entity.computed()
            if (VehiclePhysicsAllowlist.modelOf(trackedId, data, entity) ==
                VehiclePhysicsAllowlist.Model.TRACK_RUN
            ) {
                val hiddenBones = HIDDEN_TRACK_BONES_CACHE.computeIfAbsent(trackedId) {
                    val embedded = data.physics.tracked
                    val loaded = if (embedded != null) {
                        TrackedVehicleDefinitions.load(trackedId, embedded)
                    } else {
                        TrackedVehicleDefinitions.load(trackedId)
                    }
                    if (loaded is TrackedVehicleDefinitions.Result.Loaded) {
                        loaded.spec.renders.values.flatMap { it.hiddenBones }
                    } else {
                        emptyList()
                    }
                }
                if (hiddenBones.isNotEmpty()) {
                    TrackedBeltRenderer.hideMarkers(instance, hiddenBones)
                }
            }
            leftTrackRoot?.let { root ->
                root.y = root.definition().pivotY() * 16f + leftSuspensionOffset
            }
            rightTrackRoot?.let { root ->
                root.y = root.definition().pivotY() * 16f + rightSuspensionOffset
            }
        } else {
            TrackedBeltRenderer.prepare(instance, trackedGear)
        }

        // 车轮
        fun wheelId(bone: com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BoneState): Int =
            resolveWheelOrdinal(bone.name())
        fun applyWheel(bone: com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.runtime.BoneState,
                       side: WheelSide,
                       fallbackTravel: Float, fallbackSpin: Float, turn: Boolean) {
            val id = wheelId(bone)
            val state = wheelState(side, id)
            bone.y = bone.definition().pivotY() * 16f + (state?.suspensionTravel?.times(16f) ?: fallbackTravel)
            val steering = if (!turn) 0f else state?.takeIf { it.steerable }?.steeringAngle
                ?: Mth.lerp(partialTicks, entity.rudderRotO, entity.rudderRot)
            if (state != null) {
                WheelBonePose.applyPhysical(bone.rotation, state.spin, steering)
            } else {
                WheelBonePose.apply(bone.rotation, 1.5f * fallbackSpin, steering)
            }
        }
        if (trackedGear == null) {
            boneGroups.leftWheels.forEach { applyWheel(it, WheelSide.LEFT, leftSuspensionOffset, leftWheelRot, false) }
            boneGroups.rightWheels.forEach { applyWheel(it, WheelSide.RIGHT, rightSuspensionOffset, rightWheelRot, false) }
            boneGroups.leftWheelsTurn.forEach { applyWheel(it, WheelSide.LEFT, leftSuspensionOffset, leftWheelRot, true) }
            boneGroups.rightWheelsTurn.forEach { applyWheel(it, WheelSide.RIGHT, rightSuspensionOffset, rightWheelRot, true) }
        }

        val shipYaw = entity.vehicle?.let {
            if (!ValkyrienSkiesCompat.hasMod()) null
            else ValkyrienSkiesCompat.getShipYaw(it)
        } ?: 0f

        // 当前本地玩家按模式（第一人称 / 瞄准）分别取需要隐藏的炮塔；同时满足时取并集
        val hiddenTurretIds = run {
            val local = mc.player
            val seatIndex = if (local == null) -1 else entity.getSeatIndex(local)
            val seat = entity.computed().seats().getOrNull(seatIndex)
            if (seat == null) {
                emptySet()
            } else {
                buildSet {
                    if (mc.options.cameraType == CameraType.FIRST_PERSON) {
                        addAll(seat.hideTurretsInFirstPerson())
                    }
                    if (ClientEventHandler.zoomVehicle) {
                        addAll(seat.hideTurretsInAiming())
                    }
                }
            }
        }

        val physicalMount = VehiclePhysics.articulationState(entity, partialTicks)
        val primaryTurret = entity.mainTurretRuntime()

        // 统一多炮塔渲染（主物理炮塔优先应用 Bullet 伺服与驻退解算，嵌套子炮塔自动跟随父骨骼）
        for (turretRuntime in entity.turrets) {
            val usePhysical = physicalMount != null && turretRuntime === primaryTurret
            val yawBone = instance.getBone(turretRuntime.def.yawBone)
            if (yawBone != null) {
                val yawRad = if (usePhysical) {
                    physicalMount!!.turretYawRad + shipYaw * Mth.DEG_TO_RAD
                } else {
                    (Mth.lerp(partialTicks, turretRuntime.yawO, turretRuntime.yaw) + shipYaw) * Mth.DEG_TO_RAD
                }
                yawBone.rotation.set(yawBone.definition().bindRotation()).rotateY(yawRad)
                yawBone.visible = !(entity.isWreck && entity.sympatheticDetonated) &&
                        !hiddenTurretIds.contains(turretRuntime.def.id)
            }
            val pitchBone = instance.getBone(turretRuntime.def.pitchBone)
            if (pitchBone != null) {
                val pitchRad = if (usePhysical) {
                    -physicalMount!!.barrelPitchRad
                } else {
                    val extraPitch = Mth.lerp(partialTicks, turretRuntime.pitchO, turretRuntime.pitch)
                    Mth.clamp(-extraPitch, turretRuntime.renderMinPitch, turretRuntime.renderMaxPitch) * Mth.DEG_TO_RAD
                }
                pitchBone.rotation.set(pitchBone.definition().bindRotation()).rotateX(pitchRad)
                pitchBone.visible = !(entity.isWreck && entity.sympatheticDetonated) &&
                        !hiddenTurretIds.contains(turretRuntime.def.id)
            }
            if (usePhysical) {
                GunMountPose.slideRecoilBone(instance, physicalMount!!, 1f)
            }
        }

        this.transformCustomModelPartByScript(entity, instance, poseStack, entityYaw, partialTicks)
    }

    open fun transformCustomModelPartByScript(
        entity: T,
        model: VehicleModelInstance,
        poseStack: PoseStack,
        entityYaw: Float,
        partialTicks: Float
    ) {
        val func = VehicleResource.getDefault(entity).getScript() ?: return
        VehicleScriptManager.invokeTransform(func, entity, model, poseStack, entityYaw, partialTicks, this)
    }

    /**
     * 统一的模型姿态应用：render() 与骨骼相机共用同一份代码，保证渲染出来的骨骼变换与相机取到的完全一致。
     *
     * @param animate       是否应用动画（LOD / 解体时是 false）
     * @param tickAnimation 是否推进动画；相机传 false，直接使用上一帧 tick 的结果，避免与渲染器重复 tick
     */
    protected fun poseModel(
        entity: T,
        instance: VehicleModelInstance,
        partialTicks: Float,
        entityYaw: Float,
        poseStack: PoseStack,
        animate: Boolean,
        isLOD: Boolean,
        tickAnimation: Boolean
    ) {
        val animation = entity.getAnimationInstance()
        if (animate && animation != null && !isLOD && !entity.sympatheticDetonated) {
            if (tickAnimation) {
                animation.context.partialTick = partialTicks
                animation.tick()
            }
            instance.resetPose()
            instance.applyPose(BLENDER.blend(instance.bindPose, animation.getPose()))
        } else {
            instance.resetPose()
        }

        this.tickVariables(entity, entityYaw, partialTicks)
        this.transformCustomModelPart(entity, instance, poseStack, entityYaw, partialTicks)
        // 主模型渲染姿态最终确定后，记录需要同步到服务端的骨骼全局变换（LOD 模型骨骼不同，不记录）。
        if (!isLOD) {
            VehicleBoneSyncClient.record(entity, instance)
        }
    }

    /**
     * 相机专用：把模型摆到与 render() 完全一致的姿态（动画取上一帧 tick 的结果）
     *
     * 会同时刷新 [tickVariables] 的渲染器状态，因此必须在实体渲染之前调用（相机 setup 阶段），
     * 之后渲染器会以同样的值重新计算，不会互相污染。
     */
    @Suppress("UNCHECKED_CAST")
    fun poseModelForCamera(entity: VehicleEntity, instance: VehicleModelInstance, partialTicks: Float, entityYaw: Float) {
        val currentFrame = com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer.renderFrameId
        if (currentFrame > 0L &&
            cameraPosedFrameId == currentFrame &&
            cameraPosedEntityId == entity.id &&
            cameraPosedPartialTicks == partialTicks &&
            cameraPosedInstance === instance
        ) {
            return
        }
        val previousPhysics = framePhysics
        framePhysics = VehiclePhysics.renderSnapshot(entity, partialTicks)
        try {
            poseModel(entity as T, instance, partialTicks, entityYaw, PoseStack(), animate = true, isLOD = false, tickAnimation = false)
            cameraPosedFrameId = currentFrame
            cameraPosedEntityId = entity.id
            cameraPosedPartialTicks = partialTicks
            cameraPosedInstance = instance
        } finally {
            framePhysics = previousPhysics
        }
    }

    /**
     * 相机专用：与 render() 中 rotateVehicleAxis 完全一致的「模型空间 → 世界」变换（不含实体自身位置）
     */
    @Suppress("UNCHECKED_CAST")
    fun buildCameraModelTransform(entity: VehicleEntity, partialTicks: Float, entityYaw: Float): Matrix4f {
        val poseStack = PoseStack()
        rotateVehicleAxis(entity as T, poseStack, entityYaw, partialTicks)
        return Matrix4f(poseStack.last().pose())
    }

    open fun rotateVehicleAxis(entity: T, poseStack: PoseStack, entityYaw: Float, partialTicks: Float) {
        val activeSnapshot = framePhysics ?: VehiclePhysics.renderSnapshot(entity, partialTicks)
        if (activeSnapshot != null) {
            poseStack.mulPose(VehicleRenderTransform.modelRotation(activeSnapshot.rigid.rotation))
            return
        }
        if (entity.usesQuaternionBody()) {
            // 四元数载具（未入 Bullet 物理时）：模型旋转 = 数据四元数 * Ry(180°)
            val q = Quaternionf(entity.getBodyRotation(partialTicks))
                .mul(CAMERA_TO_MODEL_180)
            poseStack.mulPose(q)
            return
        }
        poseStack.mulPose(Axis.YP.rotationDegrees(-entityYaw + 180))
        poseStack.mulPose(
            Axis.XP.rotationDegrees(
                -Mth.lerp(
                    partialTicks,
                    entity.xRotO,
                    entity.xRot
                )
            )
        )
        poseStack.mulPose(
            Axis.ZP.rotationDegrees(
                -Mth.lerp(
                    partialTicks,
                    entity.prevRoll,
                    entity.roll
                )
            )
        )
    }

    open fun getCurrentModelEntry(poseStack: PoseStack, entity: T): VehicleModelEntry? {
        val entries = entity.getModelEntries()
        return selectModelEntry(entries, poseStack)
    }

    override fun shouldRender(entity: T, pCamera: Frustum, pCamX: Double, pCamY: Double, pCamZ: Double): Boolean {
        if (!entity.shouldRender(pCamX, pCamY, pCamZ)) {
            return false
        } else if (entity.noCulling) {
            return true
        } else {
            var aabb = VehicleMotionUtils.calculateCombinedAABBOptimized(entity).inflate(3.0)

            if (aabb.hasNaN() || aabb.size == 0.0) {
                aabb = AABB(
                    entity.x - 8.0,
                    entity.y - 6.0,
                    entity.z - 8.0,
                    entity.x + 8.0,
                    entity.y + 6.0,
                    entity.z + 8.0
                )
            }

            return pCamera.isVisible(aabb)
        }
    }

    open fun getBoneRotX(t: Float) = t

    open fun getBoneMoveY(t: Float) = t

    open fun getBoneMoveZ(t: Float) = t

    /**
     * Track phase spacing between consecutive authored track bones. Subclasses
     * may still override it, but the default now honours the JSON `TrackDistance`
     * override and otherwise derives the spacing from the model bones.
     */
    open fun getTrackDistance() = resolvedTrackDistance

    /** JSON override first, then the bone-derived spacing. */
    private fun resolveTrackDistance(entity: T, boneGroups: VehicleModelBoneGroups): Float =
        entity.computed().trackAnimationDistance?.toFloat()?.takeIf { it.isFinite() && it > 0f }
            ?: boneGroups.derivedTrackDistance(entity.getTrackAnimationLength())

    open fun wrap(value: Float, range: Int) = ((value % range) + range) % range

    open fun wrap(value: Float, entity: T) = wrap(value, getDefaultWrapRange(entity))

    fun getDefaultWrapRange(entity: T) = entity.getTrackAnimationLength()

    companion object {
        val BLENDER: EulerAdditiveBlender = SimpleEulerAdditiveBlender(ZYXBoneTransformFactory()) { ArrayPoseBuilder() }
        private val WHEEL_ID_REGEX = Regex("(?:wheel[LR]|w_[lLrR])(\\d+).*")
        private val WHEEL_ID_CACHE = java.util.concurrent.ConcurrentHashMap<String, Int>(64)
        private val HIDDEN_TRACK_BONES_CACHE = java.util.concurrent.ConcurrentHashMap<String, List<String>>(32)

        private fun resolveWheelOrdinal(boneName: String): Int =
            WHEEL_ID_CACHE.computeIfAbsent(boneName) { name ->
                WHEEL_ID_REGEX.find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE
            }

        @JvmStatic
        fun selectModelEntry(entries: List<VehicleModelEntry>, poseStack: PoseStack): VehicleModelEntry? {
            if (entries.isEmpty()) return null
            entries.forEachIndexed { index, entry ->
                if (index == 0) return@forEachIndexed  // skip main model (distance = 0)
                if (RenderDistanceHelper.shouldRenderLOD(poseStack, entry.lodDistance.toDouble())) {
                    return entry
                }
            }
            return entries.firstOrNull()
        }

        private fun vertex(
            pConsumer: VertexConsumer,
            pPose: Matrix4f,
            pNormal: Matrix3f,
            pLightmapUV: Int,
            pX: Float,
            pY: Float,
            pU: Int,
            pV: Int,
        ) {
            pConsumer.vertex(pPose, pX - 0.5f, pY - 0.25f, 0f).color(255, 255, 255, 255).uv(pU.toFloat(), pV.toFloat())
                .overlayCoords(OverlayTexture.NO_OVERLAY).uv2(pLightmapUV).normal(pNormal, 0f, 1f, 0f).endVertex()
        }
    }
}
