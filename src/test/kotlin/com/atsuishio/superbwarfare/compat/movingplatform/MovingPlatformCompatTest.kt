package com.atsuishio.superbwarfare.compat.movingplatform

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class MovingPlatformCompatTest {
    @Test
    fun sharedSignaturesDoNotExposeBranchTypes() {
        for (type in listOf(MovingPlatformCompat::class.java, BodySupport::class.java, PlatformAssembly::class.java)) {
            for (method in type.declaredMethods) {
                val signature = method.toGenericString()
                for (prefix in listOf("valkyrienskies.", "aeronautics.", "sable.", "net.minecraftforge.", "net.neoforged.")) {
                    assertFalse(prefix in signature, signature)
                }
            }
        }
    }
}
