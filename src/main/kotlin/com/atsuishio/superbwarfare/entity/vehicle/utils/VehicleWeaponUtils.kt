package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.data.gun.ShootParameters
import com.atsuishio.superbwarfare.data.vehicle.subdata.HandLoadedPayload
import com.atsuishio.superbwarfare.entity.projectile.FlareDecoyEntity
import com.atsuishio.superbwarfare.entity.projectile.SmokeDecoyEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.entity.vehicle.turret.VehicleTurretRuntime
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getXRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.getYRotFromVector
import com.atsuishio.superbwarfare.entity.vehicle.utils.VehicleVecUtils.transformPosition
import com.atsuishio.superbwarfare.init.ModItems
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits
import com.atsuishio.superbwarfare.tools.EntityFindUtil.findEntity
import com.atsuishio.superbwarfare.tools.InventoryTool
import com.atsuishio.superbwarfare.tools.RangeTool.calculateFiringSolution
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import kotlin.math.*
import org.joml.Matrix4d
import org.joml.Vector3d

/**
 * 用于处理载具武器瞄准或其他战斗相关方法的工具类
 */
object VehicleWeaponUtils {
    /** The gun converges on the point this far along the gunner's look, metres. */
    private const val AIM_DISTANCE = 512.0

    /** Traverse time the shown lay may lead the solved mount by; covers the round trip and buffer. */
    private const val PREDICTION_LEAD_SECONDS = 0.10f

    /** Hard angular cap (degrees) on client prediction lead so turret OBB and model never drift visibly apart. */
    private const val MAX_PREDICTION_LEAD_DEG = 6.0f

    /**
     * 根据操控者调整载具炮塔角度
     * 
     * @param vehicle 载具
     */
    @JvmStatic
    fun adjustTurretAngle(vehicle: VehicleEntity) {
        if (vehicle.isWreck) return
        val driver = vehicle.getNthEntity(vehicle.turretControllerSeatFor(0))
        val pos = vehicle.barrelPosition
        if (driver != null && pos != null) {
            val aimPos = vehicle.boundingBox.center.add(driver.getViewVector(1f).scale(AIM_DISTANCE))

            val transform = vehicle.getTurretTransform(0, 1f)
            val worldPosition = transformPosition(transform, pos.x, pos.y, pos.z)

            val aimVec = Vec3(worldPosition.x, worldPosition.y, worldPosition.z).vectorTo(aimPos)
            turretAutoAimFromVector(vehicle, aimVec)
        }
    }

    /**
     * 根据方向向量，使炮塔自动瞄准
     * 
     * @param shootVec 需要让炮塔以这个角度发射的向量
     */
    @JvmStatic
    fun turretAutoAimFromVector(vehicle: VehicleEntity, shootVec: Vec3, turretId: String = "") {
        if (vehicle.isWreck) return
        val turret = (if (turretId.isBlank()) vehicle.getTurret(0) else vehicle.turretRuntime(turretId))
            ?: return
        val mount = vehicle.getTurretMountTransformById(turret.def.id, 1f)
        mount.setTranslation(0.0, 0.0, 0.0)
        val local = Matrix4d(mount).invert().transformDirection(
            Vector3d(shootVec.x, shootVec.y, shootVec.z)
        )
        val horizontal = Math.sqrt(local.x * local.x + local.z * local.z)
        val targetYaw = if (horizontal > 1.0E-4) {
            Math.toDegrees(Math.atan2(local.x, local.z)).toFloat()
        } else {
            turret.yaw
        }
        val targetPitch = Math.toDegrees(Math.asin((-local.y).coerceIn(-1.0, 1.0))).toFloat()
        val worldAim = if (shootVec.lengthSqr() > 1.0e-10) shootVec.normalize() else null
        aimTurretLocal(vehicle, turret, targetYaw, targetPitch, worldAim)
    }

