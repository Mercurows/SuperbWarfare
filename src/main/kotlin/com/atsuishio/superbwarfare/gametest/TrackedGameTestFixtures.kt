package com.atsuishio.superbwarfare.gametest

import cn.solarmoon.spark_core.physics.PhysicsHost
import cn.solarmoon.spark_core.physics.level.PhysicsLevel
import com.atsuishio.superbwarfare.Mod
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleRuntime
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec
import com.jme3.bullet.objects.PhysicsRigidBody
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.gametest.framework.GameTestInfo
import net.minecraft.gametest.framework.GameTestListener

/** Bare fixtures need the same substep work and unconditional teardown as entity owners. */
internal object TrackedGameTestFixtures {
    private data class Pacing(var tick: Long = Long.MIN_VALUE, var started: Long = 0L)
    private val pacing = java.util.WeakHashMap<net.minecraft.server.level.ServerLevel, Pacing>()

    /** Match ordinary 20 TPS; the headless GameTest loop otherwise outruns the worker. */
    fun pace(helper: GameTestHelper) {
        val level = helper.getLevel()
        val clock = pacing.getOrPut(level) { Pacing() }
        val tick = level.gameTime
        if (clock.tick == tick) return
        val now = System.nanoTime()
        if (clock.started != 0L) {
            val remaining = 50_000_000L - (now - clock.started)
            if (remaining > 0L) java.util.concurrent.locks.LockSupport.parkNanos(remaining)
        }
        clock.tick = tick
        clock.started = System.nanoTime()
    }

    // GameTestHelper exposes no completion hook. Find its sole GameTestInfo by
    // type so this test-only adapter also works with remapped field names.
    private val infoField by lazy {
        GameTestHelper::class.java.declaredFields.single { it.type == GameTestInfo::class.java }
            .apply { isAccessible = true }
    }

    fun onFinished(helper: GameTestHelper, cleanup: () -> Unit) {
        val info = infoField.get(helper) as GameTestInfo
        info.addListener(object : GameTestListener {
            override fun testStructureLoaded(test: GameTestInfo) = Unit
            override fun testPassed(test: GameTestInfo) = cleanup()
            override fun testFailed(test: GameTestInfo) = cleanup()
        })
    }

    fun runtime(
        helper: GameTestHelper, physics: PhysicsLevel, host: PhysicsHost,
        spec: TrackedVehicleSpec, chassis: PhysicsRigidBody,
    ): TrackedVehicleRuntime {
        val runtime = TrackedVehicleRuntime(physics, host, spec, chassis)
        helper.onEachTick { pace(helper) }
        onFinished(helper) {
            runtime.closeAsync().thenCompose { physics.removeBody(chassis) }
                .whenComplete { _, error ->
                    if (error != null) Mod.LOGGER.error("Tracked GameTest fixture cleanup failed", error)
                }
        }
        return runtime
    }
}
