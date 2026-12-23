package com.atsuishio.superbwarfare.physics.tracked

import com.atsuishio.superbwarfare.physics.tracked.belt.TrackAnimatedBeltDefinition
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedVec3
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3


@Serializable
data class TrackedVehicleDefinition(
    /** Bedrock geometry owning this vehicle, e.g. `superbwarfare:models/bedrock/vehicle/ztz_99a.geo.json`. */
    @SerialName("Model")
    var model: String = "",

    /**
     * The renderer multiplies the whole baked model by this factor before it is
     * drawn. Physics must use the same factor or the wheels stop lining up with
     * the rendered belt. Applied exactly once, and validated to a sane range.
     */
    @SerialName("RenderScale")
    var renderScale: Double = 1.0,

    /**
     * Model-space point (metres, physics frame) that the Bullet chassis body
     * origin corresponds to — normally the `Collision` OBB centre plus the
     * centre-of-mass offset. Every compiled mechanism point is expressed
     * relative to it, because that is the frame the physics body uses.
     */
    @SerialName("ChassisOrigin")
    var chassisOrigin: SerializedVec3 = Vec3.ZERO,

    @SerialName("Track")
    var track: TrackMechanismDefinition = TrackMechanismDefinition(),

    @SerialName("Left")
    var left: TrackSideDefinition = TrackSideDefinition(),

    @SerialName("Right")
    var right: TrackSideDefinition = TrackSideDefinition(),

    @SerialName("BarrelRecoil")
    var barrelRecoil: TrackedBarrelRecoilDefinition? = null,
) {
    fun side(side: TrackedSide): TrackSideDefinition = when (side) {
        TrackedSide.LEFT -> left
        TrackedSide.RIGHT -> right
    }
}

@Serializable
data class TrackedBarrelRecoilDefinition(
    @SerialName("RecoilBone")
    var recoilBone: String = "barrel_action",
)

/** Mechanical properties shared by both belts of one vehicle. */
@Serializable
data class TrackMechanismDefinition(
    /**
     * Pin-to-pin pitch in metres. This is a machine dimension, not the length of
     * the authored link cube: a shoe model may be longer, shorter, or split.
     */
    @SerialName("Pitch")
    var pitch: Double = 0.23307,

    /**
     * Distance from the pin axis to the link's inner wearing surface, in metres
     * along the link's local up axis. Pins near the inner face keep a plain
     * rectangular shoe from interpenetrating when the belt wraps inward.
     */
    @SerialName("PinInset")
    var pinInset: Double = 0.0,

    @SerialName("LinkCount")
    var linkCount: Int = 0,

    @SerialName("AnimatedBelt")
    var animatedBelt: TrackAnimatedBeltDefinition? = null,
)

@Serializable
data class TrackSideDefinition(
    /**
     * Bone owning the single-link mesh used for every physical shoe, for
     * example `trackRotL0`. The compiler extracts that bone and its cubes.
     */
    @SerialName("LinkTemplateBone")
    var linkTemplateBone: String = "",

    /**
     * Optional bone-name prefix of the visible link bones for this side, for
     * example `trackRotL`. When absent no visible description is produced; the
     * physics layer never guesses a render template from bone names.
     */
    @SerialName("VisibleBonePrefix")
    var visibleBonePrefix: String? = null,

    @SerialName("Suspension")
    var suspension: TrackSuspensionDefinition = TrackSuspensionDefinition(),

    @SerialName("Wheels")
    var wheels: MutableList<TrackWheelDefinition> = mutableListOf(),

    /**
     * Explicit support-wheel groups whose unique direct cube is a reference
     * datum. Descendant meshes remain visible. The cube's center, surfaces and
     * authored offsets are retained for audit; none replaces a physical tangent.
     */
    @SerialName("WheelReferenceBones")
    var wheelReferenceBones: List<String> = emptyList(),

    /**
     * Bones whose cubes are fixed upper-run supports. Each cube is one pad at its
     * authored centre and size; the names are not mirrored or inferred.
     */
    @SerialName("ReturnSupportBones")
    var returnSupportBones: MutableList<String> = mutableListOf(),
)

/**
 * Wheel roles. The physics layer never infers a role from a bone name, an index
 * or a "front/rear" assumption: the definition states it.
 */
enum class TrackWheelRole {
    /** Sprung road wheel carrying the hull. */
    @SerialName("Support")
    SUPPORT,

    /** Sprocket that receives drive torque; may sit at either end. */
    @SerialName("DriveGuide")
    DRIVE_GUIDE,

    /** Passive end wheel; the one that can carry a tensioner. */
    @SerialName("IdlerGuide")
    IDLER_GUIDE,

    /** Optional fixed-axis return roller. Not sprung, does not touch the ground. */
    @SerialName("ReturnRoller")
    RETURN_ROLLER,
}

enum class TrackedSide { LEFT, RIGHT }

@Serializable
data class TrackWheelDefinition(
    /** Explicit model bone, e.g. `wheelL3`. Never resolved by traversal order. */
    @SerialName("Bone")
    var bone: String = "",

    @SerialName("Role")
    var role: TrackWheelRole = TrackWheelRole.SUPPORT,

    /** Wheel mass in metric tonnes before the chassis mass budget is applied. */
    @SerialName("Mass")
    var mass: Double = 0.0,

    /**
     * Rolling radius in metres. Authored explicitly: a wheel bone's subtree can
     * contain a suspension arm, so deriving the radius from mesh extents would
     * measure the arm instead of the tire.
     */
    @SerialName("Radius")
    var radius: Double = 0.0,

    /** Lateral half width in metres. */
    @SerialName("HalfWidth")
    var halfWidth: Double = 0.0,
) {
    internal fun massKg(): Double = (mass * 1000.0).takeIf { it.isFinite() && it > 0.0 } ?: 120.0
}

@Serializable
data class TrackSuspensionDefinition(
    @SerialName("TravelUp")
    var travelUp: Double = 0.18,

    @SerialName("TravelDown")
    var travelDown: Double = 0.24,

    /** Undamped natural frequency in Hz. */
    @SerialName("Frequency")
    var frequency: Double = 2.2,

    /** Dimensionless compression damping ratio. */
    @SerialName("CompressionDampingRatio")
    var compressionDampingRatio: Double = 0.65,

    /** Dimensionless rebound damping ratio. */
    @SerialName("ReboundDampingRatio")
    var reboundDampingRatio: Double = 0.45,

    /** Hard limit for one wheel's spring row, in newtons. */
    @SerialName("MaxForce")
    var maxForce: Double = 400_000.0,
)
