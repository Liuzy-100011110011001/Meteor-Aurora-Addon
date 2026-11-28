package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraCollect;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public class ItemFrameSearch extends Module {
    private static final Path TIZI_DIR = Paths.get("AutoElytra");

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    // Item frames (entity-based, efficient)
    private BlockPos nearestFrame;

    // Navigation state (lock-start flow)
    private boolean navMode;
    private BlockPos navTarget;
    private double navFrameX, navFrameY, navFrameZ;
    private ItemFrameEntity navFrameEntity;
    private int navTicks;
    private int frameCheckDelay;
    private boolean navDone;
    private int storeDelay;

    public ItemFrameSearch() {
        super(Aurora.CATEGORYELYTRA, "item-frame-search",
            "查找最近展示框，保存坐标到文件");
    }

    @Override
    public void onActivate() {
        try { Files.createDirectories(TIZI_DIR); } catch (IOException ignored) {}
        nearestFrame = null;
        navMode = false;
        navTarget = null;
        navTicks = 0;
        navDone = false;

        // Delay frame check on world join (chunks not loaded yet)
        frameCheckDelay = mc.player.age < 80 ? 40 : 0;

        // Check nearest frame for navigation (delayed if just joined)
        if (frameCheckDelay == 0) {
            checkFrameAndNavigate();
        }
    }

    private void checkFrameAndNavigate() {
        navDone = true;
        ItemFrameEntity frame = findNearestFrameEntity();
        if (frame != null) {
            nearestFrame = frame.getBlockPos();
            if (c().ifSaveToFile()) saveToJson(nearestFrame);
            if (frame.getHeldItemStack().isEmpty()) {
                info("展示框内无物品，直接启动 LockEnd");
                toggle();
                LockEnd le = Modules.get().get(LockEnd.class);
                if (le != null && !le.isActive()) le.toggle();
            } else {
                navMode = true;
                navFrameEntity = frame;
                navFrameX = frame.getX();
                navFrameY = frame.getY();
                navFrameZ = frame.getZ();
                navTarget = frame.getBlockPos().down();
                navTicks = 0;
                if (mc.player.networkHandler != null) {
                    mc.player.networkHandler.sendChatMessage(
                        "#goto " + navTarget.getX() + " " + navTarget.getY() + " " + navTarget.getZ());
                }
                info("展示框有物品，寻路至: " + navTarget.getX() + " " + navTarget.getY() + " " + navTarget.getZ());
            }
        } else {
            info("未找到展示框，直接启动 LockEnd");
            toggle();
            LockEnd le = Modules.get().get(LockEnd.class);
            if (le != null && !le.isActive()) le.toggle();
        }
    }

    @Override
    public void onDeactivate() {
        nearestFrame = null;
    }

    private ItemFrameEntity findNearestFrameEntity() {
        if (mc.player == null || mc.world == null) return null;
        int viewDist = mc.options.getViewDistance().getValue();
        double range = viewDist * 16.0;
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        Box sb = new Box(px - range, py - range, pz - range, px + range, py + range, pz + range);

        ItemFrameEntity nearest = null;
        double best = Double.MAX_VALUE;
        for (ItemFrameEntity f : mc.world.getEntitiesByClass(
                ItemFrameEntity.class, sb, e -> true)) {
            double d = f.getBlockPos().getSquaredDistance(px, py, pz);
            if (d < best) { best = d; nearest = f; }
        }
        return nearest;
    }

    // ── Events ───────────────────────────────────────────────────────────

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        if (storeDelay > 0) {
            storeDelay--;
            if (storeDelay == 0) {
                toggle();
                StoreResupply sr = Modules.get().get(StoreResupply.class);
                if (sr != null && !sr.isActive()) sr.toggle();
            }
            return;
        }

        // Delayed frame check (world join — chunks not loaded yet)
        if (frameCheckDelay > 0) {
            frameCheckDelay--;
            if (frameCheckDelay == 0 && !navDone) {
                checkFrameAndNavigate();
            }
            return;
        }

        // Navigation mode
        if (navMode) {
            boolean arrived = navTarget != null
                && mc.player.getBlockX() == navTarget.getX()
                && mc.player.getBlockZ() == navTarget.getZ()
                && mc.player.getBlockY() == navTarget.getY();
            if (arrived) {
                navTicks++;
                // Lock view + attack
                {
                    double dx = navFrameX - mc.player.getX();
                    double dy = navFrameY - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
                    double dz = navFrameZ - mc.player.getZ();
                    double h = Math.sqrt(dx * dx + dz * dz);
                    mc.player.setYaw((float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0f);
                    mc.player.setPitch((float) -Math.toDegrees(Math.atan2(dy, h)));
                }
                if (navTicks == 4 && navFrameEntity != null && !navFrameEntity.isRemoved()) {
                    mc.interactionManager.attackEntity(mc.player, navFrameEntity);
                    mc.player.swingHand(Hand.MAIN_HAND);
                }
                if (navTicks >= 6) {
                    info("已攻击展示框，0.8秒后打开 StoreResupply");
                    navMode = false;
                    storeDelay = 16;
                }
            } else {
                navTicks = 0;
            }
            return;
        }

        scanItemFrame();
    }

    private void scanItemFrame() {
        int viewDist = mc.options.getViewDistance().getValue();
        double range = viewDist * 16.0;
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();

        BlockPos nearest = null;
        double best = Double.MAX_VALUE;
        Box sb = new Box(px - range, py - range, pz - range, px + range, py + range, pz + range);

        for (ItemFrameEntity f : mc.world.getEntitiesByClass(
                ItemFrameEntity.class, sb, e -> true)) {
            BlockPos pos = f.getBlockPos();
            double d = pos.getSquaredDistance(px, py, pz);
            if (d < best) { best = d; nearest = pos; }
        }

        if (nearest != null && !nearest.equals(nearestFrame)) {
            nearestFrame = nearest;
            info("最近展示框: " + nearest.getX() + " " + nearest.getY() + " " + nearest.getZ()
                + "  距离: " + (int) Math.sqrt(best) + "m");
            if (c().ifSaveToFile()) saveToJson(nearest);
        }
    }

    // ── Render ───────────────────────────────────────────────────────────

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        if (!c().ifShowRender() || mc.player == null) return;
        if (nearestFrame != null) {
            Box box = new Box(nearestFrame);
            SettingColor c = c().ifFrameColor();
            event.renderer.box(box, c, c, c().ifShapeMode(), 0);
        }
    }

    // ── File ─────────────────────────────────────────────────────────────

    private void saveToJson(BlockPos pos) {
        String world = detectWorld();
        if (world == null) return;
        Path file = TIZI_DIR.resolve(world).resolve("ItemFrame.json");
        try {
            Files.createDirectories(file.getParent());
            Set<String> entries = new LinkedHashSet<>();
            if (Files.isRegularFile(file)) {
                String raw = Files.readString(file).trim();
                if (raw.startsWith("[") && raw.endsWith("]")) {
                    String inner = raw.substring(1, raw.length() - 1).trim();
                    if (!inner.isEmpty()) {
                        for (String part : inner.split("},")) {
                            String t = part.trim();
                            if (!t.endsWith("}")) t += "}";
                            if (!t.isBlank()) entries.add(t);
                        }
                    }
                }
            }
            String entry = "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
            if (entries.add(entry)) {
                List<String> sorted = new ArrayList<>(entries);
                Files.writeString(file, "[\n  " + String.join(",\n  ", sorted) + "\n]");
            }
        } catch (IOException e) {
            error("保存失败: " + e.getMessage());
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
        c().info("[展示框查找]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[展示框查找]"+msg);
    }
}
