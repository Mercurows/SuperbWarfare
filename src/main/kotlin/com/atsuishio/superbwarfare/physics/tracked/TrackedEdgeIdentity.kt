package com.atsuishio.superbwarfare.physics.tracked

/**
 * Identity of a real terrain edge for crease ownership ([TrackedFoldEngagement]). Equality names the same
 * edge; [continues] says that another identity describes the same connected edge after a window clip or a
 * rebuild. Implemented by the mesh edges ([TrackedTerrainFeatures.EdgeId]) and by the exact edges of the
 * installed terrain-box union ([TrackedBoxTerrainCorners.BoxEdgeId], plan K4).
 */
internal interface TrackedEdgeIdentity {
    fun continues(other: TrackedEdgeIdentity): Boolean
}
