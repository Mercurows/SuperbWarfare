package com.atsuishio.superbwarfare.compat.valkyrienskies

import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class VSBindingsTest {
    class PartialShip(val shipToWorld: Matrix4dc)

    class IncompatibleShip(val shipToWorld: Matrix4dc) {
        var calls = 0
        fun getWorldToShip(): Matrix4dc {
            calls++
            throw NoSuchMethodError("missing transitive symbol")
        }
    }

    @Test
    fun lateLinkageFailureDisablesOnlyTheAffectedHandle() {
        val reports = mutableListOf<String>()
        val bindings = VSBindings({ name ->
            if (name.endsWith(".ships.Ship")) IncompatibleShip::class.java else throw ClassNotFoundException(name)
        }) { symbol, _ -> reports.add(symbol) }
        val ship = IncompatibleShip(Matrix4d())
        repeat(10) {
            assertNull(bindings.toLocal(ship))
            assertSame(ship.shipToWorld, bindings.toWorld(ship))
        }
        assertEquals(1, ship.calls)
        assertEquals(1, reports.count { it == "getWorldToShip" })
    }

    @Test
    fun missingInverseDoesNotDisableForwardOrRepeatLookup() {
        val reports = mutableListOf<String>()
        var resolutions = 0
        val bindings = VSBindings({ name ->
            resolutions++
            if (name == "org.valkyrienskies.core.api.ships.Ship") PartialShip::class.java
            else throw ClassNotFoundException(name)
        }) { symbol, _ -> reports.add(symbol) }
        val lookups = resolutions
        val ship = PartialShip(Matrix4d().translation(1.0, 2.0, 3.0))
        repeat(100) {
            assertSame(ship.shipToWorld, bindings.toWorld(ship))
            assertNull(bindings.toLocal(ship))
            assertNull(bindings.bounds(ship))
        }
        assertEquals(lookups, resolutions)
        assertEquals(1, reports.count { it == "getWorldToShip" })
        assertEquals(0, reports.count { it == "getShipToWorld" })
    }

    @Test
    fun facadeAndExplosionCacheExposeNoOptionalTypes() {
        for (type in listOf(ValkyrienSkiesCompat::class.java, ValkyrienSkiesCompat.ShipTransformCache::class.java)) {
            val signatures = type.declaredMethods.map { it.toGenericString() } +
                type.declaredFields.map { it.toGenericString() } + type.declaredConstructors.map { it.toGenericString() }
            assertEquals(emptyList<String>(), signatures.filter {
                "org.valkyrienskies." in it || "org.joml.primitives." in it
            })
        }
    }
}
