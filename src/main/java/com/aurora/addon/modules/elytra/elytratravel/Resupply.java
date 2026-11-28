package com.aurora.addon.modules.elytra.elytratravel;

import com.aurora.addon.modules.utils.EnderChestResupply;
import com.aurora.addon.modules.utils.MineSingleBlock;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.block.BlockState;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.*;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;

import java.util.Set;
import java.util.function.Consumer;

import static meteordevelopment.meteorclient.MeteorClient.mc;

/**
 * 补给流程（非 Module）。由 ElytraTravel 在紧急降落后创建并驱动。
 * <p>
 * 流程：CHECK → FIND → PLACE → WAIT_BOX → OPEN_BOX → WAIT_OPEN → OPEN
 *      → CLOSE → REPAIR ⇄ NEED_XP → MINE_BOX → PICKUP → STORE_BOX → (TAKE_NEW_BOX → FIND | DONE)
 *      FIND → EC_RESUPPLY → FIND
 * <p>
 * 取物资顺序：烟花 → 食物 → 图腾 → 经验瓶，最后统一修鞘翅。
 * 鞘翅修到 98% 及以上视为修好；胸甲槽修好则换背包中 rem <= repairThreshold 的未修好鞘翅继续。
 * 经验瓶耗尽且仍有未修好鞘翅时进 NEED_XP：先重开当前盒检查，无 XP 则把现有盒存入末影箱再取新盒。
 * 补给完成后（无论是否修鞘翅）都会把补给盒存入末影箱。
 */
public class Resupply {

    public record Config(
            int minFW, int minFD, int minTotem,
            int supplyFW, int supplyFD, int supplyXP, int supplyTotem,
            String boxName, int placeRange, int xpInterval, int repairThreshold
    ) {}

    private enum S {
        CHECK, FIND, PLACE, WAIT_BOX, OPEN_BOX, WAIT_OPEN, OPEN, CLOSE,
        REPAIR, NEED_XP, MINE_BOX, PICKUP,
        STORE_BOX, TAKE_NEW_BOX,
        EC_RESUPPLY, DONE, FAILED
    }

    /** 挖盒捡起、存完末影箱后的下一步 */
    private enum PostPickup { NONE, DONE, FIND_NEW_BOX }

    public static final Set<Item> FD = Set.of(
            Items.GOLDEN_CARROT, Items.BREAD, Items.COOKED_PORKCHOP, Items.COOKED_BEEF);

    private static final int HOTBAR_BOX_SLOT = 8;
    private static final int HOTBAR_XP_SLOT = 7;

    private final Config cfg;
    private final Consumer<String> info;
    private final Consumer<String> warn;
    private final Consumer<String> error;

    private S s;
    private int t, ts;
    private boolean nFW, nFD, nTT, nRP;
    private int bs;
    private BlockPos placedPos;
    private int placeRetries, openRetries, mineRetries, xpRefillAttempts;
    private int preBoxCount;
    private boolean needXpOnly;
    private boolean xpChecked;
    private PostPickup postPickup = PostPickup.NONE;
    private EnderChestResupply ecResupply;
    private EnderChestResupply ecStore;
    private EnderChestResupply ecTakeNew;
    private boolean active;

    public Resupply(Config cfg, Consumer<String> info, Consumer<String> warn, Consumer<String> error) {
        this.cfg = cfg;
        this.info = info;
        this.warn = warn;
        this.error = error;
    }

    public void start() {
        s = S.CHECK;
        t = ts = 0;
        nFW = nFD = nTT = nRP = false;
        bs = -1;
        placedPos = null;
        placeRetries = openRetries = mineRetries = xpRefillAttempts = 0;
        preBoxCount = 0;
        needXpOnly = false;
        xpChecked = false;
        postPickup = PostPickup.NONE;
        ecResupply = null;
        ecStore = null;
        ecTakeNew = null;
        active = true;
    }

