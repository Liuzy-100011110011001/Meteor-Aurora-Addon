package com.aurora.addon.mixin;

/**
 * 修复了原版mc末地地形的 int 溢出问题
 * 可在环带查找鞘翅
 */

import com.seedfinding.mcbiome.layer.BoolBiomeLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Method;

@Mixin(targets = "com.seedfinding.mcbiome.layer.end.EndHeightLayer")
public abstract class EndHeightLayerMixin {

    private static Method GET_PARENT;

    static {
        try {
            Class<?> floatBiomeLayer = Class.forName("com.seedfinding.mcbiome.layer.FloatBiomeLayer");
            GET_PARENT = floatBiomeLayer.getMethod("getParent", Class.class);
            GET_PARENT.setAccessible(true);
        } catch (Exception e) {
            try {
                Class<?> biomeLayer = Class.forName("com.seedfinding.mcbiome.layer.BiomeLayer");
                GET_PARENT = biomeLayer.getMethod("getParent", Class.class);
                GET_PARENT.setAccessible(true);
            } catch (Exception ex) {
                ex.printStackTrace();
            }
        }
    }

    @Inject(method = "getNoiseValueAt", at = @At("HEAD"), cancellable = true)
    private void fixIntegerOverflow(int x, int z, CallbackInfoReturnable<Float> cir) {
        // 修复 int 溢出
        long xx = (long) x * x;
        long zz = (long) z * z;
        double distance = Math.sqrt((double) (xx + zz));

        float height = 100.0F - (float) distance * 8.0F;
        height = clampValue(height);

        int scaledX = x / 2;
        int scaledZ = z / 2;
        int oddX = x % 2;
        int oddZ = z % 2;

        BoolBiomeLayer parent = null;
        if (GET_PARENT != null) {
            try {
                parent = (BoolBiomeLayer) GET_PARENT.invoke(this, BoolBiomeLayer.class);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        for (int rx = -12; rx <= 12; ++rx) {
            for (int rz = -12; rz <= 12; ++rz) {
                long shiftedX = (long) scaledX + rx;
                long shiftedZ = (long) scaledZ + rz;
                if (shiftedX * shiftedX + shiftedZ * shiftedZ > 4096L
                        && parent != null
                        && parent.get((int) shiftedX, 0, (int) shiftedZ)) {
                    float elevation = (Math.abs((float) shiftedX) * 3439.0F
                            + Math.abs((float) shiftedZ) * 147.0F) % 13.0F + 9.0F;
                    float smoothX = (float) (oddX - rx * 2);
                    float smoothZ = (float) (oddZ - rz * 2);
                    float noise = 100.0F - (float) Math.sqrt(smoothX * smoothX + smoothZ * smoothZ) * elevation;
                    noise = clampValue(noise);
                    height = Math.max(height, noise);
                }
            }
        }
        cir.setReturnValue(height);
    }

    private static float clampValue(float value) {
        if (value < -100.0F) return -100.0F;
        return Math.min(value, 80.0F);
    }
}