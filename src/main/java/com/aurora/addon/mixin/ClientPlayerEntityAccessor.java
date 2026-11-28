package com.aurora.addon.mixin;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.PlayerInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 暴露 {@link ClientPlayerEntity} 的私有移动状态字段，供 KillAura 的
 * RotationManager（syncClientRotation）与 GhostHand（flushForInventoryAction）使用。
 */
@Mixin(ClientPlayerEntity.class)
public interface ClientPlayerEntityAccessor {
    @Accessor("lastYawClient")
    void setLastYawClient(float yaw);

    @Accessor("lastPitchClient")
    void setLastPitchClient(float pitch);

    @Accessor("lastPlayerInput")
    void setLastPlayerInput(PlayerInput input);
}
