package com.aurora.addon.modules.utils;

import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;

import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

public class AutoEat {

    public static final AutoEat INSTANCE = new AutoEat();

    private enum EatState {
        IDLE,        // 空闲
        SWITCHING,   // 已发送切槽/交换包，等 1 tick 同步
        USING,       // 正在使用物品（isUsingItem == true）
        RELEASING    // 使用完毕，等 ack 后再松手
    }

    private final MinecraftClient mc = MinecraftClient.getInstance();

    private BooleanSupplier enabled      = () -> false;
    private IntSupplier     minHunger    = () -> 18;
    private Runnable        noFoodLogger = () -> {};

    private EatState eatState = EatState.IDLE;
    private int eatOriginalSlot = -1;
    private int eatSwappedFromInv = -1;
    private int stateTimer = 0;
    private int eatStartTick = 0;
    private int lastNoFoodTick = -100;
    private int releaseAtTick = 0;

    private AutoEat() {
        MeteorClient.EVENT_BUS.subscribe(this);
    }

    public void configure(BooleanSupplier enabled,
                          IntSupplier minHunger,
                          Runnable noFoodLogger) {
        this.enabled = enabled;
        this.minHunger = minHunger;
        this.noFoodLogger = noFoodLogger;
    }

    public boolean isIdle()   { return eatState == EatState.IDLE; }
    public boolean isEating() { return eatState != EatState.IDLE; }

    // ───────────── 公开控制 ─────────────

    public void start() {
        if (eatState != EatState.IDLE) return;
        if (!enabled.getAsBoolean()) return;

        ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
        if (eif == null || !eif.isActive()) return;
        if (mc.player == null || mc.world == null) return;

        tryBeginEat();
    }

    public void stop() {
        if (mc.options != null) mc.options.useKey.setPressed(false);

        if (eatOriginalSlot >= 0 && mc.player != null) {
            setSlotAndSync(eatOriginalSlot);
        }
        if (eatSwappedFromInv >= 0 && eatOriginalSlot >= 0 && mc.player != null) {
            swapToHotbar(eatSwappedFromInv, eatOriginalSlot);
        }

        eatState = EatState.IDLE;
        eatOriginalSlot = -1;
        eatSwappedFromInv = -1;
        stateTimer = 0;
        releaseAtTick = 0;
    }

    // ───────────── Tick（永久订阅，靠早退控制） ─────────────

    @EventHandler
    private void onTick(TickEvent.Pre e) {
        if (eatState == EatState.IDLE) return;
        if (mc.player == null || mc.world == null) { stop(); return; }

        switch (eatState) {
            case SWITCHING -> tickSwitching();
            case USING     -> tickUsing();
            case RELEASING -> tickReleasing();
        }
    }

    // ───────────── 内部流程 ─────────────

