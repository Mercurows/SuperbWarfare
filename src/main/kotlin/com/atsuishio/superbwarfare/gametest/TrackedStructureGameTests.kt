package com.atsuishio.superbwarfare.gametest

import com.atsuishio.superbwarfare.Mod
import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraftforge.gametest.GameTestHolder
import net.minecraftforge.gametest.PrefixGameTestTemplate

/** Basic production assembly/lifecycle only. Driving scenarios are tested by the user. */
@GameTestHolder(Mod.MODID)
@PrefixGameTestTemplate(false)
object TrackedStructureGameTests {
    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-assembly", timeoutTicks = 800)
    fun completeAssembly(helper: GameTestHelper) =
        TrackedVehicleRuntimeGameTests.theProductionRuntimeAssemblesAndTearsDownBothSides(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-close", timeoutTicks = 800)
    fun repeatedClose(helper: GameTestHelper) = TrackedVehicleRuntimeGameTests.closingTwiceIsIdempotent(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-wheel-rollback", timeoutTicks = 800)
    fun wheelFailureRollback(helper: GameTestHelper) = TrackedVehicleRuntimeGameTests.aFailedCreateRollsBackTheWheels(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-run-rollback", timeoutTicks = 800)
    fun runFailureRollback(helper: GameTestHelper) = TrackedVehicleRuntimeGameTests.aFailedCreateAfterRunsRollsBack(helper)

    @JvmStatic
    @GameTest(template = "empty", templateNamespace = "sbw_physics_structure", batch = "structure-end-rollback", timeoutTicks = 800)
    fun endFailureRollback(helper: GameTestHelper) = TrackedVehicleRuntimeGameTests.aFailedCreateBeforeEndJointsRollsBack(helper)
}
