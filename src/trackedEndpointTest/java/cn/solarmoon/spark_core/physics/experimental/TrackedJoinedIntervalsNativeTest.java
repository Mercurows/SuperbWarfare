package cn.solarmoon.spark_core.physics.experimental;

import cn.solarmoon.spark_core.physics.NativePhysicsLoader;
import com.atsuishio.superbwarfare.physics.tracked.TrackedJunctionPlane;
import com.atsuishio.superbwarfare.physics.tracked.TrackedFoldEngagement;
import com.atsuishio.superbwarfare.physics.tracked.TrackedTangentGeometry;
import com.atsuishio.superbwarfare.physics.tracked.TrackedTangentKinematics;
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface;
import com.atsuishio.superbwarfare.physics.tracked.TrackedSide;
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleCompiler;
import com.atsuishio.superbwarfare.physics.tracked.TrackedVehicleDefinition;
import kotlinx.serialization.json.Json;
import com.jme3.bullet.PhysicsSoftSpace;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.EmptyShape;
import com.jme3.bullet.collision.shapes.MeshCollisionShape;
import com.jme3.bullet.collision.shapes.infos.IndexedMesh;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

/** Connected lower-belt fixtures with real two-half intervals, both single
 * inclines and independently sprung roads. Experimental rows, no entity drive. */
class TrackedJoinedIntervalsNativeTest {
    private static final float DT = 1f/240, K = 50_000, C = 6_000, PATH_K = 10_000_000, PATH_C = 5_000,
            BEND_K = 10_000, BEND_C = 100;
    static { NativePhysicsLoader.load(); }
    private static Vec3 vec(Vector3f v) { return new Vec3(v.x,v.y,v.z); }
    private static Vector3f vector(Vec3 v) { return new Vector3f((float)v.x,(float)v.y,(float)v.z); }

    static final class Fixture implements AutoCloseable {
        final PhysicsSoftSpace space;
        final boolean ownsSpace;
        final PhysicsRigidBody chassis;
        final ArrayList<PhysicsRigidBody> wheels = new ArrayList<>(),plates = new ArrayList<>(),bodies = new ArrayList<>();
        final ArrayList<Vector3f> mounts = new ArrayList<>();
        final ArrayList<CompoundCollisionShape> shapes = new ArrayList<>();
        final int[] outerPin,endBody,targetPin,outerLeft,outerRight,endLeft,endRight;
        final float[] signs,lengths;
        final int roadCount,plateBase;
        final boolean forward,bent;
        final Quaternion turn;
        final float halfWidth,halfThickness;
        final AuthoredTrackInputs authored;
        final float totalMass;
        final float[] radii;
        final Vector3f[] foldPoints,foldNormals;
        final float[] foldStations;
        final TrackedFoldEngagement[] engagement;
        TrackedTerrainSurface terrain;
        MultiBodyRows rows;
        final float pathRest;
        float installedJoinGap,installedBoundaryChange;
        List<TrackedTangentKinematics.Junction> pins;
        Vector3f[] directions,outerNormals,endNormals;

        Fixture(int roadCount,boolean forward,Quaternion turn) {
            this(roadCount,forward,turn,false);
        }

        Fixture(int roadCount,boolean forward,Quaternion turn,boolean bent) {
            this(roadCount,forward,turn,bent,.2f,.03f);
        }

        Fixture(int roadCount,boolean forward,Quaternion turn,boolean bent,float halfWidth,float halfThickness) {
            this(roadCount,forward,turn,bent,halfWidth,halfThickness,null);
        }

        Fixture(int roadCount,boolean forward,Quaternion turn,boolean bent,float halfWidth,float halfThickness,AuthoredTrackInputs authored) {
            this(roadCount,forward,turn,bent,halfWidth,halfThickness,authored,null,null,0);
        }

