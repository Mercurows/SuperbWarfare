package com.atsuishio.superbwarfare.physics.tracked

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.GsonUtil
import com.github.mcmodderanchor.simplebedrockmodel.v1.common.resource.pojo.BedrockModelPOJO
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakedBedrockModel
import com.github.mcmodderanchor.simplebedrockmodel.v2.common.model.baked.BakerOptions
import com.atsuishio.superbwarfare.resource.model.VehicleModelReloadListener

class TrackedModelMarkersTest {
    private val resources = File("src/main/resources")
    private fun definition() = Json.decodeFromString(TrackedVehicleDefinition.serializer(),
        File(resources, "data/superbwarfare/sbw/tracked/ztz_99a.json").readText())
    private fun source() = JsonParser.parseString(File(resources,
        "assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json").readText()).asJsonObject

    private fun configure(definition: TrackedVehicleDefinition) {
        for (side in TrackedSide.entries) definition.side(side).apply {
            envelopeAnchorBone = null
            wheelReferenceBones = wheels.filter { it.role == TrackWheelRole.SUPPORT }.map { it.bone }
        }
    }

    private fun addMarkers(source: JsonObject, definition: TrackedVehicleDefinition) {
        val names = TrackedSide.entries.flatMap { definition.side(it).wheelReferenceBones }.toSet()
        for (entry in source.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")) {
            val bone = entry.asJsonObject
            if (bone.get("name").asString !in names) continue
            val pivot = bone.getAsJsonArray("pivot").map { it.asDouble }
            bone.add("cubes", JsonParser.parseString("""[{"origin":[${pivot[0]-1},${pivot[1]-10},${pivot[2]-1}],"size":[2,2,2],"uv":[0,0]}]"""))
        }
    }

    @Test
    fun compilerRetainsRawDatumsWithoutChangingPhysicalGeometryOrMass() {
        val original = source()
        val baseline = TrackedVehicleCompiler.compile("test:reference-baseline", definition(), original.toString()).requireSpec()
        val definition = definition().also(::configure)
        addMarkers(original, definition)
        val spec = TrackedVehicleCompiler.compile("test:reference-candidate", definition, original.toString()).requireSpec()
        for (side in TrackedSide.entries) {
            val before = baseline.side(side)
            val after = spec.side(side)
            assertEquals(before.wheels, after.wheels)
            assertEquals(before.belt, after.belt)
            assertEquals(before.runMassTotalKg, after.runMassTotalKg)
            assertEquals(5688.0, after.runMassTotalKg, 1e-9)
            assertEquals(before.physicalRuns.sumOf { it.links.size }, after.physicalRuns.sumOf { it.links.size })
            assertEquals(6, after.wheelReferences.size)
            assertTrue(after.anchors.isEmpty(), "raw datums must not become legacy centerline anchors")
            assertTrue(after.wheelReferences.all { kotlin.math.abs(it.offsetFromPivot.y + .5625) < 1e-12 })
            assertTrue(spec.renders[side]?.hiddenBones.orEmpty().none { it in definition.side(side).wheelReferenceBones },
                "never hide the wheel group and its children")
        }
        assertEquals(baseline.mass.totalMassKg, spec.mass.totalMassKg)
    }

    @Test
    fun renderCopyRemovesOnlyDirectCubesAndKeepsEveryDescendantAndPhysicsInput() {
        val definition = definition().also(::configure)
        val original = source().also { addMarkers(it, definition) }
        val unchanged = original.deepCopy()
        val prepared = TrackedModelMarkers.withoutWheelReferenceCubes(original, definition)
        assertEquals(unchanged, original, "render preparation must not mutate physics input")
        val selected = TrackedSide.entries.flatMap { definition.side(it).wheelReferenceBones }.toSet()
        val sourceBones = original.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
        val renderBones = prepared.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
        assertEquals(sourceBones.size(), renderBones.size())
        sourceBones.zip(renderBones).forEach { (a,b) ->
            val expected = a.asJsonObject.deepCopy()
            if (expected.get("name").asString in selected) expected.remove("cubes")
            assertEquals(expected, b, a.asJsonObject.get("name").asString)
        }
    }

