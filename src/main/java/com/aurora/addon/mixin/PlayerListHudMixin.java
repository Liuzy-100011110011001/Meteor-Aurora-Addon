package com.aurora.addon.mixin;

import com.aurora.addon.modules.other.FakeChatFor3C3U;
import com.mojang.authlib.GameProfile;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.text.OrderedText;
import net.minecraft.world.GameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Mixin(PlayerListHud.class)
public class PlayerListHudMixin {

    private static final Comparator<PlayerListEntry> ENTRY_ORDERING = Comparator
            .comparingInt((PlayerListEntry entry) -> -entry.getListOrder())
            .thenComparingInt((PlayerListEntry entry) -> entry.getGameMode() == GameMode.SPECTATOR ? 1 : 0)
            .thenComparing((PlayerListEntry entry) -> entry.getScoreboardTeam() != null ? entry.getScoreboardTeam().getName() : "")
            .thenComparing((PlayerListEntry entry) -> entry.getProfile().name(), String::compareToIgnoreCase);

    @Inject(method = "collectPlayerEntries", at = @At("RETURN"), cancellable = true)
    private void onCollectPlayerEntries(CallbackInfoReturnable<List<PlayerListEntry>> cir) {
        FakeChatFor3C3U module = Modules.get().get(FakeChatFor3C3U.class);
        MinecraftClient mc = MinecraftClient.getInstance();

        if (module == null || !module.isActive() || !module.fakePlayerList.get() || mc.player == null) {
            return;
        }

        List<String> fakes = new ArrayList<>(FakeChatFor3C3U.remotePlayerList);
        if (fakes.isEmpty()) return;

        int minPing = module.delayMin.get();
        int maxPing = module.delayMax.get();
        int range = maxPing - minPing + 1;
        if (range < 1) range = 1;

        List<PlayerListEntry> newList = new ArrayList<>();

        for (String fakeName : fakes) {
            // 【核心修改】回归原版真实的离线 UUID，抛弃强制预设 UUID
            UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + fakeName).getBytes());
            GameProfile profile = new GameProfile(uuid, fakeName);

            PlayerListEntry fakeEntry = new PlayerListEntry(profile, false);
            ((PlayerListEntryInvoker) fakeEntry).invokeSetGameMode(GameMode.SURVIVAL);

            int fakePing = minPing + (Math.abs(fakeName.hashCode()) % range);
            ((PlayerListEntryInvoker) fakeEntry).invokeSetLatency(fakePing);

            newList.add(fakeEntry);
        }

        newList.sort(ENTRY_ORDERING);

        int limit = Math.min(newList.size(), 80);
        newList = new ArrayList<>(newList.subList(0, limit));

        cir.setReturnValue(newList);
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/DrawContext;drawTextWithShadow(Lnet/minecraft/client/font/TextRenderer;Lnet/minecraft/text/OrderedText;III)V"))
    private void redirectDrawText(DrawContext context, TextRenderer textRenderer, OrderedText text, int x, int y, int color) {
        StringBuilder sb = new StringBuilder();
        text.accept((index, style, codePoint) -> {
            sb.appendCodePoint(codePoint);
            return true;
        });

        if (sb.toString().equals("===LINE===")) {
            int screenWidth = context.getScaledWindowWidth();
            int lineWidth = 250;
            int startX = screenWidth / 2 - lineWidth / 2;

            int halfWidth = lineWidth / 2;
            for (int i = 0; i < lineWidth; i++) {
                int v;
                if (i < halfWidth) {
                    float t = (float) i / halfWidth;
                    v = (int) (192 * t);
                } else {
                    float t = (float) (i - halfWidth) / (lineWidth - halfWidth);
                    v = (int) (192 - 192 * t);
                }

                int argb = 0xFF000000 | (v << 16) | (v << 8) | v;
                context.fill(startX + i, y + 4, startX + i + 1, y + 5, argb);
            }
            return;
        }

        context.drawTextWithShadow(textRenderer, text, x, y, color);
    }
}