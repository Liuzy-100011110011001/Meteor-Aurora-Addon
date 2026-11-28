package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.utils.MineSingleBlock;
import meteordevelopment.meteorclient.events.game.OpenScreenEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.client.gui.screen.ingame.SignEditScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.SignItem;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSignC2SPacket;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.screen.MerchantScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.village.TradeOffer;
import net.minecraft.village.VillagerData;

import java.util.*;
import java.util.function.Predicate;

public class AutoRefreshEnchantmentBook extends Module {

    private enum State {
        IDLE,
        PATHING,
        PLACING,
        WAITING_LECTERN,
        WAITING_PROFESSION,
        OPENING_TRADE,
        CHECKING,
        REMOVING,
        WAITING_NO_PROFESSION,
        PLACING_SIGN,
        WAITING_SIGN_AUTH
    }

    private static final double ARRIVE_DIST_SQ = 0.25;
    private static final int PLACING_TIMEOUT_TICKS = 100;
    private static final int PLACING_RETRY_INTERVAL = 20;

    public static class MarkedSpot {
        public final BlockPos magmaPos;
        public final BlockPos pathPos;
        public final BlockPos lecternPos;

        public MarkedSpot(BlockPos magmaPos, BlockPos pathPos) {
            this.magmaPos = magmaPos;
            this.pathPos = pathPos;
            this.lecternPos = magmaPos.up();
        }
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTrade = settings.createGroup("交易设置");

    private final Setting<Integer> range = sgGeneral.add(new IntSetting.Builder()
            .name("扫描半径")
            .defaultValue(128).min(16).sliderRange(16, 512).build()
    );
    private final Setting<SettingColor> sideColor = sgGeneral.add(new ColorSetting.Builder()
            .name("侧面颜色").defaultValue(new SettingColor(255, 50, 50, 40)).build()
    );
    private final Setting<SettingColor> lineColor = sgGeneral.add(new ColorSetting.Builder()
            .name("边框颜色").defaultValue(new SettingColor(255, 50, 50, 255)).build()
    );
    private final Setting<ShapeMode> shapeMode = sgGeneral.add(new EnumSetting.Builder<ShapeMode>()
            .name("绘制模式").defaultValue(ShapeMode.Both).build()
    );

    private final Setting<Set<RegistryKey<Enchantment>>> targetEnchants = sgTrade.add(
            new EnchantmentListSetting.Builder()
                    .name("目标附魔书")
                    .description("要刷取的附魔书列表（多选）。刷到后会自动从此列表移除。")
                    .defaultValue(new HashSet<>())
                    .build()
    );
    private final Setting<Boolean> placeSign = sgTrade.add(new BoolSetting.Builder()
            .name("放置告示牌")
            .description("刷到目标附魔书后，在岩浆块上方3格支撑方块朝玩家一面放置告示牌，文本为附魔名称。")
            .defaultValue(true).build()
    );
    private final Setting<Integer> emeraldLimit = sgTrade.add(new IntSetting.Builder()
            .name("绿宝石交易上限").defaultValue(32).min(1).sliderRange(1, 64).build()
    );

    private final List<MarkedSpot> markedSpots = new ArrayList<>();

    private State state = State.IDLE;
    private MarkedSpot currentTarget;
    private VillagerEntity trackedVillager;

    private boolean pendingScan = false;
    private int placingTicks = 0;
    private int tradeTicks = 0;

    private String matchedEnchantName;
    private BlockPos pendingSignPos;
    private String[] pendingSignText;
    private int authTimeout;

    public AutoRefreshEnchantmentBook() {
        super(Aurora.CATEGORYPRODUCTION, "自动刷附魔书", "刷取附魔书，需要村民前方脚下方块为岩浆块");
    }

    @Override
    public void onActivate() {
        markedSpots.clear();
        resetState();
        matchedEnchantName = null;
        pendingSignPos = null;
        pendingSignText = null;

        if (targetEnchants.get().isEmpty()) {
            warning("尚未选择任何目标附魔书！");
        }

        if (mc.player != null && mc.world != null) scanVisible();
        else pendingScan = true;
    }

    @Override
    public void onDeactivate() {
        markedSpots.clear();
        sendBaritoneStop();
        MineSingleBlock.INSTANCE.stop();
        pendingSignPos = null;
        pendingSignText = null;
        matchedEnchantName = null;
        resetState();
    }

