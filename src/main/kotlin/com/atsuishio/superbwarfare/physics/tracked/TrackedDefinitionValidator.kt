package com.atsuishio.superbwarfare.physics.tracked

/** Validate the wheel groups before stripping reference cubes from the render model. */
internal object TrackedDefinitionValidator {
    fun validate(definition: TrackedVehicleDefinition) {
        require(definition.model.isNotBlank()) { "Missing tracked model path" }
        require(definition.renderScale in 0.25..4.0) { "RenderScale must be within 0.25..4.0" }
        val origin = definition.chassisOrigin
        require(origin.x.isFinite() && origin.y.isFinite() && origin.z.isFinite()) { "Invalid ChassisOrigin" }
        val track = definition.track
        require(track.pitch.isFinite() && track.pitch > 0.001) { "Invalid Track.Pitch" }
        require(track.pinInset.isFinite() && track.pinInset >= 0.0) { "Invalid Track.PinInset" }
        require(track.linkCount >= 0) { "Negative Track.LinkCount" }

        val bones = mutableSetOf<String>()
        for (side in TrackedSide.entries) {
            val data = definition.side(side)
            require(data.linkTemplateBone.isNotBlank()) { "$side missing LinkTemplateBone" }
            val wheels = data.wheels
            require(wheels.count { it.role == TrackWheelRole.DRIVE_GUIDE } == 1) { "$side needs one DriveGuide" }
            require(wheels.count { it.role == TrackWheelRole.IDLER_GUIDE } == 1) { "$side needs one IdlerGuide" }
            val supports = wheels.filter { it.role == TrackWheelRole.SUPPORT }
            require(supports.size >= 2) { "$side needs at least two Support wheels" }
            for (wheel in wheels) {
                val bone = wheel.bone
                require(bone.isNotBlank() && bones.add(bone)) { "$side missing or duplicate wheel bone '$bone'" }
                require(wheel.mass.isFinite() && wheel.mass > 0.0) { "$bone invalid Mass" }
                require(wheel.radius.isFinite() && wheel.radius > 0.01) { "$bone invalid Radius" }
                require(wheel.halfWidth.isFinite() && wheel.halfWidth > 0.01) { "$bone invalid HalfWidth" }
            }
            val refs = data.wheelReferenceBones
            if (refs.isNotEmpty()) {
                require(refs.size == supports.size && refs.toSet() == supports.map { it.bone }.toSet()) {
                    "$side WheelReferenceBones must name every Support wheel exactly once"
                }
            }
            with(data.suspension) {
                require(travelUp.isFinite() && travelUp > 0.001) { "$side invalid TravelUp" }
                require(travelDown.isFinite() && travelDown > 0.001) { "$side invalid TravelDown" }
                require(frequency.isFinite() && frequency > 0.05) { "$side invalid Frequency" }
                require(compressionDampingRatio.isFinite() && compressionDampingRatio >= 0.0) {
                    "$side invalid CompressionDampingRatio"
                }
                require(reboundDampingRatio.isFinite() && reboundDampingRatio >= 0.0) {
                    "$side invalid ReboundDampingRatio"
                }
                require(maxForce.isFinite() && maxForce > 0.0) { "$side invalid MaxForce" }
            }
        }
    }
}
