package com.aurora.addon.modules.utils;

/**
 MineSingleBlock.targetPos = null;
 MineSingleBlock.INSTANCE.mine(boxPos);
 */

import com.aurora.addon.utils.InventoryUtils;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.block.EnderChestBlock;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.ItemStack;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import java.util.Random;
import static meteordevelopment.meteorclient.MeteorClient.mc;

public class MineSingleBlock {
    public static final MineSingleBlock INSTANCE = new MineSingleBlock();

    // 当前挖掘目标
    public static BlockPos targetPos;

    // 交互距离
    private static final double RANGE = 4.4;

    // 每 tick 施加的视角抖动上限
    private static final double ROTATION_JITTER = 0.8;

    // 调试开关：排查工具切换问题时置 true
    private static final boolean DEBUG = false;

    private boolean started;

    // 挖掘前的原始快捷栏槽位（0~8），只在首次决策时设置一次
    private int originalHotbarSlot = -1;

    // 当前锁定的工具所在快捷栏槽位（0~8）
    private int toolHotbarSlot = -1;

    // 若工具来自主背包，记录其原背包槽位（9~35）；工具本就在快捷栏则为 -1
    private int toolBackpackSlot = -1;

    private int stuckTicks;

    private final Random random = new Random();

    private MineSingleBlock() {
        MeteorClient.EVENT_BUS.subscribe(this);
    }

    // ─────────────── 公开接口 ───────────────

    public void mine(BlockPos pos) {
        if (pos == null || mc.world == null || mc.player == null || mc.interactionManager == null) return;

        // 取消上一个目标的挖掘
        if (started) mc.interactionManager.cancelBlockBreaking();

        // 恢复上次切换的工具
        restoreTool();

        targetPos = pos;
        started = false;
        stuckTicks = 0;
        originalHotbarSlot = -1;
        toolHotbarSlot = -1;
        toolBackpackSlot = -1;

        // 立即切换到最佳工具（末影箱会优先精准采集镐）
        switchToBestTool();

        applyRotationJitter();
    }

    public void stop() {
        if (mc.interactionManager != null) mc.interactionManager.cancelBlockBreaking();
        restoreTool();
        targetPos = null;
        started = false;
    }

