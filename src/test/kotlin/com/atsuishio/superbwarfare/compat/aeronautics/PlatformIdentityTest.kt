package com.atsuishio.superbwarfare.compat.aeronautics

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class PlatformIdentityTest {
    @Test
    fun replacementAndReloadNeverReuseKeys() {
        val index = PlatformIdentity("test")
        val uuid = UUID(1, 2)
        val first = Any()
        val key = index.key(uuid, first)
        assertEquals(key, index.key(uuid, first))
        assertNotEquals(key, index.key(UUID(3, 2), first))
        val next = Any()
        val replacement = index.key(uuid, next)
        assertNull(index.owner(key))
        assertTrue(index.matches(replacement, next))
        index.retain(emptySet())
        assertFalse(index.matches(replacement, next))
        assertNotEquals(replacement, index.key(uuid, next))
    }
}