        Fixture(int roadCount,boolean forward,Quaternion turn,boolean bent,float halfWidth,float halfThickness,
                AuthoredTrackInputs authored,PhysicsSoftSpace sharedSpace,PhysicsRigidBody sharedChassis,float planeX) {
            ownsSpace = sharedSpace == null;
            space = ownsSpace ? new PhysicsSoftSpace(PhysicsSpace.BroadphaseType.DBVT) : sharedSpace;
            this.roadCount = roadCount; this.forward = forward; this.turn = turn; this.bent = bent;
            this.halfWidth = halfWidth; this.halfThickness = halfThickness;
            this.authored = authored; this.totalMass = authored == null ? 1020 : (float)authored.massKg;
            radii = new float[roadCount+2]; Arrays.fill(radii,.3f);
            foldPoints = new Vector3f[roadCount]; foldNormals = new Vector3f[roadCount]; foldStations = new float[roadCount];
            engagement = new TrackedFoldEngagement[roadCount];
            plateBase = roadCount+3;
            int plateCount = 2*roadCount;
            outerPin = new int[plateCount]; endBody = new int[plateCount]; targetPin = new int[plateCount];
            outerLeft = new int[plateCount]; outerRight = new int[plateCount]; endLeft = new int[plateCount]; endRight = new int[plateCount];
            signs = new float[plateCount]; lengths = new float[plateCount]; Arrays.fill(endBody,-1);
            outerPin[0] = 0; targetPin[0] = 1; endBody[0] = 1; signs[0] = 1;
            for (int interval = 1; interval < roadCount; ++interval) {
                int a = 2*interval-1,b = 2*interval;
                outerPin[a] = interval; outerPin[b] = interval+1;
                targetPin[a] = interval+(forward ? 1 : 0); targetPin[b] = interval+(forward ? 1 : 0);
                if (bent) { signs[a] = 1; signs[b] = -1; engagement[interval] = new TrackedFoldEngagement(); }
                else if (forward) { signs[a] = 1; endBody[a] = b; }
                else { signs[b] = -1; endBody[b] = a; }
            }
            int last = plateCount-1; outerPin[last] = roadCount+1; targetPin[last] = roadCount; endBody[last] = last-1; signs[last] = -1;
            for (int i = 0; i < plateCount; ++i) {
                outerLeft[i] = leftAtPin(outerPin[i]); outerRight[i] = rightAtPin(outerPin[i]);
                endLeft[i] = leftAtPin(targetPin[i]); endRight[i] = rightAtPin(targetPin[i]);
            }
            // Keep1020kg and the original support gate while increasing topology.
            // These reference masses are not the production vehicle parameters.
            float sprungMass = authored == null ? 1020-10-50*roadCount-10*plateCount : (float)authored.sprungMassKg;
            assertTrue(sprungMass > 0);
            chassis = sharedChassis != null ? sharedChassis : chassis(authored,sprungMass);
            try {
            space.setGravity(turn.toRotationMatrix().mult(new Vector3f(0,-9.81f,0),new Vector3f())); space.getSolverInfo().setNumIterations(80); space.getSolverInfo().setContactErp(.1f);
            if (sharedChassis == null) {
            chassis.setPhysicsLocation(new Vector3f(0,authored == null ? .8f : (float)authored.lift,0)); chassis.setEnableSleep(false); chassis.setDamping(0,0);
            // The same .6m reference cube as the single-interval load, now with
            // no collision surface. EmptyShape must not erase material inertia.
            float inverseInertia = 1/(sprungMass*.6f*.6f/6);
            if (authored == null) chassis.setInverseInertiaLocal(new Vector3f(inverseInertia,inverseInertia,inverseInertia));
            chassis.setCollisionGroup(4); chassis.setCollideWithGroups(0); space.addCollisionObject(chassis);
            }
            bodies.add(chassis);
            for (int i = 0; i < roadCount+2; ++i) {
                var wheel = new PhysicsRigidBody(new EmptyShape(false),authored == null ? i == 0 || i == roadCount+1 ? 5 : 50
                        : (float)authored.wheels.get(i).getMassKg());
                wheel.setPhysicsLocation(authored == null ? new Vector3f(0,halfThickness+(i == 0 || i == roadCount+1 ? .5f : .3f),i-(roadCount+1)/2f)
                        : vector(authored.centers.get(i)).addLocal(planeX,0,0));
                wheel.setInverseInertiaLocal(authored == null ? new Vector3f(12,12,12) : authored.wheelInverseInertia(i)); wheel.setEnableSleep(false); wheel.setDamping(0,0);
                wheel.setCollisionGroup(4); wheel.setCollideWithGroups(0); space.addCollisionObject(wheel);
                wheels.add(wheel); bodies.add(wheel);
                if (authored == null) mounts.add(wheel.getPhysicsLocation(null).subtract(chassis.getPhysicsLocation(null)));
                else {
                    var bind = authored.wheels.get(i).getBindCenter(); mounts.add(new Vector3f(planeX,(float)bind.y,(float)bind.z));
                    radii[i] = (float)(authored.wheels.get(i).getRadius()+halfThickness);
                }
            }
            pins = pins();
            for (int interval = 1; interval < roadCount; ++interval) {
                var a = vector(pins.get(interval).getPoint()); var b = vector(pins.get(interval+1).getPoint());
                float fraction = interval%2 == 0 ? .68f : .37f;
                foldPoints[interval] = a.add(b.subtract(a).mult(fraction));
                foldPoints[interval].y = halfThickness+.04f;
            }
            for (int i = 0; i < plateCount; ++i) {
                var start = vector(pins.get(outerPin[i]).getPoint()); var target = vector(pins.get(targetPin[i]).getPoint());
                if (isFoldHalf(i)) target = foldPoints[(i+1)/2];
                var direction = signs[i] == 0 ? Vector3f.UNIT_Z.clone() : target.subtract(start).mult(signs[i]).normalize();
                var rotation = new Quaternion().fromAxes(Vector3f.UNIT_X,direction.cross(Vector3f.UNIT_X),direction);
                var shape = new CompoundCollisionShape(1); shape.addChildShape(new EmptyShape(false),new Vector3f()); shapes.add(shape);
                var plate = new PhysicsRigidBody(shape,authored == null ? 10 : (float)authored.plates.get(i).getMassKg()); plate.setPhysicsLocation(start); plate.setPhysicsRotation(rotation);
                var materialInertia = authored == null
                        ? new Vector3f(1f/(10*(.06f*.06f/12+1f/3)),1f/(10*(.4f*.4f/12+1f/3)),12f/(10*(.4f*.4f+.06f*.06f)))
                        : authored.plateInverseInertia(i);
                plate.setInverseInertiaLocal(materialInertia);
                plate.setCollisionGroup(2); plate.setCollideWithGroups(1); plate.setFriction(.8f); plate.setDamping(0,0); plate.setEnableSleep(false);
                plates.add(plate); bodies.add(plate); space.addCollisionObject(plate);
            }
            for (var body : bodies) {
                if (body == sharedChassis) continue;
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null),new Vector3f()));
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null)));
            }
            var vertices = new ArrayList<Vector3f>(); var indices = new ArrayList<Integer>();
            if (bent) {
                // Each interval has one actual finite convex ridge and two
                // finite supporting faces. Alternate stations avoid equal halves.
                // Flat shoulders make the outer road transitions concave. A
                // steeper descending shoulder would create an extra real crest
                // inside the last captured tangent and change this fixture.
                var profile = new ArrayList<Vector3f>(); profile.add(new Vector3f(0,0,-6));
                for (int road = 1; road <= roadCount; ++road) {
                    profile.add(new Vector3f(0,0,authored == null ? road-(roadCount+1)/2f : (float)authored.centers.get(road).z));
                    if (road < roadCount) profile.add(new Vector3f(0,.04f,foldPoints[road].z));
                }
                profile.add(new Vector3f(0,0,6));
                float terrainWidth = ownsSpace ? 3 : halfWidth+.2f;
                for (var p : profile) { vertices.add(p.add(planeX-terrainWidth,0,0)); vertices.add(p.add(planeX+terrainWidth,0,0)); }
                for (int strip = 0; strip < profile.size()-1; ++strip) {
                    int a = 2*strip; for (int vertex : new int[]{a,a+1,a+3,a,a+3,a+2}) indices.add(vertex);
                }
            } else {
                float terrainWidth = ownsSpace ? 3 : halfWidth+.2f;
                vertices.addAll(List.of(new Vector3f(planeX-terrainWidth,0,-6),new Vector3f(planeX+terrainWidth,0,-6),new Vector3f(planeX+terrainWidth,0,6),new Vector3f(planeX-terrainWidth,0,6)));
                indices.addAll(List.of(0,1,2,0,2,3));
            }
            int[] triangles = indices.stream().mapToInt(Integer::intValue).toArray();
            var mesh = new MeshCollisionShape(true,new IndexedMesh(vertices.toArray(Vector3f[]::new),triangles)); mesh.setMargin(.02f);
            var floor = new PhysicsRigidBody(mesh,0); floor.setPhysicsLocation(new Vector3f(0,-.02f,0));
            floor.setPhysicsLocation(turn.toRotationMatrix().mult(floor.getPhysicsLocation(null),new Vector3f())); floor.setPhysicsRotation(turn);
            floor.setCollisionGroup(1); floor.setCollideWithGroups(2); floor.setFriction(.8f); space.addCollisionObject(floor);
            terrain = new TrackedTerrainSurface(vertices.stream().map(p -> turn.toRotationMatrix().mult(p.add(0,-.02f,0),new Vector3f())).toList(),triangles,.02f);
            pins = pins(); if (bent) captureCorners();
            geometry(); pathRest = pathLength()-20_000/PATH_K;
            if (ownsSpace) {
            rows = new MultiBodyRows(space,bodies); rows.setEqualityBlock(true); rows.setProjectedContacts(true); rows.setMarginFaceContacts(true);
            if (halfWidth != .2f || halfThickness != .03f) {
                var sections = new float[bodies.size()*2];
                for (int body = 0; body < bodies.size(); ++body) { sections[body*2] = halfWidth; sections[body*2+1] = halfThickness; }
                rows.setSectionHalfExtents(sections);
            }
            }
            } catch (RuntimeException | Error failure) {
                try { close(); } catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        static PhysicsRigidBody chassis(AuthoredTrackInputs input,float mass) {
            if (input == null) return new PhysicsRigidBody(new EmptyShape(false),mass);
            var shape = new CompoundCollisionShape(input.spec.getHullBoxes().size());
            for (var box : input.spec.getHullBoxes()) {
                var rotation = box.getRotation();
                var child = new BoxCollisionShape(vector(box.getHalfExtents())); child.setMargin(.001f);
                shape.addChildShape(child,vector(box.getCenter()),new Quaternion(rotation.getX(),rotation.getY(),rotation.getZ(),rotation.getW()).toRotationMatrix());
            }
            return new PhysicsRigidBody(shape,mass);
        }

        boolean isFoldHalf(int half) { return bent && half > 0 && half < 2*roadCount-1; }
        int liveInterval(int interval) { return 2*interval-(forward ? 1 : 0); }
        int leftAtPin(int pin) { return pin <= 1 ? 0 : pin == roadCount+1 ? 2*roadCount-1 : bent ? 2*(pin-1) : liveInterval(pin-1); }
        int rightAtPin(int pin) { return pin == 0 ? 0 : pin >= roadCount ? 2*roadCount-1 : bent ? 2*pin-1 : liveInterval(pin); }
        List<Integer> live() {
            var active = new ArrayList<Integer>(); active.add(0);
            for (int i = 1; i < roadCount; ++i) {
                if (bent) { active.add(2*i-1); active.add(2*i); }
                else active.add(liveInterval(i));
            }
            active.add(2*roadCount-1); return active;
        }

        void captureCorners() {
            var basis = chassis.getPhysicsRotation(null).toRotationMatrix();
            var up = basis.mult(Vector3f.UNIT_Y,new Vector3f()); var axle = basis.mult(Vector3f.UNIT_X,new Vector3f());
            for (int interval = 1; interval < roadCount; ++interval) {
                var a = vector(pins.get(interval).getPoint()); var b = vector(pins.get(interval+1).getPoint());
                var candidates = terrain.corners(a,b,up,axle,halfWidth,halfThickness).stream().filter(c -> c.getConvex() && c.getCoveredWidth() > 2*halfWidth-.001f).toList();
                if (candidates.size() != 1) System.out.printf("joined_fold_candidates interval=%d a=%s b=%s candidates=%s%n",interval,a,b,candidates);
                assertEquals(1,candidates.size(),"one real finite crest in each supported interval");
                var decision = engagement[interval].advance(candidates,forward,-.003f,-.009f);
                assertNotNull(decision.getCorner()); assertTrue(decision.getSupported());
                var corner = decision.getCorner(); var plane = corner.stationPlane(space.getGravity(null).negate());
                assertNotNull(plane);
                foldPoints[interval] = corner.getPoint(); foldNormals[interval] = plane.getNormal(); foldStations[interval] = plane.getCoordinate();
            }
        }

        Vector3f endTarget(int half) {
            return isFoldHalf(half) ? foldPoints[(half+1)/2] : plates.get(endBody[half]).getPhysicsLocation(null);
        }

        List<TrackedTangentKinematics.Junction> pins() {
            var q = chassis.getPhysicsRotation(null);
            return TrackedTangentKinematics.INSTANCE.evaluatePins(vec(chassis.getPhysicsLocation(null)),new Quaterniond(q.getX(),q.getY(),q.getZ(),q.getW()),
                    java.util.stream.IntStream.range(0,wheels.size()).mapToObj(i -> new TrackedTangentGeometry.Circle(vec(wheels.get(i).getPhysicsLocation(null)),radii[i])).toList());
        }

        Vector3f shared(int left,int right) { return vector(TrackedJunctionPlane.INSTANCE.between(vec(directions[left]),vec(directions[right])).getDirection()); }
        void geometry() {
            installedBoundaryChange = 0;
            var oldBoundary = bent && rows != null ? boundary() : List.<ExtensibleSpanNativeTest.BoundaryBox>of();
            directions = plates.stream().map(p -> p.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f())).toArray(Vector3f[]::new);
            outerNormals = new Vector3f[plates.size()]; endNormals = new Vector3f[plates.size()];
            for (int i = 0; i < plates.size(); ++i) {
                outerNormals[i] = shared(outerLeft[i],outerRight[i]); endNormals[i] = isFoldHalf(i) ? foldNormals[(i+1)/2] : shared(endLeft[i],endRight[i]);
                lengths[i] = signs[i] == 0 ? 0 : isFoldHalf(i)
                        ? (foldStations[(i+1)/2]-plates.get(i).getPhysicsLocation(null).dot(endNormals[i]))/directions[i].dot(endNormals[i])
                        : endTarget(i).subtract(plates.get(i).getPhysicsLocation(null)).dot(endNormals[i])/directions[i].dot(endNormals[i]);
            }
            for (int i = 0; i < plates.size(); ++i) {
                assertTrue(signs[i] == 0 || lengths[i]*signs[i] > 0,"the installed endpoint remains inside its signed extension chart");
                var basis = plates.get(i).getPhysicsRotation(null).toRotationMatrix(); var up = basis.mult(Vector3f.UNIT_Y,new Vector3f());
                var axle = basis.mult(Vector3f.UNIT_X,new Vector3f());
                float os = up.dot(outerNormals[i])/directions[i].dot(outerNormals[i]),ow = axle.dot(outerNormals[i])/directions[i].dot(outerNormals[i]);
                float fs = up.dot(endNormals[i])/directions[i].dot(endNormals[i]),fw = axle.dot(endNormals[i])/directions[i].dot(endNormals[i]);
                var skin = lengths[i] >= 0 ? ExtensibleSpanNativeTest.Span.stationSkin(Math.abs(lengths[i]),os,ow,fs,fw,false,halfWidth,halfThickness)
                        : ExtensibleSpanNativeTest.Span.stationSkin(Math.abs(lengths[i]),fs,fw,os,ow,false,halfWidth,halfThickness);
                if (isFoldHalf(i)) {
                    int other = i%2 == 1 ? i+1 : i-1;
                    var cap = outerNormals[other].mult(signs[i]);
                    var center = plates.get(i).getPhysicsLocation(null).add(directions[i].mult(lengths[i]/2));
                    var capNormal = new Vector3f(axle.dot(cap),up.dot(cap),directions[i].dot(cap));
                    float offset = cap.dot(plates.get(other).getPhysicsLocation(null).subtract(center));
                    skin = lengths[i] >= 0 ? ExtensibleSpanNativeTest.Span.boundedSkin(Math.abs(lengths[i]),os,ow,fs,fw,capNormal,offset,halfWidth,halfThickness)
                            : ExtensibleSpanNativeTest.Span.boundedSkin(Math.abs(lengths[i]),fs,fw,os,ow,capNormal,offset,halfWidth,halfThickness);
                }
                var shape = shapes.get(i); shape.removeChildShape(shape.listChildren()[0].getShape());
                shape.addChildShape(skin,new Vector3f(0,0,lengths[i]/2));
            }
            installedJoinGap = installedJoinGap();
            if (!oldBoundary.isEmpty()) {
                var nextBoundary = boundary();
                for (int i = 0; i < nextBoundary.size(); ++i) {
                    var old = List.of(oldBoundary.get(i)); var next = List.of(nextBoundary.get(i));
                    installedBoundaryChange = Math.max(installedBoundaryChange,Math.max(ExtensibleSpanNativeTest.boundaryDistance(old,next),
                            ExtensibleSpanNativeTest.boundaryDistance(next,old)));
                }
            }
        }

        List<ExtensibleSpanNativeTest.BoundaryBox> boundary() {
            var result = new ArrayList<ExtensibleSpanNativeTest.BoundaryBox>();
            for (int half : live()) {
                var child = shapes.get(half).listChildren()[0];
                var shape = (com.jme3.bullet.collision.shapes.HullCollisionShape)child.getShape();
                var vertices = shape.copyHullVertices(); var points = new ArrayList<Vector3f>();
                for (int i = 0; i < vertices.length; i += 3) points.add(new Vector3f(vertices[i],vertices[i+1],vertices[i+2]));
                var rotation = plates.get(half).getPhysicsRotation(null);
                var center = rotation.toRotationMatrix().mult(child.copyOffset(null),new Vector3f()).addLocal(plates.get(half).getPhysicsLocation(null));
                result.add(new ExtensibleSpanNativeTest.BoundaryBox(center,rotation,new Vector3f(halfWidth,halfThickness,Math.abs(lengths[half])/2),points,shape.getMargin()));
            }
            return result;
        }

        float installedJoinGap() {
            float gap = 0;
            var active = live();
            for (int join = 1; join < active.size(); ++join) {
                int left = active.get(join-1),right = active.get(join);
                for (float x : new float[]{-halfWidth,halfWidth}) for (float y : new float[]{-halfThickness,halfThickness}) {
                    var pa = skinEnd(left,signs[left] > 0,x,y); var pb = skinEnd(right,signs[right] < 0,x,y);
                    gap = Math.max(gap,pa.distance(pb));
                }
            }
            return gap;
        }

        /** End vertices come from the installed native hull, not ideal planes.
         * The two interval zero halves are absent and never fill a seam. */
        Vector3f skinEnd(int half,boolean atEnd,float x,float y) {
            var child = shapes.get(half).listChildren()[0];
            var hull = (com.jme3.bullet.collision.shapes.HullCollisionShape)child.getShape();
            var vertices = hull.copyHullVertices(); Vector3f chosen = null;
            for (int v = 0; v < vertices.length; v += 3) if (Math.abs(vertices[v]-x) < 1e-6f && Math.abs(vertices[v+1]-y) < 1e-6f) {
                var point = new Vector3f(vertices[v],vertices[v+1],vertices[v+2]);
                boolean positive = atEnd == (signs[half] > 0);
                if (chosen == null || (positive ? point.z > chosen.z : point.z < chosen.z)) chosen = point;
            }
            assertNotNull(chosen,"installed hull retains its actual width/thickness corner");
            return plates.get(half).getPhysicsRotation(null).toRotationMatrix().mult(chosen.add(child.copyOffset(null)),new Vector3f())
                    .addLocal(plates.get(half).getPhysicsLocation(null));
        }

        static void add(float[] data,int row,int count,int body,Vector3f linear,Vector3f angular) {
            int o = (row*count+body)*6;
            data[o] += linear.x; data[o+1] += linear.y; data[o+2] += linear.z;
            data[o+3] += angular.x; data[o+4] += angular.y; data[o+5] += angular.z;
        }
        float coordinate(int i) {
            var up = chassis.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
            var q = chassis.getPhysicsRotation(null).toRotationMatrix().mult(mounts.get(i),new Vector3f()).addLocal(chassis.getPhysicsLocation(null));
            return wheels.get(i).getPhysicsLocation(null).subtract(q).dot(up);
        }
        float pathLength() {
            float length = 0;
            var actual = plates.stream().map(p -> p.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f())).toList();
            for (int i = 0; i < plates.size(); ++i) if (signs[i] != 0) {
                var d = actual.get(i);
                var n = isFoldHalf(i) ? foldNormals[(i+1)/2]
                        : vector(TrackedJunctionPlane.INSTANCE.between(vec(actual.get(endLeft[i])),vec(actual.get(endRight[i]))).getDirection());
                length += signs[i]*(isFoldHalf(i) ? foldStations[(i+1)/2]-plates.get(i).getPhysicsLocation(null).dot(n)
                        : endTarget(i).subtract(plates.get(i).getPhysicsLocation(null)).dot(n))/d.dot(n);
            }
            return length;
        }
        double energy() {
            double e = 0;
            var gravity = space.getGravity(null);
            for (var body : bodies) e += body.kineticEnergy()-body.getMass()*gravity.dot(body.getPhysicsLocation(null));
            for (int i = 1; i <= roadCount; ++i) {
                double q = coordinate(i); e += authored == null ? chassis.getMass()*9.81/roadCount*q+.5*K*q*q
                        : .5*authored.wheels.get(i).getSuspension().getStiffnessNPerM()*q*q;
            }
            if (bent) for (int interval = 1; interval < roadCount; ++interval) {
                double angle = bend(interval).angle(); e += .5*BEND_K*angle*angle;
            }
            double stretch = pathLength()-pathRest; return e+.5*PATH_K*stretch*stretch;
        }

        void sharedTorque(float[] data,int row,int left,int right,Vector3f torque) {
            var reaction = TrackedJunctionPlane.INSTANCE.between(vec(directions[left]),vec(directions[right])).reaction(vec(torque));
            add(data,row,bodies.size(),plateBase+left,new Vector3f(),vector(reaction.getFirst()));
            add(data,row,bodies.size(),plateBase+right,new Vector3f(),vector(reaction.getSecond()));
        }

        ExtensibleSpanNativeTest.Span.Bend bend(int interval) {
            var frame = chassis.getPhysicsRotation(null).toRotationMatrix();
            var first = plates.get(2*interval-1).getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f());
            var second = plates.get(2*interval).getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f());
            return ExtensibleSpanNativeTest.Span.bendOf(frame.mult(Vector3f.UNIT_X,new Vector3f()),first,second);
        }

        Vector3f endpoint(int half) {
            return plates.get(half).getPhysicsLocation(null).add(plates.get(half).getPhysicsRotation(null).toRotationMatrix()
                    .mult(new Vector3f(0,0,lengths[half]),new Vector3f()));
        }

        private static Vector3f closureDirection(Vector3f normal,com.jme3.math.Matrix3f frame,int axis) {
            var across = frame.mult(Vector3f.UNIT_X,new Vector3f());
            across.subtractLocal(normal.mult(across.dot(normal))); across.divideLocal(across.length());
            return axis == 0 ? across : normal.cross(across).normalize();
        }

        Prepared prepare() {
            pins = pins(); if (bent) captureCorners(); geometry(); int count = bodies.size(),row = 0,rowsCount = 19*roadCount+14;
            var data = new float[rowsCount*count*6]; var bounds = new float[rowsCount*3]; var compliance = new float[rowsCount];
            var frame = chassis.getPhysicsRotation(null).toRotationMatrix();
            for (int wheel = 0; wheel < wheels.size(); ++wheel) {
                var body = wheels.get(wheel); var lever = body.getPhysicsLocation(null).subtract(chassis.getPhysicsLocation(null));
                var error = body.getPhysicsLocation(null).subtract(chassis.getPhysicsLocation(null).add(frame.mult(mounts.get(wheel),new Vector3f())));
                for (int axis = 0; axis < 3; ++axis,++row) {
                    var unit = new Vector3f(); unit.set(axis,1); var direction = frame.mult(unit,new Vector3f());
                    add(data,row,count,0,direction.negate(),direction.cross(lever)); add(data,row,count,wheel+1,direction,new Vector3f());
                    if (axis == 1 && wheel != 0 && wheel != roadCount+1) {
                        float stiffness = authored == null ? K : (float)authored.wheels.get(wheel).getSuspension().getStiffnessNPerM();
                        float damping = C,preload = authored == null ? chassis.getMass()*9.81f/roadCount : 0;
                        if (authored != null) {
                            var rate = body.getLinearVelocity(null).subtract(chassis.getLinearVelocity(null)).subtractLocal(chassis.getAngularVelocity(null).cross(lever));
                            var suspension = authored.wheels.get(wheel).getSuspension();
                            damping = (float)(rate.dot(direction) >= 0 ? suspension.getCompressionDampingNsPerM() : suspension.getReboundDampingNsPerM());
                            assertTrue(coordinate(wheel) < suspension.getTravelUp() && coordinate(wheel) > -suspension.getTravelDown(),"authored test remains inside ordinary suspension travel");
                        }
                        float denominator = damping+DT*stiffness; bounds[row*3] = -(preload+stiffness*coordinate(wheel))/denominator; compliance[row] = 1/(DT*denominator);
                    } else bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.dot(direction)/DT));
                }
                for (int axis = 0; axis < 3; ++axis,++row) {
                    var unit = new Vector3f(); unit.set(axis,1); var other = new Vector3f(); other.set((axis+1)%3,1);
                    var a = frame.mult(unit,new Vector3f()); var b = body.getPhysicsRotation(null).toRotationMatrix().mult(other,new Vector3f());
                    var gradient = b.cross(a); add(data,row,count,wheel+1,new Vector3f(),gradient); add(data,row,count,0,new Vector3f(),gradient.negate());
                    bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*a.dot(b)/DT));
                }
            }
            for (int i = 0; i < plates.size(); ++i) for (int axis = 0; axis < 3; ++axis,++row) {
                var direction = new Vector3f(); direction.set(axis,1); var pin = pins.get(outerPin[i]);
                var reaction = pin.getChassis().reaction(vec(direction));
                add(data,row,count,0,vector(reaction.getFirst()),vector(reaction.getSecond()));
                for (int wheel = 0; wheel < wheels.size(); ++wheel) {
                    var wheelReaction = pin.getWheels().get(wheel).reaction(vec(direction));
                    add(data,row,count,wheel+1,vector(wheelReaction.getFirst()),vector(wheelReaction.getSecond()));
                }
                add(data,row,count,plateBase+i,direction.negate(),new Vector3f());
                var error = vector(pin.getPoint()).subtract(plates.get(i).getPhysicsLocation(null));
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.get(axis)/DT));
            }
            for (int i = 0; i < plates.size(); ++i) if (signs[i] != 0 && !isFoldHalf(i)) for (int axis = 0; axis < 2; ++axis,++row) {
                var n = endNormals[i]; var direction = closureDirection(n,frame,axis); var d = directions[i]; float factor = direction.dot(d)/d.dot(n);
                var linear = direction.subtract(n.mult(factor)); var lever = d.mult(lengths[i]);
                add(data,row,count,plateBase+i,linear,lever.cross(linear)); add(data,row,count,plateBase+endBody[i],linear.negate(),new Vector3f());
                var target = plates.get(endBody[i]).getPhysicsLocation(null); var endpoint = plates.get(i).getPhysicsLocation(null).add(lever);
                sharedTorque(data,row,endLeft[i],endRight[i],endpoint.subtract(target).cross(n).mult(factor));
                assertEquals(0,endpoint.subtract(target).dot(n),2e-6,"extending endpoint lies on its target plane");
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*endpoint.subtract(target).dot(direction)/DT));
            }
            if (bent) for (int interval = 1; interval < roadCount; ++interval) for (int axis = 0; axis < 2; ++axis,++row) {
                int first = 2*interval-1,second = 2*interval;
                var direction = closureDirection(endNormals[first],frame,axis);
                for (int half : new int[]{first,second}) {
                    var n = endNormals[half]; var d = directions[half];
                    var linear = direction.subtract(n.mult(direction.dot(d)/d.dot(n))).mult(half == first ? 1 : -1);
                    add(data,row,count,plateBase+half,linear,d.mult(lengths[half]).cross(linear));
                }
                var error = endpoint(first).subtract(endpoint(second));
                assertEquals(0,error.dot(endNormals[first]),2e-6,"both fold endpoints share one terrain plane");
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*error.dot(direction)/DT));
            }
            for (int i = 0; i < plates.size(); ++i) for (int axis = 1; axis < 3; ++axis,++row) {
                var unit = new Vector3f(); unit.set(axis,1); var transverse = frame.mult(unit,new Vector3f());
                var axle = plates.get(i).getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X,new Vector3f());
                var gradient = axle.cross(transverse); add(data,row,count,plateBase+i,new Vector3f(),gradient); add(data,row,count,0,new Vector3f(),gradient.negate());
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*axle.dot(transverse)/DT));
            }
            for (int interval = 1; interval < roadCount; ++interval) {
                int left = 2*interval-1;
                if (bent) {
                    var bend = bend(interval); float denominator = BEND_C+DT*BEND_K;
                    add(data,row,count,0,new Vector3f(),bend.loadGradient());
                    add(data,row,count,plateBase+left,new Vector3f(),bend.firstGradient());
                    add(data,row,count,plateBase+left+1,new Vector3f(),bend.secondGradient());
                    bounds[row*3] = -BEND_K*bend.angle()/denominator; compliance[row] = 1/(DT*denominator); ++row;
                    continue;
                }
                var normal = plates.get(left+1).getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
                var gradient = directions[left].cross(normal); add(data,row,count,plateBase+left,new Vector3f(),gradient); add(data,row,count,plateBase+left+1,new Vector3f(),gradient.negate());
                bounds[row*3] = Math.max(-.2f,Math.min(.2f,-.2f*directions[left].dot(normal)/DT)); ++row;
            }
            for (int i = 0; i < plates.size(); ++i) if (signs[i] != 0) {
                var n = endNormals[i]; var d = directions[i]; var linear = n.mult(-signs[i]/d.dot(n));
                add(data,row,count,plateBase+i,linear,d.mult(lengths[i]).cross(linear));
                if (isFoldHalf(i)) continue;
                add(data,row,count,plateBase+endBody[i],linear.negate(),new Vector3f());
                var endpoint = plates.get(i).getPhysicsLocation(null).add(d.mult(lengths[i]));
                var torque = endpoint.subtract(plates.get(endBody[i]).getPhysicsLocation(null)).cross(n).mult(signs[i]/d.dot(n));
                sharedTorque(data,row,endLeft[i],endRight[i],torque);
            }
            bounds[row*3] = -PATH_K*(pathLength()-pathRest)/(PATH_C+DT*PATH_K); compliance[row] = 1/(DT*(PATH_C+DT*PATH_K)); ++row;
            assertEquals(rowsCount,row);
            // Internal passive reactions are independent of the external
            // 2mgdt support acceptance gate. There is no authored clutch here.
            float rowLimit = ExtensibleSpanNativeTest.Span.INTERNAL_REACTION_LIMIT;
            for (int r = 0; r < row; ++r) { bounds[r*3+1] = -rowLimit; bounds[r*3+2] = rowLimit; }
            var geometry = new float[count*11]; var normals = new float[count*3]; var outer = new float[count*3];
            int[] sources = new int[count],previous = new int[count*3],next = new int[count*3],caps = new int[count],capFrames = new int[count];
            var capNormals = new float[count*3];
            Arrays.fill(sources,-1); Arrays.fill(previous,-1); Arrays.fill(next,-1); Arrays.fill(caps,-1); Arrays.fill(capFrames,-1);
            var previousAxes = new float[count*9]; var nextAxes = new float[count*9];
            for (int i = 0; i < count; ++i) { normals[i*3+2] = 1; outer[i*3+2] = 1; }
            for (int i = 0; i < plates.size(); ++i) {
                int body = plateBase+i,o = body*11; geometry[o+5] = 1; geometry[o+7] = 1; geometry[o+9] = lengths[i]; geometry[o+10] = 1;
                normals[body*3] = endNormals[i].x; normals[body*3+1] = endNormals[i].y; normals[body*3+2] = endNormals[i].z;
                outer[body*3] = outerNormals[i].x; outer[body*3+1] = outerNormals[i].y; outer[body*3+2] = outerNormals[i].z;
                if (signs[i] != 0 && !isFoldHalf(i)) sources[body] = plateBase+endBody[i];
                if (isFoldHalf(i)) {
                    int other = i%2 == 1 ? i+1 : i-1;
                    caps[body] = plateBase+other;
                    var cap = outerNormals[other].mult(signs[i]);
                    capNormals[body*3] = cap.x; capNormals[body*3+1] = cap.y; capNormals[body*3+2] = cap.z;
                    int at = body*3+2; previous[at] = plateBase+outerLeft[other]; next[at] = plateBase+outerRight[other];
                    previousAxes[at*3+2] = 1; nextAxes[at*3+2] = 1;
                }
                for (int cut = 0; cut < 2; ++cut) {
                    if (cut == 1 && isFoldHalf(i)) continue;
                    int at = body*3+cut; previous[at] = plateBase+(cut == 0 ? outerLeft[i] : endLeft[i]);
                    next[at] = plateBase+(cut == 0 ? outerRight[i] : endRight[i]); previousAxes[at*3+2] = 1; nextAxes[at*3+2] = 1;
                }
            }
            return new Prepared(bodies,data,bounds,compliance,geometry,normals,outer,sources,previous,next,
                    caps,capFrames,capNormals,previousAxes,nextAxes);
        }

        void step() {
            prepare().install(rows);
            space.update(DT,0,StepFlag.contactConceived|StepFlag.contactProcessed);
            finiteState();
        }

        void finiteState() {
            for (int body = 0; body < bodies.size(); ++body) {
                var material = bodies.get(body);
                for (var value : List.of(material.getPhysicsLocation(null),material.getLinearVelocity(null),material.getAngularVelocity(null)))
                    for (int axis = 0; axis < 3; ++axis) assertTrue(Float.isFinite(value.get(axis)),"finite material state body="+body);
            }
        }

        float captureGap() {
            var target = pins(); float gap = 0;
            for (int i = 0; i < plates.size(); ++i) gap = Math.max(gap,plates.get(i).getPhysicsLocation(null).distance(vector(target.get(outerPin[i]).getPoint())));
            return gap;
        }
        float closureGap() {
            float gap = 0;
            for (int i = 0; i < plates.size(); ++i) if (signs[i] != 0) {
                var target = isFoldHalf(i) ? endpoint(i%2 == 1 ? i+1 : i-1) : endTarget(i);
                gap = Math.max(gap,endpoint(i).distance(target));
            }
            return gap;
        }
        float foldTargetGap() {
            float gap = 0;
            for (int interval = 1; interval < roadCount; ++interval) {
                gap = Math.max(gap,Math.max(endpoint(2*interval-1).distance(foldPoints[interval]),endpoint(2*interval).distance(foldPoints[interval])));
            }
            return gap;
        }
        @Override public void close() {
            if (ownsSpace) { if (rows != null) { rows.close(); rows = null; } space.destroy(); }
        }
    }

    /** Detached local rows can be assembled into one island with a shared hull.
     * This changes only participant indices, not coefficients or material state. */
    record Prepared(List<PhysicsRigidBody> bodies,float[] coefficients,float[] bounds,float[] compliance,
                    float[] geometry,float[] normals,float[] outer,int[] sources,int[] previous,int[] next,
                    int[] caps,int[] capFrames,float[] capNormals,float[] previousAxes,float[] nextAxes) {
        static Prepared combine(List<PhysicsRigidBody> bodies,List<Prepared> sides) {
            int count = bodies.size(),rowCount = sides.stream().mapToInt(s -> s.compliance.length).sum();
            var coefficients = new float[rowCount*count*6]; var bounds = new float[rowCount*3];
            var compliance = new float[rowCount]; var geometry = new float[count*11];
            var normals = new float[count*3]; var outer = new float[count*3]; var capNormals = new float[count*3];
            var previousAxes = new float[count*9]; var nextAxes = new float[count*9];
            var sources = new int[count]; var caps = new int[count]; var capFrames = new int[count];
            var previous = new int[count*3]; var next = new int[count*3];
            Arrays.fill(sources,-1); Arrays.fill(caps,-1); Arrays.fill(capFrames,-1);
            Arrays.fill(previous,-1); Arrays.fill(next,-1);
            int rowOffset = 0;
            for (var side : sides) {
                int[] map = side.bodies.stream().mapToInt(bodies::indexOf).toArray();
                for (int index : map) assertTrue(index >= 0,"each local body belongs to the common island");
                for (int row = 0; row < side.compliance.length; ++row) for (int body = 0; body < map.length; ++body)
                    System.arraycopy(side.coefficients,(row*map.length+body)*6,coefficients,((rowOffset+row)*count+map[body])*6,6);
                System.arraycopy(side.bounds,0,bounds,rowOffset*3,side.bounds.length);
                System.arraycopy(side.compliance,0,compliance,rowOffset,side.compliance.length);
                for (int body = 0; body < map.length; ++body) {
                    int target = map[body];
                    System.arraycopy(side.geometry,body*11,geometry,target*11,11);
                    System.arraycopy(side.normals,body*3,normals,target*3,3);
                    System.arraycopy(side.outer,body*3,outer,target*3,3);
                    System.arraycopy(side.capNormals,body*3,capNormals,target*3,3);
                    System.arraycopy(side.previousAxes,body*9,previousAxes,target*9,9);
                    System.arraycopy(side.nextAxes,body*9,nextAxes,target*9,9);
                    sources[target] = remap(side.sources[body],map); caps[target] = remap(side.caps[body],map);
                    capFrames[target] = remap(side.capFrames[body],map);
                    for (int cut = 0; cut < 3; ++cut) {
                        previous[target*3+cut] = remap(side.previous[body*3+cut],map);
                        next[target*3+cut] = remap(side.next[body*3+cut],map);
                    }
                }
                rowOffset += side.compliance.length;
            }
            return new Prepared(bodies,coefficients,bounds,compliance,geometry,normals,outer,sources,previous,next,
                    caps,capFrames,capNormals,previousAxes,nextAxes);
        }

        private static int remap(int source,int[] map) { return source < 0 ? -1 : map[source]; }

        void install(MultiBodyRows rows) {
            rows.update(coefficients,bounds); rows.setCompliance(compliance);
            rows.setStationNormals(normals); rows.setOuterNormals(outer); rows.setExtensibleContacts(geometry);
            rows.setMovingStations(sources,new float[bodies.size()*3]);
            rows.setSharedCutNormals(previous,previousAxes,next,nextAxes);
            rows.setIntervalCaps(caps,new float[bodies.size()*3],capFrames,capNormals);
        }
    }

    @Test void twoIntervalsAndBothSingleInclinesShareTheirLoadedJoinsWithIndependentSuspension() {
        checkJoined(3,true,new Quaternion());
    }

    @Test void sixRoadStationsKeepFiveTwoHalfIntervalsAndBothSingleInclinesConnected() {
        checkJoined(6,true,new Quaternion());
    }

    @Test void reversedZeroHalvesKeepAllSixRoadStationsAndSingleInclinesConnected() {
        checkJoined(6,false,new Quaternion());
    }

    @Test void sixRoadTopologyReturnsSharedJoinReactionsInBothRotatedZeroHalfDirections() {
        var turn = new Quaternion().fromAngles(.21f,1.1f,-.17f);
        checkJoined(6,true,turn);
        checkJoined(6,false,turn);
    }

    @Test void twoAdjacentIntervalsBendOverTheirOwnRealRidgesWhileTheirRoadSuspensionsRemainIndependent() {
        checkJoined(3,true,new Quaternion(),true);
    }

    @Test void allFiveIntervalsKeepTwoUnequalLoadedPhysicalHalvesOverIndependentRealRidges() {
        checkJoined(6,true,new Quaternion(),true);
    }

    @Test void fiveRealFoldsKeepTheirConnectedReactionsInAFullyRotatedFrameForEitherOwnershipDirection() {
        var turn = new Quaternion().fromAngles(.21f,1.1f,-.17f);
        checkJoined(6,true,turn,true);
        checkJoined(6,false,turn,true);
    }

    @Test void authored99aMaterialSectionKeepsFiveRealFoldsAndFullWidthSeamsOnTheReferenceMassFixture() throws Exception {
        var definition = Json.Default.decodeFromString(TrackedVehicleDefinition.Companion.serializer(),
                Files.readString(Path.of("src/main/resources/data/superbwarfare/sbw/tracked/ztz_99a.json")));
        var spec = TrackedVehicleCompiler.INSTANCE.compile("superbwarfare:ztz_99a",definition,
                Files.readString(Path.of("src/main/resources/assets/superbwarfare/models/bedrock/vehicle/ztz_99a.geo.json"))).requireSpec();
        var side = spec.side(TrackedSide.LEFT); var envelope = side.getEnvelope(); assertNotNull(envelope);
        assertEquals(5688,side.getPhysicalRuns().stream().mapToDouble(r -> r.getMassKg()).sum(),1e-6);
        assertEquals(55000,spec.getMassKg(),1e-6);
        float hw = (float)(envelope.getWidthM()/2),ht = (float)(envelope.getThicknessM()/2);
        checkJoined(6,true,new Quaternion(),true,hw,ht);
        checkJoined(6,true,new Quaternion().fromAngles(.21f,1.1f,-.17f),true,hw,ht);
    }

    @Test void authored99aRunningGearMassAndMaterialInertiaCarryTheHalfVehicleWithFiveRealFolds() throws Exception {
        var input = AuthoredTrackInputs.load(TrackedSide.LEFT);
        checkJoined(6,true,new Quaternion(),true,(float)input.halfWidth,(float)input.halfThickness,input);
    }

    private static void checkJoined(int roads,boolean forward,Quaternion turn) {
        checkJoined(roads,forward,turn,false);
    }

    private static void checkJoined(int roads,boolean forward,Quaternion turn,boolean bent) {
        checkJoined(roads,forward,turn,bent,.2f,.03f);
    }

    private static void checkJoined(int roads,boolean forward,Quaternion turn,boolean bent,float halfWidth,float halfThickness) {
        checkJoined(roads,forward,turn,bent,halfWidth,halfThickness,null);
    }

    private static void checkJoined(int roads,boolean forward,Quaternion turn,boolean bent,float halfWidth,float halfThickness,AuthoredTrackInputs authored) {
        try (var f = new Fixture(roads,forward,turn,bent,halfWidth,halfThickness,authored)) {
            assertEquals(f.totalMass,f.bodies.stream().mapToDouble(PhysicsRigidBody::getMass).sum(),authored == null ? 1e-5 : .001);
            var inertia = f.bodies.stream().map(b -> b.getInverseInertiaLocal(null)).toList();
            for (int n = 0; n < 240; ++n) f.step();
            double energy = f.energy(),peak = energy,stepGain = 0;
            float impulse = 0,penetration = 0,capture = 0,closure = 0,edge = 0,workError = 0,residual = 0,travel = 0,guideTravel = 0;
            float foldTarget = 0,boundaryChange = 0,minBend = Float.POSITIVE_INFINITY,minHalf = Float.POSITIVE_INFINITY;
            int allSupported = 0;
            double linearResidual = 0,angularResidual = 0,referenceAngularResidual = 0,velocityResidual = 0,spinResidual = 0;
            int worstLinearBody = -1,worstAngularBody = -1;
            var beforeCoordinates = new float[roads+2]; for (int i = 0; i < beforeCoordinates.length; ++i) beforeCoordinates[i] = f.coordinate(i);
            var beforeShapes = f.shapes.stream().map(s -> s.listChildren()[0].getShape()).toList();
            int tested = 1+roads/2; var wheel = f.wheels.get(tested); var velocity = wheel.getLinearVelocity(null); double beforeImpulse = f.energy();
            // Twice one road station's static gravity impulse in this substep:
            // the old 2 N.s probe cannot unload a 1020/3 kg supported station.
            // Include the measured injected work in the new phase baseline.
            float pulse = 2*f.totalMass*9.81f*DT/roads;
            var up = turn.toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
            wheel.applyCentralImpulse(up.mult(pulse)); double injected = f.energy()-beforeImpulse; energy = f.energy(); peak = energy;
            assertTrue(wheel.getLinearVelocity(null).distance(velocity.add(up.mult(pulse/wheel.getMass()))) < 1e-6);
            for (int n = 0; n < 96; ++n) {
                double before = f.energy(); f.step(); peak = Math.max(peak,f.energy()); stepGain = Math.max(stepGain,f.energy()-before);
                float support = 0;
                for (long manifold : f.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold)) {
                    support += ManifoldPoints.getAppliedImpulse(point); penetration = Math.max(penetration,-ManifoldPoints.getDistance1(point));
                }
                assertTrue(support > 0,"only actual plate colliders provide continuous terrain support"); impulse = Math.max(impulse,support);
                capture = Math.max(capture,f.captureGap()); closure = Math.max(closure,f.closureGap());
                // Read the solved native transforms with the actually
                // installed hulls, before the next geometry rebuild.
                edge = Math.max(edge,Math.max(f.installedJoinGap,f.installedJoinGap()));
                if (bent) {
                    foldTarget = Math.max(foldTarget,f.foldTargetGap()); boundaryChange = Math.max(boundaryChange,f.installedBoundaryChange);
                    var contactRows = f.rows.contactRows(); var supported = new boolean[roads];
                    for (int c = 0; c < contactRows.length; c += 16) if (contactRows[c+10] > 1e-5f) {
                        for (int side : new int[]{1,2}) {
                            int half = Math.round(contactRows[c+side])-f.plateBase;
                            if (f.isFoldHalf(half)) supported[(half+1)/2] = true;
                        }
                    }
                    boolean all = true;
                    for (int interval = 1; interval < roads; ++interval) {
                        all &= supported[interval]; minBend = Math.min(minBend,Math.abs(f.bend(interval).angle()));
                        for (int half : new int[]{2*interval-1,2*interval}) minHalf = Math.min(minHalf,Math.abs(f.lengths[half]));
                        assertTrue(Math.abs(Math.abs(f.lengths[2*interval-1])-Math.abs(f.lengths[2*interval])) > .05f,"both halves remain unequal without a midpoint lock");
                    }
                    if (all) ++allSupported;
                }
                travel = Math.max(travel,Math.abs((f.coordinate(tested)-beforeCoordinates[tested])-(f.coordinate(tested-1)-beforeCoordinates[tested-1])));
                guideTravel = Math.max(guideTravel,Math.max(Math.abs(f.coordinate(0)),Math.abs(f.coordinate(roads+1))));
                var work = f.rows.solveWork(); var physical = f.rows.physicalWork();
                workError = Math.max(workError,Math.abs(physical[0]+physical[1]+physical[2]-work[3])); residual = Math.max(residual,work[4]);
                var audit = f.rows.momentumAudit();
                assertEquals(3+17*f.bodies.size(),audit.length);
                linearResidual = Math.max(linearResidual,audit[0]); angularResidual = Math.max(angularResidual,audit[1]);
                referenceAngularResidual = Math.max(referenceAngularResidual,audit[2]);
                for (int body = 0; body < f.bodies.size(); ++body) {
                    int at = 3+17*body; double linearSquared = 0,angularSquared = 0;
                    for (int axis = 0; axis < 3; ++axis) {
                        double dl = audit[at+axis]-audit[at+3+axis],da = audit[at+6+axis]-audit[at+9+axis];
                        linearSquared += dl*dl; angularSquared += da*da;
                    }
                    if (Math.sqrt(linearSquared) >= linearResidual) worstLinearBody = body;
                    if (Math.sqrt(angularSquared) >= angularResidual) worstAngularBody = body;
                    velocityResidual = Math.max(velocityResidual,audit[at+15]); spinResidual = Math.max(spinResidual,audit[at+16]);
                }
                for (int body = 0; body < f.bodies.size(); ++body) assertEquals(inertia.get(body),f.bodies.get(body).getInverseInertiaLocal(null));
                for (int i = 0; i < f.plates.size(); ++i) if (f.signs[i] == 0) assertInstanceOf(EmptyShape.class,f.shapes.get(i).listChildren()[0].getShape());
            }
            for (int i : f.live()) assertNotSame(beforeShapes.get(i),f.shapes.get(i).listChildren()[0].getShape(),"both single inclines and intervals update one actual native hull");
            System.out.printf("joined_intervals roads=%d forward=%s rotation=%s mass=%g authored=%s capture=%g closure=%g edge=%g penetration=%g support=%g globalGain=%g stepGain=%g injected=%g travel=%g guideTravel=%g workError=%g residual=%g stats=%s rejected=%s%n",
                    roads,forward,turn,f.totalMass,authored != null,capture,closure,edge,penetration,impulse,peak-energy,stepGain,injected,travel,guideTravel,workError,residual,Arrays.toString(f.rows.blockStats()),Arrays.toString(f.rows.blockRejections()));
            System.out.printf("joined_momentum_audit linearNs=%g angularNms=%g alternateAngularNms=%g velocityMps=%g spinRadps=%g linearBody=%d angularBody=%d%n",
                    linearResidual,angularResidual,referenceAngularResidual,velocityResidual,spinResidual,worstLinearBody,worstAngularBody);
            if (bent) {
                System.out.printf("joined_real_folds roads=%d rotation=%s width=%g thickness=%g target=%g boundaryChange=%g minBend=%g minHalf=%g allSupported=%d/96%n",
                        roads,turn,2*halfWidth,2*halfThickness,foldTarget,boundaryChange,minBend,minHalf,allSupported);
                assertTrue(foldTarget < .005f && boundaryChange < .005f,"actual solved folds and installed collision boundaries retain the original 5mm gate");
                assertTrue(minBend > .02f && minHalf > .1f && allSupported > 0,"all intervals really bend with two loaded nonzero halves in the same substeps");
            }
            assertTrue(capture < .005f && closure < .02f && edge < .005f && penetration < .005f,"original loaded mechanism geometry limits");
            assertTrue(impulse < 2*f.totalMass*9.81f*DT && peak <= energy+1 && stepGain <= 1,"original two-static-step impulse formula and absolute energy limits");
            assertTrue(travel > 1e-5f && guideTravel < .005f,"independent road response with both guide translations captured");
            assertTrue(workError < .001f && residual < .001f,"every contact and constraint impulse/work is attributed across the whole mechanism");
        }
    }
}
