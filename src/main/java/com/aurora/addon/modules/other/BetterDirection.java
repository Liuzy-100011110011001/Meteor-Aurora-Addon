package com.aurora.addon.modules.other;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.events.render.Render2DEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.meteorclient.utils.render.color.Color;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

public class BetterDirection extends Module {

    private final SettingGroup sg = settings.getDefaultGroup();

    private final DoubleSetting scale =
            new DoubleSetting.Builder()
                    .name("scale")
                    .description("方向条缩放")
                    .defaultValue(0.6)
                    .min(0.5)
                    .max(2.0)
                    .sliderRange(0.5, 2.0)
                    .build();

    private final BoolSetting background =
            new BoolSetting.Builder()
                    .name("background")
                    .description("透明背景")
                    .defaultValue(false)
                    .build();

    private final ColorSetting color =
            new ColorSetting.Builder()
                    .name("color")
                    .description("方向颜色")
                    .defaultValue(Color.WHITE)
                    .build();

    public BetterDirection() {
        super(Aurora.CATEGORYOTHER, "方向条显示", "在屏幕上方显示一个方向条。");
        sg.add(scale);
        sg.add(background);
        sg.add(color);
    }

    @EventHandler
    private void onRender(Render2DEvent event) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;

        DrawContext ctx = event.drawContext;
        int sw = mc.getWindow().getScaledWidth();
        float s = scale.get().floatValue();

        ctx.getMatrices().pushMatrix();
        ctx.getMatrices().scale(s, s);

        float center = sw / 2f / s;
        float y = 8;
        float width = sw * 0.33f / s;
        float left = center - width / 2;

        if (background.get()) {
            ctx.fill(
                    (int) left,
                    (int) y,
                    (int) (left + width),
                    (int) (y + 22),
                    0x55000000
            );
        }

        float yaw = mc.player.getYaw();
        yaw = (yaw + 360) % 360;

        // ---- 刻度竖线（固定高度） ----
        for (int i = -25; i <= 25; i++) {
            float x = center + (i * 12 - yaw % 12) / s;
            if (x < left || x > left + width) continue;

            int h = (i % 5 == 0) ? 12 : 6;  // 固定高度：主要刻度12，其余6
            int drawColor = (i == 0) ? 0xFFFFFFFF : color.get().getPacked();
            ctx.fill((int) x, (int) y, (int) x + 1, (int) (y + h), drawColor);
        }

        // ---- 中央指针（白色高亮） ----
        ctx.fill(
                (int) center,
                (int) y,
                (int) center + 2,
                (int) (y + 16),
                0xFFFFFFFF
        );

        // ---- 第一行：中文方向（原始） ----
        String chineseDir = getChineseDirection(yaw);
        int textY1 = 25;
        ctx.drawText(
                mc.textRenderer,
                chineseDir,
                (int) (center - mc.textRenderer.getWidth(chineseDir) / 2),
                textY1,
                color.get().getPacked(),
                true
        );

        // ---- 第二行：坐标轴方向（X+偏Z-19° 格式） ----
        String axisDir = getAxisDirection(yaw);
        int textY2 = textY1 + 10;  // 间隔10像素
        ctx.drawText(
                mc.textRenderer,
                axisDir,
                (int) (center - mc.textRenderer.getWidth(axisDir) / 2),
                textY2,
                color.get().getPacked(),
                true
        );

        ctx.getMatrices().popMatrix();
    }

    // ----- 原始中文方向（不变） -----
    private String getChineseDirection(float yaw) {
        yaw = (yaw + 360) % 360;
        String direction;
        float center;

        if (yaw >= 337.5 || yaw < 22.5) {
            direction = "南";
            center = 0;
        } else if (yaw < 67.5) {
            direction = "西南";
            center = 45;
        } else if (yaw < 112.5) {
            direction = "西";
            center = 90;
        } else if (yaw < 157.5) {
            direction = "西北";
            center = 135;
        } else if (yaw < 202.5) {
            direction = "北";
            center = 180;
        } else if (yaw < 247.5) {
            direction = "东北";
            center = 225;
        } else if (yaw < 292.5) {
            direction = "东";
            center = 270;
        } else {
            direction = "东南";
            center = 315;
        }

        float offset = yaw - center;
        if (offset > 180) offset -= 360;
        if (offset < -180) offset += 360;
        int degree = Math.round(Math.abs(offset));

        if (degree <= 2) return direction;

        String side;
        if (offset > 0) {
            switch (direction) {
                case "北": side = "东"; break;
                case "东": side = "南"; break;
                case "南": side = "西"; break;
                case "西": side = "北"; break;
                default: return direction;
            }
        } else {
            switch (direction) {
                case "北": side = "西"; break;
                case "西": side = "南"; break;
                case "南": side = "东"; break;
                case "东": side = "北"; break;
                default: return direction;
            }
        }
        return direction + "偏" + side + degree + "°";
    }

    // ----- 新增：坐标轴方向（X+偏Z-19° 格式） -----
    private String getAxisDirection(float yaw) {
        // 方向向量：x = -sin(yaw), z = cos(yaw) (Minecraft 坐标)
        double rad = Math.toRadians(yaw);
        double x = -Math.sin(rad);
        double z = Math.cos(rad);

        // 取绝对值较大的为主方向
        double absX = Math.abs(x);
        double absZ = Math.abs(z);

        String mainAxis, mainSign, subAxis, subSign;
        double angle;

        if (absX >= absZ) {
            mainAxis = "X";
            mainSign = x >= 0 ? "+" : "-";
            subAxis = "Z";
            subSign = z >= 0 ? "+" : "-";
            angle = Math.toDegrees(Math.atan2(absZ, absX)); // 偏移角度
        } else {
            mainAxis = "Z";
            mainSign = z >= 0 ? "+" : "-";
            subAxis = "X";
            subSign = x >= 0 ? "+" : "-";
            angle = Math.toDegrees(Math.atan2(absX, absZ));
        }

        // 四舍五入角度
        int deg = (int) Math.round(angle);
        if (deg == 0) {
            // 完全对准主方向，不显示偏移
            return mainAxis + mainSign;
        } else {
            return mainAxis + mainSign + "偏" + subAxis + subSign + deg + "°";
        }
    }
}
