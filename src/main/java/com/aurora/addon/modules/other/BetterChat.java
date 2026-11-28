package com.aurora.addon.modules.other;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

import java.util.List;

public class BetterChat extends Module {
    public static BetterChat INSTANCE;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // ---- Baritone 指令保护 ----
    public final Setting<Boolean> baritoneProtect = sgGeneral.add(new BoolSetting.Builder()
            .name("Baritone指令保护")
            .description("拦截所有以 # 开头的聊天消息（Baritone 指令）")
            .defaultValue(false)
            .build()
    );

    public final Setting<Boolean> echoBlocked = sgGeneral.add(new BoolSetting.Builder()
            .name("回显拦截")
            .description("拦截消息时在聊天栏回显提示")
            .defaultValue(true)
            .build()
    );

    // ---- 关键字屏蔽 ----
    public final Setting<Boolean> blockByKeyword = sgGeneral.add(new BoolSetting.Builder()
            .name("关键字屏蔽")
            .description("屏蔽包含指定文字的消息")
            .defaultValue(false)
            .build()
    );

    public final Setting<List<String>> blockedKeywords = sgGeneral.add(new StringListSetting.Builder()
            .name("要屏蔽的文字")
            .description("要屏蔽的文字，包含即屏蔽")
            .defaultValue(List.of())
            .visible(blockByKeyword::get)
            .build()
    );

    // ---- 玩家屏蔽 ----
    public final Setting<Boolean> blockByPlayer = sgGeneral.add(new BoolSetting.Builder()
            .name("屏蔽玩家")
            .description("屏蔽指定玩家发送的消息")
            .defaultValue(false)
            .build()
    );

    public final Setting<List<String>> blockedPlayers = sgGeneral.add(new StringListSetting.Builder()
            .name("要屏蔽的玩家")
            .description("要屏蔽的玩家名")
            .defaultValue(List.of())
            .visible(blockByPlayer::get)
            .build()
    );

    public BetterChat() {
        super(Aurora.CATEGORYOTHER, "聊天扩展设置", "优化聊天体验");
        INSTANCE = this;
    }

    /** 由 Mixin 调用：回显一条被拦截的消息 */
    public void echoBlocked(String reason, String content) {
        if (!echoBlocked.get()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        info(reason + ": §7" + content);
    }
}