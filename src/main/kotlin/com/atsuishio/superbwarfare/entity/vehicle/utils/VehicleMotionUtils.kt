package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.living.TargetEntity
import com.atsuishio.superbwarfare.entity.vehicle.TurretWreckEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.CRUSH_DAMAGE_PER_MASS
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleMotionUtils.isSearchBoxProvablyAirborne
import com.atsuishio.superbwarfare.init.*
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.*
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.particles.BlockParticleOption
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.tags.BlockTags
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.vehicle.Boat
import net.minecraft.world.entity.vehicle.Minecart
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.entity.EntityTypeTest
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraftforge.registries.ForgeRegistries
import org.joml.Math
import org.joml.Vector3d
import kotlin.math.max

/**
 * 处理载具运动相关方法的工具类
 */
object VehicleMotionUtils {
    /** Safety cap for [isSearchBoxProvablyAirborne] column scanning; see its Javadoc. */
    private const val MAX_HEIGHTMAP_PROBE_COLUMNS = 400L

    /** 头顶圆锥的半角为 45°。 */
    private const val CRUSH_CONE_COS = 0.7071067811865476

    /** 碾压伤害 = 载具 mass × 该系数（与载具重量成正比）。 */
    private const val CRUSH_DAMAGE_PER_MASS = 1f

    /**
     * 防止载具堆叠
     *
     * @param vehicle 载具
     */
    @JvmStatic
    fun preventStacking(vehicle: VehicleEntity) {
        if (com.atsuishio.superbwarfare.physics.VehiclePhysics.isManaged(vehicle)) return
        val entities = vehicle.level().getEntities(
            EntityTypeTest.forClass(VehicleEntity::class.java),
            vehicle.boundingBox.inflate(6.0)
        ) { entity: VehicleEntity ->
            entity !== vehicle && !vehicle.getPassengers().contains(entity) && entity.vehicle == null &&
                !com.atsuishio.superbwarfare.physics.VehiclePhysics.isManaged(entity)
        }

        for (entity in entities) {
            if (entity.boundingBox.intersects(vehicle.boundingBox)) {
                val toVec = vehicle.position()
                    .add(Vec3(1.0, 1.0, 1.0).scale((vehicle.getRandom().nextFloat() * 0.01f + 1f).toDouble()))
                    .vectorTo(entity.position())
                val velAdd = toVec.normalize().scale(
                    Math.max(
                        (vehicle.bbWidth + 2) - vehicle.position().distanceTo(entity.position()),
                        0.0
                    ) * 0.1
                )
                val entitySize = (entity.bbWidth * entity.bbHeight).toDouble()
                val thisSize = (vehicle.bbWidth * vehicle.bbHeight).toDouble()
                val f = Math.min(entitySize / thisSize, 2.0)
                val f1 = Math.min(thisSize / entitySize, 2.0)

                vehicle.pushNew(-f * velAdd.x, -f * velAdd.y, -f * velAdd.z)
                entity.push(f1 * velAdd.x, f1 * velAdd.y, f1 * velAdd.z)
            }
        }
    }

    @JvmStatic
    fun locksDeckMovement(entity: LivingEntity) = VehicleDeckCarry.locksMovement(entity)

    /** Resolve motion of the platform itself. Walking and gravity are clipped in Entity.move. */
    @JvmStatic
    fun supportEntities(vehicle: VehicleEntity) {
        if (vehicle.isRemoved) return
        if (vehicle.enableAABB()) return

        val bounds = calculateCombinedAABBOptimized(vehicle)
        VehicleEntityCollisionUtils.indexDeck(vehicle, bounds)
        if (vehicle.noPhysics || !vehicle.isAlive) return
        if (vehicle.level().isClientSide && VehiclePhysics.isManaged(vehicle)) return
        val deck = VehicleDeckCarry(vehicle, bounds)
        val entities = vehicle.level().getEntities(
            EntityTypeTest.forClass(Entity::class.java), deck.searchBox()
        ) { entity ->
            (!vehicle.level().isClientSide || entity is Player && entity.isLocalPlayer) &&
                VehicleEntityCollisionUtils.participates(entity)
        }

        for (entity in entities) {
            if (entity is TurretWreckEntity && entity.tickCount < 1) continue
            deck.carry(entity)
            deck.measure(entity)
            handleEntityObbCollision(vehicle, entity, deck)
        }
        deck.publish()
    }

