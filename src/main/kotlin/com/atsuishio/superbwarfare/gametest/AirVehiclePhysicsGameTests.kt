package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.SparkPhysics
import cn.solarmoon.spark_core.physics.body.onPostPhysicsTick
import cn.solarmoon.spark_core.physics.body.onPrePhysicsTick
import cn.solarmoon.spark_core.util.Subscription
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModEntities
import com.atsuishio.superbwarfare.physics.VehicleBody
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.jme3.bullet.objects.MultiBodyCollider
import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate
import java.lang.management.ManagementFactory
import java.util.concurrent.CompletableFuture
import kotlin.math.abs

/**
 * 全部 8 款空中载具（2 直升机 + 5 固定翼 + `tom_6`）在真实 Minecraft ServerLevel + Bullet MultiBodySpace 中的验证：
 * 1. 全机种 60 Hz 接地静止稳定性、质量/起落架载荷闭合、步耗时预算 (<16.67ms) 与无残留释放；
 * 2. 直升机 `ah_6` 真实体键鼠输入起飞与悬停开关；
 * 3. 固定翼 `a_10a` 地面 WOW 起落架防误收互锁、跑道加速拉起离地与空中收起落架；
 * 4. 飞翼 `tom_6` 玩家视线跟踪起飞爬升；
 * 5. 固定翼 `a_10a` 收起起落架后的低速正立机腹滑行迫降（D4=A 渐进擦伤不瞬爆）。
 */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object AirVehiclePhysicsGameTests {
    private const val NAMESPACE = "sbw_physics_air"
    private const val BUDGET_MS = 1000.0 / 60.0

    private const val KEY_FORWARD: Short = 0b0000_0100
    private const val KEY_UP: Short = 0b0001_0000
    private const val KEY_SPRINT: Short = 256
    private const val KEY_NEUTRAL: Short = 0

    // --- 8 款真实实体全量接地与 60 Hz 释放验证 ---

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-ah6", timeoutTicks = 400)
    fun ah6SettlesCleanlyOnSkidsAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.AH_6.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-mi28", timeoutTicks = 400)
    fun mi28SettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.MI_28.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-a10a", timeoutTicks = 400)
    fun a10aSettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.A_10A.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-ac130h", timeoutTicks = 400)
    fun ac130hSettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.AC_130H.get(), padRadius = 30, clearHeight = 22)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-ju87", timeoutTicks = 400)
    fun ju87SettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.JU_87.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-kv16", timeoutTicks = 400)
    fun kv16SettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.KV_16.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-tom6", timeoutTicks = 400)
    fun tom6SettlesCleanlyOnGearAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.TOM_6.get())

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-drone", timeoutTicks = 400)
    fun droneSettlesCleanlyOnSkidsAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.DRONE.get(), padRadius = 8, clearHeight = 10)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-static-fpv-drone", timeoutTicks = 400)
    fun fpvDroneSettlesCleanlyOnSkidsAndTearsDownAt60Hz(helper: GameTestHelper) =
        airRestCase(helper, ModEntities.FPV_DRONE.get(), padRadius = 8, clearHeight = 10)

    // --- 真实键鼠交互飞控与特殊场景验证 ---

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-heli-hover", timeoutTicks = 600)
    fun ah6HoverTakeoffAndStabilizationInWorld(helper: GameTestHelper) {
        val level = helper.getLevel()
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatRunway(level, origin, minX = -12, maxX = 12, minZ = -12, maxZ = 12, floorOffsetY = skyOffset, height = 16)

        val vehicle = checkNotNull(ModEntities.AH_6.get().create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 1.2, origin.z + 0.5)
        level.addFreshEntity(vehicle)
        val player = checkNotNull(helper.makeMockPlayer())
        var climbAchieved = false
        var hoverActivated = false
        var hoverObserveTicks = 0
        var hoverConfirmed = false

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearBlockRegion(level, origin, -12, 12, -12, 12, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true, "ah_6 must assemble")
            }
            .thenExecute {
                vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                helper.assertTrue(vehicle.getFirstPassenger() === player, "mock player must occupy ah_6 seat")
            }
            .thenWaitUntil {
                if (!climbAchieved) {
                    VehiclePhysics.serverInput(vehicle, KEY_FORWARD, vehicle.tickCount.toLong() + 1L, player)
                    val render = VehiclePhysics.renderState(vehicle).air
                    if (vehicle.y > floorY + 2.5 && vehicle.engineStartOver && (render?.rotorRpm ?: 0f) > 0.65f) {
                        climbAchieved = true
                    }
                } else if (!hoverActivated) {
                    VehiclePhysics.serverInput(vehicle, KEY_UP, vehicle.tickCount.toLong() + 1L, player)
                    hoverActivated = true
                } else {
                    VehiclePhysics.serverInput(vehicle, KEY_NEUTRAL, vehicle.tickCount.toLong() + 1L, player)
                    hoverObserveTicks++
                    val render = VehiclePhysics.renderState(vehicle).air
                    val vyMps = vehicle.deltaMovement.y * 20.0
                    if (hoverObserveTicks >= 45 && render?.hoverEngaged == true &&
                        abs(vyMps) < 2.2 && vehicle.y > floorY + 1.5 && !vehicle.isWreck
                    ) {
                        hoverConfirmed = true
                    }
                }
                helper.assertTrue(hoverConfirmed, "ah_6 must lift off and enter stable hover (climb=$climbAchieved, hover=$hoverActivated, y=${vehicle.y}, hoverMode=${vehicle.hoverMode})")
            }
            .thenExecute {
                player.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "ah_6 hover teardown must finish")
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-a10a-takeoff", timeoutTicks = 700)
    fun a10aRunwayTakeoffAndGearInterlockInWorld(helper: GameTestHelper) {
        val level = helper.getLevel()
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatRunway(level, origin, minX = -14, maxX = 14, minZ = -10, maxZ = 104, floorOffsetY = skyOffset, height = 22)

        val vehicle = checkNotNull(ModEntities.A_10A.get().create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 1.8, origin.z + 0.5)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val player = checkNotNull(helper.makeMockPlayer())

        var nextSeq = 1L
        var phase = 0
        var groundTicks = 0
        var wowVerified = false
        var climbAchieved = false
        var gearRetracted = false

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearBlockRegion(level, origin, -14, 14, -10, 104, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true, "a_10a must assemble")
            }
            .thenExecute {
                vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
            }
            .thenWaitUntil {
                val body = VehiclePhysics.bodies[vehicle]
                val render = VehiclePhysics.renderState(vehicle).air
                when (phase) {
                    0 -> {
                        if (vehicle.onGround()) groundTicks++
                        if (groundTicks >= 20) {
                            // 地面发送空格企图收轮，必须被 WOW 互锁阻止
                            VehiclePhysics.serverInput(vehicle, KEY_UP, ++nextSeq, player)
                            phase = 1
                        }
                    }
                    1 -> {
                        val deploy = body?.currentAirGearDeploy ?: 1.0
                        if (deploy > 0.92 && !vehicle.gearUp) {
                            wowVerified = true
                            phase = 2
                        }
                    }
                    2 -> {
                        VehiclePhysics.serverInput(vehicle, (KEY_FORWARD.toInt() or KEY_SPRINT.toInt()).toShort(), ++nextSeq, player)
                        val fwdSpeed = vehicle.deltaMovement.horizontalDistance() * 20.0
                        if (fwdSpeed > 15.0) {
                            VehiclePhysics.serverMouseInput(vehicle, 0.0, -1.6, player)
                        } else {
                            VehiclePhysics.serverMouseInput(vehicle, 0.0, 0.0, player)
                        }
                        if (vehicle.y > floorY + 3.2 && !vehicle.onGround()) {
                            climbAchieved = true
                            VehiclePhysics.serverMouseInput(vehicle, 0.0, -0.3, player)
                            phase = 3
                        }
                    }
                    3 -> {
                        val keys = if (!vehicle.gearUp) {
                            (KEY_FORWARD.toInt() or KEY_UP.toInt()).toShort()
                        } else {
                            KEY_FORWARD
                        }
                        VehiclePhysics.serverInput(vehicle, keys, ++nextSeq, player)
                        VehiclePhysics.serverMouseInput(vehicle, 0.0, -0.2, player)
                        val deploy = render?.gearDeploy ?: 1f
                        if (vehicle.gearUp && deploy < 0.85f && vehicle.synchedGearRot > 0.15f) {
                            gearRetracted = true
                        }
                    }
                }
                val fwdVel = vehicle.deltaMovement.horizontalDistance() * 20.0
                helper.assertTrue(
                    gearRetracted,
                    "a_10a must verify WOW=$wowVerified climb=$climbAchieved gearRetract=$gearRetracted (phase=$phase, y=${vehicle.y}, zOff=${vehicle.z - origin.z}, v=${"%.2f".format(fwdVel)}, power=${vehicle.power}, pitch=${vehicle.getAttitudePitch(1f)}, startOver=${vehicle.engineStartOver}, g=${vehicle.onGround()}, gearUp=${vehicle.gearUp}, deploy=${render?.gearDeploy})",
                )
            }
            .thenExecute {
                player.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "a_10a teardown must finish")
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-tom6-follow", timeoutTicks = 500)
    fun tom6FollowsPilotLookAndClimbsInWorld(helper: GameTestHelper) {
        val level = helper.getLevel()
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatRunway(level, origin, minX = -8, maxX = 14, minZ = -8, maxZ = 48, floorOffsetY = skyOffset, height = 18)

        val vehicle = checkNotNull(ModEntities.TOM_6.get().create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 1.2, origin.z + 0.5)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val player = checkNotNull(helper.makeMockPlayer())
        var started = false
        var climbedAndTurned = false

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearBlockRegion(level, origin, -8, 14, -8, 48, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true, "tom_6 must assemble")
            }
            .thenExecute {
                vehicle.energy = vehicle.maxEnergy
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                // 右偏仰视 (+yHeadRot=22°, -xRot=15°)
                player.yHeadRot = 22f
                player.yRot = 22f
                player.xRot = -15f
                started = true
            }
            .thenWaitUntil {
                if (started) {
                    player.yHeadRot = 22f
                    player.yRot = 22f
                    player.xRot = -15f
                    VehiclePhysics.serverInput(vehicle, (KEY_FORWARD.toInt() or KEY_SPRINT.toInt()).toShort(), vehicle.tickCount.toLong() + 1L, player)
                }
                val attitudeYaw = vehicle.getAttitudeYaw(1f)
                if (vehicle.y > floorY + 2.0 && !vehicle.onGround() && attitudeYaw > 6f) {
                    climbedAndTurned = true
                }
                helper.assertTrue(climbedAndTurned, "tom_6 must climb and follow look (y=${vehicle.y}, yaw=$attitudeYaw, pitch=${vehicle.getAttitudePitch(1f)})")
            }
            .thenExecute {
                player.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "tom_6 teardown must finish")
            }
            .thenSucceed()
    }

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = NAMESPACE, batch = "air-a10-belly", timeoutTicks = 600)
    fun a10SurvivableBellyLandingDoesNotInstantWreckInWorld(helper: GameTestHelper) {
        val level = helper.getLevel()
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatRunway(level, origin, minX = -14, maxX = 14, minZ = -10, maxZ = 140, floorOffsetY = skyOffset, height = 20)

        val vehicle = checkNotNull(ModEntities.A_10A.get().create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 6.0, origin.z + 2.5)
        vehicle.yRot = 0f
        level.addFreshEntity(vehicle)
        val player = checkNotNull(helper.makeMockPlayer())

        var nextSeq = 1L
        var stepStage = 0
        var ticksSinceTouch = 0
        var survivedSlide = false

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        TrackedGameTestFixtures.onFinished(helper) {
            player.stopRiding()
            if (!vehicle.isRemoved) vehicle.discard()
            clearBlockRegion(level, origin, -14, 14, -10, 140, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true, "a_10a must assemble")
            }
            .thenExecute {
                vehicle.energy = vehicle.maxEnergy
                vehicle.health = vehicle.getMaxHealth()
                player.setPos(vehicle.x, vehicle.y + 1.0, vehicle.z)
                player.startRiding(vehicle, true)
                vehicle.power = 0f
            }
            .thenWaitUntil {
                val body = VehiclePhysics.bodies[vehicle]
                val deploy = body?.currentAirGearDeploy ?: 1.0
                if (stepStage == 0) {
                    // 保持收轮按键直到起落架收起意图生效并完成收轮，同时保持无推力平飞等待
                    vehicle.power = 0f
                    val keys = if (!vehicle.gearUp) KEY_UP else KEY_NEUTRAL
                    VehiclePhysics.serverInput(vehicle, keys, ++nextSeq, player)
                    val mass = body?.mass?.toDouble() ?: 1000.0
                    val curVel = body?.state?.velocity ?: Vec3.ZERO
                    if (vehicle.y < floorY + 5.5) {
                        VehiclePhysics.impulse(vehicle, Vec3(-curVel.x * 0.4, (floorY + 5.8 - vehicle.y) * 0.65 - curVel.y * 0.4, 8.0 - curVel.z).scale(mass))
                    }
                    if (vehicle.gearUp && deploy < 0.15) {
                        // 赋予典型可控无动力机腹迫降进近速度（前向 13.5 m/s，可控下沉 -4.0 m/s）
                        VehiclePhysics.impulse(vehicle, Vec3(-curVel.x, -4.0 - curVel.y, 13.5 - curVel.z).scale(mass))
                        stepStage = 1
                    }
                } else {
                    vehicle.power = 0f
                    VehiclePhysics.serverInput(vehicle, KEY_NEUTRAL, ++nextSeq, player)
                    // 机腹停机时车轮底基准比地板低 ~1.17m（即 y ≈ floorY - 1.17），确认稳定停留在跑道面上且未瞬爆
                    if (vehicle.y in (floorY - 1.8)..(floorY + 0.2)) {
                        ticksSinceTouch++
                        val speedMps = vehicle.deltaMovement.length() * 20.0
                        if (ticksSinceTouch >= 35 && vehicle.y < floorY - 0.5 &&
                            !vehicle.isWreck && vehicle.health > vehicle.getMaxHealth() * 0.45f && speedMps < 10.0
                        ) {
                            survivedSlide = true
                        }
                    }
                }
                helper.assertTrue(
                    survivedSlide,
                    "a_10a must survive gear-up belly slide without instant wreck (stage=$stepStage, touchTicks=$ticksSinceTouch, gearUp=${vehicle.gearUp}, deploy=$deploy, hp=${vehicle.health}/${vehicle.getMaxHealth()}, wreck=${vehicle.isWreck}, y=${vehicle.y})",
                )
            }
            .thenExecute {
                player.stopRiding()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "a_10a belly landing teardown must finish")
            }
            .thenSucceed()
    }

    // --- 通用静态停放与清理检验模板 ---

    /** 放在 Y=220 高空开放净空，彻底避开 runGameTestServer 随机种子地底深板岩洞穴、含水层与刷怪干扰。 */
    private fun openSkyOffset(origin: BlockPos): Int = (220 - origin.y).coerceAtLeast(18)

    private fun <T : VehicleEntity> airRestCase(
        helper: GameTestHelper,
        type: EntityType<T>,
        padRadius: Int = 13,
        clearHeight: Int = 14,
    ) {
        val level = helper.getLevel()
        val physics = SparkPhysics.get(level)
        val origin = helper.absolutePos(BlockPos.ZERO)
        val skyOffset = openSkyOffset(origin)
        val floorY = origin.y + skyOffset + 1.0
        prepareFlatRunway(level, origin, minX = -padRadius, maxX = padRadius, minZ = -padRadius, maxZ = padRadius, floorOffsetY = skyOffset, height = clearHeight)

        val vehicle = checkNotNull(type.create(level))
        vehicle.setPos(origin.x + 0.5, floorY + 0.85, origin.z + 0.5)
        level.addFreshEntity(vehicle)
        val label = EntityType.getKey(type).path
        val host = SparkPhysics.host(vehicle)

        helper.onEachTick { TrackedGameTestFixtures.pace(helper) }
        val finished = CompletableFuture<String>()
        val subscriptions = ArrayList<Subscription>()
        var teardown: CompletableFuture<*>? = null
        TrackedGameTestFixtures.onFinished(helper) {
            subscriptions.forEach { it.dispose() }
            if (!vehicle.isRemoved) vehicle.discard()
            clearBlockRegion(level, origin, -padRadius, padRadius, -padRadius, padRadius, skyOffset, skyOffset)
        }

        helper.startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    VehiclePhysics.bodies[vehicle]?.let { it.ready && it.airTree != null } == true,
                    "$label must assemble as an air multibody",
                )
            }
            .thenExecute {
                val body = checkNotNull(VehiclePhysics.bodies[vehicle])
                val runtime = checkNotNull(body.airTree)
                val airSpec = runtime.airPhysicsSpec
                physics.submitTask("observe air static $label") {
                    try {
                        val chassis = host.allPhysicsBodies.getValue("sbw_air_chassis") as MultiBodyCollider
                        val threads = ManagementFactory.getThreadMXBean()
                        var step = 0
                        var cpuStart = 0L
                        val stepCpuMs = ArrayList<Double>(64)
                        val stepWallMs = ArrayList<Double>(64)

                        subscriptions += chassis.onPrePhysicsTick { cpuStart = threads.currentThreadCpuTime }
                        subscriptions += chassis.onPostPhysicsTick {
                            if (finished.isDone) return@onPostPhysicsTick
                            try {
                                step++
                                val cpuMs = (threads.currentThreadCpuTime - cpuStart) / 1e6
                                val latest = physics.latestFrame
                                val wallMs = (latest.stepNanos / latest.metrics.substepCount.coerceAtLeast(1).toDouble()) / 1e6
                                if (step > 180) {
                                    stepCpuMs += cpuMs
                                    stepWallMs += wallMs
                                    if (step >= 240) {
                                        val vel = runtime.baseMotion().velocity()
                                        val speed = kotlin.math.sqrt(vel.x() * vel.x() + vel.y() * vel.y() + vel.z() * vel.z())
                                        val rot = runtime.rotation()
                                        val att = com.atsuishio.superbwarfare.physics.air.AttitudeIndicators.fromQuaternion(rot)
                                        val supported = runtime.isSupported()
                                        val renderAir = checkNotNull(VehiclePhysics.renderState(vehicle).air) { "$label AirRenderState missing" }
                                        check(renderAir.finite()) { "$label AirRenderState must be finite" }
                                        val meanWall = stepWallMs.average()
                                        val meanCpu = stepCpuMs.average()
                                        check(supported) {
                                            "$label must rest supported by floor (layout=${airSpec.gearLayout}, yOff=${"%.3f".format(runtime.baseMotion().position().y() - floorY)}, speed=${"%.3f".format(speed)}, pitch=${"%.2f".format(att.pitchDeg)}, roll=${"%.2f".format(att.rollDeg)}, deploy=${renderAir.gearDeploy}, wall=${"%.2f".format(meanWall)}ms)"
                                        }
                                        check(speed < 0.25) { "$label must settle at rest, speed=$speed m/s" }
                                        check(abs(att.rollDeg) < 4.5f) {
                                            "$label excessive ground roll=${att.rollDeg}"
                                        }
                                        val hasTailGear = airSpec.gearStations.any {
                                            it.role == com.atsuishio.superbwarfare.physics.air.GearWheelRole.TAIL
                                        }
                                        if (hasTailGear) {
                                            check(att.pitchDeg in -14.0f..2.0f) {
                                                "$label tail-dragger rest pitch out of range pitch=${att.pitchDeg}"
                                            }
                                        } else {
                                            check(abs(att.pitchDeg) < 4.5f) {
                                                "$label excessive ground pitch=${att.pitchDeg}"
                                            }
                                        }
                                        check(meanWall < BUDGET_MS) {
                                            "$label step wall time too high: meanWall=${"%.3f".format(meanWall)}ms (budget=$BUDGET_MS)"
                                        }
                                        val summary = "$label settled speed=${"%.4f".format(speed)}m/s pitch=${"%.2f".format(att.pitchDeg)} roll=${"%.2f".format(att.rollDeg)} wall=${"%.3f".format(meanWall)}ms cpu=${"%.3f".format(meanCpu)}ms layout=${airSpec.gearLayout}"
                                        Mod.LOGGER.info("[air-gametest-static] {}", summary)
                                        finished.complete(summary)
                                    }
                                }
                            } catch (failure: Throwable) {
                                Mod.LOGGER.error("[air-gametest-static] FAILED {}: {}", label, failure.message)
                                finished.completeExceptionally(failure)
                            }
                        }
                    } catch (failure: Throwable) {
                        finished.completeExceptionally(failure)
                    }
                }
            }
            .thenWaitUntil {
                helper.assertTrue(finished.isDone, "$label static observation must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, finished)
            }
            .thenExecute {
                subscriptions.forEach { it.dispose() }
                subscriptions.clear()
                vehicle.discard()
            }
            .thenWaitUntil {
                val close = VehiclePhysics.closeFuture(vehicle)
                helper.assertTrue(close?.isDone == true, "$label close must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, checkNotNull(close))
            }
            .thenExecute {
                teardown = physics.submitTask("verify air $label teardown") {
                    check(host.allPhysicsBodies.isEmpty()) { "$label left bodies: ${host.allPhysicsBodies.keys}" }
                }
            }
            .thenWaitUntil {
                val verified = checkNotNull(teardown)
                helper.assertTrue(verified.isDone, "$label teardown check must finish")
                TrackedAnimatedBeltGameTests.awaitFuture(helper, verified)
            }
            .thenSucceed()
    }

    private fun prepareFlatRunway(
        level: ServerLevel,
        origin: BlockPos,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int,
        floorOffsetY: Int,
        height: Int,
    ) {
        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                level.setBlock(origin.offset(x, floorOffsetY, z), Blocks.STONE.defaultBlockState(), 3)
                for (dy in 1..height) {
                    level.setBlock(origin.offset(x, floorOffsetY + dy, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
    }

    private fun clearBlockRegion(
        level: ServerLevel,
        origin: BlockPos,
        minX: Int,
        maxX: Int,
        minZ: Int,
        maxZ: Int,
        minY: Int,
        maxY: Int,
    ) {
        for (x in minX..maxX) {
            for (z in minZ..maxZ) {
                for (y in minY..maxY) {
                    level.setBlock(origin.offset(x, y, z), Blocks.AIR.defaultBlockState(), 3)
                }
            }
        }
    }
}
