package com.atsuishio.superbwarfare.entity.vehicle.utils

import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.entity.vehicle.Ac130hEntity
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import com.atsuishio.superbwarfare.init.ModDamageTypes
import com.atsuishio.superbwarfare.init.ModSounds
import com.atsuishio.superbwarfare.init.ModTags
import com.atsuishio.superbwarfare.physics.VehiclePhysics
import com.atsuishio.superbwarfare.tools.VectorTool.calculateY
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Math
import kotlin.math.*

object VehicleEngineUtils {
    @JvmStatic
    fun VehicleEntity.trackEngine(engineInfo: EngineInfo.Track) {
//        val buoyancy = engineInfo.buoyancy
//        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()
//        val wheelRotSpeed = engineInfo.wheelRotSpeed
//        val wheelDifferential = engineInfo.wheelDifferential
//        val trackSpeed = engineInfo.trackRotSpeed
//        val trackDifferential = engineInfo.trackDifferential
//        val maxForwardSpeedRate = engineInfo.maxForwardSpeedRate
//        val maxBackwardSpeedRate = engineInfo.maxBackwardSpeedRate
//        var powerAdd = engineInfo.increment
//        var powerReduce = engineInfo.decrement
//        val steeringSpeed = engineInfo.steeringSpeed
//
//        if (buoyancy != 0.0) {
//            val fluidFloat = buoyancy * VehicleVecUtils.getSubmergedHeight(this)
//            deltaMovement = deltaMovement.add(0.0, fluidFloat, 0.0)
//        }
//
//        val rightDrift = if (drift() && rightInputDown) 0f else 1f
//        val leftDrift = if (drift() && leftInputDown) 0f else 1f
//
//        if (onGround()) {
//
//            var f0 = (if (drift()) 0.95f
//            else 0.54f + 0.25f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat()))
//
//            if (isInFluidType) {
//                f0 -= 3f * VehicleVecUtils.getSubmergedHeight(this).toFloat() * deltaMovement.lengthSqr().toFloat()
//            }
//
//            deltaMovement = deltaMovement.add(
//                getViewVector(1f).normalize()
//                    .scale((if (drift()) 0.001 else 0.05) * deltaMovement.dot(getViewVector(1f)))
//            )
//
//            deltaMovement = deltaMovement.multiply(f0.toDouble(), 0.99, f0.toDouble())
//
//        } else if (isInFluidType) {
//
//            powerAdd *= 0.1f
//            powerReduce *= 0.1f
//
//            val f1 = Mth.clamp(
//                0.9f
//                        + 0.09f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat())
//                        - 4f * deltaMovement.lengthSqr().toFloat()
//                        - VehicleVecUtils.getSubmergedHeight(this).toFloat() * 0.02f, 0f, 0.99f
//            )
//
//            deltaMovement = deltaMovement.add(
//                getViewVector(1f).normalize()
//                    .scale(0.04 * deltaMovement.dot(getViewVector(1f)))
//            )
//            deltaMovement = deltaMovement.multiply(f1.toDouble(), 0.85, f1.toDouble())
//        } else {
//            deltaMovement = deltaMovement.multiply(0.99, 0.99, 0.99)
//        }
//
//        if (level().isClientSide) {
//            if (isInFluidType && deltaMovement.horizontalDistanceSqr() > 0.3162) {
//                addRandomParticle(
//                    ParticleTypes.CLOUD, position().add(
//                        0.0,
//                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
//                        0.0
//                    ),
//                    1f, level(), 0f, (2 + 4 * deltaMovement.length()).toInt()
//                )
//
//                addRandomParticle(
//                    ParticleTypes.BUBBLE_COLUMN_UP, position().add(
//                        0.0,
//                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
//                        0.0
//                    ), 1f, level(), 0f, (2 + 10 * deltaMovement.length()).toInt()
//                )
//
//            }
//        }
//
//        val passenger0 = getActiveDriver()
//
//        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
//            forwardInputDown = false
//            backInputDown = false
//            leftInputDown = false
//            rightInputDown = false
//            power *= 0.95f
//        }
//
//        if (passenger0 == null) {
//            leftInputDown = false
//            rightInputDown = false
//            forwardInputDown = false
//            backInputDown = false
//            power = 0f
//        }
//
//        val maxPower = if (sprintInputDown) 1.25f else (if (power > 1) power - 0.002f else 1f)
//
//        if (forwardInputDown && !backInputDown) {
//            power = Math.min(
//                power + (if (power < 0) powerAdd * 2f else powerAdd) * (maxPower - (Mth.abs(power) / 1.02f)),
//                maxPower
//            )
//        }
//
//        if (backInputDown) {
//            power = Math.max(
//                power - (if (power > 0) powerReduce * 4f else powerReduce) * (maxPower - (Mth.abs(power) / 1.02f)),
//                -1f
//            )
//            if (rightInputDown) {
//                holdTick++
//                deltaRot += steeringSpeed * 0.12f * Math.min(holdTick, 10)
//            } else if (leftInputDown) {
//                holdTick++
//                deltaRot -= steeringSpeed * 0.12f * Math.min(holdTick, 10)
//            } else {
//                holdTick = 0
//            }
//        } else {
//            if (rightInputDown) {
//                holdTick++
//                deltaRot -= steeringSpeed * 0.12f * Math.min(holdTick, 10)
//            } else if (leftInputDown) {
//                holdTick++
//                deltaRot += steeringSpeed * 0.12f * Math.min(holdTick, 10)
//            } else {
//                holdTick = 0
//            }
//        }
//
//        targetSpeed = if (power > 0) {
//            (maxForwardSpeedRate * (1 + xRot / 60)).toDouble()
//        } else {
//            (maxBackwardSpeedRate * (1 - xRot / 60)).toDouble()
//        }
//
//        if (!forwardInputDown && !backInputDown) {
//            power *= 0.96f
//        }
//
//        if (upInputDown) {
//            power *= if (isInFluidType) 0.97f else (if (drift()) 0.96f else 0.6f)
//        }
//
//        if (rightInputDown || leftInputDown) {
//            power *= 0.995f
//        }
//
//        if (level() is ServerLevel) {
//            consumeEnergy(energyCost)
//        }
//
//        deltaRot *= Math.max(0.76f - 0.1f * deltaMovement.horizontalDistance(), 0.3).toFloat()
//
//        val s0 = deltaMovement.dot(getViewVector(1f))
//
//        leftWheelRot = ((leftWheelRot - wheelRotSpeed * s0 * leftDrift) + Mth.clamp(
//            wheelDifferential * deltaRot * leftDrift, -5.0, 5.0
//        )).toFloat()
//        rightWheelRot = ((rightWheelRot - wheelRotSpeed * s0 * rightDrift) - Mth.clamp(
//            wheelDifferential * deltaRot * rightDrift, -5.0, 5.0
//        )).toFloat()
//
//        leftTrack = ((leftTrack - trackSpeed * java.lang.Math.PI * s0 * leftDrift) + Mth.clamp(
//            trackDifferential * java.lang.Math.PI * deltaRot * leftDrift, -5.0, 5.0
//        )).toFloat()
//        rightTrack = ((rightTrack - trackSpeed * java.lang.Math.PI * s0 * rightDrift) - Mth.clamp(
//            trackDifferential * java.lang.Math.PI * deltaRot * rightDrift, -5.0, 5.0
//        )).toFloat()
//
//        val i: Int
//        if (leftWheelDamaged && rightWheelDamaged) {
//            power *= 0.93f
//            i = 0
//        } else if (leftWheelDamaged) {
//            power *= 0.975f
//            i = 3
//        } else if (rightWheelDamaged) {
//            power *= 0.975f
//            i = -3
//        } else {
//            i = 0
//        }
//
//        if (mainEngineDamaged) {
//            power *= 0.96f
//        }
//
//        yRot = (yRot - (if (isInFluidType && !onGround()) 2.5 else 8.0) * deltaRot - i * s0).toFloat()
//
//        if (isInFluidType || onGround()) {
//            deltaMovement =
//                deltaMovement.add(getViewVector(1f).scale((if (drift()) 0.03 else 0.15) * targetSpeed * power))
//        }
    }

