package cn.solarmoon.spark_core.physics.experimental;

import com.atsuishio.superbwarfare.physics.ArticulationSpec;
import com.atsuishio.superbwarfare.physics.CollisionPart;
import com.atsuishio.superbwarfare.physics.VehicleMassPlan;
import com.atsuishio.superbwarfare.physics.VehiclePhysicsSettings;
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.jme3.bullet.PhysicsSoftSpace;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Authored independent turret, with passive revolute rows in the same island.
 * No aiming servo or entity driving is exercised. The current99A data has no
 * Barrel collision part, so this fixture does not invent a barrel body. */
class TrackedArticulatedLoadNativeTest {
    private static final float DT = 1f/240;
    static { cn.solarmoon.spark_core.physics.NativePhysicsLoader.load(); }

    private static Vec3 vector(JsonArray a) {
        return new Vec3(a.get(0).getAsDouble(),a.get(1).getAsDouble(),a.get(2).getAsDouble());
    }
    private static Vector3f vector(Vec3 v) { return new Vector3f((float)v.x,(float)v.y,(float)v.z); }

    private static final class Assembly implements AutoCloseable {
        final PhysicsSoftSpace space = new PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT);
        final ArrayList<PhysicsRigidBody> bodies = new ArrayList<>();
        final ArrayList<TrackedJoinedIntervalsNativeTest.Fixture> sides = new ArrayList<>();
        final PhysicsRigidBody hull,turret;
        final Vector3f pivot;
        MultiBodyRows rows;
        float[] coefficients;

