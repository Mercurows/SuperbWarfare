package cn.solarmoon.spark_core.physics.experimental;

import cn.solarmoon.spark_core.physics.NativePhysicsLoader;
import cn.solarmoon.spark_core.physics.level.SubstepStamp;
import com.atsuishio.superbwarfare.physics.tracked.TrackedFoldEngagement;
import com.atsuishio.superbwarfare.physics.tracked.TrackedSubstepKernel;
import com.atsuishio.superbwarfare.physics.tracked.TrackedTerrainSurface;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.shapes.MeshCollisionShape;
import com.jme3.bullet.collision.shapes.infos.IndexedMesh;
import com.jme3.math.Vector3f;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Loaded ownership handoffs on real triangle terrain, with separate coplanar
 * and changing-slope fixtures. No production solver or entity driving. */
class TrackedCornerExitNativeTest {
    private static final float DT = 1f/240;
    static { NativePhysicsLoader.load(); }

    private record Plateau(List<Vector3f> worldVertices, int[] indices, MeshCollisionShape shape) {
        static Plateau create() {
            return fromProfile(new float[][]{{-2,-.7f},{-.497f,0},{.1f,0},{2,-.7f}});
        }

        static Plateau fromProfile(float[][] profile) {
            return fromProfile(profile,0);
        }

        static Plateau fromProfile(float[][] profile,float skew) {
            var skews = new float[profile.length];
            java.util.Arrays.fill(skews,skew);
            return fromProfile(profile,skews,new float[profile.length]);
        }

        static Plateau fromProfile(float[][] profile,float[] skews,float[] heightSlopes) {
            var vertices = new ArrayList<Vector3f>();
            for (int i = 0; i < profile.length; ++i) {
                var point = profile[i];
                vertices.add(new Vector3f(-2,point[1]-2*heightSlopes[i],point[0]-2*skews[i]));
                vertices.add(new Vector3f(2,point[1]+2*heightSlopes[i],point[0]+2*skews[i]));
            }
            int[] triangles = new int[(profile.length-1)*6];
            for (int i = 0; i < profile.length-1; ++i) {
                int a = 2*i, o = 6*i;
                int[] strip = {a,a+1,a+3,a,a+3,a+2};
                System.arraycopy(strip,0,triangles,o,6);
            }
            var mesh = new MeshCollisionShape(true,new IndexedMesh(vertices.toArray(Vector3f[]::new),triangles));
            mesh.setMargin(.02f);
            return new Plateau(vertices.stream().map(p -> p.add(0,-.02f,0)).toList(),triangles,mesh);
        }
    }

    @Test void aLoadedBentIntervalRetainsTheOldSlopeCornerUntilItsActualExitThenChangesSlopeInTheSameSolve() {
        checkBentExit(false);
    }

    @Test void movingMultiWheelCommonTangentsRetainTheRealCornerThroughALoadedChangingSlopeHandoff() {
        checkBentExit(true);
    }

    @Test void aYawedChangingSlopeHandoffUsesTheRealTerrainPlaneInsteadOfWorldZ() {
        checkBentExit(true,1.1f);
    }

    @Test void aFullyRotatedMechanismRetainsTerrainPlaneReactionsAndTheSameLoadedHandoff() {
        checkBentExit(true,new com.jme3.math.Quaternion().fromAngles(.21f,1.1f,-.17f));
    }

    @Test void anObliqueRealRidgeUsesItsOwnPlaneAcrossTheFullPlateWidth() {
        checkBentExit(true,new com.jme3.math.Quaternion(),.12f);
    }

    @Test void differentRealRidgeDirectionsChangeTheLoadedStationPlaneAtTheSameCornerHandoff() {
        checkBentExit(true,new com.jme3.math.Quaternion(),.12f,-.12f);
    }

    @Test void aRotatedNonparallelRidgeHandoffRetainsBothCapturedOuterCollisionBoundaries() {
        checkBentExit(true,new com.jme3.math.Quaternion().fromAngles(.21f,1.1f,-.17f),.12f,-.12f);
    }

    @Test void movingOuterCutFramesReturnTheLoadedContactTorqueThroughBothRidgeDirections() {
        for (var turn : List.of(new com.jme3.math.Quaternion(),new com.jme3.math.Quaternion().fromAngles(.21f,1.1f,-.17f)))
            checkBentExit(true,turn,.12f,-.12f,true);
    }

    @Test void aLoadedMultiWheelFoldReleasesToTheLeadingEndOnlyAfterTheLastRealCornerExits() {
        checkLastCornerRelease(true);
    }

    @Test void reverseMaterialMotionReleasesTheLastCornerToTheOtherExactlyZeroHalf() {
        checkLastCornerRelease(false);
    }

    @Test void bothZeroHalfReleaseDirectionsReturnTheirReactionsInAFullyRotatedFrame() {
        var turn = new com.jme3.math.Quaternion().fromAngles(.21f,1.1f,-.17f);
        checkLastCornerRelease(true,turn);
        checkLastCornerRelease(false,turn);
    }

    @Test void obliqueLastCornersReleaseToExactZeroWithIndependentChassisOuterCuts() {
        checkLastCornerRelease(true,new com.jme3.math.Quaternion(),.12f);
        checkLastCornerRelease(false,new com.jme3.math.Quaternion(),.12f);
    }

    @Test void rotatedObliqueLastCornersKeepBothOuterBoundariesThroughEitherZeroHalfRelease() {
        var turn = new com.jme3.math.Quaternion().fromAngles(.21f,1.1f,-.17f);
        checkLastCornerRelease(true,turn,.12f);
        checkLastCornerRelease(false,turn,.12f);
    }

    private static void checkLastCornerRelease(boolean forward) {
        checkLastCornerRelease(forward,new com.jme3.math.Quaternion());
    }

    private static void checkLastCornerRelease(boolean forward,com.jme3.math.Quaternion turn) {
        checkLastCornerRelease(forward,turn,0);
    }

