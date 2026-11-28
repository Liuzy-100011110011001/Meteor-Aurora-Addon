package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.production.AutoMine;
import com.aurora.addon.modules.utils.MineSingleBlock;
import com.aurora.addon.utils.InventoryUtils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.block.EnderChestBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;

/**
 * 用附魔之瓶修镐。
 *
 * <p>流程：修镐前先存储 → 放末影箱取「含附魔之瓶的潜影盒」→ 放盒 → 每次只取 1 组经验瓶
 * → 关盒（盒子留在地上）→ 主手选中要修的镐 → 鬼手方式：临时把经验瓶切到主手、
 * 直接右键投掷、立刻换回镐（同 elytracollect 的鬼手烟花）→ 一组用完没修好就重新开盒取下一组，
 * 直到修好后再把盒子挖掉捡回。
 */
public class RepairTask {

    public enum Status { WAITING, DONE, FAILED }

    private enum Phase {
        PLACE_EC, OPEN_EC, TAKE_BOX, CLOSE_EC, MINE_EC, PICKUP_EC,
        PLACE_BOX, OPEN_BOX, TAKE_BOTTLES, CLOSE_BOX, MINE_BOX, PICKUP_BOX,
        SELECT_PICKAXE, THROW
    }

    private static final int PHASE_TIMEOUT = 500;
    private static final int THROW_TIMEOUT = 3000;
    private static final int THROW_INTERVAL = 4;
    private static final int MAX_PLACE_RETRIES = 5;

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    private int pickaxeSlot = -1;
    private Phase phase = Phase.PLACE_EC;
    private int ticks;
    private int retries;
    private int throwTicks;
    private BlockPos ecPos;
    private BlockPos boxPos;
    private int ecBoxSlot = -1;
    private boolean failed;
    private boolean repairDone;
    private boolean done;
    private boolean started;

    public RepairTask(AutoMine module) {
        this.module = module;
    }

    public boolean isStarted() {
        return started;
    }

    public int slot() {
        return pickaxeSlot;
    }

    public void reset() {
        started = false;
        pickaxeSlot = -1;
        phase = Phase.PLACE_EC;
        ticks = 0;
        retries = 0;
        throwTicks = 0;
        ecPos = null;
        boxPos = null;
        ecBoxSlot = -1;
        failed = false;
        repairDone = false;
        done = false;
    }

    public void start(int slot) {
        this.pickaxeSlot = slot;
        // 背包里已经有含附魔之瓶的盒子时直接放盒，不再去末影箱
        this.phase = module.inv.findBoxWithBottleInInv() >= 0 ? Phase.PLACE_BOX : Phase.PLACE_EC;
        this.ticks = 0;
        this.retries = 0;
        this.throwTicks = 0;
        this.ecPos = null;
        this.boxPos = null;
        this.ecBoxSlot = -1;
        this.failed = false;
        this.repairDone = false;
        this.done = false;
        this.started = true;
    }

    public Status tick() {
        if (!started) return Status.FAILED;
        if (mc.player == null || mc.world == null) return Status.FAILED;
        if (pickaxeSlot < 0 || pickaxeSlot > 35) return Status.FAILED;

        ItemStack pickaxe = mc.player.getInventory().getStack(pickaxeSlot);
        if (pickaxe.isEmpty() || !module.inv.isPickaxe(pickaxe.getItem())) return Status.FAILED;

        if (InventoryUtils.getEnchantmentLevel(pickaxe, Enchantments.MENDING) == 0) {
            module.warning("镐子没有经验修补附魔，无法用附魔之瓶修复");
            return Status.FAILED;
        }

        // 修好了：先把留在地上的盒子挖掉捡回，再结束
        if (pickaxe.getDamage() == 0) {
            if (!repairDone) {
                if (boxPos != null && module.interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
                    repairDone = true;
                    next(Phase.MINE_BOX);
                    return Status.WAITING;
                }
                started = false;
                return Status.DONE;
            }
            // repairDone 时继续走 MINE_BOX / PICKUP_BOX，把地上的盒子收回
        }

        if (done) {
            started = false;
            return Status.DONE;
        }

        ticks++;
        if (phase != Phase.THROW && ticks > PHASE_TIMEOUT) {
            fail("修镐阶段超时：" + phase);
        }
        if (phase == Phase.THROW && throwTicks > THROW_TIMEOUT) {
            fail("投掷附魔之瓶超时，镐子仍未修复");
        }
        if (failed) return Status.FAILED;

        switch (phase) {
            case PLACE_EC -> placeEc();
            case OPEN_EC -> openEc();
            case TAKE_BOX -> takeBox();
            case CLOSE_EC -> {
                module.interact.closeScreen();
                next(Phase.MINE_EC);
            }
            case MINE_EC -> mineEc();
            case PICKUP_EC -> pickupEc();
            case PLACE_BOX -> placeBox();
            case OPEN_BOX -> openBox();
            case TAKE_BOTTLES -> takeBottles();
            case CLOSE_BOX -> {
                module.interact.closeScreen();
                next(Phase.SELECT_PICKAXE);
            }
            case MINE_BOX -> mineBox();
            case PICKUP_BOX -> pickupBox();
            case SELECT_PICKAXE -> selectPickaxe();
            case THROW -> throwBottle();
        }

        if (done) {
            started = false;
            return Status.DONE;
        }
        return failed ? Status.FAILED : Status.WAITING;
    }