    @JvmStatic
    fun VehicleEntity.wheelEngine(engineInfo: EngineInfo.Wheel) {
//        val buoyancy = engineInfo.buoyancy
//        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()
//        val wheelRotSpeed = engineInfo.wheelRotSpeed
//        val wheelDifferential = engineInfo.wheelDifferential
//        val maxForwardSpeedRate = engineInfo.maxForwardSpeedRate
//        val maxBackwardSpeedRate = engineInfo.maxBackwardSpeedRate
//        var powerAdd = engineInfo.increment
//        var powerReduce = engineInfo.decrement
//        var steeringSpeed = engineInfo.steeringSpeed
//
//        val level = level()
//
//        if (buoyancy != 0.0) {
//            val fluidFloat = buoyancy * VehicleVecUtils.getSubmergedHeight(this)
//            deltaMovement = deltaMovement.add(0.0, fluidFloat, 0.0)
//        }
//
//        if (onGround()) {
//            var f0 = (if (drift()) 0.96f
//            else 0.54f + 0.25f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat()))
//
//            if (isInFluidType) {
//                f0 -= 3f * VehicleVecUtils.getSubmergedHeight(this).toFloat() * deltaMovement.lengthSqr().toFloat()
//            }
//
//            deltaMovement = deltaMovement.add(
//                getViewVector(1f).normalize()
//                    .scale((if (drift()) 0.001 else 0.05) * deltaMovement.dot(getViewVector(1f)))
//            )
//
//            deltaMovement = deltaMovement.multiply(f0.toDouble(), 0.99, f0.toDouble())
//        } else if (isInFluidType) {
//            powerAdd *= 0.1f
//            powerReduce *= 0.1f
//
//            val f1 = Mth.clamp(
//                0.9f
//                        + 0.09f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat())
//                        - 4f * deltaMovement.lengthSqr().toFloat()
//                        - VehicleVecUtils.getSubmergedHeight(this).toFloat() * 0.02f, 0f, 0.99f
//            )
//
//            deltaMovement = deltaMovement.add(
//                getViewVector(1f).normalize()
//                    .scale(0.04 * deltaMovement.dot(getViewVector(1f)))
//            )
//            deltaMovement = deltaMovement.multiply(f1.toDouble(), 0.85, f1.toDouble())
//        } else {
//            deltaMovement = deltaMovement.multiply(0.99, 0.99, 0.99)
//        }
//
//        if (level.isClientSide) {
//            if (isInFluidType && deltaMovement.horizontalDistanceSqr() > 0.3162) {
//                addRandomParticle(
//                    ParticleTypes.CLOUD, position().add(
//                        0.0,
//                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
//                        0.0
//                    ),
//                    1f, level(), 0f, (2 + 4 * deltaMovement.length()).toInt()
//                )
//
//                addRandomParticle(
//                    ParticleTypes.BUBBLE_COLUMN_UP, position().add(
//                        0.0,
//                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
//                        0.0
//                    ), 1f, level(), 0f, (2 + 10 * deltaMovement.length()).toInt()
//                )
//
//            }
//        }
//
//        val passenger0 = getActiveDriver()
//
//        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
//            forwardInputDown = false
//            backInputDown = false
//            leftInputDown = false
//            rightInputDown = false
//            power *= 0.95f
//            deltaRot *= 0.5f
//        }
//
//        if (passenger0 == null) {
//            leftInputDown = false
//            rightInputDown = false
//            forwardInputDown = false
//            backInputDown = false
//            power = 0f
//        }
//
//        val maxPower = if (sprintInputDown) 1.3f else (if (power > 1) power - 0.002f else 1f)
//
//        if (forwardInputDown && !backInputDown) {
//            power = Math.min(
//                power + (if (power < 0) powerAdd * 2f else powerAdd) * (maxPower - (Mth.abs(power) / 1.02f)),
//                maxPower
//            )
//        }
//
//        if (backInputDown) {
//            power = Math.max(
//                power - (if (power > 0) powerReduce * 4f else powerReduce) * (maxPower - (Mth.abs(power) / 1.02f)), -1f
//            )
//        }
//
//        targetSpeed = if (power > 0) {
//            (maxForwardSpeedRate * (1 + xRot / 60)).toDouble()
//        } else {
//            (maxBackwardSpeedRate * (1 - xRot / 60)).toDouble()
//        }
//
//        if (!forwardInputDown && !backInputDown) {
//            power *= 0.97f
//        }
//
//        if (upInputDown) {
//            power *= if (isInFluidType) 0.97f else (if (drift()) 0.93f else 0.6f)
//        }
//
//        if (rightInputDown || leftInputDown) {
//            power *= 0.995f
//        }
//
//        if (level is ServerLevel) {
//            consumeEnergy(energyCost)
//        }
//
//        val i: Int
//        if (leftWheelDamaged && rightWheelDamaged) {
//            power *= 0.93f
//            i = 0
//        } else if (leftWheelDamaged) {
//            power *= 0.975f
//            i = 3
//        } else if (rightWheelDamaged) {
//            power *= 0.975f
//            i = -3
//        } else {
//            i = 0
//        }
//
//        if (mainEngineDamaged) {
//            power *= 0.875f
//        }
//
//        if (drift()) {
//            steeringSpeed *= 1.5f
//        }
//
//        if (rightInputDown) {
//            holdTick++
//            deltaRot += steeringSpeed * 0.12f * Math.min(holdTick, 10)
//        } else if (leftInputDown) {
//            holdTick++
//            deltaRot -= steeringSpeed * 0.12f * Math.min(holdTick, 10)
//        } else {
//            holdTick = 0
//        }
//
//        deltaRot *= Math.max(0.78f - 0.25f * deltaMovement.horizontalDistance(), 0.1).toFloat()
//
//        val s0 = deltaMovement.dot(getViewVector(1f))
//
//        leftWheelRot = ((leftWheelRot - wheelRotSpeed * s0) - Mth.clamp(
//            wheelDifferential * deltaRot, -5.0, 5.0
//        ) * deltaMovement.length()).toFloat()
//        rightWheelRot = ((rightWheelRot - wheelRotSpeed * s0) + Mth.clamp(
//            wheelDifferential * deltaRot, -5.0, 5.0
//        ) * deltaMovement.length()).toFloat()
//
//        rudderRot = Mth.clamp(
//            rudderRot - deltaRot,
//            -0.8f,
//            0.8f
//        ) * 0.75f
//
//        yRot = (yRot - Math.max(
//            (if (isInFluidType && !onGround()) 6 else 12) * deltaMovement
//                .horizontalDistance(), 0.0
//        ) * rudderRot * (if (power > 0) 1 else -1) - i * s0).toFloat()
//
//        if ((isInFluidType || onGround())) {
//            deltaMovement =
//                deltaMovement.add(getViewVector(1f).scale((if (drift()) 0.02 else 0.15) * targetSpeed * power))
//        }
    }

    @JvmStatic
    fun VehicleEntity.shipEngine(engineInfo: EngineInfo.Ship) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val buoyancy = engineInfo.buoyancy
        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()
        val maxForwardSpeedRate = engineInfo.maxForwardSpeedRate
        val maxBackwardSpeedRate = engineInfo.maxBackwardSpeedRate
        val powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        val steeringSpeed = engineInfo.steeringSpeed
        val bodyPitchRate = engineInfo.bodyPitchRate

