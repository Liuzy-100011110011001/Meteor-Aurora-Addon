package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.production.automine.AutoMineConfig;
import com.aurora.addon.modules.production.automine.AutoMineConfig.MiningMode;
import com.aurora.addon.modules.production.automine.BaritoneDrive;
import com.aurora.addon.modules.production.automine.ContainerInteraction;
import com.aurora.addon.modules.production.automine.DeepDarkGuard;
import com.aurora.addon.modules.production.automine.InventoryHelper;
import com.aurora.addon.modules.production.automine.PickupTask;
import com.aurora.addon.modules.production.automine.PlacementFinder;
import com.aurora.addon.modules.production.automine.RepairTask;
import com.aurora.addon.modules.utils.MineSingleBlock;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.CraftingTableBlock;
import net.minecraft.block.EnderChestBlock;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * 自动挖矿（移植自 FO 6.6 的 AutoMining）。
 *
 * <p>主模块只保留：设置装配、生命周期、单一状态机与少量胶水；
 * 具体能力拆分在 {@code automine} 子包：
 * <ul>
 *   <li>{@link AutoMineConfig}：全部设置（含垃圾列表）；</li>
 *   <li>{@link BaritoneDrive}：#mine / #goto / #pickup / #stop / #set；</li>
 *   <li>{@link InventoryHelper}：背包、潜影盒、槽位换算、压块；</li>
 *   <li>{@link PlacementFinder}：最近可放置面查找（参考 elytracollect）；</li>
 *   <li>{@link ContainerInteraction}：转头后放方块、开容器、关界面；</li>
 *   <li>{@link PickupTask}：计数确认式捡盒（参考找鞘翅插件）；</li>
 *   <li>{@link DeepDarkGuard}：深暗之域检测与逃离目标；</li>
 *   <li>{@link RepairTask}：附魔之瓶 + 鬼手（副手）修镐。</li>
 * </ul>
 *
 * <p>流程：满包 → 放工作台 → 压钻石块 → 挖工作台并捡回 → 放潜影盒 → 存储 →
 * 挖盒并捡回 →（满盒则放末影箱换空盒）→ 继续挖矿。每次只放一种方块，用完即挖。
 */
public class AutoMine extends Module {

    private static final int MAX_PLACE_RETRIES = 5;
    private static final int MAX_MINE_RETRIES = 5;

    public final AutoMineConfig cfg;
    public final BaritoneDrive baritone;
    public final InventoryHelper inv;
    public final PlacementFinder placement;
    public final ContainerInteraction interact;
    public final PickupTask pickup;
    public final DeepDarkGuard deepDark;
    public final RepairTask repair;

    private enum State {
        IDLE, MINING,
        PLACE_TABLE, OPEN_TABLE, CRAFTING, MINE_TABLE,
        PLACE_BOX, STORING, MINE_BOX,
        PLACE_EC, EC_STORE, MINE_EC,
        PICKUP, REPAIR, ESCAPE
    }

    private State state = State.IDLE;
    private int tickCount;
    private int stateTicks;
    private int actionTicks;
    private int craftDelay;
    private int retries;
    private int lastPickaxeCheck;
    private int lastProgressTick;
    private int lastSignature;
    private int repairSlot = -1;
    private boolean repairPending;
    private int lastDiamondCount = -1;
    private int diamondStallTicks;

    private BlockPos tablePos;
    private BlockPos boxPos;
    private BlockPos ecPos;
    private BlockPos escapeTarget;

    public AutoMine() {
        super(Aurora.CATEGORYPRODUCTION, "自动挖矿", "自动挖掘残骸 / 钻石");

        this.cfg = new AutoMineConfig(settings);
        this.baritone = new BaritoneDrive(this);
        this.inv = new InventoryHelper(this);
        this.placement = new PlacementFinder(this);
        this.interact = new ContainerInteraction(this);
        this.pickup = new PickupTask(this);
        this.deepDark = new DeepDarkGuard();
        this.repair = new RepairTask(this);
    }

