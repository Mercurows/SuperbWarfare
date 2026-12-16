import com.atsuishio.superbwarfare.physics.tracked.*;
import kotlinx.serialization.json.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Read-only dimensions from the production compiler; never chooses physical plate lengths. */
public class EnvelopeDimensionAudit {
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        var definition = Json.Default.decodeFromString(TrackedVehicleDefinition.Companion.serializer(),
                Files.readString(Path.of("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json")));
        var spec = TrackedVehicleCompiler.INSTANCE.compile("superbwarfare:ztz_99a", definition,
                Files.readString(Path.of("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json"))).requireSpec();
        for (var entry : spec.getSides().entrySet()) {
            var side = entry.getValue();
            var belt = side.getEnvelope();
            var start = belt.getBottom().getStart();
            var direction = belt.getBottom().getEnd().subtract(start).normalize();
            System.out.printf("%s bottom=(%.9f, %.9f, %.9f)->(%.9f, %.9f, %.9f) length=%.9f width=%.9f thickness=%.9f free=%.9f density=%.9f%n",
                    entry.getKey(), start.x, start.y, start.z, belt.getBottom().getEnd().x, belt.getBottom().getEnd().y,
                    belt.getBottom().getEnd().z, belt.getBottom().getLengthM(), belt.getWidthM(), belt.getThicknessM(),
                    belt.getFreeLengthM(), belt.getMassPerMetreKg());
            for (var foot : belt.getRoadFeet()) {
                var wheel = side.getWheels().stream().filter(w -> w.getIndex() == foot.getWheelIndex()).findFirst().orElseThrow();
                var center = belt.getWheelCenters().get(wheel.getIndex());
                var point = foot.getFoot();
                var arc = point.subtract(start).dot(direction);
                System.out.printf("%s index=%d bone=%s center=(%.9f, %.9f, %.9f) foot=(%.9f, %.9f, %.9f) arc=%.9f remaining=%.9f%n",
                        entry.getKey(), wheel.getIndex(), wheel.getBone(), center.x, center.y, center.z,
                        point.x, point.y, point.z, arc, belt.getBottom().getLengthM() - arc);
            }
        }
    }
}
