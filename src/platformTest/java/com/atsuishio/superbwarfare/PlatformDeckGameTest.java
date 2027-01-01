package com.atsuishio.superbwarfare;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.platform.MovingPlatforms;
import cn.solarmoon.spark_core.physics.platform.PlatformFrame;
import cn.solarmoon.spark_core.util.PPhase;
import com.atsuishio.superbwarfare.compat.movingplatform.PlatformAssembly;
import com.atsuishio.superbwarfare.entity.projectile.CannonShellEntity;
import com.atsuishio.superbwarfare.entity.projectile.IAdvancedHitDetection;
import com.atsuishio.superbwarfare.entity.projectile.PlatformBlockHit;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.init.ModEntities;
import com.atsuishio.superbwarfare.physics.VehiclePhysics;
import com.atsuishio.superbwarfare.physics.VehicleRigidBody;
import com.atsuishio.superbwarfare.tools.CustomExplosion;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.simibubi.create.content.contraptions.IControlContraption.RotationMode;
import com.simibubi.create.content.contraptions.bearing.MechanicalBearingBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour;
import com.simsilica.mathd.Vec3d;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3d;
import org.valkyrienskies.core.api.events.PhysTickEvent;
import org.valkyrienskies.core.api.ships.ServerShip;
import org.valkyrienskies.mod.api.ValkyrienSkies;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 真实载具从船体坐标部署，检查甲板支撑和世界空间弹道对同一平台的定位。 */
@GameTestHolder("superbwarfare")
@PrefixGameTestTemplate(false)
public final class PlatformDeckGameTest {
    private static ServerShip assemble(GameTestHelper helper, BlockPos anchor, boolean moving) {
        var level = helper.getLevel();
        var blocks = new ArrayList<BlockPos>();
        // 甲板横跨区块，移动试验使用自由悬浮的动态船。
        for (int cx = -1; cx <= 1; cx++) {
            var chunk = new ChunkPos((anchor.getX() >> 4) + cx, 0);
            level.getChunkSource().addRegionTicket(TicketType.PORTAL, chunk, 2, chunk.getWorldPosition());
            level.getChunk(chunk.x, 0);
        }
        for (int dx = -10; dx <= 10; dx++) for (int dz = -7; dz <= 7; dz++) {
            var pos = anchor.offset(dx, 0, dz);
            if (!moving) level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(pos, Blocks.IRON_BLOCK.defaultBlockState());
            blocks.add(pos);
        }
        var ship = org.valkyrienskies.mod.common.assembly.ShipAssembler.assembleToShip(level, java.util.Set.copyOf(blocks), 1.0);
        ship.setStatic(true);
        ship.getActiveChunksSet().forEach((x, z) -> {
            level.setChunkForced(x, z, true);
            level.getChunk(x, z);
        });
        return ship;
    }

    private static BlockPos localCenter(ServerShip ship, BlockPos anchor) {
        var center = Vec3.atCenterOf(anchor);
        var p = ship.getWorldToShip().transformPosition(new Vector3d(center.x, center.y, center.z));
        return BlockPos.containing(p.x, p.y, p.z);
    }

