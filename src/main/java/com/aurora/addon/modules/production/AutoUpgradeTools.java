package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.ItemListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.ingame.SmithingScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.SmithingScreenHandler;
import net.minecraft.screen.slot.SlotActionType;

import java.util.ArrayList;
import java.util.List;

public class AutoUpgradeTools extends Module {

    // 锻造台槽位索引（Yarn 1.21.x）
    private static final int SLOT_TEMPLATE  = 0;
    private static final int SLOT_EQUIPMENT = 1;
    private static final int SLOT_MATERIAL  = 2;
    private static final int SLOT_OUTPUT    = 3;

    // 玩家背包在 SmithingScreenHandler 中的起始索引
    private static final int PLAYER_INV_START = 4;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ---------- 升级白名单：只允许钻石装备，设置界面中也只显示钻石装备 ----------
    private final Setting<List<Item>> upgradeWhitelist =
            sgGeneral.add(new ItemListSetting.Builder()
                    .name("升级白名单")
                    .description("只允许白名单中的钻石装备被自动放入装备槽升级。")
                    .defaultValue(getDefaultDiamondEquipment())
                    .filter(this::isDiamondEquipment)   // 关键：限制可选物品仅为钻石装备
                    .build()
            );

    private final Setting<Boolean> keepOneTemplate =
            sgGeneral.add(new BoolSetting.Builder()
                    .name("保留一个模板")
                    .description("保留最后一个下界合金升级模板。只剩 1 个时不消耗，并关闭界面。")
                    .defaultValue(true)
                    .build()
            );

    private final Setting<Boolean> notifyOnMissing =
            sgGeneral.add(new BoolSetting.Builder()
                    .name("材料不足提示")
                    .description("材料不足或触发保留规则时，在聊天栏发送提示。")
                    .defaultValue(true)
                    .build()
            );

    private final Setting<Boolean> autoDisable =
            sgGeneral.add(new BoolSetting.Builder()
                    .name("自动关闭模块")
                    .description("退出锻造界面时自动关闭本模块。")
                    .defaultValue(false)
                    .build()
            );

    private final Setting<Integer> delayTicks =
            sgGeneral.add(new IntSetting.Builder()
                    .name("操作间隔")
                    .description("两次自动操作之间的最小 tick 间隔。")
                    .defaultValue(1)
                    .min(0).max(10)
                    .sliderRange(0, 10)
                    .build()
            );

    private int cooldown = 0;
    private boolean wasInSmithing = false;

    public AutoUpgradeTools() {
        super(Aurora.CATEGORYPRODUCTION, "自动装备升级",
                "打开锻造台时自动将钻石装备升级为下界合金装备。");
    }

    @Override
    public void onActivate() {
        cooldown = 0;
        wasInSmithing = false;
    }

    @Override
    public void onDeactivate() {
        cooldown = 0;
        wasInSmithing = false;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        boolean inSmithing = mc.currentScreen instanceof SmithingScreen;

        if (wasInSmithing && !inSmithing) {
            if (autoDisable.get()) toggle();
            wasInSmithing = false;
            return;
        }
        wasInSmithing = inSmithing;

        if (!inSmithing) return;

        SmithingScreen screen = (SmithingScreen) mc.currentScreen;
        SmithingScreenHandler handler = screen.getScreenHandler();

        if (cooldown > 0) {
            cooldown--;
            return;
        }

        // 1. 输出槽有成品 → Shift 点击取出到背包
        ItemStack output = handler.getSlot(SLOT_OUTPUT).getStack();
        if (!output.isEmpty()) {
            quickMove(handler, SLOT_OUTPUT);
            cooldown = delayTicks.get();
            return;
        }

        // 2. 保留最后一个模板的检查
        int totalTemplates = countTemplates(handler);
        if (keepOneTemplate.get() && totalTemplates <= 1) {
            if (totalTemplates == 0) {
                notify("缺少下界合金升级锻造模板。");
            } else {
                notify("仅剩 1 个下界合金升级模板，已保留不使用。");
            }
            closeAndDisable();
            return;
        }

        // 3. 模板槽为空 → 从背包 Shift 点击模板
        ItemStack templateSlot = handler.getSlot(SLOT_TEMPLATE).getStack();
        if (templateSlot.isEmpty()) {
            if (!findAndQuickMove(handler, Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)) {
                notify("缺少下界合金升级锻造模板。");
                closeAndDisable();
                return;
            }
            cooldown = delayTicks.get();
            return;
        }
        if (!templateSlot.isOf(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)) {
            return; // 槽内为其他模板，不干预
        }

        // 4. 装备槽为空 → 从背包查找白名单内的钻石装备（含钻石矛）并 Shift 点击
        ItemStack equipmentSlot = handler.getSlot(SLOT_EQUIPMENT).getStack();
        if (equipmentSlot.isEmpty()) {
            if (!findWhitelistedDiamondEquipmentAndQuickMove(handler)) {
                notify("背包中没有白名单内可升级的钻石装备。");
                closeAndDisable();
                return;
            }
            cooldown = delayTicks.get();
            return;
        }
        if (!isAllowedForUpgrade(equipmentSlot)) {
            return;
        }

        // 5. 材料槽为空 → 从背包 Shift 点击下界合金锭
        ItemStack materialSlot = handler.getSlot(SLOT_MATERIAL).getStack();
        if (materialSlot.isEmpty()) {
            if (!findAndQuickMove(handler, Items.NETHERITE_INGOT)) {
                notify("缺少下界合金锭。");
                closeAndDisable();
                return;
            }
            cooldown = delayTicks.get();
        }
        // 材料槽已有下界合金锭 → 等待原版逻辑生成输出，下一 tick 取出
    }

