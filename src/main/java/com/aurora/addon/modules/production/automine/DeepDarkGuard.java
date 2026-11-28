package com.aurora.addon.modules.production.automine;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

/**
 * 深暗之域检测与逃离目标计算。
 *
 * <p>不依赖生物群系 API，直接按幽匿方块聚集判断；目标点取幽匿质心的反方向。
 */
public class DeepDarkGuard {

    private final MinecraftClient mc = MinecraftClient.getInstance();

    public boolean detect() {
        return countSculk(12, 3) >= 4;
    }

    public int countSculk(int radius, int step) {
        BlockPos p = mc.player.getBlockPos();
        int n = 0;
        for (int dx = -radius; dx <= radius; dx += step) {
            for (int dy = -radius / 2; dy <= radius / 2; dy += step) {
                for (int dz = -radius; dz <= radius; dz += step) {
                    if (isSculk(mc.world.getBlockState(p.add(dx, dy, dz)).getBlock())) n++;
                }
            }
        }
        return n;
    }

    public boolean isSculk(Block b) {
        return b == Blocks.SCULK
                || b == Blocks.SCULK_SENSOR
                || b == Blocks.SCULK_SHRIEKER
                || b == Blocks.SCULK_CATALYST
                || b == Blocks.SCULK_VEIN;
    }

    public BlockPos computeEscapeTarget() {
        BlockPos p = mc.player.getBlockPos();
        long sx = 0;
        long sz = 0;
        int n = 0;

        for (int dx = -16; dx <= 16; dx += 4) {
            for (int dy = -8; dy <= 8; dy += 4) {
                for (int dz = -16; dz <= 16; dz += 4) {
                    BlockPos q = p.add(dx, dy, dz);
                    if (!isSculk(mc.world.getBlockState(q).getBlock())) continue;
                    sx += q.getX();
                    sz += q.getZ();
                    n++;
                }
            }
        }

        if (n == 0) return null;

        double cx = sx / (double) n;
        double cz = sz / (double) n;
        double dx = mc.player.getX() - cx;
        double dz = mc.player.getZ() - cz;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1.0) {
            dx = 1.0;
            dz = 0.0;
            len = 1.0;
        }

        int tx = (int) (mc.player.getX() + dx / len * 48.0);
        int tz = (int) (mc.player.getZ() + dz / len * 48.0);
        int ty = Math.max(mc.player.getBlockPos().getY(), 0);
        return new BlockPos(tx, ty, tz);
    }
}
