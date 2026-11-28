package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;

public class AttackHelper extends Module {
    public enum DrinkTrigger {
        ON_BAD_OMEN_LOST("不祥之兆消失时"),
        ON_RAID_OMEN_LOST("袭击之兆消失时");

        private final String title;

        DrinkTrigger(String title) {
            this.title = title;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    // 喝药状态机
    private enum DrinkState {
        IDLE,        // 空闲
        SWITCHING,   // 正在切换槽位（等待1 tick同步）
        USING,       // 正在按住右键使用物品
        RELEASING    // 使用完成，等待松开右键后的同步
    }

    private final SettingGroup sgGeneral = settings.createGroup("通用");
    private final SettingGroup sgAttack = settings.createGroup("攻击");

    // ---------- 自动喝药 ----------
    private final Setting<Boolean> drinkPotion = sgGeneral.add(new BoolSetting.Builder()
            .name("自动喝不祥药水")
            .description("在选择的时机自动饮用不祥之瓶")
            .defaultValue(true)
            .build()
    );

    private final Setting<DrinkTrigger> drinkTrigger = sgGeneral.add(new EnumSetting.Builder<DrinkTrigger>()
            .name("喝药时机")
            .description("选择触发喝药的条件")
            .defaultValue(DrinkTrigger.ON_BAD_OMEN_LOST)
            .build()
    );

    private final Setting<Integer> drinkDelay = sgGeneral.add(new IntSetting.Builder()
            .name("喝药延迟")
            .description("满足条件后等待多少 tick 再执行（1秒=20 tick）")
            .defaultValue(10)
            .min(0)
            .sliderMax(400)
            .build()
    );

    // ---------- 自动攻击 ----------
    private final Setting<Boolean> autoAttack = sgAttack.add(new BoolSetting.Builder()
            .name("自动左键攻击")
            .description("按设定间隔自动模拟左键点击（单位：tick）")
            .defaultValue(true)
            .build()
    );

    private final Setting<Integer> attackInterval = sgAttack.add(new IntSetting.Builder()
            .name("攻击间隔")
            .description("每次左键点击的间隔（单位：tick）")
            .defaultValue(16)
            .min(1)
            .sliderMax(60)
            .build()
    );

    private final Setting<Boolean> autoSwitchWeapon = sgAttack.add(new BoolSetting.Builder()
            .name("自动切换武器")
            .description("攻击时自动切换到剑")
            .defaultValue(true)
            .build()
    );

    private int attackTimer = 0;
    private int drinkDelayTimer = 0;
    private boolean isDrinkDelaying = false;

    // 喝药状态机字段
    private DrinkState drinkState = DrinkState.IDLE;
    private int drinkStateTimer = 0;

    public AttackHelper() {

        super(Aurora.CATEGORYPRODUCTION, "袭击辅助", "帮助你挂机袭击塔");
    }

    @Override
    public void onActivate() {
        attackTimer = 0;
        drinkDelayTimer = 0;
        isDrinkDelaying = false;
        resetDrinkState();
    }

    @Override
    public void onDeactivate() {
        // 确保模块关闭时松开右键
        if (mc.options != null) {
            mc.options.useKey.setPressed(false);
        }
        resetDrinkState();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        // 驱动喝药状态机
        tickDrinkState();

        // 喝药触发（仅在空闲时检查）
        if (drinkPotion.get() && drinkState == DrinkState.IDLE) {
            handleDrinkPotion();
        }

        // 攻击逻辑：喝药期间暂停攻击
        if (autoAttack.get()) {
            if (drinkState != DrinkState.IDLE) {
                return;
            }

            attackTimer++;
            if (attackTimer >= attackInterval.get()) {
                attackTimer = 0;
                trySwitchToSword();
                Utils.leftClick();
            }
        }
    }

    private void handleDrinkPotion() {
        boolean shouldDrink = false;
        switch (drinkTrigger.get()) {
            case ON_BAD_OMEN_LOST:
                shouldDrink = !mc.player.hasStatusEffect(StatusEffects.BAD_OMEN);
                break;
            case ON_RAID_OMEN_LOST:
                shouldDrink = !mc.player.hasStatusEffect(StatusEffects.RAID_OMEN);
                break;
        }

        if (shouldDrink) {
            if (!isDrinkDelaying) {
                isDrinkDelaying = true;
                drinkDelayTimer = 0;
            }
            drinkDelayTimer++;
            if (drinkDelayTimer >= drinkDelay.get()) {
                isDrinkDelaying = false;
                drinkDelayTimer = 0;
                startDrink();
            }
        } else {
            isDrinkDelaying = false;
            drinkDelayTimer = 0;
        }
    }

    /**
     * 开始喝药流程：查找快捷栏药水，切换到该槽位，准备使用。
     */
    private void startDrink() {
        if (mc.player == null) return;
        if (drinkState != DrinkState.IDLE) return;

        // 只查找快捷栏中的不祥之瓶
        FindItemResult result = InvUtils.findInHotbar(Items.OMINOUS_BOTTLE);
        if (!result.found()) return;

        int currentSlot = mc.player.getInventory().getSelectedSlot();
        int bottleSlot = result.slot(); // 0-8

        if (bottleSlot != currentSlot) {
            // 模拟玩家按数字键切换槽位
            mc.player.getInventory().setSelectedSlot(bottleSlot);
            mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(bottleSlot));
            drinkState = DrinkState.SWITCHING;
            drinkStateTimer = 0;
        } else {
            // 已经在手上，直接开始使用
            startUsingItem();
        }
    }