    private static GameTestSequence park(GameTestHelper helper, BlockPos local, VehicleEntity vehicle, int offsetZ) {
        var level = helper.getLevel();
        helper.assertTrue(vehicle != null, "LAV-25 creation failed");
        var physics = SparkLevel.getPhysicsLevel(level);
        var loaded = new AtomicInteger(-1);
        return helper.startSequence().thenWaitUntil(() -> helper.assertTrue(
                MovingPlatforms.frameAt(level, local) != null, "waiting for platform"))
          .thenExecute(() -> {
            var frame = MovingPlatforms.frameAt(level, local);
            var start = Vec3.atCenterOf(local).add(0, 2, offsetZ);
            vehicle.moveTo(start.x, start.y, start.z, 0, 0);
            helper.assertTrue(level.addFreshEntity(vehicle), "cannot spawn LAV-25");
            helper.assertTrue(vehicle.position().distanceTo(frame.toWorld(start)) < 0.01, "shipyard pose not transformed " + vehicle.position());
          })
          .thenWaitUntil(() -> {
            var diag = VehiclePhysics.INSTANCE.diagnostic(vehicle);
            helper.assertTrue(diag != null && diag.getReady() && diag.getGrounded(), "waiting for wheels " + diag);
          })
          .thenExecuteAfter(25, () -> {
            var frame = MovingPlatforms.frameAt(level, local);
            physics.submitImmediateTask(PPhase.POST, () -> {
                int contacts = 0;
                for (var body : vehicle.getAllPhysicsBodies().values()) {
                    var support = MovingPlatforms.support(physics, body);
                    if (support == null || !support.samePlatform(frame)) continue;
                    if (!(body instanceof VehicleRigidBody part)) continue;
                    var wheel = part.getPlatformSupport();
                    if (wheel != null && wheel.getOnDeck() && wheel.getSum().getDeckImpulseNs() > 0) contacts++;
                }
                loaded.set(contacts);
                return kotlin.Unit.INSTANCE;
            });
          })
          .thenWaitUntil(() -> helper.assertTrue(loaded.get() >= 0, "waiting for the physics step"))
          .thenExecute(() -> {
            helper.assertTrue(loaded.get() >= 4, "insufficient platform contacts " + loaded.get());
            var diag = VehiclePhysics.INSTANCE.diagnostic(vehicle);
            helper.assertTrue(diag.getGrounded() && diag.getBodies() >= 9 && diag.getPosition().y >= 80.8,
                "LAV-25 fell through deck " + diag);
          });
    }

    @GameTest(template = "empty_platform", timeoutTicks = 550)
    public static void wheelsOnDeck(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(8, 80, 8);
        var local = localCenter(assemble(helper, anchor, false), anchor);
        var target = local.offset(8, 0, 0);
        var vehicle = (VehicleEntity) ModEntities.LAV_25.get().create(level);
        park(helper, local, vehicle, 0).thenExecute(() -> {
            var frame = MovingPlatforms.frameAt(level, local);
            var aim = frame.toWorld(Vec3.atCenterOf(target));
            var ray = new ClipContext(aim.add(0, 3, 0), aim.add(0, -2, 0),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, vehicle);
            var hit = IAdvancedHitDetection.rayTraceBlocks(level, ray, state -> false);
            helper.assertTrue(hit.getBlockPos().equals(target) && hit.getLocation().distanceTo(aim) < 0.6,
                    "projectile missed the deck " + hit);
            var opposite = local.offset(-8, 0, 0);
            var shell = fireAt(helper, frame.toWorld(Vec3.atCenterOf(opposite)));
            helper.assertTrue(level.getBlockState(opposite).isAir() && !shell.isRemoved(),
                    "AP shell failed to penetrate the ship");
            shell.discard();
            new CustomExplosion.Builder(vehicle).position(aim).radius(2.5f).damage(2048)
                    .destroyBlock(true).dropBlocks(false).explode();
            vehicle.discard();
          })
          .thenWaitUntil(() -> helper.assertTrue(level.getBlockState(target).isAir(), "deck block survived"))
          .thenExecute(() -> helper.assertTrue(level.getBlockState(local).is(Blocks.IRON_BLOCK),
                  "explosion escaped its radius"))
          .thenSucceed();
    }

