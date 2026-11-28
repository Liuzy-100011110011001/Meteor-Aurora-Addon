package com.aurora.addon.mixin;

import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(WTextBox.class)
public interface WTextBoxAccessor {
    @Accessor("text")
    String getText();
}