        Assembly() throws Exception {
            var left = AuthoredTrackInputs.load(TrackedSide.LEFT); var right = AuthoredTrackInputs.load(TrackedSide.RIGHT);
            var data = JsonParser.parseString(Files.readString(Path.of("src/main/resources/data/superbwarfare/sbw/vehicles/ztz_99a.json"))).getAsJsonObject();
            var parts = new ArrayList<CollisionPart>();
            for (var element : data.getAsJsonArray("OBB")) {
                var box = element.getAsJsonObject();
                if (!box.has("Transform")) continue;
                String transform = box.get("Transform").getAsString();
                assertFalse(transform.equalsIgnoreCase("Barrel"),"fixture must follow an authored barrel if one is added");
                if (transform.equalsIgnoreCase("Turret")) {
                    assertFalse(box.has("CustomRotate"),"extend the fixture if an authored OBB rotation is added");
                    parts.add(new CollisionPart(vector(box.getAsJsonArray("Size")),vector(box.getAsJsonArray("Position")),new org.joml.Quaternionf()));
                }
            }
            assertFalse(parts.isEmpty());
            var origin = new Vec3(left.spec.getChassisOriginX(),left.spec.getChassisOriginY(),left.spec.getChassisOriginZ());
            var turretSpec = new ArticulationSpec(vector(data.getAsJsonArray("TurretPos")).subtract(origin),parts,1,-Math.PI,Math.PI);
            var plan = VehicleMassPlan.Companion.tracked(55000,left.spec,new VehiclePhysicsSettings(),false,turretSpec,null);
            assertTrue(plan.getValid() && plan.closes()); assertEquals(0,plan.getBarrelMassKg());
            hull = TrackedJoinedIntervalsNativeTest.Fixture.chassis(left,plan.getChassisMassKg());
            var shape = new CompoundCollisionShape(parts.size());
            for (var part : parts) {
                var child = new BoxCollisionShape(vector(part.getHalf())); child.setMargin(.001f);
                shape.addChildShape(child,vector(part.getCenter()));
            }
            turret = new PhysicsRigidBody(shape,plan.getTurretMassKg()); pivot = vector(turretSpec.getPivot());
            try {
                hull.setPhysicsLocation(new Vector3f(0,(float)left.lift,0));
                turret.setPhysicsLocation(hull.getPhysicsLocation(null).add(pivot));
                for (var body : List.of(hull,turret)) {
                    body.setEnableSleep(false); body.setDamping(0,0); body.setCollisionGroup(4); body.setCollideWithGroups(0);
                    space.addCollisionObject(body); bodies.add(body);
                }
                for (var input : List.of(left,right)) {
                    var side = new TrackedJoinedIntervalsNativeTest.Fixture(6,true,new Quaternion(),true,
                            (float)input.halfWidth,(float)input.halfThickness,input,space,hull,(float)input.side.getBelt().getCenterPlaneX());
                    sides.add(side); bodies.addAll(side.bodies.subList(1,side.bodies.size()));
                }
                assertEquals(42,bodies.size()); assertEquals(55000,bodies.stream().mapToDouble(PhysicsRigidBody::getMass).sum(),.002);
                rows = new MultiBodyRows(space,bodies); rows.setEqualityBlock(true); rows.setProjectedContacts(true); rows.setMarginFaceContacts(true);
                var sections = new float[bodies.size()*2];
                for (int body = 0; body < bodies.size(); ++body) { sections[body*2] = (float)left.halfWidth; sections[body*2+1] = (float)left.halfThickness; }
                rows.setSectionHalfExtents(sections);
                for (var side : sides) side.rows = rows;
            } catch (RuntimeException | Error failure) {
                try { close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        void step() {
            var prepared = TrackedJoinedIntervalsNativeTest.Prepared.combine(bodies,sides.stream().map(TrackedJoinedIntervalsNativeTest.Fixture::prepare).toList());
            prepared.normals()[5] = 1; prepared.outer()[5] = 1; // Non-extending turret still needs unit default planes.
            int count = bodies.size(),base = prepared.compliance().length;
            coefficients = Arrays.copyOf(prepared.coefficients(),(base+5)*count*6);
            var bounds = Arrays.copyOf(prepared.bounds(),(base+5)*3); var compliance = Arrays.copyOf(prepared.compliance(),base+5);
            var frame = hull.getPhysicsRotation(null).toRotationMatrix(); var lever = frame.mult(pivot,new Vector3f());
            var error = turret.getPhysicsLocation(null).subtract(hull.getPhysicsLocation(null).add(lever));
            for (int axis = 0; axis < 3; ++axis) {
                var direction = new Vector3f(); direction.set(axis,1); int row = base+axis;
                TrackedJoinedIntervalsNativeTest.Fixture.add(coefficients,row,count,0,direction.negate(),direction.cross(lever));
                TrackedJoinedIntervalsNativeTest.Fixture.add(coefficients,row,count,1,direction,new Vector3f());
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.get(axis)/DT));
            }
            var turretUp = turret.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
            for (int row = base+3; row < base+5; ++row) {
                var transverse = frame.mult(row == base+3 ? Vector3f.UNIT_X : Vector3f.UNIT_Z,new Vector3f());
                var gradient = turretUp.cross(transverse);
                TrackedJoinedIntervalsNativeTest.Fixture.add(coefficients,row,count,0,new Vector3f(),gradient.negate());
                TrackedJoinedIntervalsNativeTest.Fixture.add(coefficients,row,count,1,new Vector3f(),gradient);
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*turretUp.dot(transverse)/DT));
            }
            for (int row = base; row < base+5; ++row) {
                bounds[row*3+1] = -ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT;
                bounds[row*3+2] = ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT;
            }
            prepared.install(rows); rows.update(coefficients,bounds); rows.setCompliance(compliance);
            space.update(DT,0,StepFlag.contactConceived|StepFlag.contactProcessed);
            for (var side : sides) side.finiteState();
        }

        double energy() {
            double hullEnergy = hull.kineticEnergy()-hull.getMass()*space.getGravity(null).dot(hull.getPhysicsLocation(null));
            return sides.stream().mapToDouble(TrackedJoinedIntervalsNativeTest.Fixture::energy).sum()-hullEnergy
                    +turret.kineticEnergy()-turret.getMass()*space.getGravity(null).dot(turret.getPhysicsLocation(null));
        }

        float pivotGap() { return turret.getPhysicsLocation(null).distance(hull.getPhysicsLocation(null).add(hull.getPhysicsRotation(null).toRotationMatrix().mult(pivot,new Vector3f()))); }

        @Override public void close() {
            if (rows != null) { rows.close(); rows = null; }
            space.destroy();
        }
    }

    /** Independent Java calculation: before/after material velocities and the
     * pre-integration inertia frame, plus individual J*lambda reactions. It
     * never reads native work totals or its momentum-audit expected wrench. */
    private record Snapshot(Vector3f linear,Vector3f angular,Matrix3f frame,Vector3f inverseInertia,float mass) {
        static Snapshot of(PhysicsRigidBody body) {
            return new Snapshot(body.getLinearVelocity(null),body.getAngularVelocity(null),body.getPhysicsRotation(null).toRotationMatrix(),body.getInverseInertiaLocal(null),body.getMass());
        }
        double kinetic(Vector3f velocity,Vector3f spin) {
            double result = 0;
            for (int axis = 0; axis < 3; ++axis) result += .5*mass*(double)velocity.get(axis)*velocity.get(axis);
            for (int local = 0; local < 3; ++local) {
                double component = 0;
                for (int axis = 0; axis < 3; ++axis) component += frame.get(axis,local)*(double)spin.get(axis);
                result += .5*component*component/inverseInertia.get(local);
            }
            return result;
        }
    }

    private static double independentWorkError(Assembly a,List<Snapshot> before) {
        int count = a.bodies.size(); var impulses = a.rows.impulses(); var contacts = a.rows.contactImpulses();
        double delta = 0,work = 0;
        for (int body = 0; body < count; ++body) {
            var state = before.get(body); var material = a.bodies.get(body);
            var velocity = material.getLinearVelocity(null); var angular = material.getAngularVelocity(null);
            delta += state.kinetic(velocity,angular)-state.kinetic(state.linear,state.angular);
            for (int axis = 0; axis < 6; ++axis) {
                double impulse = contacts[body*6+axis];
                if (axis < 3) impulse += state.mass*a.space.getGravity(null).get(axis)*(double)DT;
                for (int row = 0; row < a.coefficients.length/(count*6); ++row)
                    impulse += a.coefficients[(row*count+body)*6+axis]*(double)impulses[count*6+row];
                double average = axis < 3 ? ((double)state.linear.get(axis)+velocity.get(axis))*.5
                        : ((double)state.angular.get(axis-3)+angular.get(axis-3))*.5;
                work += impulse*average;
            }
        }
        return Math.abs(delta-work);
    }

    @Test void authoredTurretAndBothRunningGearsCarry55000KgWithIndependentWorkAccounting() throws Exception {
        try (var a = new Assembly()) {
            var inertia = a.bodies.stream().map(b -> b.getInverseInertiaLocal(null)).toList();
            for (int step = 0; step < 240; ++step) a.step();
            a.turret.applyTorqueImpulse(new Vector3f(0,200,0));
            double baseline = a.energy(),peak = baseline,stepGain = 0,independent = 0;
            float capture = 0,closure = 0,seam = 0,target = 0,boundary = 0,penetration = 0,support = 0,pivotGap = 0,yaw = 0;
            double linear = 0,angular = 0; int supportedSteps = 0;
            for (int step = 0; step < 96; ++step) {
                var before = a.bodies.stream().map(Snapshot::of).toList(); double previous = a.energy(); a.step();
                double energy = a.energy(); peak = Math.max(peak,energy); stepGain = Math.max(stepGain,energy-previous);
                independent = Math.max(independent,independentWorkError(a,before));
                float sum = 0;
                for (long manifold : a.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold)) {
                    sum += ManifoldPoints.getAppliedImpulse(point); penetration = Math.max(penetration,-ManifoldPoints.getDistance1(point));
                }
                assertTrue(sum > 0); support = Math.max(support,sum);
                pivotGap = Math.max(pivotGap,a.pivotGap());
                var hullFrame = a.hull.getPhysicsRotation(null).toRotationMatrix();
                var turretForward = a.turret.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f());
                yaw = Math.max(yaw,Math.abs(hullFrame.mult(Vector3f.UNIT_X,new Vector3f()).dot(turretForward)));
                var contacts = a.rows.contactRows(); boolean all = true;
                for (var side : a.sides) {
                    capture = Math.max(capture,side.captureGap()); closure = Math.max(closure,side.closureGap());
                    seam = Math.max(seam,Math.max(side.installedJoinGap,side.installedJoinGap()));
                    target = Math.max(target,side.foldTargetGap()); boundary = Math.max(boundary,side.installedBoundaryChange);
                    var supported = new boolean[6];
                    for (int contact = 0; contact < contacts.length; contact += 16) if (contacts[contact+10] > 1e-5f) for (int end : new int[]{1,2}) {
                        int body = Math.round(contacts[contact+end]);
                        if (body >= 0 && body < a.bodies.size()) {
                            int half = side.plates.indexOf(a.bodies.get(body)); if (side.isFoldHalf(half)) supported[(half+1)/2] = true;
                        }
                    }
                    for (int interval = 1; interval < 6; ++interval) all &= supported[interval];
                }
                if (all) ++supportedSteps;
                var audit = a.rows.momentumAudit(); linear = Math.max(linear,audit[0]); angular = Math.max(angular,audit[1]);
                for (int body = 0; body < a.bodies.size(); ++body) assertEquals(inertia.get(body),a.bodies.get(body).getInverseInertiaLocal(null));
            }
            System.out.printf("articulated_authored mass=55000 bodies=42 turretMass=%g pivot=%g yaw=%g capture=%g closure=%g seam=%g target=%g boundary=%g penetration=%g support=%g globalGain=%g stepGain=%g independentWork=%g linearNs=%g angularNms=%g allSupported=%d/96%n",
                    a.turret.getMass(),pivotGap,yaw,capture,closure,seam,target,boundary,penetration,support,peak-baseline,stepGain,independent,linear,angular,supportedSteps);
            assertTrue(pivotGap < .005f && yaw > .001f && capture < .005f && closure < .02f && seam < .005f && target < .005f && boundary < .005f && penetration < .005f);
            assertTrue(support < 2*55000*9.81f*DT && peak <= baseline+1 && stepGain <= 1 && supportedSteps > 0);
            assertTrue(independent < .001 && linear < .001 && angular < .001);
        }
    }
}
