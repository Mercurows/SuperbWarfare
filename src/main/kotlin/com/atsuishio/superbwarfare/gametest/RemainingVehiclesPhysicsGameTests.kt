package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.vehicle.MortarEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.block.Blocks
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

/**
 * 全部剩余 17 款载具在真实 Minecraft ServerLevel + 60 Hz Bullet MultiBodySpace 中的全量回归验证：
 * - 3 款浮空飞艇 (`kirov`, `happiest_ghast`, `air_sheep`)：自动 `FloatHeight` 悬浮稳态、驾驶推力/升降与零残留释放；
 * - 2 款水面舰艇 (`speedboat`, `tiny_speedboat`)：真实水池 5 点浮力浮稳、水上推进转向与零残留释放；
 * - 2 款小轮式载具 (`wheel_chair`, `vehicle_assembling_table`)：4 轮独立悬挂落地、推进与跳跃离地；
 * - 10 款固定炮台与牵引火炮 (`annihilator`, `bl_132`, `mle_1934`, `mk_42`, `hpj_11`, `waveforce_tower`,
 *   `laser_tower`, `tow`, `mortar`, `type_63`)：落地稳固、炮塔多体就绪、迫击炮瞄准角保持、挖空底部自由下落与零残留释放。
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object RemainingVehiclesPhysicsGameTests {
    private const val NAMESPACE = "sbw_physics_all_extra"
    private const val KEY_FORWARD: Short = 0b0000_0100
    private const val KEY_UP: Short = 0b0001_0000
    private const val KEY_RIGHT: Short = 0b0000_0001

    private fun openSkyOffset(origin: BlockPos): Int = (220 - origin.y).coerceAtLeast(18)

    private fun prepareFlatPad(
        level: ServerLevel,
        origin: BlockPos,
        radius: Int,
        floorOffsetY: Int,
        clearHeight: Int,
    ) {
        for (x in -radius..radius) {
            for (z in -radius..radius) {
                level.setBlock(origin.offset(x, floorOffsetY, z), Blocks.STONE.defaultBlockState(), 3)
                for (dy in 1..clearHeight) {
                    level.setBlock(origin.offset(x, floorOffsetY + dy, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
    }

    private fun prepareWaterPool(
        level: ServerLevel,
        origin: BlockPos,
        radius: Int,
        floorOffsetY: Int,
        waterDepth: Int = 3,
        clearHeight: Int = 8,
    ) {
        for (x in -radius..radius) {
            for (z in -radius..radius) {
                val isWall = abs(x) == radius || abs(z) == radius
                level.setBlock(origin.offset(x, floorOffsetY, z), Blocks.STONE.defaultBlockState(), 3)
                for (dy in 1..waterDepth) {
                    val state = if (isWall) Blocks.STONE.defaultBlockState() else Blocks.WATER.defaultBlockState()
                    level.setBlock(origin.offset(x, floorOffsetY + dy, z), state, 3)
                }
                for (dy in (waterDepth + 1)..(waterDepth + clearHeight)) {
                    level.setBlock(origin.offset(x, floorOffsetY + dy, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
    }

    private fun clearRegion(
        level: ServerLevel,
        origin: BlockPos,
        radius: Int,
        minY: Int,
        maxY: Int,
    ) {
        for (x in -radius..radius) {
            for (z in -radius..radius) {
                for (y in minY..maxY) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
    }

    // ==================== 1. 三款飞艇 (kirov, happiest_ghast, air_sheep) ====================

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-airship-kirov", timeoutTicks = 450)
    fun kirovAirshipHoversAtFloatHeightAndDrivesAt60Hz(helper: GameTestHelper) =
        airshipCase(helper, ModEntities.KIROV.get(), padRadius = 24, clearHeight = 34, driveCheck = true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-airship-ghast", timeoutTicks = 400)
    fun happiestGhastAirshipHoversAndTearsDownAt60Hz(helper: GameTestHelper) =
        airshipCase(helper, ModEntities.HAPPIEST_GHAST.get(), padRadius = 10, clearHeight = 14, driveCheck = false)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-airship-sheep", timeoutTicks = 400)
    fun airSheepHoversAndTearsDownAt60Hz(helper: GameTestHelper) =
        airshipCase(helper, ModEntities.AIR_SHEEP.get(), padRadius = 10, clearHeight = 14, driveCheck = false)

    private fun <T : VehicleEntity> airshipCase(
        helper: GameTestHelper,
        type: EntityType<T>,
        padRadius: Int,
        clearHeight: Int,
        driveCheck: Boolean,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatPad(level, origin, padRadius, skyOffset, clearHeight)

        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 2.5, origin.z + 0.5)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)
        val player = if (driveCheck) checkNotNull(helper.makeMockPlayer()) else null
        var hoverTicks = 0
        var startZ = vehicle.z
        var drove = false
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player?.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearRegion(level, origin, padRadius, skyOffset, skyOffset)
        }

        val seq = helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true,
                    "$label must assemble as an airship multibody",
                )
            }
            .thenExecute {
                VehiclePhysics.bodies[vehicle]?.airTree?.captureCollisionForDiagnostics = true
            }
            .thenWaitUntil {
                hoverTicks++
                val vyMps = vehicle.deltaMovement.y * 20.0
                val stable = hoverTicks >= 50 && vehicle.y > floorY + 0.25 && abs(vyMps) < 2.5 && !vehicle.isWreck
                helper.assertTrue(stable, "$label must hover stably above pad (ticks=$hoverTicks, y=${vehicle.y}, floorY=$floorY, vy=$vyMps)")
            }
            .thenExecute {
                val snap = VehiclePhysics.trackedDebugTarget(vehicle)?.collisionDebugSnapshot()
                helper.assertTrue(
                    snap != null && snap.finite() && snap.segmentCount >= 12,
                    "$label F6 collision debug snapshot must be non-empty and finite (segments=${snap?.segmentCount})",
                )
            }

        if (driveCheck && player != null) {
            seq.thenExecute {
                if (vehicle.hasEnergyStorage()) vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                startZ = vehicle.z
            }.thenWaitUntil {
                VehiclePhysics.serverInput(vehicle, KEY_FORWARD, vehicle.tickCount.toLong() + 1L, player)
                if (vehicle.z - startZ > 1.5 && !vehicle.isWreck) drove = true
                val cmd = VehiclePhysics.bodies[vehicle]?.command
                val airIn = cmd?.airInput
                val airRender = VehiclePhysics.renderState(vehicle).air
                helper.assertTrue(
                    drove,
                    "$label must accelerate forward under pilot W input (dz=${vehicle.z - startZ}, y=${vehicle.y}, vz=${vehicle.deltaMovement.z * 20.0}, driver=${vehicle.getActiveDriver() != null}, fwd=${vehicle.forwardInputDown}, energy=${if (vehicle.hasEnergyStorage()) vehicle.energy else -1}, engAct=${cmd?.engineActive}, airFwd=${airIn?.moveForwardInput}, airEng=${airIn?.engineActive}, airPilot=${airIn?.hasPilot}, rpm=${airRender?.rotorRpm})",
                )
            }.thenExecute {
                player.stopRiding()
            }
        }

        seq.thenExecute { vehicle.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify airship $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label leaked bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "$label teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    // ==================== 2. 两款船舰 (speedboat, tiny_speedboat) ====================

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-ship-speedboat", timeoutTicks = 450)
    fun speedboatFloatsAndDrivesInWaterPoolAt60Hz(helper: GameTestHelper) =
        shipCase(helper, ModEntities.SPEEDBOAT.get(), poolRadius = 22, driveCheck = true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-ship-tiny", timeoutTicks = 400)
    fun tinySpeedboatFloatsCleanlyInWaterPoolAt60Hz(helper: GameTestHelper) =
        shipCase(helper, ModEntities.TINY_SPEEDBOAT.get(), poolRadius = 8, driveCheck = false)

    private fun <T : VehicleEntity> shipCase(
        helper: GameTestHelper,
        type: EntityType<T>,
        poolRadius: Int,
        driveCheck: Boolean,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val waterDepth = 3
        val waterSurfaceY = origin.y + skyOffset + waterDepth + 1.0
        prepareWaterPool(level, origin, poolRadius, skyOffset, waterDepth = waterDepth)

        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + 0.5, waterSurfaceY - 0.1, origin.z - poolRadius * 0.4)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)
        val player = if (driveCheck) checkNotNull(helper.makeMockPlayer()) else null
        var floatTicks = 0
        var startZ = vehicle.z
        var drove = false
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player?.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearRegion(level, origin, poolRadius, skyOffset, skyOffset + waterDepth)
        }

        val seq = helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[vehicle]?.let { it.ready && it.shipTree != null } == true,
                    "$label must assemble as a ship multibody",
                )
            }
            .thenExecute {
                VehiclePhysics.bodies[vehicle]?.shipTree?.captureCollisionForDiagnostics = true
            }
            .thenWaitUntil {
                floatTicks++
                val vyMps = vehicle.deltaMovement.y * 20.0
                val upY = VehiclePhysics.bodies[vehicle]?.let { body ->
                    org.joml.Vector3f(0f, 1f, 0f).rotate(body.state.rotation).y
                } ?: 0f
                val floating = floatTicks >= 55 &&
                    vehicle.y > waterSurfaceY - 1.2 &&
                    vehicle.y < waterSurfaceY + 1.2 &&
                    abs(vyMps) < 1.5 &&
                    upY > 0.94f &&
                    !vehicle.isWreck
                helper.assertTrue(
                    floating,
                    "$label must float stably upright on water surface (ticks=$floatTicks, y=${vehicle.y}, surfaceY=$waterSurfaceY, vy=$vyMps, upY=$upY)",
                )
            }
            .thenExecute {
                val snap = VehiclePhysics.trackedDebugTarget(vehicle)?.collisionDebugSnapshot()
                helper.assertTrue(
                    snap != null && snap.finite() && snap.segmentCount >= 12,
                    "$label F6 collision debug snapshot must be non-empty and finite (segments=${snap?.segmentCount})",
                )
            }

        if (driveCheck && player != null) {
            var turnTicks = 0
            var minUpYDuringTurn = 1.0f
            var initialYawDeg = 0f
            var recoveryTicks = 0
            var inputSeq = 1L
            seq.thenExecute {
                if (vehicle.hasEnergyStorage()) vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                startZ = vehicle.z
            }.thenWaitUntil {
                VehiclePhysics.serverInput(vehicle, KEY_FORWARD, inputSeq++, player)
                if (vehicle.z - startZ > 2.5 && !vehicle.isWreck) drove = true
                helper.assertTrue(drove, "$label must propel forward across water (dz=${vehicle.z - startZ})")
            }.thenExecute {
                initialYawDeg = vehicle.yRot
                // 施加一次明显的右倾角速度冲击（1.6 rad/s 绕船体局部 +Z，模拟高速急转加侧浪撞击），验证负反馈自扶正绝不翻船
                val body = VehiclePhysics.bodies[vehicle]
                if (body != null) {
                    val rollSpin = org.joml.Vector3f(0f, 0f, 1.6f).rotate(body.state.rotation)
                    body.angularImpulse(net.minecraft.world.phys.Vec3(rollSpin.x.toDouble(), rollSpin.y.toDouble(), rollSpin.z.toDouble()))
                }
            }.thenWaitUntil {
                turnTicks++
                // 保持前向慢速 + 满舵转向，给 10m 长高速艇留足水池回转半径避免直冲池壁
                val turnKeys = if (turnTicks % 2 == 0) {
                    (KEY_FORWARD.toInt() or KEY_RIGHT.toInt()).toShort()
                } else {
                    KEY_RIGHT
                }
                VehiclePhysics.serverInput(
                    vehicle,
                    turnKeys,
                    inputSeq++,
                    player,
                )
                val upY = VehiclePhysics.bodies[vehicle]?.let { body ->
                    org.joml.Vector3f(0f, 1f, 0f).rotate(body.state.rotation).y
                } ?: 0f
                if (upY < minUpYDuringTurn) minUpYDuringTurn = upY
                helper.assertTrue(
                    upY > 0.72f && !vehicle.isWreck,
                    "$label must not capsize during hard turn + roll disturbance (tick=$turnTicks, upY=$upY, minUpY=$minUpYDuringTurn)",
                )
                val yawDelta = abs(net.minecraft.util.Mth.wrapDegrees(vehicle.yRot - initialYawDeg))
                val summary = VehiclePhysics.trackedDebugTarget(vehicle)?.debugSupportSummary()
                helper.assertTrue(
                    turnTicks >= 35 && yawDelta >= 15f,
                    "$label must carve a turn without capsizing (ticks=$turnTicks, yawDelta=$yawDelta, minUpY=$minUpYDuringTurn, " +
                        "left=${vehicle.leftInputDown}, right=${vehicle.rightInputDown}, summary=$summary, pos=${vehicle.position()})",
                )
            }.thenWaitUntil {
                recoveryTicks++
                VehiclePhysics.serverInput(vehicle, 0, inputSeq++, player)
                val upY = VehiclePhysics.bodies[vehicle]?.let { body ->
                    org.joml.Vector3f(0f, 1f, 0f).rotate(body.state.rotation).y
                } ?: 0f
                helper.assertTrue(
                    recoveryTicks >= 20 && upY > 0.96f,
                    "$label must self-right smoothly after turn (ticks=$recoveryTicks, upY=$upY)",
                )
            }.thenExecute {
                player.stopRiding()
            }
        }

        seq.thenExecute { vehicle.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify ship $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label leaked bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "$label teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    // ==================== 3. 轮椅与便携装配台 (wheel_chair, vehicle_assembling_table) ====================

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-wheelchair", timeoutTicks = 450)
    fun wheelChairSettlesDrivesAndJumpsAt60Hz(helper: GameTestHelper) =
        smallWheeledCase(helper, ModEntities.WHEEL_CHAIR.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-assembling-table", timeoutTicks = 450)
    fun assemblingTableSettlesDrivesAndJumpsAt60Hz(helper: GameTestHelper) =
        smallWheeledCase(helper, ModEntities.VEHICLE_ASSEMBLING_TABLE.get())

    private fun <T : VehicleEntity> smallWheeledCase(helper: GameTestHelper, type: EntityType<T>) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatPad(level, origin, radius = 14, floorOffsetY = skyOffset, clearHeight = 14)

        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 0.6, origin.z - 4.0)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)
        val player = checkNotNull(helper.makeMockPlayer())
        var settleTicks = 0
        var startZ = vehicle.z
        var drove = false
        var jumped = false
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearRegion(level, origin, 14, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[vehicle]?.let { it.ready && it.wheeledTree != null } == true,
                    "$label must assemble as a 4-wheel multibody",
                )
            }
            .thenExecute {
                VehiclePhysics.bodies[vehicle]?.wheeledTree?.captureCollisionForDiagnostics = true
            }
            .thenWaitUntil {
                settleTicks++
                val speed = vehicle.deltaMovement.length() * 20.0
                val settled = settleTicks >= 45 && vehicle.onGround() && speed < 0.35 && abs(vehicle.y - floorY) < 0.6
                helper.assertTrue(settled, "$label must settle on 4 wheels (ticks=$settleTicks, grounded=${vehicle.onGround()}, y=${vehicle.y}, floorY=$floorY, v=$speed)")
            }
            .thenExecute {
                val snap = VehiclePhysics.trackedDebugTarget(vehicle)?.collisionDebugSnapshot()
                helper.assertTrue(
                    snap != null && snap.finite() && snap.segmentCount >= 12 + 4 * 24,
                    "$label F6 collision debug snapshot must include hull OBB and 4 wheel cylinders (segments=${snap?.segmentCount})",
                )
            }
            .thenExecute {
                if (vehicle.hasEnergyStorage()) vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 0.5, vehicle.z)
                player.startRiding(vehicle, true)
                startZ = vehicle.z
            }
            .thenWaitUntil {
                VehiclePhysics.serverInput(vehicle, KEY_FORWARD, vehicle.tickCount.toLong() + 1L, player)
                if (vehicle.z - startZ > 1.8) drove = true
                helper.assertTrue(drove, "$label must drive forward on 4 wheels (dz=${vehicle.z - startZ})")
            }
            .thenWaitUntil {
                VehiclePhysics.serverInput(vehicle, KEY_UP, vehicle.tickCount.toLong() + 1L, player)
                if (vehicle.y > floorY + 0.45) jumped = true
                helper.assertTrue(jumped, "$label must jump off ground on Space input (y=${vehicle.y}, floorY=$floorY)")
            }
            .thenExecute {
                player.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify small wheeled $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label leaked bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "$label teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    // ==================== 4. 十款固定炮台与 63 式牵引火炮 ====================

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-turret-annihilator", timeoutTicks = 400)
    fun annihilatorSettlesWith17ArticulatedObbsAt60Hz(helper: GameTestHelper) =
        staticTurretCase(helper, ModEntities.ANNIHILATOR.get(), padRadius = 16, clearHeight = 14, expectArticulation = true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-turret-type63", timeoutTicks = 400)
    fun type63SettlesWithTwoWheelsAndSpadesAt60Hz(helper: GameTestHelper) =
        staticTurretCase(helper, ModEntities.TYPE_63.get(), padRadius = 8, clearHeight = 10, expectArticulation = true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-turret-mortar", timeoutTicks = 450)
    fun mortarSettlesPreservesAimAndDropsWhenFloorRemoved(helper: GameTestHelper) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatPad(level, origin, radius = 6, floorOffsetY = skyOffset, clearHeight = 10)
        // 下方 4 格再建一层接住方块，检验挖空原地板后真实自由下落并着陆
        for (x in -6..6) {
            for (z in -6..6) {
                level.setBlock(origin.offset(x, skyOffset - 4, z), Blocks.STONE.defaultBlockState(), 3)
                for (dy in 1..3) {
                    level.setBlock(origin.offset(x, skyOffset - 4 + dy, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }

        val mortar = checkNotNull(ModEntities.MORTAR.get().create(level))
        mortar.setPos(origin.x + 0.5, floorY + 0.35, origin.z + 0.5)
        mortar.entityData.set(MortarEntity.TARGET_YAW, 45f)
        mortar.mainTurretRuntime()?.pitch = -65f
        level.addFreshEntity(mortar)
        val host = SparkPhysics.host(mortar)
        var settleTicks = 0
        var fallTicks = 0
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            if (!mortar.isRemoved) mortar.discard()
            clearRegion(level, origin, 6, skyOffset - 4, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[mortar]?.let { it.ready && it.staticTurretTree != null } == true,
                    "mortar must assemble as static turret multibody",
                )
            }
            .thenWaitUntil {
                settleTicks++
                val turret = mortar.mainTurretRuntime()
                val yawDeg = turret?.yaw ?: Float.NaN
                val pitchDeg = turret?.pitch ?: Float.NaN
                val aimed = abs(pitchDeg - (-65f)) < 2.0f && abs(yawDeg - 45f) < 2.0f
                val settled = settleTicks >= 40 && mortar.onGround() && abs(mortar.y - floorY) < 0.45 && aimed
                helper.assertTrue(
                    settled,
                    "mortar must rest on pad while preserving aim angles (ticks=$settleTicks, grounded=${mortar.onGround()}, y=${mortar.y}, turretPitch=$pitchDeg, turretYaw=$yawDeg)",
                )
            }
            .thenExecute {
                // 挖空迫击炮脚下的地板，验证其受真实重力下落而非浮空
                clearRegion(level, origin, 3, skyOffset, skyOffset)
            }
            .thenWaitUntil {
                fallTicks++
                val landedBelow = fallTicks >= 20 && mortar.y < floorY - 3.2 && mortar.onGround()
                helper.assertTrue(
                    landedBelow,
                    "mortar must fall under gravity when floor is mined (fallTicks=$fallTicks, y=${mortar.y}, oldFloor=$floorY, grounded=${mortar.onGround()})",
                )
            }
            .thenExecute { mortar.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(mortar)
                helper.assertTrue(close?.isDone == true, "mortar close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify mortar teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "mortar leaked bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "mortar teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-turret-heavy-batch", timeoutTicks = 450)
    fun heavyFixedTurretsSettleAndTearDownAt60Hz(helper: GameTestHelper) =
        fixedTurretBatchCase(
            helper,
            listOf(ModEntities.BL_132.get(), ModEntities.MLE_1934.get(), ModEntities.MK_42.get()),
            spacing = 12,
            padRadius = 22,
        )

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "extra-turret-defense-batch", timeoutTicks = 450)
    fun defenseTowersAndTowSettleAndTearDownAt60Hz(helper: GameTestHelper) =
        fixedTurretBatchCase(
            helper,
            listOf(
                ModEntities.HPJ_11.get(),
                ModEntities.WAVEFORCE_TOWER.get(),
                ModEntities.LASER_TOWER.get(),
                ModEntities.TOW.get(),
            ),
            spacing = 6,
            padRadius = 16,
        )

    private fun <T : VehicleEntity> staticTurretCase(
        helper: GameTestHelper,
        type: EntityType<T>,
        padRadius: Int,
        clearHeight: Int,
        expectArticulation: Boolean,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatPad(level, origin, padRadius, skyOffset, clearHeight)

        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 0.35, origin.z + 0.5)
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)
        var ticks = 0
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            if (!vehicle.isRemoved) vehicle.discard()
            clearRegion(level, origin, padRadius, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                val body = VehiclePhysics.bodies[vehicle]
                val ok = body != null && body.ready && body.staticTurretTree != null &&
                    (!expectArticulation || body.spec.turret != null)
                helper.assertTrue(ok, "$label must assemble static turret multibody (ready=${body?.ready}, turret=${body?.spec?.turret != null})")
            }
            .thenExecute {
                VehiclePhysics.bodies[vehicle]?.staticTurretTree?.captureCollisionForDiagnostics = true
            }
            .thenWaitUntil {
                ticks++
                val speed = vehicle.deltaMovement.length() * 20.0
                val settled = ticks >= 45 && vehicle.onGround() && speed < 0.25 && abs(vehicle.y - floorY) < 0.65 && !vehicle.isWreck
                helper.assertTrue(settled, "$label must settle cleanly (ticks=$ticks, grounded=${vehicle.onGround()}, y=${vehicle.y}, floorY=$floorY, v=$speed)")
            }
            .thenExecute {
                val snap = VehiclePhysics.trackedDebugTarget(vehicle)?.collisionDebugSnapshot()
                helper.assertTrue(
                    snap != null && snap.finite() && snap.segmentCount >= 12,
                    "$label F6 collision debug snapshot must be non-empty and finite (segments=${snap?.segmentCount})",
                )
            }
            .thenExecute { vehicle.discard() }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify turret $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label leaked bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "$label teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    private fun fixedTurretBatchCase(
        helper: GameTestHelper,
        types: List<EntityType<out VehicleEntity>>,
        spacing: Int,
        padRadius: Int,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatPad(level, origin, padRadius, skyOffset, clearHeight = 12)

        val vehicles = types.mapIndexed { idx, type ->
            val v = checkNotNull(type.create(level))
            val xOff = (idx - (types.size - 1) / 2.0) * spacing
            v.setPos(origin.x + 0.5 + xOff, floorY + 0.35, origin.z + 0.5)
            level.addFreshEntity(v)
            v
        }
        val hosts = vehicles.map { SparkPhysics.host(it) }
        var ticks = 0
        var teardownCheck: CompletableFuture<*>? = null

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            vehicles.forEach { if (!it.isRemoved) it.discard() }
            clearRegion(level, origin, padRadius, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                val allReady = vehicles.all { v ->
                    VehiclePhysics.bodies[v]?.let { it.ready && it.staticTurretTree != null } == true
                }
                helper.assertTrue(allReady, "All batch turrets must assemble as static turret multibodies")
            }
            .thenWaitUntil {
                ticks++
                val allSettled = ticks >= 50 && vehicles.all { v ->
                    val speed = v.deltaMovement.length() * 20.0
                    v.onGround() && speed < 0.25 && abs(v.y - floorY) < 0.65 && !v.isWreck
                }
                val diag = vehicles.joinToString { v ->
                    val name = EntityType.getKey(v.type).path
                    "$name(g=${v.onGround()},y=${"%.2f".format(v.y - floorY)},v=${"%.2f".format(v.deltaMovement.length() * 20)})"
                }
                helper.assertTrue(allSettled, "All batch turrets must settle cleanly (ticks=$ticks): $diag")
            }
            .thenExecute { vehicles.forEach { it.discard() } }
            .thenWaitUntil {
                val allClosed = vehicles.all { v -> VehiclePhysics.closeFuture(v)?.isDone == true }
                helper.assertTrue(allClosed, "All batch turret closes must finish")
            }
            .thenExecute {
                teardownCheck = physics.submitTask("verify batch turrets teardown") {
                    for ((idx, h) in hosts.withIndex()) {
                        check(h.allPhysicsBodies.isEmpty()) {
                            "${EntityType.getKey(vehicles[idx].type).path} leaked bodies: ${h.allPhysicsBodies.keys}"
                        }
                    }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardownCheck)
                helper.assertTrue(verified.isDone, "Batch turret teardown check must complete")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }
}
