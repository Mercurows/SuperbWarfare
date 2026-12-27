package com.atsuishio.superbwarfare.command

import cn.solarmoon.spark_core.api.physicsLevelOrNull
import cn.solarmoon.spark_core.physics.body.owner
import com.atsuishio.superbwarfare.command.builder.buildCommand
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainDebugService
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.ArgumentBuilder
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3

/**
 * ```
 * /superbwarfare sbwtest bt show|hide|status
 * /superbwarfare sbwtest physics status
 * /superbwarfare sbwtest physics impulse <x> <y> <z>            (N·s)
 * /superbwarfare sbwtest physics angular <x> <y> <z>            (rad/s)
 * /superbwarfare sbwtest physics aim <yaw> <pitch>               (度；正俯仰压低炮口)
 * /superbwarfare sbwtest physics tune <yawNm> <pitchNm> <yawDegPerS> <pitchDegPerS>
 * /superbwarfare sbwtest physics recoil                         (单次 Main 主炮射击冲量)
 * ```
 *
 * `show` 绘制当前维度中每辆已加载履带载具的已安装 Bullet 网格、车体 OBB、
 * 轮柱与运行盒。该命令不要求有乘客，只是查看器，不会重建地形。
 */
val SBWTEST_COMMAND = buildCommand("sbwtest") {
    requirePermission(2)

    "bt" {
        "show" {
            execute { showBulletTerrain(this) }
        }
        "hide" {
            execute { hideBulletTerrain(this) }
        }
        "status" {
            execute { bulletTerrainStatus(this) }
        }
    }

    // 仅针对原生根刚体的诊断命令。它们报告原生状态，不属于游戏输入路径，
    // 并需要管理员权限。
    "physics" {
        "status" {
            execute { physicsStatus(this) }
        }
        add(physicsImpulseCommand())
        add(physicsAngularCommand())
        add(physicsAimCommand())
        add(physicsTuneCommand())
        add(physicsRecoilCommand())
        add(physicsDriveCommand())
        add(physicsAirCommand())
        "bodies" {
            execute { physicsBodies(this) }
        }
    }
}

private fun physicsImpulseCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("impulse").then(
        Commands.argument("x", IntegerArgumentType.integer()).then(
            Commands.argument("y", IntegerArgumentType.integer()).then(
                Commands.argument("z", IntegerArgumentType.integer()).executes { ctx ->
                    physicsImpulse(
                        ctx,
                        Vec3(
                            IntegerArgumentType.getInteger(ctx, "x").toDouble(),
                            IntegerArgumentType.getInteger(ctx, "y").toDouble(),
                            IntegerArgumentType.getInteger(ctx, "z").toDouble(),
                        ),
                    )
                }
            )
        )
    )

private fun physicsAngularCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("angular").then(
        Commands.argument("x", DoubleArgumentType.doubleArg(-100.0, 100.0)).then(
            Commands.argument("y", DoubleArgumentType.doubleArg(-100.0, 100.0)).then(
                Commands.argument("z", DoubleArgumentType.doubleArg(-100.0, 100.0)).executes { ctx ->
                    val targets = ownedMk42(ctx)
                    if (targets.isEmpty()) {
                        ctx.source.sendFailure(Component.literal("[SBW physics] no native-root Mk42 session in this dimension"))
                        0
                    } else {
                        val target = targets.first()
                        val delta = Vec3(
                            DoubleArgumentType.getDouble(ctx, "x"),
                            DoubleArgumentType.getDouble(ctx, "y"),
                            DoubleArgumentType.getDouble(ctx, "z"),
                        )
                        VehiclePhysics.angularImpulse(target, delta)
                        ctx.source.sendSuccess({
                            Component.literal("[SBW physics] queued angular velocity += (${delta.x}, ${delta.y}, ${delta.z}) rad/s on entity ${target.id}")
                        }, false)
                        1
                    }
                }
            )
        )
    )