    /** 持续向真实船体施加平移和偏航冲量，检查停驻车辆在甲板坐标系内的运动。 */
    @GameTest(template = "empty_platform", timeoutTicks = 550)
    public static void movingDeck(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(56, 80, 8);
        var ship = assemble(helper, anchor, true);
        var local = localCenter(ship, anchor);
        var vehicle = (VehicleEntity) ModEntities.LAV_25.get().create(level);
        var sequence = park(helper, local, vehicle, 2);
        var start = new PlatformFrame[1];
        var parked = new Vec3[1];
        // 升力仅抵消重力，平移、转向和碰撞均由 VS 异步求解。
        var tickStart = new long[1];
        long id = ship.getId();
        var lift = ValkyrienSkies.api().getPhysTickEvent().on((Consumer<PhysTickEvent>) event -> {
            var body = event.getWorld().getShipById(id);
            if (body != null && !body.isStatic())
                body.applyWorldForceToBodyPos(new Vector3d(0, 10 * body.getMass(), 0), new Vector3d());
        });
        sequence.thenExecute(() -> {
            tickStart[0] = System.nanoTime();
            ship.setStatic(false);
            start[0] = MovingPlatforms.frameAt(level, local);
            parked[0] = start[0].toLocal(VehiclePhysics.INSTANCE.diagnostic(vehicle).getPosition());
        }).thenExecuteFor(60, () -> {
            // GameTestServer 会跳过刻间等待。只给主线程限速，VS 仍独立按墙钟推进。
            long wait = 50_000_000L - (System.nanoTime() - tickStart[0]);
            if (wait > 0) java.util.concurrent.locks.LockSupport.parkNanos(wait);
            tickStart[0] = System.nanoTime();
            var frame = MovingPlatforms.frameAt(level, local);
            double mass = ship.getInertiaData().getMass();
            double inertia = ship.getInertiaData().getInertiaTensor().m11();
            double dv = Math.max(-0.45, Math.min(0.45, (2.5 - frame.getVelocity().x) * 0.6));
            double dw = Math.max(-0.06, Math.min(0.06, (0.20 - frame.getAngularVelocity().y) * 0.6));
            helper.assertTrue(MovingPlatforms.applyImpulse(level, frame,
                new Vec3(mass * dv, 0, 0), new Vec3(0, inertia * dw, 0)), "deck drive refused");
        }).thenExecute(() -> {
            var frame = MovingPlatforms.frameAt(level, local);
            lift.unregister();
            var diag = VehiclePhysics.INSTANCE.diagnostic(vehicle);
            var forward = frame.toWorldDirection(new Vec3(0, 0, 1));
            var travel = frame.getWorldPivot().x - start[0].getWorldPivot().x;
            var drift = frame.toLocal(diag.getPosition()).distanceTo(parked[0]);
            var heading = diag.getRotation().transform(new org.joml.Vector3f(0, 0, 1));
            var relative = diag.getVelocity().subtract(frame.velocityAt(diag.getPosition()));
            helper.assertTrue(travel > 1.5 && forward.x > 0.12,
                "insufficient platform motion dx=" + travel + " forward=" + forward + " v=" + frame.getVelocity());
            helper.assertTrue(forward.dot(new Vec3(heading.x, heading.y, heading.z)) > 0.99,
                "vehicle yaw did not follow the deck " + heading + " vs " + forward);
            helper.assertTrue(diag.getGrounded() && drift < 1.25 && relative.horizontalDistance() < 1.0,
                "lost deck drift=" + drift + " relative=" + relative + " " + diag);
            helper.assertTrue(vehicle.getHealth() == vehicle.getMaxHealth(), "damage while parked");
            vehicle.discard();
        }).thenSucceed();
    }