    // ─────────────── Tick ───────────────

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null || mc.interactionManager == null) return;
        if (mc.options.useKey.isPressed()) return;
        if (targetPos == null) return;

        switchToBestTool();
        if (targetPos == null) return;
        applyRotationJitter();

        if (mc.world.isAir(targetPos)) {
            onBroken();
            return;
        }
        if (!isInRange(targetPos)) {
            stop();
            return;
        }

        if (!started) {
            Direction side = getVisibleSide(targetPos);
            if (side == null) {
                if (++stuckTicks > 40) {
                    stop();
                } else {
                    aimAt(targetPos);
                }
                return;
            }
            stuckTicks = 0;
            applyRotationJitter();
            mc.interactionManager.attackBlock(targetPos, side);
            mc.player.swingHand(Hand.MAIN_HAND);
            started = true;
            return;
        }

        Direction side = getVisibleSide(targetPos);
        if (side != null) {
            mc.interactionManager.updateBlockBreakingProgress(targetPos, side);
        } else {
            aimAt(targetPos);
        }
    }

    private void onBroken() {
        restoreTool();
        targetPos = null;
        started = false;
    }

    // ─────────────── 工具切换 / 恢复 ───────────────

    /**
     * 恢复工具到挖掘前的状态：
     * - 若从主背包换来的，反向交换回去
     * - 若只是切换了快捷栏，切回原槽位
     */
    private void restoreTool() {
        // 1) 工具来自背包 且 仍躺在锁定槽 → 反向交换（带安全检查）
        if (toolHotbarSlot != -1 && toolBackpackSlot != -1) {
            ItemStack inHotbar = mc.player.getInventory().getStack(toolHotbarSlot);
            boolean canSwapBack = !inHotbar.isEmpty()
                    && (targetPos == null || isToolSufficient(inHotbar, targetPos));
            if (canSwapBack) {
                if (mc.player.getInventory().getSelectedSlot() != toolHotbarSlot) {
                    InventoryUtils.switchToSlot(toolHotbarSlot);
                }
                InvUtils.quickSwap().fromId(toolHotbarSlot).to(toolBackpackSlot);
            }
        }

        // 2) 切回原始槽位
        if (originalHotbarSlot != -1) {
            InventoryUtils.switchToSlot(originalHotbarSlot);
        }

        originalHotbarSlot = -1;
        toolHotbarSlot = -1;
        toolBackpackSlot = -1;
    }

    /**
     * 切换到能挖目标方块的最佳工具。
     * - 工具在快捷栏（0~8）：直接选中
     * - 工具在主背包（9~35）：与当前快捷栏槽位互换，并记录以便恢复
     */
    private void switchToBestTool() {
        if (targetPos == null) return;

        int current = mc.player.getInventory().getSelectedSlot();

        // ── 已锁定阶段：只维护，不重新决策 ──
        if (toolHotbarSlot != -1) {
            ItemStack locked = mc.player.getInventory().getStack(toolHotbarSlot);
            if (!isToolSufficient(locked, targetPos)) {
                if (DEBUG) System.out.println("[MineSingleBlock] locked tool gone, stop");
                stop();
                return;
            }
            if (current != toolHotbarSlot) {
                InventoryUtils.switchToSlot(toolHotbarSlot);   // 玩家切走 → 切回
            }
            return;
        }

        // ── 首次决策：只走一次 ──
        int best = getBestTool(targetPos);
        if (DEBUG) System.out.println("[MineSingleBlock] first pick best=" + best + " current=" + current);
        if (best == -1) return;

        if (best == current) {
            // 已手持最佳工具：无需恢复
            originalHotbarSlot = -1;
            toolHotbarSlot = current;
            toolBackpackSlot = -1;
            return;
        }

        originalHotbarSlot = current;   // 只设这一次

        if (best < 9) {
            InventoryUtils.switchToSlot(best);
            toolHotbarSlot = best;
            toolBackpackSlot = -1;
        } else {
            InvUtils.quickSwap().fromId(current).to(best);
            toolHotbarSlot = current;
            toolBackpackSlot = best;
        }
    }

    /**
     * 扫描整个背包 0~35 找最佳工具。
     * - 若目标方块需要精准采集（如末影箱），只考虑带精准采集的工具
     * - 效率附魔按原版规则加权
     */
    private int getBestTool(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        boolean needsSilk = needsSilkTouch(state);

        int bestSlot = -1;
        float bestSpeed = 0.0f;   // 从 0 开始，任何可用工具都能入选

        for (int i = 0; i < 36; i++) {   // ← 扫描整个背包
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isEmpty()) continue;

            boolean hasSilk = InventoryUtils.getEnchantmentLevel(stack, Enchantments.SILK_TOUCH) > 0;

            // 末影箱这类方块：没有精准采集挖了也不掉，直接跳过
            if (needsSilk && !hasSilk) continue;

            float speed = stack.getMiningSpeedMultiplier(state);
            int eff = InventoryUtils.getEnchantmentLevel(stack, Enchantments.EFFICIENCY);
            if (eff > 0 && speed > 1.0f) {
                speed += eff * eff + 1;
            }

            if (DEBUG) {
                System.out.println("[MineSingleBlock] slot " + i
                        + " speed=" + speed + " silk=" + hasSilk);
            }

            if (speed > bestSpeed) {
                bestSpeed = speed;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    /** 是否必须精准采集才会掉落本体 */
    private boolean needsSilkTouch(BlockState state) {
        return state.getBlock() instanceof EnderChestBlock;
        // 需要的话可扩展：玻璃、冰、海晶石等
    }

    private boolean isToolSufficient(ItemStack stack, BlockPos pos) {
        if (stack.isEmpty() || pos == null) return false;
        BlockState state = mc.world.getBlockState(pos);
        if (needsSilkTouch(state)
                && InventoryUtils.getEnchantmentLevel(stack, Enchantments.SILK_TOUCH) == 0) {
            return false;
        }
        return true;
    }

    // ─────────────── 视线 / 距离 / 瞄准 ───────────────

    private Direction getVisibleSide(BlockPos pos) {
        if (mc.crosshairTarget == null) return null;
        if (mc.crosshairTarget.getType() != HitResult.Type.BLOCK) return null;
        BlockHitResult hit = (BlockHitResult) mc.crosshairTarget;
        if (!hit.getBlockPos().equals(pos)) return null;
        return hit.getSide();
    }

    private boolean isInRange(BlockPos pos) {
        return mc.player.getEyePos().squaredDistanceTo(pos.toCenterPos()) <= RANGE * RANGE;
    }

    private void aimAt(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        Vec3d target = pos.toCenterPos();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double distXZ = Math.sqrt(dx * dx + dz * dz);

        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) (-Math.toDegrees(Math.atan2(dy, distXZ)));

        mc.player.setYaw(yaw);
        mc.player.setPitch(MathHelper.clamp(pitch, -90.0f, 90.0f));
    }

    private void applyRotationJitter() {
        if (mc.player == null) return;
        float yj = (float) ((random.nextDouble() - 0.5) * 2.0 * ROTATION_JITTER);
        float pj = (float) ((random.nextDouble() - 0.5) * 2.0 * ROTATION_JITTER);
        mc.player.setYaw(mc.player.getYaw() + yj);
        mc.player.setPitch(MathHelper.clamp(mc.player.getPitch() + pj, -90.0f, 90.0f));
    }
}