    // ==================== 生命周期 ====================

    @Override
    public void onActivate() {
        if (mc.player == null || mc.world == null) {
            toggle();
            return;
        }

        boolean nether = mc.world.getRegistryKey() == World.NETHER;
        if (cfg.mode.get() == MiningMode.DIAMOND && nether) {
            error("钻石模式仅限主世界使用！");
            toggle();
            return;
        }
        if (cfg.mode.get() == MiningMode.DEBRIS && !nether) {
            error("残骸模式仅限下界使用！");
            toggle();
            return;
        }

        if (baritone.isBlockedByChatProtection()) {
            error("聊天扩展的「Baritone指令保护」已开启，自动挖矿无法发送 Baritone 指令，请先关闭它");
            toggle();
            return;
        }

        String missing = firstMissingItem();
        if (missing != null) {
            error("背包缺少必要物品：" + missing);
            toggle();
            return;
        }

        interact.closeScreen();
        resetState();
        mc.options.useKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
        stopMovement();

        if (cfg.setupBaritone.get()) {
            baritone.applyMiningSettings();
        }

        startMining();
        info("已启动（" + cfg.mode.get() + "）");
    }

    @Override
    public void onDeactivate() {
        baritone.stop();
        MineSingleBlock.INSTANCE.stop();
        stopMovement();
        interact.closeScreen();

        if (cfg.setupBaritone.get() && !baritone.isBlockedByChatProtection()) {
            baritone.restoreSettings();
        }

        resetState();
    }

    private void resetState() {
        state = State.IDLE;
        stateTicks = 0;
        actionTicks = 0;
        craftDelay = 0;
        retries = 0;
        repairSlot = -1;
        repairPending = false;
        lastDiamondCount = -1;
        diamondStallTicks = 0;
        tablePos = null;
        boxPos = null;
        ecPos = null;
        escapeTarget = null;

        pickup.reset();
        repair.reset();
        baritone.resetYRange();
    }

    // ==================== 主循环 ====================

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (!isActive() || mc.player == null || mc.world == null) return;

        tickCount++;

        if (state == State.IDLE) {
            startMining();
            return;
        }

        stateTicks++;
        if (actionTicks > 0) actionTicks--;
        if (craftDelay > 0) craftDelay--;

        // 深暗之域优先于一切（钻石模式）
        if (cfg.deepDarkEscape.get()
                && cfg.mode.get() == MiningMode.DIAMOND
                && state != State.ESCAPE
                && tickCount % 20 == 0
                && deepDark.detect()) {
            baritone.stop();
            stopMovement();
            MineSingleBlock.INSTANCE.stop();
            escapeTarget = deepDark.computeEscapeTarget();
            if (escapeTarget != null) {
                state = State.ESCAPE;
                stateTicks = 0;
                info("检测到深暗之域，开始逃离");
                return;
            }
        }

