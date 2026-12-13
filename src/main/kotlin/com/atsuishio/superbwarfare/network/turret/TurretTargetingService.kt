package com.atsuishio.superbwarfare.network.turret

import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingConfig
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingLimits
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TargetingValidation
import com.atsuishio.superbwarfare.entity.vehicle.ai.targeting.TurretTargetConditionRegistry
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleAutomationController
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.item.misc.TurretConfiguratorItem
import com.atsuishio.superbwarfare.network.message.receive.OpenTurretTargetingMessage
import com.atsuishio.superbwarfare.network.message.receive.TurretTargetingResultMessage
import com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag
import com.atsuishio.superbwarfare.serialization.encodeToCompoundTag
import com.atsuishio.superbwarfare.tools.sendPacket
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionHand
import net.minecraftforge.event.TickEvent
import net.minecraftforge.eventbus.api.SubscribeEvent
import net.minecraftforge.fml.common.Mod
import java.util.*

@Mod.EventBusSubscriber(bus = Mod.EventBusSubscriber.Bus.FORGE)
object TurretTargetingService {
    const val INTERACT_DISTANCE = 6.0

    private const val RATE_LIMIT_TICKS = 10L

    private const val CATALOG_PAGE_SIZE = 8

    private val sessions = HashMap<UUID, TurretTargetingSession>()

    private val byPlayer = HashMap<UUID, UUID>()

    private val byScope = HashMap<Pair<UUID, String>, UUID>()

    @JvmStatic
    fun resolveTower(player: ServerPlayer, towerUUID: UUID): VehicleEntity? {
        val level = player.level() as? ServerLevel ?: return null
        val vehicle = level.getEntity(towerUUID) as? VehicleEntity ?: return null
        return vehicle.takeIf { it.automation?.allowConfigurator == true }
    }

    @JvmStatic
    fun supportsTargeting(tower: VehicleEntity): Boolean =
        tower.automation?.allowConfigurator == true

    @JvmStatic
    fun canEdit(player: ServerPlayer, tower: VehicleEntity): Boolean {
        val automation = tower.automation ?: return false
        if (!automation.allowConfigurator) return false
        if (tower.level() !== player.level()) return false
        if (tower.isWreck || tower.locked || !tower.isAlive) return false
        if (automation.ownerUUID != player.uuid) return false
        if (tower.distanceTo(player) > INTERACT_DISTANCE) return false
        if (player.mainHandItem.item !is TurretConfiguratorItem) return false
        return supportsTargeting(tower)
    }

    internal fun editableScope(player: ServerPlayer, tower: VehicleEntity, scopeId: String): VehicleAutomationController.Scope? {
        if (!canEdit(player, tower)) return null
        val scope = tower.automation?.scope(scopeId) ?: return null
        if (scope.bindings.isEmpty()) return null
        scope.ensureTargetingReady()
        return scope
    }

    @JvmStatic
    fun open(player: ServerPlayer, tower: VehicleEntity, scopeId: String): Boolean {
        val scope = editableScope(player, tower, scopeId) ?: return false
        val now = player.server.tickCount.toLong()
        closeForPlayer(player.uuid)
        closeForScope(tower.uuid, scopeId)
        val session = TurretTargetingSession(
            UUID.randomUUID(),
            player.uuid,
            tower.uuid,
            scopeId,
            player.level().dimension(),
            InteractionHand.MAIN_HAND,
            now + TurretTargetingSession.LIFETIME_TICKS,
        )
        this.sessions[session.id] = session
        this.byPlayer[player.uuid] = session.id
        this.byScope[tower.uuid to scopeId] = session.id
        sendOpen(player, tower, session, scope)
        return true
    }

