package com.atsuishio.superbwarfare.block

import net.minecraft.world.phys.AABB
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ContainerSpaceTest {
    @Test
    fun `rounds the dynamic bounds outward to whole blocks`() {
        // AABB 不再是对称的旧尺寸盒：这里用 5.3 x 2.4 x 3.1 的实例，中心是方块中心 (0.5, 64.5, 0.5)。
        val space = ContainerSpace.roundOut(
            AABB(0.5 - 2.65, 64.5, 0.5 - 1.55, 0.5 + 2.65, 64.5 + 2.4, 0.5 + 1.55)
        )

        assertEquals(-3, space.min.x)
        assertEquals(64, space.min.y)
        assertEquals(-2, space.min.z)
        assertEquals(3, space.max.x)
        assertEquals(66, space.max.y)
        assertEquals(2, space.max.z)

        assertEquals(7, space.sizeX)
        assertEquals(3, space.sizeY)
        assertEquals(5, space.sizeZ)
        assertEquals("7 x 5 x 3", space.displaySize)
        assertEquals(AABB(-3.0, 64.0, -2.0, 4.0, 67.0, 3.0), space.blockBounds)
    }

    @Test
    fun `keeps exact integer bounds without growing an extra block`() {
        val space = ContainerSpace.roundOut(AABB(-2.0, 64.0, -1.0, 3.0, 66.0, 2.0))

        assertEquals(-2, space.min.x)
        assertEquals(64, space.min.y)
        assertEquals(-1, space.min.z)
        assertEquals(2, space.max.x)
        assertEquals(65, space.max.y)
        assertEquals(1, space.max.z)
        assertEquals(5, space.sizeX)
        assertEquals(2, space.sizeY)
        assertEquals(3, space.sizeZ)
    }

    @Test
    fun `display keeps length width height stable across a quarter turn`() {
        val north = ContainerSpace.roundOut(
            AABB(-2.15, 64.5, -1.05, 3.15, 66.9, 2.05)
        )
        val east = ContainerSpace.roundOut(
            AABB(-1.05, 64.5, -2.15, 2.05, 66.9, 3.15)
        )

        assertEquals("7 x 5 x 3", north.displaySize)
        assertEquals("7 x 5 x 3", east.displaySize)
        // 朝向旋转 90° 只交换 X/Z 的范围，对应方块数量不变。
        assertEquals(north.sizeX, east.sizeZ)
        assertEquals(north.sizeZ, east.sizeX)
        assertEquals(north.sizeY, east.sizeY)
    }

    @Test
    fun `treats an empty axis as one block instead of a negative count`() {
        val space = ContainerSpace.roundOut(AABB(1.0, 2.0, 3.0, 1.0, 2.0, 3.0))

        assertEquals(1, space.sizeX)
        assertEquals(1, space.sizeY)
        assertEquals(1, space.sizeZ)
        assertEquals("1 x 1 x 1", space.displaySize)
    }
}