    internal fun aimTurretLocal(
        vehicle: VehicleEntity,
        turret: VehicleTurretRuntime,
        targetYaw: Float,
        targetPitch: Float,
        worldAimDir: Vec3? = null,
    ) {
        if (!vehicle.level().isClientSide && vehicle.aimPhysicalTurret(turret, targetYaw, targetPitch, worldAimDir)) {
            return
        }
        var ySpeed = turret.yawSpeed
        var xSpeed = turret.pitchSpeed
        val (yawLow, yawHigh) = vehicle.turretYawRangeFor(turret)
        val (pitchLow, pitchHigh) = vehicle.turretPitchRangeFor(turret)
        val diffY = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.safeYawDelta(
            turret.yaw, targetYaw, yawLow, yawHigh,
        )
        val diffX = targetPitch - turret.pitch

        if (turret.damaged) {
            ySpeed *= 0.2f
            xSpeed *= 0.2f
        }
        if (turret === vehicle.mainTurretRuntime()) {
            val physicalRates = VehiclePhysics.turretRateLimitDegPerTick(vehicle)
            if (physicalRates != null) {
                ySpeed = minOf(ySpeed, physicalRates.first)
                xSpeed = minOf(xSpeed, physicalRates.second)
            }
        }

        turret.pitch = Mth.clamp(turret.pitch + Mth.clamp(0.75f * diffX, -xSpeed, xSpeed), pitchLow, pitchHigh)
        turret.yaw = Mth.clamp(turret.yaw + Mth.clamp(0.75f * diffY, -ySpeed, ySpeed), yawLow, yawHigh)
    }

    /** Commanded traverse allowed in one game tick for the primary physical turret. */
    private fun gunTraversePerTick(vehicle: VehicleEntity): GunLayStep {
        val turret = vehicle.mainTurretRuntime()
        var ySpeed = turret?.yawSpeed ?: 5f
        var xSpeed = turret?.pitchSpeed ?: 5f
        if (turret?.damaged == true) {
            ySpeed *= 0.2f
            xSpeed *= 0.2f
        }
        val physicalRates = VehiclePhysics.turretRateLimitDegPerTick(vehicle)
        if (physicalRates != null) {
            ySpeed = minOf(ySpeed, physicalRates.first)
            xSpeed = minOf(xSpeed, physicalRates.second)
        }
        return GunLayStep(ySpeed, xSpeed, pitchGain = if (physicalRates != null) 1f else 0.75f)
    }

    private fun gunLayLimits(vehicle: VehicleEntity): GunLayLimits {
        val turret = vehicle.mainTurretRuntime() ?: return GunLayLimits(-514f, 514f, -30f, 10f)
        val (yawLow, yawHigh) = vehicle.turretYawRangeFor(turret)
        val (pitchLow, pitchHigh) = vehicle.turretPitchRangeFor(turret)
        return GunLayLimits(
            minYawDeg = yawLow,
            maxYawDeg = yawHigh,
            minPitchDeg = pitchLow,
            maxPitchDeg = pitchHigh,
        )
    }

    /** Whether [gunner]'s turret is shown from a client prediction instead of the server round trip. */
    fun predictsGunLay(vehicle: VehicleEntity, gunner: Entity): Boolean {
        val main = vehicle.mainTurretRuntime() ?: return false
        val seatIndex = vehicle.getSeatIndex(gunner)
        if (seatIndex < 0 || vehicle.isWreck || vehicle.isDroneEngine) return false
        if (!vehicle.seatControlsTurret(seatIndex, main.def.id)) return false
        if (VehiclePhysics.turretRateLimitDegPerTick(vehicle) == null) return false
        // 直接鼠标控炮（1P / 开镜 / 3P 骨骼相机）与自由视角由单权威 TurretFireControl + 物理伺服驱动，
        // 严禁 ClientGunLay 叠加覆写 articulationState 引发 4.8°–6° 互锁死区。
        if (vehicle.level().isClientSide) {
            val mc = com.atsuishio.superbwarfare.tools.mc
            if (mc.options.cameraType == net.minecraft.client.CameraType.FIRST_PERSON ||
                com.atsuishio.superbwarfare.event.ClientEventHandler.zoomVehicle ||
                vehicle.seatHasThirdPersonBone(seatIndex)
            ) {
                return false
            }
            if (gunner is Player && com.atsuishio.superbwarfare.event.ClientEventHandler.isFreeCam(gunner)) {
                return false
            }
        }
        return true
    }