    /** Client physics poses advance before entity ticks. Apply the same frame after vanilla has
     * saved the player's interpolation start but before input, collision and movement packets,
     * independent of which of the player and vehicle happens to be ticked first. */
    @JvmStatic
    fun followPresentedDeck(player: Player) {
        if (!VehicleEntityCollisionUtils.participates(player)) return
        val box = player.boundingBox
        for (vehicle in VehicleEntityCollisionUtils.nearby(player, box.inflate(8.0))) {
            if (!VehiclePhysics.isManaged(vehicle) || vehicle.enableAABB() || vehicle.noPhysics || !vehicle.isAlive) continue
            val deck = VehicleDeckCarry(vehicle, calculateCombinedAABBOptimized(vehicle))
            if (!deck.searchBox().intersects(box)) continue
            deck.carry(player)
            handleEntityObbCollision(vehicle, player, deck)
        }
    }

    private fun handleEntityObbCollision(vehicle: VehicleEntity, entity: Entity, deck: VehicleDeckCarry) {
        // 轻度挤压仍允许缓慢脱身；只有净空/重量加权达到重压阈值时才完全禁锢。
        if (entity is LivingEntity) {
            val crush = VehicleCrushUtils.responseForVehicle(vehicle, entity)
            if (crush != null) {
                if (!vehicle.level().isClientSide) applyCrushDamage(vehicle, entity, crush.damageScale)
                if (crush.pinned) entity.setDeltaMovement(Vec3.ZERO)
                // Do not apply MTV ejection while compressed. Attribute-based locomotion lets the
                // player escape voluntarily without multiplying movement again for every packet.
                return
            }
        }

        if (!VehicleEntityCollisionUtils.supports(vehicle, entity, VehicleDeckCarry.CONTACT)) {
            if (!resolvePenetration(vehicle, entity)) return
            if (!VehicleEntityCollisionUtils.supports(vehicle, entity, VehicleDeckCarry.CONTACT)) return
        }
        if (entity is TurretWreckEntity) entity.supportByVehicle = true
        deck.record(entity)
    }

    /** Only actual penetration by a moving hull needs an extra correction. Never turn gravity
     * into horizontal slope drift, force a player pose, or write a predicted movement velocity. */
    private fun resolvePenetration(vehicle: VehicleEntity, entity: Entity): Boolean {
        repeat(4) {
            var deepest: Vector3d? = null
            var depthSq = 1e-14
            for (obb in vehicle.getOBBs()) {
                if (!VehicleObbSpace.isPoseBlocking(obb) || !OBB.getWorldAABB(obb).intersects(entity.boundingBox)) continue
                val mtv = OBB.computeObbAabbMtv(obb, entity.boundingBox) ?: continue
                val lengthSq = mtv.lengthSquared()
                if (lengthSq > depthSq && mtv.y <= 0.6 * Math.sqrt(lengthSq)) {
                    depthSq = lengthSq
                    deepest = mtv
                }
            }
            val mtv = deepest ?: return it > 0
            val correction = if (-mtv.y >= 0.6 * Math.sqrt(depthSq)) {
                Vec3(0.0, depthSq / -mtv.y, 0.0)
            } else {
                Vec3(-mtv.x, 0.0, -mtv.z).scale(depthSq / (mtv.x * mtv.x + mtv.z * mtv.z))
            }
            if (!VehicleDeckCarry.displace(vehicle, entity, correction)) return it > 0
        }
        return true
    }

    /** Retain the mass-based maximum, but only severe compression receives its full damage. */
    private fun applyCrushDamage(vehicle: VehicleEntity, entity: LivingEntity, damageScale: Double) {
        val damage = (vehicle.mass * CRUSH_DAMAGE_PER_MASS * damageScale).toFloat()
        if (damage <= 1.0e-6f || !damage.isFinite()) return
        entity.forceHurt(
            ModDamageTypes.causeVehicleCrushDamage(
                vehicle.level().registryAccess(),
                vehicle,
                vehicle.getFirstPassenger() ?: vehicle
            ),
            damage
        )
    }