    private void tryBeginEat() {
        int hunger = mc.player.getHungerManager().getFoodLevel();
        if (hunger >= minHunger.getAsInt()) return;

        int selected = mc.player.getInventory().getSelectedSlot();

        // 1) 当前手持就是金萝卜
        if (mc.player.getInventory().getStack(selected).isOf(Items.GOLDEN_CARROT)) {
            beginEat(selected, -1, selected);
            return;
        }
        // 2) 快捷栏里找
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.GOLDEN_CARROT)) {
                beginEat(i, -1, selected);
                return;
            }
        }
        // 3) 主背包里找 → 交换到当前选中槽
        for (int i = 9; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).isOf(Items.GOLDEN_CARROT)) {
                swapToHotbar(i, selected);
                beginEat(selected, i, selected);
                return;
            }
        }
        if (mc.player.age - lastNoFoodTick > 100) {
            lastNoFoodTick = mc.player.age;
            noFoodLogger.run();
        }
    }

    /**
     * 统一进入路径的时序：
     *  - 切槽   → SWITCHING，等 1 tick 让 UpdateSelectedSlot 到服务端
     *  - 背包交换 → SWITCHING，等 1 tick 让 clickSlot(SWAP) 到服务端
     *  - 已在手 → 直接 enterUsing()
     */
    private void beginEat(int hotbarSlot, int swappedFromInv, int originalSlot) {
        eatOriginalSlot   = originalSlot;
        eatSwappedFromInv = swappedFromInv;

        if (mc.player.getInventory().getSelectedSlot() != hotbarSlot) {
            setSlotAndSync(hotbarSlot);
            eatState = EatState.SWITCHING;
            stateTimer = 0;
        } else if (swappedFromInv != -1) {
            // 背包交换后也等 1 tick，避免 clickSlot + interactItem 同 tick 连发
            eatState = EatState.SWITCHING;
            stateTimer = 0;
        } else {
            enterUsing();
        }
    }

    private void tickSwitching() {
        stateTimer++;
        if (stateTimer >= 1) {                   // 等 1 tick 让发包到服务端
            enterUsing();
        }
    }

    /** 显式 interactItem，让服务端立刻收到开始使用的包（与 AttackHelper.startUsingItem 一致） */
    private void enterUsing() {
        var held = mc.player.getInventory()
                .getStack(mc.player.getInventory().getSelectedSlot());
        if (!held.isOf(Items.GOLDEN_CARROT)) { stop(); return; }

        mc.options.useKey.setPressed(true);
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);

        eatState = EatState.USING;
        eatStartTick = mc.player.age;
    }

    /** 与 AttackHelper.tickDrinkState 的 USING 分支一致：以 isUsingItem 为准 */
    private void tickUsing() {
        // 失焦时原版 unpressAll 清 useKey 不会中断已开始的使用，isUsingItem 仍为 true
        if (!mc.player.isUsingItem()) {
            enterReleasing();
            return;
        }
        // 兜底：60 tick 超时（网络异常 / 服务端迟迟不确认时）
        if (mc.player.age - eatStartTick > 60) {
            enterReleasing();
        }
    }

    /** 松手后等 ping + jitter 再收尾，模拟原版等 ack 的行为 */
    private void enterReleasing() {
        mc.options.useKey.setPressed(false);

        int ping = 0;
        if (mc.getNetworkHandler() != null && mc.player != null) {
            var entry = mc.getNetworkHandler().getPlayerListEntry(mc.player.getUuid());
            if (entry != null) ping = entry.getLatency();
        }
        int pingTicks = Math.min(ping / 50, 4);
        int jitter    = ThreadLocalRandom.current().nextInt(1, 4);
        releaseAtTick = mc.player.age + pingTicks + jitter;

        eatState = EatState.RELEASING;
        stateTimer = 0;
    }

    private void tickReleasing() {
        stateTimer++;
        // 兜底：最多 8 tick，避免异常情况下长时间停留
        if (mc.player.age >= releaseAtTick || stateTimer >= 8) {
            stop();
        }
    }

    // ───────────── 工具 ─────────────

    private void swapToHotbar(int invIndex, int hotbarIndex) {
        if (mc.player == null || mc.interactionManager == null) return;
        if (hotbarIndex < 0 || hotbarIndex > 8) return;
        int screenSlot = invIndexToScreenSlot(invIndex);
        if (screenSlot < 0) return;
        mc.interactionManager.clickSlot(
                mc.player.playerScreenHandler.syncId,
                screenSlot, hotbarIndex,
                SlotActionType.SWAP, mc.player);
    }

    private int invIndexToScreenSlot(int invIndex) {
        if (invIndex >= 0 && invIndex < 9)  return invIndex + 36;
        if (invIndex >= 9 && invIndex < 36) return invIndex;
        if (invIndex == 40)                 return 45;
        return -1;
    }

    private void setSlotAndSync(int target) {
        if (mc.player == null) return;
        if (target < 0 || target > 8) return;
        int current = mc.player.getInventory().getSelectedSlot();
        if (current == target) return;
        mc.player.getInventory().setSelectedSlot(target);
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(target));
        }
    }
}