    // ==================== 末影箱 ====================

    private void placeEc() {
        if (ecPos == null) {
            if (ticks % 10 != 1) return;

            ecPos = module.placement.findNearest(mc.player.getBlockPos(), 4, 2);
            if (ecPos == null) {
                if (ticks > 60) fail("附近没有可放置末影箱的位置");
                return;
            }
        }

        if (module.interact.isBlock(ecPos, EnderChestBlock.class)) {
            next(Phase.OPEN_EC);
            return;
        }

        if (!module.inv.holdItem(Items.ENDER_CHEST)) {
            fail("背包里没有末影箱");
            return;
        }

        if (ticks % 10 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("放置末影箱失败");
                return;
            }
            module.interact.placeBlock(ecPos);
        }
    }

    private void openEc() {
        if (mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h && h.getRows() == 3) {
            next(Phase.TAKE_BOX);
            return;
        }

        module.interact.closeScreen();

        if (!module.interact.isBlock(ecPos, EnderChestBlock.class)) {
            next(Phase.PLACE_EC);
            return;
        }

        if (ticks % 20 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("打开末影箱失败");
                return;
            }
            module.interact.openBlock(ecPos);
        }
    }

    private void takeBox() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h) || h.getRows() != 3) {
            next(Phase.OPEN_EC);
            return;
        }
        if (ticks < 5) return;

        if (ecBoxSlot < 0) {
            ecBoxSlot = module.inv.findBoxWithBottleInEc(h);
            if (ecBoxSlot < 0) {
                // 末影箱里没有，但背包里已经有一个（上次取出来的）就继续用
                if (module.inv.findBoxWithBottleInInv() >= 0) {
                    next(Phase.PLACE_BOX);
                    return;
                }
                fail("末影箱里没有含附魔之瓶的潜影盒");
                return;
            }
        }

        if (!module.inv.hasEmptySlot()) {
            if (!module.inv.dropTrash()) fail("背包已满，无法取出潜影盒");
            return;
        }

        module.inv.click(h, ecBoxSlot, 0, SlotActionType.QUICK_MOVE);
        next(Phase.CLOSE_EC);
    }

    private void mineEc() {
        if (ecPos == null) {
            next(Phase.PLACE_EC);
            return;
        }

        module.interact.closeScreen();

        if (!module.interact.isBlock(ecPos, EnderChestBlock.class)) {
            next(Phase.PICKUP_EC);
            return;
        }

        if (ticks == 1) {
            MineSingleBlock.INSTANCE.stop();
            MineSingleBlock.INSTANCE.mine(ecPos);
        }

        if ((ticks > 40 && MineSingleBlock.targetPos == null) || ticks > 240) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("挖掘末影箱失败");
                return;
            }
            MineSingleBlock.INSTANCE.stop();
            ticks = 0;
        }
    }

    private void pickupEc() {
        if (!module.pickup.isStarted()) {
            module.pickup.start(PickupTask.Kind.EC);
            return;
        }

        switch (module.pickup.tick()) {
            case WAITING -> {
            }
            case DONE, FAILED -> {
                module.pickup.reset();
                next(Phase.PLACE_BOX);
            }
        }
    }

    // ==================== 潜影盒 ====================

    private void placeBox() {
        if (boxPos == null) {
            if (ticks % 10 != 1) return;

            int box = module.inv.findBoxWithBottleInInv();
            if (box < 0) {
                fail("背包里没有含附魔之瓶的潜影盒");
                return;
            }
            if (!module.inv.holdItem(box)) {
                fail("无法切换到潜影盒");
                return;
            }

            boxPos = module.placement.findNearest(mc.player.getBlockPos(), 4, 2);
            if (boxPos == null) {
                if (ticks > 60) fail("附近没有可放置潜影盒的位置");
                return;
            }
        }

        if (module.interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
            next(Phase.OPEN_BOX);
            return;
        }

        if (ticks % 10 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("放置潜影盒失败");
                return;
            }
            module.interact.placeBlock(boxPos);
        }
    }

    private void openBox() {
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) {
            next(Phase.TAKE_BOTTLES);
            return;
        }

        module.interact.closeScreen();

        if (!module.interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
            next(Phase.PLACE_BOX);
            return;
        }

        if (ticks % 20 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("打开潜影盒失败");
                return;
            }
            module.interact.openBlock(boxPos);
        }
    }

    /** 单次只取 1 组附魔之瓶，取完就关界面去修；没修好会重新开盒再取一组。 */
    private void takeBottles() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler h)) {
            next(Phase.OPEN_BOX);
            return;
        }
        if (ticks < 5) return;
        if (ticks % 3 != 1) return;

        int slot = module.inv.findBottleSlotInBox(h);
        if (slot < 0) {
            // 盒子空了：挖掉
            next(Phase.MINE_BOX);
            return;
        }

        if (!module.inv.hasEmptySlot()) {
            module.inv.dropTrash();
            return;
        }

        module.inv.click(h, slot, 0, SlotActionType.QUICK_MOVE);
        next(Phase.CLOSE_BOX);
    }

    private void mineBox() {
        if (boxPos == null) {
            next(Phase.PLACE_BOX);
            return;
        }

        module.interact.closeScreen();

        if (!module.interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
            next(Phase.PICKUP_BOX);
            return;
        }

        if (ticks == 1) {
            MineSingleBlock.INSTANCE.stop();
            MineSingleBlock.INSTANCE.mine(boxPos);
        }

        if ((ticks > 40 && MineSingleBlock.targetPos == null) || ticks > 240) {
            if (++retries > MAX_PLACE_RETRIES) {
                fail("挖掘潜影盒失败");
                return;
            }
            MineSingleBlock.INSTANCE.stop();
            ticks = 0;
        }
    }

    private void pickupBox() {
        if (!module.pickup.isStarted()) {
            module.pickup.start(PickupTask.Kind.BOX);
            return;
        }

        switch (module.pickup.tick()) {
            case WAITING -> {
            }
            case DONE, FAILED -> {
                module.pickup.reset();
                boxPos = null;

                if (repairDone) {
                    done = true;
                    return;
                }
                if (module.inv.findBoxWithBottleInInv() >= 0) {
                    next(Phase.PLACE_BOX);
                    return;
                }
                if (module.inv.findItem(Items.EXPERIENCE_BOTTLE) >= 0) {
                    next(Phase.SELECT_PICKAXE);
                    return;
                }
                fail("没有可用的附魔之瓶");
            }
        }
    }

    // ==================== 鬼手修镐 ====================

    private void selectPickaxe() {
        if (!module.inv.holdItem(pickaxeSlot)) {
            fail("无法切换到镐子");
            return;
        }

        pickaxeSlot = mc.player.getInventory().getSelectedSlot();
        next(Phase.THROW);
    }

    /** 参考 LockStart.releaseFirework：主手临时切经验瓶投掷，立刻换回镐。 */
    private void throwBottle() {
        int xp = module.inv.findItem(Items.EXPERIENCE_BOTTLE);
        if (xp < 0) {
            // 这组用完还没修好：盒子还在就重新开盒取下一组
            if (boxPos != null && module.interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
                next(Phase.OPEN_BOX);
                return;
            }
            if (module.inv.findBoxWithBottleInInv() >= 0) {
                next(Phase.PLACE_BOX);
                return;
            }
            fail("附魔之瓶用完，镐子仍未修复");
            return;
        }

        throwTicks++;
        if (throwTicks % THROW_INTERVAL != 1) return;

        int prev = mc.player.getInventory().getSelectedSlot();
        boolean hotbar = xp < 9;

        if (hotbar) {
            InventoryUtils.switchToSlot(xp);
        } else {
            InvUtils.quickSwap().fromId(prev).to(xp);
        }

        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);

        if (hotbar) {
            InventoryUtils.switchToSlot(prev);
        } else {
            InvUtils.quickSwap().fromId(prev).to(xp);
        }
    }

    // ==================== 杂项 ====================

    private void next(Phase next) {
        phase = next;
        ticks = 0;
        retries = 0;
    }

    private void fail(String msg) {
        if (!failed) module.warning(msg);
        failed = true;
    }
}