    /**
     * Advances the local gunner's shown lay by [seconds] toward [look] and stores it on [vehicle].
     * 全程使用炮座逆矩阵局部解算 + 安全限位角差，杜绝世界空间欧拉角相减在斜坡/翻车时产生正反馈狂转。
     */
    fun predictGunLay(vehicle: VehicleEntity, look: Vec3, seconds: Float, partialTicks: Float) {
        val main = vehicle.mainTurretRuntime() ?: return
        val mount = VehiclePhysics.solvedArticulationState(vehicle, partialTicks)
        val solved = mount?.let {
            GunAngles(
                Math.toDegrees(it.turretYawRad.toDouble()).toFloat(),
                Math.toDegrees(it.barrelPitchRad.toDouble()).toFloat(),
            )
        }
        val current = vehicle.predictedGunLay
            ?: solved?.let { it.copy(yawDeg = wrapGunYaw(it.yawDeg)) }
            ?: GunAngles(main.yaw, main.pitch)
        vehicle.predictedGunLay = current

        // tickTurrets follows the player's view direction. Use the same target in every frame.
        val hullMount = Matrix4d(vehicle.getTurretMountTransformById(main.def.id, partialTicks))
        hullMount.setTranslation(0.0, 0.0, 0.0)
        val invMount = hullMount.invert()
        val (targetYaw, targetPitch) = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
            .worldDirectionToLocalAngles(Vector3d(look.x, look.y, look.z), invMount, current.yawDeg)
        val limits = gunLayLimits(vehicle)
        val yawDelta = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl.safeYawDelta(
            current.yawDeg, targetYaw, limits.minYawDeg, limits.maxYawDeg,
        )
        // stepGunLay 约定：diffY = current - goal（因此传入 -yawDelta），diffX = goal - current
        val diffY = -yawDelta
        val diffX = targetPitch - current.pitchDeg

        val traverse = gunTraversePerTick(vehicle)
        var next = stepGunLay(
            current, diffY, diffX,
            traverse.scaled(seconds * VehiclePhysicsUnits.TICKS_PER_SECOND.toFloat()),
            limits,
        )
        if (mount != null && solved != null) {
            val lead = predictionLeadLimitDeg(traverse.yawDeg)
            next = reconcileGunLay(next, solved, mount.turretBlockedDirection, mount.barrelBlockedDirection, lead,
                goal = GunAngles(current.yawDeg + yawDelta, targetPitch.coerceIn(limits.minPitchDeg, limits.maxPitchDeg)),
                previous = current, continuousYaw = com.atsuishio.superbwarfare.entity.vehicle.turret.TurretFireControl
                    .isContinuousYaw(limits.minYawDeg, limits.maxYawDeg))
        }
        vehicle.predictedGunLay = next.copy(yawDeg = wrapGunYaw(next.yawDeg))
    }

    internal fun predictionLeadLimitDeg(yawRateDegPerTick: Float): Float = minOf(
        yawRateDegPerTick * VehiclePhysicsUnits.TICKS_PER_SECOND.toFloat() * PREDICTION_LEAD_SECONDS,
        MAX_PREDICTION_LEAD_DEG,
    )

