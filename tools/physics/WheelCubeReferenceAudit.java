import com.atsuishio.superbwarfare.physics.tracked.*;
import kotlinx.serialization.json.Json;
import net.minecraft.world.phys.Vec3;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import com.google.gson.JsonParser;
import com.google.gson.JsonObject;

/** Read-only M0 audit. The candidate model remains separate from production resources. */
public class WheelCubeReferenceAudit {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Supply the candidate model JSON");
        Locale.setDefault(Locale.ROOT);
        var modelBytes = Files.readAllBytes(Path.of(args[0]));
        var model = BedrockModelGeometry.Companion.parse(new String(modelBytes, java.nio.charset.StandardCharsets.UTF_8));
        var definition = Json.Default.decodeFromString(TrackedVehicleDefinition.Companion.serializer(),
                Files.readString(Path.of("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json")));
        var current = TrackedVehicleCompiler.INSTANCE.compile("superbwarfare:ztz_99a", definition,
                Files.readString(Path.of("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json"))).requireSpec();
        System.out.println("candidate_model_sha256=" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(modelBytes)));
        System.out.println("side,bone,parent_chain,pivot_x,pivot_y,pivot_z,center_x,center_y,center_z,offset_x,offset_y,offset_z,min_y,max_y,centerline_radial_error,belt_plane_offset");
        for (var side : TrackedSide.values()) {
            var compiled = current.side(side);
            var names = definition.side(side).getWheels().stream().filter(w -> w.getRole() == TrackWheelRole.SUPPORT).map(TrackWheelDefinition::getBone).toList();
            var references = TrackedWheelCubeReferences.INSTANCE.read(model, names, definition.getRenderScale(), definition.getChassisOrigin());
            for (var ref : references) {
                var wheel = compiled.getWheels().stream().filter(w -> w.getBone().equals(ref.getBone())).findFirst().orElseThrow();
                Vec3 p=ref.getWheelPivot(), c=ref.getCenter(), d=ref.getOffsetFromPivot();
                System.out.printf("%s,%s,%s,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f%n",
                    side,ref.getBone(),String.join("/",ref.getAncestry()),p.x,p.y,p.z,c.x,c.y,c.z,d.x,d.y,d.z,
                    ref.getMin().y,ref.getMax().y,ref.centerLineRadialError(wheel.getRadius(),compiled.getBelt().getThicknessM()),c.x-compiled.getBelt().getCenterPlaneX());
            }
        }
        // Validate the explicit migration against the complete candidate asset,
        // without editing the active resource/config or reusing legacy anchors.
        for (var side : TrackedSide.values()) {
            var data=definition.side(side);
            data.setEnvelopeAnchorBone(null);
            data.setWheelReferenceBones(data.getWheels().stream().filter(w -> w.getRole()==TrackWheelRole.SUPPORT)
                .map(TrackWheelDefinition::getBone).toList());
        }
        String candidateText=new String(modelBytes,java.nio.charset.StandardCharsets.UTF_8);
        var candidate=TrackedVehicleCompiler.INSTANCE.compile("superbwarfare:ztz_99a",definition,candidateText).requireSpec();
        var original=JsonParser.parseString(candidateText).getAsJsonObject();
        var unchanged=original.deepCopy();
        var render=TrackedModelMarkers.INSTANCE.withoutWheelReferenceCubes(original,definition);
        if(!original.equals(unchanged)) throw new IllegalStateException("Render preparation changed physics input");
        var sourceBones=original.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones");
        var renderBones=render.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones");
        if(sourceBones.size()!=renderBones.size()) throw new IllegalStateException("Render preparation changed model hierarchy");
        var selected=new java.util.HashSet<String>();
        for(var side:TrackedSide.values()) selected.addAll(definition.side(side).getWheelReferenceBones());
        for(int i=0;i<sourceBones.size();++i) {
            JsonObject expected=sourceBones.get(i).getAsJsonObject().deepCopy();
            if(selected.contains(expected.get("name").getAsString())) expected.remove("cubes");
            if(!expected.equals(renderBones.get(i))) throw new IllegalStateException("Unexpected geometry change at "+i);
        }
        for(var side:TrackedSide.values()) {
            var before=current.side(side);var after=candidate.side(side);
            if(!before.getWheels().equals(after.getWheels()) || !before.getBelt().equals(after.getBelt()) ||
                before.getRunMassTotalKg()!=after.getRunMassTotalKg()) throw new IllegalStateException("Reference migration changed physical wheels/belt/mass");
            if(!after.getAnchors().isEmpty() || after.getWheelReferences().size()!=6) throw new IllegalStateException("Reference migration reused legacy anchors");
        }
        if(candidate.getMassKg()!=55000.0) throw new IllegalStateException("Vehicle mass changed");
        System.out.printf("explicit_migration compiled=true references=%d render_marker_cubes_removed=%d hierarchy_preserved=true physics_input_unchanged=true wheels_belt_mass_unchanged=true physical_links=%d mass_kg=%.1f%n",
            selected.size(),selected.size(),candidate.getTotalPhysicalLinkCount(),candidate.getMassKg());
    }
}