    /** 用足以超过 LAV-25 固定减伤的落差，验证车辆在甲板高度受伤。 */
    @GameTest(template = "empty_platform", timeoutTicks = 550)
    public static void hardLanding(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(-40, 80, 8);
        var local = localCenter(assemble(helper, anchor, false), anchor);
        var falling = (VehicleEntity) ModEntities.LAV_25.get().create(level);
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(
                MovingPlatforms.frameAt(level, local) != null, "waiting for platform"))
          .thenExecute(() -> {
            var drop = MovingPlatforms.frameAt(level, local).toWorld(Vec3.atCenterOf(local)).add(0, 70, 0);
            falling.moveTo(drop.x, drop.y, drop.z, 0, 0);
            helper.assertTrue(level.addFreshEntity(falling), "cannot drop LAV-25");
          })
          .thenWaitUntil(() -> helper.assertTrue(falling.getCollisionCoolDown() > 0, "waiting for impact on deck"))
          .thenExecute(() -> {
            var pos = VehiclePhysics.INSTANCE.diagnostic(falling).getPosition();
            var height = MovingPlatforms.frameAt(level, local).toLocal(pos).y - local.getY();
            helper.assertTrue(height > 0.65 && height < 2.0 && falling.getHealth() < falling.getMaxHealth(),
                "missing damage at deck height " + height + " health=" + falling.getHealth());
            falling.discard();
          })
          .thenSucceed();
    }

    /** 检查承托与侧向接触同时出现时的单轮载荷和整车速度。 */
    @GameTest(template = "empty_platform", timeoutTicks = 300)
    public static void mixedSupport(GameTestHelper helper) {
        var level = helper.getLevel();
        var anchor = new BlockPos(-88, 80, 8);
        var local = localCenter(assemble(helper, anchor, false), anchor);
        var ticket = MovingPlatforms.prepareTerrain(level, AABB.ofSize(Vec3.atCenterOf(anchor), 28, 8, 22), 300);
        var result = new AtomicReference<String>();
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(
                MovingPlatforms.frameAt(level, local) != null && ticket.isReady(), "waiting for deck edge"))
          .thenExecuteAfter(10, () -> probeContacts(helper, local, result))
          .thenWaitUntil(() -> helper.assertTrue(result.get() != null, "waiting for mixed contacts"))
          .thenExecute(() -> {
            ticket.release();
            helper.assertTrue(result.get().isEmpty(), result.get());
          }).thenSucceed();
    }

    /** 同一个求解步包含船面、另一辆 SBW 车的甲板、仅蹭墙三种接触。 */
    private static void probeContacts(GameTestHelper helper, BlockPos local, AtomicReference<String> result) {
        var level = helper.getLevel();
        var vehicle = (VehicleEntity) ModEntities.LAV_25.get().create(level);
        var frame = MovingPlatforms.frameAt(level, local);
        var edge = frame.toWorld(Vec3.atCenterOf(local).add(10.5, 0, 0));
        var host = (VehicleEntity) ModEntities.LAV_25.get().create(level);
        var physics = SparkLevel.getPhysicsLevel(level);
        physics.submitImmediateTask(PPhase.PRE, () -> {
            // 三个独立测点共用整车统计。侧壁旁的第二个测点从下方得到载具的支撑。
            var top = probe(vehicle, edge.add(-2, 0.74, 0), 0);
            var mixed = probe(vehicle, edge.add(0.24, 0, -2), -2);
            var wall = probe(vehicle, edge.add(0.24, 0, 2), -2);
            var carrier = new VehicleRigidBody(new BoxCollisionShape(0.35f), 10000f);
            carrier.setUserObject(host);
            carrier.setPhysicsLocationDp(new Vec3d(edge.x + 0.40, edge.y - 0.59, edge.z - 2));
            carrier.setLinearVelocityDp(new Vec3d(0, 0, 4));
            carrier.setAngularFactor(0);
            carrier.setCollisionGroup(CollisionGroups.PHYSICS_BODY);
            carrier.setCollideWithGroups(CollisionGroups.PHYSICS_BODY);
            var assembly = new PlatformAssembly(List.of(top, mixed, wall));
            var rubbed = new AtomicBoolean();
            var world = physics.getWorld();
            for (var body : List.of(top, mixed, wall)) {
                PhysicsBodyExtensionKt.onCollideSolved(body, event -> {
                    if (body == mixed && event.getOtherSurface() != null && event.getNormalImpulse() > 0) rubbed.set(true);
                    body.getPlatformSupport().observe(event);
                });
                world.attachBody(body);
            }
            world.attachBody(carrier);
            physics.submitImmediateTask(PPhase.POST, () -> {
                assembly.finishStep();
                var above = top.getPlatformSupport();
                var onVehicle = mixed.getPlatformSupport();
                var side = wall.getPlatformSupport();
                double a = above.getSum().getImpulseNs();
                double b = onVehicle.getSum().getImpulseNs();
                double expected = (a * frame.velocityAt(edge.add(-2, 0.74, 0)).z + b * 4) / (a + b);
                double speed = above.velocity(top).z;
                boolean valid = rubbed.get() && above.getOnDeck() && a > 0 && b > 0 &&
                        onVehicle.getSupported() && !side.getSupported() && side.getDeckContact() &&
                        Math.abs(onVehicle.velocity(mixed).z - 4) < 0.01 && Math.abs(speed - expected) < 0.01;
                for (var body : List.of(top, mixed, wall, carrier)) world.detachBody(body);
                result.set(valid ? "" : "mixed support: ship=" + a + " vehicle=" + b + " wall=" + side.getSum().getImpulseNs()
                    + " rubbed=" + rubbed + " side=" + side.getDeckContact() + " speed=" + speed + " expected=" + expected + " edge=" + edge);
                return kotlin.Unit.INSTANCE;
            });
            return kotlin.Unit.INSTANCE;
        });
    }

    private static VehicleRigidBody probe(VehicleEntity host, Vec3 p, double vx) {
        var body = new VehicleRigidBody(new BoxCollisionShape(0.25f), 100f);
        body.setUserObject(host);
        body.setCollisionGroup(CollisionGroups.PHYSICS_BODY);
        body.setCollideWithGroups(CollisionGroups.TERRAIN | CollisionGroups.PHYSICS_BODY);
        body.setPhysicsLocationDp(new Vec3d(p.x, p.y, p.z));
        body.setLinearVelocityDp(new Vec3d(vx, -2, 0));
        body.setFriction(0);
        return body;
    }

    /** Create 装置只提供碰撞材质。穿甲弹不能把装置后方的世界方块当作命中物破坏。 */
    @GameTest(template = "empty_platform", timeoutTicks = 120)
    public static void bearingStopsShell(GameTestHelper helper) {
        var level = helper.getLevel();
        // 轴承嵌入地板，射线从测试结构的屏障顶盖内侧发出。
        var base = helper.absolutePos(new BlockPos(2, 0, 2));
        var bearingBlock = BuiltInRegistries.BLOCK.get(ResourceLocation.tryParse("create:mechanical_bearing"));
        level.setBlockAndUpdate(base, bearingBlock.defaultBlockState().setValue(BlockStateProperties.FACING, Direction.UP));
        level.setBlockAndUpdate(base.above(), Blocks.SLIME_BLOCK.defaultBlockState());
        level.setBlockAndUpdate(base.above().east(), Blocks.IRON_BLOCK.defaultBlockState());
        helper.runAfterDelay(4, () -> {
            var bearing = (MechanicalBearingBlockEntity) level.getBlockEntity(base);
            bearing.getBehaviour(ScrollValueBehaviour.TYPE).setValue(RotationMode.ROTATE_NEVER_PLACE.ordinal());
            bearing.assemble();
            var entity = bearing.getMovedContraption();
            helper.assertTrue(entity != null && level.isEmptyBlock(base.above().east()), "bearing assembly failed");
            level.setBlockAndUpdate(base.east(), Blocks.GOLD_BLOCK.defaultBlockState());
            helper.runAfterDelay(4, () -> {
                var center = entity.toGlobalVector(Vec3.atCenterOf(BlockPos.ZERO.east()), 1);
                var frame = MovingPlatforms.frameOf(entity);
                helper.assertTrue(frame != null && frame.stateAt(level, BlockPos.ZERO.east()) != null,
                        "bearing not registered " + center + " " + entity.isAlive() + " " + frame);
                var shell = fireAt(helper, center);
                helper.assertTrue(shell.isRemoved() && level.getBlockState(base.east()).is(Blocks.GOLD_BLOCK),
                        "AP shell penetrated the backing world block");
                bearing.disassemble();
                helper.succeed();
            });
        });
    }

    private static CannonShellEntity fireAt(GameTestHelper helper, Vec3 center) {
        var level = helper.getLevel();
        var shell = (CannonShellEntity) ModEntities.CANNON_SHELL.get().create(level);
        shell.setPos(center.add(0, 1.25, 0));
        shell.tickCount = 10;
        shell.durability(200);
        shell.setDeltaMovement(0, -1, 0);
        var ray = new ClipContext(shell.position(), center.add(0, -2, 0),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, shell);
        var hit = IAdvancedHitDetection.rayTraceBlocks(level, ray, state -> false);
        helper.assertTrue(hit instanceof PlatformBlockHit blockHit && blockHit.getPlatform().getState().is(Blocks.IRON_BLOCK),
                "shell aimed at " + center + " hit " + hit.getBlockPos() + " " + hit.getLocation()
                        + " " + level.getBlockState(hit.getBlockPos()));
        shell.onHitBlock(hit);
        return shell;
    }
}