private fun physicsRecoilCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("recoil").executes { ctx ->
        val targets = ownedMk42(ctx)
        if (targets.isEmpty()) {
            ctx.source.sendFailure(Component.literal("[SBW physics] no native-root Mk42 session in this dimension"))
            0
        } else {
            val target = targets.first()
            val weaponName = if (target.getGunData("Main") != null) {
                "Main"
            } else {
                target.computed().weapons().keys.firstOrNull { !it.startsWith("@") }
            }
            val gun = weaponName?.let { target.getGunData(it) }
            if (weaponName == null || gun == null) {
                ctx.source.sendFailure(Component.literal("[SBW physics] entity ${target.id} has no primary gun data"))
                0
            } else {
                // 仅用于诊断：沿当前主武器真实炮管射向、在实时世界炮口走后坐桥接，
                // 但不生成弹丸。
                val direction = target.getShootVec(weaponName, 1f)
                val muzzle = target.getShootPos(weaponName, 1f)
                val queued = VehiclePhysics.fireRecoil(target, gun, direction, muzzle, 1)
                ctx.source.sendSuccess({
                    Component.literal("[SBW physics] $weaponName-shot recoil queued=$queued for entity ${target.id}; muzzle=($muzzle)")
                }, false)
                if (queued) 1 else 0
            }
        }
    }

private fun physicsAimCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("aim").then(
        Commands.literal("release").executes { ctx ->
            val targets = ownedMk42(ctx)
            if (targets.isEmpty()) {
                ctx.source.sendFailure(Component.literal("[SBW physics] no native turret session in this dimension"))
                0
            } else {
                val target = targets.first()
                if (VehiclePhysics.debugReleaseTurret(target)) {
                    ctx.source.sendSuccess({
                        Component.literal("[SBW physics] released turret servo override on entity ${target.id}")
                    }, false)
                    1
                } else {
                    ctx.source.sendFailure(Component.literal("[SBW physics] turret servo is not ready for entity ${target.id}"))
                    0
                }
            }
        }.then(
            Commands.argument("turretId", StringArgumentType.word()).executes { ctx ->
                val targets = ownedMk42(ctx)
                if (targets.isEmpty()) {
                    ctx.source.sendFailure(Component.literal("[SBW physics] no native turret session in this dimension"))
                    0
                } else {
                    val target = targets.first()
                    val turretId = StringArgumentType.getString(ctx, "turretId")
                    if (VehiclePhysics.debugReleaseTurret(target, turretId)) {
                        ctx.source.sendSuccess({
                            Component.literal("[SBW physics] released turret[$turretId] servo override on entity ${target.id}")
                        }, false)
                        1
                    } else {
                        ctx.source.sendFailure(Component.literal("[SBW physics] turret[$turretId] servo is not ready for entity ${target.id}"))
                        0
                    }
                }
            }
        )
    ).then(
        Commands.argument("yaw", DoubleArgumentType.doubleArg(-360.0, 360.0)).then(
            Commands.argument("pitch", DoubleArgumentType.doubleArg(-90.0, 90.0)).executes { ctx ->
                val targets = ownedMk42(ctx)
                if (targets.isEmpty()) {
                    ctx.source.sendFailure(Component.literal("[SBW physics] no native turret session in this dimension"))
                    0
                } else {
                    val target = targets.first()
                    val yaw = DoubleArgumentType.getDouble(ctx, "yaw").toFloat()
                    val pitch = DoubleArgumentType.getDouble(ctx, "pitch").toFloat()
                    val queued = VehiclePhysics.debugSetTurretTarget(target, yaw, pitch)
                    if (queued) {
                        ctx.source.sendSuccess({
                            Component.literal("[SBW physics] queued turret servo target yaw=${"%.3f".format(java.util.Locale.ROOT, yaw)} pitch=${"%.3f".format(java.util.Locale.ROOT, pitch)} deg on entity ${target.id}")
                        }, false)
                        1
                    } else {
                        ctx.source.sendFailure(Component.literal("[SBW physics] turret servo is not ready for entity ${target.id}"))
                        0
                    }
                }
            }
        )
    ).then(
        Commands.literal("world").then(
            Commands.argument("worldYaw", DoubleArgumentType.doubleArg(-360.0, 360.0)).then(
                Commands.argument("worldPitch", DoubleArgumentType.doubleArg(-90.0, 90.0)).executes { ctx ->
                    executeWorldAim(ctx, com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.TWO_PLANE)
                }.then(
                    Commands.argument("mode", StringArgumentType.word()).executes { ctx ->
                        val raw = StringArgumentType.getString(ctx, "mode")
                        val mode = when (raw.lowercase(java.util.Locale.ROOT)) {
                            "none" -> com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.NONE
                            "vertical", "v" -> com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.VERTICAL
                            else -> com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType.TWO_PLANE
                        }
                        executeWorldAim(ctx, mode)
                    }
                )
            )
        )
    ).then(
        Commands.literal("turret").then(
            Commands.argument("turretId", StringArgumentType.word()).then(
                Commands.argument("yaw", DoubleArgumentType.doubleArg(-360.0, 360.0)).then(
                    Commands.argument("pitch", DoubleArgumentType.doubleArg(-90.0, 90.0)).executes { ctx ->
                        val targets = ownedMk42(ctx)
                        if (targets.isEmpty()) {
                            ctx.source.sendFailure(Component.literal("[SBW physics] no native turret session in this dimension"))
                            0
                        } else {
                            val target = targets.first()
                            val turretId = StringArgumentType.getString(ctx, "turretId")
                            val yaw = DoubleArgumentType.getDouble(ctx, "yaw").toFloat()
                            val pitch = DoubleArgumentType.getDouble(ctx, "pitch").toFloat()
                            val queued = VehiclePhysics.debugSetTurretTarget(target, yaw, pitch, turretId)
                            if (queued) {
                                ctx.source.sendSuccess({
                                    Component.literal("[SBW physics] queued turret[$turretId] servo target yaw=${"%.3f".format(java.util.Locale.ROOT, yaw)} pitch=${"%.3f".format(java.util.Locale.ROOT, pitch)} deg on entity ${target.id}")
                                }, false)
                                1
                            } else {
                                ctx.source.sendFailure(Component.literal("[SBW physics] turret[$turretId] servo is not ready for entity ${target.id}"))
                                0
                            }
                        }
                    }
                )
            )
        )
    )

