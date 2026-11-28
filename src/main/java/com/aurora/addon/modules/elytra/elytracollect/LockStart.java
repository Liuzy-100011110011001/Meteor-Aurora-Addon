package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraInfiniteFlight;
import com.aurora.addon.modules.elytra.ElytraCollect;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.systems.modules.movement.elytrafly.ElytraFly;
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

public class LockStart extends Module {
    private static final Path TIZI_DIR = Paths.get("AutoElytra");

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    private int prevSlot = -1;

    private BlockPos lockTarget;
    private BlockPos fixedTarget;
    private BlockPos ladderPos;
    private boolean descending;
    private int fireworkCooldown;
    private int scanTimer;
    private boolean hasFlown = false;              // 是否真正起飞过（滑翔过）
    private int landedTimer = 0;                   // 落地持续计时
    private static final int LANDED_TIMEOUT = 40;  // 落地确认时间，40 tick = 2 秒

    public LockStart() {
        super(Aurora.CATEGORYELYTRA, "lock-start",
            "读取zuobiao.json最近坐标，在上方创建锁定点，引导降落");
    }

    @Override
    public void onActivate() {
        lockTarget = null;
        fixedTarget = null;
        ladderPos = null;
        descending = false;
        fireworkCooldown = 0;
        scanTimer = 0;
        hasFlown = false;      // ← 新增
        landedTimer = 0;

        tryLock();
    }

    @Override
    public void onDeactivate() {
        lockTarget = null;
        fixedTarget = null;
        ladderPos = null;
        descending = false;
        hasFlown = false;      // ← 新增
        landedTimer = 0;
    }

    /** Try to find and lock a non-blacklisted coordinate. Returns true if locked. */
    private boolean tryLock() {
        BlockPos nearest = findNearest();
        if (nearest == null) return false;

        ladderPos = nearest;
        int above = c().lockStartAimAbove();
        lockTarget = new BlockPos(nearest.getX(), nearest.getY() + above, nearest.getZ());
        fixedTarget = lockTarget;
        descending = false;

        double dist = Math.sqrt(lockTarget.getSquaredDistance(
            mc.player.getX(), mc.player.getY(), mc.player.getZ()));
        info("锁定目标: " + lockTarget.getX() + " " + lockTarget.getY() + " " + lockTarget.getZ()
            + "  距离: " + (int) dist + "m");

        // Close WaypointLock + ElytraInfiniteFlight + ElytraFly now that we have a new lock target
        WaypointLock wl = Modules.get().get(WaypointLock.class);
        if (wl != null && wl.isActive()) wl.toggle();
        ElytraInfiniteFlight eif = Modules.get().get(ElytraInfiniteFlight.class);
        if (eif != null && eif.isActive()) eif.toggle();
        ElytraFly ef = Modules.get().get(ElytraFly.class);
        if (ef != null && ef.isActive()) ef.toggle();

        return true;
    }