    /**
     * 根据UUID，使炮塔自动瞄准
     * 
     * @param uuid    目标的UUID字符串
     * @param pLiving 操控载具的实体
     */
    @JvmStatic
    fun turretAutoAimFromUuid(vehicle: VehicleEntity, uuid: String?, pLiving: LivingEntity, turretId: String = "") {
        if (vehicle.isWreck) return
        var target = findEntity(vehicle.level(), uuid) ?: return

        if (target.vehicle != null) {
            target = target.vehicle!!
        }

        val targetPos = target.boundingBox.center
        var targetVel = VehiclePhysics.worldMotion(target)

        if (target is LivingEntity) {
            val gravity = target.getAttributeValue(Attributes.GRAVITY)
            targetVel = targetVel.add(0.0, gravity, 0.0)
        }

        if (target is Player) {
            targetVel = targetVel.multiply(2.0, 1.0, 2.0)
        }

        val weaponName = vehicle.weaponNameForTurret(turretId)
        val shootPos = if (weaponName != null) vehicle.getShootPos(weaponName, 1f) else vehicle.getShootPos(pLiving, 1f)
        val shootVec = if (weaponName != null) vehicle.getShootVec(weaponName, 1f) else vehicle.getShootVec(pLiving, 1f)
        val targetVec = calculateFiringSolution(
            shootPos.subtract(
                shootVec.scale(shootPos.distanceTo(pLiving.position()))
            ),
            targetPos,
            targetVel,
            if (weaponName != null) vehicle.getProjectileVelocity(weaponName).toDouble()
            else vehicle.getProjectileVelocity(pLiving).toDouble(),
            if (weaponName != null) vehicle.getProjectileGravity(weaponName).toDouble()
            else vehicle.getProjectileGravity(pLiving).toDouble()
        )
        vehicle.turretAutoAimFromVector(targetVec, turretId)
    }

    /**
     * 发射烟雾诱饵
     * 
     * @param vehicle 载具
     * @param vec3    发射方向
     */
    @JvmStatic
    fun releaseSmokeDecoy(vehicle: VehicleEntity, vec3: Vec3) {
        if (vehicle.decoyInputDown) {
            if (vehicle.decoyCount > 0) {
                for (i in 0..7) {
                    val smokeDecoyEntity = SmokeDecoyEntity(vehicle.level())
                    smokeDecoyEntity.setPos(vehicle.x, vehicle.y + vehicle.bbHeight, vehicle.z)
                    smokeDecoyEntity.decoyShoot(vehicle, vec3.yRot((-78.75f + 22.5f * i) * Mth.DEG_TO_RAD), 4f, 8f)
                    smokeDecoyEntity.deltaMovement.add(vehicle.deltaMovement)
                    vehicle.level().addFreshEntity(smokeDecoyEntity)
                }

                vehicle.level()
                    .playSound(null, vehicle, ModSounds.DECOY_RELEASE.get(), vehicle.soundSource, 1f, 1f)
                vehicle.decoyCount--
                if (vehicle.decoyCount == 0) {
                    vehicle.decoyReloadCoolDown = vehicle.getDecoyReloadTime()
                }
            }
            vehicle.decoyInputDown = false
        }
    }

    /**
     * 发射热诱弹
     *
     * @param vehicle 载具
     */
    @JvmStatic
    fun releaseDecoy(vehicle: VehicleEntity) {
        if (vehicle.decoyInputDown) {
            if (vehicle.decoyCount > 0) {
                val transform = vehicle.getVehicleTransform(1f)
                val worldPositionO = transformPosition(transform, 0.0, 0.0, 0.0)
                val worldPosition = transformPosition(transform, 1.0, -0.2, 0.6)
                val worldPosition2 = transformPosition(transform, -1.0, -0.2, 0.6)

                val shootVecO = Vec3(worldPositionO.x, worldPositionO.y, worldPositionO.z)
                val shootVec1 = Vec3(worldPosition.x, worldPosition.y, worldPosition.z)
                val shootVec2 = Vec3(worldPosition2.x, worldPosition2.y, worldPosition2.z)

                shootDecoy(vehicle, shootVecO.vectorTo(shootVec1).normalize())
                shootDecoy(vehicle, shootVecO.vectorTo(shootVec2).normalize())
                vehicle.decoyCount--
                if (vehicle.decoyCount == 0) {
                    vehicle.decoyReloadCoolDown = vehicle.getDecoyReloadTime()
                }
            }
            vehicle.decoyInputDown = false
        }
    }

