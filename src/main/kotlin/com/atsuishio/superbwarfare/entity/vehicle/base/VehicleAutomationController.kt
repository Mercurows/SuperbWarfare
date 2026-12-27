package com.atsuishio.superbwarfare.entity.vehicle.base

import com.atsuishio.superbwarfare.data.gun.GunProp
import com.atsuishio.superbwarfare.data.gun.melee.ProjectileMarker
import com.atsuishio.superbwarfare.data.gun.melee.normalizeProjectileMarker
import com.atsuishio.superbwarfare.entity.vehicle.ai.TowerAI
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.CompiledTargeting
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingCompileException
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingCompiler
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingConfig
import com.atsuishio.superbwarfare.item.container.ContainerBlockItem
import com.atsuishio.superbwarfare.item.misc.TurretConfiguratorItem
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag
import com.atsuishio.superbwarfare.serialization.encodeToCompoundTag
import com.atsuishio.superbwarfare.tools.RangeTool.calculateFiringSolution
import com.atsuishio.superbwarfare.tools.VectorTool.calculateAngle
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import org.joml.Math
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.tools.OBB
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleAutomationBinding
import java.util.UUID

internal fun automationDirection(vector: Vec3): Vec3? {
    val length = vector.length()
    return if (length.isFinite() && length >= 1e-4) vector.scale(1.0 / length) else null
}

