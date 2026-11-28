package com.aurora.addon.modules.elytra.elytratravel;

import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;

import java.util.function.Consumer;

/**
 * 紧急降落工具类（非模块）。
 * 由 ElytraTravel 在找不到备用鞘翅时启动。
 *
 * 流程：
 *   start() -> SEARCHING -> 找到降落点 -> LANDING -> ARRIVED
 * 全程由调用方每 tick 调 tick() 推进。
 *
 * 降落锁定方式参考 LockStart：
 *   - fixedTarget = landingTarget.up(40)，固定不变
 *   - lockTarget 初始 = fixedTarget；进入 descending 后 Y 跟随玩家，只控 yaw + pitch=0 平飞
 *   - descending 触发：水平距离 <= APPROACH_HORIZ 且 |fixedTarget.Y - player.Y| <= DESCEND_HEIGHT
 *   - 到达判定：玩家脚部到 landingTarget 三维距离 <= arriveDistance 且 !isGliding()
 */
public class EmergencyLanding {

    public enum State { IDLE, SEARCHING, LANDING, ARRIVED }

    public enum Result { IDLE, SEARCHING, LANDING, ARRIVED }

    private static final int SEARCH_BUDGET_PER_TICK = 24;
    private static final int SEARCH_COOLDOWN_TICKS = 60;

    /** 垂直搜索范围（固定）：从 SEARCH_MAX_Y 往下扫到 SEARCH_MIN_Y。 */
    private static final int SEARCH_MIN_Y = 45;
    private static final int SEARCH_MAX_Y = 100;

    /** 初步锁定点在降落点上方的高度。 */
    private static final int LOCK_ABOVE = 40;

    /** 切平飞的高度差阈值。 */
    private static final int DESCEND_HEIGHT = 16;

    /** 切平飞的水平接近半径（原 landingDescendRadius 的默认值，固定）。 */
    private static final int APPROACH_HORIZ = 24;

    private State state = State.IDLE;

    // 搜索状态
    private int searchRadius;
    private int searchAngle;
    private int searchCooldown;
    private int maxSearchRadius;
    private int arriveDistance;

    // 降落状态
    private BlockPos landingTarget;   // 真实降落点（末地石上方一格）
    private BlockPos fixedTarget;     // 初步锁定点 = landingTarget.up(40)
    private BlockPos lockTarget;      // 动态锁定点
    private boolean descending;

    private Consumer<String> logger;

    public boolean start(ClientPlayerEntity player, int maxSearchRadius, int arriveDistance,
                         Consumer<String> logger) {
        if (player == null) return false;
        this.state = State.SEARCHING;
        this.maxSearchRadius = maxSearchRadius;
        this.arriveDistance = arriveDistance;
        this.searchRadius = 4;
        this.searchAngle = 0;
        this.searchCooldown = 0;
        this.landingTarget = null;
        this.fixedTarget = null;
        this.lockTarget = null;
        this.descending = false;
        this.logger = logger;
        return true;
    }

    public void reset() {
        this.state = State.IDLE;
        this.landingTarget = null;
        this.fixedTarget = null;
        this.lockTarget = null;
        this.descending = false;
        this.logger = null;
    }

    public boolean isActive() {
        return state == State.SEARCHING || state == State.LANDING;
    }

    public State getState() {
        return state;
    }

    public BlockPos getLandingTarget() {
        return landingTarget;
    }

    public BlockPos getFixedTarget() {
        return fixedTarget;
    }

    public Result tick(ClientPlayerEntity player) {
        if (player == null) return Result.IDLE;
        switch (state) {
            case SEARCHING:
                return tickSearch(player) ? Result.LANDING : Result.SEARCHING;
            case LANDING:
                if (tickLanding(player)) {
                    state = State.ARRIVED;
                    return Result.ARRIVED;
                }
                return Result.LANDING;
            default:
                return Result.IDLE;
        }
    }

    private void log(String msg) {
        if (logger != null) logger.accept(msg);
    }

    // ==================== 搜索 ====================