    @EventHandler
    private void onOpenScreen(OpenScreenEvent event) {
        if (!(event.screen instanceof SignEditScreen)) return;
        if (pendingSignPos == null || pendingSignText == null) return;
        if (mc.player == null || mc.player.networkHandler == null) return;

        mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(
                pendingSignPos, true,
                pendingSignText[0], pendingSignText[1],
                pendingSignText[2], pendingSignText[3]
        ));
        event.cancel();
        pendingSignPos = null;
        pendingSignText = null;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        if (pendingScan) { pendingScan = false; scanVisible(); return; }

        switch (state) {
            case IDLE -> handleIdle();
            case PATHING -> handlePathing();
            case PLACING -> handlePlacing();
            case WAITING_LECTERN -> handleWaitingLectern();
            case WAITING_PROFESSION -> handleWaitingProfession();
            case OPENING_TRADE -> handleOpeningTrade();
            case CHECKING -> handleChecking();
            case REMOVING -> handleRemoving();
            case WAITING_NO_PROFESSION -> handleWaitingNoProfession();
            case PLACING_SIGN -> handlePlacingSign();
            case WAITING_SIGN_AUTH -> handleWaitingSignAuth();
        }
    }

    private void handleIdle() {
        if (targetEnchants.get().isEmpty()) {
            info("所有目标附魔书已刷到，模块结束。");
            toggle();
            return;
        }
        if (markedSpots.isEmpty()) return;
        currentTarget = markedSpots.removeFirst();

        if (!hasLecternInInventory()) {
            error("物品栏中没有讲台，模块已关闭。");
            toggle();
            return;
        }

        trackedVillager = findJoblessVillagerNear(currentTarget.magmaPos);
        if (trackedVillager == null) {
            warning("目标点附近无无职业村民，跳过。");
            currentTarget = null;
            return;
        }

        sendBaritoneGoto(currentTarget.pathPos);
        state = State.PATHING;
    }

    private void handlePathing() {
        if (currentTarget == null) { state = State.IDLE; return; }
        BlockPos target = currentTarget.pathPos;

        double dx = mc.player.getX() - (target.getX() + 0.5);
        double dz = mc.player.getZ() - (target.getZ() + 0.5);
        if (dx * dx + dz * dz > ARRIVE_DIST_SQ) return;

        sendBaritoneStop();
        placingTicks = 0;
        state = State.PLACING;
    }

    private void handlePlacing() {
        if (currentTarget == null) { state = State.IDLE; return; }
        if (!requestPlaceLectern(currentTarget.lecternPos)) {
            warning("无法发起放置讲台，跳过该点。");
            currentTarget = null;
            state = State.IDLE;
            return;
        }
        placingTicks = 0;
        state = State.WAITING_LECTERN;
    }

    private void handleWaitingLectern() {
        if (currentTarget == null) { state = State.IDLE; return; }

        if (mc.world.getBlockState(currentTarget.lecternPos).isOf(Blocks.LECTERN)) {
            state = State.WAITING_PROFESSION;
            return;
        }

        placingTicks++;
        if (placingTicks > PLACING_TIMEOUT_TICKS) {
            warning("放置讲台超时，跳过该点。");
            currentTarget = null;
            state = State.IDLE;
            return;
        }
        if (placingTicks % PLACING_RETRY_INTERVAL == 0) {
            requestPlaceLectern(currentTarget.lecternPos);
        }
    }

    private void handleWaitingProfession() {
        if (trackedVillager == null || !trackedVillager.isAlive()) {
            warning("村民已消失，跳过该点。");
            currentTarget = null;
            state = State.IDLE;
            return;
        }
        if (isJoblessVillager(trackedVillager)) return;
        tradeTicks = 0;
        state = State.OPENING_TRADE;
    }

    private void handleOpeningTrade() {
        if (trackedVillager == null || !trackedVillager.isAlive()) {
            currentTarget = null;
            state = State.IDLE;
            return;
        }

        if (mc.player.currentScreenHandler instanceof MerchantScreenHandler) {
            state = State.CHECKING;
            return;
        }

        if (mc.player.squaredDistanceTo(trackedVillager) > 16.0) {
            sendBaritoneGoto(currentTarget.pathPos);
            state = State.PATHING;
            return;
        }

        tradeTicks++;

        Vec3d center = trackedVillager.getBoundingBox().getCenter();
        mc.player.setYaw((float) Rotations.getYaw(center));
        mc.player.setPitch((float) Rotations.getPitch(center));

        if (tradeTicks >= 2 && tradeTicks % 15 == 2) {
            sendInteractAtAndInteract(trackedVillager, center);
        }
    }

