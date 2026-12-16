package com.atsuishio.superbwarfare.physics.tracked

import cn.solarmoon.spark_core.physics.body.CollisionGroups
import cn.solarmoon.spark_core.physics.body.collideWithOwnerGroups
import com.jme3.bullet.collision.PhysicsCollisionObject

/** Collision masks shared by the envelope runtime and its native fixtures. */
internal object TrackedEnvelopeCollision {
    /** The envelope is a stationary support surface, not circulating material.
     * Wheel contact carries pressure; material traction is at belt/terrain.
     * Tangential wheel friction would wedge the fixed incline against its wheel. */
    const val CONTINUOUS_WHEEL_FRICTION = 0f

    /** Road wheels load the belt through unilateral contact, never terrain. */
    fun continuousWheel(role: TrackWheelRole): Masks = if (role == TrackWheelRole.SUPPORT)
        Masks(CollisionGroups.WHEEL, CollisionGroups.TRACK_LINK, CollisionGroups.TRACK_LINK)
    else Masks(CollisionGroups.WHEEL, CollisionGroups.NONE, CollisionGroups.NONE)

    /** All material links may contact every wheel; never pin a plate to a wheel ordinal. */
    fun closedWheel(): Masks = Masks(CollisionGroups.WHEEL, CollisionGroups.TRACK_LINK, CollisionGroups.TRACK_LINK)

    fun closedLink(): Masks = Masks(CollisionGroups.TRACK_LINK,
        TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.WHEEL or CollisionGroups.CHASSIS,
        TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.WHEEL)

    /** Both halves of the same-owner OR filter must exclude wheel/ground pairs. */
    fun terrain(wheelTerrainContact: Boolean): Masks = Masks(TrackedTerrainCollision.TERRAIN_MESH,
        CollisionGroups.NONE, CollisionGroups.CHASSIS or CollisionGroups.TRACK_LINK or supportGroupMask() or
            (if (wheelTerrainContact) CollisionGroups.WHEEL else 0))

    private const val SUPPORT_WHEEL_GROUP_BASE: Int = 1 shl 8
    private const val SUPPORT_WHEELS_PER_SIDE = 6
    private const val SUPPORT_SIDE_COUNT = 2
    private const val SUPPORT_WHEEL_GROUP_MASK: Int =
        ((1 shl (SUPPORT_WHEELS_PER_SIDE * SUPPORT_SIDE_COUNT)) - 1) shl 8

    fun supportWheelGroup(side: TrackedSide, ordinal: Int): Int {
        require(ordinal in 0 until SUPPORT_WHEELS_PER_SIDE) {
            "tracked envelope supports exceed collision group capacity: side=$side ordinal=$ordinal"
        }
        val sideOrdinal = if (side == TrackedSide.LEFT) 0 else 1
        return SUPPORT_WHEEL_GROUP_BASE shl (sideOrdinal * SUPPORT_WHEELS_PER_SIDE + ordinal)
    }

    fun supportGroupMask(): Int = SUPPORT_WHEEL_GROUP_MASK

    fun isSupportWheelGroup(group: Int): Boolean = group and SUPPORT_WHEEL_GROUP_MASK != 0

    data class Masks(val collisionGroup: Int, val groups: Int, val ownerGroups: Int) {
        fun applyTo(body: PhysicsCollisionObject) {
            body.collisionGroup = collisionGroup
            body.setCollideWithGroups(groups)
            body.collideWithOwnerGroups = ownerGroups
        }
    }

    fun wheel(fixedBottom: Boolean, side: TrackedSide, role: TrackWheelRole, supportOrdinal: Int = -1): Masks {
        val supportContact = fixedBottom && role == TrackWheelRole.SUPPORT
        val pairGroup = if (supportContact) supportWheelGroup(side, supportOrdinal) else CollisionGroups.NONE
        return Masks(
            collisionGroup = if (supportContact) pairGroup else CollisionGroups.WHEEL,
            groups = if (supportContact) pairGroup
                else if (fixedBottom) TrackedTerrainCollision.TERRAIN_MESH
                else TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.TRACK_LINK,
            ownerGroups = if (supportContact) pairGroup else CollisionGroups.NONE,
        )
    }

    fun plate(side: TrackedSide, wheelOrdinal: Int?): Masks {
        if (wheelOrdinal == null) return Masks(
            collisionGroup = CollisionGroups.TRACK_LINK,
            groups = TrackedTerrainCollision.TERRAIN_MESH,
            ownerGroups = TrackedTerrainCollision.TERRAIN_MESH,
        )
        val pairGroup = supportWheelGroup(side, wheelOrdinal)
        return Masks(
            collisionGroup = pairGroup,
            groups = TrackedTerrainCollision.TERRAIN_MESH or pairGroup,
            ownerGroups = TrackedTerrainCollision.TERRAIN_MESH or pairGroup,
        )
    }

    fun span(fixedBottom: Boolean): Masks = Masks(
        collisionGroup = CollisionGroups.TRACK_LINK,
        groups = TrackedTerrainCollision.TERRAIN_MESH or CollisionGroups.CHASSIS or
            (if (fixedBottom) CollisionGroups.NONE else CollisionGroups.WHEEL),
        ownerGroups = TrackedTerrainCollision.TERRAIN_MESH,
    )
}
