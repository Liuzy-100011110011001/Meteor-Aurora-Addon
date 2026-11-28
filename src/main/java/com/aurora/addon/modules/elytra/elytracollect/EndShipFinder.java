package com.aurora.addon.modules.elytra.elytracollect;

import com.aurora.addon.Aurora;
import com.aurora.addon.modules.elytra.ElytraCollect;
import com.aurora.addon.utils.BlacklistUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.BlockUpdateEvent;
import meteordevelopment.meteorclient.events.world.ChunkDataEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.LadderBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.Heightmap;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.dimension.DimensionType;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public class EndShipFinder extends Module {
    private static final Path TIZI_DIR = Paths.get("AutoElytra");

    private static ElytraCollect c() { return ElytraCollect.cfg(); }

    // ── State ────────────────────────────────────────────────────────────

    private final Long2ObjectMap<Set<BlockPos>> chunkLadders = new Long2ObjectOpenHashMap<>();
    private final Set<BlockPos> allLadders = new LinkedHashSet<>();
    /** 扫描时缓存的梯子朝向，避免区块卸载后 getBlockState 返回 AIR 导致方向回退 NORTH。 */
    private final Map<BlockPos, Direction> ladderFacing = new HashMap<>();

    private List<List<BlockPos>> chains = new ArrayList<>();
    private int lastReportedCount = -1;
    private DimensionType lastDimension;
    private boolean needsChainUpdate;
    private int ticksSinceLastReport;

    public EndShipFinder() {
        super(Aurora.CATEGORYELYTRA, "endship-finder",
                "扫描视野内连续梯子，方块ESP渲染 + 保存坐标");
    }

    @Override
    public void onActivate() {
        try { Files.createDirectories(TIZI_DIR); } catch (IOException ignored) {}
        synchronized (chunkLadders) {
            chunkLadders.clear();
            allLadders.clear();
            ladderFacing.clear();
            chains.clear();
        }
        ticksSinceLastReport = 0;
        needsChainUpdate = false;
        lastReportedCount = -1;

        for (Chunk chunk : Utils.chunks()) {
            searchChunk(chunk);
        }
        lastDimension = mc.world.getDimension();
        recomputeChains();
    }

    @Override
    public void onDeactivate() {
        synchronized (chunkLadders) {
            chunkLadders.clear();
            allLadders.clear();
            ladderFacing.clear();
            chains.clear();
        }
    }

    /** 取梯子链的底端（Y 最小；若有并列取 x/z 最小的稳定点）。 */
    private BlockPos findBottom(List<BlockPos> comp) {
        BlockPos bottom = comp.get(0);
        for (BlockPos p : comp) {
            if (p.getY() < bottom.getY()
                    || (p.getY() == bottom.getY()
                    && (p.getX() < bottom.getX()
                    || (p.getX() == bottom.getX() && p.getZ() < bottom.getZ())))) {
                bottom = p;
            }
        }
        return bottom;
    }

    /**
     * 取整条梯子链的主导向（FACING），底端朝向优先。
     * 读缓存不读世界，避免区块卸载导致误判为 NORTH。
     */
    private Direction findChainFacing(List<BlockPos> comp, BlockPos bottom) {
        Direction d = ladderFacing.get(bottom);
        if (d != null) return d;

        EnumMap<Direction, Integer> votes = new EnumMap<>(Direction.class);
        for (BlockPos p : comp) {
            Direction f = ladderFacing.get(p);
            if (f != null) votes.merge(f, 1, Integer::sum);
        }
        Direction best = null;
        int bestN = 0;
        for (var e : votes.entrySet()) {
            if (e.getValue() > bestN) { bestN = e.getValue(); best = e.getKey(); }
        }
        return best;
    }

    // ── Chunk scanning ───────────────────────────────────────────────────

    private void searchChunk(Chunk chunk) {
        long chunkKey = chunk.getPos().toLong();
        Set<BlockPos> found = new HashSet<>();
        Map<BlockPos, Direction> foundFacing = new HashMap<>();
        BlockPos.Mutable mut = new BlockPos.Mutable();

        int startX = chunk.getPos().getStartX();
        int startZ = chunk.getPos().getStartZ();
        int endX = chunk.getPos().getEndX();
        int endZ = chunk.getPos().getEndZ();

        for (int x = startX; x <= endX; x++) {
            for (int z = startZ; z <= endZ; z++) {
                int surfaceY = chunk.getHeightmap(Heightmap.Type.WORLD_SURFACE)
                        .get(x - startX, z - startZ);
                for (int y = mc.world.getBottomY(); y <= surfaceY; y++) {
                    mut.set(x, y, z);
                    BlockState st = chunk.getBlockState(mut);
                    if (st.getBlock() == Blocks.LADDER) {
                        BlockPos p = mut.toImmutable();
                        found.add(p);
                        foundFacing.put(p, st.get(LadderBlock.FACING));
                    }
                }
            }
        }

        synchronized (chunkLadders) {
            Set<BlockPos> old = chunkLadders.get(chunkKey);
            if (old != null) {
                allLadders.removeAll(old);
                for (BlockPos p : old) ladderFacing.remove(p);
            }
            // 先清 old，再写 found，避免误删
            ladderFacing.putAll(foundFacing);

            if (found.isEmpty()) {
                chunkLadders.remove(chunkKey);          // 关键：空区块也要清
            } else {
                chunkLadders.put(chunkKey, found);
                allLadders.addAll(found);
            }
            needsChainUpdate = true;
        }
    }

    // ── Events ───────────────────────────────────────────────────────────

    @EventHandler
    private void onChunkData(ChunkDataEvent event) {
        searchChunk(event.chunk());
    }

    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        Block oldB = event.oldState.getBlock();
        Block newB = event.newState.getBlock();
        boolean wasLadder = oldB == Blocks.LADDER;
        boolean isLadder = newB == Blocks.LADDER;
        if (wasLadder == isLadder) return;

        BlockPos pos = event.pos.toImmutable();
        long ck = ChunkPos.toLong(pos.getX() >> 4, pos.getZ() >> 4);

        synchronized (chunkLadders) {
            if (isLadder) {
                allLadders.add(pos);
                ladderFacing.put(pos, event.newState.get(LadderBlock.FACING));
                chunkLadders.computeIfAbsent(ck, k -> new HashSet<>()).add(pos);
            } else {
                allLadders.remove(pos);
                ladderFacing.remove(pos);
                Set<BlockPos> set = chunkLadders.get(ck);
                if (set != null) {
                    set.remove(pos);
                    if (set.isEmpty()) chunkLadders.remove(ck);
                }
            }
            needsChainUpdate = true;
        }
    }

    @EventHandler
    private void onPostTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        // Dimension change
        DimensionType dim = mc.world.getDimension();
        if (lastDimension != dim) {
            onActivate();
            lastDimension = dim;
            return;
        }

        // Purge unloaded chunks
        boolean purged = purgeUnloadedChunks();
        if (purged) needsChainUpdate = true;

        // Periodic chain recomputation
        ticksSinceLastReport++;
        if (ticksSinceLastReport >= 20) {
            ticksSinceLastReport = 0;
            if (needsChainUpdate) {
                needsChainUpdate = false;
                recomputeChains();
            }
        }
    }

    private boolean purgeUnloadedChunks() {
        int playerCx = mc.player.getBlockX() >> 4;
        int playerCz = mc.player.getBlockZ() >> 4;
        int viewDist = Utils.getRenderDistance() + 1;
        boolean changed = false;

        synchronized (chunkLadders) {
            var it = chunkLadders.long2ObjectEntrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                int cx = ChunkPos.getPackedX(entry.getLongKey());
                int cz = ChunkPos.getPackedZ(entry.getLongKey());
                if (Math.abs(cx - playerCx) > viewDist
                        || Math.abs(cz - playerCz) > viewDist) {
                    for (BlockPos p : entry.getValue()) ladderFacing.remove(p);
                    allLadders.removeAll(entry.getValue());
                    it.remove();
                    changed = true;
                }
            }
        }
        return changed;
    }

    // ── Connected components ─────────────────────────────────────────────

    private void recomputeChains() {
        List<List<BlockPos>> newChains = new ArrayList<>();
        Set<BlockPos> visited = new HashSet<>();
        int minLen = 14;

        for (BlockPos start : allLadders) {
            if (visited.contains(start)) continue;

            List<BlockPos> comp = new ArrayList<>();
            Deque<BlockPos> queue = new ArrayDeque<>();
            queue.add(start);
            visited.add(start);

            while (!queue.isEmpty()) {
                BlockPos p = queue.poll();
                comp.add(p);
                for (BlockPos n : new BlockPos[]{
                        p.up(), p.down(), p.north(), p.south(), p.east(), p.west()
                }) {
                    if (allLadders.contains(n) && !visited.contains(n)) {
                        visited.add(n);
                        queue.add(n);
                    }
                }
            }

            if (comp.size() >= minLen) {
                newChains.add(comp);
            }
        }

        chains = newChains;

        if (!chains.isEmpty()) {
            int newCount = saveToJson();
            if (newCount > 0) {
                info("找到 " + newCount + " 个新连续梯子柱 (≥" + minLen + "格)");
            } else if (chains.size() != lastReportedCount) {
                lastReportedCount = chains.size();
                info("已找到梯子链，但已写入文件 无视");
            }
        } else if (chains.size() != lastReportedCount) {
            lastReportedCount = chains.size();
        }
    }

    // ── Render ───────────────────────────────────────────────────────────

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        for (List<BlockPos> comp : chains) {
            for (BlockPos pos : comp) {
                Box box = new Box(pos);
                event.renderer.box(box, c().ladderColor(), c().ladderColor(), ShapeMode.Both, 0);
            }
        }
    }

    // ── File ─────────────────────────────────────────────────────────────

    /** @return number of NEW entries added (not already in file). */
    private int saveToJson() {
        String world = detectTiziWorld();
        if (world == null) return 0;

        // 黑名单上下文（主线程，安全）
        final int     blRadius = c().blacklistRadius();
        final String  blWorld  = BlacklistUtils.worldKey();

        Set<String> entries = new LinkedHashSet<>();
        Path file = TIZI_DIR.resolve(world).resolve("zuobiao.json");
        try {
            Files.createDirectories(file.getParent());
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
            int before = entries.size();
            for (List<BlockPos> comp : chains) {
                BlockPos bottom = findBottom(comp);
                Direction facing = findChainFacing(comp, bottom);
                if (facing == null) {
                    // 朝向缓存不完整，宁可漏写也不写错锁点
                    error("跳过梯子链：朝向缓存缺失，底端 " + bottom.getX() + "," + bottom.getY() + "," + bottom.getZ());
                    continue;
                }
                BlockPos lock = bottom.offset(facing.getOpposite(), c().lockPointOffset());

                // ── 新增：写入前查黑名单 ──────────────────────────────
                if (BlacklistUtils.isNearBlacklisted(blWorld, lock.getX(), lock.getZ(), blRadius)) {continue;}

                entries.add("{\"x\":" + lock.getX() + ",\"y\":" + bottom.getY() + ",\"z\":" + lock.getZ() + "}");
            }
            int added = entries.size() - before;
            if (added > 0) {
                List<String> sorted = new ArrayList<>(entries);
                Files.writeString(file, "[\n  " + String.join(",\n  ", sorted) + "\n]");
            }
            return added;
        } catch (IOException e) {
            error("保存失败: " + e.getMessage());
            return 0;
        }
    }

    private String detectTiziWorld() {
        try { if (mc.getCurrentServerEntry() != null) return "Multiplayer_" + mc.getCurrentServerEntry().address.replace(":", "_"); } catch (Exception ignored) {}
        try { if (mc.getServer() != null) { var sp = mc.getServer().getSaveProperties(); if (sp != null) return sp.getLevelName(); } } catch (Exception ignored) {}
        return null;
    }

    private void info(String msg) {
        if (c() == null) return;
        c().info("[末地船查找]"+msg);
    }

    private void error(String msg) {
        if (c() == null) return;
        c().error("[末地船查找]"+msg);
    }
}