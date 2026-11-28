package com.aurora.addon.modules.other;

import com.aurora.addon.Aurora;
import com.aurora.addon.gui.ChatHistoryEditorScreen;
import meteordevelopment.meteorclient.gui.GuiThemes;
import meteordevelopment.meteorclient.systems.modules.Module;
import net.minecraft.client.MinecraftClient;

public class EditableChatHistory extends Module {
    public EditableChatHistory() {
        super(Aurora.CATEGORYOTHER, "聊天栏编辑", "允许你编辑聊天栏中的内容");
    }

    @Override
    public void onActivate() {
        MinecraftClient.getInstance().setScreen(
                new ChatHistoryEditorScreen(GuiThemes.get(), "聊天历史编辑器")
        );
        toggle();
    }
}