package com.aurora.addon.mixin;

import com.aurora.addon.modules.other.BetterChat;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.MessageIndicator;
import net.minecraft.network.message.MessageSignatureData;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Mixin(ChatHud.class)
public class ChatHudMixin {

    // 匹配 <PlayerName> 格式的前缀，捕获玩家名
    private static final Pattern PLAYER_NAME_PATTERN = Pattern.compile("^<([a-zA-Z0-9_]{1,16})>");

    /**
     * 在消息被添加到聊天栏显示之前进行过滤。
     * 此时消息已经通过了所有网络层验证，取消显示不会影响聊天链。
     */
    @Inject(
            method = "addMessage(Lnet/minecraft/text/Text;Lnet/minecraft/network/message/MessageSignatureData;Lnet/minecraft/client/gui/hud/MessageIndicator;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void aurora$filterMessage(Text message, MessageSignatureData signature, MessageIndicator indicator, CallbackInfo ci) {
        BetterChat module = BetterChat.INSTANCE;
        if (module == null || !module.isActive()) return;

        String fullText = message.getString();

        // ---------- 1) 按关键字屏蔽 ----------
        if (module.blockByKeyword.get()) {
            List<String> keywords = module.blockedKeywords.get();
            for (String kw : keywords) {
                if (!kw.isEmpty() && fullText.contains(kw)) {
                    ci.cancel();
                    return;
                }
            }
        }

        // ---------- 2) 按玩家名屏蔽 ----------
        if (module.blockByPlayer.get()) {
            String senderName = extractPlayerName(fullText);
            if (senderName != null) {
                List<String> blockedPlayers = module.blockedPlayers.get();
                if (blockedPlayers.contains(senderName)) {
                    ci.cancel();
                    return;
                }
            }
        }
    }

    /**
     * 从 "<PlayerName> 消息" 格式的文本中提取玩家名。
     * 如果消息不是这种格式（例如系统消息），则返回 null。
     */
    private String extractPlayerName(String text) {
        Matcher matcher = PLAYER_NAME_PATTERN.matcher(text);
        if (matcher.find()) {
            return matcher.group(1); // 返回尖括号内的玩家名
        }
        return null;
    }
}