    private fun isCrushingImpact(vehicle: VehicleEntity, target: LivingEntity): Boolean {
        val movement = vehicle.deltaMovement
        val speed = movement.length()
        if (speed <= 1.0e-6) return false

        val toTarget = vehicle.position().vectorTo(target.position())
        val heightAboveHead = vehicle.y - target.boundingBox.maxY
        val withinOverheadCone = heightAboveHead > 0.0 &&
                toTarget.x * toTarget.x + toTarget.z * toTarget.z <= heightAboveHead * heightAboveHead
        val divingDown = movement.y / speed <= -CRUSH_CONE_COS
        return (withinOverheadCone || divingDown) && movement.dot(toTarget) > 0.0
    }

    /**
     * Tests nearby entities for vehicle-crush collisions and applies damage and
     * impulse to entities that are struck.
     *
     * **Performance notes:**
     * - The previous implementation used `stream().filter(...).toList()`, which
     *   allocates a `SpinedNodeBuilder` intermediate buffer, a terminal array, and
     *   a wrapping list — all for a collection that is almost always empty or
     *   contains 1–3 elements.
     * - Replaced with an explicit `ArrayList` pre-sized to `getEntities` result
     *   count and an indexed loop, eliminating all stream-pipeline allocations.
     *
     * @param vehicle the vehicle performing the crush check
     */
    @JvmStatic
    fun crushEntities(vehicle: VehicleEntity) {
        if (vehicle.level().isClientSide) return
        if (!vehicle.canCrushEntities()) return
        if (vehicle.isRemoved) return

        val vec3 = vehicle.deltaMovement

        // Broad-phase: collect raw candidates from the level's entity sections.
        val candidates: List<Entity> = if (!vehicle.enableAABB()) {
            vehicle.level().getEntities(
                EntityTypeTest.forClass(Entity::class.java),
                vehicle.boundingBox
            ) { entity ->
                entity !== vehicle
                        && entity !== vehicle.getFirstPassenger()
                        && entity.vehicle == null
            }
        } else {
            vehicle.level().getEntities(
                EntityTypeTest.forClass(Entity::class.java),
                vehicle.boundingBox.move(vec3)
            ) { entity ->
                entity !== vehicle
                        && entity !== vehicle.getFirstPassenger()
                        && entity.vehicle == null
            }
        }

        if (candidates.isEmpty()) return

        // Narrow-phase filter: build result list without stream allocation.
        // Pre-size to candidate count — the real result is almost always smaller.
        val entities = ArrayList<Entity>(candidates.size)
        for (entity in candidates) {
            if (!entity.isAlive) continue
            // OBB 黑名单里的实体完全无视载具 OBB：既不被顶起/支撑，也不受 OBB 撞击与推挤。
            // AABB 载具仍走原有包围盒碰撞逻辑，不受此名单影响。
            if (!vehicle.enableAABB() && VehicleEntityCollisionUtils.ignoresVehicleObb(entity)) continue

            val type = ForgeRegistries.ENTITY_TYPES.getKey(entity.type)
            val inWhitelist = VehicleConfig.COLLISION_ENTITY_WHITELIST.get().contains(type.toString())

            val qualifies = entity is VehicleEntity
                    || entity is Boat
                    || entity is Minecart
                    || (entity is TurretWreckEntity && entity.tickCount > 5)
                    || (entity is LivingEntity && !(entity is Player && entity.isSpectator))
                    || inWhitelist

            if (!qualifies) continue

            // OBB-mode: additionally require the entity to be inside the OBB volume.
            if (!vehicle.enableAABB() && !vehicle.isInObb(entity, vec3)) continue
            if (!vehicle.enableAABB() && VehicleEntityCollisionUtils.supports(vehicle, entity, VehicleDeckCarry.CONTACT)) continue

            entities.add(entity)
        }

        if (entities.isEmpty()) return

        for (entity in entities) {
            // 撞击保护同时跳过普通撞击和俯冲碾压
            if (entity is LivingEntity && entity.hasEffect(ModMobEffects.STRIKE_PROTECTION.get())) continue

            val entitySize = entity.boundingBox.size
            val thisSize = vehicle.boundingBox.size
            val f: Double
            val f1: Double

            val v0 = VehicleDeckCarry.relativeImpact(vehicle, entity) ?: vec3.subtract(entity.deltaMovement)
            if (v0.angleTo(vehicle.position().vectorTo(entity.position())) > 90) continue

            if (vehicle.deltaMovement.lengthSqr() < 0.09) return

            if (entity is VehicleEntity) {
                f = Mth.clamp((entity.mass / vehicle.mass).toDouble(), 0.25, 4.0)
                f1 = Mth.clamp((vehicle.mass / entity.mass).toDouble(), 0.25, 4.0)
            } else {
                f = Mth.clamp(entitySize / thisSize, 0.25, 4.0)
                f1 = Mth.clamp(thisSize / entitySize, 0.25, 4.0)
            }

            val length = v0.length().toFloat()
            var velAdd = v0.normalize().scale(0.8 * length)

            if (length <= 0.3) continue

            vehicle.level().playSound(
                null, vehicle, ModSounds.VEHICLE_STRIKE.get(), vehicle.soundSource, 1f, 1f
            )

            if (entity is LivingEntity) {
                val registryAccess = vehicle.level().registryAccess()
                val attacker = vehicle.getFirstPassenger() ?: vehicle
                val source = if (isCrushingImpact(vehicle, entity)) {
                    ModDamageTypes.causeVehicleCrushDamage(registryAccess, vehicle, attacker)
                } else {
                    ModDamageTypes.causeVehicleStrikeDamage(registryAccess, vehicle, attacker)
                }
                entity.forceHurt(
                    source,
                    (f1 * 80 * (Mth.abs(length) - 0.3) * (Mth.abs(length) - 0.3)).toFloat()
                )
            } else {
                entity.hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        vehicle.level().registryAccess(), vehicle,
                        vehicle.getFirstPassenger() ?: vehicle
                    ),
                    (f1 * 60 * (Mth.abs(length) - 0.3) * (Mth.abs(length) - 0.3)).toFloat()
                )
            }