    @Test
    fun actualBakerKeepsWheelGroupsVisibleAndPreservesWheelMeshQuads() {
        val definition = definition().also(::configure)
        val original = source().also { addMarkers(it, definition) }
        val render = TrackedModelMarkers.withoutWheelReferenceCubes(original, definition)
        fun bake(source: JsonObject) = BakedBedrockModel.bake(
            GsonUtil.CLIENT_GSON.fromJson(source, BedrockModelPOJO::class.java),
            BakerOptions.defaults().withPreservedBoneRegexes(VehicleModelReloadListener.PATTERNS),
        )
        val before = bake(original)
        val after = bake(render)
        val instance = after.createInstance()
        val selected = TrackedSide.entries.flatMap { definition.side(it).wheelReferenceBones }
        val selectedIndices = selected.map { name ->
            val index = after.getIndex(name)
            assertTrue(index >= 0, "$name group must remain in baked hierarchy")
            assertTrue(instance.getBone(name)?.visible == true, "$name must not hide descendants")
            index
        }.toSet()
        assertEquals(12 * 6, before.chunks().sumOf { it.quadCount() } - after.chunks().sumOf { it.quadCount() })
        for (index in selectedIndices) {
            val oldCount = before.chunks().filter { it.attachBoneIndex() == index }.sumOf { it.quadCount() }
            val newCount = after.chunks().filter { it.attachBoneIndex() == index }.sumOf { it.quadCount() }
            assertTrue(newCount > 0, "actual descendant wheel quads must remain")
            assertEquals(6, oldCount - newCount, "only one marker cube removed per wheel")
        }
    }

    @Test
    fun partialDuplicateNonSupportAndConflictingLegacySourcesAreRejected() {
        for (mutate in listOf<(TrackSideDefinition) -> Unit>(
            { it.wheelReferenceBones = it.wheelReferenceBones.dropLast(1) },
            { it.wheelReferenceBones = it.wheelReferenceBones + it.wheelReferenceBones.first() },
            { it.wheelReferenceBones = it.wheelReferenceBones.dropLast(1) + it.wheels.first { w -> w.role != TrackWheelRole.SUPPORT }.bone },
            { it.envelopeAnchorBone = "PointL" },
        )) {
            val definition = definition().also(::configure)
            val model = source().also { addMarkers(it, definition) }
            mutate(definition.left)
            assertTrue(TrackedDefinitionValidator.validate(definition).any { it.code == "LEFT.wheel-references" && it.severity == AuditSeverity.ERROR })
            assertThrows(IllegalArgumentException::class.java) { TrackedModelMarkers.withoutWheelReferenceCubes(model, definition) }
            assertNull(TrackedVehicleCompiler.compile("test:invalid-references", definition, model.toString()).spec)
        }
    }

    @Test
    fun optedInMissingOrAmbiguousCubesFailBeforeRenderStripping() {
        for (count in listOf(0,2)) {
            val definition = definition().also(::configure)
            val model = source().also { addMarkers(it, definition) }
            val bone = model.getAsJsonArray("minecraft:geometry")[0].asJsonObject.getAsJsonArray("bones")
                .map { it.asJsonObject }.first { it.get("name").asString == definition.left.wheelReferenceBones.first() }
            val cubes = bone.getAsJsonArray("cubes")
            if (count == 0) bone.remove("cubes") else cubes.add(cubes[0].deepCopy())
            assertThrows(TrackedGeometryException::class.java) { TrackedModelMarkers.withoutWheelReferenceCubes(model, definition) }
            assertNull(TrackedVehicleCompiler.compile("test:invalid-reference-cube", definition, model.toString()).spec)
        }
    }
}
