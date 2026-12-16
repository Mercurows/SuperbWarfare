package cn.solarmoon.spark_core.physics.experimental;

import com.atsuishio.superbwarfare.physics.tracked.TrackedTangentGeometry;
import com.atsuishio.superbwarfare.physics.tracked.TrackedTangentKinematics;
import com.atsuishio.superbwarfare.physics.tracked.TrackedFoldGeometry;
import com.jme3.bullet.collision.shapes.EmptyShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Actual SBW dynamic common-tangent derivatives in a loaded native solve.
 * Four independently sprung circular centres; no entity, drive or spin model. */
class TrackedTangentLoadedNativeTest {
    private static final float DT = 1f/240, STIFFNESS = 50_000, DAMPING = 6_000, PRELOAD = 800*9.81f/4;

    private static Vec3 vec(Vector3f p) { return new Vec3(p.x,p.y,p.z); }
    private static Vector3f vector(Vec3 p) { return new Vector3f((float)p.x,(float)p.y,(float)p.z); }
    private static List<TrackedTangentKinematics.Junction> tangents(ExtensibleSpanNativeTest.Span rig,List<PhysicsRigidBody> wheels) {
        var q = rig.load.getPhysicsRotation(null);
        var circles = wheels.stream().map(w -> new TrackedTangentGeometry.Circle(vec(w.getPhysicsLocation(null)),.3)).toList();
        return TrackedTangentKinematics.INSTANCE.evaluate(vec(rig.load.getPhysicsLocation(null)),
                new Quaterniond(q.getX(),q.getY(),q.getZ(),q.getW()),circles);
    }

    private static void term(float[] data,int row,int count,int body,Vector3f linear,Vector3f angular) {
        int offset = (row*count+body)*6;
        data[offset] = linear.x; data[offset+1] = linear.y; data[offset+2] = linear.z;
        data[offset+3] = angular.x; data[offset+4] = angular.y; data[offset+5] = angular.z;
    }

    private static float coordinate(ExtensibleSpanNativeTest.Span rig,PhysicsRigidBody wheel,Vector3f local) {
        var up = rig.load.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
        return wheel.getPhysicsLocation(null).subtract(rig.worldPoint(rig.load,local)).dot(up);
    }

