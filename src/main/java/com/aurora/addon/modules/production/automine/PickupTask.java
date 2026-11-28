package com.aurora.addon.modules.production.automine;

import com.aurora.addon.modules.production.AutoMine;
import net.minecraft.client.MinecraftClient;

/**
 * 掉落物拾取任务。
 *
 * <p>参考找鞘翅插件的 #pickup 确认方式：先用背包计数作基线，发出拾取指令后
 * 只要计数增加就判定成功；超过设定 tick 没捡到就重发，最多 5 次。
 */
public class PickupTask {

    public enum Kind { BOX, TABLE, EC }

    public enum Status { WAITING, DONE, FAILED }

    private static final String BOX_COMMAND = "#pickup minecraft:shulker_box minecraft:white_shulker_box minecraft:orange_shulker_box minecraft:magenta_shulker_box minecraft:light_blue_shulker_box minecraft:yellow_shulker_box minecraft:lime_shulker_box minecraft:pink_shulker_box minecraft:gray_shulker_box minecraft:light_gray_shulker_box minecraft:cyan_shulker_box minecraft:purple_shulker_box minecraft:blue_shulker_box minecraft:brown_shulker_box minecraft:green_shulker_box minecraft:red_shulker_box minecraft:black_shulker_box";

    private static final int MAX_RETRIES = 5;

    private final AutoMine module;
    private final MinecraftClient mc = MinecraftClient.getInstance();

    private Kind kind;
    private int base;
    private int ticks;
    private int retries;
    private boolean started;

    public PickupTask(AutoMine module) {
        this.module = module;
    }

    public boolean isStarted() {
        return started;
    }

    public Kind kind() {
        return kind;
    }

    public void reset() {
        started = false;
        kind = null;
        ticks = 0;
        retries = 0;
    }

    public void start(Kind kind) {
        this.kind = kind;
        this.base = count(kind);
        this.ticks = 0;
        this.retries = 0;
        this.started = true;
    }

    public Status tick() {
        if (!started || kind == null) return Status.FAILED;

        // 第一次（以及每次超时重发）先关界面再发指令
        if (ticks == 0) {
            if (mc.currentScreen != null && mc.player != null) mc.player.closeHandledScreen();
            module.baritone.send(command(kind));
            ticks = 1;
            return Status.WAITING;
        }

        if (count(kind) > base) {
            module.baritone.stop();
            started = false;
            return Status.DONE;
        }

        ticks++;
        if (ticks > module.cfg.pickupTimeout.get()) {
            if (++retries >= MAX_RETRIES) {
                module.baritone.stop();
                started = false;
                return Status.FAILED;
            }
            ticks = 0;
        }

        return Status.WAITING;
    }

    private int count(Kind kind) {
        return switch (kind) {
            case BOX -> module.inv.countShulkerBoxes();
            case TABLE -> module.inv.countItem(net.minecraft.item.Items.CRAFTING_TABLE);
            case EC -> module.inv.countItem(net.minecraft.item.Items.ENDER_CHEST);
        };
    }

    private String command(Kind kind) {
        return switch (kind) {
            case BOX -> BOX_COMMAND;
            case TABLE -> "#pickup minecraft:crafting_table";
            case EC -> "#pickup minecraft:ender_chest";
        };
    }
}
