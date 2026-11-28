package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;
import com.aurora.addon.modules.elytra.ElytraCollect;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 一次性执行器：
 * 由 StartElytraCollect 在"维度切进末地"时 toggle。
 * 执行一次重启后自动 toggle 自己，不常驻。
 */
public class AutoRestart extends Module {

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    // ── State ──
    private int globalTick = 0;
    private int restartAt = -1;
    private int restartCount = 0;          // 单次生命周期内的重试计数

    private boolean flyPhase = false;
    private int flyTicks = 0;
    private int fireworkCooldown = 0;
    private int jumpTimer = 0;

    private int pendingLockEndCheckAt = -1;
    private int flyToYDoneAt = -1;

    public AutoRestart() {
        super(Aurora.CATEGORYELYTRA, "auto-restart",
                "一次性重启器：被开启时清理子模块并按状态拉起入口，交接完成即关闭");
    }

    // ─────────────── 生命周期 ───────────────

    @Override
    public void onActivate() {
        if (mc.player == null || mc.world == null) { toggle(); return; }
        if (c() == null) { super.info("StartElytraCollect 未注册，AutoRestart 无法工作"); toggle(); return; }
        if (mc.world.getRegistryKey() != World.END) {
            error("当前不在末地，AutoRestart 直接关闭");
            toggle();
            return;
        }

        globalTick = 0;
        restartAt = -1;
        restartCount = 0;
        flyPhase = false;
        pendingLockEndCheckAt = -1;
        flyToYDoneAt = -1;

        // 延迟 startupDelay 后执行（等 chunk 就绪）
        restartAt = globalTick + Math.max(1, c().autoRestartStartupDelay());
    }

    @Override
    public void onDeactivate() {
        restartAt = -1;
        flyPhase = false;
        pendingLockEndCheckAt = -1;
        flyToYDoneAt = -1;
        if (mc.player != null) mc.options.jumpKey.setPressed(false);
    }

    // ─────────────── Tick ───────────────

    @EventHandler
    private void onTick(TickEvent.Pre e) {
        if (mc.player == null || mc.world == null) return;
        if (c() == null) return;
        globalTick++;

        // 延迟触发
        if (restartAt > 0 && globalTick >= restartAt) {
            restartAt = -1;
            doRestart();
        }

        // 分支 C 后检：4 tick 后看 LockEnd 是否还活着
        if (pendingLockEndCheckAt > 0 && globalTick >= pendingLockEndCheckAt) {
            pendingLockEndCheckAt = -1;
            LockEnd le = Modules.get().get(LockEnd.class);
            boolean lockEndDead = (le != null && !le.isActive());
            if (lockEndDead) {
                info("LockEnd 秒退（无坐标/全黑名单），尝试 EIF + LockStart");
                EndShipFinder lf = Modules.get().get(EndShipFinder.class);
                if (lf != null && !lf.isActive()) lf.toggle();
                ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
                if (eif != null && !eif.isActive()) eif.toggle();
                WaypointLock wl = Modules.get().get(WaypointLock.class);
                if (wl != null && !wl.isActive()) wl.toggle();
                LockStart ls = Modules.get().get(LockStart.class);
                if (ls != null && !ls.isActive()) ls.toggle();
            } else {
                info("LockEnd 已接管，AutoRestart 交接完成");
            }
            toggle();   // ← 无论成败都退场
            return;
        }

        // 分支 B 后检：40 tick 后开 LockStart，然后退场
        if (flyToYDoneAt > 0 && globalTick - flyToYDoneAt >= 40) {
            flyToYDoneAt = -1;
            LockStart ls = Modules.get().get(LockStart.class);
            if (ls != null && !ls.isActive()) ls.toggle();
            info("升空流程交接完成，AutoRestart 关闭");
            toggle();
            return;
        }

        // 升空推进
        if (flyPhase) tickFlyToTargetY();
    }

    // ─────────────── 重启核心 ───────────────

    private void doRestart() {
        if (mc.world.getRegistryKey() != World.END) { toggle(); return; }
        if (restartCount >= c().autoRestartMaxCount()) {
            error("连续重启 " + restartCount + " 次仍未成功，AutoRestart 关闭");
            toggle();
            return;
        }

        info("===== 执行重启 =====");

        // 1. 关闭所有子模块
        Modules modules = Modules.get();
        toggleIfActive(modules, StoreResupply.class);
        toggleIfActive(modules, StowElytra.class);
        toggleIfActive(modules, WaypointLock.class);
        toggleIfActive(modules, LockStart.class);
        toggleIfActive(modules, LockEnd.class);
        toggleIfActive(modules, ElytraInfiniteFlight.class);
        toggleIfActive(modules, Run.class);
        toggleIfActive(modules, ItemFrameSearch.class);

        // 2. #stop
        if (mc.getNetworkHandler() != null) mc.getNetworkHandler().sendChatMessage("#stop");

        // 3. 状态判定
        boolean gliding = mc.player.isGliding();
        boolean inShip  = isInEndShip();
        info("状态: gliding=" + gliding + " inShip=" + inShip + " y=" + (int) mc.player.getY());

        if (gliding) {
            // 分支 C：LockEnd，4 tick 后检查
            LockEnd le = modules.get(LockEnd.class);
            if (le != null && !le.isActive()) le.toggle();
            pendingLockEndCheckAt = globalTick + 4;
        } else if (inShip) {
            // 分支 A：Run，直接退场
            Run r = modules.get(Run.class);
            if (r != null && !r.isActive()) r.toggle();
            info("已启动 Run，AutoRestart 交接完成");
            toggle();
        } else {
            // 分支 B：升空
            startFlyToTargetY();
        }
    }