private fun executeWorldAim(
    ctx: com.mojang.brigadier.context.CommandContext<CommandSourceStack>,
    mode: com.atsuishio.superbwarfare.data.vehicle.subdata.StabilizerType,
): Int {
    val targets = ownedMk42(ctx)
    if (targets.isEmpty()) {
        ctx.source.sendFailure(Component.literal("[SBW physics] no native turret session in this dimension"))
        return 0
    }
    val target = targets.first()
    val yaw = DoubleArgumentType.getDouble(ctx, "worldYaw").toFloat()
    val pitch = DoubleArgumentType.getDouble(ctx, "worldPitch").toFloat()
    return if (VehiclePhysics.debugSetTurretWorldAim(target, yaw, pitch, mode)) {
        ctx.source.sendSuccess({
            Component.literal(
                "[SBW physics] queued world aim yaw=${"%.2f".format(java.util.Locale.ROOT, yaw)} " +
                    "pitch=${"%.2f".format(java.util.Locale.ROOT, pitch)} deg mode=$mode on entity ${target.id}",
            )
        }, false)
        1
    } else {
        ctx.source.sendFailure(Component.literal("[SBW physics] turret stabilizer is not ready for entity ${target.id}"))
        0
    }
}

private fun physicsTuneCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("tune").then(
        Commands.argument("yawNm", DoubleArgumentType.doubleArg(0.001, 1.0e8)).then(
            Commands.argument("pitchNm", DoubleArgumentType.doubleArg(0.001, 1.0e8)).then(
                Commands.argument("yawDegPerS", DoubleArgumentType.doubleArg(0.001, 720.0)).then(
                    Commands.argument("pitchDegPerS", DoubleArgumentType.doubleArg(0.001, 720.0)).executes { ctx ->
                        val targets = ownedMk42(ctx)
                        if (targets.isEmpty()) {
                            ctx.source.sendFailure(Component.literal("[SBW physics] no native turret Mk42 session in this dimension"))
                            0
                        } else {
                            val target = targets.first()
                            val yawNm = DoubleArgumentType.getDouble(ctx, "yawNm").toFloat()
                            val pitchNm = DoubleArgumentType.getDouble(ctx, "pitchNm").toFloat()
                            val yawRate = DoubleArgumentType.getDouble(ctx, "yawDegPerS").toFloat()
                            val pitchRate = DoubleArgumentType.getDouble(ctx, "pitchDegPerS").toFloat()
                            if (VehiclePhysics.debugTuneServo(target, yawNm, pitchNm, yawRate, pitchRate)) {
                                val format = java.util.Locale.ROOT
                                ctx.source.sendSuccess({
                                    Component.literal("[SBW physics] queued servo tuning yawNm=${"%.1f".format(format, yawNm)} pitchNm=${"%.1f".format(format, pitchNm)} yawDegPerS=${"%.2f".format(format, yawRate)} pitchDegPerS=${"%.2f".format(format, pitchRate)} on entity ${target.id}")
                                }, false)
                                1
                            } else {
                                ctx.source.sendFailure(Component.literal("[SBW physics] turret servo is not ready for entity ${target.id}"))
                                0
                            }
                        }
                    }
                )
            )
        )
    )

