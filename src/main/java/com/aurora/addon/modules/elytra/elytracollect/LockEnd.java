package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;
import com.aurora.addon.modules.elytra.ElytraCollect;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import com.aurora.addon.utils.BlacklistUtils;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public class LockEnd extends Module {
    private static final Path TIZI_DIR = Paths.get("AutoElytra");

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    private BlockPos lockTarget;
    private BlockPos ladderPos;
    private int fireworkCooldown;
    private int jumpTimer;
    private boolean arrived;
    private int sequenceTimer;

    public LockEnd() {
        super(Aurora.CATEGORYELYTRA, "lock-end",
            "读取zuobiao.json最近坐标，在上方创建锁定点并飞到");
    }

    @Override
    public void onActivate() {
        lockTarget = null;
        ladderPos = null;
        fireworkCooldown = 0;
        jumpTimer = 0;
        arrived = false;
        sequenceTimer = 0;

        BlockPos nearest = findNearest();
        if (nearest == null) {
            error("未找到zuobiao.json或无有效坐标");
            toggle();
            return;
        }

        ladderPos = nearest;
        int above = c().lockEndAimAbove();
        lockTarget = new BlockPos(nearest.getX(), nearest.getY() + above, nearest.getZ());

        info("锁定起飞: " + lockTarget.getX() + " " + lockTarget.getY() + " " + lockTarget.getZ()
            + "  距离: " + (int) Math.sqrt(lockTarget.getSquaredDistance(
                mc.player.getX(), mc.player.getY(), mc.player.getZ())) + "m");
    }

    @Override
    public void onDeactivate() {
        mc.options.jumpKey.setPressed(false);
        lockTarget = null;
        ladderPos = null;
        arrived = false;
        sequenceTimer = 0;
    }

    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        if (mc.player == null || lockTarget == null) return;

        double dist = Math.sqrt(lockTarget.getSquaredDistance(
            mc.player.getX(), mc.player.getY(), mc.player.getZ()));
        if (dist <= c().lockEndArriveDistance() && !arrived) {
            arrived = true;
            writeBlacklist();
            // Open mode-specific module + ElytraInfiniteFlight
            WaypointLock wl = Modules.get().get(WaypointLock.class);
            if (wl != null && !wl.isActive()) wl.toggle();
            ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
            if (eif != null && !eif.isActive()) eif.toggle();
            sequenceTimer = 0;
            return;
        }

        // Post-arrival sequence: toggle WaypointLock for 2s, then LockStart
        if (arrived) {
            sequenceTimer++;
            if (sequenceTimer >= 40) { // 2 seconds
                // Open LockStart, keep WaypointLock + ElytraInfiniteFlight running
                LockStart ls = Modules.get().get(LockStart.class);
                if (ls != null && !ls.isActive()) ls.toggle();
                toggle();
                return;
            }
            return;
        }

        // Simulate spacebar every 4 ticks (0.2s) until gliding
        if (!mc.player.isGliding() && jumpTimer <= 0) {
            mc.options.jumpKey.setPressed(true);
            jumpTimer = 4;
        }
        if (jumpTimer > 0) {
            if (jumpTimer == 3) mc.options.jumpKey.setPressed(false);
            if (jumpTimer == 2) mc.options.jumpKey.setPressed(true);
            if (jumpTimer == 1) {
                mc.options.jumpKey.setPressed(false);
                releaseFirework();
            }
            jumpTimer--;
        }

        if (mc.player.isGliding() && mc.player.getY() < lockTarget.getY()) {
            if (fireworkCooldown > 0) fireworkCooldown--;
            else releaseFirework();
        }

        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dy = lockTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
    }

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.player == null || lockTarget == null || arrived) return;

        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dy = lockTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horiz));
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
    }

    private void releaseFirework() {
        if (c().lockEndQuickSwap()) {
            FindItemResult result = InvUtils.find(Items.FIREWORK_ROCKET);
            if (!result.found()) return;
            int prevSlot = mc.player.getInventory().getSelectedSlot();
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else c().setSlotAndSync(result.slot());
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else c().setSlotAndSync(prevSlot);
        } else {
            for (int i = 0; i < 9; i++) {
                if (mc.player.getInventory().getStack(i).getItem() == Items.FIREWORK_ROCKET) {
                    int prevSlot = mc.player.getInventory().getSelectedSlot();
                    c().setSlotAndSync(i);
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    c().setSlotAndSync(prevSlot);
                    break;
                }
            }
        }
        fireworkCooldown = c().lockEndFireworkInterval();
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (lockTarget == null || mc.player == null) return;
        Box box = new Box(lockTarget);
        event.renderer.box(box, new SettingColor(0, 255, 0, 120),
            new SettingColor(0, 255, 0, 120), ShapeMode.Both, 0);
    }

    private BlockPos findNearest() {
        String world = detectWorld();
        if (world == null) return null;

        Path file = TIZI_DIR.resolve(world).resolve("zuobiao.json");
        if (!Files.isRegularFile(file)) return null;

        List<BlockPos> all = new ArrayList<>();
        try {
            String raw = Files.readString(file).trim();
            if (raw.startsWith("[") && raw.endsWith("]")) {
                String inner = raw.substring(1, raw.length() - 1).trim();
                if (!inner.isEmpty()) {
                    for (String part : inner.split("},")) {
                        String t = part.trim();
                        if (!t.endsWith("}")) t += "}";
                        try {
                            int xi = t.indexOf("\"x\":"), yi = t.indexOf("\"y\":"), zi = t.indexOf("\"z\":");
                            if (xi < 0 || yi < 0 || zi < 0) continue;
                            int x = Integer.parseInt(t.substring(xi + 4, t.indexOf(",", xi)));
                            int y = Integer.parseInt(t.substring(yi + 4, t.indexOf(",", yi)));
                            int z = Integer.parseInt(t.substring(zi + 4, t.indexOf("}", zi)));
                            all.add(new BlockPos(x, y, z));
                        } catch (Exception ignored) {}
                    }
                }
            }
        } catch (IOException e) { return null; }

        List<BlockPos> positions = BlacklistUtils.filterBatch(all);   // ← 替换为批量过滤
        if (positions.isEmpty()) {
            error("所有坐标已被锁定过（黑名单内）");
            return null;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        BlockPos nearest = null;
        double best = Double.MAX_VALUE;
        for (BlockPos p : positions) {
            double d = p.getSquaredDistance(px, py, pz);
            if (d < best) { best = d; nearest = p; }
        }
        return nearest;
    }

    private void writeBlacklist() {
        if (ladderPos == null) return;
        if (BlacklistUtils.worldKey() == null) {return;}
        BlacklistUtils.add(ladderPos.getX(), ladderPos.getZ());
        clearZuobiao();
    }

    private void clearZuobiao() {
        String world = detectWorld();
        if (world == null) return;
        Path file = TIZI_DIR.resolve(world).resolve("zuobiao.json");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, "[]");   // 写空数组，不是空文件
            info("已清空 zuobiao.json");
        } catch (IOException e) {
            error("清空 zuobiao.json 失败: " + e.getMessage());
        }
    }

    private String detectWorld() {
        if (mc == null) return null;
        try {
            if (mc.getCurrentServerEntry() != null)
                return "Multiplayer_" + mc.getCurrentServerEntry().address.replace(":", "_");
        } catch (Exception ignored) {}
        try {
            if (mc.getServer() != null) {
                var sp = mc.getServer().getSaveProperties();
                if (sp != null) return sp.getLevelName();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private void info(String msg) {
        if (c() == null) return;
        c().info("[锁定起飞]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[锁定起飞]"+msg);
    }
}