    private boolean tickSearch(ClientPlayerEntity player) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null) return false;

        // 搜索期间保持水平滑翔，尽量少掉高
        player.setPitch(0);

        if (searchCooldown > 0) {
            searchCooldown--;
            return false;
        }

        int budget = SEARCH_BUDGET_PER_TICK;

        while (budget-- > 0) {
            if (searchAngle >= 360) {
                searchAngle = 0;
                searchRadius += 2;
                if (searchRadius > maxSearchRadius) {
                    // 一轮失败，冷却后重试
                    searchCooldown = SEARCH_COOLDOWN_TICKS;
                    searchRadius = 4;
                    searchAngle = 0;
                    return false;
                }
            }

            int circumference = Math.max(8, (int) (2 * Math.PI * searchRadius));
            int angleStep = Math.max(1, 360 / circumference);
            double rad = Math.toRadians(searchAngle);
            int x = player.getBlockX() + (int) (Math.cos(rad) * searchRadius);
            int z = player.getBlockZ() + (int) (Math.sin(rad) * searchRadius);
            searchAngle += angleStep;

            if (!mc.world.isChunkLoaded(x >> 4, z >> 4)) continue;

            // 固定垂直范围：Y=100 -> Y=45
            for (int y = SEARCH_MAX_Y; y >= SEARCH_MIN_Y; y--) {
                BlockPos p = new BlockPos(x, y, z);
                if (!mc.world.getBlockState(p).isOf(Blocks.END_STONE)) continue;

                BlockPos landing = p.up();
                if (isValidLandingSpot(mc, landing)) {
                    landingTarget = landing;
                    fixedTarget = landing.up(LOCK_ABOVE);
                    lockTarget = fixedTarget;
                    descending = false;
                    state = State.LANDING;

                    log("找到降落点: " + landing.getX() + " " + landing.getY() + " " + landing.getZ()
                            + "，初步锁定点: " + fixedTarget.getX() + " "
                            + fixedTarget.getY() + " " + fixedTarget.getZ());
                    return true;
                }
                break; // 该列只取最高末地石
            }
        }
        return false;
    }

    /**
     * 校验：5x5x3 末地石 + 中心 21 格竖直无遮挡。
     */
    private static boolean isValidLandingSpot(MinecraftClient mc, BlockPos landing) {
        if (mc.world == null) return false;
        if (!mc.world.getBlockState(landing.down()).isOf(Blocks.END_STONE)) return false;

        for (int dy = 1; dy <= 3; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (!mc.world.getBlockState(landing.add(dx, -dy, dz)).isOf(Blocks.END_STONE)) {
                        return false;
                    }
                }
            }
        }

        for (int dy = 0; dy <= 20; dy++) {
            if (!mc.world.getBlockState(landing.up(dy)).isAir()) return false;
        }
        return true;
    }

    // ==================== 降落 ====================

    private boolean tickLanding(ClientPlayerEntity player) {
        if (landingTarget == null || fixedTarget == null || lockTarget == null) {
            state = State.IDLE;
            return false;
        }

        // ===== 到达判定：玩家脚部到 landingTarget 块中心的三维距离 =====
        double adx = landingTarget.getX() + 0.5 - player.getX();
        double ady = landingTarget.getY() + 0.5 - player.getY();
        double adz = landingTarget.getZ() + 0.5 - player.getZ();
        double arriveDist = Math.sqrt(adx * adx + ady * ady + adz * adz);

        if (!player.isGliding() && arriveDist <= arriveDistance) {
            return true;
        }

        // ===== 相对 lockTarget 的向量（用于转向） =====
        double dx = lockTarget.getX() + 0.5 - player.getX();
        double dy = lockTarget.getY() + 0.5 - (player.getY() + player.getEyeHeight(player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - player.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        // 切平飞：水平接近 + 高度接近 fixedTarget
        if (!descending && horizDist <= APPROACH_HORIZ
                && Math.abs(fixedTarget.getY() - player.getY()) <= DESCEND_HEIGHT) {
            descending = true;
        }

        if (descending) {
            // 同 LockStart：Y 跟随玩家，平飞
            lockTarget = new BlockPos(lockTarget.getX(), (int) player.getY(), lockTarget.getZ());
            float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
            player.setYaw(yaw);
            player.setPitch(0);
        } else {
            float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
            float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizDist));
            player.setYaw(yaw);
            player.setPitch(pitch);
        }

        return false;
    }
}