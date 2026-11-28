package com.aurora.addon.mixin;

import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.ChatHudLine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

@Mixin(ChatHud.class)
public interface ChatHudAccessor {
    @Accessor("messages")
    List<ChatHudLine> getMessages();

    // 调用原版 private refresh()，从 messages 完整重建 visibleMessages
    // 换行、颜色、指示器、缩进全部按原版逻辑处理
    @Invoker("refresh")
    void invokeRefresh();
}