    private void sendInteractAtAndInteract(VillagerEntity villager, Vec3d interactPos) {
        if (mc.player == null || mc.player.networkHandler == null) return;

        boolean sneaking = mc.player.isSneaking();

        PlayerInteractEntityC2SPacket interactAt = PlayerInteractEntityC2SPacket.interactAt(
                villager, sneaking, Hand.MAIN_HAND, interactPos
        );
        mc.player.networkHandler.sendPacket(interactAt);

        mc.player.swingHand(Hand.MAIN_HAND);
        mc.interactionManager.interactEntity(mc.player, villager, Hand.MAIN_HAND);
    }

    private void handleChecking() {
        if (!(mc.player.currentScreenHandler instanceof MerchantScreenHandler handler)) return;

        RegistryKey<Enchantment> matchedKey = null;
        String matchedName = null;
        StringBuilder log = new StringBuilder("村民售卖物品:\n");

        for (TradeOffer offer : handler.getRecipes()) {
            ItemStack sell = offer.getSellItem();
            log.append("  - ").append(sell.getName().getString()).append("\n");

            RegistryEntry<Enchantment> matched = findMatchedEnchant(sell);
            if (matched != null) {
                // 检查绿宝石价格是否超过设置上限
                ItemStack price = offer.getDisplayedFirstBuyItem();
                int emeraldCost = price.isOf(Items.EMERALD) ? price.getCount() : 0;

                if (price.isOf(Items.EMERALD) && emeraldCost > emeraldLimit.get()) {
                    info("刷到 " + matched.value().description().getString()
                            + "，但需要 " + emeraldCost + " 绿宝石超过上限 "
                            + emeraldLimit.get());
                    continue;
                }

                matchedKey = matched.getKey().orElse(null);
                matchedName = matched.value().description().getString();
                break;
            }
        }
        info(log.toString());
        mc.player.closeHandledScreen();

        if (matchedKey != null) {
            Set<RegistryKey<Enchantment>> remaining = new HashSet<>(targetEnchants.get());
            remaining.remove(matchedKey);
            targetEnchants.set(remaining);

            matchedEnchantName = matchedName;
            info("刷到目标附魔书: " + matchedName + "，剩余目标数: " + remaining.size());

            if (placeSign.get()) state = State.PLACING_SIGN;
            else finishCurrentSpot();
        } else {
            // 没有匹配（或全部因价格超限被跳过）→ 挖掉讲台重刷
            state = State.REMOVING;
        }
    }

    private void handleRemoving() {
        MineSingleBlock.INSTANCE.mine(currentTarget.lecternPos);
        state = State.WAITING_NO_PROFESSION;
    }

    private void handleWaitingNoProfession() {
        if (!mc.world.isAir(currentTarget.lecternPos)) return;
        if (trackedVillager == null || !trackedVillager.isAlive()) {
            currentTarget = null;
            state = State.IDLE;
            return;
        }
        if (!isJoblessVillager(trackedVillager)) return;
        placingTicks = 0;
        state = State.PLACING;
    }

    // ---------- 告示牌 ----------

    private void handlePlacingSign() {
        if (!selectSign()) {
            warning("物品栏中没有告示牌，跳过放置。");
            finishCurrentSpot();
            return;
        }
        BlockPos supportPos = currentTarget.magmaPos.up(3);
        if (mc.world.getBlockState(supportPos).isAir()) {
            warning("告示牌支撑方块不存在，跳过放置。");
            finishCurrentSpot();
            return;
        }
        Direction towardPlayer = getTowardPlayerDirection(supportPos);
        if (towardPlayer == null) {
            warning("无法确定玩家方位，跳过放置。");
            finishCurrentSpot();
            return;
        }
        BlockPos signPos = supportPos.offset(towardPlayer);
        if (!mc.world.getBlockState(signPos).isAir()) {
            warning("告示牌位置不是空气，跳过放置。");
            finishCurrentSpot();
            return;
        }

        pendingSignPos = signPos;
        pendingSignText = new String[]{
                matchedEnchantName == null ? "未知附魔" : matchedEnchantName,
                "", "", ""
        };

        placeBlockAt(supportPos, towardPlayer);
        state = State.WAITING_SIGN_AUTH;
        authTimeout = 40;
    }

    private void handleWaitingSignAuth() {
        if (pendingSignPos == null && pendingSignText == null) {
            finishCurrentSpot();
            return;
        }
        authTimeout--;
        if (authTimeout <= 0) {
            warning("告示牌授权超时，强制发送文本。");
            forceSendSignText();
            finishCurrentSpot();
        }
    }

