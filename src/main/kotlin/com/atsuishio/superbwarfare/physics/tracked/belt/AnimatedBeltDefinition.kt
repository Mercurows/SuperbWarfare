package com.atsuishio.superbwarfare.physics.tracked.belt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `Track.AnimatedBelt` in a tracked vehicle definition (plan R1, 2026-11-30).
 *
 * Presence of this block selects the animated-belt runtime: road wheels remain
 * sprung multibody links with real terrain colliders, the belt has no physical
 * bodies and is drawn along [BeltLoopSolver]'s shared path, and Core `WeightedRow`
 * constraints couple belt length and terrain-crest loading directly inside the solver.
 *
 * Units: metres, newtons, seconds.
 */
@Serializable
data class TrackAnimatedBeltDefinition(
    /** Visual sag of the longest upper span at rest; sets the rest slack. */
    @SerialName("RestSagM")
    var restSagM: Double = 0.03,

    /** Visual sag limit of any upper span. */
    @SerialName("MaxSagM")
    var maxSagM: Double = 0.15,

    /**
     * Extra road-wheel collider radius beyond `R + belt thickness`, metres.
     * Calibrates the measured static penetration so the drawn belt outer surface
     * sits flush with the ground at rest.
     */
    @SerialName("WheelContactExtraRadiusM")
    var wheelContactExtraRadiusM: Double = 0.0,

    /** Lateral half width of the road-wheel and guide colliders; 0 uses half the belt width. */
    @SerialName("ContactHalfWidthM")
    var contactHalfWidthM: Double = 0.0,

    /** Sides of the convex prism approximating each wheel cylinder. */
    @SerialName("ColliderSides")
    var colliderSides: Int = 24,

    /** Soft-stage belt tension stiffness beyond rest slack, N/m. */
    @SerialName("StretchStiffnessNPerM")
    var stretchStiffnessNPerM: Double = 2.0e6,

    /** Stretch beyond the rest slack where the hard belt-length stop engages, metres. */
    @SerialName("HardStretchM")
    var hardStretchM: Double = 0.02,

    /** Maximum tension force for the belt-length rows, newtons. */
    @SerialName("MaxTensionN")
    var maxTensionN: Double = 8.0e5,

    /** Belt-length damping in the soft stage, N s/m. */
    @SerialName("DampingNsPerM")
    var dampingNsPerM: Double = 6.0e4,

    /** Fraction of each side's belt mass carried by its road wheels; the rest joins the hull. */
    @SerialName("WheelBeltMassFraction")
    var wheelBeltMassFraction: Double = 0.5,

    /** Contact margin added when projecting terrain boxes onto the belt centre line, metres. */
    @SerialName("CrestContactMarginM")
    var crestContactMarginM: Double = 0.002,
)

/** Validated form of [TrackAnimatedBeltDefinition]. */
data class CompiledAnimatedBelt(
    val restSagM: Double,
    val maxSagM: Double,
    val wheelContactExtraRadiusM: Double,
    val contactHalfWidthM: Double,
    val colliderSides: Int,
    val stretchStiffnessNPerM: Double,
    val hardStretchM: Double,
    val maxTensionN: Double,
    val dampingNsPerM: Double,
    val wheelBeltMassFraction: Double,
    val crestContactMarginM: Double,
) {
    companion object {
        /** Returns the compiled block, or a list of validation problems. */
        fun compile(definition: TrackAnimatedBeltDefinition, beltWidthM: Double): Pair<CompiledAnimatedBelt?, List<String>> {
            val problems = ArrayList<String>()
            fun positive(name: String, value: Double) {
                if (!(value > 0.0) || !value.isFinite()) {
                    problems += "AnimatedBelt.$name must be positive, was $value"
                }
            }
            fun nonNegative(name: String, value: Double) {
                if (!(value >= 0.0) || !value.isFinite()) {
                    problems += "AnimatedBelt.$name must be non-negative, was $value"
                }
            }
            nonNegative("RestSagM", definition.restSagM)
            positive("MaxSagM", definition.maxSagM)
            if (definition.maxSagM < definition.restSagM) {
                problems += "AnimatedBelt.MaxSagM must not be below RestSagM"
            }
            nonNegative("WheelContactExtraRadiusM", definition.wheelContactExtraRadiusM)
            nonNegative("ContactHalfWidthM", definition.contactHalfWidthM)
            if (definition.colliderSides !in 8..64) {
                problems += "AnimatedBelt.ColliderSides must be in 8..64, was ${definition.colliderSides}"
            }
            positive("StretchStiffnessNPerM", definition.stretchStiffnessNPerM)
            positive("HardStretchM", definition.hardStretchM)
            positive("MaxTensionN", definition.maxTensionN)
            nonNegative("DampingNsPerM", definition.dampingNsPerM)
            if (definition.wheelBeltMassFraction !in 0.0..1.0) {
                problems += "AnimatedBelt.WheelBeltMassFraction must be in 0..1, was ${definition.wheelBeltMassFraction}"
            }
            nonNegative("CrestContactMarginM", definition.crestContactMarginM)
            if (problems.isNotEmpty()) {
                return null to problems
            }
            val halfWidth = if (definition.contactHalfWidthM > 0.0) definition.contactHalfWidthM else beltWidthM * 0.5
            return CompiledAnimatedBelt(
                restSagM = definition.restSagM,
                maxSagM = definition.maxSagM,
                wheelContactExtraRadiusM = definition.wheelContactExtraRadiusM,
                contactHalfWidthM = halfWidth,
                colliderSides = definition.colliderSides,
                stretchStiffnessNPerM = definition.stretchStiffnessNPerM,
                hardStretchM = definition.hardStretchM,
                maxTensionN = definition.maxTensionN,
                dampingNsPerM = definition.dampingNsPerM,
                wheelBeltMassFraction = definition.wheelBeltMassFraction,
                crestContactMarginM = definition.crestContactMarginM,
            ) to emptyList()
        }
    }
}