        if (!physicsManaged) {
            if (buoyancy != 0.0) {
                val fluidFloat = buoyancy * VehicleVecUtils.getSubmergedHeight(this)
                deltaMovement = deltaMovement.add(0.0, fluidFloat, 0.0)
            }

            if (onGround()) {
                deltaMovement = deltaMovement.multiply(0.75, 0.99, 0.75)
            } else if (isInFluidType) {
                val f =
                    (0.835f - 0.04f * min(VehicleVecUtils.getSubmergedHeight(this), bbHeight.toDouble()) + 0.005f * Mth.abs(
                        deltaMovement.normalize().dot(getViewVector(1f)).toFloat()
                    ))
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).normalize()
                        .scale(0.04 * deltaMovement.dot(getViewVector(1f)))
                )
                deltaMovement = deltaMovement.multiply(f, 0.85, f)
            } else {
                deltaMovement = deltaMovement.multiply(0.99, 0.99, 0.99)
            }
        }

        if (level().isClientSide && isInFluidType && deltaMovement.horizontalDistanceSqr() > 0.3162) {
            val y = y + VehicleVecUtils.getSubmergedHeight(this) - 0.2
            addRandomParticle(
                ParticleTypes.CLOUD, position().add(
                    0.0,
                    y,
                    0.0
                ),
                1.2f, level(), 0f, (2 + 4 * deltaMovement.length()).toInt()
            )

            addRandomParticle(
                ParticleTypes.BUBBLE_COLUMN_UP, position().add(
                    0.0,
                    y,
                    0.0
                ), 1.2f, level(), 0f, (2 + 10 * deltaMovement.length()).toInt()
            )

            addRandomParticle(
                ParticleTypes.BUBBLE_COLUMN_UP, position().add(
                    -4.5 * lookAngle.x,
                    y - 0.25,
                    -4.5 * lookAngle.z
                ), 0.3f, level(), 0f, (40 * Mth.abs(power)).toInt()
            )

        }

        val passenger0 = getActiveDriver()

        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
            forwardInputDown = false
            backInputDown = false
            power *= 0.95f
        }

        if (passenger0 == null) {
            leftInputDown = false
            rightInputDown = false
            forwardInputDown = false
            backInputDown = false
        }

        val maxPower = if (sprintInputDown) 1.3f else (if (power > 1) power - 0.002f else 1f)

        if (forwardInputDown && !backInputDown) {
            power = Math.min(
                power + (if (power < 0) powerAdd * 2f else powerAdd) * (maxPower - (Mth.abs(power) / 1.02f)),
                maxPower
            )
        }

        if (backInputDown) {
            power = Math.max(
                power - (if (power > 0) powerReduce * 4f else powerReduce) * (maxPower - (Mth.abs(power) / 1.02f)), -1f
            )
        }

        targetSpeed = if (power > 0) {
            maxForwardSpeedRate.toDouble()
        } else {
            maxBackwardSpeedRate.toDouble()
        }

        if (!forwardInputDown && !backInputDown) {
            power *= 0.97f
        }

        if (rightInputDown || leftInputDown) {
            power *= 0.98f
        }

        if (mainEngineDamaged) {
            power *= 0.875f
        }

        if (level() is ServerLevel) {
            consumeEnergy(energyCost)
        }

        if (rightInputDown) {
            holdTick++
            deltaRot -= steeringSpeed * 0.03f * Math.min(holdTick, 40)
        } else if (leftInputDown) {
            holdTick++
            deltaRot += steeringSpeed * 0.03f * Math.min(holdTick, 40)
        } else {
            holdTick = 0
        }

        deltaRot *= Math.max(0.78f - 0.25f * deltaMovement.horizontalDistance(), 0.1).toFloat()

        propellerRot += 2 * power
        rudderRot = Mth.clamp(
            rudderRot - deltaRot,
            -0.8f,
            0.8f
        ) * 0.75f

        if (!physicsManaged) {
            if (isInFluidType || isUnderWater) {
                xRot *= 0.85f
                val direct = (90 - VehicleVecUtils.calculateAngle(deltaMovement, getViewVector(1f)).toFloat()) / 90
                xRot =
                    (xRot - direct * (if (onGround()) 0 else 1) * bodyPitchRate * deltaMovement.horizontalDistance()).toFloat()
                yRot = (yRot - 20 * deltaMovement.horizontalDistance() * deltaRot * (if (power > 0) 1 else -1)).toFloat()
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).scale(0.11 * targetSpeed * power * (if (Mth.abs(power) <= 1) Mth.abs(power) else 1f))
                )

                deltaMovement = deltaMovement.add(
                    getUpVec(1f).scale(
                        deltaMovement.length() * 0.005 * VehicleVecUtils.getSubmergedHeight(this) * Mth.abs(
                            xRot
                        )
                    )
                )
            } else {
                xRot *= 0.99f
            }

            setZRot(roll * 0.95f)
        }
    }

    @JvmStatic
    fun VehicleEntity.helicopterEngine(engineInfo: EngineInfo.Helicopter) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val energyCost = engineInfo.energyCostRate.toInt()
        val throttleTravel = manualFlightAxes?.throttleTravel ?: 1f
        val powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        var pitchSpeed = engineInfo.pitchSpeed
        var yawSpeed = engineInfo.yawSpeed
        var rollSpeed = engineInfo.rollSpeed
        val lift = engineInfo.liftSpeed
        val speed = engineInfo.speed

        if (!physicsManaged) {
            if (onGround()) {
                deltaMovement = deltaMovement.multiply(0.85, 1.0, 0.85)
            } else {
                if (!sympatheticDetonated && (!level().isClientSide || isLocalPilot())) {
                    val rollFactor = if (backInputDown) 0.9f else 0.99f
                    rotateBodyLocalZ(roll * (rollFactor - 1f) * Mth.DEG_TO_RAD)
                }
                val f = Mth.clamp(
                    0.93499f - 0.01 * deltaMovement.lengthSqr() + (0.07 * speed) + 0.001f * Mth.abs(
                        deltaMovement.normalize().dot(getViewVector(1f)).toFloat()
                    ), 0.01, 0.99
                ).toFloat()
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).scale(
                        (if (xRot < 0) -0.001 else (if (xRot > 0) 0.001 else 0.0)) * deltaMovement.length()
                    )
                )
                deltaMovement = deltaMovement.multiply(f.toDouble(), 0.95, f.toDouble())
            }
        }

        if (isInFluidType && tickCount % 4 == 0 && !VehiclePhysics.handlesAirImpacts(this) && VehicleVecUtils.getSubmergedHeight(this) > 0.5 * bbHeight) {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
            hurt(
                ModDamageTypes.causeVehicleStrikeDamage(
                    level().registryAccess(),
                    vehicle,
                    if (getActiveDriver() == null) vehicle else getActiveDriver()
                ), 6 + (20 * ((lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
            )
            crash = true
        }

        val pilot = getActiveDriver()
        val hasPassenger = getPassengers().isNotEmpty()

        val diffX: Float
        val diffZ: Float

        if (health > 0.1f * getMaxHealth()) {
            if (pilot == null) {
                leftInputDown = false
                rightInputDown = false
                forwardInputDown = false
                backInputDown = false
                upInputDown = false
                downInputDown = false

                if (!physicsManaged && !isWreck && (!level().isClientSide || isLocalPilot())) {
                    rotateBodyLocalZ(roll * (0.99f - 1f) * Mth.DEG_TO_RAD)
                    syncEulerFromBody()
                    rotateBodyPitch(-0.5f * deltaMovement.dot(getViewVector(1f)).toFloat() * Mth.DEG_TO_RAD)
                    rotateBodyLocalZ(-0.5f * deltaMovement.dot(getRightVec(1f)).toFloat() * Mth.DEG_TO_RAD)
                    syncEulerFromBody()
                }

                if (!hasPassenger && engineStartOver) {
                    power = Math.max(power * 0.99f, if (onGround()) 0f else 0.048f)
                }
            } else {
                if (hoverMode) {
                    if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                        rotateBodyLocalZ(roll * (0.97f - 1f) * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                        rotateBodyLocalZ(-0.5f * deltaMovement.dot(getRightVec(1f)).toFloat() * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                        rotateBodyPitch(xRot * (0.97f - 1f) * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                        rotateBodyPitch(-0.5f * deltaMovement.dot(getViewVector(1f)).toFloat() * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                    }

                    rollSpeed *= 0.05f
                    yawSpeed *= 0.5f
                    pitchSpeed *= 0.2f

                    if (!physicsManaged) {
                        deltaMovement = deltaMovement.multiply(0.95, 1.0, 0.95)
                    }
                }

                if (rightInputDown) {
                    holdTick++
                    deltaRot -= 1f * Math.min(holdTick, 7) * power
                } else if (leftInputDown) {
                    holdTick++
                    deltaRot += 1f * Math.min(holdTick, 7) * power
                } else {
                    holdTick = 0
                }
                if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                    rotateBodyLocalX(
                        (if (onGround()) 0f else 1.5f) * pitchSpeed * mouseMoveSpeedY * synchedPropellerRot * Mth.DEG_TO_RAD
                    )
                    rotateBodyLocalZ(
                        -rollSpeed * (deltaRot + (if (onGround()) 0f else 0.25f) * mouseMoveSpeedX * synchedPropellerRot) * Mth.DEG_TO_RAD
                    )
                    rotateBodyLocalY(
                        -yawSpeed * Mth.clamp(
                            (if (onGround()) 0.1f else 2f) * mouseMoveSpeedX * synchedPropellerRot + (if (subEngineDamaged) 25 else 0) * synchedPropellerRot,
                            -10f,
                            10f
                        ) * Mth.DEG_TO_RAD
                    )
                    syncEulerFromBody()
                }

                if (onGround()) {
                    hoverMode = false
                    if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                        rotateBodyLocalZ(roll * (0.98f - 1f) * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                        rotateBodyPitch(xRot * (0.98f - 1f) * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                    }
                }
            }

            if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
                power *= 0.995f
                forwardInputDown = false
                backInputDown = false
                engineStart = false
                engineStartOver = false
            } else {
                val up = forwardInputDown
                val down = downInputDown

                if (upInputDown) {
                    upInputDown = false
                    hoverMode = !hoverMode
                }

                if (!engineStart && up) {
                    engineStart = true
                    level().playSound(null, this, engineInfo.engineStartSound, soundSource, 3f, 1f)
                }

                if (up && engineStartOver) {
                    holdPowerTick++
                    power = Math.min(power + 0.0007f * powerAdd * throttleTravel * Math.min(holdPowerTick, 10), 0.12f)
                }

                if (engineStartOver && (down || backInputDown)) {
                    holdPowerTick++
                    val travel = if (down) 1f else throttleTravel
                    val minCollective = when {
                        onGround() -> 0f
                        down || manualFlightAxes != null -> 0.035f / lift
                        else -> 0.058f / lift
                    }
                    power = Math.max(power - 0.001f * powerReduce * travel * Math.min(holdPowerTick, 5), minCollective)
                }

                if (engineStart && !engineStartOver) {
                    power = Math.min(power + 0.0012f * powerAdd, 0.045f)
                }

                if (!(up || down || backInputDown) && engineStartOver) {
                    val force = (if (hoverMode) 0.01f else 0.002f) * deltaMovement.y().toFloat()
                    power = if (deltaMovement.y() < 0) {
                        Math.min(power - force, 0.12f)
                    } else {
                        Math.max(power - (if (onGround()) 0.25f * force else force), 0f)
                    }
                    holdPowerTick = 0
                }
            }
        } else if (engineStartOver) {
            power = Math.max(power - (if (isWreck) 0.0006f else 0.0003f), if (onGround()) 0f else 0.04f)

            if (!onGround()) {
                destroyRot += if (isWreck) 0.2f else 0.06f
            }

            destroyRot *= if (onGround()) 0.99f else 0.994f

            diffX = -15 - xRot
            diffZ = -35 - roll

            if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                rotateBodyPitch(diffX * 0.2f * synchedPropellerRot * Mth.DEG_TO_RAD)
                rotateBodyWorldY(-destroyRot * Mth.DEG_TO_RAD)
                rotateBodyLocalZ(diffZ * 0.75f * synchedPropellerRot * Mth.DEG_TO_RAD)
                syncEulerFromBody()
            }
            if (!physicsManaged) {
                deltaMovement = deltaMovement.add(getViewVector(1f).scale(-0.006f * destroyRot.toDouble()))
            }
        }

        if (mainEngineDamaged) {
            power *= 0.98f
        }

        deltaRot *= 0.9f
        if (!physicsManaged) {
            synchedPropellerRot = Mth.lerp(0.18f, synchedPropellerRot, power)
            propellerRot += 30 * synchedPropellerRot
            synchedPropellerRot *= 0.9995f
        }

        if (engineStart) {
            consumeEnergy(
                (energyCost * 8.3333f * Mth.abs(power)).toInt()
            )
        }

        if (!physicsManaged) {
            deltaMovement = deltaMovement.add(
                getUpVec(1f).scale((synchedPropellerRot * lift * 0.66f).toDouble())
            )
        }

        if (power > 0.04f) {
            engineStart = true
            engineStartOver = true
        }

        if (power < 0.0004f) {
            engineStart = false
            engineStartOver = false
        }
    }

    /** Boost decays by the normal engine's 0.012 power per tick even after the pilot centres the stick. */
    private fun VehicleEntity.manualPowerLimit(boostLimit: Float): Float {
        if (sprintInputDown) return boostLimit
        if (power > 1f) power = (power - 0.012f).coerceAtLeast(1f)
        return power.coerceAtLeast(1f)
    }

    @JvmStatic
    fun VehicleEntity.fpvDroneEngine(engineInfo: EngineInfo.FpvDrone) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val throttleTravel = manualFlightAxes?.throttleTravel ?: 1f
        val energyCost = engineInfo.energyCostRate.toInt()
        val powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        var pitchSpeed = engineInfo.pitchSpeed
        var yawSpeed = engineInfo.yawSpeed
        var rollSpeed = engineInfo.rollSpeed
        val lift = engineInfo.liftSpeed
        val speed = engineInfo.speed

        if (!physicsManaged) {
            if (onGround()) {
                if (!isWreck && (!level().isClientSide || isLocalPilot())) {
                    levelBodyToward(0f, 0f, 0.1f)
                }
                deltaMovement = deltaMovement.multiply(0.85, 1.0, 0.85)
            } else {
                val f = Mth.clamp(0.98 - (0.005 / speed) * (deltaMovement.lengthSqr() * deltaMovement.length()), 0.01, 0.98).toFloat()
                deltaMovement = deltaMovement.multiply(f.toDouble(), f.toDouble(), f.toDouble())
            }
        }

        if (isInFluidType && tickCount % 4 == 0 && !VehiclePhysics.handlesAirImpacts(this) && VehicleVecUtils.getSubmergedHeight(this) > 0.5 * bbHeight) {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
            hurt(
                ModDamageTypes.causeVehicleStrikeDamage(
                    level().registryAccess(),
                    vehicle,
                    if (getActiveDriver() == null) vehicle else getActiveDriver()
                ), 6 + (20 * ((lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
            )
        }

        val pilot = getActiveDriver()

        if (pilot == null) {
            leftInputDown = false
            rightInputDown = false
            forwardInputDown = false
            backInputDown = false
            upInputDown = false
            downInputDown = false
            holdPowerTick = 0

            if (!isWreck) {
                if (!physicsManaged) {
                    deltaMovement = deltaMovement.multiply(0.95, 0.95, 0.95)
                    if (!level().isClientSide || isLocalPilot()) {
                        rotateBodyLocalZ(roll * (0.99f - 1f) * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                        rotateBodyPitch(-0.5f * deltaMovement.dot(getViewVector(1f)).toFloat() * Mth.DEG_TO_RAD)
                        rotateBodyLocalZ(-0.5f * deltaMovement.dot(getRightVec(1f)).toFloat() * Mth.DEG_TO_RAD)
                        syncEulerFromBody()
                    }
                }
                if (!onGround() && energy > energyCost && engineStartOver) {
                    val hoverSynched = ((computed().gravity - deltaMovement.y()) / (lift * 0.5)).toFloat().coerceIn(0.01f, 0.18f)
                    power = Mth.lerp(0.5f, power, hoverSynched)
                    if (!physicsManaged) {
                        synchedPropellerRot = power
                    }
                }
            }
        } else {
            if (hoverMode) {
                if (!physicsManaged) {
                    if (!isWreck && (!level().isClientSide || isLocalPilot())) {
                        levelBodyToward(0f, 0f, 0.04f)
                    }
                    deltaMovement = deltaMovement.multiply(0.95, 0.9, 0.95)
                }
                pitchSpeed *= 0.4f
                rollSpeed *= 0.1f
                yawSpeed *= 0.5f
            }

            if (rightInputDown) {
                holdTick++
                deltaRot -= 0.2f * Math.min(holdTick, 10)
            } else if (leftInputDown) {
                holdTick++
                deltaRot += 0.2f * Math.min(holdTick, 10)
            } else {
                holdTick = 0
            }
            if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                rotateBodyLocalX(
                    (if (onGround()) 0f else 0.85f) * pitchSpeed * mouseMoveSpeedY * Mth.DEG_TO_RAD
                )
                rotateBodyLocalZ(
                    (if (onGround()) 0f else 0.85f) * -rollSpeed * deltaRot * Mth.DEG_TO_RAD
                )
                rotateBodyLocalY(
                    (if (onGround()) 0.02f else 0.85f)* -yawSpeed * mouseMoveSpeedX * Mth.DEG_TO_RAD
                )
                syncEulerFromBody()
            }

            if (onGround()) {
                hoverMode = false
                if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                    rotateBodyLocalZ(roll * (0.98f - 1f) * Mth.DEG_TO_RAD)
                    syncEulerFromBody()
                    rotateBodyPitch(xRot * (0.98f - 1f) * Mth.DEG_TO_RAD)
                    syncEulerFromBody()
                }
            }
        }

        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
            power *= 0.995f
            forwardInputDown = false
            backInputDown = false
            engineStart = false
            engineStartOver = false
        } else {
            val up = forwardInputDown
            val down = downInputDown

            if (upInputDown) {
                upInputDown = false
                hoverMode = !hoverMode
            }

            if (!engineStart && up) {
                engineStart = true
                level().playSound(null, this, engineInfo.engineStartSound, soundSource, 3f, 1f)
            }

            if (up && engineStartOver) {
                holdPowerTick++
                power = Math.min(power + 0.01f * powerAdd * throttleTravel * Math.min(holdPowerTick, 10), 0.18f)
            }

            if (engineStartOver) {
                if (down || backInputDown) {
                    holdPowerTick++
                    val travel = if (down) 1f else throttleTravel
                    power = Math.max(power - 0.005f * powerReduce * travel * Math.min(holdPowerTick, 10), if (onGround()) 0f else 0.06f)
                }
            }

            if (engineStart && !engineStartOver) {
                power = Math.min(power + 0.1f * powerAdd, 0.045f)
            }

            if (!(up || down || backInputDown) && engineStartOver) {
                val hoverLift = if (hoverMode) lift * 0.5f else lift
                val hoverSynched = ((computed().gravity - deltaMovement.y()) / hoverLift).toFloat().coerceIn(0.01f, 0.18f)
                power = Mth.lerp(if (hoverMode) 0.05f else 0.002f, power, hoverSynched)
                holdPowerTick = 0
            }
        }

        deltaRot *= 0.9f
        if (!physicsManaged) {
            synchedPropellerRot = Mth.lerp(0.75f, synchedPropellerRot, power)
            propellerRot += 30 * synchedPropellerRot
            synchedPropellerRot *= 0.9995f
        }

        if (engineStart) {
            consumeEnergy(
                (energyCost * 8.3333f * Mth.abs(power)).toInt()
            )
        }

        if (!physicsManaged) {
            deltaMovement = deltaMovement.add(
                getUpVec(1f).scale((synchedPropellerRot * lift * 0.5f).toDouble())
            )
        }

        if (power > 0.04f) {
            engineStart = true
            engineStartOver = true
        }

        if (power < 0.0001f) {
            engineStart = false
            engineStartOver = false
        }
    }

    @JvmStatic
    fun VehicleEntity.droneEngine(engineInfo: EngineInfo.Drone) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val pitchRate = 0.3f * engineInfo.pitchSpeed
        val rollRate = 0.3f * engineInfo.rollSpeed
        val yawRate = 0.5f * engineInfo.yawSpeed
        val liftFactor = 0.8f * engineInfo.liftSpeed
        val sprint = if (sprintInputDown) engineInfo.sprintMultiply.toFloat() else 1f
        val moveFactor = 0.017f * engineInfo.speed * sprint
        val maxPitch = engineInfo.clampPitch
        val maxRoll = engineInfo.clampRoll
        val upStep = 0.3f * engineInfo.increment
        val downStep = 0.3f * engineInfo.decrement
        val powered = energy > 0
        val engineOn = powered && (!onGround() || upInputDown)

        if (!onGround()) {
            if (engineOn) {
                if (rightInputDown) {
                    holdTick++
                    deltaRot -= rollRate * min(holdTick, 5)
                } else if (leftInputDown) {
                    holdTick++
                    deltaRot += rollRate * min(holdTick, 5)
                } else {
                    holdTick = 0
                }

                if (forwardInputDown) {
                    holdPitchTick++
                    deltaPitch -= pitchRate * min(holdPitchTick, 5)
                } else if (backInputDown) {
                    holdPitchTick++
                    deltaPitch += pitchRate * min(holdPitchTick, 5)
                } else {
                    holdPitchTick = 0
                }
            } else {
                holdTick = 0
                holdPitchTick = 0
                deltaRot = 0f
                deltaPitch = 0f
            }

            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.965, 0.7, 0.965)
            }
        } else {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.8, 1.0, 0.8)
            }
        }

        if (isInWater && tickCount % 4 == 0 && !VehiclePhysics.handlesAirImpacts(this)) {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
            hurt(
                ModDamageTypes.causeVehicleStrikeDamage(
                    level().registryAccess(),
                    vehicle,
                    getActiveDriver() ?: vehicle
                ), 26 + (60 * ((lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
            )
            crash = true
        }

        val up = engineOn && upInputDown
        val down = engineOn && downInputDown
        if (up) {
            holdPowerTick++
            power = min(power + upStep * min(holdPowerTick, 5), 0.2f)
            if (!physicsManaged) {
                deltaMovement = Vec3(deltaMovement.x, min(0.04 * holdPowerTick, 0.8), deltaMovement.z)
            }
        } else if (down) {
            holdPowerTick++
            power = max(power - downStep * min(holdPowerTick, 5), if (onGround()) 0f else 0.06f)
            if (!physicsManaged) {
                deltaMovement = Vec3(deltaMovement.x, max(-0.04 * holdPowerTick, -0.8), deltaMovement.z)
            }
        } else {
            holdPowerTick = 0
        }

        if (!engineOn) {
            power = 0f
        } else if (!(up || down)) {
            val hoverPower = ((computed().gravity - deltaMovement.y()) / liftFactor).toFloat().coerceIn(0.02f, 0.2f)
            power = (power + (hoverPower - power) * 0.1f).coerceIn(0.02f, 0.2f)
        }

        deltaRot *= 0.7f
        deltaPitch *= 0.7f
        if (!physicsManaged) {
            val groundedFactor = if (onGround()) 0.7f else 1f
            val targetPitch = Mth.clamp(xRot * 0.9f * groundedFactor - deltaPitch, -maxPitch, maxPitch)
            val targetRoll = Mth.clamp(roll * groundedFactor - deltaRot, -maxRoll, maxRoll) * 0.9f
            val targetYaw = if (engineOn) yRot + yawRate * mouseMoveSpeedX else yRot
            if (!level().isClientSide || isLocalPilot()) {
                setBodyRotationFromEuler(targetYaw, targetPitch, targetRoll)
            }
        }

        if (engineOn) {
            if (!physicsManaged) {
                val targetYaw = yRot + yawRate * mouseMoveSpeedX
                deltaMovement = deltaMovement.add(0.0, (power * liftFactor).toDouble(), 0.0)
                val yawRad = Mth.wrapDegrees(targetYaw) * Mth.DEG_TO_RAD
                val strafe = deltaRot * moveFactor
                val forward = -deltaPitch * moveFactor
                deltaMovement = deltaMovement.add(
                    (Mth.cos(-yawRad) * strafe + Mth.sin(-yawRad) * forward).toDouble(),
                    0.0,
                    (Mth.sin(yawRad) * strafe + Mth.cos(yawRad) * forward).toDouble()
                )
            }

            if (engineInfo.energyCostRate > 0.0) {
                consumeEnergy((engineInfo.energyCostRate * Mth.abs(power) * 20).toInt())
            }
        } else if (!physicsManaged && !onGround()) {
            if (deltaMovement.y < -0.06) {
                deltaMovement = Vec3(deltaMovement.x, -0.06, deltaMovement.z)
            }
        }

        if (!physicsManaged) {
            synchedPropellerRot = if (engineOn) (power / 0.2f).coerceIn(0f, 1f) else 0f
            propellerRot += 30 * synchedPropellerRot
        }
    }

    @JvmStatic
    fun VehicleEntity.aircraftEngine(engineInfo: EngineInfo.Aircraft) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val throttleTravel = manualFlightAxes?.throttleTravel ?: 1f
        // One attitude owner per tick. Decide before sampling the axes used by drag/lift/thrust.
        val autoLoiter = aircraftLoiterAvailable()
        if (autoLoiter) {
            if (!physicsManaged) aircraftLoiter()
        } else {
            aircraftTerrainAvoidanceCache = null
        }
        var powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        val pitchSpeed = engineInfo.pitchSpeed
        val yawSpeed = engineInfo.yawSpeed
        val rollSpeed = engineInfo.rollSpeed
        val lift = engineInfo.liftSpeed
        val speedRate = engineInfo.speedRate
        val resistance = engineInfo.resistance * if (downInputDown) 1.5 else 1.0
        val clampPitch = engineInfo.clampPitch
        val clampRoll = engineInfo.clampRoll
        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()

        val speedSqr = deltaMovement.lengthSqr()
        val speed = deltaMovement.length()
        val dotViewVector = deltaMovement.dot(getViewVector(1f))
        val normalizeDotViewVector = deltaMovement.normalize().dot(getViewVector(1f))

        if (!physicsManaged) {
            var f = Mth.clamp(
                0.96 - 0.0017 * resistance * speedSqr - 0.00001 * (1 - Mth.abs(normalizeDotViewVector.toFloat())),
                0.01,
                0.99
            ).toFloat()

            if (onGround()) {
                if (isWreck) {
                    deltaMovement = deltaMovement.multiply(0.9, 1.0, 0.9)
                }
                f = 0.497f + 0.45f * Mth.abs(normalizeDotViewVector.toFloat())
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).normalize()
                        .scale(0.05 * dotViewVector)
                )
            } else {
                val forward = dotViewVector > 0
                deltaMovement = deltaMovement.add(
                    getViewVector(1f)
                        .scale((if (forward) 0.04 else -0.04) * dotViewVector)
                )
            }

            deltaMovement = deltaMovement.multiply(f.toDouble(), f.toDouble(), f.toDouble())
        }

        if (isInFluidType && tickCount % 4 == 0 && !VehiclePhysics.handlesAirImpacts(this)) {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
            if (lastTickSpeed > 0.4) {
                hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        level().registryAccess(),
                        this,
                        if (getActiveDriver() == null) this else getActiveDriver()
                    ), (20 * ((lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
                )
            }
            crash = true
        }

        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
            forwardInputDown = false
            backInputDown = false
            engineStart = false
            engineStartOver = false
            power *= 0.996f
            deltaMovement = deltaMovement.multiply(0.998, 1.0, 0.998)
        } else {
            consumeEnergy(energyCost)
        }

        if (health > 0.1f * getMaxHealth()) {
            if (getPassengers().isEmpty() || isInFluidType) {
                leftInputDown = false
                rightInputDown = false
                forwardInputDown = false
                backInputDown = false
                sprintInputDown = false
                downInputDown = false
                if (onGround()) {
                    power *= 0.95f
                    if (!physicsManaged) {
                        deltaMovement = deltaMovement.multiply(0.94, 1.0, 0.94)
                    }
                } else {
                    power *= 0.995f
                    if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                        rotateBodyPitch(0.1f * Mth.DEG_TO_RAD)
                        clampBodyPitch(89f)
                    }
                }
            }

            if (firstPassenger != null) {
                if (!engineStart && forwardInputDown && power > 0.01f) {
                    engineStart = true
                    level().playSound(null, this, engineInfo.engineStartSound, soundSource, 3f, 1f)
                }

                if (sprintInputDown || onGround()) {
                    powerAdd *= 1.6f
                }

                if (energy >= energyCost) {
                    val maxPower = if (manualFlightAxes == null) {
                        if (sprintInputDown || onGround()) 3.0 else if (power > 1f) power - 0.012 else 1.0
                    } else manualPowerLimit(3f).toDouble()

                    if (forwardInputDown) {
                        power = Mth.clamp((power + 0.006f * powerAdd * throttleTravel).toDouble(), -0.1, maxPower.toDouble()).toFloat()
                    }

                    if (backInputDown) {
                        power = Math.max(
                            power - 0.006f * powerReduce * throttleTravel, if (onGround()) -0.2f else 0.025f
                        )
                    }
                }

                if (!onGround()) {
                    if (rightInputDown) {
                        holdTick++
                        deltaRot -= 0.05f * Math.min(holdTick, 12)
                    } else if (leftInputDown) {
                        holdTick++
                        deltaRot += 0.05f * Math.min(holdTick, 12)
                    } else {
                        holdTick = 0
                    }
                } else {
                    holdTick = 0
                }

                // 刹车
                if (downInputDown) {
                    if (onGround()) {
                        power *= 0.92f
                        deltaMovement = deltaMovement.multiply(0.97, 1.0, 0.97)
                    } else {
                        power = Math.max(power * 0.97f, if (onGround()) -0.3f else 0.025f)
                    }

                    if (!physicsManaged) {
                        planeBreak = Math.min(planeBreak + 10, 60f)
                    }
                }
            } else {
                leftInputDown = false
                rightInputDown = false
                forwardInputDown = false
                backInputDown = false
                sprintInputDown = false
                downInputDown = false
            }

            var addY = Mth.clamp(Math.max(0.24f * speed.toFloat(), 0f) * mouseMoveSpeedX, -0.6f, 0.6f)
            if (onGround()) {
                addY = Mth.clamp(Mth.clamp(0.6f * speed.toFloat(), 0f, 0.75f) * mouseMoveSpeedX, -1f, 1f)
            }

            val addX = Mth.clamp(Mth.clamp(dotViewVector - 0.24, 0.1, 0.2).toFloat() * mouseMoveSpeedY * 0.45f, -3.5f, 3.5f)
            val addZ =
                deltaRot - (if (onGround() || Mth.abs(roll) > 60) 0f else 0.02f * (60 - Mth.abs(roll)) / 60) * mouseMoveSpeedX * dotViewVector.toFloat()

            if (!physicsManaged && !autoLoiter && (!level().isClientSide || isLocalPilot())) {
                rotateBodyLocalY(-yawSpeed * addY * Mth.DEG_TO_RAD)
                if (!onGround()) {
                    rotateBodyLocalX(pitchSpeed * addX * Mth.DEG_TO_RAD)
                    clampBodyPitch(clampPitch)

                    if (tickCount > 5) {
                        updateRotation(this)
                    }

                    rotateBodyLocalZ(-rollSpeed * addZ * Mth.DEG_TO_RAD)
                    clampBodyRoll(clampRoll)
                }
                syncEulerFromBody()
            }

            if (!physicsManaged && !autoLoiter && Mth.abs(xRot) < 20 && Mth.abs(mouseMoveSpeedY) < 0.001 && (!level().isClientSide || isLocalPilot())) {
                rotateBodyPitch(0.2f * deltaMovement.y.toFloat() * Mth.DEG_TO_RAD)
                syncEulerFromBody()
                rotateBodyPitch(xRot * (0.98f - 1f) * Mth.DEG_TO_RAD)
                syncEulerFromBody()
            }

            if (!physicsManaged) {
                propellerRot += 30 * power
            }

            // 起落架
            if (engineInfo.hasGear) {
                if (upInputDown) {
                    upInputDown = false
                    if (physicsManaged) {
                        if (!onGround() || gearUp) {
                            gearUp = !gearUp
                        }
                    } else if (synchedGearRot == 0f && !onGround()) {
                        gearUp = true
                    } else if (synchedGearRot == 1f) {
                        gearUp = false
                    }
                }

                if (onGround()) {
                    gearUp = false
                }

                if (!physicsManaged) {
                    synchedGearRot = if (gearUp) {
                        Math.min(synchedGearRot + 0.05f, 1f)
                    } else {
                        Math.max(synchedGearRot - 0.05f, 0f)
                    }
                }
            }

            if (!physicsManaged) {
                val flapX =
                    (1 - (Mth.abs(roll)) / 90) * Mth.clamp(mouseMoveSpeedY * 3, -15f, 15f) - calculateY(
                        roll
                    ) * Mth.clamp(mouseMoveSpeedX * 3, -15f, 15f)

                flap1LRot = Mth.clamp(
                    -flapX - 15 * addZ - planeBreak,
                    -15f,
                    15f
                )
                flap1RRot = Mth.clamp(
                    -flapX + 15 * addZ - planeBreak,
                    -15f,
                    15f
                )
                flap1L2Rot = Mth.clamp(
                    -flapX - 15 * addZ + planeBreak,
                    -15f,
                    15f
                )
                flap1R2Rot = Mth.clamp(
                    -flapX + 15 * addZ + planeBreak,
                    -15f,
                    15f
                )

                flap2LRot = Mth.clamp(flapX - 15 * addZ, -15f, 15f)
                flap2RRot = Mth.clamp(flapX + 15 * addZ, -15f, 15f)

                val flapY =
                    (1 - (Mth.abs(roll)) / 90) * Mth.clamp(mouseMoveSpeedX * 3, -15f, 15f) + calculateY(
                        roll
                    ) * Mth.clamp(mouseMoveSpeedY * 3, -15f, 15f)
                flap3Rot = flapY * 5
            }
        } else {
            power = Math.max(power - if (onGround()) 0.03f else 0.0003f, if (onGround()) 0f else 0.02f)
            if (onGround()) {
                destroyRot *= 0.95f
            } else {
                destroyRot += if (vehicle is Ac130hEntity) {
                    0.02f
                } else {
                    0.1f
                }
            }

            if (!physicsManaged) {
                if ((!level().isClientSide || isLocalPilot())) {
                    val diffX: Float = 90 - xRot
                    rotateBodyPitch(diffX * 0.001f * destroyRot * Mth.DEG_TO_RAD)
                    rotateBodyLocalZ(-destroyRot * Mth.DEG_TO_RAD)
                    syncEulerFromBody()
                }
                deltaMovement = deltaMovement.add(0.0, -0.03, 0.0)
                deltaMovement = deltaMovement.add(0.0, -destroyRot * 0.005, 0.0)
            }
        }

        deltaRot *= 0.9f
        if (!physicsManaged) {
            planeBreak *= 0.8f
        }
        if (onGround()) {
            power *= 0.995f
        }

        if (mainEngineDamaged) {
            power *= 0.96f
        }

        if (subEngineDamaged) {
            power *= 0.96f
        }

        if (!physicsManaged) {
            val flapAngle = ((flap1LRot + flap1RRot + flap1L2Rot + flap1R2Rot) / 50).toDouble()

            if (autoLoiter) {
                liftOffset = 0f
            } else if (xRot > 0 && deltaMovement.y() > 0) {
                liftOffset -= 0.0005f
            } else {
                liftOffset *= 0.95f
            }

            deltaMovement = deltaMovement.add(
                getUpVec(1f).scale(
                    (1 - Mth.abs(
                        deltaMovement.normalize().dot(getUpVec(1f)).toFloat()
                    )) * speed * (0.008 + liftOffset) * lift * (flapAngle + Mth.clamp(
                        4 - 0.25 * Mth.abs(dotViewVector.toFloat()),
                        1.0,
                        4.0
                    ))
                )
            )

            val force = 0.047 * power

            deltaMovement = deltaMovement.add(getViewVector(1f).scale(force * speedRate))
            val vd = 0.05 * deltaMovement.dot(getUpVec(1f).scale(-1.0))
            if (!onGround() && tickCount > 10 && vd > 0.05 && Mth.abs(xRot) < 25) {
                deltaMovement = deltaMovement.add(getViewVector(1f).scale(vd))
            }
        }

        if (power > 0.2f) {
            engineStart = true
            engineStartOver = true
        }

        if (power < 0.0004f) {
            engineStart = false
            engineStartOver = false
        }
    }

    private fun updateRotation(entity: VehicleEntity) {
        // 四元数版：先将机头收敛到速度方向（世界 yaw），再收敛俯仰（局部 X）。
        if (entity.level().isClientSide && !entity.isLocalPilot()) return
        val d0 = entity.deltaMovement.add(0.0, -0.06, 0.0)
        entity.syncEulerFromBody()
        if (Mth.abs(entity.xRot) < 60) {
            val diffY = Mth.wrapDegrees(-VehicleVecUtils.getYRotFromVector(d0) - entity.yRot).toFloat()
            entity.rotateBodyWorldY(-0.002f * diffY * Mth.DEG_TO_RAD)
        }
        entity.syncEulerFromBody()
        if (Mth.abs(entity.xRot) < 90) {
            val diffX = Mth.wrapDegrees(-VehicleVecUtils.getXRotFromVector(d0) - entity.xRot).toFloat()
            entity.rotateBodyPitch(0.01f * diffX * Mth.DEG_TO_RAD)
        }
    }

    @JvmStatic
    fun VehicleEntity.tomEngine(engineInfo: EngineInfo.Tom6) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val throttleTravel = manualFlightAxes?.throttleTravel ?: 1f
        val powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        val pitchSpeed = engineInfo.pitchSpeed
        val yawSpeed = engineInfo.yawSpeed
        val rollSpeed = engineInfo.rollSpeed
        val lift = engineInfo.liftSpeed
        val speedRate = engineInfo.speedRate
        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()

        if (!physicsManaged) {
            val f = Mth.clamp(
                Math.max(
                    (if (onGround()) 0.96f else 1f) - 0.015 * deltaMovement.lengthSqr(), 0.5
                ) + 0.0001f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat()), 0.01, 0.99
            ).toFloat()

            val v0 = deltaMovement.normalize().vectorTo(getViewVector(1f))
            deltaMovement = deltaMovement.add(v0.normalize().scale(deltaMovement.length() * 0.05))

            deltaMovement = deltaMovement.multiply(f.toDouble(), f.toDouble(), f.toDouble())
        }

        if (isInFluidType && tickCount % 4 == 0 && !VehiclePhysics.handlesAirImpacts(this)) {
            if (!physicsManaged) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
            if (lastTickSpeed > 0.4) {
                hurt(
                    ModDamageTypes.causeVehicleStrikeDamage(
                        level().registryAccess(),
                        this,
                        if (getActiveDriver() == null) this else getActiveDriver()
                    ), (20 * ((lastTickSpeed - 0.4) * (lastTickSpeed - 0.4))).toFloat()
                )
            }
        }

        val passenger = getActiveDriver()

        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
            forwardInputDown = false
            backInputDown = false
            engineStart = false
            engineStartOver = false
            power *= 0.996f
        } else {
            consumeEnergy(energyCost)
        }

        if (passenger == null || isInFluidType) {
            leftInputDown = false
            rightInputDown = false
            forwardInputDown = false
            backInputDown = false
            power *= 0.95f
            if (onGround()) {
                if (!physicsManaged) {
                    deltaMovement = deltaMovement.multiply(0.94, 1.0, 0.94)
                }
            } else if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                rotateBodyPitch(0.1f * Mth.DEG_TO_RAD)
                clampBodyPitch(89f)
            }
        } else if (passenger is Player) {

            val maxPower = if (manualFlightAxes != null) manualPowerLimit(2.2f)
                else if (sprintInputDown || onGround()) 2.2f else if (power > 1f) power - 0.012f else 1f

            if (forwardInputDown) {
                power = Mth.clamp(power + 0.02f * powerAdd * throttleTravel, -0.1f, maxPower)
            }

            if (backInputDown) {
                if (onGround()) {
                    deltaMovement = deltaMovement.scale(0.97)
                }
                power = Math.max(power - 0.01f * powerReduce * throttleTravel, if (onGround()) -0.1f else 0.05f)
            }

            val diffY = Math.clamp(-90f, 90f, Mth.wrapDegrees(passenger.getYHeadRot() - yRot))
            val diffX = Math.clamp(-60f, 60f, Mth.wrapDegrees(passenger.xRot - xRot))

            val deltaRoll = Mth.abs(Mth.clamp(roll / 60, -1.5f, 1.5f))

            val addY = Mth.clamp(
                Math.min(
                    (if (onGround()) 1.5f else 0.9f) * Math.max(
                        deltaMovement.length() - 0.06,
                        0.1
                    ).toFloat(), 0.9f
                ) * diffY - 0.5f * deltaRot, -3 * (deltaRoll + 1), 3 * (deltaRoll + 1)
            )
            val addX = Mth.clamp(
                Math.min(Math.max(deltaMovement.length() - 0.1, 0.01).toFloat(), 0.9f) * diffX,
                -4f,
                4f
            )
            val addZ = deltaRot - (if (onGround()) 0f else 0.01f) * diffY * deltaMovement
                .length().toFloat()

            if (!physicsManaged && (!level().isClientSide || isLocalPilot())) {
                // 四元数版：三轴各自积分，不再用 xRot/90 混合 yaw/roll（那是 SO(3) 锁死源头）。
                rotateBodyLocalY(-addY * yawSpeed * Mth.DEG_TO_RAD)
                rotateBodyLocalX(addX * pitchSpeed * Mth.DEG_TO_RAD)
                if (onGround()) {
                    clampBodyPitchRange(-12f, 3f)
                } else {
                    clampBodyPitchRange(-120f, 120f)
                }
                rotateBodyLocalZ(-addZ * rollSpeed * Mth.DEG_TO_RAD)
                syncEulerFromBody()
            }

            if (!forwardInputDown && !backInputDown) {
                power *= 0.995f
            }

            if (!onGround()) {
                if (rightInputDown) {
                    holdTick++
                    deltaRot -= 0.04f * Math.min(holdTick, 20)
                } else if (leftInputDown) {
                    deltaRot += 0.04f * Math.min(holdTick, 20)
                }
            }
        }

        consumeEnergy(energyCost)

        // 自动回正（四元数版）
        if (!physicsManaged && !onGround() && (!level().isClientSide || isLocalPilot())) {
            syncEulerFromBody()
            val xSpeed = 1 + 20 * Mth.abs(xRot / 180)
            val speed = Mth.clamp(Mth.abs(roll) / (90 / xSpeed), 0f, 1f)

            val towardZero = when {
                roll > 0 -> -Math.min(speed, roll)
                roll < 0 -> Math.min(speed, -roll)
                else -> 0f
            }
            rotateBodyLocalZ(towardZero * Mth.DEG_TO_RAD)
        }

        deltaRot *= 0.85f
        if (onGround()) {
            power *= 0.995f
        }

        if (!physicsManaged) {
            deltaMovement = deltaMovement.add(
                getUpVec(1f).scale(
                    deltaMovement
                        .dot(getViewVector(1f)) * 0.022 * lift * (1 + Math.sin((if (onGround()) 25 else 30) * Mth.DEG_TO_RAD))
                )
            )
            deltaMovement = deltaMovement.add(
                getViewVector(1f).scale(
                    0.061 * speedRate * power
                )
            )
        }
    }

    @JvmStatic
    fun VehicleEntity.wheelChairEngine(engineInfo: EngineInfo.WheelChair) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val buoyancy = engineInfo.buoyancy
        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()
        val wheelRotSpeed = engineInfo.wheelRotSpeed
        val wheelDifferential = engineInfo.wheelDifferential.toFloat()
        val maxForwardSpeedRate = engineInfo.maxForwardSpeedRate
        val maxBackwardSpeedRate = engineInfo.maxBackwardSpeedRate
        val powerAdd = engineInfo.increment
        val powerReduce = engineInfo.decrement
        val steeringSpeed = engineInfo.steeringSpeed
        val jumpEnergyCost = engineInfo.jumpEnergyCost

        if (!physicsManaged) {
            if (buoyancy != 0.0) {
                val fluidFloat = buoyancy * VehicleVecUtils.getSubmergedHeight(this)
                deltaMovement = deltaMovement.add(0.0, fluidFloat, 0.0)
            }

            if (onGround()) {
                val f0 = 0.63f + 0.25f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat())
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).normalize()
                        .scale(0.05 * deltaMovement.dot(getViewVector(1f)))
                )
                deltaMovement = deltaMovement.multiply(f0.toDouble(), 0.99, f0.toDouble())
            } else if (isInFluidType) {
                val f1 = 0.74f + 0.09f * Mth.abs(deltaMovement.normalize().dot(getViewVector(1f)).toFloat())
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).normalize()
                        .scale(0.04 * deltaMovement.dot(getViewVector(1f)))
                )
                deltaMovement = deltaMovement.multiply(f1.toDouble(), 0.85, f1.toDouble())
            } else {
                deltaMovement = deltaMovement.multiply(0.99, 0.99, 0.99)
            }
        }
        isSprinting = deltaMovement.horizontalDistance() > 0.15

        val passenger0 = getActiveDriver()
        var diffY = 0f

        if (passenger0 == null) {
            leftInputDown = false
            rightInputDown = false
            forwardInputDown = false
            backInputDown = false
            power = 0f
        } else {
            diffY = Math.clamp(-90f, 90f, Mth.wrapDegrees(passenger0.yHeadRot - yRot))
            if (!physicsManaged) {
                yRot += Mth.clamp(0.4f * diffY, -5f * steeringSpeed, 5f * steeringSpeed)
            }
        }

        if (forwardInputDown) {
            if ((energy <= energyCost || (maxEnergy > 0 && energy <= 0)) && passenger0 is Player) {
                moveWithOutPower(passenger0, true)
            } else {
                power = Math.min(
                    power + (if (power < 0) powerAdd * 2f else powerAdd) * (1 - (power / 1.02f)),
                    (if (sprintInputDown) 2f else 1f)
                )
            }
        }

        if (backInputDown) {
            if (energy <= 0 && passenger0 is Player) {
                moveWithOutPower(passenger0, false)
            } else {
                power = Math.max(
                    power - (if (power > 0) powerReduce * 2f else powerReduce) * (1 - (power / 1.02f)), -1f
                )
            }
        }

        targetSpeed = if (power > 0) {
            (maxForwardSpeedRate * (1 + xRot / 60)).toDouble()
        } else {
            (maxBackwardSpeedRate * (1 - xRot / 60)).toDouble()
        }

        power *= if (power > 0) {
            1 + xRot / 514
        } else {
            1 - xRot / 514
        }

        if (!forwardInputDown && !backInputDown) {
            power *= 0.96f
        }

        if (upInputDown && onGround() && energy > jumpEnergyCost && jumpCoolDown == 0 && engineInfo.canJump) {
            if (passenger0 is ServerPlayer) {
                passenger0.level().playSound(
                    null,
                    passenger0.onPos,
                    ModSounds.WHEEL_CHAIR_JUMP.get(),
                    SoundSource.PLAYERS,
                    1f,
                    1f
                )
            }
            consumeEnergy(jumpEnergyCost)
            if (physicsManaged) {
                val massKg = com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits.massKg(this.mass).toDouble()
                VehiclePhysics.impulse(this, Vec3(0.0, engineInfo.jumpForce * 20.0 * massKg, 0.0))
            } else {
                deltaMovement = deltaMovement.add(getUpVec(1f).scale(engineInfo.jumpForce))
            }
            jumpCoolDown = engineInfo.jumpCoolDown
        }

        if (level() is ServerLevel) {
            consumeEnergy(energyCost)
        }

        val s0 = deltaMovement.dot(getViewVector(1f))
        leftWheelRot =
            (leftWheelRot - 1.25 * wheelRotSpeed * s0).toFloat() - 0.015f * wheelDifferential * Mth.clamp(
                0.4f * diffY,
                -5f,
                5f
            )
        rightWheelRot =
            (rightWheelRot - 1.25 * wheelRotSpeed * s0).toFloat() + 0.015f * wheelDifferential * Mth.clamp(
                0.4f * diffY,
                -5f,
                5f
            )

        if (!physicsManaged && (isInFluidType || onGround())) {
            val water =
                (if (!isInFluidType && !onGround()) 0.05f else (if (isInFluidType && !onGround()) 0.3f else 1f)).toDouble()
            deltaMovement = deltaMovement.add(
                getViewVector(1f).scale(0.15 * water * targetSpeed * power)
            )
        }
    }

    @JvmStatic
    fun VehicleEntity.airShipEngine(engineInfo: EngineInfo.AirShip) {
        val physicsManaged = VehiclePhysics.isManaged(this)
        val buoyancy = engineInfo.buoyancy
        val energyCost = (engineInfo.energyCostRate * Mth.abs(power)).toInt()
        val maxForwardSpeedRate = engineInfo.maxForwardSpeedRate
        val maxBackwardSpeedRate = engineInfo.maxBackwardSpeedRate
        val maxUpSpeedRate = engineInfo.maxUpSpeedRate
        val maxDownSpeedRate = engineInfo.maxDownSpeedRate
        val powerAdd = engineInfo.increment * 0.05f
        val powerReduce = engineInfo.decrement * 0.05f
        val steeringSpeed = engineInfo.steeringSpeed * 0.05f
        val floatHeight = engineInfo.floatHeight
        val sprintMultiply = engineInfo.sprintMultiply

        if (!physicsManaged && buoyancy != 0.0) {
            val fluidFloat = buoyancy * VehicleVecUtils.getSubmergedHeight(this)
            deltaMovement = deltaMovement.add(0.0, fluidFloat, 0.0)
        }

        val hasPassenger = getPassengers().isNotEmpty()

        if (!physicsManaged) {
            if (onGround()) {
                deltaMovement = deltaMovement.multiply(0.8, 1.0, 0.8)
            } else {
                val f = Mth.clamp(
                    0.91499f - 0.01 * deltaMovement.lengthSqr() + 0.07 + 0.031f * Mth.abs(
                        deltaMovement.normalize().dot(getViewVector(1f)).toFloat()
                    ), 0.01, 0.99
                ).toFloat()
                deltaMovement = deltaMovement.add(
                    getViewVector(1f).scale(
                        (if (xRot < 0) -0.001 else (if (xRot > 0) 0.001 else 0.0)) * deltaMovement.length()
                    )
                )
                deltaMovement = deltaMovement.multiply(f.toDouble(), 0.9, f.toDouble())
            }

            if (isInFluidType && tickCount % 4 == 0 && VehicleVecUtils.getSubmergedHeight(this) > 0.5 * bbHeight) {
                deltaMovement = deltaMovement.multiply(0.6, 0.6, 0.6)
            }
        }

        if (level().isClientSide) {
            if (isInFluidType && deltaMovement.horizontalDistanceSqr() > 0.3162) {
                addRandomParticle(
                    ParticleTypes.CLOUD, position().add(
                        0.0,
                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
                        0.0
                    ),
                    1f, level(), 0f, (2 + 4 * deltaMovement.length()).toInt()
                )

                addRandomParticle(
                    ParticleTypes.BUBBLE_COLUMN_UP, position().add(
                        0.0,
                        VehicleVecUtils.getSubmergedHeight(this) - 0.2,
                        0.0
                    ), 1f, level(), 0f, (2 + 10 * deltaMovement.length()).toInt()
                )
            }
        }

        val passenger0 = getActiveDriver()

        if (energy <= energyCost || (maxEnergy > 0 && energy <= 0)) {
            forwardInputDown = false
            backInputDown = false
            leftInputDown = false
            rightInputDown = false
            upInputDown = false
            downInputDown = false
            power *= 0.95f
        }

        if (passenger0 == null) {
            leftInputDown = false
            rightInputDown = false
            forwardInputDown = false
            backInputDown = false
            upInputDown = false
            downInputDown = false
            power = 0f
        }

        val maxPower = if (sprintInputDown) 1.25f else (if (power > 1) power - 0.002f else 1f)

        if (forwardInputDown && !backInputDown) {
            power = Math.min(
                power + (if (power < 0) powerAdd * 2f else powerAdd) * (maxPower - (Mth.abs(power) / 1.02f)),
                maxPower
            )
        }

        if (backInputDown) {
            power = Math.max(
                power - (if (power > 0) powerReduce * 4f else powerReduce) * (maxPower - (Mth.abs(power) / 1.02f)),
                -1f
            )
        }

        if (rightInputDown) {
            holdTick++
            deltaRot -= steeringSpeed * 0.1125f * Math.min(holdTick, 40)
        } else if (leftInputDown) {
            holdTick++
            deltaRot += steeringSpeed * 0.1125f * Math.min(holdTick, 40)
        } else {
            holdTick = 0
        }

        if (!forwardInputDown && !backInputDown) {
            power *= 0.96f
        }

        targetSpeed = if (power > 0) {
            (maxForwardSpeedRate).toDouble() * (if (sprintInputDown) sprintMultiply else 1.0)
        } else {
            (maxBackwardSpeedRate).toDouble()
        }

        if (upInputDown) {
            liftSpeed = Mth.clamp(liftSpeed + 0.05f, -1f, 1f)
        }

        if (downInputDown) {
            liftSpeed = Mth.clamp(liftSpeed - 0.05f, -1f, 1f)
        }

        if (!physicsManaged && health > 0) {
            xRot *= 0.97f
            roll *= 0.97f
        }

        if (health > 0) {
            if (!upInputDown && !downInputDown) {
                liftSpeed *= 0.8f
            }

            liftSpeed -= 0.01f * deltaMovement.y.toFloat()

            if (!physicsManaged && !hasPassenger) {
                val origin = position()
                val rayHit = level().clip(
                    ClipContext(
                        origin,
                        origin.add(0.0, -floatHeight, 0.0),
                        ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.ANY,
                        this
                    )
                )
                val groundY = if (rayHit.type == HitResult.Type.BLOCK) rayHit.location.y else level().minBuildHeight - 1.0
                liftSpeed = if (groundY > level().minBuildHeight) {
                    val distToGround = y - groundY
                    val diff = (distToGround - floatHeight) * 0.05f
                    Math.clamp(liftSpeed - diff.toFloat(), -0.25f, 0.25f)
                } else {
                    Math.max(liftSpeed - 0.025f, -0.25f)
                }
            }
        } else {
            liftSpeed = Math.max(liftSpeed - 0.01f, -3f)
        }

        if (level() is ServerLevel) {
            consumeEnergy(energyCost)
        }

        deltaRot *= Math.max(0.8f - 0.01f * deltaMovement.horizontalDistance(), 0.3).toFloat()

        rudderRot = Mth.clamp(
            rudderRot + deltaRot,
            -1f,
            1f
        ) * 0.85f

        if (!physicsManaged) {
            yRot = (yRot - (if (isInFluidType) 0.5 else 1.0) * deltaRot).toFloat()
            deltaMovement = deltaMovement.add(getViewVector(1f).scale(power * targetSpeed * 0.01))
            deltaMovement = if (liftSpeed >= 0) {
                deltaMovement.add(0.0, maxUpSpeedRate * 0.06 * liftSpeed, 0.0)
            } else {
                deltaMovement.add(0.0, maxDownSpeedRate * 0.06 * liftSpeed, 0.0)
            }
        }
    }

    @JvmStatic
    fun VehicleEntity.moveWithOutPower(player: Player, forward: Boolean) {
        if (VehiclePhysics.isManaged(this)) {
            val massKg = com.atsuishio.superbwarfare.physics.VehiclePhysicsUnits.massKg(this.mass).toDouble()
            val dir = getViewVector(1f).multiply(1.0, 0.0, 1.0)
            val horiz = if (dir.lengthSqr() > 1.0e-6) dir.normalize() else getViewVector(1f)
            VehiclePhysics.impulse(this, horiz.scale((if (forward) 2.2 else -2.2) * massKg))
        } else {
            deltaMovement = deltaMovement.add(getViewVector(1f).scale((if (forward) 0.1f else -0.1f).toDouble()))
        }
        if (player is ServerPlayer) {
            player.level().playSound(null, player.onPos, SoundEvents.BOAT_PADDLE_LAND, SoundSource.PLAYERS, 1f, 1f)
        }
        player.causeFoodExhaustion(0.03f)

        forwardInputDown = false
        backInputDown = false
    }

    /**
     * 查找实体下方半球区域内最近的降落辅助方块位置
     *
     * @param radius 搜索半径
     * @return 辅助方块顶面位置，如果未找到则返回null
     */
    @JvmStatic
    fun VehicleEntity.findNearestLandingPos(radius: Int): Vec3? {
        val world = level()
        val entityPos = blockPosition()
        val landingBlocks = ArrayList<BlockPos?>()

        // 遍历半球区域内的所有方块
        for (x in -radius..radius) {
            for (z in -radius..radius) {
                for (y in -radius..0) { // 只检查实体下方的区域
                    // 检查是否在半球内 (x² + y² + z² ≤ r²)
                    if (x * x + y * y + z * z <= radius * radius) {
                        val checkPos = entityPos.offset(x, y, z)

                        // 检查是否为降落辅助方块
                        if (world.getBlockState(checkPos).`is`(ModTags.Blocks.AUTO_LANDING)) {
                            landingBlocks.add(checkPos)
                        }
                    }
                }
            }
        }

        // 如果没有找到降落辅助方块，返回null
        if (landingBlocks.isEmpty()) {
            return null
        }

        // 按距离排序，找到最近的降落辅助方块
        landingBlocks.sortWith(Comparator.comparingDouble { pos ->
            position().distanceToSqr(pos!!.x + 0.5, (pos.y + 1).toDouble(), pos.z + 0.5)
        })

        return landingBlocks[0]?.center
    }

    @JvmStatic
    fun VehicleEntity.updateAutoLanding(landingTarget: Vec3) {
        // 计算水平方向上的偏移向量 (忽略Y轴)
        val currentPos = position()
        val horizontalOffset = Vec3(
            landingTarget.x - currentPos.x,
            0.0,
            landingTarget.z - currentPos.z
        )

        deltaMovement = deltaMovement.multiply(0.975, 0.99, 0.975)

        // 计算距离和方向
        val horizontalDistance = horizontalOffset.length()
        val horizontalDirection = if (horizontalDistance > 0) horizontalOffset.normalize() else Vec3.ZERO


        // 倾斜平滑因子
        val tiltSmoothingFactor = 0.1f

        val horizontalDistanceNew = horizontalDistance - 5 * deltaMovement.horizontalDistance()

        // 计算需要的倾斜角度 (与距离成正比，但有最大限制)
        // 直升机辅助降落这一块
        // 最大倾斜角度(度)
        val maxTiltAngle = 15.0f
        val targetTilt = Math.min(maxTiltAngle.toDouble(), horizontalDistanceNew * 2).toFloat()

        // 将世界方向转换为本地倾斜方向
        // 需要考虑直升机的当前偏航角(yRot)
        val yawRad = Math.toRadians(-yRot)
        val localDirection = Vec3(
            horizontalDirection.x * Math.cos(yawRad) - horizontalDirection.z * Math.sin(yawRad),
            0.0,
            horizontalDirection.x * Math.sin(yawRad) + horizontalDirection.z * Math.cos(yawRad)
        )

        // 计算目标俯仰和滚转
        val targetXRot = (-localDirection.z * targetTilt).toFloat()
        val targetZRot = (localDirection.x * targetTilt).toFloat()

        // 平滑过渡到目标姿态
        if ((!level().isClientSide || isLocalPilot())) {
            syncEulerFromBody()
            rotateBodyPitch((lerpAngle(xRot, -targetXRot, tiltSmoothingFactor) - xRot) * Mth.DEG_TO_RAD)
            syncEulerFromBody()
            rotateBodyLocalZ((lerpAngle(roll, -targetZRot, tiltSmoothingFactor) - roll) * Mth.DEG_TO_RAD)
        }
    }

    // 角度线性插值方法
    @JvmStatic
    fun lerpAngle(current: Float, target: Float, factor: Float): Float {
        // 处理角度环绕
        var diff = target - current
        while (diff < -180) diff += 360f
        while (diff > 180) diff -= 360f

        return current + diff * factor
    }

    /** Shared ownership gate: spectators never run the controller or its terrain scans. */
    @JvmStatic
    fun VehicleEntity.aircraftLoiterAvailable(): Boolean {
        if (!loiterActive || computed().engineType != EngineType.AIRCRAFT) return false
        if (level().isClientSide && !isLocalPilot()) return false
        if (onGround() || isInFluidType || !engineStartOver || isWreck || getPassengers().isEmpty()) return false
        if (health <= 0.1f * getMaxHealth()) return false
        val info = engineInfo as? EngineInfo.Aircraft ?: return false
        if (energy <= maxOf(1024, (maxOf(2f, power) * info.energyCostRate).toInt())) return false
        val lp = loiterParams
        return lp.x().isFinite() && lp.y().isFinite() && lp.z().isFinite() && lp.w().isFinite()
    }

    /**
     * Left-hand orbit: smooth velocity-course guidance, absolute bank and model-based vertical trim.
     * Runs exactly once, at aircraftEngine entry. Never multiply a bank increment into the old q.
     */
    internal data class LoiterGuidance(
        val yawErrorDeg: Float,
        val altError: Double,
        val targetPitchDeg: Double,
        val targetRollDeg: Double,
        val targetYawRateRadPerS: Double,
        val recommendedPower: Float,
        val avoidanceMouseYOverride: Float,
        val avoidanceBlend: Float,
    )

    internal fun computeLoiterGuidance(vehicle: VehicleEntity): LoiterGuidance {
        // x=centerX, y=centerY(高度), z=centerZ, w=radius
        val lp = vehicle.loiterParams
        val centerX = lp.x().toDouble()
        val altitude = lp.y().toDouble()
        val centerZ = lp.z().toDouble()
        val radius = lp.w().toDouble().coerceAtLeast(15.0)
        val currentYaw = vehicle.getAttitudeYaw(1f).toDouble()

        val dx = vehicle.x - centerX
        val dz = vehicle.z - centerZ
        val horizontalDist = sqrt(dx * dx + dz * dz)
        val radialError = horizontalDist - radius

        // 航向 A：左舷朝向圆心的切线方向（盘旋阶段）
        val tangentYaw = Math.toDegrees(atan2(-dz, -dx))
        val errorTangent = Mth.wrapDegrees(tangentYaw - currentYaw)

        // 航向 B：指向圆心（拦截阶段），圈内时反转180°指向圈外
        val toCenterYaw = Math.toDegrees(atan2(dx, -dz))
        val errorToCenter = Mth.wrapDegrees(toCenterYaw - currentYaw)
        val errorOutward = Mth.wrapDegrees(toCenterYaw + 180.0 - currentYaw)
        val radialYaw = if (radialError < 0) errorOutward else errorToCenter

        val distFromOrbit = abs(radialError)
        val blend = Mth.clamp(1.0 - distFromOrbit / radius, 0.0, 0.8)
        val blendZone = 20.0
        val blendFactor = Mth.clamp((distFromOrbit - blendZone) / blendZone, 0.0, 1.0)
        val effectiveRadial = (1.0 - blend) * blendFactor
        var yawError = (errorTangent * (1.0 - effectiveRadial) + radialYaw * effectiveRadial).toFloat()
        yawError += Mth.clamp(radialError.toFloat() * 0.12f, -35f, 35f)

        var effectiveAltitude = altitude
        var avoidOverride = 0f
        var avoidBlend = 0f
        val info = vehicle.engineInfo as? EngineInfo.Aircraft
        if (info != null) {
            val angles = VehicleVecUtils.quatEulerDegrees(vehicle.getCurrentBodyRotation())
            val velocity = vehicle.deltaMovement
            val cached = vehicle.validAircraftFlightCache()
            val state = AircraftLoiterController.State(
                vehicle.x, vehicle.y, vehicle.z, velocity.x, velocity.y, velocity.z,
                Math.toRadians(angles.y.toDouble()), Math.toRadians(angles.x.toDouble()),
                Math.toRadians(angles.z.toDouble()), vehicle.power.toDouble(),
                cached?.motion ?: AircraftLoiterController.Motion()
            )
            val damageMultiplier = (if (vehicle.mainEngineDamaged) 0.96 else 1.0) *
                (if (vehicle.subEngineDamaged) 0.96 else 1.0)
            val config = AircraftLoiterController.Config(
                centerX, altitude, centerZ, radius,
                vehicle.computed().gravity, info.liftSpeed.toDouble(), info.resistance.toDouble(), info.speedRate.toDouble(),
                info.yawSpeed.toDouble(), info.pitchSpeed.toDouble(), info.rollSpeed.toDouble(),
                info.clampPitch.toDouble(), info.clampRoll.toDouble(), damageMultiplier, vehicle.tickCount > 10,
                powerIncrement = info.increment.toDouble(), powerDecrement = info.decrement.toDouble()
            )
            val avoidance = vehicle.terrainAvoidanceGuidance(state, config, cached)
            if (avoidance != null && avoidance.clearanceAltitude > effectiveAltitude) {
                effectiveAltitude = avoidance.clearanceAltitude
                val climbNeed = (avoidance.clearanceAltitude - vehicle.y).coerceAtLeast(0.0)
                avoidBlend = Mth.clamp((climbNeed / 16.0).toFloat(), 0f, 1f)
                avoidOverride = Mth.clamp((-climbNeed * 1.1).toFloat(), -24f, 0f)
            }
        }

        val altError = effectiveAltitude - vehicle.y
        var targetPitchDeg = Mth.clamp(altError.toFloat() * -0.18f, -24f, 12f).toDouble()
        val powerTarget = if (altError > 0) {
            Mth.clamp(0.9f + altError.toFloat() * 0.005f, 0.9f, 2.0f)
        } else {
            Mth.clamp(0.9f + altError.toFloat() * 0.0005f, 0.5f, 0.9f)
        }
        var nextPower = Mth.lerp(0.05f, vehicle.power, powerTarget)
        if (avoidBlend > 0f) {
            val minPower = Mth.lerp(avoidBlend, 1.1f, 1.8f)
            if (nextPower < minPower) {
                nextPower = Mth.lerp(0.05f, nextPower, minPower)
            }
        }

        val speed = max(12.0, vehicle.deltaMovement.length() * 20.0)
        val baseOrbitYawRate = speed / radius
        val orbitFeedforwardWeight = Mth.clamp(1.0 - distFromOrbit / (radius * 0.65), 0.0, 1.0)
        val yawCorrectionRate = (-Math.toRadians(yawError.toDouble()) * 0.45).coerceIn(-0.45, 0.45)
        val targetYawRate = (yawCorrectionRate + baseOrbitYawRate * orbitFeedforwardWeight).coerceIn(-0.55, 0.55)
        val bankRad = atan((-targetYawRate * speed) / 9.81).coerceIn(-Math.toRadians(34.0), Math.toRadians(34.0))

        return LoiterGuidance(
            yawErrorDeg = yawError,
            altError = altError,
            targetPitchDeg = targetPitchDeg,
            targetRollDeg = Math.toDegrees(bankRad),
            targetYawRateRadPerS = targetYawRate,
            recommendedPower = nextPower,
            avoidanceMouseYOverride = avoidOverride,
            avoidanceBlend = avoidBlend,
        )
    }

    @JvmStatic
    fun VehicleEntity.aircraftLoiter() {
        val info = engineInfo as? EngineInfo.Aircraft ?: return
        val lp = loiterParams
        val angles = VehicleVecUtils.quatEulerDegrees(getCurrentBodyRotation())
        val velocity = deltaMovement
        val cached = validAircraftFlightCache()
        val state = AircraftLoiterController.State(
            x, y, z, velocity.x, velocity.y, velocity.z,
            Math.toRadians(angles.y.toDouble()), Math.toRadians(angles.x.toDouble()),
            Math.toRadians(angles.z.toDouble()), power.toDouble(), cached?.motion ?: AircraftLoiterController.Motion()
        )
        val damageMultiplier = (if (mainEngineDamaged) 0.96 else 1.0) *
            (if (subEngineDamaged) 0.96 else 1.0)
        val config = AircraftLoiterController.Config(
            lp.x().toDouble(), lp.y().toDouble(), lp.z().toDouble(), lp.w().toDouble(),
            computed().gravity, info.liftSpeed.toDouble(), info.resistance.toDouble(), info.speedRate.toDouble(),
            info.yawSpeed.toDouble(), info.pitchSpeed.toDouble(), info.rollSpeed.toDouble(),
            info.clampPitch.toDouble(), info.clampRoll.toDouble(), damageMultiplier, tickCount > 10,
            powerIncrement = info.increment.toDouble(), powerDecrement = info.decrement.toDouble()
        )
        val avoidance = terrainAvoidanceGuidance(state, config, cached)
        val command = AircraftLoiterController.step(state, config, avoidance)
        val next = VehicleVecUtils.eulerToQuaternion(
            Math.toDegrees(command.yaw).toFloat(), Math.toDegrees(command.pitch).toFloat(),
            Math.toDegrees(command.bank).toFloat()
        )
        if (next.isFinite()) {
            setBodyRotationQuaternion(next)
            aircraftTerrainAvoidanceCache = aircraftTerrainAvoidanceCache?.copy(motion = command.motion)
        } else aircraftTerrainAvoidanceCache = null
        power = command.power.toFloat()

        // Discard residual pilot controls BEFORE drag, power, flap and attitude calculations.
        mouseMoveSpeedX = 0f
        mouseMoveSpeedY = 0f
        deltaRot = 0f
        holdTick = 0
        planeBreak = 0f
        leftInputDown = false
        rightInputDown = false
        forwardInputDown = false
        backInputDown = false
        sprintInputDown = false
        downInputDown = false
        // The manual pitch-down lift heuristic can accumulate negative lift; the flight director
        // already predicts vertical forces, so it must not also be subjected to this heuristic.
        liftOffset = 0f
    }

    // ═══════════════════════════════════════════════════════════════
    //  障碍物规避：扫描 -> 锁存安全走廊 -> 统一飞控，不再混合模拟鼠标。
    // ═══════════════════════════════════════════════════════════════

    private const val OA_SCAN_INTERVAL = 5
    private const val OA_SCAN_RANGE = 360.0

    private fun VehicleEntity.validAircraftFlightCache(): AircraftTerrainAvoidance.Cache? {
        val dimension = level().dimension().location().toString()
        // Both latch and angular velocities are instance-local and reset together on discontinuity.
        return aircraftTerrainAvoidanceCache?.takeIf {
            tickCount == it.lastTick + 1 && it.dimension == dimension &&
                (x - it.lastX).pow(2) + (y - it.lastY).pow(2) + (z - it.lastZ).pow(2) < 64.0 * 64.0
        }
    }

    private fun VehicleEntity.terrainAvoidanceGuidance(
        state: AircraftLoiterController.State, config: AircraftLoiterController.Config,
        cached: AircraftTerrainAvoidance.Cache?,
    ): AircraftTerrainAvoidance.Guidance? {
        val level = level()
        val dimension = level.dimension().location().toString()
        val scanNow = cached == null || tickCount - cached.lastScanTick >= OA_SCAN_INTERVAL
        val horizontalSpeed = hypot(state.vx, state.vz)
        val margin = 10.0 + horizontalSpeed * 20.0 * 0.15 + boundingBox.ysize
        // Origin-centred bounding sphere remains conservative while the aircraft rolls/pitches.
        val bodyX = maxOf(abs(boundingBox.minX - x), abs(boundingBox.maxX - x))
        val bodyY = maxOf(abs(boundingBox.minY - y), abs(boundingBox.maxY - y))
        val bodyZ = maxOf(abs(boundingBox.minZ - z), abs(boundingBox.maxZ - z))
        val bodyRadius = sqrt(bodyX * bodyX + bodyY * bodyY + bodyZ * bodyZ)
        fun terrainHeight(bx: Int, bz: Int): Double? {
            // Never load a chunk just to scan it. Unknown cannot clear a known passage.
            return if (!level.hasChunk(bx shr 4, bz shr 4)) null
            else level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz).toDouble()
        }
        val previous = cached?.guidance
        val observations = if (scanNow) {
            AircraftTerrainAvoidance.scanFlightPath(state, config, previous, margin, OA_SCAN_RANGE, bodyRadius, ::terrainHeight)
        } else emptyList()
        val tailClearance = maxOf(20.0, bodyRadius + horizontalSpeed * OA_SCAN_INTERVAL)
        val guidance = AircraftTerrainAvoidance.update(previous, state, observations, tailClearance) {
            previous == null || AircraftTerrainAvoidance.isPassageClear(state, previous, bodyRadius, ::terrainHeight)
        }
        aircraftTerrainAvoidanceCache = AircraftTerrainAvoidance.Cache(guidance, tickCount,
            if (scanNow) tickCount else cached!!.lastScanTick, dimension, x, y, z)
        return guidance
    }
}