private fun physicsDriveCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("drive").then(
        Commands.argument("throttle", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
            Commands.argument("steer", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
                Commands.argument("brake", BoolArgumentType.bool()).then(
                    Commands.argument("ticks", IntegerArgumentType.integer(0, 600)).executes { ctx ->
                        executePhysicsDrive(ctx, vertical = 0.0)
                    }.then(
                        Commands.argument("vertical", DoubleArgumentType.doubleArg(-1.0, 1.0)).executes { ctx ->
                            executePhysicsDrive(ctx, vertical = DoubleArgumentType.getDouble(ctx, "vertical"))
                        }
                    )
                )
            )
        )
    )

private fun executePhysicsDrive(ctx: CommandContext<CommandSourceStack>, vertical: Double): Int {
    val targets = ownedMk42(ctx)
    if (targets.isEmpty()) {
        ctx.source.sendFailure(Component.literal("[SBW physics] no native physics session in this dimension"))
        return 0
    }
    val target = targets.first()
    val throttle = DoubleArgumentType.getDouble(ctx, "throttle")
    val steer = DoubleArgumentType.getDouble(ctx, "steer")
    val brake = BoolArgumentType.getBool(ctx, "brake")
    val ticks = IntegerArgumentType.getInteger(ctx, "ticks")
    return if (VehiclePhysics.debugDrive(target, throttle, steer, brake, ticks, vertical)) {
        ctx.source.sendSuccess({
            Component.literal(
                "[SBW physics] queued drive throttle=${"%.2f".format(java.util.Locale.ROOT, throttle)} steer=${"%.2f".format(java.util.Locale.ROOT, steer)} brake=$brake ticks=$ticks vertical=${"%.2f".format(java.util.Locale.ROOT, vertical)} on entity ${target.id}"
            )
        }, false)
        1
    } else {
        ctx.source.sendFailure(Component.literal("[SBW physics] entity ${target.id} is not a ready driveable physics session"))
        0
    }
}

private fun physicsAirCommand(): ArgumentBuilder<CommandSourceStack, *> =
    Commands.literal("air").then(
        Commands.argument("throttle", DoubleArgumentType.doubleArg(-1.0, 3.0)).then(
            Commands.argument("pitch", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
                Commands.argument("yaw", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
                    Commands.argument("roll", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
                        Commands.argument("vertical", DoubleArgumentType.doubleArg(-1.0, 1.0)).then(
                            Commands.argument("hover", BoolArgumentType.bool()).then(
                                Commands.argument("ticks", IntegerArgumentType.integer(1, 600)).executes { ctx ->
                                    val targets = ownedMk42(ctx)
                                    if (targets.isEmpty()) {
                                        ctx.source.sendFailure(Component.literal("[SBW physics] no native physics session in this dimension"))
                                        0
                                    } else {
                                        val target = targets.first()
                                        val throttle = DoubleArgumentType.getDouble(ctx, "throttle")
                                        val pitch = DoubleArgumentType.getDouble(ctx, "pitch")
                                        val yaw = DoubleArgumentType.getDouble(ctx, "yaw")
                                        val roll = DoubleArgumentType.getDouble(ctx, "roll")
                                        val vertical = DoubleArgumentType.getDouble(ctx, "vertical")
                                        val hover = BoolArgumentType.getBool(ctx, "hover")
                                        val ticks = IntegerArgumentType.getInteger(ctx, "ticks")
                                        if (VehiclePhysics.debugAirFlight(target, throttle, pitch, yaw, roll, vertical, hover, ticks)) {
                                            val loc = java.util.Locale.ROOT
                                            ctx.source.sendSuccess({
                                                Component.literal(
                                                    "[SBW physics] queued air thr=${"%.2f".format(loc, throttle)} pit=${"%.2f".format(loc, pitch)} yaw=${"%.2f".format(loc, yaw)} roll=${"%.2f".format(loc, roll)} vert=${"%.2f".format(loc, vertical)} hover=$hover ticks=$ticks on entity ${target.id}"
                                                )
                                            }, false)
                                            1
                                        } else {
                                            ctx.source.sendFailure(Component.literal("[SBW physics] entity ${target.id} is not a ready air physics session"))
                                            0
                                        }
                                    }
                                }
                            )
                        )
                    )
                )
            )
        )
    )

