package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.production.AutoMine;
import net.minecraft.block.AnvilBlock;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.BlockWithEntity;
import net.minecraft.block.CraftingTableBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.NoteBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * 最近可放置方块面查找（参考 elytracollect 的 findPlacePos）。
 *
 * <p>不再挖安全屋，直接在玩家附近找一个“空气、下方是实心可点击面、不与玩家/实体碰撞”
 * 的位置，每次只放一种方块，用完即挖。
 */
public class PlacementFinder {

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    public PlacementFinder(AutoMine module) {
        this.module = module;
    }

    public BlockPos findNearest(BlockPos origin, int radius) {
        return findNearest(origin, radius, 3);
    }

    /**
     * @param requiredAir 放置位置上方需要留空的格数（2 = 位置+上方一格，3 = 位置+上方两格）
     */
    public BlockPos findNearest(BlockPos origin, int radius, int requiredAir) {
        BlockPos best = null;
        double bestDist = Double.MAX_VALUE;
        double range = module.cfg.interactRange.get();

        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                for (int y = -2; y <= 2; y++) {
                    BlockPos p = origin.add(x, y, z);
                    if (!mc.world.getBlockState(p).isAir()) continue;
                    if (requiredAir >= 2 && !mc.world.getBlockState(p.up()).isAir()) continue;
                    if (requiredAir >= 3 && !mc.world.getBlockState(p.up(2)).isAir()) continue;

                    BlockPos below = p.down();
                    BlockState belowState = mc.world.getBlockState(below);
                    if (belowState.isAir()) continue;
                    if (!belowState.getFluidState().isEmpty()) continue;
                    if (!belowState.isSolidBlock(mc.world, below)) continue;
                    // 顶面必须在 y+1，台阶/半砖的顶面不在整格边界上，点击点会落到空气里
                    if (!belowState.isFullCube(mc.world, below)) continue;
                    if (isClickable(belowState.getBlock())) continue;

                    Box box = new Box(p);
                    if (mc.player.getBoundingBox().intersects(box)) continue;
                    if (!mc.world.getOtherEntities(mc.player, box, e -> e instanceof LivingEntity).isEmpty()) continue;

                    double eyeDist = p.toCenterPos().squaredDistanceTo(mc.player.getEyePos());
                    if (eyeDist < 0.25 || eyeDist > range * range) continue;

                    // 用玩家脚部距离排序，优先靠近玩家脚边/身边的位置
                    Vec3d playerPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
                    double playerDist = p.toCenterPos().squaredDistanceTo(playerPos);
                    if (playerDist < bestDist) {
                        bestDist = playerDist;
                        best = p;
                    }
                }
            }
        }

        return best;
    }

    /** 这些方块右键会打开界面，不适合作为放置面。 */
    private boolean isClickable(Block b) {
        return b instanceof CraftingTableBlock
                || b instanceof AnvilBlock
                || b instanceof BlockWithEntity
                || b instanceof BedBlock
                || b instanceof FenceGateBlock
                || b instanceof DoorBlock
                || b instanceof NoteBlock
                || b instanceof TrapdoorBlock;
    }
}
