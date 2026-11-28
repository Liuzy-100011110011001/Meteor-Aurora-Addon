package com.aurora.addon.modules.production;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;

import java.util.ArrayList;
import java.util.List;

public class AFKMode extends Module {

    private final SettingGroup sg = settings.getDefaultGroup();

    private final Setting<Integer> afkTimeout = sg.add(new IntSetting.Builder()
            .name("AFK 触发时间（秒）")
            .description("超过此时间自动开始 AFK 模式")
            .defaultValue(300)
            .min(10)
            .sliderMax(3600)
            .build()
    );

    // ***** 修改：使用 ModuleListSetting，直接选取模块（多选） *****
    private final Setting<List<Module>> modulesToEnable = sg.add(new ModuleListSetting.Builder()
            .name("AFK 时自动开启的模块")
            .description("AFK 时自动开启这些模块（多选）")
            .defaultValue(
                    List.of(
                            Modules.get().get("auto-totem"),
                            Modules.get().get("auto-log"),
                            Modules.get().get("auto-eat")
                    )
            )
            .build()
    );

    // ***** 修改：使用 ModuleListSetting，直接选取模块（多选） *****
    private final Setting<List<Module>> modulesToCloseOnExit = sg.add(new ModuleListSetting.Builder()
            .name("AFK 模式关闭时强制关闭的模块")
            .description("退出 AFK 模式时强制关闭这些模块（多选）")
            .defaultValue(
                    List.of(
                            Modules.get().get("auto-log"),
                            Modules.get().get("auto-eat")
                    )
            )
            .build()
    );

    // 时间戳记录
    private long lastActiveTime = 0;
    private boolean isAfk = false;
    private final List<Module> activeAfkModules = new ArrayList<>();

    public AFKMode() {

        super(Aurora.CATEGORYPRODUCTION, "挂机辅助", "指定时间内无主动操作自动打开模块");
    }

    @Override
    public void onActivate() {
        resetState();
    }

    @Override
    public void onDeactivate() {
        closeModulesOnExit();
        activeAfkModules.clear();
        isAfk = false;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        // 检测玩家主动操作（包括鞘翅滑翔，视为活跃行为）
        boolean active = mc.options.forwardKey.isPressed()
                || mc.options.backKey.isPressed()
                || mc.options.leftKey.isPressed()
                || mc.options.rightKey.isPressed()
                || mc.options.jumpKey.isPressed()
                || mc.options.attackKey.isPressed()
                || mc.options.useKey.isPressed()
                || mc.player.isUsingItem()
                || mc.player.isGliding();

        long now = System.currentTimeMillis();

        if (active) {
            lastActiveTime = now;
            if (isAfk) {
                closeModulesOnExit();
                activeAfkModules.clear();
                isAfk = false;
            }
            return;
        }

        long elapsed = now - lastActiveTime;
        if (!isAfk && elapsed >= afkTimeout.get() * 1000L) {
            enterAfkMode();
        }
    }

    private void resetState() {
        lastActiveTime = System.currentTimeMillis();
        isAfk = false;
        activeAfkModules.clear();
    }

    private void enterAfkMode() {
        if (isAfk) return;
        isAfk = true;
        lastActiveTime = System.currentTimeMillis();

        // ***** 直接获取 Module 对象列表 *****
        List<Module> modules = modulesToEnable.get();
        if (modules.isEmpty()) {
            error("未选择任何模块，AFK 模式不会生效");
            return;
        }

        for (Module module : modules) {
            if (module == this) continue;
            if (!module.isActive()) {
                module.toggle();
                activeAfkModules.add(module);
                info("AFK 开启模块: " + module.title);
            } else {
                activeAfkModules.add(module);
            }
        }
    }

    private void closeModulesOnExit() {
        // ***** 直接获取 Module 对象列表 *****
        List<Module> toClose = modulesToCloseOnExit.get();
        if (toClose.isEmpty()) return;

        for (Module module : toClose) {
            if (module == this) continue;
            if (module.isActive()) {
                module.toggle();
                info("AFK 关闭模块: " + module.title);
            }
        }
    }
}
