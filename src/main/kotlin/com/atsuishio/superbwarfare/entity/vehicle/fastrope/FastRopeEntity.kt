package com.atsuishio.superbwarfare.entity.vehicle.fastrope

import com.atsuishio.superbwarfare.config.server.VehicleConfig
import com.atsuishio.superbwarfare.entity.getValue
import com.atsuishio.superbwarfare.entity.setValue
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.network.message.send.FastRopeMessage
import com.atsuishio.superbwarfare.network.message.send.RopeAction
import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientGamePacketListener
import net.minecraft.network.syncher.EntityDataSerializers
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraftforge.network.NetworkHooks
import kotlin.math.*

private fun tip(player: LivingEntity?, key: String, vararg args: Any) {
    (player as? ServerPlayer)?.displayClientMessage(
        Component.translatable("tips.superbwarfare.fast_rope.$key", *args),
        true
    )
}

// 每根绳只跟踪一个实体，上绳前跟随出口，上绳后跟随乘客脚底
open class FastRopeEntity(type: EntityType<out FastRopeEntity>, level: Level) : Entity(type, level) {
    companion object {
        private val maxLength get() = VehicleConfig.FAST_ROPE_MAX_HEIGHT.get().toDouble()

        private fun blocked(player: LivingEntity) =
            tip(player, "blocked", VehicleConfig.getFastRopeMinHeight(), VehicleConfig.FAST_ROPE_MAX_HEIGHT.get())

        private val SOURCE = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.INT)
        private val SEAT = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.INT)
        private val OWNER = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.INT)
        private val BONE = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.STRING)
        private val LENGTH = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.FLOAT)
        private val STATE = SynchedEntityData.defineId(FastRopeEntity::class.java, EntityDataSerializers.INT)

        internal fun ropes(source: VehicleEntity) = source.level().getEntitiesOfClass(
            FastRopeEntity::class.java, source.boundingBox.inflate(16.0).expandTowards(0.0, -maxLength, 0.0)
        ) { it.source === source }

        internal fun owned(player: LivingEntity, source: VehicleEntity) =
            ropes(source).firstOrNull { it.ownerId == player.id && it.getPhase() != Phase.SLIDING }

        internal fun handle(player: ServerPlayer, msg: FastRopeMessage) {
            val vehicle = player.vehicle
            if (msg.action == RopeAction.RELEASE) {
                if (vehicle is FastRopeEntity && vehicle.id == msg.ropeId && vehicle.ownerId == player.id)
                    vehicle.finish(player, false)
                return
            }
            if (vehicle !is VehicleEntity || vehicle.id != msg.vehicleId || !player.isAlive ||
                player.isSpectator || player.abilities.flying || player.isFallFlying
            ) return
            val seat = vehicle.getSeatIndex(player)
            if (seat < 0 || seat != msg.seat) return
            val current = owned(player, vehicle)
            if (msg.action != RopeAction.DEPLOY) {
                if (current == null || current.id != msg.ropeId || current.seat != seat) return
                if (msg.action == RopeAction.RETRACT) current.retract(player)
                else if (current.getPhase() == Phase.READY) current.board(player, vehicle)
                return
            }
            if (current != null) return
            deploy(player, vehicle, seat)
        }

        internal fun deploy(rider: LivingEntity, vehicle: VehicleEntity, seat: Int): Deployment {
            if (vehicle.level().isClientSide || !rider.isAlive || rider.vehicle !== vehicle || rider.isSpectator ||
                seat < 0 || vehicle.getSeatIndex(rider) != seat
            ) return Deployment.REJECTED
            fun reject(reason: String): Deployment {
                if (reason == "blocked") blocked(rider) else tip(rider, reason)
                return if (reason == "busy") Deployment.BUSY else Deployment.REJECTED
            }

            val bone = vehicle.getFastRopeBone(seat) ?: return reject("disabled")
            val point = vehicle.getFastRopeAnchor(bone) ?: return reject("blocked")
            if (!vehicle.isStableForFastRope()) return reject("blocked")
            val active = ropes(vehicle)
            if (active.size >= 4 || active.any {
                    val clearance =
                        max(0.9, (rider.bbWidth + (it.level().getEntity(it.ownerId)?.bbWidth ?: 0.6f)) / 2.0 + 0.1)
                    it.ownerId == rider.id || it.bone == bone ||
                            (vehicle.getFastRopeAnchor(it.bone)?.subtract(point)?.horizontalDistance()
                                ?: 0.0) < clearance
                }) return reject("busy")
            val depth = FastRopePath.floor(rider, vehicle, point, maxLength)
            if (depth == null || depth < VehicleConfig.getFastRopeMinHeight()) return reject("blocked")
            val rope = vehicle.createFastRope(rider, seat) ?: return Deployment.REJECTED
            rope.sourceId = vehicle.id
            rope.ownerId = rider.id
            rope.bone = bone
            rope.seat = seat
            rope.target = depth
            rope.lastAnchor = point
            rope.setPos(point)
            if (!vehicle.level().addFreshEntity(rope)) return Deployment.REJECTED
            tip(rider, "deploying")
            rope.sound()
            return Deployment.STARTED
        }
    }

    internal enum class Deployment { STARTED, BUSY, REJECTED }

    enum class Phase { LOWERING, READY, SLIDING, RETRACTING }

    init {
        noPhysics = true
    }

    override fun defineSynchedData() {
        entityData.define(SOURCE, -1)
        entityData.define(SEAT, -1)
        entityData.define(OWNER, -1)
        entityData.define(BONE, "")
        entityData.define(LENGTH, 0f)
        entityData.define(STATE, 0)
    }

    open var sourceId: Int by SOURCE
        protected set
    open var ownerId: Int by OWNER
        protected set
    open var bone: String by BONE
        protected set
    open var length: Float by LENGTH
        protected set
    open var state: Int by STATE
    val source get() = level().getEntity(sourceId) as? VehicleEntity
    open fun getPhase() = Phase.entries[state]
    open var seat: Int by SEAT
        protected set
    private var target = 0.0
    private var lastAnchor = Vec3.ZERO
    private var ropeDepth = 0.0
    private var speed = 0.0
    private var motion = Vec3.ZERO
    private var readyUntil = 0
    private var ending = false
    var previousLength = 0f
        private set
    var swing: Vec3 = Vec3.ZERO
        private set
    var previousSwing: Vec3 = Vec3.ZERO
        private set
    private var networkTarget: Vec3? = null
    private var interpolationTicks = 0
    private var anchorVelocity = Vec3.ZERO
    private var swingVelocity = Vec3.ZERO

    // 位置包可能在同一帧到达多次，只保存最新目标，在乘客 rideTick 前移动一次
    override fun lerpTo(x: Double, y: Double, z: Double, yaw: Float, pitch: Float, steps: Int, teleport: Boolean) {
        if (!level().isClientSide || !isVehicle || teleport || distanceToSqr(x, y, z) > 9.0) {
            networkTarget = null
            super.lerpTo(x, y, z, yaw, pitch, steps, teleport)
            return
        }
        networkTarget = Vec3(x, y, z)
        interpolationTicks = 2
    }

    protected open fun interpolatePosition() {
        val goal = networkTarget ?: return
        if (!isVehicle || interpolationTicks <= 1) {
            setPos(goal)
            networkTarget = null
        } else {
            setPos(position().lerp(goal, 1.0 / interpolationTicks))
            interpolationTicks--
        }
    }

    override fun getAddEntityPacket(): Packet<ClientGamePacketListener> = NetworkHooks.getEntitySpawningPacket(this)
    override fun readAdditionalSaveData(tag: CompoundTag) {}
    override fun addAdditionalSaveData(tag: CompoundTag) {}
    override fun shouldRiderSit() = false
    override fun canAddPassenger(passenger: Entity) = passengers.isEmpty() && passenger.id == ownerId
    override fun getDismountLocationForPassenger(passenger: LivingEntity): Vec3 = position()
    override fun positionRider(passenger: Entity, callback: MoveFunction) {
        if (!hasPassenger(passenger)) return
        callback.accept(passenger, x, y, z)
        if (getPhase() == Phase.SLIDING) {
            passenger.resetFallDistance()
            // 生物由挂绳实体定位，避免 AI 在下一次移动中沿用下降速度
            passenger.deltaMovement = when {
                passenger !is Player -> Vec3.ZERO
                level().isClientSide -> position().subtract(xo, yo, zo)
                else -> motion
            }
        }
    }

    override fun getBoundingBoxForCulling(): AABB = boundingBox.inflate(2.5, length.toDouble() + 1, 2.5)
    override fun shouldRenderAtSqrDistance(distance: Double) = distance < (96.0 + length).pow(2)

    protected open fun sound() = level().playSound(
        null, blockPosition(), SoundEvents.LEASH_KNOT_PLACE,
        SoundSource.PLAYERS, 0.55f, 0.9f
    )

    protected open fun board(rider: LivingEntity, vehicle: VehicleEntity) {
        val point = vehicle.getFastRopeAnchor(bone)
        val depth = point?.let { FastRopePath.floor(rider, vehicle, it, maxLength) }
        if (point == null || vehicle.getFastRopeBone(seat) != bone || !vehicle.isStableForFastRope() ||
            depth == null || depth < VehicleConfig.getFastRopeMinHeight()
        ) {
            retract(rider)
            return
        }
        // 飞行中地面可能在就绪到上绳之间降低，绳长不足时继续放绳。
        if (depth > length + 2.0) {
            target = depth
            state = Phase.LOWERING.ordinal
            return
        }
        length = depth.toFloat()
        setPos(point)
        // Forge 可单独否决离座，必须在换乘前确认乘客已离开原座
        vehicle.ropeExit = rider to point
        try {
            rider.stopRiding()
        } finally {
            vehicle.ropeExit = null
        }
        if (rider.isPassenger || !rider.isAlive || rider.level() !== level() ||
            rider.distanceToSqr(point) >= 1 || !rider.startRiding(this, true)
        ) {
            if (rider.isAlive && !rider.isPassenger && rider.level() === level() && rider.distanceToSqr(point) < 1 &&
                !vehicle.boardSeat(rider, seat)
            ) {
                FastRopePath.floor(rider, vehicle, point, maxLength)?.let {
                    rider.teleportTo(point.x, point.y - it, point.z)
                }
            }
            retract(rider)
            return
        }
        state = Phase.SLIDING.ordinal
        target = depth
        ropeDepth = 0.0
        lastAnchor = point
        rider.resetFallDistance()
        rider.setJumping(false)
        rider.deltaMovement = Vec3.ZERO
        sound()
    }

    protected open fun retract(rider: LivingEntity?) {
        if (getPhase() == Phase.RETRACTING) return
        state = Phase.RETRACTING.ordinal
        tip(rider, "retracting")
        sound()
    }

    protected open fun finish(rider: LivingEntity, landed: Boolean) {
        if (ending || rider.vehicle !== this) return
        ending = true
        rider.resetFallDistance()
        if (landed) rider.deltaMovement = Vec3.ZERO
        try {
            rider.stopRiding()
        } finally {
            ending = false
        }
        if (rider.vehicle === this) return
        if (rider.isAlive && !rider.isPassenger && rider.level() === level() && rider.distanceToSqr(position()) < 1) {
            rider.resetFallDistance()
            rider.setOnGround(landed)
            if (rider is ServerPlayer) rider.connection.teleport(x, y, z, rider.yRot, rider.xRot)
            rider.deltaMovement = if (landed) Vec3.ZERO else motion
            rider.hurtMarked = true
        }
        retract(rider)
    }

    override fun tick() {
        super.tick()
        val vehicle = source
        val anchor = vehicle?.getFastRopeAnchor(bone)
        if (level().isClientSide) {
            interpolatePosition()
            if (anchor != null) animate(anchor)
            if (isVehicle) firstPassenger?.fallDistance = 0f
            return
        }
        val rider = level().getEntity(ownerId) as? LivingEntity
        // 仅阻断传送级的挂点跳变，正常飞行的位移由碰撞检查处理。
        if (vehicle == null || !vehicle.isAlive || anchor == null || anchor.distanceToSqr(lastAnchor) > 16.0 * 16.0) {
            if (rider?.vehicle === this) finish(rider, false)
            if (!isVehicle) discard()
            return
        }
        val moved = anchor != lastAnchor
        lastAnchor = anchor
        if (getPhase() == Phase.SLIDING) {
            if (rider == null || !rider.isAlive || rider.vehicle !== this) retract(null)
            else slide(rider, vehicle, anchor)
            return
        }
        setPos(anchor)
        if (getPhase() == Phase.RETRACTING) {
            if (tickCount % 40 == 0 && rider?.vehicle === vehicle) tip(rider, "retracting")
            length = max(0f, length - 3f)
            if (length == 0f) discard()
            return
        }
        if (rider == null || !rider.isAlive || rider.vehicle !== vehicle || vehicle.getSeatIndex(rider) != seat ||
            vehicle.getFastRopeBone(seat) != bone || !vehicle.isStableForFastRope() || tickCount >= 300 + ceil(maxLength / 2).toInt()
        ) {
            retract(rider?.takeIf { it.vehicle === vehicle })
            return
        }
        if (moved || tickCount % 4 == 0) {
            val distance = FastRopePath.floor(rider, vehicle, anchor, maxLength)
            if (distance == null || distance < VehicleConfig.getFastRopeMinHeight()) return retract(rider)
            target = distance
        }
        length = min(target.toFloat(), length + 2f)
        if (length + FastRopePath.EPS < target) {
            if (getPhase() == Phase.READY || tickCount % 40 == 0) tip(rider, "deploying")
            state = Phase.LOWERING.ordinal
        } else {
            if (rider !is Player) {
                board(rider, vehicle)
                return
            }
            if (readyUntil == 0) readyUntil = tickCount + 300
            if (tickCount >= readyUntil) return retract(rider)
            if (getPhase() != Phase.READY || tickCount % 40 == 0) tip(rider, "ready", target.roundToInt())
            state = Phase.READY.ordinal
        }
    }

    protected open fun nextSlideSpeed(current: Double, distance: Double): Double =
        minOf(current + 0.055, 0.42, sqrt(0.13 * max(distance, 0.02)))

    protected open fun slide(rider: LivingEntity, vehicle: VehicleEntity, anchor: Vec3) {
        // 从新挂点测量，绳上的相对位置不受载具平移、转向或升降影响。
        val ground = FastRopePath.floor(rider, vehicle, anchor, maxLength)
        if (ground == null && rider !is Player) return finish(rider, false)
        // 飞过悬崖时玩家可以留在绳尾，不能把绳尾当作落地。
        val limit = ground ?: maxLength
        val gap = (limit - ropeDepth).coerceAtLeast(0.0)
        // 原版骑乘输入已同步至服务端。潜行优先，松开后从静止重新加速。
        speed = when {
            rider is Player && rider.isShiftKeyDown -> 0.0
            rider is Player && (rider.jumping || rider.zza > 0.01f) -> -0.2
            else -> nextSlideSpeed(max(0.0, speed), gap).coerceIn(0.0, 0.42)
        }
        val depth = (ropeDepth + speed).coerceIn(0.0, limit)
        val next = anchor.subtract(0.0, depth, 0.0)
        val step = next.subtract(position())
        val sweep = FastRopePath.box(rider, position()).expandTowards(step).deflate(FastRopePath.EPS)
        if (!level().hasChunksAt(
                BlockPos.containing(sweep.minX, sweep.minY, sweep.minZ),
                BlockPos.containing(sweep.maxX, sweep.maxY, sweep.maxZ)
            ) ||
            !level().worldBorder.isWithinBounds(sweep) || level().getBlockCollisions(rider, sweep).iterator()
                .hasNext() ||
            level().containsAnyLiquid(sweep) || FastRopePath.blocked(vehicle, sweep, FastRopePath.box(rider, next))
        )
            return finish(rider, false)
        val travel = abs(depth - ropeDepth)
        ropeDepth = depth
        motion = step
        setPos(next)
        positionRider(rider)
        resetFallDistance()
        if (abs(limit - length) > 0.03) length = limit.toFloat()
        if (ground != null && depth >= ground) {
            finish(rider, true)
        } else if (travel > FastRopePath.EPS && tickCount % 6 == 0) {
            level().playSound(
                null, blockPosition(), SoundEvents.WOOL_STEP, SoundSource.PLAYERS,
                0.28f, 0.7f + travel.toFloat()
            )
        }
    }

    protected open fun animate(anchor: Vec3) {
        previousLength = if (tickCount == 1) length else previousLength + (length - previousLength) * 0.65f
        previousSwing = swing
        val velocity = anchor.subtract(lastAnchor).multiply(1.0, 0.0, 1.0)
        lastAnchor = anchor
        if (tickCount == 1 || velocity.lengthSqr() > 2.25) {
            anchorVelocity = Vec3.ZERO
            swingVelocity = Vec3.ZERO
            swing = Vec3.ZERO
            return
        }
        val acceleration = velocity.subtract(anchorVelocity)
        anchorVelocity = velocity
        swingVelocity = swingVelocity.subtract(swing.scale(0.075))
            .subtract(acceleration.scale(0.55 * min(1.0, 0.15 / max(FastRopePath.EPS, acceleration.length()))))
            .scale(0.86)
        val next = swing.add(swingVelocity)
        swing = next.scale(min(1.0, min(0.65, length * 0.045) / max(next.length(), FastRopePath.EPS)))
    }
}
