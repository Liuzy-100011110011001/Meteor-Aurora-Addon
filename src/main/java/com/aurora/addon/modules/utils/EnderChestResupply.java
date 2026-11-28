package com.aurora.addon.modules.utils;

import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.block.BlockState;
import net.minecraft.block.EnderChestBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;

import java.util.Set;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class EnderChestResupply {

    // ───────── 常量 ─────────
    public static final int MODE_TAKE  = 1;  // 从末影箱取出潜影盒到背包
    public static final int MODE_STORE = 2;  // 把背包里的潜影盒存入末影箱，并存完取一个未满的

    /** 日志回调 */
    public interface Logger { void log(String msg); }

    private static final Set<Item> FOODS = Set.of(
            Items.GOLDEN_CARROT, Items.BREAD, Items.COOKED_PORKCHOP, Items.COOKED_BEEF
    );

    // ───────── 配置 ─────────
    private final int mode;
    private final String boxName;
    private int storePhase = 0;          // 0=存入阶段, 1=取出阶段
    private int storeLoopCount = 0;      // 防止阶段 0 死循环
    private int placeRange = 4;
    private int mineTimeout = 400;
    private boolean rotate = true;
    private Logger logger = m -> {};

    // ───────── 状态 ─────────
    private enum S {
        IDLE, FIND_EC, PLACE_EC, WAIT_EC, OPEN_EC,
        SWAP_BOX, CLOSE_EC, MINE_EC, PICKUP_EC, DONE
    }
    private S s = S.IDLE;
    private int t;
    private int placeRetries;
    private BlockPos ecPos;
    private int preEcCount;
    private boolean success;
    private boolean started;
    private boolean actionDone;
    private boolean tookBox;             // MODE_STORE 阶段 1 是否真的取到了一个盒子
    private int retryTime = 0;  //捡末影箱重试次数

    // ───────── 构造 ─────────
    public EnderChestResupply(int mode, String boxName) {
        if (mode != MODE_TAKE && mode != MODE_STORE)
            throw new IllegalArgumentException("mode must be 1 (take) or 2 (store)");
        this.mode = mode;
        this.boxName = boxName;
    }

    // ───────── 链式配置 ─────────
    public EnderChestResupply placeRange(int r)  { this.placeRange = r;  return this; }
    public EnderChestResupply mineTimeout(int t) { this.mineTimeout = t; return this; }
    public EnderChestResupply rotate(boolean r)  { this.rotate = r;      return this; }
    public EnderChestResupply logger(Logger l)   { this.logger = l;      return this; }

    // ───────── 查询 / 复位 ─────────
    public boolean isSuccess() { return success; }
    public boolean isRunning() { return started && s != S.DONE; }
    public boolean tookBox()   { return tookBox; }

    public void reset() {
        s = S.IDLE; t = 0; placeRetries = 0;
        ecPos = null; preEcCount = 0;
        success = false; started = false; actionDone = false;
        storePhase = 0; storeLoopCount = 0; tookBox = false;
        retryTime = 0;
    }

    /** 每 tick 调一次。返回 true 表示本次任务结束 */
    public boolean tick() {
        if (mc.player == null || mc.world == null) return true;
        if (!started) { started = true; s = S.FIND_EC; t = 0; }

        t++;
        switch (s) {
            case FIND_EC   -> findEc();
            case PLACE_EC  -> placeEc();
            case WAIT_EC   -> waitEc();
            case OPEN_EC   -> openEc();
            case SWAP_BOX  -> swapBox();
            case CLOSE_EC  -> closeEc();
            case MINE_EC   -> mineEc();
            case PICKUP_EC -> pickupEc();
            case DONE      -> { return true; }
            default -> {}
        }
        return s == S.DONE;
    }

    // ───────── FIND_EC ─────────
    private void findEc() {
        int ecSlot = -1;
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.ENDER_CHEST) {
                ecSlot = i; break;
            }
        }
        if (ecSlot < 0) { fail("背包无末影箱"); return; }

        // 注：MODE_STORE 不再强制要求背包有可存盒子，允许纯取出
        int cur = mc.player.getInventory().getSelectedSlot();
        if (cur != 8) {
            mc.player.getInventory().setSelectedSlot(8);
            if (mc.getNetworkHandler() != null) {
                mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(8));
            }
        }
        if (ecSlot != 8) InvUtils.quickSwap().fromId(8).to(ecSlot);
        s = S.PLACE_EC; t = 0;
    }

    // ───────── PLACE_EC ─────────
    private void placeEc() {
        BlockPos pos = findPlacePos();
        if (pos == null) { fail("无合适位置放置末影箱"); return; }
        ecPos = pos;

        BlockPos clickPos = pos.down();
        Vec3d hitVec = new Vec3d(clickPos.getX() + 0.5, clickPos.getY() + 1.0, clickPos.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, clickPos, false);

        Runnable action = () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        if (rotate) Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100, action);
        else action.run();

        placeRetries++;
        s = S.WAIT_EC; t = 0;
    }

    // ───────── WAIT_EC ─────────
    private void waitEc() {
        if (ecPos == null) { fail("末影箱位置丢失"); return; }
        if (mc.world.getBlockState(ecPos).getBlock() instanceof EnderChestBlock) {
            s = S.OPEN_EC; t = 0; return;
        }
        if (t > 10) {
            if (placeRetries >= 5) { fail("末影箱放置失败"); return; }
            log("放置超时，重试(" + placeRetries + ")");
            s = S.PLACE_EC; t = 0;
        }
    }

    // ───────── OPEN_EC ─────────
    private void openEc() {
        if (ecPos == null) { fail("末影箱位置丢失"); return; }

        if (mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h
                && h.getRows() == 3) {
            if (t < 5) return;
            s = S.SWAP_BOX; t = 0; actionDone = false;
            return;
        }
        if (t > 20) { fail("无法打开末影箱"); return; }
        if (t > 1) return;   // 只发一次右键

        HitResult hr = bestFace(ecPos);
        BlockHitResult hit = new BlockHitResult(hr.hitVec, hr.face, ecPos, false);
        Runnable action = () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        if (rotate) Rotations.rotate(Rotations.getYaw(hr.hitVec), Rotations.getPitch(hr.hitVec), 100, action);
        else action.run();
    }

    // ───────── SWAP_BOX ─────────
    private void swapBox() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h)
                || h.getRows() != 3) {
            s = S.CLOSE_EC; t = 0; return;
        }
        if (t < 5) return;
        if (t % 3 != 0) return;

        if (mode == MODE_TAKE) {
            if (actionDone) { s = S.CLOSE_EC; t = 0; return; }
            takeBoxFromEc(h);
        } else {
            storeBoxesAndTakeOne(h);
        }
    }

    /**
     * MODE_STORE：
     *   阶段 0：循环把背包里所有匹配盒子存进末影箱
     *   阶段 1：从末影箱取一个未满盒子（按已用槽数升序）
     */
    private void storeBoxesAndTakeOne(GenericContainerScreenHandler h) {

        // ── 阶段 0：存全部 ──
        if (storePhase == 0) {
            if (storeLoopCount++ > 36) {
                log("存入循环过多，强制进入取出阶段");
                storePhase = 1; t = 0;
                return;
            }
            int boxSlot = findBackpackBoxSlot();
            if (boxSlot < 0) {
                log("背包已无潜影盒，进入取出阶段");
                storePhase = 1; t = 0;
                return;
            }
            if (findEmptyEcSlot(h) < 0) {
                log("末影箱已满，跳过存入阶段");
                storePhase = 1; t = 0;
                return;
            }
            int guiSlot = boxSlot < 9 ? 54 + boxSlot : 27 + (boxSlot - 9);
            mc.interactionManager.clickSlot(h.syncId, guiSlot, 0, SlotActionType.QUICK_MOVE, mc.player);
            return;
        }

        // ── 阶段 1：取一个未满的 ──
        if (actionDone) { s = S.CLOSE_EC; t = 0; return; }

        int slot = findNotFullBoxInEc(h);
        if (slot < 0) {
            log("末影箱内无未满盒子，跳过取出");
            tookBox = false;
            actionDone = true;
            s = S.CLOSE_EC; t = 0;
            return;
        }
        mc.interactionManager.clickSlot(h.syncId, slot, 0, SlotActionType.QUICK_MOVE, mc.player);
        log("已从末影箱取出未满盒子");
        tookBox = true;
        actionDone = true;
        s = S.CLOSE_EC; t = 0;
    }

    private int findEmptyEcSlot(GenericContainerScreenHandler h) {
        for (int i = 0; i < 27; i++)
            if (h.getSlot(i).getStack().isEmpty()) return i;
        return -1;
    }

    private int findNotFullBoxInEc(GenericContainerScreenHandler h) {
        int bestSlot = -1, bestUsed = Integer.MAX_VALUE;
        for (int i = 0; i < 27; i++) {
            ItemStack st = h.getSlot(i).getStack();
            if (!isBox(st)) continue;
            int used = usedSlots(st);
            if (used < 27 && used < bestUsed) { bestUsed = used; bestSlot = i; }
        }
        return bestSlot;
    }

    private int usedSlots(ItemStack sh) {
        var c = sh.get(DataComponentTypes.CONTAINER);
        if (c == null) return 0;
        int n = 0;
        for (ItemStack s : c.iterateNonEmpty()) n++;
        return n;
    }

    private void takeBoxFromEc(GenericContainerScreenHandler h) {
        int bestSlot = -1, bestScore = -1;
        for (int i = 0; i < 27; i++) {
            ItemStack st = h.getSlot(i).getStack();
            if (isBox(st)) {
                int sc = scoreBox(st);
                if (sc > bestScore) { bestScore = sc; bestSlot = i; }
            }
        }
        if (bestSlot < 0) { fail("末影箱内无补给盒"); return; }
        mc.interactionManager.clickSlot(h.syncId, bestSlot, 0, SlotActionType.QUICK_MOVE, mc.player);
        log("已从末影箱取出补给盒");
        actionDone = true;
    }

    // ───────── CLOSE_EC ─────────
    private void closeEc() {
        if (mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h
                && h.getRows() == 3) {
            mc.player.closeHandledScreen();
        }
        if (t < 5) return;
        s = S.MINE_EC; t = 0;
    }

    // ───────── MINE_EC ─────────
    private void mineEc() {
        if (ecPos == null) { succeed(); return; }

        BlockState st = mc.world.getBlockState(ecPos);
        if (st.isAir() || st.isReplaceable()) {
            MineSingleBlock.INSTANCE.stop();
            t = 0; s = S.PICKUP_EC;
            retryTime = 0;
            return;
        }

        if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) {
            mc.player.closeHandledScreen();
            return;
        }

        if (t == 1) {
            MineSingleBlock.targetPos = null;
            MineSingleBlock.INSTANCE.mine(ecPos);
        }

        if (t > mineTimeout) {
            if(retryTime >= 5){
                log("无法挖到末影箱，跳过");
                MineSingleBlock.INSTANCE.stop();
                retryTime = 0;
                succeed();
                return;
            }
            log("挖末影箱超时，重试");
            ++retryTime;
            MineSingleBlock.INSTANCE.stop();
            t = 0;
            return;
        }
    }

    // ───────── PICKUP_EC ─────────
    private void pickupEc() {
        if (t <= 1) {
            preEcCount = countItem(Items.ENDER_CHEST);
            mc.getNetworkHandler().sendChatMessage("#pickup minecraft:ender_chest");
        }
        if (t > 20 && countItem(Items.ENDER_CHEST) > preEcCount) {
            log("已捡回末影箱");
            retryTime = 0;
            mc.getNetworkHandler().sendChatMessage("#stop");
            succeed();
            return;
        }
        if (t > 100) {
            if(retryTime >= 5){
                log("无法捡到末影箱，跳过");
                retryTime = 0;
                mc.getNetworkHandler().sendChatMessage("#stop");
                succeed();
                return;
            }
            ++retryTime;
            log("未捡到末影箱，重发"); t = 0;
        }
    }

    // ───────── 结束 ─────────
    private void succeed() {
        if (ecPos != null) MineSingleBlock.INSTANCE.stop();
        success = true;  s = S.DONE;
    }
    private void fail(String msg) {
        if (ecPos != null) MineSingleBlock.INSTANCE.stop();
        log("失败：" + msg); success = false; s = S.DONE;
    }
    private void log(String msg) { logger.log(msg); }

    // ───────── 工具 ─────────
    private boolean isBox(ItemStack st) {
        return st.getItem() instanceof BlockItem bi
                && bi.getBlock() instanceof ShulkerBoxBlock
                && st.getName().getString().contains(boxName);
    }

    private int findBackpackBoxSlot() {
        for (int i = 0; i < 36; i++)
            if (isBox(mc.player.getInventory().getStack(i))) return i;
        return -1;
    }

    private int scoreBox(ItemStack sh) {
        var c = sh.get(DataComponentTypes.CONTAINER);
        if (c == null) return 0;
        int score = 0;
        for (ItemStack s : c.iterateNonEmpty()) {
            Item it = s.getItem();
            if (it == Items.FIREWORK_ROCKET)        score += s.getCount();
            else if (it == Items.EXPERIENCE_BOTTLE) score += s.getCount();
            else if (it == Items.TOTEM_OF_UNDYING)  score += s.getCount() * 64;
            else if (FOODS.contains(it))            score += s.getCount();
        }
        return score;
    }

    private int countItem(Item it) {
        int n = 0;
        for (int i = 0; i < 36; i++)
            if (mc.player.getInventory().getStack(i).getItem() == it)
                n += mc.player.getInventory().getStack(i).getCount();
        return n;
    }

    // ───────── 放置辅助 ─────────
    private record HitResult(Vec3d hitVec, Direction face) {}

    private HitResult bestFace(BlockPos pos) {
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
        return new HitResult(new Vec3d(
                pos.getX() + 0.5 + f.getVector().getX() * 0.5,
                pos.getY() + 0.5 + f.getVector().getY() * 0.5,
                pos.getZ() + 0.5 + f.getVector().getZ() * 0.5
        ), f);
    }

    private BlockPos findPlacePos() {
        int r = placeRange;
        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos best = null;
        double bestDist = 999.0;
        BlockPos.Mutable m = new BlockPos.Mutable();

        for (int x = -r; x <= r; x++)
            for (int z = -r; z <= r; z++)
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
                    if (!mc.world.getOtherEntities(mc.player, blockBox,
                            e -> e instanceof LivingEntity).isEmpty()) continue;
                    double d = m.toCenterPos().squaredDistanceTo(mc.player.getEyePos());
                    if (d < 1.0) continue;
                    if (d < bestDist) { bestDist = d; best = m.toImmutable(); }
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