    private Direction getTowardPlayerDirection(BlockPos supportPos) {
        if (mc.player == null) return null;
        Vec3d center = Vec3d.ofCenter(supportPos);
        Vec3d eye = mc.player.getEyePos();
        double dx = eye.x - center.x;
        double dz = eye.z - center.z;
        if (Math.abs(dx) < 1e-3 && Math.abs(dz) < 1e-3) return mc.player.getHorizontalFacing();
        if (Math.abs(dx) >= Math.abs(dz)) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private void finishCurrentSpot() {
        currentTarget = null;
        matchedEnchantName = null;
        pendingSignPos = null;
        pendingSignText = null;
        placingTicks = 0;
        tradeTicks = 0;
        state = State.IDLE;
    }

    private void forceSendSignText() {
        if (pendingSignPos != null && pendingSignText != null
                && mc.player != null && mc.player.networkHandler != null) {
            mc.player.networkHandler.sendPacket(new UpdateSignC2SPacket(
                    pendingSignPos, true,
                    pendingSignText[0], pendingSignText[1],
                    pendingSignText[2], pendingSignText[3]
            ));
        }
        pendingSignPos = null;
        pendingSignText = null;
    }

    private RegistryEntry<Enchantment> findMatchedEnchant(ItemStack stack) {
        if (!stack.isOf(Items.ENCHANTED_BOOK)) return null;
        ItemEnchantmentsComponent enchantments = stack.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty()) return null;
        Set<RegistryKey<Enchantment>> targets = targetEnchants.get();
        if (targets == null || targets.isEmpty()) return null;

        for (RegistryEntry<Enchantment> ench : enchantments.getEnchantments()) {
            int level = enchantments.getLevel(ench);
            if (level < ench.value().getMaxLevel()) continue;
            Optional<RegistryKey<Enchantment>> keyOpt = ench.getKey();
            if (keyOpt.isPresent() && targets.contains(keyOpt.get())) return ench;
        }
        return null;
    }

    // ---------- 村民 ----------

    private VillagerEntity findJoblessVillagerNear(BlockPos magmaPos) {
        Box searchBox = new Box(
                magmaPos.getX() - 1.0, magmaPos.getY() + 1.0, magmaPos.getZ() - 1.0,
                magmaPos.getX() + 2.0, magmaPos.getY() + 2.0, magmaPos.getZ() + 2.0
        );
        List<VillagerEntity> villagers = mc.world.getEntitiesByClass(
                VillagerEntity.class, searchBox, this::isJoblessVillager
        );
        return villagers.isEmpty() ? null : villagers.get(0);
    }

    private boolean isJoblessVillager(VillagerEntity villager) {
        if (!villager.isAlive() || villager.isBaby()) return false;
        VillagerData data = villager.getVillagerData();
        return data.profession().getKey()
                .map(key -> key.getValue().getPath().equals("none"))
                .orElse(false);
    }

    // ---------- 放置 ----------

    private boolean requestPlaceLectern(BlockPos lecternPos) {
        int lecternSlot = findLecternSlot();
        if (lecternSlot == -1) {
            error("找不到讲台槽位，请将讲台放在快捷栏。");
            return false;
        }

        BlockPos magmaPos = lecternPos.down();
        Vec3d hitVec = new Vec3d(
                magmaPos.getX() + 0.5,
                magmaPos.getY() + 1.0,
                magmaPos.getZ() + 0.5
        );

        float yaw = (float) Rotations.getYaw(hitVec);
        float pitch = (float) Rotations.getPitch(hitVec);

        Rotations.rotate(yaw, pitch, 50, () -> {
            if (mc.player == null || mc.interactionManager == null) return;

            int prevSlot = mc.player.getInventory().getSelectedSlot();
            boolean wasSneaking = mc.player.isSneaking();
            if (prevSlot != lecternSlot) mc.player.getInventory().setSelectedSlot(lecternSlot);
            if (wasSneaking) mc.player.setSneaking(false);

            try {
                BlockHitResult hit = new BlockHitResult(hitVec, Direction.UP, magmaPos, false);
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
                mc.player.swingHand(Hand.MAIN_HAND);
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            } finally {
                if (prevSlot != lecternSlot) mc.player.getInventory().setSelectedSlot(prevSlot);
                if (wasSneaking) mc.player.setSneaking(true);
            }
        });
        return true;
    }

