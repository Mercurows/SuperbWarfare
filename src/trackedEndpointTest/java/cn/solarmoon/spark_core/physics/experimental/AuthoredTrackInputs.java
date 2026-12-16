package cn.solarmoon.spark_core.physics.experimental;

import com.atsuishio.superbwarfare.physics.tracked.CompiledPhysicalLink;
import com.atsuishio.superbwarfare.physics.tracked.CompiledTrackSide;
import com.atsuishio.superbwarfare.physics.tracked.CompiledWheel;
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide;
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler;
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition;
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleSpec;
import com.jme3.math.Vector3f;
import kotlinx.serialization.json.Json;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Immutable authored inputs for isolated native fixtures. This reads the same
 * compiler as production; it creates no live bodies or alternate mass split. */
final class AuthoredTrackInputs {
    final TrackedVehicleSpec spec;
    final CompiledTrackSide side;
    final List<CompiledWheel> wheels;
    final List<CompiledPhysicalLink> plates;
    final double massKg,sprungMassKg,halfWidth,halfThickness;
    final double lift;
    final List<Vec3> centers;

    private AuthoredTrackInputs(TrackedVehicleSpec spec,CompiledTrackSide side) {
        this.spec = spec; this.side = side;
        wheels = side.getWheels().stream().sorted(Comparator.comparingDouble(w -> w.getAssemblyCenter().z)).toList();
        var run = side.getPhysicalRuns().get(0);
        var ordered = new ArrayList<>(run.getLinks());
        ordered.sort(Comparator.comparingDouble(p -> p.getCenter().z+p.getRotation().toQuaternion().transform(
                new org.joml.Vector3f((float)p.getShapeCenter().x,(float)p.getShapeCenter().y,(float)p.getShapeCenter().z)).z));
        plates = List.copyOf(ordered);
        massKg = spec.getMassKg()/2; sprungMassKg = spec.getSprungAssemblyMassKg()/2;
        halfWidth = side.getEnvelope().getWidthM()/2; halfThickness = side.getEnvelope().getThicknessM()/2;
        var envelope = side.getEnvelope();
        lift = halfThickness-envelope.getBottom().getStart().y;
        centers = wheels.stream().map(w -> {
            var center = envelope.getWheelCenters().get(w.getIndex()); assertNotNull(center);
            return new Vec3(0,center.y+lift,center.z);
        }).toList();
        assertEquals(8,wheels.size()); assertEquals(12,plates.size());
        assertEquals(5688,plates.stream().mapToDouble(CompiledPhysicalLink::getMassKg).sum(),1e-6);
        assertEquals(massKg,sprungMassKg+side.getWheelMassTotalKg()+side.getRunMassTotalKg(),1e-6);
        assertTrue(spec.getMass().closes() && spec.getMass().detailCloses());
        assertTrue(wheels.get(0).getRole() != wheels.get(1).getRole());
        for (int i = 1; i <= 6; ++i) assertTrue(wheels.get(i).isSuspended());
    }

    static AuthoredTrackInputs load(TrackedSide side) throws IOException {
        var definition = Json.Default.decodeFromString(TrackedVehicleDefinition.Companion.serializer(),
                Files.readString(Path.of("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json")));
        var spec = TrackedVehicleCompiler.INSTANCE.compile("superbwarfare:ztz_99a",definition,
                Files.readString(Path.of("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json"))).requireSpec();
        assertEquals(55000,spec.getMassKg(),1e-6);
        return new AuthoredTrackInputs(spec,spec.side(side));
    }

    Vector3f plateInverseInertia(int index) {
        var p = plates.get(index); var h = p.getHalfExtents(); var c = p.getShapeCenter();
        double mass = p.getMassKg(),scale = side.getPhysicalRuns().get(0).getInertiaScale();
        return new Vector3f((float)(1/(mass*((h.y*h.y+h.z*h.z)/3+c.y*c.y+c.z*c.z)*scale)),
                (float)(1/(mass*((h.x*h.x+h.z*h.z)/3+c.x*c.x+c.z*c.z)*scale)),
                (float)(1/(mass*((h.x*h.x+h.y*h.y)/3+c.x*c.x+c.y*c.y)*scale)));
    }

    Vector3f wheelInverseInertia(int index) {
        var w = wheels.get(index);
        double axial=w.getMassKg()*w.getRadius()*w.getRadius()/2;
        double radial=w.getMassKg()*(3*w.getRadius()*w.getRadius()+4*w.getHalfWidth()*w.getHalfWidth())/12;
        return new Vector3f((float)(1/axial),(float)(1/radial),(float)(1/radial));
    }
}
