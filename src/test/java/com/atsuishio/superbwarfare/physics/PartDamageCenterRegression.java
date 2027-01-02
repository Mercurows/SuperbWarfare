package com.atsuishio.superbwarfare.physics;

import com.atsuishio.superbwarfare.entity.vehicle.utils.PartDamageCenter;
import com.atsuishio.superbwarfare.tools.OBB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import java.util.List;

/** Standalone checks for particle origins on moving multi-box parts. */
public final class PartDamageCenterRegression {
    @org.junit.jupiter.api.Test
    void partDamageCenter() {
        main(new String[0]);
    }

    private static OBB box(double x, double width, String engine) {
        return new OBB(new Vector3d(x, 0, 0), new Vector3d(width, 1, 1),
                new Quaterniond(), OBB.Part.ENGINE, null, engine);
    }

    private static void expect(PartDamageCenter center, double x) {
        if (center.position() == null || Math.abs(center.position().x - x) > 1e-8)
            throw new AssertionError("Expected center at " + x + ", got " + center.position());
    }

    public static void main(String[] args) {
        var center = new PartDamageCenter();
        center.add(List.of(box(50, 0, "left")), 8, "left");
        if (center.position() != null) throw new AssertionError("Inactive box");
        var boxes = List.of(box(0, 1, "left"), box(8, 3, "left"), box(100, 4, "right"));
        center.add(boxes, 0, "left");
        expect(center, 6);
        center.add(boxes, 8, "left"); // Four mass units on each side.
        center.add(List.of(box(12, 1, "left")), 2, "left");
        center.add(List.of(box(100, 1, "left")), 0, "left");
        expect(center, 8);

        // FH77BW uses a 2:1 mass split between its turret body and pitching assembly.
        var turret = new PartDamageCenter();
        var body = new OBB(new Vector3d(), new Vector3d(1), new Quaterniond(), OBB.Part.TURRET, "main");
        var barrel = new OBB(new Vector3d(6, 0, 0), new Vector3d(1), new Quaterniond(), OBB.Part.TURRET, "main");
        turret.add(List.of(body), 1.04, null);
        turret.add(List.of(barrel), 0.52, null);
        expect(turret, 2);
    }
}