    private void toggleIfActive(Modules modules, Class<? extends Module> clazz) {
        Module m = modules.get(clazz);
        if (m != null && m.isActive()) m.toggle();
    }

    private boolean isInEndShip() {
        BlockPos below = mc.player.getBlockPos().down();
        var b = mc.world.getBlockState(below).getBlock();
        return b == Blocks.PURPUR_BLOCK
                || b == Blocks.PURPUR_PILLAR
                || b == Blocks.OBSIDIAN
                || b == Blocks.PURPUR_STAIRS
                || b == Blocks.PURPUR_SLAB
                || b == Blocks.MAGENTA_STAINED_GLASS;
    }

    // ─────────────── 分支 B：升空 ───────────────

    private void startFlyToTargetY() {
        ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (chest.getItem() != Items.ELYTRA) {
            error("无鞘翅，放弃升空，AutoRestart 关闭");
            toggle();
            return;
        }
        int targetY = c().autoRestartFlyToY();
        if (Math.abs(mc.player.getY() - targetY) < 5) {
            info("已在目标高度附近，直接进入后续");
            continueAfterFly();
            return;
        }
        flyPhase = true;
        flyTicks = 0;
        fireworkCooldown = 0;
        jumpTimer = 0;
        info("开始升空到 Y=" + targetY + "（当前 Y=" + (int) mc.player.getY() + "）");
    }

    private void tickFlyToTargetY() {
        flyTicks++;
        double y = mc.player.getY();
        int targetY = c().autoRestartFlyToY();

        mc.player.setPitch(-45f);

        if (mc.player.isGliding()) {
            if (fireworkCooldown > 0) fireworkCooldown--;
            if (y < targetY - 5 && fireworkCooldown <= 0) {
                releaseFirework();
                fireworkCooldown = 60;
            }
            if (y >= targetY - 5) {
                flyPhase = false;
                info("已到达 Y=" + (int) y);
                continueAfterFly();
                return;
            }
        } else {
            if (jumpTimer > 0) {
                if (jumpTimer == 3) mc.options.jumpKey.setPressed(false);
                if (jumpTimer == 2) mc.options.jumpKey.setPressed(true);
                if (jumpTimer == 1) {
                    mc.options.jumpKey.setPressed(false);
                    releaseFirework();
                }
                jumpTimer--;
            } else {
                mc.options.jumpKey.setPressed(true);
                jumpTimer = 4;
            }
        }

        if (flyTicks > c().autoRestartFlyTimeout()) {
            flyPhase = false;
            mc.options.jumpKey.setPressed(false);
            error("升空超时，强制进入后续");
            continueAfterFly();
        }
    }

    private void continueAfterFly() {
        Modules modules = Modules.get();
        WaypointLock wl = modules.get(WaypointLock.class);
        if (wl != null && !wl.isActive()) wl.toggle();
        ElytraInfiniteFlight eif = modules.get(ElytraInfiniteFlight.class);
        if (eif != null && !eif.isActive()) eif.toggle();
        flyToYDoneAt = globalTick;   // 40 tick 后由 tick 打开 LockStart 并退场
    }

    private void releaseFirework() {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.FIREWORK_ROCKET) {
                int prev = mc.player.getInventory().getSelectedSlot();
                c().setSlotAndSync(i);
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                c().setSlotAndSync(prev);
                return;
            }
        }
        FindItemResult r = InvUtils.find(Items.FIREWORK_ROCKET);
        if (!r.found()) return;
        int prev = mc.player.getInventory().getSelectedSlot();
        if (!r.isHotbar()) InvUtils.quickSwap().fromId(prev).to(r.slot());
        else c().setSlotAndSync(r.slot());
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        if (!r.isHotbar()) InvUtils.quickSwap().fromId(prev).to(r.slot());
        else c().setSlotAndSync(prev);
    }

    private void info(String msg) {
        if (c() == null) return;
        c().info("[自动重启]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[自动重启]"+msg);
    }
}