    @EventHandler
    private void onPreTick(TickEvent.Pre event) {
        if (mc.player == null) return;

        // If no lock yet, periodically re-scan for new non-blacklisted coords
        if (lockTarget == null) {
            scanTimer++;
            if (scanTimer >= 40) { // every 2 seconds
                scanTimer = 0;
                tryLock();
            }
            return;
        }

        // Check arrival at original ladder coordinate
        if (ladderPos != null) {
            double dx = ladderPos.getX() - mc.player.getX();
            double dz = ladderPos.getZ() - mc.player.getZ();
            double dy = Math.abs(ladderPos.getY() - mc.player.getY());
            if (dx * dx + dz * dz <= c().lockStartArriveDistance() * c().lockStartArriveDistance()
                && dy <= c().lockStartArriveHeight()) {
                info("已到达梯子链坐标，关闭锁定，打开 ItemFrameSearch");
                toggle();
                ItemFrameSearch ifs = Modules.get().get(ItemFrameSearch.class);
                if (ifs != null && !ifs.isActive()) ifs.toggle();
                return;
            }
        }

        // ── 2) 新增：异常落地检测 ───────────────────────────────
        if (mc.player.isGliding()) {
            hasFlown = true;          // 曾经滑翔过 = 起飞成功
        }

        if (hasFlown && !mc.player.isGliding() && mc.player.isOnGround()) {
            landedTimer++;
            if (landedTimer >= LANDED_TIMEOUT) {
                // 再次确认是否已到达
                boolean arrived = false;
                if (ladderPos != null) {
                    double dx = ladderPos.getX() - mc.player.getX();
                    double dz = ladderPos.getZ() - mc.player.getZ();
                    double dy = Math.abs(ladderPos.getY() - mc.player.getY());
                    arrived = dx * dx + dz * dz <= c().lockStartArriveDistance() * c().lockStartArriveDistance()
                            && dy <= c().lockStartArriveHeight();
                }
                if (!arrived) {
                    error("未到达目标而落地，切换到 LockEnd");
                    toggle();  // 关闭 LockStart，触发 onDeactivate 清理
                    LockEnd le = Modules.get().get(LockEnd.class);
                    if (le != null && !le.isActive()) le.toggle();
                    return;
                }
            }
        } else {
            landedTimer = 0;          // 重置
        }

        // Distance to lock point
        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dy = lockTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        if (!descending && horizDist <= c().lockStartDescendRadius()
            && Math.abs(fixedTarget.getY() - mc.player.getY()) <= c().lockStartDescendHeight()) {
            descending = true;
        }

        if (descending) {
            lockTarget = new BlockPos(lockTarget.getX(), (int) mc.player.getY(), lockTarget.getZ());
            float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
            mc.player.setYaw(yaw);
            mc.player.setPitch(0);
        } else {
            double fdx = fixedTarget.getX() + 0.5 - mc.player.getX();
            double fdy = fixedTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
            double fdz = fixedTarget.getZ() + 0.5 - mc.player.getZ();
            double fhoriz = Math.sqrt(fdx * fdx + fdz * fdz);

            float yaw = (float) Math.toDegrees(Math.atan2(fdz, fdx)) - 90.0f;
            float pitch = (float) -Math.toDegrees(Math.atan2(fdy, fhoriz));
            mc.player.setYaw(yaw);
            mc.player.setPitch(pitch);
        }

        // Auto firework
        if (c().lockStartAutoFirework() && mc.player.isGliding() && mc.player.getY() < lockTarget.getY()) {
            if (fireworkCooldown > 0) fireworkCooldown--;
            else releaseFirework();
        }
    }

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.player == null || lockTarget == null) return;

        double dx = lockTarget.getX() + 0.5 - mc.player.getX();
        double dz = lockTarget.getZ() + 0.5 - mc.player.getZ();

        if (descending) {
            float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f;
            mc.player.setYaw(yaw);
            mc.player.setPitch(0);
        } else {
            double fdx = fixedTarget.getX() + 0.5 - mc.player.getX();
            double fdy = fixedTarget.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
            double fdz = fixedTarget.getZ() + 0.5 - mc.player.getZ();
            double fhoriz = Math.sqrt(fdx * fdx + fdz * fdz);

            float yaw = (float) Math.toDegrees(Math.atan2(fdz, fdx)) - 90.0f;
            float pitch = (float) -Math.toDegrees(Math.atan2(fdy, fhoriz));
            mc.player.setYaw(yaw);
            mc.player.setPitch(pitch);
        }
    }

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (lockTarget == null || mc.player == null) return;
        Box box = new Box(descending ? lockTarget : fixedTarget);
        event.renderer.box(box, new SettingColor(255, 0, 0, 120),
            new SettingColor(255, 0, 0, 120), ShapeMode.Both, 0);
    }

    // ── Firework ─────────────────────────────────────────────────────────

    private void releaseFirework() {
        if (c().lockStartQuickSwap()) {
            FindItemResult result = InvUtils.find(Items.FIREWORK_ROCKET);
            if (!result.found()) return;
            prevSlot = mc.player.getInventory().getSelectedSlot();
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else c().setSlotAndSync(result.slot());
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            if (!result.isHotbar()) InvUtils.quickSwap().fromId(prevSlot).to(result.slot());
            else c().setSlotAndSync(prevSlot);
        } else {
            for (int i = 0; i < 9; i++) {
                if (mc.player.getInventory().getStack(i).getItem() == Items.FIREWORK_ROCKET) {
                    prevSlot = mc.player.getInventory().getSelectedSlot();
                    c().setSlotAndSync(i);
                    mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
                    c().setSlotAndSync(prevSlot);
                    break;
                }
            }
        }
        fireworkCooldown = c().lockStartFireworkInterval();
    }

    // ── Nearest coordinate (with blacklist) ──────────────────────────────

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

        List<BlockPos> positions = BlacklistUtils.filterBatch(all);
        if (positions.isEmpty()) return null;

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        BlockPos nearest = null;
        double best = Double.MAX_VALUE;
        for (BlockPos p : positions) {
            double d = p.getSquaredDistance(px, py, pz);
            if (d < best) { best = d; nearest = p; }
        }
        return nearest;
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
        c().info("[锁定降落]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[锁定降落]"+msg);
    }
}
