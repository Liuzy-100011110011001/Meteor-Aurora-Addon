package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.utils.EnderChestResupply;
import com.aurora.addon.modules.utils.MineSingleBlock;
import com.aurora.addon.modules.elytra.ElytraCollect;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;

public class StowElytra extends Module {
    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    private enum S {
        FIND, PLACE, WAIT_BOX, OPEN, STOW, CLOSE, MINE, PICKUP, DONE,
        EC_TAKE, EC_STORE
    }

    private S s; private int t;
    private int chosenSlot;
    private BlockPos boxPos;
    private int preBoxCount;

    private EnderChestResupply ecResupply;
    private boolean ecTakeAttempted;
    private boolean ecStoreAttempted;

    public StowElytra() { super(Aurora.CATEGORYELYTRA, "stow-elytra", "储存鞘翅到盒子"); }

    @Override public void onActivate() {
        if (mc.player == null) { toggle(); return; }
        s = S.FIND; t = 0; chosenSlot = -1; boxPos = null; preBoxCount = 0;
        ecResupply = null; ecTakeAttempted = false; ecStoreAttempted = false;
    }

    @Override public void onDeactivate() {
        mc.options.useKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        ecResupply = null;
    }

    @EventHandler void tick(TickEvent.Pre e) {
        if (mc.player == null) return;
        t++;
        switch (s) {
            case FIND -> find();
            case PLACE -> place();
            case WAIT_BOX -> waitBox();
            case OPEN -> open();
            case STOW -> stow();
            case CLOSE -> close();
            case MINE -> mine();
            case PICKUP -> pickup();
            case EC_TAKE -> tickEc(true);
            case EC_STORE -> tickEc(false);
            case DONE -> {}
        }
    }

    // ───────── FIND ─────────
    void find() {
        String n = c().stowBoxName();
        int best = -1, bestUsed = Integer.MAX_VALUE;
        boolean any = false, allFull = true;

        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (!isSh(st, n)) continue;
            any = true;
            var c = st.get(DataComponentTypes.CONTAINER);
            int used = 0;
            if (c != null) for (ItemStack s2 : c.iterateNonEmpty()) used++;
            if (used < 27) {
                allFull = false;
                if (used < bestUsed) { bestUsed = used; best = i; }
            }
        }

        // ── 情况 1：没有鞘翅盒子 → 从末影箱取一个
        if (!any) {
            if (ecTakeAttempted) {
                info("无盒子且末影箱已尝试过，退出");
                toggle();
                return;
            }
            ecTakeAttempted = true;
            info("无鞘翅盒子，从末影箱取一个");
            startEc(EnderChestResupply.MODE_TAKE, S.EC_TAKE);
            return;
        }

        // ── 情况 2：所有盒子都满 → 把满盒存进末影箱
        if (allFull || best < 0) {
            if (ecStoreAttempted) {
                error("盒子仍满且末影箱已尝试过，退出");
                toggle();
                return;
            }
            ecStoreAttempted = true;
            info("所有盒子已满，把满盒存入末影箱");
            startEc(EnderChestResupply.MODE_STORE, S.EC_STORE);
            return;
        }