            if (entity !is TargetEntity) {
                vehicle.pushNew(-0.3f * f * velAdd.x, -0.3f * f * velAdd.y, -0.3f * f * velAdd.z)
            }

            if (entity is VehicleEntity) {
                vehicle.hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        vehicle.level().registryAccess(), entity,
                        entity.getFirstPassenger() ?: entity
                    ),
                    (f * 40 * (Mth.abs(length) - 0.3) * (Mth.abs(length) - 0.3)).toFloat()
                )

                if (!vehicle.enableAABB() && vehicle.isInObb(entity, Vec3.ZERO)) {
                    var thisPos = vehicle.position()
                    var otherPos = entity.position()

                    for (obb in vehicle.getOBBs()) {
                        if (!entity.enableAABB()) {
                            for (obb2 in entity.getOBBs()) {
                                if (OBB.isColliding(obb, obb2)) {
                                    thisPos = OBB.vector3dToVec3(obb.center)
                                    otherPos = OBB.vector3dToVec3(obb2.center)
                                }
                            }
                        } else {
                            if (OBB.isColliding(obb, entity.boundingBox)) {
                                thisPos = OBB.vector3dToVec3(obb.center)
                            }
                        }
                    }

                    val toVec = thisPos
                        .add(Vec3(1.0, 1.0, 1.0).scale((vehicle.getRandom().nextFloat() * 0.01f + 1f).toDouble()))
                        .vectorTo(otherPos)
                    velAdd = toVec.normalize().scale(
                        Math.max(thisPos.distanceTo(otherPos), 0.0) * 0.01
                    )
                    vehicle.pushNew(-f * velAdd.x, -f * velAdd.y, -f * velAdd.z)
                }

                val vec31 = vehicle.deltaMovement.normalize().scale(velAdd.length())
                entity.pushNew(f1 * vec31.x, f1 * vec31.y, f1 * vec31.z)
            } else {
                val vec31 = vehicle.deltaMovement.normalize().scale(velAdd.length())
                entity.push(f1 * vec31.x, f1 * vec31.y, f1 * vec31.z)
            }
        }
    }

    /**
     * 计算载具所有OBB的最小外接AABB（投影法，避免逐顶点计算）
     *
     * 世界坐标轴上的半长 = Σ(|localAxis_i · worldAxis| * extent_i)
     * 对于每个OBB，只需计算一次轴投影即可得到AABB范围，无需遍历8个顶点。
     *
     * 若载具启用了AABB模式则直接返回原版boundingBox。
     *
     * @param vehicle 载具
     * @return 所有OBB的组合外接AABB
     */
    @JvmStatic
    fun calculateCombinedAABBOptimized(vehicle: VehicleEntity): AABB {
        if (vehicle.enableAABB()) return vehicle.boundingBox
        return calculateCombinedAABB(vehicle.getOBBs()) ?: vehicle.boundingBox
    }

    /** 计算任意 OBB 集合的最小外接 AABB；集合为空时返回 null。 */
    @JvmStatic
    fun calculateCombinedAABB(obbList: Iterable<OBB>): AABB? {
        val min = Vector3d(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        val max = Vector3d(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        var any = false

        // Reuse a single TL axes buffer across the loop — no per-OBB allocation.
        val axes = OBB.AXES_A.get()

        for (obb in obbList) {
            any = true
            obb.getAxesInto(axes)           // zero-allocation fill
            val c = obb.center
            val e = obb.extents

            val halfX = Math.abs(axes[0].x) * e.x + Math.abs(axes[1].x) * e.y + Math.abs(axes[2].x) * e.z
            val halfY = Math.abs(axes[0].y) * e.x + Math.abs(axes[1].y) * e.y + Math.abs(axes[2].y) * e.z
            val halfZ = Math.abs(axes[0].z) * e.x + Math.abs(axes[1].z) * e.y + Math.abs(axes[2].z) * e.z

            if (c.x - halfX < min.x) min.x = c.x - halfX
            if (c.y - halfY < min.y) min.y = c.y - halfY
            if (c.z - halfZ < min.z) min.z = c.z - halfZ
            if (c.x + halfX > max.x) max.x = c.x + halfX
            if (c.y + halfY > max.y) max.y = c.y + halfY
            if (c.z + halfZ > max.z) max.z = c.z + halfZ
        }

        if (!any) return null
        return AABB(OBB.vector3dToVec3(min), OBB.vector3dToVec3(max))
    }

    /**
     * 根据条件来碰撞方块
     *
     * @param vehicle 载具
     */
    @JvmStatic
    fun collideBlocks(vehicle: VehicleEntity) {
        if (!VehicleConfig.COLLISION_DESTROY_SOFT_BLOCKS.get()
            && !VehicleConfig.COLLISION_DESTROY_NORMAL_BLOCKS.get()
            && !VehicleConfig.COLLISION_DESTROY_HARD_BLOCKS.get()
            && !VehicleConfig.COLLISION_DESTROY_BLOCKS_BEASTLY.get()
        ) return

        val collisionLevel = vehicle.computed().collisionLevel
        val limits = collisionLevel.powerLimits

        val power = vehicle.power
        val motion = vehicle.deltaMovement.horizontalDistance()

        val flags = booleanArrayOf(
            VehicleConfig.COLLISION_DESTROY_SOFT_BLOCKS.get() && collisionLevel.level >= 1,
            VehicleConfig.COLLISION_DESTROY_NORMAL_BLOCKS.get() && collisionLevel.level >= 2,
            VehicleConfig.COLLISION_DESTROY_HARD_BLOCKS.get() && collisionLevel.level >= 3,
            VehicleConfig.COLLISION_DESTROY_BLOCKS_BEASTLY.get() && collisionLevel.level >= 4
        )

        var i = 0
        while (i < flags.size && i < limits.size) {
            val limit = limits[i]
            flags[i] =
                flags[i] and if (limit.equals) power >= limit.power || motion >= limit.motion else power > limit.power || motion > limit.motion
            i++
        }

        if (!vehicle.enableAABB()) {
            val aabb = vehicle.boundingBox.inflate(0.25, 0.0, 0.25).move(vehicle.deltaMovement)
                .move(0.0, 0.5, 0.0)
            BlockPos.betweenClosedStream(aabb).forEach { pos ->
                val state = vehicle.level().getBlockState(pos)
                if (vehicle.isInObb(pos, vehicle.deltaMovement)) {
                    if ((flags[0] && state.`is`(ModTags.Blocks.SOFT_COLLISION)) ||
                        (flags[1] && state.`is`(ModTags.Blocks.NORMAL_COLLISION)) ||
                        (flags[2] && state.`is`(ModTags.Blocks.HARD_COLLISION)) ||
                        (flags[3] && (state.block.defaultDestroyTime() > 0 || state.block
                            .defaultDestroyTime() <= 4))
                    ) {
                        vehicle.level().destroyBlock(pos, true)
                    }
                }
            }
        }

        val aabb = vehicle.boundingBox.inflate(0.25, 0.0, 0.25).move(vehicle.deltaMovement).move(0.0, 0.5, 0.0)
        BlockPos.betweenClosedStream(aabb).forEach { pos ->
            val state = vehicle.level().getBlockState(pos)
            if ((flags[0] && state.`is`(ModTags.Blocks.SOFT_COLLISION)) ||
                (flags[1] && state.`is`(ModTags.Blocks.NORMAL_COLLISION)) ||
                (flags[2] && state.`is`(ModTags.Blocks.HARD_COLLISION)) ||
                (flags[3] && (state.block.defaultDestroyTime() > 0 || state.block
                    .defaultDestroyTime() <= 4))
            ) {
                vehicle.level().destroyBlock(pos, true)
            }
        }
    }

    /**
     * Decelerates the vehicle when driving over dragon teeth obstacles.
     *
     * @param vehicle the vehicle entity
     */
    @JvmStatic
    fun handleVehicleMoveOnDragonTeeth(vehicle: VehicleEntity) {
        if (!vehicle.onGround()) return

        val aabb = vehicle.boundingBox
        val y = aabb.minY - 0.01
        val level = vehicle.level()

        // Sample center + 4 corners of the bottom face — O(5) block lookups
        val pos = BlockPos.MutableBlockPos()
        val checkX = doubleArrayOf(vehicle.x, aabb.minX, aabb.maxX, aabb.minX, aabb.maxX)
        val checkZ = doubleArrayOf(vehicle.z, aabb.minZ, aabb.minZ, aabb.maxZ, aabb.maxZ)
        for (i in checkX.indices) {
            pos.set(Mth.floor(checkX[i]), Mth.floor(y), Mth.floor(checkZ[i]))
            if (level.getBlockState(pos).`is`(ModBlocks.DRAGON_TEETH.get())) {
                vehicle.power *= 0.8f
                vehicle.setDeltaMovement(vehicle.deltaMovement.multiply(-0.1, 0.0, -0.1))
                return
            }
        }
    }

    @JvmStatic
    fun bounceHorizontal(vehicle: VehicleEntity, direction: Direction) {
        when (direction.axis) {
            Direction.Axis.X -> vehicle.setDeltaMovement(vehicle.deltaMovement.multiply(0.8, 0.99, 0.99))
            Direction.Axis.Z -> vehicle.setDeltaMovement(vehicle.deltaMovement.multiply(0.99, 0.99, 0.8))
            else -> {}
        }
    }

    @JvmStatic
    fun bounceVertical(vehicle: VehicleEntity, direction: Direction) {
        if (!vehicle.level().isClientSide) {
            vehicle.level().playSound(null, vehicle, ModSounds.VEHICLE_STRIKE.get(), vehicle.soundSource, 1f, 1f)
        }
        vehicle.collisionCoolDown = 4
        vehicle.crash = true
        if (direction.axis === Direction.Axis.Y) {
            vehicle.setDeltaMovement(vehicle.deltaMovement.multiply(0.9, -0.8, 0.9))
        }
    }

    fun getHeightAboveGround(vehicle: VehicleEntity): Double {
        val level = vehicle.level()
        val chunkX = vehicle.blockX shr 4
        val chunkZ = vehicle.blockZ shr 4
        if (!level.hasChunk(chunkX, chunkZ)) return Double.MAX_VALUE
        val groundY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, vehicle.blockX, vehicle.blockZ).toDouble()
        return max(0.0, vehicle.y - groundY)
    }

    @JvmStatic
    fun towedTick(vehicle: VehicleEntity) {
        if (vehicle.towedByUUID.isBlank()) return

        val tower = vehicle.towedByEntity

        if (tower == null) {
            vehicle.clearTowingInfo()
            return
        }

        val dist = vehicle.distanceTo(tower)
        val longestSide = calculateLongestSide(vehicle)
        val towerLongestSide = calculateLongestSide(tower)

        val minDist = max(
            VehicleConfig.TOW_PULL_DISTANCE.get().toDouble(),
            longestSide + towerLongestSide + 4.0
        )
        val maxDist = VehicleConfig.TOW_BREAK_DISTANCE.get().toDouble()

        if (dist > maxDist && maxDist > 0) {
            vehicle.clearTowingInfo()
            return
        }

        if (dist <= minDist) return

        val overshoot = dist - minDist
        val dir = vehicle.position().subtract(tower.position()).normalize()
        // 使用双方的相对速度，使阻尼更准确
        val relVelAlong = vehicle.deltaMovement.subtract(tower.deltaMovement).dot(dir)

        val k = 0.2  // 钢索刚性
        val d = 0.01 // 阻尼
        val ropeForce = -k * overshoot - d * relVelAlong

        val towerFactor = tower.computed().towForceFactor.toDouble().coerceAtLeast(0.0)
        val towedMass = vehicle.mass.toDouble().coerceAtLeast(0.01)
        val towerMass = tower.mass.toDouble().coerceAtLeast(0.01)

        val towForce = towerMass * towerFactor * ropeForce / 6.0

        val maxDeltaV = max(2.0, tower.deltaMovement.length())
        val towedScalar = (towForce / towedMass).coerceIn(-maxDeltaV, maxDeltaV)
        val towerScalar = (-ropeForce / towerMass).coerceIn(-maxDeltaV, maxDeltaV)

        var towerDir = dir.scale(towedScalar)

        vehicle.deltaMovement = vehicle.deltaMovement.add(towerDir)
        tower.deltaMovement = tower.deltaMovement.add(dir.scale(towerScalar))

        if (!vehicle.computed().forwardTowed) towerDir = towerDir.scale(-1.0)

        val diffY = Mth.wrapDegrees(
            -VehicleVecUtils.getYRotFromVector(towerDir) + VehicleVecUtils.getYRotFromVector(
                vehicle.getViewVector(1f)
            )
        ).toFloat()
        vehicle.yRot += 0.05f * diffY
    }

    @JvmStatic
    fun towingTick(vehicle: VehicleEntity) {
        if (!vehicle.isTowingAny()) return

        val maxDist = VehicleConfig.TOW_BREAK_DISTANCE.get().toDouble()
        val thisLongestSide = calculateLongestSide(vehicle)

        for (uuid in vehicle.towingUUIDs.toList()) {
            val towed = EntityFindUtil.findEntity(vehicle.level(), uuid)
            if (towed == null) {
                val filtered = vehicle.towingUUIDs.filter { it != uuid }
                vehicle.towingUUIDs = filtered.toMutableList()
                continue
            }
            // 载具对载具的牵引由被牵引载具的towedTick处理
            if (towed is VehicleEntity) continue

            val dist = vehicle.distanceTo(towed)
            val bb = towed.boundingBox
            val longestSide = maxOf(bb.xsize, bb.ysize, bb.zsize)

            val minDist = max(
                VehicleConfig.TOW_PULL_DISTANCE.get().toDouble(),
                longestSide + thisLongestSide + 1.0
            )

            if (dist > maxDist && maxDist > 0) {
                val filtered = vehicle.towingUUIDs.filter { it != uuid }
                vehicle.towingUUIDs = filtered.toMutableList()
                towed.persistentData.remove("TowedByUUID")
                continue
            }

            if (dist <= minDist) continue

            val overshoot = dist - minDist
            val dir = vehicle.position().subtract(towed.position()).reverse().normalize()
            val relVelAlong = towed.deltaMovement.subtract(vehicle.deltaMovement).dot(dir)

            val k = 0.2  // 钢索刚性
            val d = 0.01 // 阻尼
            val ropeForce = -k * overshoot - d * relVelAlong

            val maxDeltaV = max(2.0, vehicle.deltaMovement.length())
            val pullForce = dir.scale((ropeForce / 6.0).coerceIn(-maxDeltaV, maxDeltaV))

            towed.fallDistance = 0f
            val diffY = Mth.wrapDegrees(
                -VehicleVecUtils.getYRotFromVector(pullForce) + VehicleVecUtils.getYRotFromVector(
                    towed.getViewVector(1f)
                )
            ).toFloat()

            if (towed is Player && towed.level().isClientSide) {
                towed.deltaMovement = towed.deltaMovement.add(pullForce)
                towed.yRot += 0.05f * diffY
            } else {
                towed.deltaMovement = towed.deltaMovement.add(pullForce)
                towed.yRot += 0.05f * diffY
            }
        }
    }

    @JvmStatic
    fun calculateLongestSide(entity: Entity): Double {
        val bb = entity.boundingBox
        return maxOf(bb.xsize, bb.ysize, bb.zsize)
    }

    /**
     * Performs a cheap, exact broad-phase rejection test to determine whether a
     * vehicle's collision search volume can possibly contain any world block
     * collision geometry.
     * <p>
     * Instead of decomposing every block's [net.minecraft.world.phys.shapes.VoxelShape]
     * inside the search box (which is what [net.minecraft.world.level.Level.getBlockCollisions]
     * does internally, and is the single most expensive operation observed in profiling —
     * see {@code BlockCollisions#computeNext} / {@code BlockStateBase#getCollisionShape}),
     * this method only performs O(1) [net.minecraft.world.level.levelgen.Heightmap] look-ups
     * per horizontal column covered by the box.
     * <p>
     * The check is <b>exact, not heuristic</b>: {@link Heightmap.Types#MOTION_BLOCKING}
     * stores the Y of the topmost motion-blocking block per column, so if the search box's
     * minimum Y is strictly above that value for every column it covers, there is
     * provably no colliding block inside the box for those columns.
     * <p>
     * If any covered chunk is not loaded, the method conservatively returns {@code false}
     * (i.e. "cannot guarantee airborne") so that the caller falls back to the normal,
     * fully-correct collision query.
     *
     * @param level the level the vehicle resides in.
     * @param box   the world-space search box that would otherwise be passed to
     *              {@link net.minecraft.world.level.Level#getBlockCollisions}.
     * @return {@code true} if it is guaranteed that no block collision shape can be
     *         present inside [box]; {@code false} otherwise (caller must run the full query).
     */
    private fun isSearchBoxProvablyAirborne(level: Level, box: AABB): Boolean {
        val minBlockX = Mth.floor(box.minX)
        val maxBlockX = Mth.floor(box.maxX)
        val minBlockZ = Mth.floor(box.minZ)
        val maxBlockZ = Mth.floor(box.maxZ)
        val thresholdY = box.minY

        // Cap the column scan so pathologically large vehicles never turn this
        // "fast path" into a slow path; falling back to the normal query is always safe.
        val columnCount = (maxBlockX - minBlockX + 1).toLong() * (maxBlockZ - minBlockZ + 1).toLong()
        if (columnCount > MAX_HEIGHTMAP_PROBE_COLUMNS) return false

        var x = minBlockX
        while (x <= maxBlockX) {
            var z = minBlockZ
            while (z <= maxBlockZ) {
                if (!level.hasChunk(x shr 4, z shr 4)) return false
                // MOTION_BLOCKING height is the Y of the first air block above the
                // topmost blocking block, so any solid collision geometry in this
                // column is strictly below this value.
                val topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z)
                if (topY >= thresholdY) return false
                z++
            }
            x++
        }
        return true
    }
}