    /** Shared native wheel mechanism; each caller still checks its own real
     * geometry, contact and ownership instead of inheriting another pass. */
    static List<PhysicsRigidBody> attachSuspendedWheels(ExtensibleSpanNativeTest.Span rig) {
            rig.load.setMass(800);
            rig.load.setPhysicsLocation(rig.load.getPhysicsLocation(null).add(0,.3f,0));
            var wheels = new ArrayList<PhysicsRigidBody>();
            var mounts = new ArrayList<Vector3f>();
            var start = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
            var finish = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
            var delta = finish.subtract(start);
            var up = delta.cross(Vector3f.UNIT_X).normalize();
            for (int i = 0; i < 4; ++i) {
                var wheel = new PhysicsRigidBody(new EmptyShape(false),50);
                wheel.setPhysicsLocation(start.add(delta.mult(i-1)).addLocal(up.mult(.3f)));
                wheel.setInverseInertiaLocal(new Vector3f(12,12,12));
                wheel.setCollideWithGroups(0); wheel.setEnableSleep(false); wheel.setDamping(0,0);
                rig.space.addCollisionObject(wheel); wheels.add(wheel);
                mounts.add(wheel.getPhysicsLocation(null).subtract(rig.load.getPhysicsLocation(null)));
            }
            rig.includeParticipants(wheels);
            rig.coupling.setMultipointContacts(true);
            rig.extensibleContacts = true; rig.stationClippedSkin = true;
            rig.captureFoldStation(-.2f);
            // Include damping in the native mass solve. Explicit per-mount
            // damping is unstable in the combined chassis pitch mode even
            // though dt*C/m is small for each individual wheel.
            rig.extraRowCount = 4*6;
            rig.extraPotential = () -> {
                double energy = 0;
                for (int i = 0; i < wheels.size(); ++i) {
                    double q = coordinate(rig,wheels.get(i),mounts.get(i));
                    energy += PRELOAD*q+.5*STIFFNESS*q*q;
                }
                return energy;
            };
            rig.rowContributor = (data,bounds,compliance,extra) -> {
                int count = rig.participants().size();
                var targets = tangents(rig,wheels);
                for (int end = 0; end < 2; ++end) {
                    var plate = end == 0 ? rig.a : rig.b;
                    var pivot = (end == 0 ? rig.outerA : rig.outerB).getPivotInB(null);
                    var lever = plate.getPhysicsRotation(null).toRotationMatrix().mult(pivot,new Vector3f());
                    var error = vector(targets.get(end).getPoint()).subtract(rig.worldPoint(plate,pivot));
                    for (int axis = 0; axis < 3; ++axis) {
                        int row = end*3+axis;
                        Arrays.fill(data,row*count*6,(row+1)*count*6,0);
                        var direction = new Vector3f(); direction.set(axis,1);
                        var reaction = targets.get(end).getChassis().reaction(vec(direction));
                        term(data,row,count,0,vector(reaction.getFirst()),vector(reaction.getSecond()));
                        term(data,row,count,end+1,direction.negate(),lever.cross(direction).negate());
                        for (int i = 0; i < wheels.size(); ++i) {
                            var wheelReaction = targets.get(end).getWheels().get(i).reaction(vec(direction));
                            term(data,row,count,i+3,vector(wheelReaction.getFirst()),vector(wheelReaction.getSecond()));
                        }
                        bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.get(axis)/DT));
                    }
                }
                var frame = rig.load.getPhysicsRotation(null).toRotationMatrix();
                int row = extra;
                for (int i = 0; i < wheels.size(); ++i) {
                    var wheel = wheels.get(i);
                    var lever = wheel.getPhysicsLocation(null).subtract(rig.load.getPhysicsLocation(null));
                    var error = wheel.getPhysicsLocation(null).subtract(rig.worldPoint(rig.load,mounts.get(i)));
                    for (int axis : new int[]{0,2}) {
                        var unit = new Vector3f(); unit.set(axis,1);
                        var direction = frame.mult(unit,new Vector3f());
                        term(data,row,count,0,direction.negate(),direction.cross(lever));
                        term(data,row,count,i+3,direction,new Vector3f());
                        bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.dot(direction)/DT));
                        bounds[row*3+1] = -ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT; bounds[row*3+2] = ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT; ++row;
                    }
                    var vertical = frame.mult(Vector3f.UNIT_Y,new Vector3f());
                    term(data,row,count,0,vertical.negate(),vertical.cross(lever));
                    term(data,row,count,i+3,vertical,new Vector3f());
                    float denominator = DAMPING+DT*STIFFNESS;
                    bounds[row*3] = -(PRELOAD+STIFFNESS*coordinate(rig,wheel,mounts.get(i)))/denominator;
                    bounds[row*3+1] = -ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT; bounds[row*3+2] = ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT;
                    compliance[row] = 1/(DT*denominator); ++row;
                    for (int axis = 0; axis < 3; ++axis) {
                        var unit = new Vector3f(); unit.set(axis,1);
                        var neighbor = new Vector3f(); neighbor.set((axis+1)%3,1);
                        var a = frame.mult(unit,new Vector3f());
                        var b = wheel.getPhysicsRotation(null).toRotationMatrix().mult(neighbor,new Vector3f());
                        var gradient = b.cross(a);
                        term(data,row,count,0,new Vector3f(),gradient.negate());
                        term(data,row,count,i+3,new Vector3f(),gradient);
                        bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*a.dot(b)/DT));
                        bounds[row*3+1] = -ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT; bounds[row*3+2] = ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT; ++row;
                    }
                }
                assertEquals(extra+rig.extraRowCount,row);
            };
            return List.copyOf(wheels);
    }

    static float tangentGap(ExtensibleSpanNativeTest.Span rig,List<PhysicsRigidBody> wheels) {
        var targets = tangents(rig,wheels);
        return Math.max(rig.worldPoint(rig.a,rig.outerA.getPivotInB(null)).distance(vector(targets.get(0).getPoint())),
                rig.worldPoint(rig.b,rig.outerB.getPivotInB(null)).distance(vector(targets.get(1).getPoint())));
    }

    @Test void movingThreeCentreJunctionsCarryARealLoadAndReturnSuspensionReactionsThroughTheNativeRows() {
        try (var rig = new ExtensibleSpanNativeTest.Span(0,false,true,true,true)) {
            var wheels = attachSuspendedWheels(rig);
            for (int n = 0; n < 240; ++n) {
                if (n < 5 || n%20 == 0)
                    System.out.printf("loaded_dynamic_settle n=%d load=%s velocity=%s wheels=%s wheelVelocity=%s inertia=%s stats=%s rejections=%s%n",n,
                            rig.load.getPhysicsLocation(null),rig.load.getLinearVelocity(null),wheels.stream().map(w -> w.getPhysicsLocation(null)).toList(),
                            wheels.stream().map(w -> w.getLinearVelocity(null)).toList(),rig.participants().stream().map(b -> b.getInverseInertiaLocal(null)).toList(),
                            Arrays.toString(rig.coupling.blockStats()),Arrays.toString(rig.coupling.blockRejections()));
                rig.captureFoldStation(-.2f); rig.step();
            }
            assertTrue(rig.supportImpulse() > 0,"only the two real plate surfaces support the load");
            var rest = tangents(rig,wheels).stream().map(TrackedTangentKinematics.Junction::getPoint).toList();
            wheels.get(1).applyCentralImpulse(new Vector3f(0,2,0));
            double initial = rig.energy(),peakEnergy = initial,peakGain = 0;
            float maxGap = 0,maxPenetration = 0,maxWork = 0,maxReactionResidual = 0,travel = 0,peakImpulse = 0;
            for (int n = 0; n < 96; ++n) {
                var poses = rig.participants().stream().map(b -> b.getPhysicsLocation(null)).toList();
                var velocities = rig.participants().stream().map(b -> b.getLinearVelocity(null)).toList();
                rig.captureFoldStation(-.2f);
                for (int i = 0; i < rig.participants().size(); ++i) {
                    assertEquals(poses.get(i),rig.participants().get(i).getPhysicsLocation(null));
                    assertEquals(velocities.get(i),rig.participants().get(i).getLinearVelocity(null));
                }
                double before = rig.energy(); rig.step();
                peakEnergy = Math.max(peakEnergy,rig.energy()); peakGain = Math.max(peakGain,rig.energy()-before);
                var targets = tangents(rig,wheels);
                maxGap = Math.max(maxGap,tangentGap(rig,wheels));
                travel = Math.max(travel,(float)targets.get(0).getPoint().distanceTo(rest.get(0)));
                for (long manifold : rig.space.listManifoldIds()) for (long point : com.jme3.bullet.collision.PersistentManifolds.listPointIds(manifold))
                    maxPenetration = Math.max(maxPenetration,-com.jme3.bullet.collision.ManifoldPoints.getDistance1(point));
                peakImpulse = Math.max(peakImpulse,rig.supportImpulse());
                var work = rig.coupling.solveWork();
                maxWork = Math.max(maxWork,Math.abs(work[0]+work[1]+work[2]-work[3]));
                maxReactionResidual = Math.max(maxReactionResidual,work[4]);
            }
            System.out.printf("loaded_dynamic_tangents gap=%g penetration=%g travel=%g globalGain=%g stepGain=%g impulse=%g workError=%g impulseResidual=%g stats=%s%n",
                    maxGap,maxPenetration,travel,peakEnergy-initial,peakGain,peakImpulse,maxWork,maxReactionResidual,Arrays.toString(rig.coupling.blockStats()));
            assertTrue(travel > .0001f,"a real independently sprung centre must move its computed junction");
            assertTrue(maxGap < .005f && maxPenetration < .005f,"actual native multi-body endpoints retain original physical bounds");
            assertTrue(peakEnergy <= initial+1 && peakGain <= 1,"no unaccounted tangent reaction energy");
            assertTrue(peakImpulse > 0 && peakImpulse < 2*1020*9.81f*DT,"same total-mass normal impulse gate");
            assertTrue(maxWork < .001f && maxReactionResidual < .001f,"native reaction and work ledger closes");
        }
    }

    @Test void aCornerFreeLoadedIntervalRetractsToEitherTravelEndWithoutLosingItsWheelCapture() {
        try (var rig = new ExtensibleSpanNativeTest.Span(0,false,true,true,true)) {
            var wheels = attachSuspendedWheels(rig);
            rig.space.getSolverInfo().setContactErp(.1f);
            for (int n = 0; n < 240; ++n) { rig.captureFoldStation(-.2f); rig.step(); }
            assertTrue(rig.supportImpulse() > 0,"the real plate collision surface carries the suspended system");
            var bodies = rig.participants();
            var masses = bodies.stream().map(PhysicsRigidBody::getMass).toList();
            var inertias = bodies.stream().map(body -> body.getInverseInertiaLocal(null)).toList();
            assertEquals(1020,masses.stream().mapToDouble(Float::doubleValue).sum(),1e-5);
            double initial = rig.energy(), peak = initial, maxGain = 0;
            float maxBoundary = 0, maxFold = 0, maxTangent = 0, maxPenetration = 0, maxImpulse = 0;
            float minSupport = Float.POSITIVE_INFINITY, maxWorkError = 0, maxImpulseResidual = 0;
            int phases = 0;
            for (boolean forwardEndIsB : new boolean[]{true,false,true,false}) {
                var a = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var b = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var axle = rig.load.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X,new Vector3f());
                var geometry = TrackedFoldGeometry.INSTANCE.solve(vec(a),vec(b),null,vec(axle),forwardEndIsB,2,2,1.5).getSpan();
                assertNotNull(geometry,"flat support has no real terrain corner demanding a bend");
                assertEquals(forwardEndIsB ? vec(b) : vec(a),geometry.getFold());
                var locations = bodies.stream().map(body -> body.getPhysicsLocation(null)).toList();
                var rotations = bodies.stream().map(body -> body.getPhysicsRotation(null)).toList();
                var velocities = bodies.stream().map(body -> body.getLinearVelocity(null)).toList();
                var angular = bodies.stream().map(body -> body.getAngularVelocity(null)).toList();
                var outerA = rig.outerA.getPivotInB(null); var outerB = rig.outerB.getPivotInB(null);
                var boundary = rig.boundary();
                double before = rig.energy();
                rig.installFoldWorld(vector(geometry.getFold()));
                // This control holds each installed phase in material coordinates:
                // both actual outer captures still use dynamic tangent reactions.
                // Its fold is no longer a stationary world-Z terrain corner, so
                // its native contact derivative must be the rigid material map.
                rig.foldStationZ = null;
                rig.extensibleContacts = false;
                rig.coupling.setExtensibleContacts(new float[bodies.size()*11]);
                assertEquals(outerA,rig.outerA.getPivotInB(null)); assertEquals(outerB,rig.outerB.getPivotInB(null));
                assertEquals(0,forwardEndIsB ? rig.second : rig.first,0);
                assertInstanceOf(EmptyShape.class,forwardEndIsB ? rig.skinB : rig.skinA);
                assertEquals(1,rig.boundary().size(),"exact zero has no degenerate collision hull");
                assertEquals(before,rig.energy(),1e-6,"reparameterization preserves all material energy");
                for (int i = 0; i < bodies.size(); ++i) {
                    var body = bodies.get(i);
                    assertEquals(locations.get(i),body.getPhysicsLocation(null));
                    assertEquals(rotations.get(i),body.getPhysicsRotation(null));
                    assertEquals(velocities.get(i),body.getLinearVelocity(null));
                    assertEquals(angular.get(i),body.getAngularVelocity(null));
                    assertEquals(masses.get(i),body.getMass());
                    assertEquals(inertias.get(i),body.getInverseInertiaLocal(null));
                    for (int axis = 0; axis < 3; ++axis)
                        assertTrue(Float.isFinite(inertias.get(i).get(axis)) && inertias.get(i).get(axis) > 0);
                }
                var installed = rig.boundary();
                maxBoundary = Math.max(maxBoundary,Math.max(ExtensibleSpanNativeTest.boundaryDistance(boundary,installed),
                        ExtensibleSpanNativeTest.boundaryDistance(installed,boundary)));
                for (int n = 0; n < 24; ++n) {
                    double previous = rig.energy(); rig.step();
                    peak = Math.max(peak,rig.energy()); maxGain = Math.max(maxGain,rig.energy()-previous);
                    maxFold = Math.max(maxFold,rig.installedFoldGap());
                    maxTangent = Math.max(maxTangent,tangentGap(rig,wheels));
                    maxImpulse = Math.max(maxImpulse,rig.supportImpulse()); minSupport = Math.min(minSupport,rig.supportImpulse());
                    for (long manifold : rig.space.listManifoldIds()) for (long point : com.jme3.bullet.collision.PersistentManifolds.listPointIds(manifold))
                        maxPenetration = Math.max(maxPenetration,-com.jme3.bullet.collision.ManifoldPoints.getDistance1(point));
                    var work = rig.coupling.solveWork();
                    var physical = rig.coupling.physicalWork();
                    maxWorkError = Math.max(maxWorkError,Math.abs(physical[0]+physical[1]+physical[2]-work[3]));
                    maxImpulseResidual = Math.max(maxImpulseResidual,work[4]);
                }
                ++phases;
            }
            System.out.printf("loaded_directional_zero phases=%d boundary=%g fold=%g tangent=%g penetration=%g globalGain=%g stepGain=%g impulse=%g minSupport=%g workError=%g impulseResidual=%g stats=%s%n",
                    phases,maxBoundary,maxFold,maxTangent,maxPenetration,peak-initial,maxGain,maxImpulse,minSupport,maxWorkError,maxImpulseResidual,
                    Arrays.toString(rig.coupling.blockStats()));
            assertTrue(maxBoundary < .005f && maxFold < .02f && maxTangent < .005f && maxPenetration < .005f,
                    "directional zero halves retain the original installed geometry and capture bounds");
            assertTrue(peak <= initial+1 && maxGain <= 1,"unchanged global and step energy bounds");
            assertTrue(minSupport > 0 && maxImpulse < 2*1020*9.81f*DT,"same loaded normal-impulse bound throughout");
            assertTrue(maxWorkError < .001f && maxImpulseResidual < .001f,"actual native impulses explain every velocity change");
        }
    }
}