        // ── 正常流程：找到有空位的盒子
        chosenSlot = best;
        c().setSlotAndSync(8);
        if (chosenSlot != 8) {
            InvUtils.quickSwap().fromId(8).to(chosenSlot);
            chosenSlot = 8;
        }
        s = S.PLACE; t = 0; place();
    }

    // ───────── 末影箱调度 ─────────
    private void startEc(int mode, S next) {
        ecResupply = new EnderChestResupply(mode, c().stowBoxName())
                .placeRange(4)
                .rotate(true)
                .logger(this::info);
        s = next; t = 0;
    }

    private void tickEc(boolean wasTake) {
        if (ecResupply == null) { toggle(); return; }
        if (!ecResupply.tick()) return;

        boolean ok   = ecResupply.isSuccess();
        boolean took = ecResupply.tookBox();   // ← 必须在置 null 前读
        ecResupply = null;

        if (!ok) {
            error("末影箱操作失败，退出");
            toggle();
            return;
        }

        if (wasTake) {
            // EC_TAKE：取到盒子 → 回 FIND 继续装鞘翅
            info("已从末影箱取出盒子，重新查找");
            s = S.FIND; t = 0;
        } else {
            // EC_STORE：看有没有取到未满盒子
            if (took) {
                info("满盒已存入末影箱并取回未满盒子，继续装鞘翅");
                ecStoreAttempted = false;   // 允许下次盒子满时再存
                s = S.FIND; t = 0;
            } else {
                error("满盒已存入末影箱，但末影箱内无未满盒子，退出");
                toggle();
            }
        }
    }

    // ───────── PLACE ─────────
    void place() {
        BlockPos pos = findPlacePos();
        if (pos == null) { toggle(); return; }
        boxPos = pos;
        BlockPos clickPos = pos.down();
        Vec3d hitVec = new Vec3d(clickPos.getX() + 0.5, clickPos.getY() + 1.0, clickPos.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, clickPos, false);

        Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100, () -> {
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        });

        s = S.WAIT_BOX; t = 0;
    }

    // ───────── WAIT_BOX ─────────
    void waitBox() {
        if (boxPos == null) {
            error("boxPos 丢失，重新查找");
            s = S.FIND; t = 0;
            return;
        }
        if (mc.world.getBlockState(boxPos).getBlock() instanceof net.minecraft.block.ShulkerBoxBlock) {
            s = S.OPEN; t = 0; open(); return;
        }
        if (t > 40) {
            error("放置后盒子未出现，重新查找");
            boxPos = null;
            s = S.FIND; t = 0;
        }
    }

    // ───────── OPEN ─────────
    void open() {
        if (boxPos == null || !(mc.world.getBlockState(boxPos).getBlock() instanceof net.minecraft.block.ShulkerBoxBlock)) {
            boxPos = null;
            s = S.FIND; t = 0;
            return;
        }
        if (mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler) {
            if (t < 10) return;
            s = S.STOW; t = 0; return;
        }
        if (t > 20) {
            if (mc.player.currentScreenHandler != mc.player.playerScreenHandler) {
                mc.player.closeHandledScreen();
            }
            error("打开盒子超时，重试");
            s = S.OPEN; t = 0;
            return;
        }

        Vec3d hitVec = new Vec3d(boxPos.getX() + 0.5, boxPos.getY() + 0.5, boxPos.getZ() + 0.5);
        Direction face = bestFace(boxPos);
        BlockHitResult hit = new BlockHitResult(hitVec, face, boxPos, false);

        Rotations.rotate(Rotations.getYaw(hitVec), Rotations.getPitch(hitVec), 100, () -> {
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        });
    }

    // ───────── STOW ─────────
    void stow() {
        var h = (ShulkerBoxScreenHandler) mc.player.currentScreenHandler;
        if (t % 3 != 0) return;
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (st.getItem() != Items.ELYTRA) continue;
            if (st.hasEnchantments()) continue;
            if (st.contains(DataComponentTypes.CUSTOM_NAME)) continue;
            int guiSlot = i < 9 ? 54 + i : 27 + (i - 9);
            mc.interactionManager.clickSlot(h.syncId, guiSlot, 0, SlotActionType.QUICK_MOVE, mc.player);
            return;
        }
        mc.player.closeHandledScreen();
        s = S.CLOSE; t = 0;
    }

    // ───────── CLOSE ─────────
    void close() {
        if (t < 5) return;
        c().setSlotAndSync(1);
        s = S.MINE; t = 0; mine();
    }

    // ───────── MINE ─────────
    void mine() {
        if (boxPos == null) { s = S.PICKUP; t = 0; pickup(); return; }
        if (mc.world.isAir(boxPos) || mc.world.getBlockState(boxPos).isReplaceable()) {
            info("盒子已挖掉，寻路捡起");
            s = S.PICKUP; t = 0; pickup(); return;
        }
        if (t == 1) {
            MineSingleBlock.targetPos = null;
            MineSingleBlock.INSTANCE.mine(boxPos);
        }
        if (t > 200) {
            error("挖盒超时，跳过");
            s = S.PICKUP; t = 0; pickup();
        }
    }

    // ───────── PICKUP ─────────
    void pickup() {
        if (t == 0) {
            preBoxCount = countBoxByName();
            mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
        }
        if (t > 20 && countBoxByName() > preBoxCount) {
            info("确认捡到盒子(原" + preBoxCount + "→现" + countBoxByName() + ")");
            mc.getNetworkHandler().sendChatMessage("#stop");
            toggle();
            Run r = Modules.get().get(Run.class);
            if (r != null && !r.isActive()) r.toggle();
            return;
        }
        if (t > 100) {
            error("5秒未捡到，重发拾取");
            preBoxCount = countBoxByName();
            mc.getNetworkHandler().sendChatMessage("#pickup minecraft:shulker_box");
            t = 0;
        }
    }

    // ───────── HELPERS ─────────
    int countBoxByName() {
        int n = 0;
        String target = c().stowBoxName();
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.getItem() instanceof BlockItem bi
                    && bi.getBlock() instanceof net.minecraft.block.ShulkerBoxBlock
                    && s.getName().getString().contains(target)) n++;
        }
        return n;
    }

    boolean isSh(ItemStack s, String n) {
        return s.getItem() instanceof BlockItem bi
                && bi.getBlock() instanceof net.minecraft.block.ShulkerBoxBlock
                && s.getName().getString().contains(n);
    }

    void playSound(String name) {
        try {
            mc.player.playSound(net.minecraft.sound.SoundEvent.of(Identifier.of("autoelytra", name)), 1f, 1f);
        } catch (Exception ignored) {}
    }

    BlockPos findPlacePos() {
        int r = 4;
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
                    BlockState selfState = mc.world.getBlockState(m);
                    if (!selfState.isReplaceable()) continue;
                    Box blockBox = new Box(m);
                    if (mc.player.getBoundingBox().intersects(blockBox)) continue;
                    if (!mc.world.getOtherEntities(mc.player, blockBox,
                            e -> e instanceof LivingEntity).isEmpty()) continue;
                    double d = m.toCenterPos().squaredDistanceTo(mc.player.getEyePos());
                    if (d < 1.0) continue;
                    if (d < bestDist) { bestDist = d; best = m.toImmutable(); }
                }
            }
        }
        return best;
    }

    boolean isClickable(net.minecraft.block.Block b) {
        return b instanceof net.minecraft.block.CraftingTableBlock
                || b instanceof net.minecraft.block.AnvilBlock
                || b instanceof net.minecraft.block.BlockWithEntity
                || b instanceof net.minecraft.block.BedBlock
                || b instanceof net.minecraft.block.FenceGateBlock
                || b instanceof net.minecraft.block.DoorBlock
                || b instanceof net.minecraft.block.NoteBlock
                || b instanceof net.minecraft.block.TrapdoorBlock;
    }

    Direction bestFace(BlockPos pos) {
        Vec3d eye = mc.player.getEyePos();
        Direction best = Direction.UP;
        double bestD = Double.MAX_VALUE;
        for (Direction d : Direction.values()) {
            double cx = pos.getX() + 0.5 + d.getVector().getX() * 0.5;
            double cy = pos.getY() + 0.5 + d.getVector().getY() * 0.5;
            double cz = pos.getZ() + 0.5 + d.getVector().getZ() * 0.5;
            double dist = eye.squaredDistanceTo(cx, cy, cz);
            if (dist < bestD) { bestD = dist; best = d; }
        }
        return best;
    }

    private void info(String msg) {
        if (c() == null) return;
        c().info("[储存鞘翅]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[储存鞘翅]"+msg);
    }
}