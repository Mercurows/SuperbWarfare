package com.atsuishio.superbwarfare.compat.aeronautics

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OptionalPlatformLoadingTest {
    @Test
    fun publicEntrypointsLinkWithoutSable() {
        val loader = javaClass.classLoader
        assertNull(loader.getResource("dev/ryanhcode/sable/sublevel/SubLevel.class"))
        for (name in listOf("Mod", "compat.movingplatform.MovingPlatformCompat", "compat.sable.SableCompatHandler",
            "entity.projectile.FastThrowableProjectile", "tools.CustomExplosion", "client.lighting.GunMuzzleLightHandler")) {
            Class.forName("com.atsuishio.superbwarfare.$name", false, loader).declaredMethods
        }
    }
}
