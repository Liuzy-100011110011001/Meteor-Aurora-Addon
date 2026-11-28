package com.aurora.addon.modules.production.autoassemblebox;

import com.aurora.addon.modules.production.AutoAssembleBox;
import com.aurora.addon.modules.utils.WalkToPlace;
import meteordevelopment.meteorclient.events.game.OpenScreenEvent;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.utils.player.Rotations;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.SignEditScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.SignItem;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

public class BuildPlatform {
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final AutoAssembleBox module;
    private final Setting<List<Block>> targetBlocks;
    private final WalkToPlace walkToPlace = new WalkToPlace();

    // 硬编码的物品需求数量
    private static final int REQ_BLOCKS = 54;
    private static final int REQ_SIGNS  = 29;
    private static final int REQ_CHESTS = 2;

    // 状态机
    private enum InitState { IDLE, MOVING, PLACING, RETURNING, FINAL_SETUP, DONE }
    private enum PlaceStep { BLOCK_LOW, BLOCK_HIGH, SIGN_PLACE, SIGN_REQUEST_AUTH, WAIT_AUTH, DONE }
    private enum FinalStep {
        CHEST_NORTH, CHEST_SOUTH,
        SIGN_NORTH_SNEAK, SIGN_NORTH_PLACE, SIGN_NORTH_AUTH, SIGN_NORTH_UNSNEAK,
        SIGN_SOUTH_SNEAK, SIGN_SOUTH_PLACE, SIGN_SOUTH_AUTH, SIGN_SOUTH_UNSNEAK,
        DONE
    }

    private InitState  initState  = InitState.IDLE;
    private PlaceStep  placeStep  = PlaceStep.DONE;
    private FinalStep  finalStep  = FinalStep.DONE;

    private List<KitSite> kitSites;
    private int currentSiteIndex = 0;
    private int stepTimer        = 0;
    private int authTimeout      = 0;

    private boolean running = false;

    private String[] pendingSignText;
    private BlockPos pendingSignPos;
    private BlockPos origin;

    private static class KitSite {
        final BlockPos walkPos;
        final BlockPos placePos;
        final Direction signFace;
        KitSite(BlockPos walkPos, BlockPos placePos, Direction signFace) {
            this.walkPos  = walkPos;
            this.placePos = placePos;
            this.signFace = signFace;
        }
    }

    public BuildPlatform(AutoAssembleBox module, Setting<List<Block>> targetBlocks) {
        this.module = module;
        this.targetBlocks = targetBlocks;
    }

    public void start() {
        if (mc.player == null || mc.world == null) return;
        if (running) {
            module.warning("正在运行中，请勿重复点击。");
            return;
        }
        if (!checkInventory()) return;
        if (!checkFlatGround()) {
            module.warning("当前 12×12 区域不是平坦地面，请更换位置后再试。");
            return;
        }
        module.info("预处理通过 — 物品充足 + 地形平坦，开始搭建 27 个 Slot...");
        running = true;
        initState = InitState.IDLE;
    }

    public void stop() {
        running = false;
        initState = InitState.IDLE;
        placeStep = PlaceStep.DONE;
        finalStep = FinalStep.DONE;
        kitSites = null;
        currentSiteIndex = 0;
        stepTimer = 0;
        authTimeout = 0;
        pendingSignText = null;
        pendingSignPos = null;
        origin = null;
        walkToPlace.stop();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
    }

    public boolean isRunning() {
        return running;
    }

    public void tick() {
        if (!running || mc.player == null || mc.world == null) return;

        if (initState == InitState.IDLE) { buildSites(); return; }

        switch (initState) {
            case MOVING    -> tickMoving();
            case PLACING   -> tickPlacing();
            case RETURNING -> tickReturning();
            case FINAL_SETUP -> tickFinalSetup();
            default -> { }
        }
    }

    public void onOpenScreen(OpenScreenEvent event) {
        if (!running) return;
        if (!(event.screen instanceof SignEditScreen)) return;
        if (pendingSignPos == null || pendingSignText == null) return;

        mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(
                pendingSignPos,
                true,
                pendingSignText[0], pendingSignText[1],
                pendingSignText[2], pendingSignText[3]
        ));

        event.cancel();

        pendingSignPos = null;
        pendingSignText = null;