    private static void checkLastCornerRelease(boolean forward,com.jme3.math.Quaternion turn,float skew) {
        float oldZ = -.42f, slope = .06f, motion = forward ? 1 : -1;
        var profile = new float[][]{{-2,(-2-oldZ)*.25f},{oldZ,0},{2,(2-oldZ)*slope}};
        if (!forward) {
            var reflected = new float[profile.length][2];
            for (int i = 0; i < profile.length; ++i) reflected[i] = new float[]{-profile[profile.length-1-i][0],profile[profile.length-1-i][1]};
            profile = reflected;
        }
        var terrain = Plateau.fromProfile(profile,skew);
        float initialA = .03f-(oldZ+.5f)*.25f, initialB = .03f+(.5f-oldZ)*slope;
        var initial = new ExtensibleSpanNativeTest.Span.InitialGeometry(
                new Vector3f(0,forward ? initialA : initialB,-.5f),new Vector3f(0,.03f,oldZ*motion),
                new Vector3f(0,forward ? initialB : initialA,.5f));
        try (var rig = new ExtensibleSpanNativeTest.Span(0,false,true,false,true,initial)) {
            var wheels = TrackedTangentLoadedNativeTest.attachSuspendedWheels(rig);
            rig.clipIntersectingCuts = skew != 0;
            rig.intervalCappedSkin = skew != 0;
            rig.coupling.setMarginFaceContacts(true);
            rig.space.getSolverInfo().setContactErp(.1f);
            rig.floor.setCollisionShape(terrain.shape());
            var stationPlane = new Vector3f(-skew,0,1).normalize();
            rig.stationNormal = turn.toRotationMatrix().mult(stationPlane,new Vector3f());
            rig.space.setGravity(turn.toRotationMatrix().mult(rig.space.getGravity(null),new Vector3f()));
            for (var body : rig.participants()) {
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null),new Vector3f()));
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null)));
            }
            if (skew != 0) for (int half = 0; half < 2; ++half) {
                rig.outerFrameBodies[half] = rig.load;
                rig.outerFrameLocalNormals[half] = Vector3f.UNIT_Z.clone();
            }
            rig.floor.setPhysicsLocation(turn.toRotationMatrix().mult(rig.floor.getPhysicsLocation(null),new Vector3f()));
            rig.floor.setPhysicsRotation(turn);
            var surface = new TrackedTerrainSurface(terrain.worldVertices().stream().map(p -> turn.toRotationMatrix().mult(p,new Vector3f())).toList(),terrain.indices(),.02f);
            var engagement = new TrackedFoldEngagement();
            rig.captureFoldStation(oldZ*motion*stationPlane.z);
            rig.enablePassivePathTension(10_000_000,5_000,20_000); rig.implicitPathTension = true;
            rig.bendStiffness = 10_000; rig.bendDamping = 100;
            for (int n = 0; n < 240; ++n) {
                var a = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var b = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var decision = engagement.advance(corners(rig,surface,a,b),forward,-.003f,-.009f);
                assertNotNull(decision.getCorner(),"the single old corner must remain throughout settling");
                updateSupportedGeometry(rig,decision,a,b); rig.step();
            }
            var bodies = rig.participants();
            for (var body : bodies) { body.setFriction(0); body.setLinearVelocity(turn.toRotationMatrix().mult(new Vector3f(0,.6f*slope,.6f*motion),new Vector3f())); }
            rig.floor.setFriction(0);
            var masses = bodies.stream().map(com.jme3.bullet.objects.PhysicsRigidBody::getMass).toList();
            var referenceInertia = bodies.stream().map(body -> body.getInverseInertiaLocal(null)).toList();
            var outerA = rig.outerA.getPivotInB(null); var outerB = rig.outerB.getPivotInB(null);
            assertEquals(1020,masses.stream().mapToDouble(Float::doubleValue).sum(),1e-5);
            double initialEnergy = rig.energy(), peakEnergy = initialEnergy, maxGain = 0;
            float maxBoundary = 0, maxFold = 0, maxTangent = 0, maxPenetration = 0, maxImpulse = 0, maxTarget = 0, maxBend = 0;
            float maxWorkError = 0, maxResidual = 0, releaseEnergy = 0,minSupport = Float.POSITIVE_INFINITY;
            int exit = -1;
            for (int n = 0; n < 96; ++n) {
                var a = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var b = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var candidates = corners(rig,surface,a,b);
                var decision = engagement.advance(candidates,forward,-.003f,-.009f);
                var poses = bodies.stream().map(body -> body.getPhysicsLocation(null)).toList();
                var rotations = bodies.stream().map(body -> body.getPhysicsRotation(null)).toList();
                var velocities = bodies.stream().map(body -> body.getLinearVelocity(null)).toList();
                var angular = bodies.stream().map(body -> body.getAngularVelocity(null)).toList();
                var inertias = bodies.stream().map(body -> body.getInverseInertiaLocal(null)).toList();
                var boundary = rig.boundary(); double before = rig.energy();
                var beforeComponents = rig.energyComponents();
                if (decision.getCorner() != null) {
                    assertEquals(-1,exit,"an exited last corner cannot reappear due to collider reparameterization");
                    assertEquals(oldZ*motion*stationPlane.z,decision.getCorner().getTerrainPoint().dot(rig.stationNormal),1e-5);
                    updateSupportedGeometry(rig,decision,a,b);
                    maxBend = Math.max(maxBend,Math.abs(rig.bend().angle()));
                } else if (exit < 0) {
                    exit = n;
                    assertEquals(TrackedFoldEngagement.Change.RELEASED,decision.getChange());
                    assertTrue(candidates.isEmpty(),"only the actual last real corner's exit releases ownership");
                    var axle = rig.load.getPhysicsRotation(null).toRotationMatrix().mult(Vector3f.UNIT_X,new Vector3f());
                    var target = com.atsuishio.superbwarfare.physics.tracked.TrackedFoldGeometry.INSTANCE.solve(
                            new net.minecraft.world.phys.Vec3(a.x,a.y,a.z),new net.minecraft.world.phys.Vec3(b.x,b.y,b.z),null,
                            new net.minecraft.world.phys.Vec3(axle.x,axle.y,axle.z),forward,2,2,1.5).getSpan();
                    assertNotNull(target);
                    if (skew != 0) rig.useLeadingOuterPlane(forward);
                    rig.installFoldWorld(new Vector3f((float)target.getFold().x,(float)target.getFold().y,(float)target.getFold().z));
                    // Follow the actual leading outer capture. Its length,
                    // contact and path-spring maps all return source reactions.
                    rig.followOuterFold(forward);
                    rig.straightSurface = true;
                    releaseEnergy = (float)(rig.energy()-before);
                    assertEquals(0,forward ? rig.second : rig.first,0);
                    assertInstanceOf(com.jme3.bullet.collision.shapes.EmptyShape.class,forward ? rig.skinB : rig.skinA);
                }
                for (int i = 0; i < bodies.size(); ++i) {
                    assertEquals(poses.get(i),bodies.get(i).getPhysicsLocation(null));
                    assertEquals(rotations.get(i),bodies.get(i).getPhysicsRotation(null));
                    assertEquals(velocities.get(i),bodies.get(i).getLinearVelocity(null));
                    assertEquals(angular.get(i),bodies.get(i).getAngularVelocity(null));
                    assertEquals(inertias.get(i),bodies.get(i).getInverseInertiaLocal(null));
                    assertEquals(referenceInertia.get(i),bodies.get(i).getInverseInertiaLocal(null));
                    assertEquals(masses.get(i),bodies.get(i).getMass());
                    for (int axis = 0; axis < 3; ++axis)
                        assertTrue(Float.isFinite(inertias.get(i).get(axis)) && inertias.get(i).get(axis) > 0);
                }
                assertEquals(outerA,rig.outerA.getPivotInB(null)); assertEquals(outerB,rig.outerB.getPivotInB(null));
                var after = rig.boundary();
                maxBoundary = Math.max(maxBoundary,Math.max(ExtensibleSpanNativeTest.boundaryDistance(boundary,after),
                        ExtensibleSpanNativeTest.boundaryDistance(after,boundary)));
                if (skew != 0 && n == exit) {
                    System.out.printf("loaded_release_plane_switch boundary=%g normal=%s%n",maxBoundary,rig.stationNormal);
                    for (boolean oldToNew : new boolean[]{true,false}) {
                        var from = oldToNew ? boundary : after; var to = oldToNew ? after : boundary;
                        float worst = 0; Vector3f witness = null;
                        for (var hull : from) for (var p : hull.samples()) {
                            float distance = Float.POSITIVE_INFINITY;
                            for (var other : to) distance = Math.min(distance,other.distance(p));
                            if (distance > worst) { worst = distance; witness = p; }
                        }
                        System.out.printf("loaded_release_boundary_witness oldToNew=%s distance=%g point=%s start=%s end=%s%n",
                                oldToNew,worst,witness,a,b);
                    }
                }
                rig.step();
                if (skew != 0 && !forward && n >= 58 && n <= 64)
                    System.out.printf("loaded_release_contact_response n=%d rows=%s impulses=%s%n",n,
                            java.util.Arrays.toString(rig.coupling.contactRows()),java.util.Arrays.toString(rig.coupling.impulses()));
                peakEnergy = Math.max(peakEnergy,rig.energy()); maxGain = Math.max(maxGain,rig.energy()-before);
                maxFold = Math.max(maxFold,rig.installedFoldGap());
                maxTangent = Math.max(maxTangent,TrackedTangentLoadedNativeTest.tangentGap(rig,wheels));
                maxImpulse = Math.max(maxImpulse,rig.supportImpulse());
                minSupport = Math.min(minSupport,rig.supportImpulse());
                float stepPenetration = 0;
                for (long manifold : rig.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold))
                    stepPenetration = Math.max(stepPenetration,-ManifoldPoints.getDistance1(point));
                maxPenetration = Math.max(maxPenetration,stepPenetration);
                if (stepPenetration > .005f) System.out.printf("loaded_release_bad_contact n=%d forward=%s first=%g second=%g geometry=%s candidates=%s%n",
                        n,forward,rig.first,rig.second,java.util.Arrays.toString(rig.coupling.contactGeometry()),
                        java.util.Arrays.toString(rig.coupling.faceCandidates()));
                if (exit >= 0) {
                    var end = rig.worldPoint(forward ? rig.b : rig.a,(forward ? rig.outerB : rig.outerA).getPivotInB(null));
                    maxTarget = Math.max(maxTarget,Math.max(rig.worldPoint(rig.a,rig.fold.getPivotA(null)).distance(end),
                            rig.worldPoint(rig.b,rig.fold.getPivotB(null)).distance(end)));
                    assertEquals(0,forward ? rig.second : rig.first,0,"the retracted half remains exactly zero as the junction moves");
                    assertInstanceOf(com.jme3.bullet.collision.shapes.EmptyShape.class,forward ? rig.skinB : rig.skinA);
                    assertEquals(1,rig.boundary().size(),"there is no degenerate zero-half collider");
                }
                var work = rig.coupling.solveWork(); var physical = rig.coupling.physicalWork();
                maxWorkError = Math.max(maxWorkError,Math.abs(physical[0]+physical[1]+physical[2]-work[3]));
                maxResidual = Math.max(maxResidual,work[4]);
                if (n < 3 || n == exit || n%12 == 0 || rig.energy()-before > 1)
                    System.out.printf("loaded_release_step n=%d exit=%d support=%s bend=%g penetration=%g impulse=%g gain=%g a=%s b=%s fold=%g tangent=%g stats=%s rejected=%s%n",n,exit,
                            decision.getSupported(),rig.bend().angle(),maxPenetration,rig.supportImpulse(),rig.energy()-before,
                            rig.worldPoint(rig.a,rig.outerA.getPivotInB(null)),rig.worldPoint(rig.b,rig.outerB.getPivotInB(null)),rig.installedFoldGap(),
                            TrackedTangentLoadedNativeTest.tangentGap(rig,wheels),java.util.Arrays.toString(rig.coupling.blockStats()),
                            java.util.Arrays.toString(rig.coupling.blockRejections()));
                if ((!forward && (n >= 39 && n <= 64)) || rig.energy()-before > 1)
                    System.out.printf("loaded_release_work n=%d before=%s after=%s work=%s physical=%s%n",n,
                            java.util.Arrays.toString(beforeComponents),java.util.Arrays.toString(rig.energyComponents()),
                            java.util.Arrays.toString(work),java.util.Arrays.toString(physical));
            }
            System.out.printf("loaded_corner_release forward=%s exit=%d bend=%g boundary=%g fold=%g tangent=%g target=%g penetration=%g releaseEnergy=%g globalGain=%g stepGain=%g impulse=%g workError=%g residual=%g stats=%s%n",
                    forward,exit,maxBend,maxBoundary,maxFold,maxTangent,maxTarget,maxPenetration,releaseEnergy,peakEnergy-initialEnergy,maxGain,maxImpulse,
                    maxWorkError,maxResidual,java.util.Arrays.toString(rig.coupling.blockStats()));
            System.out.printf("loaded_corner_release_plane forward=%s rotation=%s minSupport=%g%n",forward,turn,minSupport);
            assertTrue(exit > 0 && exit < 95,"last corner actually exits before a straight phase");
            assertTrue(maxBend > .02f,"the pre-release mechanism has a real material bend");
            assertTrue(maxBoundary < .005f && maxFold < .02f && maxTangent < .005f && maxTarget < .005f && maxPenetration < .005f,
                    "unchanged geometry limits through last-corner release");
            assertTrue(releaseEnergy <= 1 && peakEnergy <= initialEnergy+1 && maxGain <= 1,"unchanged install/global/step energy bounds");
            assertTrue(minSupport > 0 && maxImpulse < 2*1020*9.81f*DT,"same normal impulse limit with continuous real support");
            assertTrue(maxWorkError < .001f && maxResidual < .001f,"native work and reaction impulses reconcile");
        }
    }

    private static void checkBentExit(boolean dynamicTangents) {
        checkBentExit(dynamicTangents,0);
    }

    private static void checkBentExit(boolean dynamicTangents,float yaw) {
        checkBentExit(dynamicTangents,new com.jme3.math.Quaternion().fromAngleNormalAxis(yaw,Vector3f.UNIT_Y));
    }

    private static void checkBentExit(boolean dynamicTangents,com.jme3.math.Quaternion turn) {
        checkBentExit(dynamicTangents,turn,0);
    }

    private static void checkBentExit(boolean dynamicTangents,com.jme3.math.Quaternion turn,float skew) {
        checkBentExit(dynamicTangents,turn,skew,skew);
    }

    private static void checkBentExit(boolean dynamicTangents,com.jme3.math.Quaternion turn,float skew,float nextSkew) {
        checkBentExit(dynamicTangents,turn,skew,nextSkew,false);
    }

    private static void checkBentExit(boolean dynamicTangents,com.jme3.math.Quaternion turn,float skew,float nextSkew,boolean movingOuterFrames) {
        float oldZ = -.48f, nextZ = .48f, middleSlope = .06f;
        float nextY = (nextZ-oldZ)*middleSlope;
        var terrain = Plateau.fromProfile(new float[][]{{-2,(-2-oldZ)*.25f},{oldZ,0},{nextZ,nextY},{2,nextY-(2-nextZ)*.04f}},
                new float[]{skew,skew,nextSkew,nextSkew},new float[]{0,0,middleSlope*(nextSkew-skew),middleSlope*(nextSkew-skew)});
        var initial = new ExtensibleSpanNativeTest.Span.InitialGeometry(
                new Vector3f(0,.03f-(oldZ+.5f)*.25f,-.5f),new Vector3f(0,.03f,oldZ),
                new Vector3f(0,.03f+(.5f-oldZ)*middleSlope,.5f));
        try (var rig = new ExtensibleSpanNativeTest.Span(0,false,true,false,true,initial)) {
            var wheels = dynamicTangents ? TrackedTangentLoadedNativeTest.attachSuspendedWheels(rig) : List.<com.jme3.bullet.objects.PhysicsRigidBody>of();
            if (!dynamicTangents) rig.addIndependentMounts();
            rig.coupling.setMultipointContacts(true);
            if (dynamicTangents) {
                rig.coupling.setMarginFaceContacts(true);
                // The SAT candidate remains explicit: stock triangle clipping
                // does not include this terrain's mesh margin.
                rig.coupling.setFaceContacts(Boolean.getBoolean("spark.physics.endpoint.sat"));
                // A local contact-recovery candidate, independent of the
                // instantaneous fold/ownership map. Shallow penetration bias
                // was pumping energy before the old corner even left.
                rig.space.getSolverInfo().setContactErp(.1f);
            }
            rig.extensibleContacts = true;
            rig.stationClippedSkin = true;
            rig.floor.setCollisionShape(terrain.shape());
            var plane = new Vector3f(-skew,0,1).normalize();
            float oldStation = oldZ*plane.z;
            rig.stationNormal = turn.toRotationMatrix().mult(plane,new Vector3f());
            if (skew != nextSkew) {
                // Independent fixed outer charts are a local fixture boundary
                // condition. Full-belt joins must derive them from neighbours.
                rig.outerNormals[0] = rig.stationNormal.clone();
                rig.outerNormals[1] = turn.toRotationMatrix().mult(new Vector3f(-nextSkew,0,1).normalize(),new Vector3f());
            }
            rig.space.setGravity(turn.toRotationMatrix().mult(rig.space.getGravity(null),new Vector3f()));
            for (var body : rig.participants()) {
                body.setPhysicsLocation(turn.toRotationMatrix().mult(body.getPhysicsLocation(null),new Vector3f()));
                body.setPhysicsRotation(turn.mult(body.getPhysicsRotation(null)));
            }
            if (movingOuterFrames) for (int half = 0; half < 2; ++half) {
                rig.outerFrameBodies[half] = rig.load;
                rig.outerFrameLocalNormals[half] = rig.load.getPhysicsRotation(null).inverse().toRotationMatrix()
                        .mult(rig.outerNormals[half],new Vector3f());
            }
            rig.floor.setPhysicsLocation(turn.toRotationMatrix().mult(rig.floor.getPhysicsLocation(null),new Vector3f()));
            rig.floor.setPhysicsRotation(turn);
            var surface = new TrackedTerrainSurface(terrain.worldVertices().stream().map(p -> turn.toRotationMatrix().mult(p,new Vector3f())).toList(),terrain.indices(),.02f);
            var engagement = new TrackedFoldEngagement();
            var kernel = new TrackedSubstepKernel();
            var bodies = rig.participants();
            rig.captureFoldStation(oldStation);
            rig.enablePassivePathTension(10_000_000,5_000,20_000);
            rig.implicitPathTension = true;
            rig.bendStiffness = 10_000; rig.bendDamping = 100;
            for (int n = 0; n < 240; ++n) {
                if (n < 5 || n%20 == 0)
                    System.out.printf("loaded_bent_settle n=%d fold=%g outer=%g support=%g first=%g second=%g a=%s b=%s va=%s vb=%s load=%s da=%s db=%s stats=%s%n",
                            n,rig.installedFoldGap(),rig.outerGap(),rig.supportImpulse(),rig.first,rig.second,
                            rig.a.getPhysicsLocation(null),rig.b.getPhysicsLocation(null),rig.a.getLinearVelocity(null),rig.b.getLinearVelocity(null),
                            rig.load.getPhysicsLocation(null),rig.surfaceDirection(true),rig.surfaceDirection(false),java.util.Arrays.toString(rig.coupling.blockStats()));
                var aa = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var bb = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var found = corners(rig,surface,aa,bb);
                var support = engagement.advance(found,true,-.003f,-.009f);
                assertNotNull(support.getCorner(),"settling must retain a real terrain corner");
                assertEquals(oldStation,support.getCorner().getTerrainPoint().dot(rig.stationNormal),1e-5f,"old corner must not exit during initial settling");
                updateSupportedGeometry(rig,support,aa,bb);
                rig.step();
                if (n < 2 || n%20 == 19) {
                    System.out.printf("loaded_bent_reactions n=%d angularA=%s angularB=%s rows=%s%n",n,
                            rig.a.getAngularVelocity(null),rig.b.getAngularVelocity(null),java.util.Arrays.toString(rig.coupling.impulses()));
                    for (long manifold : rig.space.listManifoldIds()) {
                        long idA = PersistentManifolds.getBodyAId(manifold);
                        long idB = PersistentManifolds.getBodyBId(manifold);
                        for (long point : PersistentManifolds.listPointIds(manifold)) {
                            var pA = new Vector3f(); var pB = new Vector3f(); var normal = new Vector3f();
                            ManifoldPoints.getPositionWorldOnA(point,pA); ManifoldPoints.getPositionWorldOnB(point,pB);
                            ManifoldPoints.getNormalWorldOnB(point,normal);
                            System.out.printf("loaded_bent_contact n=%d a=%s b=%s pA=%s pB=%s normal=%s depth=%g impulse=%g%n",n,
                                    idA == rig.a.nativeId() ? "short" : idA == rig.b.nativeId() ? "long" : "floor",
                                    idB == rig.a.nativeId() ? "short" : idB == rig.b.nativeId() ? "long" : "floor",
                                    pA,pB,normal,ManifoldPoints.getDistance1(point),ManifoldPoints.getAppliedImpulse(point));
                        }
                    }
                }
            }
            System.out.printf("loaded_bent_initial fold=%g outer=%g support=%g first=%g second=%g a=%s b=%s load=%s speed=%s stats=%s%n",
                    rig.installedFoldGap(),rig.outerGap(),rig.supportImpulse(),rig.first,rig.second,
                    rig.a.getPhysicsLocation(null),rig.b.getPhysicsLocation(null),rig.load.getPhysicsLocation(null),rig.load.getLinearVelocity(null),
                    java.util.Arrays.toString(rig.coupling.blockStats()));
            assertTrue(rig.supportImpulse() > 0,"a native sloped mesh carries the load");
            assertTrue(rig.installedFoldGap() < .02f && (dynamicTangents ? TrackedTangentLoadedNativeTest.tangentGap(rig,wheels) : rig.outerGap()) < .005f,
                    "the fixture must start physically closed");
            assertTrue(rig.load.getLinearVelocity(null).length() < .1f,"fixture must settle before coast initialization");
            var start = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
            var end = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
            var corners = corners(rig,surface,start,end);
            assertEquals(2,corners.size());
            var owner = engagement.advance(corners,true,-.003f,-.009f);
            var oldId = owner.getCorner().getEdgeId(); var nextId = corners.get(1).getEdgeId();
            assertEquals(oldStation,owner.getCorner().getTerrainPoint().dot(rig.stationNormal),1e-5f);
            for (var body : bodies) body.setFriction(0);
            rig.floor.setFriction(0);
            // A short free coast must overcome the uphill gravity component;
            // no drive force, prescribed pose or velocity correction follows.
            for (var body : bodies) body.setLinearVelocity(turn.toRotationMatrix().mult(new Vector3f(0,.3f*middleSlope,.3f),new Vector3f()));
            double initialEnergy = rig.energy(), peakEnergy = initialEnergy, maxGain = 0;
            double[] initialComponents = rig.energyComponents();
            float maxBoundary = 0, maxFold = 0, maxOuter = 0, maxTarget = 0, peakImpulse = 0, bend = 0;
            float maxPenetration = 0, peakSpeed = 0, maxWorkError = 0, maxImpulseResidual = 0, minSupport = Float.POSITIVE_INFINITY;
            float maxInstallTarget = 0, maxInstallGain = 0, maxFaceGap = 0;
            float maxTangentGap = 0;
            int exit = -1, handoffs = 0, bentSamples = 0;
            var state = new TrackedFoldEngagement.Decision[]{owner};
            var referenceInertia = bodies.stream().map(body -> body.getInverseInertiaLocal(null)).toList();
            var referenceMass = bodies.stream().map(body -> body.getMass()).toList();
            assertEquals(1020,referenceMass.stream().mapToDouble(Float::doubleValue).sum(),1e-5);
            for (int n = 0; n < 96; ++n) {
                var a = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var b = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var candidates = corners(rig,surface,a,b);
                boolean oldInside = candidates.stream().anyMatch(c -> oldId.equals(c.getEdgeId()));
                var previousPlane = rig.stationNormal.clone();
                double energy = rig.energy();
                var beforeComponents = rig.energyComponents();
                var beforeBoundary = rig.boundary();
                var poses = bodies.stream().map(body -> body.getPhysicsLocation(null)).toList();
                var rotations = bodies.stream().map(body -> body.getPhysicsRotation(null)).toList();
                var linear = bodies.stream().map(body -> body.getLinearVelocity(null)).toList();
                var angular = bodies.stream().map(body -> body.getAngularVelocity(null)).toList();
                if (skew != nextSkew && n == 1) {
                    for (var hull : rig.boundary()) System.out.printf("loaded_bent_small_hull center=%s rotation=%s vertices=%s%n",hull.center(),hull.rotation(),hull.hull());
                }
                assertTrue(kernel.prepare(new SubstepStamp(0,n/4+1,n%4,4,n+1,DT,n*(double)DT),new TrackedSubstepKernel.Operations() {
                    public void beginContactWindow() { }
                    public void suspension() { }
                    public void drive() { }
                    public void geometry() {
                        state[0] = engagement.advance(candidates,true,-.003f,-.009f);
                        assertNotNull(state[0].getCorner());
                        updateSupportedGeometry(rig,state[0],a,b);
                    }
                }));
                if (oldInside) assertEquals(oldId,state[0].getCorner().getEdgeId());
                else if (exit < 0) {
                    exit = n;
                    assertEquals(nextId,state[0].getCorner().getEdgeId());
                    assertEquals(TrackedFoldEngagement.Change.HANDED_OFF,state[0].getChange());
                    System.out.printf("loaded_bent_plane_handoff n=%d previous=%s current=%s angle=%g%n",n,previousPlane,rig.stationNormal,
                            Math.acos(Math.max(-1,Math.min(1,previousPlane.dot(rig.stationNormal)))));
                    if (skew != nextSkew) assertTrue(previousPlane.dot(rig.stationNormal) < .99f,
                            "nonparallel real ridges must actually change the collision station plane at handoff");
                }
                if (state[0].getChange() == TrackedFoldEngagement.Change.HANDED_OFF) ++handoffs;
                var afterBoundary = rig.boundary();
                float boundary = Math.max(ExtensibleSpanNativeTest.boundaryDistance(beforeBoundary,afterBoundary),
                        ExtensibleSpanNativeTest.boundaryDistance(afterBoundary,beforeBoundary));
                maxBoundary = Math.max(maxBoundary,boundary);
                for (int i = 0; i < bodies.size(); ++i) {
                    assertEquals(poses.get(i),bodies.get(i).getPhysicsLocation(null));
                    assertEquals(rotations.get(i),bodies.get(i).getPhysicsRotation(null));
                    assertEquals(linear.get(i),bodies.get(i).getLinearVelocity(null));
                    assertEquals(angular.get(i),bodies.get(i).getAngularVelocity(null));
                    assertEquals(referenceInertia.get(i),bodies.get(i).getInverseInertiaLocal(null));
                    assertEquals(referenceMass.get(i),bodies.get(i).getMass());
                }
                var installedTarget = state[0].getCorner().getPoint();
                maxInstallTarget = Math.max(maxInstallTarget,Math.max(rig.worldPoint(rig.a,rig.fold.getPivotA(null)).distance(installedTarget),
                        rig.worldPoint(rig.b,rig.fold.getPivotB(null)).distance(installedTarget)));
                assertTrue(rig.energy() <= energy+1,"passive path-energy changes at install retain the original +1 J gate");
                double installGain = rig.energy()-energy;
                maxInstallGain = Math.max(maxInstallGain,(float)installGain);
                rig.step();
                double gain = rig.energy()-energy;
                if (dynamicTangents && (n%12 == 0 || rig.energy()-initialEnergy > .5))
                    System.out.printf("loaded_bent_energy n=%d global=%g gain=%g before=%s after=%s initial=%s work=%s%n",n,
                            rig.energy()-initialEnergy,gain,java.util.Arrays.toString(beforeComponents),java.util.Arrays.toString(rig.energyComponents()),
                            java.util.Arrays.toString(initialComponents),java.util.Arrays.toString(rig.coupling.solveWork()));
                if (dynamicTangents && (n < 10 || n%12 == 0))
                    System.out.printf("loaded_bent_physical_work n=%d values=%s%n",n,java.util.Arrays.toString(rig.coupling.physicalWork()));
                if (n%24 == 0 || n == 95)
                    System.out.printf("loaded_bent_coast n=%d owner=%g support=%s load=%s velocity=%s outerA=%s outerB=%s first=%g second=%g%n",
                            n,state[0].getCorner().getPoint().z,state[0].getSupported(),rig.load.getPhysicsLocation(null),
                            rig.load.getLinearVelocity(null),rig.worldPoint(rig.a,rig.outerA.getPivotInB(null)),
                            rig.worldPoint(rig.b,rig.outerB.getPivotInB(null)),rig.first,rig.second);
                if (dynamicTangents && n >= 24 && n <= 46) {
                    if (n == 24 || n == 26 || n == 32 || n == 44 || n == 46)
                        System.out.printf("loaded_bent_pre_solve_surface n=%d values=%s%n",n,java.util.Arrays.toString(rig.coupling.contactGeometry()));
                    if (n == 32) System.out.printf("loaded_bent_face_candidates n=%d values=%s%n",n,java.util.Arrays.toString(rig.coupling.faceCandidates()));
                    var hulls = rig.boundary();
                    for (long manifold : rig.space.listManifoldIds()) {
                        long idA = PersistentManifolds.getBodyAId(manifold),idB = PersistentManifolds.getBodyBId(manifold);
                        for (long point : PersistentManifolds.listPointIds(manifold)) {
                            if (ManifoldPoints.getAppliedImpulse(point) <= 1) continue;
                            var pA = new Vector3f(); var pB = new Vector3f(); var normal = new Vector3f();
                            ManifoldPoints.getPositionWorldOnA(point,pA); ManifoldPoints.getPositionWorldOnB(point,pB);
                            ManifoldPoints.getNormalWorldOnB(point,normal);
                            boolean first = idA == rig.a.nativeId() || idB == rig.a.nativeId();
                            float error = hulls.get(first ? 0 : 1).distance(idA == rig.floor.nativeId() ? pB : pA);
                            System.out.printf("loaded_bent_surface n=%d half=%s point=%s depth=%g normal=%s impulse=%g surfaceError=%g%n",n,
                                    first ? "first" : "second",idA == rig.floor.nativeId() ? pB : pA,ManifoldPoints.getDistance1(point),normal,
                                    ManifoldPoints.getAppliedImpulse(point),error);
                        }
                    }
                }
                peakEnergy = Math.max(peakEnergy,rig.energy()); maxGain = Math.max(maxGain,gain);
                maxFold = Math.max(maxFold,rig.installedFoldGap());
                maxOuter = Math.max(maxOuter,dynamicTangents ? TrackedTangentLoadedNativeTest.tangentGap(rig,wheels) : rig.outerGap());
                if (dynamicTangents) maxTangentGap = Math.max(maxTangentGap,TrackedTangentLoadedNativeTest.tangentGap(rig,wheels));
                peakImpulse = Math.max(peakImpulse,rig.supportImpulse());
                minSupport = Math.min(minSupport,rig.supportImpulse());
                for (var body : bodies) peakSpeed = Math.max(peakSpeed,body.getLinearVelocity(null).length());
                for (long manifold : rig.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold))
                    maxPenetration = Math.max(maxPenetration,-ManifoldPoints.getDistance1(point));
                var work = rig.coupling.solveWork();
                maxWorkError = Math.max(maxWorkError,Math.abs(work[0]+work[1]+work[2]-work[3]));
                maxImpulseResidual = Math.max(maxImpulseResidual,work[4]);
                maxFaceGap = Math.max(maxFaceGap,installedFaceGap(rig));
                var target = state[0].getCorner().getPoint();
                float targetError = Math.max(rig.worldPoint(rig.a,rig.fold.getPivotA(null)).distance(target),
                        rig.worldPoint(rig.b,rig.fold.getPivotB(null)).distance(target));
                if (targetError > maxTarget && targetError > .005f)
                    System.out.printf("loaded_bent_target n=%d error=%g a=%s b=%s target=%s terrain=%s directions=%s/%s%n",n,targetError,
                            rig.worldPoint(rig.a,rig.fold.getPivotA(null)),rig.worldPoint(rig.b,rig.fold.getPivotB(null)),target,
                            state[0].getCorner().getTerrainPoint(),rig.surfaceDirection(true),rig.surfaceDirection(false));
                maxTarget = Math.max(maxTarget,targetError);
                if (n >= exit && exit >= 0) {
                    float angle = (float)Math.acos(Math.max(-1,Math.min(1,rig.surfaceDirection(true).dot(rig.surfaceDirection(false)))));
                    bend = Math.max(bend,angle);
                    if (angle > .02f && rig.first > .001f && rig.second > .001f) ++bentSamples;
                }
                if (n == exit || gain > 1 || rig.supportImpulse() < 1 || rig.supportImpulse() > 2*1020*9.81f*DT)
                    System.out.printf("loaded_bent_step n=%d change=%s boundary=%g fold=%g outer=%g gain=%g impulse=%g first=%g second=%g target=%g stats=%s%n",
                            n,state[0].getChange(),boundary,rig.installedFoldGap(),rig.outerGap(),gain,rig.supportImpulse(),rig.first,rig.second,maxTarget,
                            java.util.Arrays.toString(rig.coupling.blockStats()));
                if (n == exit || n%24 == 0)
                    System.out.printf("loaded_bent_block_rejections n=%d values=%s%n",n,java.util.Arrays.toString(rig.coupling.blockRejections()));
                if (n == exit || gain > 1 || rig.supportImpulse() > 2*1020*9.81f*DT) {
                    System.out.printf("loaded_bent_work n=%d install=%g values=%s%n",n,installGain,java.util.Arrays.toString(rig.coupling.solveWork()));
                    System.out.printf("loaded_bent_impulse_audit n=%d preContact=%s faceCandidates=%s contactImpulse=%s customImpulse=%s%n",n,
                            java.util.Arrays.toString(rig.coupling.contactGeometry()),java.util.Arrays.toString(rig.coupling.faceCandidates()),
                            java.util.Arrays.toString(rig.coupling.contactImpulses()),java.util.Arrays.toString(rig.coupling.impulses()));
                    System.out.printf("loaded_bent_gjk_candidates n=%d values=%s%n",n,java.util.Arrays.toString(rig.coupling.gjkCandidates()));
                }
                if (n == exit || gain > 1 || rig.supportImpulse() > 2*1020*9.81f*DT) {
                    float minDepth = 0;
                    for (long manifold : rig.space.listManifoldIds()) for (long point : PersistentManifolds.listPointIds(manifold)) {
                        minDepth = Math.min(minDepth,ManifoldPoints.getDistance1(point));
                        if (ManifoldPoints.getAppliedImpulse(point) <= 1) continue;
                        var pA = new Vector3f(); var pB = new Vector3f(); var normal = new Vector3f();
                        ManifoldPoints.getPositionWorldOnA(point,pA); ManifoldPoints.getPositionWorldOnB(point,pB);
                        ManifoldPoints.getNormalWorldOnB(point,normal);
                        System.out.printf("loaded_bent_live_contact n=%d short=%s pA=%s pB=%s normal=%s depth=%g impulse=%g%n",
                                n,PersistentManifolds.getBodyAId(manifold) == rig.a.nativeId(),pA,pB,normal,
                                ManifoldPoints.getDistance1(point),ManifoldPoints.getAppliedImpulse(point));
                    }
                    System.out.printf("loaded_bent_pose n=%d minDepth=%g foldA=%s foldB=%s target=%s da=%s db=%s%n",n,minDepth,
                            rig.worldPoint(rig.a,rig.fold.getPivotA(null)),rig.worldPoint(rig.b,rig.fold.getPivotB(null)),
                            state[0].getCorner().getPoint(),rig.surfaceDirection(true),rig.surfaceDirection(false));
                }
            }
            System.out.printf("loaded_bent_exit step=%d boundary=%g fold=%g outer=%g target=%g bend=%g globalGain=%g stepGain=%g peakImpulse=%g%n",
                    exit,maxBoundary,maxFold,maxOuter,maxTarget,bend,peakEnergy-initialEnergy,maxGain,peakImpulse);
            System.out.printf("loaded_bent_audit handoffs=%d bentSamples=%d penetration=%g speed=%g installTarget=%g installGain=%g faceGap=%g minSupport=%g workError=%g impulseResidual=%g stats=%s rejections=%s%n",
                    handoffs,bentSamples,maxPenetration,peakSpeed,maxInstallTarget,maxInstallGain,maxFaceGap,minSupport,maxWorkError,maxImpulseResidual,
                    java.util.Arrays.toString(rig.coupling.blockStats()),java.util.Arrays.toString(rig.coupling.blockRejections()));
            if (dynamicTangents) System.out.printf("loaded_bent_dynamic_tangent gap=%g mass=%g%n",maxTangentGap,
                    bodies.stream().mapToDouble(com.jme3.bullet.objects.PhysicsRigidBody::getMass).sum());
            System.out.printf("loaded_bent_plane rotation=%s normal=%s%n",turn,rig.stationNormal);
            System.out.printf("loaded_bent_outer_frames moving=%s%n",movingOuterFrames);
            assertTrue(exit > 0 && exit < 95,"the old real corner must actually leave");
            assertEquals(1,handoffs,"only the actual old-corner exit transfers ownership");
            assertTrue(bend > .02f && bentSamples >= 4,"two installed physical straight segments must actually bend at the next corner");
            assertTrue(maxBoundary < .005f && maxFold < .02f && maxOuter < .005f && maxTarget < .005f,"original physical geometry bounds");
            assertTrue(maxInstallTarget < .005f && maxFaceGap < .005f,"installed endpoints and actual collision end faces must stay connected");
            assertTrue(maxPenetration < .005f,"unchanged terrain penetration bound throughout the coast");
            assertTrue(maxWorkError < .001f && maxImpulseResidual < .001f,"every actual native solve reconciles impulse and work");
            assertTrue(peakEnergy <= initialEnergy+1 && maxGain <= 1,"unchanged energy limits throughout bent exit");
            assertTrue(peakImpulse > 0 && peakImpulse < 2*1020*9.81f*DT,"unchanged support impulse limit");
        }
    }

    /** Read the installed hulls, not the target line or an averaged endpoint.
     * Pair each half's real fold-face corner by its material width/height. */
    private static float installedFaceGap(ExtensibleSpanNativeTest.Span rig) {
        var first = rig.boundary().get(0); var second = rig.boundary().get(1);
        float worst = 0;
        for (int xSign : new int[]{-1,1}) for (int ySign : new int[]{-1,1}) {
            var points = new Vector3f[2];
            for (int i = 0; i < 2; ++i) {
                var hull = i == 0 ? first : second;
                var direction = hull.rotation().toRotationMatrix().mult(Vector3f.UNIT_Z,new Vector3f());
                var normal = hull.rotation().toRotationMatrix().mult(Vector3f.UNIT_Y,new Vector3f());
                var axle = hull.rotation().toRotationMatrix().mult(Vector3f.UNIT_X,new Vector3f());
                var candidates = hull.hull().stream().filter(p -> xSign*p.x > 0 && ySign*p.y > 0).toList();
                assertEquals(2,candidates.size(),"a single straight half has exactly two endpoints per width/height corner");
                Vector3f selected = null;
                float extreme = i == 0 ? -Float.MAX_VALUE : Float.MAX_VALUE;
                for (var local : candidates) {
                    float along = local.z+(local.x*axle.dot(rig.stationNormal)+local.y*normal.dot(rig.stationNormal))/direction.dot(rig.stationNormal);
                    if (i == 0 ? along > extreme : along < extreme) { selected = local; extreme = along; }
                }
                points[i] = hull.center().add(hull.rotation().toRotationMatrix().mult(selected,new Vector3f()));
            }
            worst = Math.max(worst,points[0].distance(points[1]));
        }
        return worst;
    }

    private static List<TrackedTerrainSurface.Corner> corners(ExtensibleSpanNativeTest.Span rig,TrackedTerrainSurface terrain,
                                                               Vector3f a,Vector3f b) {
        var rotation = rig.load.getPhysicsRotation(null).toRotationMatrix();
        var axle = rotation.mult(Vector3f.UNIT_X,new Vector3f());
        var normal = b.subtract(a).cross(axle).normalize();
        if (normal.dot(rotation.mult(Vector3f.UNIT_Y,new Vector3f())) < 0) normal.negateLocal();
        return terrain.corners(a,b,normal,axle,.2f,.03f).stream().filter(TrackedTerrainSurface.Corner::getConvex).toList();
    }

    private static void updateSupportedGeometry(ExtensibleSpanNativeTest.Span rig,TrackedFoldEngagement.Decision decision,
                                                  Vector3f a,Vector3f b) {
        var plane = decision.getCorner().stationPlane(rig.space.getGravity(null).negate());
        assertNotNull(plane,"a real nonvertical ridge supplies its fixed terrain chart");
        rig.stationNormal = plane.getNormal();
        if (!decision.getSupported()) {
            if (!rig.straightSurface) {
                var delta = b.subtract(a);
                float station = decision.getCorner().getPoint().subtract(a).dot(delta)/delta.lengthSquared();
                // Reparameterize only the installed surface and expose its
                // actual boundary change; retain ownership through separation.
                rig.repartitionInstalledLine(Math.max(0,Math.min(1,station)));
            }
            rig.straightSurface = true;
        } else {
            if (rig.straightSurface || decision.getChange() == TrackedFoldEngagement.Change.HANDED_OFF)
                rig.installFoldWorld(decision.getCorner().getPoint());
            rig.straightSurface = false;
        }
        // Terrain edge station stays fixed in the native chart. The normal
        // thickness offset changes with the chassis and is not a prescribed
        // longitudinal conveyor motion.
        rig.captureFoldStation(plane.getCoordinate());
    }

    @Test void theFirstRealCrestExitsBeforeTheLoadedFoldAcquiresTheNextInTheSameSubstep() {
        try (var rig = new ExtensibleSpanNativeTest.Span(0,true,true,true,true)) {
            var terrain = Plateau.create();
            rig.floor.setCollisionShape(terrain.shape());
            var surface = new TrackedTerrainSurface(terrain.worldVertices(),terrain.indices(),.02f);
            var engagement = new TrackedFoldEngagement();
            var kernel = new TrackedSubstepKernel();
            var dynamic = List.of(rig.load,rig.a,rig.b);
            // Basic coast through 3 mm of endpoint travel, not vehicle driving.
            for (var body : dynamic) body.setFriction(0);
            rig.floor.setFriction(0);
            rig.repartitionInstalledLine(.003f);
            // As with every other moving station fixture, geometry extension
            // belongs in the constraint and actual contact velocity maps. A
            // per-step pivot-only repartition with rigid-point contacts changes
            // the surface without returning its endpoint reactions.
            rig.extensibleContacts = true;
            rig.captureFoldStation(-.497f);
            for (int n = 0; n < 240; ++n) rig.step();
            assertTrue(rig.supportImpulse() > 0,"real plateau contacts carry the 1000 kg load");
            var initialA = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
            var initialB = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
            var candidates = surface.corners(initialA,initialB,Vector3f.UNIT_Y,Vector3f.UNIT_X,.2f,.03f)
                    .stream().filter(TrackedTerrainSurface.Corner::getConvex).toList();
            assertEquals(2,candidates.size());
            var initial = engagement.advance(candidates,true,-.003f,-.009f);
            assertEquals(-.497f,initial.getCorner().getTerrainPoint().z,1e-5f);
            var oldId = initial.getCorner().getEdgeId();
            var newId = candidates.get(1).getEdgeId();
            for (var body : dynamic) body.setLinearVelocity(new Vector3f(0,0,.05f));
            double energy = rig.energy();
            float startY = rig.load.getPhysicsLocation(null).y;
            int handoffs = 0, exitStep = -1;
            double peakEnergy = energy, phaseGain = 0;
            float peakImpulse = 0, maxFoldGap = 0, maxOuterGap = 0, maxTargetError = 0, maxBoundary = 0;
            var decision = new TrackedFoldEngagement.Decision[]{initial};
            var target = new Vector3f[1];
            for (int n = 0; n < 96; ++n) {
                var a = rig.worldPoint(rig.a,rig.outerA.getPivotInB(null));
                var b = rig.worldPoint(rig.b,rig.outerB.getPivotInB(null));
                var found = surface.corners(a,b,Vector3f.UNIT_Y,Vector3f.UNIT_X,.2f,.03f)
                        .stream().filter(TrackedTerrainSurface.Corner::getConvex).toList();
                boolean inside = found.stream().anyMatch(c -> oldId.equals(c.getEdgeId()));
                double before = rig.energy();
                var poses = dynamic.stream().map(body -> body.getPhysicsLocation(null)).toList();
                var rotations = dynamic.stream().map(body -> body.getPhysicsRotation(null)).toList();
                var velocities = dynamic.stream().map(body -> body.getLinearVelocity(null)).toList();
                var angular = dynamic.stream().map(body -> body.getAngularVelocity(null)).toList();
                var boundary = rig.boundary();
                final var currentCandidates = found;
                var stamp = new SubstepStamp(0,n/4+1,n%4,4,n+1,DT,n*(double)DT);
                assertTrue(kernel.prepare(stamp,new TrackedSubstepKernel.Operations() {
                    public void beginContactWindow() { }
                    public void suspension() { }
                    public void drive() { }
                    public void geometry() {
                        decision[0] = engagement.advance(currentCandidates,true,-.003f,-.009f);
                        assertNotNull(decision[0].getCorner());
                        target[0] = decision[0].getCorner().getPoint();
                        rig.captureFoldStation(target[0].z);
                    }
                }));
                if (inside) {
                    assertEquals(oldId,decision[0].getCorner().getEdgeId(),"a later crest cannot steal the old valid crest");
                    assertEquals(TrackedFoldEngagement.Change.RETAINED,decision[0].getChange());
                } else if (exitStep < 0) {
                    exitStep = n; handoffs++;
                    assertEquals(newId,decision[0].getCorner().getEdgeId());
                    assertEquals(TrackedFoldEngagement.Change.HANDED_OFF,decision[0].getChange(),"handoff happens before this very solve");
                    assertEquals(initial.getSequence()+1,decision[0].getSequence());
                }
                var installed = rig.boundary();
                maxBoundary = Math.max(maxBoundary,Math.max(ExtensibleSpanNativeTest.boundaryDistance(boundary,installed),
                        ExtensibleSpanNativeTest.boundaryDistance(installed,boundary)));
                var actualA = rig.worldPoint(rig.a,rig.fold.getPivotA(null));
                var actualB = rig.worldPoint(rig.b,rig.fold.getPivotB(null));
                maxTargetError = Math.max(maxTargetError,Math.max(actualA.distance(target[0]),actualB.distance(target[0])));
                assertEquals(before,rig.energy(),1e-6,"install must not change material body energy");
                for (int i = 0; i < dynamic.size(); ++i) {
                    assertEquals(poses.get(i),dynamic.get(i).getPhysicsLocation(null));
                    assertEquals(rotations.get(i),dynamic.get(i).getPhysicsRotation(null));
                    assertEquals(velocities.get(i),dynamic.get(i).getLinearVelocity(null));
                    assertEquals(angular.get(i),dynamic.get(i).getAngularVelocity(null));
                }
                rig.step();
                peakEnergy = Math.max(peakEnergy,rig.energy()); phaseGain = Math.max(phaseGain,rig.energy()-before);
                if (rig.energy()-before > 1) {
                    System.out.printf("loaded_plateau_work n=%d components=%s work=%s physical=%s contacts=%s momentum=%s rejected=%s%n",
                            n,java.util.Arrays.toString(rig.energyComponents()),java.util.Arrays.toString(rig.coupling.solveWork()),
                            java.util.Arrays.toString(rig.coupling.physicalWork()),java.util.Arrays.toString(rig.coupling.contactRows()),
                            java.util.Arrays.toString(rig.coupling.momentumAudit()),java.util.Arrays.toString(rig.coupling.blockRejections()));
                }
                peakImpulse = Math.max(peakImpulse,rig.supportImpulse());
                maxFoldGap = Math.max(maxFoldGap,rig.installedFoldGap()); maxOuterGap = Math.max(maxOuterGap,rig.outerGap());
                // Check the independently solved endpoints too. Pre-install
                // targets alone cannot prove effective physical handoff.
                maxTargetError = Math.max(maxTargetError,Math.max(rig.worldPoint(rig.a,rig.fold.getPivotA(null)).distance(target[0]),
                        rig.worldPoint(rig.b,rig.fold.getPivotB(null)).distance(target[0])));
                if (n == exitStep || rig.energy()-before > 1 || rig.supportImpulse() < 1 || rig.supportImpulse() > 2*1020*9.81f*DT)
                    System.out.printf("loaded_plateau_step n=%d change=%s gain=%g support=%g gap=%g outer=%g target=%g velocity=%s stats=%s%n",
                            n,decision[0].getChange(),rig.energy()-before,rig.supportImpulse(),rig.installedFoldGap(),rig.outerGap(),maxTargetError,
                            rig.load.getLinearVelocity(null),java.util.Arrays.toString(rig.coupling.blockStats()));
            }
            System.out.printf("loaded_plateau_exit step=%d handoffs=%d target=%g boundary=%g fold=%g outer=%g globalGain=%g phaseGain=%g peakImpulse=%g rise=%g%n",
                    exitStep,handoffs,maxTargetError,maxBoundary,maxFoldGap,maxOuterGap,peakEnergy-energy,phaseGain,peakImpulse,
                    rig.load.getPhysicsLocation(null).y-startY);
            assertEquals(1,handoffs); assertTrue(exitStep > 0 && exitStep < 95);
            assertTrue(maxTargetError < .005f && maxBoundary < .005f && maxFoldGap < .02f && maxOuterGap < .005f);
            assertTrue(peakEnergy <= energy+1 && phaseGain <= 1,"unchanged +1 J energy gate throughout loaded exit");
            assertTrue(peakImpulse > 0 && peakImpulse < 2*1020*9.81f*DT,"unchanged twice-static substep contact impulse gate");
            assertTrue(Math.abs(rig.load.getPhysicsLocation(null).y-startY) < .005f);
        }
    }
}
