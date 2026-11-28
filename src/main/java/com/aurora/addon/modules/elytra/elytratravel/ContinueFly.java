package com.aurora.addon.modules.elytra.elytratravel;

import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 补给完成后的续飞阶段：完全仿照 LockEnd 的起飞/爬升逻辑，
 * 目标改为动态跟随玩家的 Y=320，到达后开启 ElytraInfiniteFlight。
 *
 * 非 Module，由 ElytraTravel 在 Resupply 结束后创建并驱动：
 *   TickEvent.Pre  -> preTick()   （对应 LockEnd.onPreTick）
 *   TickEvent.Post -> postTick()  （对应 LockEnd.onPostTick）
 *
 * 烟花间隔与鬼手开关由 ElytraTravel 通过 Supplier 注入，飞行中修改设置立即生效，
 * 不再依赖 ElytraCollect 的「锁定起飞」配置。
 */
public class ContinueFly {

    private static final int TARGET_Y = 320;
    private static final int ARRIVE_TOLERANCE = 2;   // Y 容差：>= 318 视为到达

    private final Consumer<String> info;
    private final Consumer<String> warn;
    private final Consumer<String> error;
    private final IntSupplier fireworkInterval;
    private final BooleanSupplier quickSwap;

    private BlockPos lockTarget;
    private int fireworkCooldown;
    private int jumpTimer;
    private boolean arrived;
    private boolean active;

    public ContinueFly(Consumer<String> info, Consumer<String> warn, Consumer<String> error,
                       IntSupplier fireworkInterval, BooleanSupplier quickSwap) {
        this.info = info;
        this.warn = warn;
        this.error = error;
        this.fireworkInterval = fireworkInterval;
        this.quickSwap = quickSwap;
    }

    public void start() {
        active = true;
        arrived = false;
        fireworkCooldown = 0;
        jumpTimer = 0;
        if (mc.player != null) {
            lockTarget = new BlockPos((int) mc.player.getX(), TARGET_Y, (int) mc.player.getZ());
            info.accept("开始升空至 Y=" + TARGET_Y);
        }
    }

    public void reset() {
        active = false;
        arrived = false;
        lockTarget = null;
        if (mc.options != null) mc.options.jumpKey.setPressed(false);
    }

    public boolean isActive() { return active; }

    /** 对应 LockEnd.onPreTick。返回 true 表示升空完成。 */
    public boolean preTick() {
        if (!active) return true;
        if (mc.player == null || mc.world == null) {
            active = false;
            return true;
        }
        if (lockTarget == null) return true;

        // 动态跟随玩家 x/z，保持垂直上升
        lockTarget = new BlockPos((int) mc.player.getX(), TARGET_Y, (int) mc.player.getZ());

        // 到达判定（Y 差；320 是建筑上限，容差 2）
        if (mc.player.getY() >= TARGET_Y - ARRIVE_TOLERANCE && !arrived) {
            arrived = true;
            mc.options.jumpKey.setPressed(false);
            info.accept("已到达 Y=" + (int) mc.player.getY() + "，开启 ElytraInfiniteFlight");
            ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
            if (eif != null && !eif.isActive()) eif.toggle();
            active = false;
            return true;
        }

        // 模拟空格（与 LockEnd 完全一致：4 tick 一个双击序列）
        if (!mc.player.isGliding() && jumpTimer <= 0) {
            mc.options.jumpKey.setPressed(true);
            jumpTimer = 4;
        }
        if (jumpTimer > 0) {
            if (jumpTimer == 3) mc.options.jumpKey.setPressed(false);
            if (jumpTimer == 2) mc.options.jumpKey.setPressed(true);
            if (jumpTimer == 1) {
                mc.options.jumpKey.setPressed(false);
                releaseFirework();
            }
            jumpTimer--;
        }

        // 滑翔中且低于目标 Y -> 放烟花
        if (mc.player.isGliding() && mc.player.getY() < lockTarget.getY()) {
            if (fireworkCooldown > 0) fireworkCooldown--;
            else releaseFirework();
        }

        // 转向 lockTarget
        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dy = lockTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);

        return false;
    }

    /** 对应 LockEnd.onPostTick：防止其他逻辑覆盖朝向。 */
    public void postTick() {
        if (mc.player == null || lockTarget == null || arrived || !active) return;

        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dy = lockTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
    }

    // ── Firework（逻辑同 LockEnd，但配置来自 ElytraTravel 自身） ──────

    private void releaseFirework() {
        if (quickSwap.getAsBoolean()) {
            FindItemResult result = InvUtils.find(Items.FIREWORK_ROCKET);
            if (!result.found()) return;
            int prevSlot = mc.player.getInventory().getSelectedSlot();
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else setSlotAndSync(result.slot());
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else setSlotAndSync(prevSlot);
        } else {
            for (int i = 0; i < 9; i++) {
                if (mc.player.getInventory().getStack(i).getItem() == Items.FIREWORK_ROCKET) {
                    int prevSlot = mc.player.getInventory().getSelectedSlot();
                    setSlotAndSync(i);
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    setSlotAndSync(prevSlot);
                    break;
                }
            }
        }
        fireworkCooldown = Math.max(1, fireworkInterval.getAsInt());
    }

    /** 切槽并让 Meteor 同步状态（替代原 ElytraCollect.setSlotAndSync 的跨模块调用）。 */
    private void setSlotAndSync(int target) {
        if (mc.player == null) return;
        if (target < 0 || target > 8) return;
        if (mc.player.getInventory().getSelectedSlot() == target) return;
        InvUtils.swap(target, false);
    }
}