    @JvmStatic
    fun shootDecoy(vehicle: VehicleEntity, shootVec: Vec3) {
        val flareDecoyEntity = FlareDecoyEntity(vehicle.level())
        val vehicleMotion = VehiclePhysics.worldMotion(vehicle)

        flareDecoyEntity.setPos(
            vehicle.x + vehicleMotion.x,
            vehicle.y + 0.5 + vehicleMotion.y,
            vehicle.z + vehicleMotion.z
        )
        flareDecoyEntity.decoyShoot(vehicle, shootVec, (vehicleMotion.length() * 0.3f + 0.7).toFloat(), 8f)

        vehicle.level().addFreshEntity(flareDecoyEntity)
        vehicle.level().playSound(
            null,
            vehicle,
            ModSounds.DECOY_RELEASE.get(),
            vehicle.soundSource,
            3f,
            1f
        )
    }

    @JvmStatic
    fun reloadDecoy(vehicle: VehicleEntity) {
        if (vehicle.hasSmokeDecoy()) {
            vehicle.decoyCount = 1
            // 存在创造弹药盒时不消耗诱饵物品
            if (!vehicle.hasCreativeAmmoBoxCached()) {
                InventoryTool.consumeItem(vehicle, ModItems.VEHICLE_SMOKE_AMMO.get(), 1)
            }
        } else {
            if (vehicle.hasCreativeAmmoBoxCached()) {
                vehicle.decoyCount = vehicle.computed().decoyMagazineSize
            } else {
                val decoyMagazineCount = vehicle.decoyItemCount.coerceAtMost(vehicle.computed().decoyMagazineSize)
                vehicle.decoyCount += decoyMagazineCount
                InventoryTool.consumeItem(vehicle, ModItems.FLYING_FLARE_AMMO.get(), decoyMagazineCount)
            }
        }
        vehicle.level().playSound(null, vehicle, ModSounds.DECOY_RELOAD.get(), vehicle.soundSource, 2f, 1f)
    }

    @JvmStatic
    fun tryLoadHandPayload(vehicle: VehicleEntity, payload: HandLoadedPayload, player: Player): Boolean {
        val gun = vehicle.getGunData(payload.weapon) ?: return false
        if (gun.hasEnoughAmmoToShoot(vehicle) || !gun.selectedAmmoConsumer().isAmmoItem(player.mainHandItem)) return false

        val level = vehicle.level()
        if (level is ServerLevel) {
            vehicle.modifyGunData(payload.weapon) { it.reloadAmmo(player) }
            level.playSound(player, vehicle.onPos, SoundEvents.WOOD_PLACE, SoundSource.PLAYERS, 1f, 1f)
        }
        return true
    }

    @JvmStatic
    fun releaseHandPayload(vehicle: VehicleEntity, payload: HandLoadedPayload) {
        if (!vehicle.upInputDown || vehicle.onGround()) return
        val level = vehicle.level() as? ServerLevel ?: return
        val passenger = vehicle.firstPassenger as? Player ?: return
        if (vehicle.getGunData(payload.weapon)?.hasEnoughAmmoToShoot(vehicle) != true) return

        val offset = payload.releaseOffset
        val position = vehicle.transformPosition(vehicle.getVehicleTransform(1f), offset.x, offset.y, offset.z)
        vehicle.modifyGunData(payload.weapon) { gun ->
            gun.shoot(
                ShootParameters(
                    vehicle, passenger, level, Vec3(position.x, position.y, position.z), VehiclePhysics.worldMotion(vehicle),
                    gun, 0.0, false, null, null
                )
            )
        }
        level.playSound(null, vehicle.onPos, SoundEvents.IRON_DOOR_OPEN, SoundSource.PLAYERS, 1f, 1f)
        vehicle.upInputDown = false
    }
}
