package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.production.AutoMine;
import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/**
 * 方块放置 / 容器打开 / 界面关闭。
 *
 * <p>放置方式与 elytracollect 的 {@code EnderChestResupply.placeEc} 一致：
 * 点击目标位置下方方块的顶面，并用 {@link Rotations} 先转头再交互。
 *
 * <p>注意：点击点 y 取 {@code +0.999} 而不是 {@code +1.0}。取 1.0 时该点正好在方块
 * 与上方空气的交界处，Grim 的 AirLiquidPlace 会按坐标把点击位置算到上方空气里，
 * 判定为“往空气放方块”；压低 0.001 后点击位置稳定落在下方方块内。
 */
public class ContainerInteraction {

    private static final double PLACE_HIT_Y = 0.999;

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    public ContainerInteraction(AutoMine module) {
        this.module = module;
    }

    /** 点击目标位置下方方块的顶面来放置方块（先转头，再交互）。 */
    public void placeBlock(BlockPos pos) {
        if (pos == null || mc.player == null || mc.interactionManager == null) return;
        double range = module.cfg.interactRange.get();
        if (distSq(pos) > range * range) return;

        BlockPos below = pos.down();
        Vec3d hitVec = new Vec3d(below.getX() + 0.5, below.getY() + PLACE_HIT_Y, below.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, below, false);

        Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100, () -> {
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            mc.player.swingHand(Hand.MAIN_HAND);
        });
    }

    /** 转头对准容器朝向玩家且真正可见的面，再右键打开。 */
    public void openBlock(BlockPos pos) {
        if (pos == null || mc.player == null || mc.interactionManager == null) return;
        double range = module.cfg.interactRange.get();
        if (distSq(pos) > range * range) return;

        Direction face = pickVisibleFace(pos);
        Vec3d hitVec = faceCenter(pos, face);
        BlockHitResult hit = new BlockHitResult(hitVec, face, pos, false);

        Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100, () -> {
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            mc.player.swingHand(Hand.MAIN_HAND);
        });
    }

    public void closeScreen() {
        if (mc.player != null && mc.currentScreen != null) {
            mc.player.closeHandledScreen();
        }
    }

    public boolean isBlock(BlockPos pos, Class<? extends Block> type) {
        return pos != null && type.isInstance(mc.world.getBlockState(pos).getBlock());
    }

    /** 选择朝向玩家眼睛且射线真正打得到的那一面；都被挡时退回最近朝向玩家的一面。 */
    private Direction pickVisibleFace(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        Direction best = null;
        double bestDist = Double.MAX_VALUE;
        double range = module.cfg.interactRange.get();

        for (Direction d : Direction.values()) {
            Vec3d target = faceCenter(pos, d);
            double dist = eye.squaredDistanceTo(target);
            if (dist > range * range) continue;
            if (!isVisible(pos, target)) continue;

            if (dist < bestDist) {
                bestDist = dist;
                best = d;
            }
        }

        return best != null ? best : faceTowardPlayer(pos);
    }

    private boolean isVisible(BlockPos block, Vec3d target) {
        if (mc.world == null || mc.player == null) return false;

        Vec3d eye = mc.player.getEyePos();
        Vec3d dir = target.subtract(eye);
        if (dir.lengthSquared() < 1.0E-4) return false;

        // 终点稍微探进方块内部，避免射线正好停在表面时判定不到
        Vec3d probe = target.add(dir.normalize().multiply(0.05));

        BlockHitResult hit = mc.world.raycast(new RaycastContext(
                eye, probe,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player));

        return hit != null && hit.getBlockPos().equals(block);
    }

    private Vec3d faceCenter(BlockPos pos, Direction face) {
        return new Vec3d(
                pos.getX() + 0.5 + face.getVector().getX() * 0.5,
                pos.getY() + 0.5 + face.getVector().getY() * 0.5,
                pos.getZ() + 0.5 + face.getVector().getZ() * 0.5
        );
    }

    /** 选择朝向玩家眼睛的那一面，保证点击面可见。 */
    private Direction faceTowardPlayer(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        double dx = eye.x - (pos.getX() + 0.5);
        double dy = eye.y - (pos.getY() + 0.5);
        double dz = eye.z - (pos.getZ() + 0.5);
        double ax = Math.abs(dx);
        double ay = Math.abs(dy);
        double az = Math.abs(dz);

        if (ay >= ax && ay >= az) return dy >= 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private double distSq(BlockPos pos) {
        return mc.player.getEyePos().squaredDistanceTo(pos.toCenterPos());
    }
}
