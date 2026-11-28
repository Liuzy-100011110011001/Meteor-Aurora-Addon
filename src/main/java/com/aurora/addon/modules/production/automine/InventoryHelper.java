package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.production.AutoMine;
import com.aurora.addon.modules.production.automine.AutoMineConfig.MiningMode;
import com.aurora.addon.utils.InventoryUtils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.CraftingScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

import java.util.List;

/**
 * 背包 / 潜影盒 / 槽位换算工具集合。
 *
 * <p>集中处理“找物、切手持、潜影盒判定、槽位换算、界面点击”，
 * 主模块与其它 automine 子类只调用这里的方法。
 */
public class InventoryHelper {

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    public InventoryHelper(AutoMine module) {
        this.module = module;
    }

    // ==================== 基础查询 ====================

    public int findItem(Item item) {
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == item) return i;
        }
        return -1;
    }

    public int findLargestItem(Item item) {
        int best = -1;
        int bestCount = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.getItem() == item && s.getCount() > bestCount) {
                bestCount = s.getCount();
                best = i;
            }
        }
        return best;
    }

    public int countItem(Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.getItem() == item) n += s.getCount();
        }
        return n;
    }

    public int countShulkerBoxes() {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isShulkerBox(s)) n += s.getCount();
        }
        return n;
    }

    public boolean hasEmptySlot() {
        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return true;
        }
        return false;
    }

    /** 只检查主背包（与 FO 一致，快捷栏不计入“满”）。 */
    public boolean isInventoryFull() {
        for (int i = 9; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) return false;
        }
        return true;
    }

    /** 背包内容指纹，用于判断挖矿是否还有进展。 */
    public int signature() {
        int h = 1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            h = h * 31 + (s.isEmpty() ? 0 : s.getItem().getTranslationKey().hashCode() * 31 + s.getCount());
        }
        return h;
    }

    // ==================== 手持 / 工具 ====================

    public boolean holdItem(Item item) {
        int slot = findItem(item);
        return slot >= 0 && holdItem(slot);
    }

    /** 把背包槽位的物品拿到主手（快捷栏直接选中，主背包与当前槽交换）。 */
    public boolean holdItem(int invSlot) {
        if (invSlot < 0 || invSlot > 35) return false;

        int selected = mc.player.getInventory().getSelectedSlot();
        if (invSlot < 9) {
            if (selected != invSlot) InventoryUtils.switchToSlot(invSlot);
            return true;
        }

        ItemStack inSlot = mc.player.getInventory().getStack(invSlot);
        ItemStack inHand = mc.player.getInventory().getStack(selected);
        if (inHand.getItem() == inSlot.getItem()) return true;

        InvUtils.quickSwap().fromId(selected).to(invSlot);
        InventoryUtils.switchToSlot(selected);
        return true;
    }

    public boolean isPickaxe(Item item) {
        return item == Items.DIAMOND_PICKAXE
                || item == Items.NETHERITE_PICKAXE
                || item == Items.IRON_PICKAXE
                || item == Items.STONE_PICKAXE
                || item == Items.WOODEN_PICKAXE
                || item == Items.GOLDEN_PICKAXE;
    }

    public boolean hasFortunePickaxe() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isPickaxe(s.getItem()) && InventoryUtils.getEnchantmentLevel(s, Enchantments.FORTUNE) > 0) {
                return true;
            }
        }
        return false;
    }

    public boolean hasSilkPickaxe() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isPickaxe(s.getItem()) && InventoryUtils.getEnchantmentLevel(s, Enchantments.SILK_TOUCH) > 0) {
                return true;
            }
        }
        return false;
    }

    public int findLowDurabilityPickaxe(int threshold) {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isPickaxe(s.getItem())) continue;
            if (s.getMaxDamage() <= 0) continue;
            if (s.getMaxDamage() - s.getDamage() < threshold) return i;
        }
        return -1;
    }

    // ==================== 丢弃 ====================

    /**
     * 丢一组垃圾（按配置里的垃圾列表）。
     *
     * <p>用当前打开界面的槽位来丢，所以工作台/潜影盒/末影箱界面里也能腾格子，
     * 不再因为 currentScreen != null 直接放弃。
     */
    public boolean dropTrash() {
        if (mc.player == null) return false;

        List<Item> trash = module.cfg.trashItems.get();
        if (trash == null || trash.isEmpty()) return false;

        ScreenHandler h = mc.player.currentScreenHandler;
        for (Slot slot : h.slots) {
            if (slot.inventory != mc.player.getInventory()) continue;

            ItemStack s = slot.getStack();
            if (s.isEmpty() || !trash.contains(s.getItem())) continue;

            mc.interactionManager.clickSlot(h.syncId, slot.id, 1, SlotActionType.THROW, mc.player);
            return true;
        }
        return false;
    }

    // ==================== 界面点击 ====================

    public void click(ScreenHandler h, int slot, int button, SlotActionType type) {
        mc.interactionManager.clickSlot(h.syncId, slot, button, type, mc.player);
    }

    // ==================== 槽位换算 ====================

    /** 玩家背包 index(0~35) → 工作台界面槽位。 */
    public int slotCrafting(int i) {
        return i < 9 ? i + 37 : i + 1;
    }

    /** 玩家背包 index(0~35) → 潜影盒界面槽位。 */
    public int slotShulker(int i) {
        return i < 9 ? i + 54 : i + 18;
    }

    /** 玩家背包 index(0~35) → 3 行容器（末影箱）界面槽位。 */
    public int slotContainer(int i) {
        return i < 9 ? i + 54 : i + 18;
    }

    /** 玩家背包 index(0~35) → 玩家自身界面槽位。 */
    public int slotPlayerScreen(int i) {
        return i < 9 ? i + 36 : i;
    }

    // ==================== 钻石压块 ====================

    public int countDiamonds(CraftingScreenHandler h) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.getItem() == Items.DIAMOND) n += s.getCount();
        }
        for (int i = 1; i <= 9; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.getItem() == Items.DIAMOND) n += s.getCount();
        }
        return n;
    }

    public boolean gridHasItem(CraftingScreenHandler h) {
        for (int i = 1; i <= 9; i++) {
            if (!h.getSlot(i).getStack().isEmpty()) return true;
        }
        return false;
    }

    public void clearGrid(CraftingScreenHandler h) {
        for (int i = 1; i <= 9; i++) {
            if (!h.getSlot(i).getStack().isEmpty()) {
                click(h, i, 0, SlotActionType.QUICK_MOVE);
            }
        }
    }

    /**
     * 把背包里的钻石合并到光标，右键铺满 3x3 合成格，剩余放回。
     *
     * <p>先拿最大的一堆（>=9 时直接够用），避免“先拿了小堆、遇到大堆又合并不进去”
     * 导致光标不足 9 个而误判无法合成。光标数量直接读 {@code getCursorStack()}。
     */
    public boolean fillGrid(CraftingScreenHandler h) {
        if (!h.getCursorStack().isEmpty()) {
            returnCursor(h);
        }

        int best = findLargestItem(Items.DIAMOND);
        if (best < 0) return false;

        if (mc.player.getInventory().getStack(best).getCount() >= 9) {
            click(h, slotCrafting(best), 0, SlotActionType.PICKUP);
        } else {
            // 所有堆都不到 9，按顺序合并
            for (int i = 0; i < 36; i++) {
                ItemStack s = mc.player.getInventory().getStack(i);
                if (s.getItem() != Items.DIAMOND) continue;

                int carried = h.getCursorStack().getCount();
                if (carried == 0 || carried + s.getCount() <= 64) {
                    click(h, slotCrafting(i), 0, SlotActionType.PICKUP);
                }
            }
        }

        if (h.getCursorStack().getCount() < 9) {
            returnCursor(h);
            return false;
        }

        for (int i = 1; i <= 9; i++) {
            click(h, i, 1, SlotActionType.PICKUP);
        }

        returnCursor(h);
        return true;
    }

    /** 把光标上的物品放回背包（优先空槽，其次钻石槽，最后才丢弃）。 */
    private void returnCursor(CraftingScreenHandler h) {
        if (h.getCursorStack().isEmpty()) return;

        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) {
                click(h, slotCrafting(i), 0, SlotActionType.PICKUP);
                return;
            }
        }

        for (int i = 0; i < 36; i++) {
            if (mc.player.getInventory().getStack(i).getItem() == Items.DIAMOND) {
                click(h, slotCrafting(i), 0, SlotActionType.PICKUP);
                return;
            }
        }

        click(h, -999, 0, SlotActionType.PICKUP);
    }

    public boolean dropLargestDiamond(CraftingScreenHandler h) {
        int best = findLargestItem(Items.DIAMOND);
        if (best < 0) return false;
        click(h, slotCrafting(best), 1, SlotActionType.THROW);
        module.info("背包已满，丢弃一组钻石腾出空间");
        return true;
    }

    // ==================== 潜影盒判定 ====================

    public boolean isShulkerBox(ItemStack s) {
        return !s.isEmpty()
                && s.getItem() instanceof BlockItem bi
                && bi.getBlock() instanceof ShulkerBoxBlock;
    }

    public boolean isBoxEmpty(ItemStack s) {
        var c = s.get(DataComponentTypes.CONTAINER);
        return c == null || !c.iterateNonEmpty().iterator().hasNext();
    }

    /** 盒子 27 槽全部满堆叠（挖矿产物都能堆到 64）。 */
    public boolean isBoxFull(ItemStack s) {
        var c = s.get(DataComponentTypes.CONTAINER);
        if (c == null) return false;

        int n = 0;
        for (ItemStack inner : c.iterateNonEmpty()) {
            n++;
            if (inner.getCount() < 64) return false;
        }
        return n >= 27;
    }

    public boolean isBoxFull(ShulkerBoxScreenHandler h) {
        for (int i = 0; i < 27; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.isEmpty() || s.getCount() < 64) return false;
        }
        return true;
    }

    /** 潜影盒里是否含附魔之瓶（修镐补给盒）。 */
    public boolean isBoxWithBottle(ItemStack s) {
        if (!isShulkerBox(s)) return false;

        var c = s.get(DataComponentTypes.CONTAINER);
        if (c == null) return false;

        for (ItemStack inner : c.iterateNonEmpty()) {
            if (inner.getItem() == Items.EXPERIENCE_BOTTLE) return true;
        }
        return false;
    }

    public int findBoxWithBottleInInv() {
        for (int i = 0; i < 36; i++) {
            if (isBoxWithBottle(mc.player.getInventory().getStack(i))) return i;
        }
        return -1;
    }

    public int findBoxWithBottleInEc(GenericContainerScreenHandler h) {
        for (int i = 0; i < 27; i++) {
            if (isBoxWithBottle(h.getSlot(i).getStack())) return i;
        }
        return -1;
    }

    public int findBottleSlotInBox(ShulkerBoxScreenHandler h) {
        for (int i = 0; i < 27; i++) {
            if (h.getSlot(i).getStack().getItem() == Items.EXPERIENCE_BOTTLE) return i;
        }
        return -1;
    }

    /** 开启自动压块时目标物只有钻石块；关闭压块时才允许散装钻石。 */
    public boolean isTargetItem(Item item) {
        if (module.cfg.mode.get() == MiningMode.DIAMOND) {
            if (module.cfg.autoCompress.get()) return item == Items.DIAMOND_BLOCK;
            return item == Items.DIAMOND || item == Items.DIAMOND_BLOCK;
        }
        return item == Items.ANCIENT_DEBRIS;
    }

    public boolean isBoxAllTarget(ItemStack s) {
        var c = s.get(DataComponentTypes.CONTAINER);
        if (c == null) return true;
        for (ItemStack inner : c.iterateNonEmpty()) {
            if (!isTargetItem(inner.getItem())) return false;
        }
        return true;
    }

    /** 盒子内目标物总数；-1 表示混装。 */
    public int boxTargetCount(ItemStack s) {
        var c = s.get(DataComponentTypes.CONTAINER);
        if (c == null) return 0;
        int n = 0;
        for (ItemStack inner : c.iterateNonEmpty()) {
            if (!isTargetItem(inner.getItem())) return -1;
            n += inner.getCount();
        }
        return n;
    }

    public int findTargetInvSlot() {
        if (module.cfg.mode.get() == MiningMode.DIAMOND) {
            if (module.cfg.autoCompress.get()) return findItem(Items.DIAMOND_BLOCK);

            int block = findItem(Items.DIAMOND_BLOCK);
            if (block >= 0) return block;
            return findItem(Items.DIAMOND);
        }
        return findItem(Items.ANCIENT_DEBRIS);
    }

    // ==================== 选盒 ====================

    /** 优先“全目标物且最多”的半满盒，其次空盒。 */
    public int findBoxSlot() {
        int bestEmpty = -1;
        int bestPartial = -1;
        int bestCount = -1;

        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isShulkerBox(s)) continue;
            if (isBoxFull(s)) continue;

            if (isBoxEmpty(s)) {
                if (bestEmpty < 0) bestEmpty = i;
                continue;
            }

            if (isBoxAllTarget(s)) {
                int n = boxTargetCount(s);
                if (n > bestCount) {
                    bestCount = n;
                    bestPartial = i;
                }
            }
        }

        return bestPartial >= 0 ? bestPartial : bestEmpty;
    }

    public int findUsableBoxInInv() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isShulkerBox(s) || isBoxFull(s)) continue;
            if (isBoxEmpty(s) || isBoxAllTarget(s)) return i;
        }
        return -1;
    }

    /** 只找全空的潜影盒（末影箱补盒用）。 */
    public int findEmptyBoxInInv() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isShulkerBox(s) && isBoxEmpty(s)) return i;
        }
        return -1;
    }

    public boolean hasFullBox() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (isShulkerBox(s) && isBoxFull(s)) return true;
        }
        return false;
    }

    public int findFullBoxSlot() {
        for (int i = 0; i < 36; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!isShulkerBox(s) || !isBoxFull(s)) continue;
            if (isBoxAllTarget(s)) return i;
        }
        return -1;
    }

    public int findEmptyEcSlot(GenericContainerScreenHandler h) {
        for (int i = 0; i < 27; i++) {
            if (h.getSlot(i).getStack().isEmpty()) return i;
        }
        return -1;
    }

    /** 末影箱里只取全空的潜影盒，半满盒不再取。 */
    public int findUsableBoxInEc(GenericContainerScreenHandler h) {
        for (int i = 0; i < 27; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (isShulkerBox(s) && isBoxEmpty(s)) return i;
        }
        return -1;
    }
}
