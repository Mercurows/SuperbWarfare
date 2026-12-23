package com.atsuishio.superbwarfare.physics.tracked.belt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TrackAnimatedBeltDefinition(
    /** Visual sag of the longest upper span at rest; sets the rest slack. */
    @SerialName("RestSagM")
    var restSagM: Double = 0.03,

    /** Visual sag limit of any upper span. */
    @SerialName("MaxSagM")
    var maxSagM: Double = 0.15,

    /** Lateral half width of the road-wheel and guide colliders; 0 uses half the belt width. */
    @SerialName("ContactHalfWidthM")
    var contactHalfWidthM: Double = 0.0,

    /** Contact margin added when projecting terrain boxes onto the belt centre line, metres. */
    @SerialName("CrestContactMarginM")
    var crestContactMarginM: Double = 0.002,
)
