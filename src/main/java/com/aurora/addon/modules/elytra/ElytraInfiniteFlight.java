package com.aurora.addon.modules.elytra;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Elytra infinite flight — 2-phase speed-based bounce.
 *
 * <ol>
 *   <li><b>Dive +33°</b> — build speed to 40 m/s.</li>
 *   <li><b>Pull-up −49°</b> — convert speed to altitude, then slowly descend
 *       (pitch transitions back to +33° at a slow rate).</li>
 * </ol>
 */
public class ElytraInfiniteFlight extends Module {
    private enum Phase { DIVE, PULL_UP }

    // ── Settings ───────────────────────────────────────────────────────

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgSpeed = settings.createGroup("角度变化");
    private final SettingGroup sgHeight = settings.createGroup("高度限制");

    private final Setting<Double> diveAngle = sgGeneral.add(new DoubleSetting.Builder()
        .name("俯冲角度")
        .description("俯冲时向下的低头角度")
        .defaultValue(33.0).min(10.0).max(60.0)
        .build()
    );

    private final Setting<Double> diveTargetSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("最大俯冲速度（m/s)")
        .description("超过这个速度开始拉升")
        .defaultValue(40.0).min(25.0).max(60.0)
        .build()
    );

    private final Setting<Double> pullUpAngle = sgGeneral.add(new DoubleSetting.Builder()
        .name("拉升角度")
        .description("拉升时向上的抬头角度")
        .defaultValue(-49.0).min(-70.0).max(-20.0)
        .build()
    );

    private final Setting<Double> pullUpStallSpeed = sgGeneral.add(new DoubleSetting.Builder()
        .name("拉升失速速度")
        .description("低于这个速度时开始俯冲")
        .defaultValue(18.0).min(8.0).max(30.0)
        .build()
    );

    // ── Asymmetric smoothing ───────────────────────────────────────────

    private final Setting<Double> diveTransitionSpeed = sgSpeed.add(new DoubleSetting.Builder()
        .name("俯冲俯仰角过渡速度")
        .description("切换到俯冲时每刻改变的俯仰角（度/刻）")
        .defaultValue(1.5).min(0.3).max(8.0)
        .build()
    );

    private final Setting<Double> pullUpTransitionSpeed = sgSpeed.add(new DoubleSetting.Builder()
        .name("拉升俯仰角过渡速度")
        .description("切换到拉升时每刻改变的俯仰角（度/刻）")
        .defaultValue(7.0).min(1.0).max(30.0)
        .build()
    );

    // 高度限制

    private final Setting<Boolean> enableHeightLimit = sgHeight.add(new BoolSetting.Builder()
            .name("启用高度限制")
            .description("超过最高高度强制俯冲至目标高度；低于目标高度且有速度时立即拉升。")
            .defaultValue(false)
            .build()
    );

    private final Setting<Double> maxHeight = sgHeight.add(new DoubleSetting.Builder()
            .name("最高高度")
            .description("Y 坐标。超过此高度强制俯冲，直到降回目标高度。必须大于目标高度。")
            .defaultValue(480.0).min(320.0).max(100000.0)
            .visible(enableHeightLimit::get)
            .build()
    );

    private final Setting<Double> targetHeight = sgHeight.add(new DoubleSetting.Builder()
            .name("目标高度")
            .description("Y 坐标。低于此高度且速度足够时立即拉升。必须小于最高高度。")
            .defaultValue(240.0).min(200.0).max(2000.0)
            .visible(enableHeightLimit::get)
            .build()
    );

    // ── State ──────────────────────────────────────────────────────────

    private Phase phase = Phase.DIVE;
    private boolean forcedDive;
    private float currentPitch;

    public ElytraInfiniteFlight() {
        super(Aurora.CATEGORYELYTRA, "鞘翅Pitch40飞行",
            "通过Pitch40飞行，使鞘翅飞行无烟花消耗");
    }

    @Override
    public void onActivate() {
        if (mc.player != null) {
            phase = Phase.DIVE;
            currentPitch = mc.player.getPitch();
        }
        if (enableHeightLimit.get() && maxHeight.get() <= targetHeight.get()) {
            warning("最高高度必须大于目标高度，已自动禁用高度限制。");
            enableHeightLimit.set(false);
        }
    }

    @Override
    public void onDeactivate() {
        phase = Phase.DIVE;
        forcedDive = false;
    }

    private double horizontalSpeed() {
        Vec3d v = mc.player.getVelocity();
        return Math.sqrt(v.x * v.x + v.z * v.z) * 20.0;
    }

    // ── Tick ───────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.HIGH)
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;

        double hSpeed = horizontalSpeed();

        double y = mc.player.getY();
        boolean heightMode = enableHeightLimit.get();
        if (heightMode) {
            if (y >= maxHeight.get()) forcedDive = true;
            if (forcedDive && y <= targetHeight.get()) forcedDive = false;
        } else {
            forcedDive = false;
        }
        if (forcedDive) {
            phase = Phase.DIVE;
            smoothPitch(diveAngle.get().floatValue(), diveTransitionSpeed.get().floatValue());
            return;
        }
        if (heightMode && y <= targetHeight.get() && hSpeed >= diveTargetSpeed.get()) {
            phase = Phase.PULL_UP;
        }

        switch (phase) {
            case DIVE -> {
                smoothPitch(diveAngle.get().floatValue(), diveTransitionSpeed.get().floatValue());
                if (hSpeed >= diveTargetSpeed.get()) {
                    phase = Phase.PULL_UP;
                }
            }
            case PULL_UP -> {
                smoothPitch(pullUpAngle.get().floatValue(), pullUpTransitionSpeed.get().floatValue());
                if (hSpeed <= pullUpStallSpeed.get()) {
                    phase = Phase.DIVE;
                }
            }
        }
    }

    // ── Smooth pitch helper ────────────────────────────────────────────

    private void smoothPitch(float target, float speed) {
        float diff = target - currentPitch;
        float step = MathHelper.clamp(diff, -speed, speed);
        currentPitch += step;
        mc.player.setPitch(currentPitch);
    }
}