    public void reset() {
        active = false;
        placedPos = null;
        ecResupply = null;
        ecStore = null;
        ecTakeNew = null;
        postPickup = PostPickup.NONE;
        needXpOnly = false;
        xpChecked = false;
    }

    public boolean isActive() {
        return active && s != S.DONE && s != S.FAILED;
    }

    /** 驱动一帧。返回 true 表示流程结束（DONE / FAILED）。 */
    public boolean tick() {
        if (!active) return true;
        if (mc.player == null || mc.world == null) return true;
        t++;
        switch (s) {
            case CHECK -> ck();
            case FIND -> fd();
            case PLACE -> pl();
            case WAIT_BOX -> wb();
            case OPEN_BOX -> ob();
            case WAIT_OPEN -> wo();
            case OPEN -> op();
            case CLOSE -> cl();
            case REPAIR -> rp();
            case NEED_XP -> nx();
            case MINE_BOX -> mb();
            case PICKUP -> pu();
            case STORE_BOX -> sb();
            case TAKE_NEW_BOX -> tnb();
            case EC_RESUPPLY -> ec();
            case DONE, FAILED -> { return true; }
        }
        return s == S.DONE || s == S.FAILED;
    }

    // ==================== CHECK ====================

    private void ck() {
        int fw = 0, fd = 0, tt = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.getItem() == Items.FIREWORK_ROCKET) fw += st.getCount();
            if (FD.contains(st.getItem())) fd += st.getCount();
            if (st.getItem() == Items.TOTEM_OF_UNDYING) tt += st.getCount();
        }
        nFW = fw < cfg.minFW();
        nFD = fd < cfg.minFD();
        nTT = tt < cfg.minTotem();
        nRP = needRepair();

        if (!nFW && !nFD && !nTT && !nRP) {
            info.accept("物资充足，无需补给");
            s = S.DONE;
            return;
        }
        StringBuilder sb = new StringBuilder("缺:");
        if (nFW) sb.append("烟花 ");
        if (nFD) sb.append("食物 ");
        if (nTT) sb.append("图腾 ");
        if (nRP) sb.append("鞘翅");
        info.accept(sb.toString().trim());

        // 只缺鞘翅且经验瓶足够 -> 跳过找盒直接修，修完照样存盒
        if (!nFW && !nFD && !nTT && nRP && countItem(Items.EXPERIENCE_BOTTLE) > 64) {
            info.accept("仅需修复鞘翅，直接修复");
            postPickup = PostPickup.DONE;
            s = S.REPAIR; t = 0;
            return;
        }
        s = S.FIND; t = 0;
    }

    private boolean needRepair() {
        ItemStack ch = mc.player.getEquippedStack(EquipmentSlot.CHEST);
        if (ch.getItem() == Items.ELYTRA) {
            int max = ch.getMaxDamage();
            if (max > 0 && (float) (max - ch.getDamage()) / max < 0.98f) return true;
        }
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.getItem() == Items.ELYTRA) {
                int rem = st.getMaxDamage() - st.getDamage();
                if (rem <= cfg.repairThreshold()) return true;
            }
        }
        return false;
    }

    // ==================== FIND ====================

    private void fd() {
        int best = -1, bestScore = -1;
        boolean foundEnough = false;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (!isSh(st)) continue;
            int fw = shC(st, Items.FIREWORK_ROCKET);
            int fd = shFC(st);
            int xp = shC(st, Items.EXPERIENCE_BOTTLE);
            int tt = shC(st, Items.TOTEM_OF_UNDYING);
            boolean enough = true;
            if (nFW && fw <= cfg.minFW()) enough = false;
            if (nFD && fd <= cfg.minFD()) enough = false;
            if (nTT && tt <= 0) enough = false;
            int score = (nFW ? fw : 0) + (nFD ? fd : 0) + (nRP ? xp : 0) + (nTT ? tt * 64 : 0);
            if (enough) {
                if (!foundEnough || score > bestScore) { bestScore = score; best = i; foundEnough = true; }
            } else if (!foundEnough && score > bestScore) {
                bestScore = score; best = i;
            }
        }
        if (best < 0) {
            toEnderChest("未找到补给盒，使用末影箱补给");
            return;
        }

        ItemStack bx = mc.player.getInventory().getStack(best);
        int fw = shC(bx, Items.FIREWORK_ROCKET);
        int fd = shFC(bx);
        int tt = shC(bx, Items.TOTEM_OF_UNDYING);
        boolean enough = true;
        if (nFW && fw <= cfg.minFW()) enough = false;
        if (nFD && fd <= cfg.minFD()) enough = false;
        if (nTT && tt <= 0) enough = false;
        if (!enough) {
            toEnderChest("补给盒内容不足，使用末影箱");
            return;
        }

        bs = best;
        info.accept("切到补给盒，自动放置");
        if (bs != HOTBAR_BOX_SLOT) {
            InvUtils.quickSwap().fromId(HOTBAR_BOX_SLOT).to(bs);
            bs = HOTBAR_BOX_SLOT;
        }
        if (mc.player.getInventory().getSelectedSlot() != HOTBAR_BOX_SLOT) {
            InvUtils.swap(HOTBAR_BOX_SLOT, false);
        }
        s = S.PLACE; t = 0;
        pl();
    }

    private void toEnderChest(String msg) {
        if (ecResupply == null) {
            ecResupply = new EnderChestResupply(EnderChestResupply.MODE_TAKE, cfg.boxName())
                    .placeRange(cfg.placeRange())
                    .rotate(true)
                    .logger(this::logInfo);
        }
        info.accept(msg);
        s = S.EC_RESUPPLY; t = 0;
    }

    private void logInfo(String msg) {
        info.accept(msg);
    }

    // ==================== PLACE / OPEN ====================

    private void pl() {
        BlockPos pos = findPlacePos();
        if (pos == null) { error.accept("无合适放置位置"); s = S.FAILED; return; }
        placedPos = pos;
        BlockPos clickPos = pos.down();
        Vec3d hitVec = new Vec3d(clickPos.getX() + 0.5, clickPos.getY() + 1.0, clickPos.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, clickPos, false);
        Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100,
                () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
        info.accept("已放置盒子 @" + pos.toShortString());
        s = S.WAIT_BOX; t = 0; placeRetries++;
    }

    private void wb() {
        if (placedPos == null) { error.accept("放置位置丢失"); s = S.FAILED; return; }
        if (!(mc.world.getBlockState(placedPos).getBlock() instanceof net.minecraft.block.ShulkerBoxBlock)) {
            if (t > 10) {
                error.accept("放置超时，重试(" + placeRetries + ")");
                s = S.PLACE; t = 0; pl(); return;
            }
            return;
        }
        s = S.OPEN_BOX; t = 0;
        ob();
    }

    private void ob() {
        if (placedPos == null) { error.accept("放置位置丢失"); s = S.FAILED; return; }
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) {
            info.accept("盒子已打开");
            s = S.WAIT_OPEN; t = 0; ts = 0; return;
        }
        if (t > 20) { error.accept("无法打开盒子"); s = S.FAILED; return; }
        Hit hr = bestFace(placedPos);
        BlockHitResult hit = new BlockHitResult(hr.hitVec(), hr.face(), placedPos, false);
        Rotations.rotate(Rotations.getYaw(hr.hitVec()), Rotations.getPitch(hr.hitVec()), 100,
                () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit));
    }

    private void wo() {
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) {
            info.accept("检测到盒子打开，开始补给");
            s = S.OPEN; t = 0; ts = 0;
            return;
        }
        if (t > 40) {
            if (openRetries >= 3) {
                error.accept("多次尝试仍无法打开盒子，放弃补给");
                s = S.FAILED;
                return;
            }
            openRetries++;
            error.accept("打开超时，重试(" + openRetries + ")");
            s = S.OPEN_BOX; t = 0;
        }
    }

    private void op() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler)) {
            info.accept("盒子关闭，继续下一步");
            s = S.CLOSE; t = 0; return;
        }
        if (t > 200) {
            info.accept("补给超时，强制关闭");
            mc.player.closeHandledScreen();
            s = S.CLOSE; t = 0; return;
        }
        if (t < 10) return;

        // NEED_XP 专用：只取经验瓶；首次检查若盒内无 XP -> 存盒换新盒
        if (needXpOnly) {
            if (!xpChecked) {
                xpChecked = true;
                if (!hs(Items.EXPERIENCE_BOTTLE)) {
                    needXpOnly = false;
                    mc.player.closeHandledScreen();
                    xpRefillAttempts++;
                    if (xpRefillAttempts >= 3) {
                        warn.accept("连续换盒 " + xpRefillAttempts + " 次仍无经验瓶，放弃修复");
                        postPickup = PostPickup.DONE;
                    } else {
                        info.accept("当前盒无经验瓶，存盒换新盒(" + xpRefillAttempts + ")");
                        postPickup = PostPickup.FIND_NEW_BOX;
                    }
                    s = S.MINE_BOX; t = 0; mb();
                    return;
                }
            }
            if (!hs(Items.EXPERIENCE_BOTTLE)) {
                needXpOnly = false;
                mc.player.closeHandledScreen();
                info.accept("已补给经验瓶，继续修复");
                xpRefillAttempts = 0;
                s = S.REPAIR; t = 0;
                return;
            }
            if (t % 3 == 0) qm(Items.EXPERIENCE_BOTTLE);
            return;
        }

        int tgFW = cfg.supplyFW() * 64;
        int tgFD = cfg.supplyFD() * 64;
        int tgTT = cfg.supplyTotem();
        int tgXP = cfg.supplyXP() * 64;
        if (t % 3 != 0) return;
        switch (ts) {
            case 0 -> {
                if (nFW && ci(Items.FIREWORK_ROCKET) < tgFW && hs(Items.FIREWORK_ROCKET)) qm(Items.FIREWORK_ROCKET);
                else ts = 1;
            }
            case 1 -> {
                if (nFD && cf() < tgFD && hsf()) qmf();
                else ts = 2;
            }
            case 2 -> {
                if (nTT && ci(Items.TOTEM_OF_UNDYING) < tgTT && hs(Items.TOTEM_OF_UNDYING)) qm(Items.TOTEM_OF_UNDYING);
                else ts = 3;
            }
            case 3 -> {
                if (nRP && ci(Items.EXPERIENCE_BOTTLE) < tgXP && hs(Items.EXPERIENCE_BOTTLE)) {
                    qm(Items.EXPERIENCE_BOTTLE);
                } else {
                    if (ci(Items.EXPERIENCE_BOTTLE) > 0) xpRefillAttempts = 0;
                    ts = 4;
                }
            }
            case 4 -> {
                info.accept("物资取完");
                s = S.CLOSE; t = 0;
            }
        }
    }

    private void cl() {
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) mc.player.closeHandledScreen();
        if (t < 5) return;
        if (nRP) {
            info.accept("开始修复鞘翅");
            s = S.REPAIR; t = 0;
            return;
        }
        info.accept("补给完成，清理盒子");
        postPickup = PostPickup.DONE;
        s = S.MINE_BOX; t = 0;
        mb();
    }

    // ==================== REPAIR ====================

    private void rp() {
        ItemStack ch = mc.player.getEquippedStack(EquipmentSlot.CHEST);

        // 1. 胸甲槽不是鞘翅 -> 换一个上来
        if (ch.getItem() != Items.ELYTRA) {
            int slot = findElytraForRepair();
            if (slot == -1) {
                info.accept("所有鞘翅已修好");
                postPickup = PostPickup.DONE;
                s = S.MINE_BOX; t = 0;
                return;
            }
            InvUtils.move().from(slot).toArmor(2);
            t = 0;
            return;
        }

        float pct = ch.getMaxDamage() > 0
                ? (1f - (float) ch.getDamage() / ch.getMaxDamage()) * 100f
                : 100f;

        // 2. 已修好(>=98%) -> 换下一个未修好的
        if (pct >= 98f) {
            int slot = findElytraForRepair();
            if (slot == -1) {
                info.accept("所有鞘翅已修好");
                postPickup = PostPickup.DONE;
                s = S.MINE_BOX; t = 0;
                return;
            }
            InvUtils.move().from(slot).toArmor(2);
            t = 0;
            return;
        }

        // 3. 未修好 -> 用经验瓶修
        FindItemResult xp = InvUtils.find(Items.EXPERIENCE_BOTTLE);
        if (!xp.found()) {
            info.accept("经验瓶耗尽，准备续补");
            s = S.NEED_XP; t = 0;
            return;
        }

        int useSlot;
        if (xp.isHotbar()) {
            useSlot = xp.slot();
        } else {
            if (xp.slot() != HOTBAR_XP_SLOT) {
                InvUtils.quickSwap().fromId(HOTBAR_XP_SLOT).to(xp.slot());
            }
            useSlot = HOTBAR_XP_SLOT;
        }
        if (mc.player.getInventory().getSelectedSlot() != useSlot) {
            InvUtils.swap(useSlot, false);
        }

        if (t == 1) mc.player.jump();
        if (t % cfg.xpInterval() == 0) {
            Rotations.rotate(mc.player.getYaw(), 90,
                    () -> mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND));
        }
    }

    private int findElytraForRepair() {
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.getItem() == Items.ELYTRA) {
                int rem = st.getMaxDamage() - st.getDamage();
                if (rem <= cfg.repairThreshold()) return i;
            }
        }
        return -1;
    }

    // ==================== NEED_XP ====================

    private void nx() {
        boolean boxExists = placedPos != null
                && mc.world.getBlockState(placedPos).getBlock() instanceof net.minecraft.block.ShulkerBoxBlock;

        // 放弃条件：连续换盒仍无 XP
        if (xpRefillAttempts >= 3) {
            warn.accept("连续换盒 " + xpRefillAttempts + " 次仍无经验瓶，放弃修复");
            if (countBoxByName() > 0) {
                postPickup = PostPickup.DONE;
                s = S.STORE_BOX; t = 0;
            } else {
                s = S.DONE;
            }
            return;
        }

        // 盒还在地上 -> 重开检查是否有 XP
        if (boxExists) {
            info.accept("经验瓶耗尽，重开当前盒检查经验瓶");
            needXpOnly = true;
            xpChecked = false;
            s = S.OPEN_BOX; t = 0;
            return;
        }

        // 盒不在，背包里有 -> 存盒换新盒
        if (countBoxByName() > 0) {
            xpRefillAttempts++;
            info.accept("现有补给盒无经验瓶，存盒换新盒(" + xpRefillAttempts + ")");
            postPickup = PostPickup.FIND_NEW_BOX;
            s = S.STORE_BOX; t = 0;
            return;
        }

        // 背包没盒 -> 从末影箱取新盒
        xpRefillAttempts++;
        info.accept("无盒可用，从末影箱取新盒(" + xpRefillAttempts + ")");
        s = S.TAKE_NEW_BOX; t = 0;
    }

    // ==================== MINE_BOX / PICKUP ====================

    private void mb() {
        if (placedPos == null) {
            info.accept("无盒可清理");
            if (countBoxByName() > 0) {
                info.accept("先存入背包现有补给盒");
                s = S.STORE_BOX; t = 0;
            } else {
                proceedAfterBox();
            }
            return;
        }
        if (mc.world.isAir(placedPos) || mc.world.getBlockState(placedPos).isReplaceable()) {
            info.accept("盒子已消失");
            s = S.PICKUP; t = 0; pu(); return;
        }
        if (t == 1) {
            MineSingleBlock.targetPos = null;
            MineSingleBlock.INSTANCE.mine(placedPos);
        }
        if (t > 30 && (mc.world.isAir(placedPos) || mc.world.getBlockState(placedPos).isReplaceable())) {
            info.accept("盒子已挖掉");
            s = S.PICKUP; t = 0; pu(); return;
        }
        if ((t > 40 && MineSingleBlock.targetPos == null) || t > 200) {
            if (mineRetries >= 3) {
                error.accept("多次重启挖掘仍无法挖掉，跳过清理");
                MineSingleBlock.INSTANCE.stop();
                s = S.PICKUP; t = 0; pu(); return;
            }
            mineRetries++;
            error.accept("挖掘无进展，重启(" + mineRetries + ")");
            MineSingleBlock.INSTANCE.stop();
            t = 0;
        }
    }

    private void pu() {
        if (t == 0) {
            preBoxCount = countBoxByName();
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendChatMessage(
                        "#pickup minecraft:shulker_box minecraft:white_shulker_box minecraft:orange_shulker_box "
                                + "minecraft:magenta_shulker_box minecraft:light_blue_shulker_box minecraft:yellow_shulker_box "
                                + "minecraft:lime_shulker_box minecraft:pink_shulker_box minecraft:gray_shulker_box "
                                + "minecraft:light_gray_shulker_box minecraft:cyan_shulker_box minecraft:purple_shulker_box "
                                + "minecraft:blue_shulker_box minecraft:brown_shulker_box minecraft:green_shulker_box "
                                + "minecraft:red_shulker_box minecraft:black_shulker_box");
            }
        }
        if (t > 20 && countBoxByName() > preBoxCount) {
            info.accept("确认捡到盒子(原" + preBoxCount + "→现" + countBoxByName() + ")");
            if (mc.getNetworkHandler() != null) mc.getNetworkHandler().sendChatMessage("#stop");
            finishPickup();
            return;
        }
        if (t > 100) {
            error.accept("5秒未捡到，重发拾取");
            t = 0;
        }
    }

    /** 捡盒完成 -> 统一先进 STORE_BOX，存完再按 postPickup 分流 */
    private void finishPickup() {
        info.accept("开始将补给盒存入末影箱");
        s = S.STORE_BOX; t = 0;
    }

    // ==================== STORE_BOX / TAKE_NEW_BOX ====================

    /**
     * MODE_STORE：存走背包所有匹配盒，并自动取回一个"未满"盒。
     * 存完后：
     *   DONE        -> 直接结束（取回的盒留作下次备用）
     *   FIND_NEW_BOX-> 若背包已有含 XP 的盒则直接 FIND，否则 TAKE_NEW_BOX 取物资最多的盒
     */
    private void sb() {
        if (ecStore == null) {
            ecStore = new EnderChestResupply(EnderChestResupply.MODE_STORE, cfg.boxName())
                    .placeRange(cfg.placeRange())
                    .rotate(true)
                    .logger(this::logInfo);
        }
        if (!ecStore.tick()) return;

        boolean ok = ecStore.isSuccess();
        boolean took = ecStore.tookBox();
        ecStore = null;
        if (ok) info.accept("补给盒已存入末影箱" + (took ? "，并取回一个备用盒" : ""));
        else warn.accept("补给盒存入末影箱失败，继续后续流程");

        PostPickup p = postPickup;
        postPickup = PostPickup.NONE;
        if (p == PostPickup.FIND_NEW_BOX) {
            if (hasBoxWithXp()) {
                info.accept("背包已有含经验瓶的补给盒，直接使用");
                s = S.FIND; t = 0;
            } else {
                info.accept("背包盒无经验瓶，从末影箱取物资最多的盒");
                s = S.TAKE_NEW_BOX; t = 0;
            }
        } else {
            s = S.DONE;
        }
    }

    /** MODE_TAKE：从末影箱取一个物资最多的盒（scoreBox 优先 XP/图腾） */
    private void tnb() {
        if (ecTakeNew == null) {
            ecTakeNew = new EnderChestResupply(EnderChestResupply.MODE_TAKE, cfg.boxName())
                    .placeRange(cfg.placeRange())
                    .rotate(true)
                    .logger(this::logInfo);
        }
        if (!ecTakeNew.tick()) return;

        boolean ok = ecTakeNew.isSuccess();
        ecTakeNew = null;
        if (ok) {
            info.accept("已从末影箱取得补给盒");
            s = S.FIND; t = 0;
            return;
        }
        // 取失败：背包里还有 MODE_STORE 取回的盒就继续用
        if (countBoxByName() > 0) {
            warn.accept("末影箱取盒失败，使用背包现有补给盒");
            s = S.FIND; t = 0;
        } else {
            error.accept("末影箱无可用补给盒，无法继续修复");
            s = S.FAILED;
        }
    }

    private boolean hasBoxWithXp() {
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (isSh(st) && shC(st, Items.EXPERIENCE_BOTTLE) > 0) return true;
        }
        return false;
    }

    /** STORE_BOX 完成后的分流：FIND_NEW_BOX -> 取新盒；DONE/NONE -> 结束 */
    private void proceedAfterBox() {
        PostPickup p = postPickup;
        postPickup = PostPickup.NONE;
        switch (p) {
            case FIND_NEW_BOX -> {
                info.accept("从末影箱取新补给盒");
                s = S.TAKE_NEW_BOX; t = 0;
            }
            case DONE, NONE -> s = S.DONE;
        }
    }

    // ==================== EC_RESUPPLY ====================

    private void ec() {
        if (ecResupply == null) { error.accept("末影箱补给未初始化"); s = S.FAILED; return; }
        if (ecResupply.tick()) {
            boolean ok = ecResupply.isSuccess();
            ecResupply = null;
            if (ok) {
                info.accept("末影箱补给完成，重新找盒");
                s = S.FIND; t = 0;
            } else {
                error.accept("末影箱补给失败");
                s = S.FAILED;
            }
        }
    }

    // ==================== HELPERS ====================

    private boolean isSh(ItemStack st) {
        return st.getItem() instanceof BlockItem bi
                && bi.getBlock() instanceof net.minecraft.block.ShulkerBoxBlock
                && st.getName().getString().contains(cfg.boxName());
    }

    private int shC(ItemStack sh, Item it) {
        var c = sh.get(DataComponentTypes.CONTAINER);
        if (c == null) return 0;
        int n = 0;
        for (ItemStack s : c.iterateNonEmpty()) if (s.getItem() == it) n += s.getCount();
        return n;
    }

    private int shFC(ItemStack sh) {
        var c = sh.get(DataComponentTypes.CONTAINER);
        if (c == null) return 0;
        int n = 0;
        for (ItemStack s : c.iterateNonEmpty()) if (FD.contains(s.getItem())) n += s.getCount();
        return n;
    }

    private int countItem(Item it) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.getItem() == it) n += st.getCount();
        }
        return n;
    }

    private int ci(Item it) { return countItem(it); }

    private int cf() {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (FD.contains(st.getItem())) n += st.getCount();
        }
        return n;
    }

    private boolean hs(Item it) {
        var h = (ShulkerBoxScreenHandler) mc.player.currentScreenHandler;
        for (int i = 0; i < 27; i++) if (h.getSlot(i).getStack().getItem() == it) return true;
        return false;
    }

    private boolean hsf() {
        var h = (ShulkerBoxScreenHandler) mc.player.currentScreenHandler;
        for (int i = 0; i < 27; i++) if (FD.contains(h.getSlot(i).getStack().getItem())) return true;
        return false;
    }

    private void qm(Item it) {
        var h = (ShulkerBoxScreenHandler) mc.player.currentScreenHandler;
        for (int i = 0; i < 27; i++) {
            if (h.getSlot(i).getStack().getItem() == it) {
                mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
                return;
            }
        }
    }

    private void qmf() {
        var h = (ShulkerBoxScreenHandler) mc.player.currentScreenHandler;
        for (int i = 0; i < 27; i++) {
            if (FD.contains(h.getSlot(i).getStack().getItem())) {
                mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
                return;
            }
        }
    }

    private int countBoxByName() {
        int n = 0;
        for (int i = 0; i < 36; i++) if (isSh(mc.player.getInventory().getStack(i))) n++;
        return n;
    }

    // ==================== PLACE HELPERS ====================

    private record Hit(Vec3d hitVec, Direction face) {}

    private Hit bestFace(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        Direction best = Direction.UP;
        double bestDist = Double.MAX_VALUE;
        for (Direction d : Direction.values()) {
            double cx = pos.getX() + 0.5 + d.getVector().getX() * 0.5;
            double cy = pos.getY() + 0.5 + d.getVector().getY() * 0.5;
            double cz = pos.getZ() + 0.5 + d.getVector().getZ() * 0.5;
            double dist = eye.squaredDistanceTo(cx, cy, cz);
            if (dist < bestDist) { bestDist = dist; best = d; }
        }
        Direction f = best;
        return new Hit(new Vec3d(
                pos.getX() + 0.5 + f.getVector().getX() * 0.5,
                pos.getY() + 0.5 + f.getVector().getY() * 0.5,
                pos.getZ() + 0.5 + f.getVector().getZ() * 0.5), f);
    }

    private BlockPos findPlacePos() {
        int r = cfg.placeRange();
        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos best = null;
        double bestDist = 999.0;
        BlockPos.Mutable m = new BlockPos.Mutable();

        for (int x = -r; x <= r; x++) {
            for (int z = -r; z <= r; z++) {
                for (int y = -2; y <= 2; y++) {
                    m.set(playerPos.getX() + x, playerPos.getY() + y, playerPos.getZ() + z);
                    BlockPos below = m.down();
                    BlockState belowState = mc.world.getBlockState(below);
                    if (!mc.world.isAir(m)) continue;
                    if (belowState.isAir()) continue;
                    if (!belowState.isSolidBlock((BlockView) mc.world, below)) continue;
                    if (isClickable(belowState.getBlock())) continue;
                    if (!mc.world.getBlockState(m).isReplaceable()) continue;
                    Box blockBox = new Box(m);
                    if (mc.player.getBoundingBox().intersects(blockBox)) continue;
                    if (!mc.world.getOtherEntities(mc.player, blockBox, e -> e instanceof LivingEntity).isEmpty()) continue;
                    double d = m.toCenterPos().squaredDistanceTo(mc.player.getEyePos());
                    if (d < 1.0) continue;
                    if (d < bestDist) { bestDist = d; best = m.toImmutable(); }
                }
            }
        }
        return best;
    }

    private boolean isClickable(net.minecraft.block.Block b) {
        return b instanceof net.minecraft.block.CraftingTableBlock
                || b instanceof net.minecraft.block.AnvilBlock
                || b instanceof net.minecraft.block.BlockWithEntity
                || b instanceof net.minecraft.block.BedBlock
                || b instanceof net.minecraft.block.FenceGateBlock
                || b instanceof net.minecraft.block.DoorBlock
                || b instanceof net.minecraft.block.NoteBlock
                || b instanceof net.minecraft.block.TrapdoorBlock;
    }
}