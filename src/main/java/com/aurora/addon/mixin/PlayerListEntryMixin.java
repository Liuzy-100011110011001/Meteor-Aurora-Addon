package com.aurora.addon.mixin;

import com.aurora.addon.modules.other.FakeChatFor3C3U;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.PlayerListEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerListEntry.class)
public class PlayerListEntryMixin {

    @Inject(method = "getLatency", at = @At("HEAD"), cancellable = true)
    private void onGetLatency(CallbackInfoReturnable<Integer> cir) {
        FakeChatFor3C3U module = Modules.get().get(FakeChatFor3C3U.class);
        if (module != null && module.isActive() && module.fakeDelay.get()) {
            MinecraftClient mc = MinecraftClient.getInstance();
            PlayerListEntry self = (PlayerListEntry) (Object) this;

            // 修正为 1.21.x 中 GameProfile 的 id() 方法
            if (mc.player != null && self.getProfile() != null && self.getProfile().id() != null) {
                if (self.getProfile().id().equals(mc.player.getUuid())) {
                    cir.setReturnValue(FakeChatFor3C3U.fakePingValue);
                }
            }
        }
    }
}