package com.atsuishio.superbwarfare.block.property

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.StringRepresentable
import net.minecraft.world.phys.Vec3

enum class BlockPart(private val partName: String, val x: Int, val y: Int, val z: Int) : StringRepresentable {
    FLB("flb", 0, 0, 0),
    FRB("frb", 0, 0, 1),
    FLU("flu", 0, 1, 0),
    FRU("fru", 0, 1, 1),
    BLB("blb", 1, 0, 0),
    BRB("brb", 1, 0, 1),
    BLU("blu", 1, 1, 0),
    BRU("bru", 1, 1, 1);

    companion object {
        fun tableCenterOffset(facing: Direction): BlockPos {
            val opposite = BRB.relative(BlockPos.ZERO, facing)
            return BlockPos((1 + opposite.x) / 2, 0, (1 + opposite.z) / 2)
        }

        // Physics may settle a fraction below the floor, including at negative coordinates.
        fun tableOrigin(feet: Vec3, facing: Direction): BlockPos =
            BlockPos.containing(feet.add(.5, .5, .5)).subtract(tableCenterOffset(facing))
    }

    fun relative(pos: BlockPos, direction: Direction): BlockPos {
        return BlockPos(
            when (direction) {
                Direction.WEST, Direction.DOWN, Direction.UP -> pos.offset(x, y, z)
                Direction.NORTH -> pos.offset(-z, y, x)
                Direction.EAST -> pos.offset(-x, y, -z)
                Direction.SOUTH -> pos.offset(z, y, -x)
            }
        )
    }

    fun relativeNegative(pos: BlockPos, direction: Direction): BlockPos {
        return BlockPos(
            when (direction) {
                Direction.WEST, Direction.DOWN, Direction.UP -> pos.offset(-x, -y, -z)
                Direction.NORTH -> pos.offset(z, -y, -x)
                Direction.EAST -> pos.offset(x, -y, z)
                Direction.SOUTH -> pos.offset(-z, -y, x)
            }
        )
    }

    override fun toString(): String {
        return this.partName
    }

    override fun getSerializedName(): String {
        return this.partName
    }
}