/** Ownership is vehicle-wide. Interactive turrets have their own switch and rule set. */
class VehicleAutomationController internal constructor(
    private val vehicle: VehicleEntity,
    private val definition: DefaultVehicleData,
    bindings: List<VehicleAutomationBinding>,
) {
    private val config = requireNotNull(definition.automation)
    val allowRadar get() = config.allowRadar
    val allowConfigurator get() = config.allowConfigurator
    private val interactive = definition.obb.filter { it.part == OBB.Part.INTERACTIVE }.mapNotNull { it.turretId }.toSet()
    private val scopes = bindings.groupBy { if (it.turret in interactive) it.turret else "" }
        .mapValues { (id, members) -> Scope(id, members) }
    private val channels = bindings.map { Channel(it, scopes.getValue(if (it.turret in interactive) it.turret else "")) }
    private val state get() = vehicle.entityData.get(VehicleEntity.AUTOMATION_STATE)
    val active get() = scopes.values.any { it.active }
    fun scope(id: String) = scopes[id]
    fun targetingFor(turret: String) = scopes[if (turret in interactive) turret else ""]?.targeting

    fun interactionScope(player: Player): Scope? {
        if (interactive.isEmpty()) return scopes[""]
        val eye = player.getEyePosition(1f)
        val start = OBB.vec3ToVector3d(eye)
        val end = OBB.vec3ToVector3d(eye.add(player.getViewVector(1f).scale(player.entityInteractionRange())))
        val hit = AutomationHit.closest(vehicle.getOBBs(), start, end) ?: return null
        return if (hit.part == OBB.Part.INTERACTIVE && !hit.turretId.isNullOrBlank()) scopes[hit.turretId]
        else scopes[""]
    }
    val ownerUUID: UUID? get() = state.takeIf { it.hasUUID("Owner") }?.getUUID("Owner")
    val owner: Player? get() = ownerUUID?.let { vehicle.level().getPlayerByUUID(it) }

    internal fun save(): CompoundTag = state.copy().also { tag ->
        scopes[""]?.let { it.writeTargetingTag(tag) }
        val rules = CompoundTag()
        for ((id, scope) in scopes) {
            if (id.isEmpty()) continue
            val entry = CompoundTag()
            scope.writeTargetingTag(entry)
            if (!entry.isEmpty) rules.put(id, entry)
        }
        if (!rules.isEmpty) tag.put("TurretRules", rules)
        val charges = CompoundTag()
        for (channel in channels) if (channel.chargeProgress > 0f) {
            charges.putFloat(channel.binding.id, channel.chargeProgress)
        }
        if (!charges.isEmpty) tag.put("Charges", charges)
    }

    internal fun load(tag: CompoundTag) {
        val synced = CompoundTag()
        val switches = CompoundTag()
        val rules = tag.getCompound("TurretRules")
        for ((id, scope) in scopes) {
            val local = id.isNotEmpty() && tag.getCompound("TurretActive").contains(id)
            val enabled = when {
                local -> tag.getCompound("TurretActive").getBoolean(id)
                tag.contains("Active") -> tag.getBoolean("Active")
                else -> config.defaultActive
            }
            if (id.isEmpty()) synced.putBoolean("Active", enabled) else switches.putBoolean(id, enabled)
            // A previously shared rule is inherited only when first splitting into separate turrets.
            val source = if (local) rules.getCompound(id) else tag
            if (source.contains(TARGETING_CONFIG_KEY, Tag.TAG_COMPOUND.toInt())) {
                scope.readTargetingTag(source.getCompound(TARGETING_CONFIG_KEY))
            }
        }
        if (!switches.isEmpty) synced.put("TurretActive", switches)
        if (tag.hasUUID("Owner")) synced.putUUID("Owner", tag.getUUID("Owner"))
        vehicle.entityData.set(VehicleEntity.AUTOMATION_STATE, synced)
        val charges = tag.getCompound("Charges")
        for (channel in channels) {
            val value = charges.getFloat(channel.binding.id)
            channel.chargeProgress = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        }
    }

    inner class Scope internal constructor(val id: String, val bindings: List<VehicleAutomationBinding>) {
        val active: Boolean get() {
            val flags = if (id.isEmpty()) state else state.getCompound("TurretActive")
            val key = id.ifEmpty { "Active" }
            return if (flags.contains(key)) flags.getBoolean(key) else config.defaultActive
        }

        internal fun toggle(player: ServerPlayer) {
            val next = state.copy()
            next.putUUID("Owner", player.uuid)
            if (id.isEmpty()) next.putBoolean("Active", !active) else {
                val flags = next.getCompound("TurretActive")
                flags.putBoolean(id, !active)
                next.put("TurretActive", flags)
            }
            vehicle.entityData.set(VehicleEntity.AUTOMATION_STATE, next)
            for (channel in channels) if (channel.scope === this) channel.tracker.clearTarget()
        }
        private var targetingConfigValue: TargetingConfig = TargetingConfig.defaults()

        private var compiledTargeting: CompiledTargeting? = null

        private var targetingRawTag: CompoundTag? = null

        private var targetingUnavailable = false

        private var targetingInitialized = false

        val targetingConfig: TargetingConfig
            get() = this.targetingConfigValue

        val targeting: CompiledTargeting?
            get() = this.compiledTargeting

        val isTargetingAvailable: Boolean
            get() = this.compiledTargeting != null

        val isTargetingUnavailable: Boolean
            get() = this.targetingUnavailable

        fun ensureTargetingReady() {
            if (this.targetingInitialized) return
            this.targetingInitialized = true
            if (this.compiledTargeting == null) {
                this.compiledTargeting = TargetingCompiler.compileOrDefault(this.targetingConfigValue)
            }
        }

        fun applyTargeting(config: TargetingConfig): Boolean {
            val compiled = try {
                TargetingCompiler.compile(config)
            } catch (_: TargetingCompileException) {
                return false
            }
            this.targetingConfigValue = config.deepCopy()
            this.compiledTargeting = compiled
            this.targetingRawTag = null
            this.targetingUnavailable = false
            this.targetingInitialized = true
            this.revalidateTargeting()
            return true
        }

        fun resetTargeting() {
            this.targetingConfigValue = TargetingConfig.defaults()
            this.compiledTargeting = TargetingCompiler.compileOrDefault(this.targetingConfigValue)
            this.targetingRawTag = null
            this.targetingUnavailable = false
            this.targetingInitialized = true
            this.revalidateTargeting()
        }

        fun revalidateTargeting() {
            if (vehicle.level() !is ServerLevel) return
            for (channel in channels) {
                if (channel.scope !== this) continue
                val seek = channel.seekInfo
                if (!channel.available()) channel.tracker.clearTarget()
                else channel.tracker.refreshTarget(vehicle.getShootPos(channel.binding.weapon, 1f), seek, seek.minTargetSize)
            }
        }

        fun readTargetingTag(tag: CompoundTag) {
            this.targetingRawTag = tag.copy()
            this.targetingInitialized = true
            val decoded = try {
                decodeFromCompoundTag(TargetingConfig.serializer(), tag)
            } catch (_: Throwable) {
                null
            }
            if (decoded == null) {
                this.compiledTargeting = null
                this.targetingUnavailable = true
                return
            }
            this.targetingConfigValue = decoded
            val compiled = TargetingCompiler.compileOrDefault(decoded)
            this.compiledTargeting = compiled
            this.targetingUnavailable = compiled == null
            if (compiled != null) this.targetingRawTag = null
        }

        fun writeTargetingTag(compound: CompoundTag) {
            val raw = this.targetingRawTag
            if (raw != null) {
                compound.put(TARGETING_CONFIG_KEY, raw.copy())
                return
            }
            if (this.targetingConfigValue.isDefault()) return
            compound.put(
                TARGETING_CONFIG_KEY,
                encodeToCompoundTag(TargetingConfig.serializer(), this.targetingConfigValue)
            )
        }
    }

    fun tryAcceptRadarTarget(target: Entity): Boolean {
        if (!allowRadar || vehicle.level() !is ServerLevel || !active) return false
        scopes.values.forEach { it.ensureTargetingReady() }
        var accepted = false
        for (channel in channels) {
            if (!channel.available()) continue
            val seek = channel.seekInfo
            val origin = vehicle.getShootPos(channel.binding.weapon, 1f)
            if (channel.tracker.trySetRadarTarget(target, origin, seek, seek.minTargetSize)) accepted = true
        }
        return accepted
    }

    internal fun interact(player: Player, hand: InteractionHand): InteractionResult? {
        if (hand != InteractionHand.MAIN_HAND || vehicle.isWreck) return null
        val tool = player.mainHandItem.item is TurretConfiguratorItem
        if (!tool && (!player.isCrouching || !player.mainHandItem.isEmpty)) return null
        if (tool && !allowConfigurator) return null
        val scope = interactionScope(player) ?: return if (tool) InteractionResult.PASS else null
        if (tool) return TurretConfiguratorItem.handleTurretInteraction(vehicle, player, player.mainHandItem, scope.id)
        if (ownerUUID != null && ownerUUID != player.uuid) return InteractionResult.PASS
        if (player is ServerPlayer) {
            scope.toggle(player)
            player.level().playSound(null, player.onPos, SoundEvents.ARROW_HIT_PLAYER, SoundSource.PLAYERS, 0.5f, 1f)
        }
        return InteractionResult.sidedSuccess(vehicle.level().isClientSide)
    }

    internal fun pack(player: Player): InteractionResult? {
        if (!player.isShiftKeyDown || vehicle.isWreck || vehicle.passengers.isNotEmpty()) return null
        if (ownerUUID != null && player.uuid != ownerUUID) return InteractionResult.PASS
        if (!player.level().isClientSide) {
            val container = ContainerBlockItem.createInstance(vehicle)
            if (!player.addItem(container)) player.drop(container, false)
            vehicle.discard()
        }
        return InteractionResult.sidedSuccess(player.level().isClientSide)
    }

    internal fun clearTargets() = channels.forEach { it.tracker.clearTarget() }

    internal fun tick() {
        if (vehicle.isRemoved || vehicle.isWreck || !active) return clearTargets()
        scopes.values.forEach { it.ensureTargetingReady() }
        for (channel in channels) {
            if (channel.available()) channel.tick() else channel.tracker.clearTarget()
        }
    }

    private inner class Channel(val binding: VehicleAutomationBinding, val scope: Scope) {
        val seekInfo = requireNotNull(definition.weapons().getValue(binding.weapon).seekInfo)
        val tracker = TowerAI(vehicle, binding.turret).tracker
        var chargeProgress = 0f
            set(value) {
                field = value
                // Only the selected channel drives the model, including on load and reset.
                if (binding.id == config.chargeDisplay) vehicle.chargeProgress = value
            }

        fun available(): Boolean {
            if (!scope.active || scope.targeting == null || vehicle.isWreck || vehicle.isRemoved) return false
            val runtime = vehicle.turretRuntime(binding.turret) ?: return false
            if (runtime.damaged || runtime.burned || vehicle.getGunData(binding.weapon) == null) return false
            return vehicle.passengers.none { passenger ->
                val seat = vehicle.getSeatIndex(passenger)
                seat >= 0 && (binding.turret in vehicle.controlledTurretIds(seat) || vehicle.getGunName(seat) == binding.weapon)
            }
        }

        fun tick() = with(vehicle) {
            val weaponName = binding.weapon
            val data = getGunData(weaponName) ?: return

            val changeTargetTime = seekInfo.changeTargetTime
            val seekIterative = Math.max(1, seekInfo.seekIterative)
            val minTargetSize = seekInfo.minTargetSize

            if (this.energy < seekInfo.seekEnergyCost) return

            val projectileInfo = data.get(GunProp.PROJECTILE)
            val projectileType = projectileInfo.itemId
            val projectileTypeStr = projectileType.normalizeProjectileMarker()
            val rate = vehicleWeaponRpm(weaponName)
            if (rate <= 0) return
            val rpm = Math.ceil(1200f / rate).toInt()

            if (projectileTypeStr == ProjectileMarker.RAY && this@Channel.chargeProgress < 1 && energy >= data.get(GunProp.AMMO_COST_PER_SHOOT)) {
                val chargeSpeed = 1f / rpm
                this@Channel.chargeProgress = Mth.clamp(this@Channel.chargeProgress + chargeSpeed, 0f, 1f)
            }

            val barrelRootPos = getShootPos(weaponName, 1f)

            val targetValid = tracker.validateCurrentTarget(barrelRootPos, seekInfo, minTargetSize)
            tracker.acquireTarget(
                barrelRootPos,
                seekInfo,
                minTargetSize,
                seekIterative,
                forced = !targetValid || tracker.hasPendingResort(),
            )

            val target = tracker.currentTarget() ?: return

            val targetPos = target.boundingBox.center
            val targetVel = VehiclePhysics.worldMotion(target)

            val rawDirection = if (projectileTypeStr == ProjectileMarker.RAY) {
                barrelRootPos.vectorTo(targetPos)
            } else {
                calculateFiringSolution(
                    barrelRootPos,
                    targetPos,
                    targetVel.scale(1.1 + level().random.nextFloat() * 0.2f),
                    getProjectileVelocity(weaponName).toDouble(),
                    getProjectileGravity(weaponName).toDouble()
                )
            }

            // 弹道解是速度向量，模型俯仰和角度比较都需要单位方向。
            val targetVec = automationDirection(rawDirection) ?: run {
                tracker.clearTarget()
                return
            }
            turretAutoAimFromVector(targetVec, binding.turret)
            tracker.changeTargetTimer++
            if (!data.overHeat.get() && calculateAngle(getShootVec(weaponName, 1f), targetVec) < 1 &&
                TowerAI.TargetValidator.checkLineOfSight(this, target, barrelRootPos)
            ) {
                val ray = projectileTypeStr == ProjectileMarker.RAY
                val ready = if (ray) this@Channel.chargeProgress >= 1f else tickCount % rpm == 0 && getAmmoCount(weaponName) > 0
                if (ready && data.canShoot(ammoSupplier)) {
                    queueWeaponShot(owner, weaponName, if (ray) null else targetPos) {
                        automation === this@VehicleAutomationController && available() && tracker.currentTarget() === target
                    }
                    this@Channel.chargeProgress = 0f
                    tracker.changeTargetTimer = 0
                }
            }

            if (tracker.changeTargetTimer > changeTargetTime) {
                tracker.clearTarget()
            }
        }
    }

    private companion object {
        const val TARGETING_CONFIG_KEY = "TargetingConfig"
    }
}