    private void placeBlockAt(BlockPos clickedPos, Direction face) {
        if (mc.player == null || mc.interactionManager == null) return;
        Vec3d hitVec = new Vec3d(
                clickedPos.getX() + 0.5 + face.getOffsetX() * 0.5,
                clickedPos.getY() + 0.5 + face.getOffsetY() * 0.5,
                clickedPos.getZ() + 0.5 + face.getOffsetZ() * 0.5
        );
        float yaw = (float) Rotations.getYaw(hitVec);
        float pitch = (float) Rotations.getPitch(hitVec);

        Rotations.rotate(yaw, pitch, 50, () -> {
            if (mc.player != null && mc.interactionManager != null) {
                BlockHitResult hit = new BlockHitResult(hitVec, face, clickedPos, false);
                mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
                mc.player.swingHand(Hand.MAIN_HAND);
            }
        });
    }

    private int findLecternSlot() {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.LECTERN) return i;
        }
        return -1;
    }

    private boolean hasLecternInInventory() {
        for (int i = 0; i < mc.player.getInventory().size(); i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.LECTERN) return true;
        }
        return false;
    }

    private boolean selectSign() {
        return ensureHotbar(stack -> !stack.isEmpty() && stack.getItem() instanceof SignItem);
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

    // ---------- 扫描 ----------

    private void scanVisible() {
        markedSpots.clear();
        int magmaY = mc.player.getBlockPos().getY() - 1;
        int radius = range.get();
        BlockPos playerPos = mc.player.getBlockPos();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                BlockPos magmaPos = new BlockPos(playerPos.getX() + dx, magmaY, playerPos.getZ() + dz);
                if (!mc.world.getBlockState(magmaPos).isOf(Blocks.MAGMA_BLOCK)) continue;

                BlockPos pathPos = findPathPos(magmaPos);
                if (pathPos != null) markedSpots.add(new MarkedSpot(magmaPos.toImmutable(), pathPos));
            }
        }

        if (!markedSpots.isEmpty()) info("扫描完成，发现 " + markedSpots.size() + " 个有效村民点。");
        else info("扫描完成，未发现符合条件的点。");
    }

    private BlockPos findPathPos(BlockPos magmaPos) {
        Box searchBox = new Box(
                magmaPos.getX() - 1.0, magmaPos.getY() + 1.0, magmaPos.getZ() - 1.0,
                magmaPos.getX() + 2.0, magmaPos.getY() + 2.0, magmaPos.getZ() + 2.0
        );
        List<VillagerEntity> villagers = mc.world.getEntitiesByClass(
                VillagerEntity.class, searchBox, this::isJoblessVillager
        );
        for (VillagerEntity villager : villagers) {
            BlockPos vp = villager.getBlockPos();
            int vx = vp.getX() - magmaPos.getX();
            int vz = vp.getZ() - magmaPos.getZ();
            int vy = vp.getY() - magmaPos.getY();
            if (vy != 1) continue;
            if (Math.abs(vx) > 1 || Math.abs(vz) > 1) continue;
            if (vx == 0 && vz == 0) continue;
            return new BlockPos(magmaPos.getX() - vx, magmaPos.getY() + 1, magmaPos.getZ() - vz);
        }
        return null;
    }

    // ---------- 渲染 ----------

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (markedSpots.isEmpty() && currentTarget == null) return;
        for (MarkedSpot spot : markedSpots) renderSpot(event, spot);
        if (currentTarget != null) renderSpot(event, currentTarget);
    }

    private void renderSpot(Render3DEvent event, MarkedSpot spot) {
        BlockPos p = spot.magmaPos;
        Box box = new Box(
                p.getX(), p.getY() + 1, p.getZ(),
                p.getX() + 1, p.getY() + 2, p.getZ() + 1
        );
        event.renderer.box(box, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
    }

    // ---------- Baritone ----------

    private void sendBaritoneGoto(BlockPos target) {
        if (mc.player == null || mc.player.networkHandler == null) return;
        mc.player.networkHandler.sendChatMessage(
                "#goto " + target.getX() + " " + target.getY() + " " + target.getZ()
        );
    }

    private void sendBaritoneStop() {
        if (mc.player != null && mc.player.networkHandler != null) {
            mc.player.networkHandler.sendChatMessage("#stop");
        }
    }

    private void resetState() {
        state = State.IDLE;
        currentTarget = null;
        trackedVillager = null;
        placingTicks = 0;
        tradeTicks = 0;
    }

    public List<MarkedSpot> getMarkedSpots() {
        return Collections.unmodifiableList(markedSpots);
    }
}