        switch (state) {
            case MINING -> mining();
            case PLACE_TABLE -> placeTable();
            case OPEN_TABLE -> openTable();
            case CRAFTING -> crafting();
            case MINE_TABLE -> mineTable();
            case PLACE_BOX -> placeBox();
            case STORING -> storing();
            case MINE_BOX -> mineBox();
            case PLACE_EC -> placeEc();
            case EC_STORE -> ecStore();
            case MINE_EC -> mineEc();
            case PICKUP -> pickup();
            case REPAIR -> repair();
            case ESCAPE -> escape();
            case IDLE -> {
            }
        }
    }

    // ==================== 挖矿 ====================

    private void startMining() {
        MineSingleBlock.INSTANCE.stop();
        repairPending = false;
        retries = 0;
        tablePos = null;
        boxPos = null;
        ecPos = null;

        state = State.MINING;
        stateTicks = 0;
        lastProgressTick = tickCount;
        lastSignature = inv.signature();

        if (cfg.mode.get() == MiningMode.DIAMOND) {
            baritone.applyYRange(6, 320);
            baritone.mineDiamond();
        } else {
            int[] r = cfg.debrisYRange.get() ? new int[]{8, 22} : new int[]{6, 320};
            baritone.applyYRange(r[0], r[1]);
            baritone.mineDebris();
        }
    }

    private void mining() {
        if (cfg.autoStore.get() && inv.isInventoryFull()) {
            // 先按垃圾列表腾一个格子，避免满包时卡住
            if (cfg.autoTrash.get()) inv.dropTrash();

            // 开启压块时只存钻石块：如果既没有钻石块、钻石又不足 9 个，存了也是空盒
            boolean hasTarget = inv.findTargetInvSlot() >= 0;
            boolean canCompress = cfg.mode.get() == MiningMode.DIAMOND
                    && cfg.autoCompress.get()
                    && inv.countItem(Items.DIAMOND) >= 9;
            if (!hasTarget && !canCompress) {
                if (tickCount % 200 == 0) {
                    warning("背包已满，但没有可存储的钻石块且钻石不足 9 个，继续挖矿");
                }
                return;
            }

            baritone.stop();
            stopMovement();
            state = cfg.mode.get() == MiningMode.DIAMOND && cfg.autoCompress.get()
                    ? State.PLACE_TABLE
                    : State.PLACE_BOX;
            stateTicks = 0;
            retries = 0;
            info("背包已满，开始存储");
            return;
        }

        if (cfg.autoTrash.get() && tickCount % Math.max(1, cfg.trashInterval.get()) == 0) {
            inv.dropTrash();
        }

        if (cfg.autoRepair.get()
                && tickCount - lastPickaxeCheck >= 20) {
            lastPickaxeCheck = tickCount;
            int slot = inv.findLowDurabilityPickaxe(cfg.pickaxeThreshold.get());
            if (slot >= 0) {
                repairSlot = slot;
                baritone.stop();

                // 修复前先存储，避免取瓶/放盒时背包满
                if (cfg.autoStore.get() && inv.findTargetInvSlot() >= 0) {
                    repairPending = true;
                    state = cfg.mode.get() == MiningMode.DIAMOND && cfg.autoCompress.get()
                            ? State.PLACE_TABLE
                            : State.PLACE_BOX;
                    stateTicks = 0;
                    retries = 0;
                    info("修镐前先存储背包");
                    return;
                }

                repair.start(slot);
                state = State.REPAIR;
                stateTicks = 0;
                info("镐子耐久不足，开始用附魔之瓶修复");
                return;
            }
        }

        int sig = inv.signature();
        if (sig != lastSignature) {
            lastSignature = sig;
            lastProgressTick = tickCount;
        } else if (tickCount - lastProgressTick > cfg.restartTimeout.get()) {
            lastProgressTick = tickCount;
            debug("长时间无进展，重启挖矿");
            startMining();
        }
    }

    // ==================== 工作台 / 压块 ====================

    private void placeTable() {
        // 已经放下去了 → 直接打开合成，避免背包里没有工作台时误判
        if (tablePos != null && interact.isBlock(tablePos, CraftingTableBlock.class)) {
            retries = 0;
            state = State.OPEN_TABLE;
            stateTicks = 0;
            return;
        }

        if (tablePos != null) {
            // 位置已选好但方块还没出现：继续重试放置，不要因为背包里没有工作台而停用
            if (stateTicks % 10 == 1) {
                if (++retries > MAX_PLACE_RETRIES) {
                    error("放置工作台失败！");
                    toggle();
                    return;
                }
                interact.placeBlock(tablePos);
            }
            return;
        }

        if (!inv.holdItem(Items.CRAFTING_TABLE)) {
            error("背包中没有工作台！");
            toggle();
            return;
        }

        if (tablePos == null) {
            if (stateTicks % 10 != 1) return;

            tablePos = placement.findNearest(mc.player.getBlockPos(), 4);
            if (tablePos == null) {
                if (stateTicks > 60) {
                    error("附近没有可放置工作台的面！");
                    toggle();
                }
                return;
            }
        }

        if (interact.isBlock(tablePos, CraftingTableBlock.class)) {
            retries = 0;
            state = State.OPEN_TABLE;
            stateTicks = 0;
            return;
        }

        if (stateTicks % 10 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                error("放置工作台失败！");
                toggle();
                return;
            }
            interact.placeBlock(tablePos);
        }
    }

    private void openTable() {
        if (mc.player.currentScreenHandler instanceof CraftingScreenHandler) {
            state = State.CRAFTING;
            stateTicks = 0;
            craftDelay = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (stateTicks % 20 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                error("无法打开工作台！");
                toggle();
                return;
            }
            interact.openBlock(tablePos);
        }
    }

    private void crafting() {
        if (!(mc.player.currentScreenHandler instanceof CraftingScreenHandler h)) {
            if (stateTicks > 60) exitCrafting();
            return;
        }

        if (!cfg.autoCompress.get()) {
            exitCrafting();
            return;
        }

        if (craftDelay > 0) return;

        int diamonds = inv.countDiamonds(h);
        if (diamonds != lastDiamondCount) {
            lastDiamondCount = diamonds;
            diamondStallTicks = 0;
        } else if (++diamondStallTicks > 100) {
            warning("压块长时间无进展，结束合成");
            exitCrafting();
            return;
        }

        if (diamonds < 9) {
            info("钻石不足 9 个，结束合成");
            exitCrafting();
            return;
        }

        ItemStack out = h.getSlot(0).getStack();
        if (!out.isEmpty() && out.getItem() == Items.DIAMOND_BLOCK) {
            if (!inv.hasEmptySlot()) {
                // 先尽量用垃圾列表腾格子（每轮最多丢 3 个），不动钻石
                for (int k = 0; k < 3; k++) {
                    if (!inv.dropTrash()) break;
                }
                if (!inv.hasEmptySlot() && !inv.dropLargestDiamond(h)) {
                    // 暂时没有空间也不结束合成，等下一轮再试
                    craftDelay = Math.max(1, cfg.actionDelay.get());
                    return;
                }
            }
            inv.click(h, 0, 0, SlotActionType.QUICK_MOVE);
            craftDelay = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (inv.gridHasItem(h)) {
            inv.clearGrid(h);
            craftDelay = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (!inv.fillGrid(h)) {
            exitCrafting();
            return;
        }

        craftDelay = Math.max(1, cfg.actionDelay.get());
    }

    /** 合成结束：关界面后立刻挖掉工作台，再进入潜影盒存储。 */
    private void exitCrafting() {
        interact.closeScreen();
        if (tablePos != null) {
            state = State.MINE_TABLE;
        } else {
            state = State.PLACE_BOX;
        }
        stateTicks = 0;
        retries = 0;
    }

    private void mineTable() {
        if (tablePos == null) {
            state = State.PLACE_BOX;
            stateTicks = 0;
            retries = 0;
            return;
        }
        mineContainer(tablePos, CraftingTableBlock.class, PickupTask.Kind.TABLE);
    }

    // ==================== 潜影盒 ====================

    private void placeBox() {
        // 已经放下去了 → 立刻进入存储，别因为背包里没盒子而跳去末影箱
        if (boxPos != null && interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
            retries = 0;
            state = State.STORING;
            stateTicks = 0;
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (boxPos != null) {
            // 位置已选好但方块还没出现：继续重试放置，不要跳去末影箱取盒
            if (stateTicks % 10 == 1) {
                if (++retries > MAX_PLACE_RETRIES) {
                    error("放置潜影盒失败！");
                    toggle();
                    return;
                }
                interact.placeBlock(boxPos);
            }
            return;
        }

        int slot = inv.findBoxSlot();
        if (slot < 0) {
            if (cfg.useEnderChest.get() && inv.findItem(Items.ENDER_CHEST) >= 0) {
                debug("没有可用的潜影盒，去末影箱取");
                state = State.PLACE_EC;
                stateTicks = 0;
                retries = 0;
                return;
            }
            error("背包没有可用的潜影盒！");
            toggle();
            return;
        }

        if (!inv.holdItem(slot)) {
            error("无法切换到潜影盒");
            toggle();
            return;
        }

        if (boxPos == null) {
            if (stateTicks % 10 != 1) return;

            boxPos = placement.findNearest(mc.player.getBlockPos(), 4);
            if (boxPos == null) {
                if (stateTicks > 60) {
                    error("附近没有可放置潜影盒的面！");
                    toggle();
                }
                return;
            }
        }

        if (interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
            retries = 0;
            state = State.STORING;
            stateTicks = 0;
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (stateTicks % 10 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                error("放置潜影盒失败！");
                toggle();
                return;
            }
            interact.placeBlock(boxPos);
        }
    }

    private void storing() {
        if (!(mc.player.currentScreenHandler instanceof ShulkerBoxScreenHandler h)) {
            interact.closeScreen();

            // 潜影盒没了（放置失败/被挖掉）就回去重新放
            if (!interact.isBlock(boxPos, ShulkerBoxBlock.class)) {
                state = State.PLACE_BOX;
                stateTicks = 0;
                retries = 0;
                return;
            }

            // 放下后尽快右键，10 tick 没打开就重试
            if (stateTicks % 10 == 1) {
                if (++retries > MAX_PLACE_RETRIES) {
                    error("无法打开潜影盒！");
                    toggle();
                    return;
                }
                interact.openBlock(boxPos);
            }

            if (stateTicks > 1200) {
                warning("存储超时，挖掉潜影盒");
                interact.closeScreen();
                state = State.MINE_BOX;
                stateTicks = 0;
                retries = 0;
            }
            return;
        }

        retries = 0;
        if (actionTicks > 0) return;

        if (inv.isBoxFull(h)) {
            interact.closeScreen();
            info("潜影盒已满，挖掉");
            state = State.MINE_BOX;
            stateTicks = 0;
            retries = 0;
            return;
        }

        int target = inv.findTargetInvSlot();
        if (target < 0) {
            interact.closeScreen();
            info("背包中没有可存储的目标物，挖掉潜影盒");
            state = State.MINE_BOX;
            stateTicks = 0;
            retries = 0;
            return;
        }

        inv.click(h, inv.slotShulker(target), 0, SlotActionType.QUICK_MOVE);
        actionTicks = Math.max(1, cfg.actionDelay.get());
    }

    // ==================== 末影箱 ====================

    private void placeEc() {
        if (ecPos != null && interact.isBlock(ecPos, EnderChestBlock.class)) {
            state = State.EC_STORE;
            stateTicks = 0;
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (ecPos != null) {
            // 位置已选好但方块还没出现：继续重试放置
            if (stateTicks % 10 == 1) {
                if (++retries > MAX_PLACE_RETRIES) {
                    error("放置末影箱失败！");
                    toggle();
                    return;
                }
                interact.placeBlock(ecPos);
            }
            return;
        }

        if (!inv.holdItem(Items.ENDER_CHEST)) {
            error("背包中没有末影箱！");
            toggle();
            return;
        }

        if (ecPos == null) {
            if (stateTicks % 10 != 1) return;

            ecPos = placement.findNearest(mc.player.getBlockPos(), 4);
            if (ecPos == null) {
                if (stateTicks > 60) {
                    error("附近没有可放置末影箱的面！");
                    toggle();
                }
                return;
            }
        }

        if (interact.isBlock(ecPos, EnderChestBlock.class)) {
            retries = 0;
            state = State.EC_STORE;
            stateTicks = 0;
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }

        if (stateTicks % 10 == 1) {
            if (++retries > MAX_PLACE_RETRIES) {
                error("放置末影箱失败！");
                toggle();
                return;
            }
            interact.placeBlock(ecPos);
        }
    }

    private void ecStore() {
        if (!(mc.player.currentScreenHandler instanceof GenericContainerScreenHandler h) || h.getRows() != 3) {
            interact.closeScreen();

            // 末影箱没了就回去重新放
            if (!interact.isBlock(ecPos, EnderChestBlock.class)) {
                state = State.PLACE_EC;
                stateTicks = 0;
                retries = 0;
                return;
            }

            if (stateTicks % 20 == 1) {
                if (++retries > MAX_PLACE_RETRIES) {
                    error("无法打开末影箱！");
                    toggle();
                    return;
                }
                interact.openBlock(ecPos);
            }

            if (stateTicks > 800) {
                warning("末影箱操作超时，结束本次存储");
                interact.closeScreen();
                finishStoreCycle();
            }
            return;
        }

        retries = 0;
        if (actionTicks > 0) return;

        if (stateTicks > 800) {
            warning("末影箱操作超时，结束本次存储");
            interact.closeScreen();
            finishStoreCycle();
            return;
        }

        // ① 先把背包里的满盒存进末影箱
        int fullBox = inv.findFullBoxSlot();
        int freeEc = inv.findEmptyEcSlot(h);

        if (fullBox >= 0 && freeEc >= 0) {
            inv.click(h, inv.slotContainer(fullBox), 0, SlotActionType.QUICK_MOVE);
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }
        if (fullBox >= 0 && freeEc < 0 && stateTicks % 100 == 1) {
            warning("末影箱已满，跳过存入满盒");
        }

        // ② 背包里已经有全空盒就不取了
        if (inv.findEmptyBoxInInv() >= 0) {
            interact.closeScreen();
            info("已备好空潜影盒");
            state = State.MINE_EC;
            stateTicks = 0;
            retries = 0;
            return;
        }

        // ③ 从末影箱取一个全空潜影盒
        int ecBox = inv.findUsableBoxInEc(h);
        if (ecBox < 0) {
            error("末影箱中没有全空潜影盒，停止存储");
            interact.closeScreen();
            toggle();
            return;
        }

        if (!inv.hasEmptySlot()) {
            // 用目标物在末影箱里占一个空槽腾位（不会把盒子丢到地上）
            if (freeEc >= 0) {
                int target = inv.findTargetInvSlot();
                if (target >= 0) {
                    inv.click(h, inv.slotContainer(target), 0, SlotActionType.PICKUP);
                    inv.click(h, freeEc, 0, SlotActionType.PICKUP);
                    actionTicks = Math.max(1, cfg.actionDelay.get());
                    return;
                }
            }
            if (!inv.dropTrash()) {
                error("背包已满且无法腾出空间，无法取出潜影盒");
                interact.closeScreen();
                toggle();
                return;
            }
            actionTicks = Math.max(1, cfg.actionDelay.get());
            return;
        }

        inv.click(h, ecBox, 0, SlotActionType.QUICK_MOVE);
        actionTicks = Math.max(1, cfg.actionDelay.get());
    }

    // ==================== 挖掉容器 ====================

    private void mineBox() {
        if (boxPos == null) {
            finishStoreCycle();
            return;
        }
        mineContainer(boxPos, ShulkerBoxBlock.class, PickupTask.Kind.BOX);
    }

    private void mineEc() {
        if (ecPos == null) {
            finishStoreCycle();
            return;
        }
        mineContainer(ecPos, EnderChestBlock.class, PickupTask.Kind.EC);
    }

    private void mineContainer(BlockPos pos, Class<? extends Block> type, PickupTask.Kind kind) {
        interact.closeScreen();

        if (pos == null) {
            if (kind == PickupTask.Kind.TABLE) {
                state = State.PLACE_BOX;
                stateTicks = 0;
            } else {
                finishStoreCycle();
            }
            return;
        }
        if (!interact.isBlock(pos, type)) {
            startPickup(kind);
            return;
        }
        if (distSq(pos) > cfg.interactRange.get() * cfg.interactRange.get()) {
            if (stateTicks % 20 == 0) baritone.gotoBlock(pos);
            return;
        }

        if (stateTicks == 1) {
            MineSingleBlock.INSTANCE.stop();
            MineSingleBlock.INSTANCE.mine(pos);
        }

        if ((stateTicks > 40 && MineSingleBlock.targetPos == null) || stateTicks > 240) {
            if (++retries >= MAX_MINE_RETRIES) {
                warning("挖掘超时，跳过 " + pos.toShortString());
                MineSingleBlock.INSTANCE.stop();
                startPickup(kind);
                return;
            }
            MineSingleBlock.INSTANCE.stop();
            stateTicks = 0;
        }
    }

    // ==================== 拾取 ====================

    private void startPickup(PickupTask.Kind kind) {
        if (!cfg.pickupDrops.get()) {
            onPickupDone(kind);
            return;
        }
        pickup.start(kind);
        state = State.PICKUP;
        stateTicks = 0;
        retries = 0;
    }

    private void pickup() {
        switch (pickup.tick()) {
            case WAITING -> {
            }
            case DONE -> onPickupDone(pickup.kind());
            case FAILED -> {
                warning("拾取超时，跳过");
                onPickupDone(pickup.kind());
            }
        }
    }

    private void onPickupDone(PickupTask.Kind kind) {
        pickup.reset();

        switch (kind) {
            case TABLE -> {
                tablePos = null;
                state = State.PLACE_BOX;
                stateTicks = 0;
                retries = 0;
            }
            case BOX -> {
                boxPos = null;
                if (cfg.useEnderChest.get() && inv.hasFullBox()) {
                    state = State.PLACE_EC;
                    stateTicks = 0;
                    retries = 0;
                } else {
                    finishStoreCycle();
                }
            }
            case EC -> {
                ecPos = null;
                finishStoreCycle();
            }
        }
    }

    private void finishStoreCycle() {
        ecPos = null;
        boxPos = null;
        tablePos = null;
        retries = 0;

        if (repairPending) {
            repairPending = false;
            state = State.REPAIR;
            stateTicks = 0;
        } else {
            startMining();
        }
    }

    // ==================== 修镐 ====================

    private void repair() {
        if (!repair.isStarted()) {
            if (repairSlot < 0) {
                startMining();
                return;
            }
            repair.start(repairSlot);
            return;
        }

        switch (repair.tick()) {
            case WAITING -> {
            }
            case DONE -> {
                info("镐子已修复");
                repair.reset();
                repairSlot = -1;
                startMining();
            }
            case FAILED -> {
                warning("修镐失败，关闭模块");
                repair.reset();
                repairSlot = -1;
                toggle();
            }
        }
    }

    // ==================== 深暗之域 ====================

    private void escape() {
        if (escapeTarget == null) {
            escapeTarget = deepDark.computeEscapeTarget();
            if (escapeTarget == null) {
                startMining();
                return;
            }
        }

        if (stateTicks == 1) {
            baritone.gotoBlock(escapeTarget);
        }

        if (distSq(escapeTarget) < 144.0 || deepDark.countSculk(6, 3) == 0) {
            baritone.stop();
            escapeTarget = null;
            info("已离开深暗之域，继续挖矿");
            startMining();
            return;
        }

        if (stateTicks > 800) {
            warning("逃离超时，继续挖矿");
            baritone.stop();
            escapeTarget = null;
            startMining();
        }
    }

    // ==================== 启动校验 ====================

    private String firstMissingItem() {
        boolean diamond = cfg.mode.get() == MiningMode.DIAMOND;
        if (diamond && !inv.hasFortunePickaxe()) return "时运镐";
        if (!inv.hasSilkPickaxe()) return "精准采集镐";
        if (inv.findItem(Items.ENDER_CHEST) < 0) return "末影箱";
        if (diamond && inv.findItem(Items.CRAFTING_TABLE) < 0) return "工作台";
        return null;
    }

    // ==================== 杂项 ====================

    private double distSq(BlockPos pos) {
        Vec3d playerPos = new Vec3d(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        return pos.toCenterPos().squaredDistanceTo(playerPos);
    }

    private void stopMovement() {
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
    }

    /** 供 automine 子包输出调试信息。 */
    public void debug(String msg) {
        if (cfg != null && cfg.debugOutput.get()) info(msg);
    }
}
