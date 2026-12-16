package com.atsuishio.superbwarfare.physics.tracked

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Equal-duration comparisons of the complete production mechanism. These are
 * load/structure checks, not driving tests or a complete-worker benchmark. */
class TrackedCadenceComparisonTest {
    @ParameterizedTest(name = "flat load at {0} Hz")
    @ValueSource(ints = [240, 60])
    fun flatLoadAndIndependentSuspensionRetainOriginalGates(hz: Int) =
        TrackedNativeMechanismTest().loaded(bent = false, hz = hz)

    @ParameterizedTest(name = "ten real folds at {0} Hz")
    @ValueSource(ints = [240, 60])
    fun tenRealFoldsRetainOriginalGates(hz: Int) =
        TrackedNativeMechanismTest().loaded(bent = true, hz = hz)
}
