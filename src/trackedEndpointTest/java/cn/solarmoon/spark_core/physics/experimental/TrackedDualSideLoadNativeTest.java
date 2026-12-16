package cn.solarmoon.spark_core.physics.experimental;

import cn.solarmoon.spark_core.physics.NativePhysicsLoader;
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide;
import com.jme3.bullet.PhysicsSoftSpace;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Both authored running gears share one sprung assembly and one solve.
 * The turret/barrel mass remains in that equivalent assembly, not articulation.
 * A short unilateral suspension pulse checks structure, not entity driving. */
class TrackedDualSideLoadNativeTest {
    private static final float DT = 1f/240;
    static { NativePhysicsLoader.load(); }

    private static final class Assembly implements AutoCloseable {
        final PhysicsSoftSpace space = new PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT);
        final ArrayList<PhysicsRigidBody> bodies = new ArrayList<>();
        final ArrayList<TrackedJoinedIntervalsNativeTest.Fixture> sides = new ArrayList<>();
        final PhysicsRigidBody hull;
        MultiBodyRows rows;

        Assembly() throws Exception {
            var left = AuthoredTrackInputs.load(TrackedSide.LEFT); var right = AuthoredTrackInputs.load(TrackedSide.RIGHT);
            hull = TrackedJoinedIntervalsNativeTest.Fixture.chassis(left,(float)left.spec.getSprungAssemblyMassKg());
            try {
                assertEquals(left.lift,right.lift,1e-6);
                hull.setPhysicsLocation(new Vector3f(0,(float)left.lift,0)); hull.setEnableSleep(false); hull.setDamping(0,0);
                hull.setCollisionGroup(4); hull.setCollideWithGroups(0); space.addCollisionObject(hull); bodies.add(hull);
                for (var input : List.of(left,right)) {
                    float plane = (float)input.side.getBelt().getCenterPlaneX();
                    assertEquals(1.8359375,Math.abs(plane),1e-6);
                    var side = new TrackedJoinedIntervalsNativeTest.Fixture(6,true,new Quaternion(),true,
                            (float)input.halfWidth,(float)input.halfThickness,input,space,hull,plane);
                    sides.add(side); bodies.addAll(side.bodies.subList(1,side.bodies.size()));
                }
                assertEquals(41,bodies.size()); assertEquals(55000,bodies.stream().mapToDouble(PhysicsRigidBody::getMass).sum(),.002);
                rows = new MultiBodyRows(space,bodies); rows.setEqualityBlock(true); rows.setProjectedContacts(true); rows.setMarginFaceContacts(true);
                var sections = new float[bodies.size()*2];
                for (int body = 0; body < bodies.size(); ++body) {
                    sections[body*2] = (float)left.halfWidth; sections[body*2+1] = (float)left.halfThickness;
                }
                rows.setSectionHalfExtents(sections);
                for (var side : sides) side.rows = rows;
            } catch (RuntimeException | Error failure) {
                try { close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        void step() {
            TrackedJoinedIntervalsNativeTest.Prepared.combine(bodies,sides.stream().map(TrackedJoinedIntervalsNativeTest.Fixture::prepare).toList()).install(rows);
            space.update(DT,0,StepFlag.contactConceived|StepFlag.contactProcessed);
            for (var side : sides) side.finiteState();
        }

        double energy() {
            // Each local fixture includes the same hull. Count it exactly once.
            double hullEnergy = hull.kineticEnergy()-hull.getMass()*space.getGravity(null).dot(hull.getPhysicsLocation(null));
            return sides.stream().mapToDouble(TrackedJoinedIntervalsNativeTest.Fixture::energy).sum()-hullEnergy;
        }

        @Override public void close() {
            if (rows != null) { rows.close(); rows = null; }
            space.destroy();
        }
    }

    @Test void bothAuthoredRunningGearsCarry55000KgThroughTenRealFoldsAndOneSharedSprungAssembly() throws Exception {
        try (var assembly = new Assembly()) {
            var inertia = assembly.bodies.stream().map(b -> b.getInverseInertiaLocal(null)).toList();
            for (int step = 0; step < 240; ++step) assembly.step();
            var left = assembly.sides.get(0); var right = assembly.sides.get(1);
            float leftBefore = left.coordinate(4),rightBefore = right.coordinate(4);
            float pulse = 2*27500*9.81f*DT/6;
            double beforePulse = assembly.energy(); left.wheels.get(4).applyCentralImpulse(new Vector3f(0,pulse,0));
            double injected = assembly.energy()-beforePulse,baseline = assembly.energy(),peak = baseline,stepGain = 0;
            float capture = 0,closure = 0,seam = 0,target = 0,boundary = 0,penetration = 0,support = 0,travel = 0,guide = 0,workError = 0,residual = 0;
            double linear = 0,angular = 0; int allSupported = 0;
            for (int step = 0; step < 96; ++step) {
                double before = assembly.energy(); assembly.step(); double energy = assembly.energy();
                peak = Math.max(peak,energy); stepGain = Math.max(stepGain,energy-before);
                float sum = 0;
                for (long manifold : assembly.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold)) {
                    sum += ManifoldPoints.getAppliedImpulse(point); penetration = Math.max(penetration,-ManifoldPoints.getDistance1(point));
                }
                assertTrue(sum > 0); support = Math.max(support,sum);
                var contacts = assembly.rows.contactRows(); boolean all = true;
                for (var side : assembly.sides) {
                    capture = Math.max(capture,side.captureGap()); closure = Math.max(closure,side.closureGap());
                    seam = Math.max(seam,Math.max(side.installedJoinGap,side.installedJoinGap()));
                    target = Math.max(target,side.foldTargetGap()); boundary = Math.max(boundary,side.installedBoundaryChange);
                    guide = Math.max(guide,Math.max(Math.abs(side.coordinate(0)),Math.abs(side.coordinate(7))));
                    var supported = new boolean[6];
                    for (int contact = 0; contact < contacts.length; contact += 16) if (contacts[contact+10] > 1e-5f) {
                        for (int end : new int[]{1,2}) {
                            int body = Math.round(contacts[contact+end]);
                            if (body < 0 || body >= assembly.bodies.size()) continue;
                            int half = side.plates.indexOf(assembly.bodies.get(body));
                            if (side.isFoldHalf(half)) supported[(half+1)/2] = true;
                        }
                    }
                    for (int interval = 1; interval < 6; ++interval) {
                        all &= supported[interval];
                        assertTrue(Math.abs(side.bend(interval).angle()) > .02f);
                        assertTrue(Math.min(Math.abs(side.lengths[2*interval-1]),Math.abs(side.lengths[2*interval])) > .1f);
                        assertTrue(Math.abs(Math.abs(side.lengths[2*interval-1])-Math.abs(side.lengths[2*interval])) > .05f);
                    }
                }
                if (all) ++allSupported;
                travel = Math.max(travel,Math.abs((left.coordinate(4)-leftBefore)-(right.coordinate(4)-rightBefore)));
                var work = assembly.rows.solveWork(); var physical = assembly.rows.physicalWork();
                workError = Math.max(workError,Math.abs(physical[0]+physical[1]+physical[2]-work[3])); residual = Math.max(residual,work[4]);
                var audit = assembly.rows.momentumAudit(); linear = Math.max(linear,audit[0]); angular = Math.max(angular,audit[1]);
                for (int body = 0; body < assembly.bodies.size(); ++body) assertEquals(inertia.get(body),assembly.bodies.get(body).getInverseInertiaLocal(null));
            }
            System.out.printf("dual_authored mass=55000 capture=%g closure=%g seam=%g target=%g boundary=%g penetration=%g support=%g globalGain=%g stepGain=%g injected=%g travel=%g guide=%g workError=%g residual=%g linearNs=%g angularNms=%g allSupported=%d/96%n",
                    capture,closure,seam,target,boundary,penetration,support,peak-baseline,stepGain,injected,travel,guide,workError,residual,linear,angular,allSupported);
            assertTrue(capture < .005f && closure < .02f && seam < .005f && target < .005f && boundary < .005f && penetration < .005f);
            assertTrue(support < 2*55000*9.81f*DT && peak <= baseline+1 && stepGain <= 1);
            assertTrue(travel > 1e-5f && guide < .005f && allSupported > 0);
            assertTrue(workError < .001f && residual < .001f && linear < .001 && angular < .001);
        }
    }
}
