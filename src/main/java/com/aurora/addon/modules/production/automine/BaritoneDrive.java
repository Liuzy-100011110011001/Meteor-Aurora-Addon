package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.other.BetterChat;
import com.aurora.addon.modules.production.AutoMine;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;

/**
 * Baritone 聊天指令驱动。
 *
 * <p>沿用本工程既有做法（#mine / #goto / #pickup / #stop / #set），并集中记录
 * 已下发的 Y 范围，避免重复刷 #set。
 */
public class BaritoneDrive {

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    private int appliedMinY = Integer.MIN_VALUE;
    private int appliedMaxY = Integer.MIN_VALUE;

    public BaritoneDrive(AutoMine module) {
        this.module = module;
    }

    /** 聊天扩展是否拦截了所有 # 指令。 */
    public boolean isBlockedByChatProtection() {
        BetterChat chat = BetterChat.INSTANCE;
        return chat != null && chat.isActive() && chat.baritoneProtect.get();
    }

    public void send(String cmd) {
        if (mc.player == null || mc.player.networkHandler == null) return;
        mc.player.networkHandler.sendChatMessage(cmd);
        module.debug("→ " + cmd);
    }

    public void stop() {
        send("#stop");
    }

    public void mineDiamond() {
        send("#mine minecraft:diamond_ore minecraft:deepslate_diamond_ore");
    }

    public void mineDebris() {
        send("#mine minecraft:ancient_debris");
    }

    public void gotoBlock(BlockPos pos) {
        if (pos == null) return;
        send("#goto " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
    }

    public void applyYRange(int min, int max) {
        if (appliedMinY == min && appliedMaxY == max) return;
        appliedMinY = min;
        appliedMaxY = max;
        send("#set minYLevelWhileMining " + min);
        send("#set maxYLevelWhileMining " + max);
        module.debug("Y范围已切换：" + min + "~" + max);
    }

    public void resetYRange() {
        appliedMinY = Integer.MIN_VALUE;
        appliedMaxY = Integer.MIN_VALUE;
    }

    public void applyMiningSettings() {
        send("#set mineScanDroppedItems " + module.cfg.baritoneScan.get());
        send("#set avoidance true");
        send("#set mobAvoidanceRadius 12");
        send("#set mobAvoidanceCoefficient 5.0");
        send("#set mobSpawnerAvoidanceRadius 16");
    }

    public void restoreSettings() {
        send("#set autoTool true");
        send("#set minYLevelWhileMining 6");
        send("#set maxYLevelWhileMining 320");
        send("#set mineScanDroppedItems true");
    }
}
