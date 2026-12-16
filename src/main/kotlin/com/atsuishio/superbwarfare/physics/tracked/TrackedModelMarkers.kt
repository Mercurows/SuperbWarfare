package com.atsuishio.superbwarfare.physics.tracked

import com.google.gson.JsonObject

/** Pure render-input transform: physics always reads the untouched source. */
object TrackedModelMarkers {
    /**
     * Prepare a tracked vehicle's Bedrock JSON for client baking:
     * 1. Strip explicit wheel reference marker cubes (`WheelReferenceBones`).
     * 2. Strip legacy static track-band cubes mounted under each side's `TrackL`/`TrackR`
     *    container (anything outside the animated `trackMov*`/`trackRot*` template bones),
     *    so the dynamic physical belt replaces the old static black track band cleanly on
     *    every tracked vehicle without editing source `.geo.json` assets.
     */
    fun prepareRenderModel(model: JsonObject, definition: TrackedVehicleDefinition): JsonObject {
        val withoutRefs = withoutWheelReferenceCubes(model, definition)
        return withoutLegacyStaticTrackCubes(withoutRefs, definition)
    }

    fun withoutWheelReferenceCubes(model: JsonObject, definition: TrackedVehicleDefinition): JsonObject {
        val left = definition.left.wheelReferenceBones
        val right = definition.right.wheelReferenceBones
        if (left.isEmpty() && right.isEmpty()) return model
        val findings = TrackedDefinitionValidator.validate(definition).filter { it.severity == AuditSeverity.ERROR }
        require(findings.isEmpty()) { findings.joinToString("; ") { "${it.code}: ${it.message}" } }
        val selected = left + right
        require(selected.distinct().size == selected.size) { "a wheel reference group cannot belong to both sides" }
        // Reject ambiguous direct geometry before removing anything. No descendant
        // mesh, group visibility, transform, wheel radius or configuration changes.
        TrackedWheelCubeReferences.read(BedrockModelGeometry.parse(model.toString()), selected,
            definition.renderScale, definition.chassisOrigin)
        val copy = model.deepCopy()
        val bones = copy.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
        val names = selected.toSet()
        for (entry in bones) {
            val bone = entry.asJsonObject
            if (bone.get("name")?.asString in names) bone.remove("cubes")
        }
        return copy
    }

    /**
     * Remove static legacy track-band cubes directly under each side's track container
     * (`TrackL` / `TrackR`) while preserving all dynamic template bones (`trackMov*` /
     * `trackRot*`), wheels and return supports.
     */
    fun withoutLegacyStaticTrackCubes(model: JsonObject, definition: TrackedVehicleDefinition): JsonObject {
        val geometry = model.getAsJsonArray("minecraft:geometry")?.firstOrNull()?.asJsonObject ?: return model
        val bonesArray = geometry.getAsJsonArray("bones") ?: return model
        val parentOf = HashMap<String, String?>()
        val childrenOf = HashMap<String, MutableList<String>>()
        for (entry in bonesArray) {
            val obj = entry.asJsonObject
            val name = obj.get("name")?.asString ?: continue
            val parent = obj.get("parent")?.takeIf { !it.isJsonNull }?.asString
            parentOf[name] = parent
            if (parent != null) childrenOf.computeIfAbsent(parent) { ArrayList() }.add(name)
        }
        val keep = HashSet<String>()
        val containers = LinkedHashSet<String>()
        fun markSubtree(root: String) {
            if (!keep.add(root)) return
            childrenOf[root]?.forEach(::markSubtree)
        }
        val prefixes = ArrayList<String>()
        for (side in TrackedSide.entries) {
            val sideDef = definition.side(side)
            sideDef.visibleBonePrefix?.takeIf { it.isNotBlank() }?.let { prefixes += it }
            for (wheel in sideDef.wheels) markSubtree(wheel.bone)
            for (support in sideDef.returnSupportBones) markSubtree(support)
            val template = sideDef.linkTemplateBone.takeIf { it.isNotBlank() } ?: continue
            markSubtree(template)
            var current: String? = parentOf[template]
            val seen = HashSet<String>()
            while (current != null && seen.add(current)) {
                val lower = current.lowercase()
                if (lower.startsWith("trackmov") || lower.startsWith("trackrot")) {
                    keep.add(current)
                    current = parentOf[current]
                    continue
                }
                if (lower.startsWith("track") && lower != "track") {
                    containers.add(current)
                }
                break
            }
        }
        if (containers.isEmpty()) return model
        for (name in parentOf.keys) {
            val lower = name.lowercase()
            if (lower.startsWith("trackmov") || lower.startsWith("trackrot") ||
                prefixes.any { name.startsWith(it) }
            ) {
                markSubtree(name)
            }
        }
        val toStrip = HashSet<String>()
        fun collectLegacy(boneName: String) {
            if (boneName !in keep) toStrip.add(boneName)
            childrenOf[boneName]?.forEach(::collectLegacy)
        }
        for (container in containers) {
            // Preserve the container transform itself, only strip non-dynamic static cubes under it.
            toStrip.add(container)
            childrenOf[container]?.forEach(::collectLegacy)
        }
        val hasAnyCube = bonesArray.any { entry ->
            val obj = entry.asJsonObject
            val name = obj.get("name")?.asString
            name in toStrip && (obj.getAsJsonArray("cubes")?.size() ?: 0) > 0
        }
        if (!hasAnyCube) return model
        val copy = model.deepCopy()
        val copyBones = copy.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
        for (entry in copyBones) {
            val obj = entry.asJsonObject
            if (obj.get("name")?.asString in toStrip) obj.remove("cubes")
        }
        return copy
    }
}