    @JvmStatic
    fun sendSnapshot(player: ServerPlayer, tower: VehicleEntity, session: TurretTargetingSession) {
        if (session.towerUUID != tower.uuid || activeSession(player, session.id, player.server.tickCount.toLong()) !== session) return
        val scope = editableScope(player, tower, session.scopeId) ?: return
        sendOpen(player, tower, session, scope)
    }
    @JvmStatic
    fun apply(
        player: ServerPlayer,
        sessionId: UUID,
        requestId: Int,
        reset: Boolean,
        tag: CompoundTag?,
    ): TurretTargetingResult {
        val now = player.server.tickCount.toLong()
        val session = activeSession(player, sessionId, now)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.SESSION_EXPIRED, null, "", "session_expired"))
        val repeated = session.lastResult
        if (repeated != null && requestId == session.lastRequestId) return repeated
        if (!session.allowsRequest(now, RATE_LIMIT_TICKS)) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.INVALID_FIELD, null, "", "rate_limited"))
        }
        session.markRequest(now)
        session.lastRequestId = requestId
        val tower = resolveTower(player, session.towerUUID)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.NOT_PERMITTED, null, "", "not_permitted"))
        val scope = editableScope(player, tower, session.scopeId)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.NOT_PERMITTED, null, "", "not_permitted"))
        if (reset) {
            scope.resetTargeting()
            val snapshot = encodeToCompoundTag(TargetingConfig.serializer(), scope.targetingConfig)
            val outcome = respond(player, result(sessionId, requestId, TurretTargetingStatus.SUCCESS, snapshot, "", ""))
            session.lastResult = outcome
            return outcome
        }
        val decoded = try {
            if ((tag?.sizeInBytes() ?: 0) > TargetingLimits.MAX_CLIENT_TO_SERVER_BYTES) {
                return respond(
                    player,
                    result(sessionId, requestId, TurretTargetingStatus.CONFIG_UNAVAILABLE, null, "", "invalid_structure")
                )
            }
            decodeFromCompoundTag(TargetingConfig.serializer(), tag ?: CompoundTag())
        } catch (_: Throwable) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.CONFIG_UNAVAILABLE, null, "", "invalid_structure"))
        }
        val errors = TargetingValidation.validate(decoded)
        if (errors.isNotEmpty()) {
            val error = errors.first()
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.INVALID_FIELD, null, error.path, error.key))
        }
        if (!scope.applyTargeting(decoded)) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.CONFIG_UNAVAILABLE, null, "", "invalid_structure"))
        }
        val snapshot = encodeToCompoundTag(TargetingConfig.serializer(), scope.targetingConfig)
        val outcome = respond(player, result(sessionId, requestId, TurretTargetingStatus.SUCCESS, snapshot, "", ""))
        session.lastResult = outcome
        return outcome
    }

    @JvmStatic
    fun copy(player: ServerPlayer, sessionId: UUID, requestId: Int): TurretTargetingResult {
        val now = player.server.tickCount.toLong()
        val session = activeSession(player, sessionId, now)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.SESSION_EXPIRED, null, "", "session_expired"))
        val stack = player.mainHandItem
        if (stack.item !is TurretConfiguratorItem) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.NOT_PERMITTED, null, "", "not_permitted"))
        }
        if (!session.allowsRequest(now, RATE_LIMIT_TICKS)) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.INVALID_FIELD, null, "", "rate_limited"))
        }
        session.markRequest(now)
        session.lastRequestId = requestId
        val tower = resolveTower(player, session.towerUUID)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.NOT_PERMITTED, null, "", "not_permitted"))
        val scope = editableScope(player, tower, session.scopeId)
            ?: return respond(player, result(sessionId, requestId, TurretTargetingStatus.NOT_PERMITTED, null, "", "not_permitted"))
        if (scope.isTargetingUnavailable || !scope.isTargetingAvailable) {
            return respond(player, result(sessionId, requestId, TurretTargetingStatus.CONFIG_UNAVAILABLE, null, "", "invalid_structure"))
        }
        TurretConfiguratorItem.writeCopiedConfig(stack, scope.targetingConfig)
        val outcome = respond(player, result(sessionId, requestId, TurretTargetingStatus.SUCCESS, null, "", ""))
        session.lastResult = outcome
        return outcome
    }

    @JvmStatic
    fun close(player: ServerPlayer, sessionId: UUID) {
        val session = this.sessions[sessionId] ?: return
        if (session.playerUUID != player.uuid) return
        remove(session)
    }

    @JvmStatic
    fun closeForPlayer(playerUUID: UUID) {
        val id = this.byPlayer[playerUUID] ?: return
        this.sessions[id]?.let { remove(it) }
    }

    @JvmStatic
    fun closeForScope(towerUUID: UUID, scopeId: String) {
        val id = this.byScope[towerUUID to scopeId] ?: return
        this.sessions[id]?.let { remove(it) }
    }

    @JvmStatic
    fun findSession(id: UUID): TurretTargetingSession? = this.sessions[id]

    @JvmStatic
    fun sessionCount(): Int = this.sessions.size

    private fun activeSession(player: ServerPlayer, sessionId: UUID, now: Long): TurretTargetingSession? {
        val session = this.sessions[sessionId] ?: return null
        if (session.playerUUID != player.uuid) return null
        if (session.dimension != player.level().dimension()) {
            remove(session)
            return null
        }
        if (session.isExpired(now)) {
            remove(session)
            return null
        }
        session.renew(now)
        return session
    }

    private fun remove(session: TurretTargetingSession) {
        this.sessions.remove(session.id)
        if (this.byPlayer[session.playerUUID] == session.id) this.byPlayer.remove(session.playerUUID)
        this.byScope.remove(session.towerUUID to session.scopeId, session.id)
    }

    private fun result(
        sessionId: UUID,
        requestId: Int,
        status: TurretTargetingStatus,
        snapshot: CompoundTag?,
        fieldPath: String,
        errorKey: String,
    ): TurretTargetingResult = TurretTargetingResult(sessionId, requestId, status, snapshot, fieldPath, errorKey)

    private fun respond(player: ServerPlayer, result: TurretTargetingResult): TurretTargetingResult {
        player.sendPacket(TurretTargetingResultMessage(result))
        return result
    }

    private fun sendOpen(
        player: ServerPlayer,
        tower: VehicleEntity,
        session: TurretTargetingSession,
        scope: VehicleAutomationController.Scope,
    ) {
        val catalog = TurretTargetConditionRegistry.all().map { ConditionTypeDto.of(it) }
        val pages = maxOf(1, (catalog.size + CATALOG_PAGE_SIZE - 1) / CATALOG_PAGE_SIZE)
        val limits = seekLimits(tower, scope)
        val title = tower.displayName.string + if (session.scopeId.isEmpty()) "" else " [${session.scopeId}]"
        val sessionId = session.id
        for (page in 0 until pages) {
            val slice = catalog.drop(page * CATALOG_PAGE_SIZE).take(CATALOG_PAGE_SIZE)
            val config = if (page == 0) {
                encodeToCompoundTag(TargetingConfig.serializer(), scope.targetingConfig)
            } else {
                CompoundTag()
            }
            player.sendPacket(
                OpenTurretTargetingMessage(
                    TurretTargetingOpenData(
                        sessionId,
                        tower.stringUUID,
                        title,
                        limits,
                        config,
                        slice,
                        page,
                        pages,
                    )
                )
            )
        }
    }

    private fun seekLimits(tower: VehicleEntity, scope: VehicleAutomationController.Scope): TurretSeekLimits {
        val weapons = tower.computed().weapons()
        val bindings = scope.bindings
        val profiles = bindings.map { requireNotNull(weapons.getValue(it.weapon).seekInfo) }
        val ranges = bindings.mapNotNull { tower.turretRuntime(it.turret)?.def?.barrelPitchRange }
        return TurretSeekLimits(
            profiles.minOf { it.minSeekRange },
            profiles.maxOf { it.maxSeekRange },
            ranges.minOfOrNull { it.x.toDouble() } ?: 0.0,
            ranges.maxOfOrNull { it.y.toDouble() } ?: 0.0,
            profiles.minOf { it.minTargetSize },
        )
    }

    @JvmStatic
    @SubscribeEvent
    fun onServerTick(event: TickEvent.ServerTickEvent) {
        if (event.phase != TickEvent.Phase.END) return
        if (this.sessions.isEmpty()) return
        val now = event.server.tickCount.toLong()
        val expired = this.sessions.values.filter { it.isExpired(now) }
        expired.forEach { remove(it) }
    }
}
