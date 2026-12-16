package com.atsuishio.superbwarfare.gametest

import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate

/**
 * Focused entry points for terrain/drive regressions. The shared
 * superbwarfare_physics namespace runs driving and lifecycle scenarios in separate batches.
 * sbw_physics_parked_creep runs only parking scenarios, so a previous failed
 * steering fixture cannot leave bodies in its physics world.
 */
@GameTestHolder("superbwarfare")
@PrefixGameTestTemplate(false)
object TrackedTerrainIsolatedGameTests {
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_brake_seconds", timeoutTicks = 20000)
    fun brakePhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.stopAfterThreePhysicsSeconds(helper, brake = true)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_coast_seconds", timeoutTicks = 20000)
    fun coastPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.stopAfterThreePhysicsSeconds(helper, brake = false)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_forward_seconds", timeoutTicks = 20000)
    fun forwardPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, 0.4f, 0f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_reverse_seconds", timeoutTicks = 20000)
    fun reversePhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, -0.4f, 0f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_right_seconds", timeoutTicks = 20000)
    fun rightSteerPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, 0.4f, 1f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_left_seconds", timeoutTicks = 20000)
    fun leftSteerPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, 0.4f, -1f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_right_pivot_seconds", timeoutTicks = 20000)
    fun rightPivotPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, 0f, 1f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_left_pivot_seconds", timeoutTicks = 20000)
    fun leftPivotPhysicsSeconds(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.driveForFivePhysicsSeconds(helper, 0f, -1f)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_forward_drive", timeoutTicks = 900)
    fun forwardDriveAlone(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.contactMotionDrivesTheHullForward(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_right_steer", timeoutTicks = 900)
    fun rightSteerAlone(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.steeringYawsTheHull(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_left_steer", timeoutTicks = 900)
    fun leftSteerAlone(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.aLeftSteerYawsTheOtherWay(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_right_pivot", timeoutTicks = 900)
    fun rightPivotAlone(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.zeroThrottlePivotsRight(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_left_pivot", timeoutTicks = 900)
    fun leftPivotAlone(helper: GameTestHelper) = TrackedTerrainAndDriveGameTests.zeroThrottlePivotsLeft(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-forward-drive", timeoutTicks = 900)
    fun forwardDrive(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.contactMotionDrivesTheHullForward(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-parked-creep", timeoutTicks = 2000)
    fun parkedCreep(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.aParkedVehicleDoesNotCreep(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_parked_creep", batch = "isolated-parked-creep", timeoutTicks = 20000)
    fun parkedCreepAlone(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.parkedVehicleForThirtyPhysicsSeconds(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-right-steer", timeoutTicks = 900)
    fun rightSteer(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.steeringYawsTheHull(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-left-steer", timeoutTicks = 900)
    fun leftSteer(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.aLeftSteerYawsTheOtherWay(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-flat-drive-stability", timeoutTicks = 1200)
    fun flatDriveStability(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.flatDriveKeepsSuspensionAndBeltTopologyStable(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-fixed-flat-drive-stability", timeoutTicks = 1200)
    fun fixedFlatDriveStability(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.fixedFlatDriveKeepsElevenPlatesPerSide(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-brake", timeoutTicks = 900)
    fun brake(helper: GameTestHelper) =
        TrackedTerrainAndDriveGameTests.brakingCutsTheForwardSpeed(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-fixed-lifecycle", timeoutTicks = 800)
    fun fixedRuntimeLifecycle(helper: GameTestHelper) =
        TrackedVehicleRuntimeGameTests.theProductionRuntimeAssemblesAndTearsDownBothSides(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "superbwarfare_physics", batch = "focused-fixed-rollback", timeoutTicks = 800)
    fun fixedRuntimeRollback(helper: GameTestHelper) =
        TrackedVehicleRuntimeGameTests.aFailedCreateAfterRunsRollsBack(helper)
}
