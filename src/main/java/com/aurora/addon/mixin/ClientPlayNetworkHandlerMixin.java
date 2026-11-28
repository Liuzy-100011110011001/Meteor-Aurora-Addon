package com.aurora.addon.mixin;

import com.aurora.addon.modules.other.BetterChat;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.network.packet.s2c.play.ChatMessageS2CPacket;
import net.minecraft.network.packet.s2c.play.GameMessageS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.UUID;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {

    // ---------- Baritone 指令拦截（发送端）----------
    @Inject(method = "sendChatMessage", at = @At("HEAD"), cancellable = true)
    private void aurora$onSendChatMessage(String content, CallbackInfo ci) {
        BetterChat module = BetterChat.INSTANCE;
        if (module == null || !module.isActive()) return;

        if (module.baritoneProtect.get() && content.startsWith("#")) {
            module.echoBlocked("已拦截 Baritone 指令", content);
            ci.cancel();
        }
    }

    // ---------- 系统消息（GameMessageS2CPacket）—— 仅做关键字过滤 ----------
    @Inject(method = "onGameMessage", at = @At("HEAD"), cancellable = true)
    private void aurora$onGameMessage(GameMessageS2CPacket packet, CallbackInfo ci) {
        BetterChat module = BetterChat.INSTANCE;
        if (module == null || !module.isActive()) return;

        if (module.blockByKeyword.get()) {
            String text = packet.content().getString();
            for (String kw : module.blockedKeywords.get()) {
                if (!kw.isEmpty() && text.contains(kw)) {
                    ci.cancel();
                    return;
                }
            }
        }
        // 1.21 的 GameMessageS2CPacket 没有 sender()，无法按玩家屏蔽
    }
}