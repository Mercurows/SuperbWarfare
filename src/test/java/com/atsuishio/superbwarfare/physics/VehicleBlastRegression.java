package com.atsuishio.superbwarfare.physics;

import com.atsuishio.superbwarfare.tools.OBB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import java.util.List;

import static com.atsuishio.superbwarfare.physics.VehicleBlastKt.blastStrength;
import static com.atsuishio.superbwarfare.physics.VehicleBlastKt.sampleBlast;

/** Standalone regression checks for vanilla and custom blast calibration. */
public final class VehicleBlastRegression {
    @org.junit.jupiter.api.Test
    void vehicleBlast() {
        main(new String[0]);
    }

    public static void main(String[] args) {
        // TNT has power 4, entity reach 8 and a peak damage coefficient of 56.
        expect(56, blastStrength(8, 56, 1));
        expect(28, blastStrength(8, 56, 0.5));
        expect(14, blastStrength(8, 56, 0.5 * 0.5));
        expect(112, blastStrength(8, 224, 1));
        expect(112, blastStrength(32, 56, 1));
        expect(0, blastStrength(8, 56, 0));
        expect(0, blastStrength(8, 56, -0.1));
        expect(0, blastStrength(0, 56, 1));
        expect(0, blastStrength(8, 0, 1));
        expect(0, blastStrength(8, Double.NaN, 1));
        expect(0, blastStrength(Double.POSITIVE_INFINITY, 56, 1));
        var center = new Vector3d();
        var source = new Vector3d(-4, 0, 0);
        var box = new OBB(center, new Vector3d(1), new Quaterniond(), OBB.Part.BODY, null);
        var boxes = List.of(box);
        var full = sampleBlast(source, center, 2, boxes, 8, p -> true);
        check(full.getExposure() > 0 && full.getExposure() < 1);
        check(full.getLinear().x > 0 && full.getAngular().length() < 1e-9);
        expect(0, full.getLinear().y);
        expect(0, full.getLinear().z);
        var half = sampleBlast(source, center, 2, boxes, 8, p -> p.y > 0);
        check(half.getLinear().x > 0 && half.getLinear().x < full.getLinear().x);
        check(half.getAngular().z < 0);
        check(Math.abs(half.getExposure() * 2 - full.getExposure()) < 1e-9);
        var blocked = sampleBlast(source, center, 2, boxes, 8, p -> false);
        expect(0, blocked.getLinear().length());
        expect(0, blocked.getAngular().length());
        expect(0, blocked.getExposure());
        var duplicate = sampleBlast(source, center, 2, List.of(box, box), 8, p -> true);
        expect(full.getLinear().x, duplicate.getLinear().x);
        var hidden = new OBB(new Vector3d(0.5, 0, 0), new Vector3d(0.25), new Quaterniond(), OBB.Part.BODY, null);
        var nested = sampleBlast(source, center, 2, List.of(hidden, box), 8, p -> true);
        expect(full.getLinear().x, nested.getLinear().x);
        var lower = sampleBlast(source, center, 2, boxes, 8, p -> p.y < 0);
        check(Math.abs(half.getAngular().z + lower.getAngular().z) < 1e-9);
        var internal = sampleBlast(center, center, 2, boxes, 8, p -> true);
        check(internal.getLinear().length() < 1e-9 && internal.getAngular().length() < 1e-9);
        check(sampleBlast(source, center, 2, boxes, 3.5, p -> true).getLinear().x > 0);
        expect(0, sampleBlast(source, center, 2, boxes, 3, p -> true).getLinear().length());
        var rotated = new OBB(center, new Vector3d(0.2, 1, 1), new Quaterniond().rotateZ(0.4), OBB.Part.BODY, null);
        var oblique = sampleBlast(source, center, 2, List.of(rotated), 8, p -> true);
        check(oblique.getLinear().x > 0 && oblique.getLinear().y > 0);
        check(sampleBlast(new Vector3d(-1, 0, 0), center, 2, boxes, 8, p -> true).getLinear().x > 0);
        var below = sampleBlast(new Vector3d(0, -4, 0), center, 2, boxes, 8, p -> true);
        check(below.getLinear().y > 0 && below.getAngular().length() < 1e-9);
        var distant = sampleBlast(new Vector3d(-30, 0, 0), center, 2, boxes, 40, p -> true);
        check(distant.getRays() < full.getRays() && distant.getExposure() > 0);
        var tiny = new OBB(center, new Vector3d(0.25), new Quaterniond(), OBB.Part.BODY, null);
        var compact = sampleBlast(source, center, 0.45, List.of(tiny), 8, p -> true);
        check(compact.getRays() < full.getRays() && compact.getExposure() > 0);
        for (int d = 0; d <= 30; d++) {
            for (double reach : new double[] {0.5, 2, 5, 8, 32, 128}) {
                var sample = sampleBlast(new Vector3d(d, 0, 0), center, 2, boxes, reach, p -> true);
                check(sample.getRays() <= 52 && sample.getExposure() >= 0 && sample.getExposure() <= 1);
                check((sample.getExposure() > 0) == (d - 1 < reach));
            }
        }
        var small = sampleBlast(source, center, 2, boxes, 3.01, p -> true);
        check(small.getRays() < full.getRays() && small.getExposure() > 0);
        expect(0, sampleBlast(source, center, 2, boxes, 2.99, p -> true).getRays());
        // A small explosion clips the tip of a thin 60-block wing, far outside the origin section.
        var wing = new OBB(center, new Vector3d(30, 0.1, 0.25), new Quaterniond(), OBB.Part.BODY, null);
        var tip = new Vector3d(30.9, 0.2, 0.3);
        var edge = sampleBlast(tip, center, 31, List.of(wing), 1, p -> true);
        check(edge.getExposure() > 0 && edge.getLinear().x < 0 && edge.getRays() <= 52);
        expect(0, sampleBlast(tip, center, 31, List.of(wing), 1, p -> false).getExposure());
        expect(1, sampleBlast(center, center, 2, boxes, 0.1, p -> true).getExposure());
        System.out.printf("Rays: distant=%d, medium=%d, internal=%d, grazing=%d, wing=%d%n",
                distant.getRays(), full.getRays(), internal.getRays(), small.getRays(), edge.getRays());
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static void expect(double expected, double actual) {
        if (actual != expected) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
}
