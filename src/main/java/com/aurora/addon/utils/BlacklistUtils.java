package com.aurora.addon.utils;

import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public final class BlacklistUtils {
    private BlacklistUtils() {}

    private static final Path ROOT   = Paths.get("AutoElytra", "BlackList");
    private static final int  REGION = 100_000;

    // ───────────── 世界键 ─────────────
    public static String worldKey() {
        if (mc == null) return null;
        try {
            if (mc.getCurrentServerEntry() != null)
                return "Multiplayer_" + mc.getCurrentServerEntry().address.replace(":", "_");
        } catch (Exception ignored) {}
        try {
            if (mc.getServer() != null) {
                var sp = mc.getServer().getSaveProperties();
                if (sp != null) return "Singleplayer_" + sp.getLevelName();
            }
        } catch (Exception ignored) {}
        return null;
    }

    // ───────────── 区域编号 ─────────────
    public static int regionOf(int c) { return Math.floorDiv(c, REGION) + 1; }

    private static Path regionFile(String world, int rx, int rz) {
        return ROOT.resolve(world).resolve(rx + "_" + rz + ".json");
    }

    // ───────────── 单点查询 / 写入 ─────────────
    public static boolean isBlacklisted(int x, int z) {
        String w = worldKey();
        if (w == null) return false;
        return loadRegion(w, regionOf(x), regionOf(z)).contains(pack(x, z));
    }

    public static boolean isNearBlacklisted(String world, int x, int z, int radius) {
        if (world == null) return false;
        int rx = regionOf(x), rz = regionOf(z);
        long r2 = (long) radius * radius;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Set<Long> set = loadRegion(world, rx + dx, rz + dz);
                for (long k : set) {
                    int bx = (int)(k >> 32), bz = (int) k;
                    long ddx = bx - x, ddz = bz - z;
                    if (ddx * ddx + ddz * ddz <= r2) return true;
                }
            }
        }
        return false;
    }

    public static void add(int x, int z) {
        String w = worldKey();
        if (w == null) return;
        int rx = regionOf(x), rz = regionOf(z);
        Set<Long> set = loadRegion(w, rx, rz);
        if (!set.add(pack(x, z))) return;
        saveRegion(w, rx, rz, set);
    }

    // ───────────── 批量过滤 ─────────────
    public static List<BlockPos> filterBatch(List<BlockPos> candidates) {
        String w = worldKey();
        if (w == null) return new ArrayList<>(candidates);

        Map<Long, List<BlockPos>> groups = new HashMap<>();
        for (BlockPos p : candidates) {
            long rk = pack(regionOf(p.getX()), regionOf(p.getZ()));
            groups.computeIfAbsent(rk, k -> new ArrayList<>()).add(p);
        }

        List<BlockPos> out = new ArrayList<>();
        for (var e : groups.entrySet()) {
            long rk = e.getKey();
            int rx = (int)(rk >> 32);
            int rz = (int) rk;
            Set<Long> bl = loadRegion(w, rx, rz);
            for (BlockPos p : e.getValue())
                if (!bl.contains(pack(p.getX(), p.getZ()))) out.add(p);
        }
        return out;
    }

    // ───────────── 读写区域文件 ─────────────
    private static Set<Long> loadRegion(String w, int rx, int rz) {
        Path f = regionFile(w, rx, rz);
        Set<Long> set = new HashSet<>();
        if (!Files.isRegularFile(f)) return set;
        try {
            String raw = Files.readString(f).trim();
            if (!raw.startsWith("[") || !raw.endsWith("]")) { corrupt(f); return set; }
            String inner = raw.substring(1, raw.length() - 1).trim();
            if (inner.isEmpty()) return set;
            for (String part : inner.split("},")) {
                String t = part.trim();
                if (!t.endsWith("}")) t += "}";
                int xi = t.indexOf("\"x\":"), zi = t.indexOf("\"z\":");
                if (xi < 0 || zi < 0) continue;
                try {
                    int x = Integer.parseInt(t.substring(xi + 4, t.indexOf(",", xi)).trim());
                    int z = Integer.parseInt(t.substring(zi + 4, t.indexOf("}", zi)).trim());
                    set.add(pack(x, z));
                } catch (Exception ignored) {}
            }
        } catch (IOException e) { corrupt(f); }
        return set;
    }

    private static void saveRegion(String w, int rx, int rz, Set<Long> set) {
        Path f = regionFile(w, rx, rz);
        try {
            Files.createDirectories(f.getParent());
            List<String> lines = new ArrayList<>(set.size());
            for (long k : set) {
                int x = (int)(k >> 32), z = (int) k;
                lines.add("  {\"x\":" + x + ",\"z\":" + z + "}");
            }
            String json = "[\n" + String.join(",\n", lines) + "\n]";
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.writeString(tmp, json);
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[Blacklist] 写入失败: " + e.getMessage());
        }
    }

    private static void corrupt(Path f) {
        try {
            Files.move(f, f.resolveSibling(f.getFileName() + ".corrupt." + System.currentTimeMillis()),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {}
    }

    private static long pack(int a, int b) { return (long) a << 32 | (b & 0xFFFFFFFFL); }
}