private fun physicsBodies(context: CommandContext<CommandSourceStack>): Int {
    val level = context.source.level
    val physics = level.physicsLevelOrNull
    if (physics == null || physics.isTaskOfficeClosed) {
        context.source.sendSuccess({ Component.literal("[SBW physics] sbwWorldBodies=0 vehicleDefaultBodies=0 (physics level unavailable)") }, false)
        return 0
    }
    val allBodies = physics.world.pcoList.toList()
    val sbwNames = allBodies
        .mapNotNull { it.name?.takeIf { n -> n.startsWith("sbw_") } }
    val vehicleDefaultCount = allBodies.count { it.owner is VehicleEntity && it.name == "body" }
    context.source.sendSuccess({
        Component.literal("[SBW physics] sbwWorldBodies=${sbwNames.size} vehicleDefaultBodies=$vehicleDefaultCount names=$sbwNames")
    }, false)
    return sbwNames.size
}

private fun CommandContext<CommandSourceStack>.player(): ServerPlayer? = source.entity as? ServerPlayer

private fun CommandContext<CommandSourceStack>.riddenTracked(): VehicleEntity? {
    val riding = player()?.vehicle as? VehicleEntity ?: return null
    return riding.takeIf { it.computed().engineType == EngineType.TRACK }
}

private fun showBulletTerrain(context: CommandContext<CommandSourceStack>): Int {
    val player = context.player() ?: return fail(context, "需要由玩家执行")
    val message = TrackedTerrainDebugService.show(player)
    context.source.sendSuccess({ Component.literal(message) }, false)
    return 1
}

private fun hideBulletTerrain(context: CommandContext<CommandSourceStack>): Int {
    val player = context.player() ?: return fail(context, "需要由玩家执行")
    TrackedTerrainDebugService.hide(player)
    context.source.sendSuccess({ Component.literal("物理调试视图当前未启用，无需关闭") }, false)
    return 1
}

private fun bulletTerrainStatus(context: CommandContext<CommandSourceStack>): Int {
    val player = context.player() ?: return fail(context, "需要由玩家执行")
    for (line in TrackedTerrainDebugService.status(player, context.riddenTracked())) {
        context.source.sendSuccess({ Component.literal(line) }, false)
    }
    return 1
}

private fun ownedMk42(context: CommandContext<CommandSourceStack>): List<VehicleEntity> =
    VehiclePhysics.debugManagedEntities()
        .filter { it.level() === context.source.level }
        .sortedBy { it.distanceToSqr(context.source.position) }