        if (initState == InitState.PLACING) {
            placeStep = PlaceStep.DONE;
        } else if (initState == InitState.FINAL_SETUP) {
            if (finalStep == FinalStep.SIGN_NORTH_AUTH) {
                finalStep = FinalStep.SIGN_NORTH_UNSNEAK;
            } else if (finalStep == FinalStep.SIGN_SOUTH_AUTH) {
                finalStep = FinalStep.SIGN_SOUTH_UNSNEAK;
            }
        }
        stepTimer = 3;
    }

    // ==================== 预处理检查 ====================
    private boolean checkInventory() {
        if (mc.player == null) return false;
        int blockCount = countItems(s -> matchTargetBlock(s.getItem()));
        int signCount  = countItems(s -> s.getItem() instanceof SignItem);
        int chestCount = countItems(s -> s.getItem() == Blocks.CHEST.asItem()
                || s.getItem() == Blocks.TRAPPED_CHEST.asItem());
        boolean ok = true;

        if (blockCount < REQ_BLOCKS) { module.warning("指定方块不足: %d / %d", blockCount, REQ_BLOCKS); ok = false; }
        if (signCount  < REQ_SIGNS)  { module.warning("告示牌不足: %d / %d", signCount, REQ_SIGNS);   ok = false; }
        if (chestCount < REQ_CHESTS) { module.warning("箱子不足: %d / %d", chestCount, REQ_CHESTS);     ok = false; }

        if (!ok) { module.error("背包物品不足，无法开始。"); return false; }
        module.info("背包检测通过 — 方块: %d, 告示牌: %d, 箱子: %d", blockCount, signCount, chestCount);
        return true;
    }

    private boolean matchTargetBlock(Item item) {
        for (Block b : targetBlocks.get()) if (item == b.asItem()) return true;
        return false;
    }

    private int countItems(Predicate<ItemStack> predicate) {
        int count = 0;
        var inv = mc.player.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack s = inv.getStack(i);
            if (!s.isEmpty() && predicate.test(s)) count += s.getCount();
        }
        ItemStack off = mc.player.getOffHandStack();
        if (!off.isEmpty() && predicate.test(off)) count += off.getCount();
        return count;
    }

    private boolean checkFlatGround() {
        BlockPos p = mc.player.getBlockPos();
        int r = 6;
        if (!isSolidGround(p.down())) return false;
        for (int dx = -r; dx < r; dx++) {
            for (int dz = -r; dz < r; dz++) {
                BlockPos g = p.add(dx, -1, dz);
                BlockPos s = p.add(dx,  0, dz);
                if (!mc.world.isChunkLoaded(g.getX() >> 4, g.getZ() >> 4)) return false;
                if (!isSolidGround(g)) return false;
                if (dx == 0 && dz == 0) continue;
                if (isSolidGround(s)) return false;
            }
        }
        return true;
    }

    private boolean isSolidGround(BlockPos pos) {
        return mc.world.getBlockState(pos).isSolidBlock(mc.world, pos);
    }

    // ==================== 状态机逻辑 ====================
    private void buildSites() {
        origin = mc.player.getBlockPos();
        kitSites = new ArrayList<>();

        for (int x = 4; x >= -4; x--)
            kitSites.add(new KitSite(origin.add(x, 0, 4), origin.add(x, 0, 6), Direction.NORTH));
        for (int z = 4; z >= -4; z--)
            kitSites.add(new KitSite(origin.add(-4, 0, z), origin.add(-6, 0, z), Direction.EAST));
        for (int x = -4; x <= 4; x++)
            kitSites.add(new KitSite(origin.add(x, 0, -4), origin.add(x, 0, -6), Direction.SOUTH));

        currentSiteIndex = 0;
        initState = InitState.MOVING;
        goToCurrentSite();
    }

    private void goToCurrentSite() {
        if (currentSiteIndex >= kitSites.size()) {
            module.info("所有 Slot 搭建完成，返回中心点布置箱子...");
            walkToPlace.setTarget(origin);
            initState = InitState.RETURNING;
            return;
        }
        walkToPlace.setTarget(kitSites.get(currentSiteIndex).walkPos);
    }

    private void tickMoving() {
        walkToPlace.tick();
        if (walkToPlace.isFinished()) {
            initState = InitState.PLACING;
            placeStep = PlaceStep.BLOCK_LOW;
            stepTimer = 2;
        }
    }

    private void tickReturning() {
        walkToPlace.tick();
        if (walkToPlace.isFinished()) {
            initState = InitState.FINAL_SETUP;
            finalStep = FinalStep.CHEST_NORTH;
            stepTimer = 2;
        }
    }

    private void tickPlacing() {
        if (stepTimer > 0) { stepTimer--; return; }

        if (placeStep == PlaceStep.WAIT_AUTH) {
            authTimeout--;
            if (authTimeout <= 0) {
                module.warning("等待告示牌授权超时，强制发送文本包...");
                forceSendSignText();
                placeStep = PlaceStep.DONE;
                stepTimer = 3;
            }
            return;
        }

        KitSite site = kitSites.get(currentSiteIndex);
        switch (placeStep) {
            case BLOCK_LOW         -> doPlaceLow(site);
            case BLOCK_HIGH        -> doPlaceHigh(site);
            case SIGN_PLACE        -> doPlaceSign(site);
            case SIGN_REQUEST_AUTH -> doSignRequestAuth();
            case DONE              -> doSiteComplete();
        }
    }

    private void tickFinalSetup() {
        if (stepTimer > 0) { stepTimer--; return; }

        if (finalStep == FinalStep.SIGN_NORTH_AUTH || finalStep == FinalStep.SIGN_SOUTH_AUTH) {
            authTimeout--;
            if (authTimeout <= 0) {
                module.warning("最终告示牌授权超时，强制发包...");
                forceSendSignText();
                if (finalStep == FinalStep.SIGN_NORTH_AUTH) finalStep = FinalStep.SIGN_NORTH_UNSNEAK;
                else finalStep = FinalStep.SIGN_SOUTH_UNSNEAK;
                stepTimer = 3;
            }
            return;
        }

        BlockPos chestN = origin.add(0, 0, -1);
        BlockPos chestS = origin.add(0, 0, 1);

        switch (finalStep) {
            case CHEST_NORTH:
                if (selectChest()) placeBlockAt(origin.add(0, -1, -1), Direction.UP);
                finalStep = FinalStep.CHEST_SOUTH;
                stepTimer = 3;
                break;
            case CHEST_SOUTH:
                if (selectChest()) placeBlockAt(origin.add(0, -1, 1), Direction.UP);
                finalStep = FinalStep.SIGN_NORTH_SNEAK;
                stepTimer = 3;
                break;

            case SIGN_NORTH_SNEAK:
                mc.options.sneakKey.setPressed(true);
                finalStep = FinalStep.SIGN_NORTH_PLACE;
                stepTimer = 3;
                break;
            case SIGN_NORTH_PLACE:
                if (selectSign()) {
                    pendingSignPos = chestN.up();
                    pendingSignText = new String[]{"空盒放置", "", "", ""};
                    placeBlockAt(chestN, Direction.UP);
                }
                finalStep = FinalStep.SIGN_NORTH_AUTH;
                stepTimer = 3;
                break;
            case SIGN_NORTH_AUTH:
                doFinalSignRequestAuth(chestN.up());
                break;
            case SIGN_NORTH_UNSNEAK:
                mc.options.sneakKey.setPressed(false);
                finalStep = FinalStep.SIGN_SOUTH_SNEAK;
                stepTimer = 3;
                break;

            case SIGN_SOUTH_SNEAK:
                mc.options.sneakKey.setPressed(true);
                finalStep = FinalStep.SIGN_SOUTH_PLACE;
                stepTimer = 3;
                break;
            case SIGN_SOUTH_PLACE:
                if (selectSign()) {
                    pendingSignPos = chestS.up();
                    pendingSignText = new String[]{"kit输出", "", "", ""};
                    placeBlockAt(chestS, Direction.UP);
                }
                finalStep = FinalStep.SIGN_SOUTH_AUTH;
                stepTimer = 3;
                break;
            case SIGN_SOUTH_AUTH:
                doFinalSignRequestAuth(chestS.up());
                break;
            case SIGN_SOUTH_UNSNEAK:
                mc.options.sneakKey.setPressed(false);
                finalStep = FinalStep.DONE;
                stepTimer = 3;
                break;

            case DONE:
                finishAll();
                break;
        }
    }

    private void doPlaceLow(KitSite site) {
        if (!selectTargetBlock()) { failAndStop("缺少方块"); return; }
        placeBlockAt(site.placePos.down(), Direction.UP);
        placeStep = PlaceStep.BLOCK_HIGH;
        stepTimer = 3;
    }

    private void doPlaceHigh(KitSite site) {
        if (!selectTargetBlock()) { failAndStop("缺少方块"); return; }
        placeBlockAt(site.placePos, Direction.UP);
        placeStep = PlaceStep.SIGN_PLACE;
        stepTimer = 3;
    }

    private void doPlaceSign(KitSite site) {
        if (!selectSign()) { failAndStop("缺少告示牌"); return; }

        BlockPos clicked = site.placePos;
        placeBlockAt(clicked, site.signFace);

        pendingSignPos = clicked.offset(site.signFace);
        pendingSignText = new String[]{
                "Slot " + (currentSiteIndex + 1),
                "潜影盒放置于上方方块",
                "",
                ""
        };

        placeStep = PlaceStep.SIGN_REQUEST_AUTH;
        stepTimer = 3;
    }

    private void doSignRequestAuth() {
        if (pendingSignPos == null || mc.interactionManager == null) {
            failAndStop("授权阶段状态异常");
            return;
        }

        Vec3d hitVec = Vec3d.ofCenter(pendingSignPos);
        float yaw = (float) Rotations.getYaw(hitVec);
        float pitch = (float) Rotations.getPitch(hitVec);

        Rotations.rotate(yaw, pitch, 50, () -> {
            if (mc.interactionManager != null && mc.player != null) {
                BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, pendingSignPos, false);
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            }
        });

        placeStep = PlaceStep.WAIT_AUTH;
        authTimeout = 20;
    }

    private void doFinalSignRequestAuth(BlockPos signPos) {
        Vec3d hitVec = Vec3d.ofCenter(signPos);
        float yaw = (float) Rotations.getYaw(hitVec);
        float pitch = (float) Rotations.getPitch(hitVec);

        Rotations.rotate(yaw, pitch, 50, () -> {
            if (mc.interactionManager != null && mc.player != null) {
                BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, signPos, false);
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            }
        });

        authTimeout = 20;
    }

    private void forceSendSignText() {
        if (pendingSignPos != null && pendingSignText != null) {
            mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(
                    pendingSignPos,
                    true,
                    pendingSignText[0], pendingSignText[1],
                    pendingSignText[2], pendingSignText[3]
            ));
        }
        pendingSignPos = null;
        pendingSignText = null;
    }

    private void doSiteComplete() {
        module.info("Slot %d/%d 完成", currentSiteIndex + 1, kitSites.size());
        currentSiteIndex++;
        if (currentSiteIndex >= kitSites.size()) {
            goToCurrentSite();
        } else {
            initState = InitState.MOVING;
            placeStep = PlaceStep.DONE;
            goToCurrentSite();
        }
    }

    private void finishAll() {
        module.info("全部 %d 个 Slot 以及输出/输入箱布置完成！", kitSites.size());
        running = false;
        initState = InitState.DONE;
        kitSites = null;
        pendingSignText = null;
        pendingSignPos = null;
        walkToPlace.stop();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
    }

    private void failAndStop(String reason) {
        module.warning("停止: %s", reason);
        running = false;
        initState = InitState.DONE;
        kitSites = null;
        pendingSignText = null;
        pendingSignPos = null;
        walkToPlace.stop();
        if (mc.options != null) mc.options.sneakKey.setPressed(false);
    }

    // ==================== 原版交互模拟 ====================
    private void placeBlockAt(BlockPos clickedPos, Direction face) {
        if (mc.player == null || mc.interactionManager == null) return;

        Vec3d hitVec = new Vec3d(
                clickedPos.getX() + 0.5 + face.getOffsetX() * 0.5,
                clickedPos.getY() + 0.5 + face.getOffsetY() * 0.5,
                clickedPos.getZ() + 0.5 + face.getOffsetZ() * 0.5
        );

        float yaw   = (float) Rotations.getYaw(hitVec);
        float pitch = (float) Rotations.getPitch(hitVec);

        Rotations.rotate(yaw, pitch, 50, () -> {
            if (mc.player != null && mc.interactionManager != null) {
                BlockHitResult hit = new BlockHitResult(hitVec, face, clickedPos, false);
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
                mc.player.swingHand(Hand.MAIN_HAND);
            }
        });
    }

    // ==================== 物品选择 ====================
    private boolean selectTargetBlock() {
        return ensureHotbar(stack -> {
            if (stack.isEmpty()) return false;
            for (Block b : targetBlocks.get()) if (stack.getItem() == b.asItem()) return true;
            return false;
        });
    }

    private boolean selectSign() {
        return ensureHotbar(stack -> !stack.isEmpty() && stack.getItem() instanceof SignItem);
    }

    private boolean selectChest() {
        return ensureHotbar(stack -> !stack.isEmpty() && (stack.getItem() == Blocks.CHEST.asItem() || stack.getItem() == Blocks.TRAPPED_CHEST.asItem()));
    }

    private boolean ensureHotbar(Predicate<ItemStack> predicate) {
        if (mc.player == null || mc.interactionManager == null) return false;
        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) {
            if (predicate.test(inv.getStack(i))) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < 36; i++) {
            if (predicate.test(inv.getStack(i))) {
                mc.interactionManager.clickSlot(
                        mc.player.playerScreenHandler.syncId,
                        i, 0, SlotActionType.SWAP, mc.player);
                inv.setSelectedSlot(0);
                return true;
            }
        }
        return false;
    }
}