    // ---------- 槽位操作核心 ----------

    private void quickMove(SmithingScreenHandler handler, int slotId) {
        if (mc.interactionManager == null || mc.player == null) return;
        mc.interactionManager.clickSlot(
                handler.syncId,
                slotId,
                0,
                SlotActionType.QUICK_MOVE,
                mc.player
        );
    }

    private boolean findAndQuickMove(SmithingScreenHandler handler, Item item) {
        int end = handler.slots.size();
        for (int i = PLAYER_INV_START; i < end; i++) {
            ItemStack stack = handler.getSlot(i).getStack();
            if (stack.isOf(item)) {
                quickMove(handler, i);
                return true;
            }
        }
        return false;
    }

    /**
     * 在玩家背包中查找“白名单内且属于钻石装备”的物品，并对找到的槽位执行 QUICK_MOVE。
     */
    private boolean findWhitelistedDiamondEquipmentAndQuickMove(SmithingScreenHandler handler) {
        int end = handler.slots.size();
        for (int i = PLAYER_INV_START; i < end; i++) {
            ItemStack stack = handler.getSlot(i).getStack();
            if (isAllowedForUpgrade(stack)) {
                quickMove(handler, i);
                return true;
            }
        }
        return false;
    }

    // ---------- 白名单 & 物品判定 ----------

    /**
     * 构建默认的白名单列表：全部可升级的钻石工具、武器和盔甲，包含钻石矛。
     */
    private static List<Item> getDefaultDiamondEquipment() {
        List<Item> list = new ArrayList<>();
        list.add(Items.DIAMOND_SWORD);
        list.add(Items.DIAMOND_PICKAXE);
        list.add(Items.DIAMOND_AXE);
        list.add(Items.DIAMOND_SHOVEL);
        list.add(Items.DIAMOND_HOE);
        list.add(Items.DIAMOND_SPEAR);      // 钻石矛
        list.add(Items.DIAMOND_HELMET);
        list.add(Items.DIAMOND_CHESTPLATE);
        list.add(Items.DIAMOND_LEGGINGS);
        list.add(Items.DIAMOND_BOOTS);
        return list;
    }

    /**
     * 物品是否允许被自动放入装备槽升级：
     * 1. 必须是钻石装备（工具/武器/盔甲，含钻石矛）；
     * 2. 必须在“升级白名单”中。
     */
    private boolean isAllowedForUpgrade(ItemStack stack) {
        if (stack.isEmpty()) return false;
        Item item = stack.getItem();
        return isDiamondEquipment(item) && upgradeWhitelist.get().contains(item);
    }

    /**
     * 判断物品是否属于钻石装备（用于白名单过滤和升级判定）。
     */
    private boolean isDiamondEquipment(Item item) {
        return item == Items.DIAMOND_SWORD
                || item == Items.DIAMOND_PICKAXE
                || item == Items.DIAMOND_AXE
                || item == Items.DIAMOND_SHOVEL
                || item == Items.DIAMOND_HOE
                || item == Items.DIAMOND_SPEAR
                || item == Items.DIAMOND_HELMET
                || item == Items.DIAMOND_CHESTPLATE
                || item == Items.DIAMOND_LEGGINGS
                || item == Items.DIAMOND_BOOTS;
    }

    // ---------- 工具方法 ----------

    private void closeAndDisable() {
        if (mc.player != null) mc.player.closeHandledScreen();
        wasInSmithing = false;
        cooldown = 0;
        if (autoDisable.get()) toggle();
    }

    private int countTemplates(SmithingScreenHandler handler) {
        int count = 0;
        for (int i = 0; i < handler.slots.size(); i++) {
            ItemStack stack = handler.getSlot(i).getStack();
            if (stack.isOf(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private void notify(String message) {
        if (notifyOnMissing.get()) info(message);
    }
}