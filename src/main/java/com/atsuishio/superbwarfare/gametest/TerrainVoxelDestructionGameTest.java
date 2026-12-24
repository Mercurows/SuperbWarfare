package com.atsuishio.superbwarfare.gametest;

import cn.solarmoon.spark_core.api.terrain.TerrainVoxelDamage;
import cn.solarmoon.spark_core.api.terrain.VoxelCarveResult;
import com.atsuishio.superbwarfare.tools.CustomExplosion;
import com.atsuishio.superbwarfare.tools.TerrainVoxelDestruction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * SuperbWarfare × Spark-Core 16³ 地形微体素破坏真服端到端 GameTest：
 * 验证 CustomExplosion 弹坑外圈削切与巨型爆炸守卫、AP 弹穿深与射线穿孔、
 * 机炮定向弹坑以及高能光束烧蚀与基岩截断。
 */
@GameTestHolder("superbwarfare")
@PrefixGameTestTemplate(false)
public final class TerrainVoxelDestructionGameTest {

    private static final String TEMPLATE = "empty";
    private static final String BATCH = "sbwTerrainVoxel";

    private TerrainVoxelDestructionGameTest() {
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 120)
    public static void customExplosionCarvesCraterRimAndSkipsDurationMegaBlast(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();

        // 试验台 A（普通炮弹爆炸）：x=4..14, y=0..3, z=4..14
        for (int x = 4; x <= 14; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = 4; z <= 14; z++) {
                    helper.setBlock(x, y, z, Blocks.STONE_BRICKS);
                }
            }
        }
        // 试验台 B（长时程核爆/巨型爆炸守卫）：x=19..29, y=0..3, z=4..14
        for (int x = 19; x <= 29; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = 4; z <= 14; z++) {
                    helper.setBlock(x, y, z, Blocks.STONE_BRICKS);
                }
            }
        }

        BlockPos centerA = helper.absolutePos(new BlockPos(9, 4, 9));
        new CustomExplosion(
            level, null, 360f,
            centerA.getX() + 0.5, centerA.getY() + 0.1, centerA.getZ() + 0.5,
            6.0f, Explosion.BlockInteraction.DESTROY
        ).explode();

        BlockPos centerB = helper.absolutePos(new BlockPos(24, 4, 9));
        new CustomExplosion(
            level, null, 360f,
            centerB.getX() + 0.5, centerB.getY() + 0.1, centerB.getZ() + 0.5,
            6.0f, Explosion.BlockInteraction.DESTROY
        ).setBlockDestructionDuration(4).explode();

        helper.runAfterDelay(20, () -> {
            int destroyedA = 0;
            int carvedRimA = 0;
            for (int x = 4; x <= 14; x++) {
                for (int y = 0; y <= 3; y++) {
                    for (int z = 4; z <= 14; z++) {
                        BlockPos pos = helper.absolutePos(new BlockPos(x, y, z));
                        if (level.getBlockState(pos).isAir()) {
                            destroyedA++;
                        } else if (TerrainVoxelDamage.hasDamage(level, pos)) {
                            carvedRimA++;
                        }
                    }
                }
            }
            helper.assertTrue(destroyedA > 0, "常规爆炸应炸出弹坑中心空腔，实际 destroyedA=" + destroyedA);
            helper.assertTrue(carvedRimA > 0, "常规爆炸应在弹坑边缘留下微体素削切方块，实际 carvedRimA=" + carvedRimA);

            int carvedB = 0;
            for (int x = 19; x <= 29; x++) {
                for (int y = 0; y <= 3; y++) {
                    for (int z = 4; z <= 14; z++) {
                        BlockPos pos = helper.absolutePos(new BlockPos(x, y, z));
                        if (TerrainVoxelDamage.hasDamage(level, pos)) {
                            carvedB++;
                        }
                    }
                }
            }
            helper.assertTrue(carvedB == 0, "长时程/核爆模式爆炸应跳过微体素外圈削切，实际 carvedB=" + carvedB);
            helper.succeed();
        });
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void apPenetrationPunchesWallAndStopsMidThickArmor(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();

        // 场景 1：1 格石墙 + 后方标靶（金块）
        for (int y = 1; y <= 3; y++) {
            for (int z = 6; z <= 8; z++) {
                helper.setBlock(8, y, z, Blocks.STONE);
            }
        }
        BlockPos wallPos = helper.absolutePos(new BlockPos(8, 2, 7));
        BlockPos backstopPos = helper.absolutePos(new BlockPos(12, 2, 7));
        helper.setBlock(12, 2, 7, Blocks.GOLD_BLOCK);

        Vec3 hitPos = new Vec3(wallPos.getX(), wallPos.getY() + 0.5, wallPos.getZ() + 0.5);
        TerrainVoxelDestruction.ApPenetrationResult punchRes = TerrainVoxelDestruction.penetrateArmor(
            level, hitPos, new Vec3(1.0, 0.0, 0.0), 40, 0.15f, 0.30f, 15.0, null
        );
        helper.assertTrue(!punchRes.getStopped(), "AP 弹应击穿单层石墙: " + punchRes);
        helper.assertTrue(punchRes.getCarvedVoxels() > 0, "AP 弹穿墙后应有微体素削切量");
        helper.assertTrue(punchRes.getEndPosition().x > wallPos.getX() + 1.0,
            "AP 弹穿出点应在石墙背面之后，实际=" + punchRes.getEndPosition());
        helper.assertTrue(TerrainVoxelDamage.hasDamage(level, wallPos), "石墙应保留微体素穿孔损伤");

        // 通过微体素穿孔发射射线，应无障碍穿过石墙命中后方金块
        BlockHitResult clipHit = level.clip(new ClipContext(
            new Vec3(wallPos.getX() - 1.0, wallPos.getY() + 0.5, wallPos.getZ() + 0.5),
            new Vec3(backstopPos.getX() + 1.0, backstopPos.getY() + 0.5, backstopPos.getZ() + 0.5),
            ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE,
            null
        ));
        helper.assertTrue(
            clipHit.getType() == HitResult.Type.BLOCK && clipHit.getBlockPos().equals(backstopPos),
            "射线应穿过 AP 弹孔命中后方标靶 " + backstopPos + "，实际=" + clipHit.getBlockPos() + " (" + clipHit.getType() + ")"
        );

        // 场景 2：3 格厚铁块装甲，AP 耐久不足时应精确停在块内并雕出盲孔
        for (int x = 16; x <= 18; x++) {
            for (int y = 1; y <= 3; y++) {
                for (int z = 6; z <= 8; z++) {
                    helper.setBlock(x, y, z, Blocks.IRON_BLOCK);
                }
            }
        }
        BlockPos frontIron = helper.absolutePos(new BlockPos(16, 2, 7));
        Vec3 ironHit = new Vec3(frontIron.getX(), frontIron.getY() + 0.5, frontIron.getZ() + 0.5);
        TerrainVoxelDestruction.ApPenetrationResult blindRes = TerrainVoxelDestruction.penetrateArmor(
            level, ironHit, new Vec3(1.0, 0.0, 0.0), 30, 0.15f, 0.30f, 15.0, null
        );
        helper.assertTrue(blindRes.getStopped(), "厚铁装甲应拦停耐久不足的 AP 弹: " + blindRes);
        helper.assertTrue(blindRes.getCarvedVoxels() > 0, "未击穿时也应留下盲孔微体素损伤");
        helper.assertTrue(
            blindRes.getEndPosition().x > frontIron.getX() && blindRes.getEndPosition().x < frontIron.getX() + 2.0,
            "未击穿 AP 弹应精确停于铁块装甲内部，实际 x=" + blindRes.getEndPosition().x + ", frontX=" + frontIron.getX()
        );
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void autocannonCarvesCompactPitOnStone(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        helper.setBlock(10, 1, 10, Blocks.STONE_BRICKS);
        helper.setBlock(10, 2, 10, Blocks.STONE);
        BlockPos target = helper.absolutePos(new BlockPos(10, 2, 10));

        Vec3 hitVec = new Vec3(target.getX(), target.getY() + 0.5, target.getZ() + 0.5);
        BlockHitResult bhr = new BlockHitResult(hitVec, Direction.WEST, target, false);
        VoxelCarveResult res = TerrainVoxelDestruction.carveAutocannonImpact(
            level, bhr, new Vec3(1.0, 0.0, 0.0), 0.22f
        );

        helper.assertTrue(res.newlyCarvedVoxels() > 0 && res.collapsedBlocks() == 0,
            "单发机炮命中石块应雕刻紧凑弹坑而不整块崩塌: " + res);
        BlockState state = level.getBlockState(target);
        helper.assertTrue(!state.isAir() && TerrainVoxelDamage.hasDamage(level, target),
            "石块应保留本体并带有微体素损伤");
        VoxelShape col = state.getCollisionShape(level, target, CollisionContext.empty());
        helper.assertTrue(!col.isEmpty(), "浅弹坑石块应仍具备实体碰撞");
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void beamAblationCutsStoneAndStopsAtBedrock(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        for (int y = 1; y <= 3; y++) {
            for (int z = 15; z <= 17; z++) {
                helper.setBlock(8, y, z, Blocks.STONE);
                helper.setBlock(12, y, z, Blocks.BEDROCK);
            }
        }
        BlockPos stonePos = helper.absolutePos(new BlockPos(8, 2, 16));
        BlockPos bedrockPos = helper.absolutePos(new BlockPos(12, 2, 16));

        Vec3 origin = new Vec3(stonePos.getX() - 1.5, stonePos.getY() + 0.5, stonePos.getZ() + 0.5);
        Vec3 maxEnd = new Vec3(bedrockPos.getX() + 2.0, bedrockPos.getY() + 0.5, bedrockPos.getZ() + 0.5);
        TerrainVoxelDestruction.BeamAblationResult res = TerrainVoxelDestruction.ablateBeam(
            level, origin, maxEnd, 0.16f, 25.0, 0f
        );

        helper.assertTrue(res.getCarved() && res.getCarvedVoxels() > 0, "高能光束应烧穿单层石墙: " + res);
        helper.assertTrue(res.getStoppedInSolid(), "高能光束遇到基岩应截断: " + res);
        helper.assertTrue(
            res.getStopBlockHit() != null && res.getStopBlockHit().getBlockPos().equals(bedrockPos),
            "光束截断点应位于基岩 " + bedrockPos + "，实际=" + res.getStopBlockHit()
        );
        helper.assertTrue(TerrainVoxelDamage.hasDamage(level, stonePos), "被烧穿的石墙应保留通道微体素损伤");
        helper.assertTrue(!TerrainVoxelDamage.hasDamage(level, bedrockPos), "基岩不可被光束烧蚀");

        BlockHitResult clipHit = level.clip(new ClipContext(
            origin, maxEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, null
        ));
        helper.assertTrue(
            clipHit.getType() == HitResult.Type.BLOCK && clipHit.getBlockPos().equals(bedrockPos),
            "射线应穿过光束通道命中后方基岩，实际=" + clipHit.getBlockPos()
        );
        helper.succeed();
    }
}