    /**
     * 喝药状态机，每 tick 驱动一次。
     */
    private void tickDrinkState() {
        if (mc.player == null) return;

        switch (drinkState) {
            case SWITCHING:
                // 等待 1 tick，让槽位切换同步到服务端
                drinkStateTimer++;
                if (drinkStateTimer >= 1) {
                    startUsingItem();
                }
                break;

            case USING:
                // 检查是否还在使用物品。使用完成时 isUsingItem() 会变为 false
                if (!mc.player.isUsingItem()) {
                    finishDrink();
                }
                break;

            case RELEASING:
                // 等待几个 tick 确保释放包已发送、效果已应用
                drinkStateTimer++;
                if (drinkStateTimer >= 5) {
                    resetDrinkState();
                }
                break;

            case IDLE:
            default:
                break;
        }
    }

    /**
     * 开始使用物品：模拟玩家按住右键。
     */
    private void startUsingItem() {
        if (mc.player == null) return;

        // 确认手中确实是不祥之瓶
        ItemStack mainHand = mc.player.getInventory().getStack(mc.player.getInventory().getSelectedSlot());
        if (mainHand.getItem() != Items.OMINOUS_BOTTLE) {
            resetDrinkState();
            return;
        }

        // 模拟玩家按住右键
        mc.options.useKey.setPressed(true);
        // 立即触发一次交互，开始使用物品（客户端会发送 PlayerInteractItemC2SPacket）
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);

        drinkState = DrinkState.USING;
    }

    /**
     * 使用完成：松开右键，客户端会自动发送 RELEASE_USE_ITEM。
     */
    private void finishDrink() {
        if (mc.options != null) {
            mc.options.useKey.setPressed(false);
        }
        drinkState = DrinkState.RELEASING;
        drinkStateTimer = 0;
    }

    private void resetDrinkState() {
        if (mc.options != null) {
            mc.options.useKey.setPressed(false);
        }
        drinkState = DrinkState.IDLE;
        drinkStateTimer = 0;
    }

    // 自动切换快捷栏（保持原逻辑）
    private void trySwitchToSword() {
        if (!autoSwitchWeapon.get()) return;

        int selected = mc.player.getInventory().getSelectedSlot();
        ItemStack mainHand = mc.player.getInventory().getStack(selected);
        // 跳过
        if (mainHand.isIn(ItemTags.SWORDS)) return;

        // 切换快捷栏
        for (int i = 0; i < 9; i++) {
            if (i == selected) continue;
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (stack.isIn(ItemTags.SWORDS)) {
                InvUtils.swap(i, false); // 交换到主手
                return;
            }
        }
    }
}