private fun physicsStatus(context: CommandContext<CommandSourceStack>): Int {
    val owned = ownedMk42(context)
    if (owned.isEmpty()) {
        context.source.sendFailure(Component.literal("[SBW physics] no native physics session in this dimension"))
        return 0
    }
    for (vehicle in owned) {
        val d = VehiclePhysics.diagnostic(vehicle) ?: continue
        val q = d.rotation
        val line = buildString {
            append("[SBW physics] type=").append(com.atsuishio.superbwarfare.data.vehicle.VehicleData.getRegistryId(vehicle.type))
            append(" entity=").append(vehicle.id)
            append(" status=").append(d.status)
            append(" ready=").append(d.ready)
            append(" attached=").append(VehiclePhysics.debugAttached(vehicle))
            append(" frame=").append(d.frame)
            append(" active=").append(d.active)
            append(" grounded=").append(d.grounded)
            append(" massKg=").append(d.massKg)
            append(" hullBoxes=").append(d.boxes)
            append(" bodies=").append(d.bodies)
            append(" joints=").append(d.joints)
            if (d.bodies >= 3 && d.turretYawRad.isFinite()) {
                append(" yawDeg=").append("%.4f".format(java.util.Locale.ROOT, Math.toDegrees(d.turretYawRad.toDouble())))
                append(" pitchDeg=").append("%.4f".format(java.util.Locale.ROOT, Math.toDegrees(d.barrelPitchRad.toDouble())))
                append(" nativePitchXDeg=").append("%.4f".format(java.util.Locale.ROOT, Math.toDegrees(d.pitchNativeXRad.toDouble())))
                append(" nativeYawYDeg=").append("%.4f".format(java.util.Locale.ROOT, Math.toDegrees(d.yawNativeYRad.toDouble())))
            }
            if (VehiclePhysics.hasPhysicalBarrelRecoil(vehicle) && d.turretYawRad.isFinite()) {
                append(" recoilM=").append("%.5f".format(java.util.Locale.ROOT, d.barrelRecoilM))
                append(" recoilVelMps=").append("%.4f".format(java.util.Locale.ROOT, d.barrelRecoilVelMps))
                append(" barrelLagDeg=").append("%.4f".format(java.util.Locale.ROOT, Math.toDegrees(d.barrelLagRad.toDouble())))
                append(" recoilLateralM=").append("%.5f".format(java.util.Locale.ROOT, d.recoilLateralErrorM))
                append(" recoilAxis=(").append("%.5f, %.5f, %.5f".format(java.util.Locale.ROOT, d.recoilAxis.x, d.recoilAxis.y, d.recoilAxis.z)).append(")")
                append(" recoilShift=(").append("%.5f, %.5f, %.5f".format(java.util.Locale.ROOT, d.recoilShiftWorld.x, d.recoilShiftWorld.y, d.recoilShiftWorld.z)).append(")")
            }
            if (VehiclePhysics.hasGroundDrive(vehicle)) {
                val r = VehiclePhysics.renderState(vehicle)
                append(" gear=").append(r.gear)
                append(" rpm=").append("%.0f".format(java.util.Locale.ROOT, r.engineRpm))
                append(" wheels=[")
                r.wheels.forEachIndexed { idx, w ->
                    if (idx > 0) append(",")
                    append(if (w.side == com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide.LEFT) "L" else "R")
                    append(w.index)
                    append(":t=").append("%.3f".format(java.util.Locale.ROOT, w.suspensionTravel))
                    append(",s=").append("%.1f".format(java.util.Locale.ROOT, Math.toDegrees(w.steeringAngle.toDouble())))
                    append(",sp=").append("%.2f".format(java.util.Locale.ROOT, w.spin))
                    append(",g=").append(if (w.grounded) 1 else 0)
                }
                append("]")
            }
            append(" pos=(").append("%.6f, %.6f, %.6f".format(java.util.Locale.ROOT, d.position.x, d.position.y, d.position.z)).append(")")
            append(" vel=(").append("%.5f, %.5f, %.5f".format(java.util.Locale.ROOT, d.velocity.x, d.velocity.y, d.velocity.z)).append(")")
            append(" angVel=(").append("%.5f, %.5f, %.5f".format(java.util.Locale.ROOT, d.angularVelocity.x, d.angularVelocity.y, d.angularVelocity.z)).append(")")
            if (q != null) {
                append(" quat=(").append("%.5f, %.5f, %.5f, %.5f".format(java.util.Locale.ROOT, q.x, q.y, q.z, q.w)).append(")")
            }
        }
        context.source.sendSuccess({ Component.literal(line) }, false)
    }
    return owned.size
}

private fun physicsImpulse(context: CommandContext<CommandSourceStack>, impulse: Vec3): Int {
    val targets = ownedMk42(context)
    if (targets.isEmpty()) {
        context.source.sendFailure(Component.literal("[SBW physics] no native-root Mk42 session in this dimension"))
        return 0
    }
    // 施加到最近的己方炮台；测试者可通过传送命令源来指定目标。
    val target = targets.first()
    VehiclePhysics.impulse(target, impulse)
    context.source.sendSuccess({
        Component.literal("[SBW physics] queued impulse (${impulse.x}, ${impulse.y}, ${impulse.z}) N*s on entity ${target.id}")
    }, false)
    return 1
}

private fun fail(context: CommandContext<CommandSourceStack>, message: String): Int {
    context.source.sendFailure(Component.literal(message))
    return 0
}
