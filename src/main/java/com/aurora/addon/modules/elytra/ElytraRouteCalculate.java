package com.aurora.addon.modules.elytra;

import com.aurora.addon.Aurora;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import com.aurora.addon.utils.PointUtils;
import com.seedfinding.mcbiome.source.BiomeSource;
import com.seedfinding.mccore.rand.ChunkRand;
import com.seedfinding.mccore.state.Dimension;
import com.seedfinding.mccore.util.pos.BPos;
import com.seedfinding.mccore.util.pos.CPos;
import com.seedfinding.mccore.version.MCVersion;
import com.seedfinding.mcfeature.structure.EndCity;
import com.seedfinding.mcfeature.structure.generator.structure.EndCityGenerator;
import com.seedfinding.mcterrain.TerrainGenerator;
import net.minecraft.util.math.BlockPos;
import com.aurora.addon.utils.BlacklistUtils;
import com.aurora.addon.modules.elytra.elytracollect.CalculateRoute;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

public class ElytraRouteCalculate extends Module {
    private static final Path LUJD_DIR = Paths.get("AutoElytra");
    private static final String[] AUX_JSON_FILES = { "zuobiao.json", "ItemFrame.json" };

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");
    private final SettingGroup sgBeam = settings.createGroup("Beam");

    // ── Algorithm selection ──────────────────────────────────────────

    public enum Algorithm {
        NearestNeighbor
    }

    private final Setting<Algorithm> algorithm = sgGeneral.add(new EnumSetting.Builder<Algorithm>()
        .name("路径计算算法").description("路径计算算法").defaultValue(Algorithm.NearestNeighbor).build());
    private final Setting<Boolean> clearCache = sgGeneral.add(new BoolSetting.Builder()
        .name("清除缓存").description("清除当前搜索结果与路线").defaultValue(false).build());
    private final Setting<Boolean> showRoute = sgGeneral.add(new BoolSetting.Builder()
        .name("渲染路线").description("渲染路径线（不影响已计算的路径）").defaultValue(true).build());
    private final Setting<Integer> renderChunks = sgRender.add(new IntSetting.Builder()
        .name("渲染区块距离").description("渲染距离(区块)").defaultValue(10).min(1).sliderMax(32).build());
    private final Setting<Integer> arrivalRange = sgGeneral.add(new IntSetting.Builder()
        .name("到达阈值").description("到达此范围(格)内标记路径点为已访问").defaultValue(60).min(10).sliderMax(500).build());
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("路线颜色").description("路线颜色").defaultValue(new SettingColor(0, 255, 255, 180)).build());
    private final Setting<Boolean> showBeam = sgBeam.add(new BoolSetting.Builder()
        .name("在路径点位置渲染信标光柱").description("在路径点位置渲染信标光柱").defaultValue(false).build());
    private final Setting<SettingColor> beamColor = sgBeam.add(new ColorSetting.Builder()
        .name("光柱颜色").description("光柱颜色").defaultValue(new SettingColor(255, 200, 50, 120)).visible(showBeam::get).build());
    private final Setting<Double> beamWidth = sgBeam.add(new DoubleSetting.Builder()
        .name("光柱宽度").description("光柱宽度").defaultValue(0.3).min(0.1).max(2.0).visible(showBeam::get).build());
    private final Setting<Double> beamMinY = sgBeam.add(new DoubleSetting.Builder()
        .name("光柱最低Y坐标").description("光柱最低Y坐标").defaultValue(-64).min(-128).max(320).visible(showBeam::get).build());
    private final Setting<Double> beamMaxY = sgBeam.add(new DoubleSetting.Builder()
        .name("光柱最高Y坐标").description("光柱最高Y坐标").defaultValue(320).min(-128).max(512).visible(showBeam::get).build());

    // ── 新算法（最小瓶颈 + 约束优化）──────────────────────
    private final Setting<Boolean> useBottleneck = sgGeneral.add(new BoolSetting.Builder()
            .name("最小瓶颈路径 （慎重设置）")
            .description("先求最小化相邻最大距离，再优化总长（关闭则走旧 NN）")
            .defaultValue(true).build());
    private final Setting<Double> bottleneckEpsilon = sgGeneral.add(new DoubleSetting.Builder()
            .name("瓶颈宽容度 ε")
            .description("允许瓶颈超出最小值的比例；越大总长越短（理论）")
            .defaultValue(0.4).min(0.0).max(0.8).sliderMax(0.8)
            .visible(useBottleneck::get).build());
    private final Setting<Integer> ilsIterations = sgGeneral.add(new IntSetting.Builder()
            .name("ILS 迭代次数")
            .description("扰动优化迭代次数，0=禁用")
            .defaultValue(10).min(0).sliderMax(50)
            .visible(useBottleneck::get).build());
    private final Setting<Integer> neighborK = sgGeneral.add(new IntSetting.Builder()
            .name("邻域大小 k")
            .description("每个点考虑的最近邻数")
            .defaultValue(50).min(10).sliderMax(200)
            .visible(useBottleneck::get).build());

    // ── 搜索（原 ElytraFinder Input/Filter/Waypoint/Render）────────────

    private final SettingGroup sgInput    = settings.createGroup("Input");
    private final SettingGroup sgFilter   = settings.createGroup("Filter");
    private final SettingGroup sgWP       = settings.createGroup("Waypoint");
    private final SettingGroup sgCityRender = settings.createGroup("CityRender");

    private final Setting<String> worldSeedStr = sgInput.add(new StringSetting.Builder()
            .name("世界种子").description("世界种子。0 = 单人游戏自动检测").defaultValue("0").build());
    private final Setting<String> mcVersion = sgInput.add(new StringSetting.Builder()
            .name("MC版本").description("MC版本 (e.g. 1.21, 1.20.1)").defaultValue("1.21").build());
    private final Setting<Integer> centerX = sgInput.add(new IntSetting.Builder()
            .name("搜索中心 X").description("搜索中心 X").defaultValue(0).min(-30000000).max(30000000).build());
    private final Setting<Integer> centerZ = sgInput.add(new IntSetting.Builder()
            .name("搜索中心 Z").description("搜索中心 Z").defaultValue(0).min(-30000000).max(30000000).build());
    private final Setting<Boolean> limitShipCount = sgInput.add(new BoolSetting.Builder()
            .name("按船数量限制").description("找到指定数量的末地船后停止；启用后忽略搜索半径，从中心由近到远逐环扫描").defaultValue(false).build());
    private final Setting<Integer> targetShipCount = sgInput.add(new IntSetting.Builder()
            .name("目标末地船数量").description("找到这么多艘带船的末地城后停止").defaultValue(850).min(1).sliderMax(2000).visible(limitShipCount::get).build());
    private final Setting<Integer> searchRadius = sgInput.add(new IntSetting.Builder()
            .name("搜索半径").description("搜索半径 (方块)").defaultValue(20000).min(1000).sliderMax(100000).visible(() -> !limitShipCount.get()).build());
    private final Setting<Boolean> snapToPlayer = sgInput.add(new BoolSetting.Builder()
            .name("中心设置为当前坐标").description("中心设为当前玩家坐标").defaultValue(false).build());
    private final Setting<Boolean> doSearch = sgInput.add(new BoolSetting.Builder()
            .name("立即搜索").description("点击执行搜索（完成后自动算路线）").defaultValue(false).build());
    private final Setting<Double> sectorStartAngle = sgInput.add(new DoubleSetting.Builder()
            .name("查找始边").description("以 x+ 为 x 轴正方向，逆时针旋转多少弧度作为扇形查找的始边（0 ~ 2Π）").defaultValue(0.0).min(0).max(2 * Math.PI).build());
    private final Setting<Integer> sectorDivisions = sgInput.add(new IntSetting.Builder()
            .name("扇形分割查找").description("圆心角 = 2Π / 值，只搜索 [始边, 始边+圆心角) 这一块扇形；1 = 整个圆").defaultValue(1).min(1).sliderMax(24).build());
    private final Setting<Boolean> requireShip = sgFilter.add(new BoolSetting.Builder()
            .name("有末地船").description("仅报告含有末地船(鞘翅)的末地城").defaultValue(true).build());
    private final Setting<Boolean> addWaypoints = sgWP.add(new BoolSetting.Builder()
            .name("添加至Xaero路径点").description("添加到 Xaero 路径点").defaultValue(true).build());
    private final Setting<Boolean> clearWaypoints = sgWP.add(new BoolSetting.Builder()
            .name("清除路径点").description("清除全部 ElytraFinder 路径点").defaultValue(false).build());
    private final Setting<SettingColor> cityColor = sgCityRender.add(new ColorSetting.Builder()
            .name("末地城颜色").description("末地城颜色").defaultValue(new SettingColor(255, 180, 0, 80)).build());
    private final Setting<SettingColor> shipColor = sgCityRender.add(new ColorSetting.Builder()
            .name("末地船颜色").description("末地船/鞘翅颜色").defaultValue(new SettingColor(255, 0, 255, 180)).build());
    private final Setting<Integer> renderBoxSize = sgCityRender.add(new IntSetting.Builder()
            .name("方块渲染大小").description("渲染方块大小").defaultValue(3).min(1).sliderMax(10).build());
    private final Setting<Boolean> skipBlacklisted = sgFilter.add(new BoolSetting.Builder()
            .name("跳过黑名单").description("搜索时跳过 BlackList 中已处理的末地船").defaultValue(true).build());
    private final Setting<Integer> blacklistRadius = sgFilter.add(new IntSetting.Builder()
            .name("黑名单判定半径").description("船坐标与黑名单坐标相距此范围内则视为已处理").defaultValue(80).min(10).sliderMax(300).visible(skipBlacklisted::get).build());

    private final Set<Long> visitedXZ = new HashSet<>();
    private List<Vec3d> route = Collections.emptyList();
    private String loadedWorld = null;
    private Algorithm activeAlgorithm = null;
    private boolean visitedFileExisted;
    private final List<FoundCity> foundCities = new ArrayList<>();
    private volatile int searchTotal    = 0;
    private volatile int searchProgress = 0;
    private volatile boolean searching      = false;   // 新增
    private volatile boolean cancelSearch   = false;   // 新增
    private String lastError;                          // 保持
    private final java.util.concurrent.atomic.AtomicInteger searchSession =
            new java.util.concurrent.atomic.AtomicInteger();
    public List<Vec3d> getRoute() { return route; }

    public ElytraRouteCalculate() {
        super(Aurora.CATEGORYELYTRA, "计算路线", "自动寻找鞘翅并且计算寻找路线");
    }

    @Override
    public void onActivate() {
        searching = false;          // ← 新增
        cancelSearch = false;
        try { Files.createDirectories(LUJD_DIR); } catch (IOException ignored) {}
        loadedWorld = detectWorld();
        if (loadedWorld != null) {
            loadVisited();
            loadRoute();
        }
        if (route == null) route = Collections.emptyList();

        // 自动检测种子（原 ElytraFinder）
        if (getWorldSeedLong() == 0L) {
            long d = detectWorldSeed();
            if (d != 0L) {
                worldSeedStr.set(String.valueOf(d));
                info("自动检测种子: " + d);
            }
        }

        info("已恢复 " + visitedXZ.size() + " 个已访问点, " + route.size() + " 个路径点路线"
                + (activeAlgorithm != null ? " (" + activeAlgorithm.name() + ")" : ""));
    }

    @Override
    public void onDeactivate() {
        searchSession.incrementAndGet();
        if (searching) cancelSearch = true;   // 通知后台线程退出，不等它

        saveVisited();
        saveRoute();
        searching = false;
        cancelSearch = false;
        visitedXZ.clear();
        route = Collections.emptyList();
        loadedWorld = null;
        activeAlgorithm = null;
        visitedFileExisted = false;

        foundCities.clear();
        searchTotal = 0;
        searchProgress = 0;
        lastError = null;
    }

    /** Lazily load state if it wasn't available during onActivate(). */
    private void ensureStateLoaded() {
        if (loadedWorld != null) return;
        loadedWorld = detectWorld();
        if (loadedWorld != null) {
            loadVisited();
            loadRoute();
            if (route == null) route = Collections.emptyList();
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        // ── 原 ElytraFinder 的一次性按钮 ──────────────────────
        if (snapToPlayer.get()) {
            snapToPlayer.set(false);
            centerX.set(mc.player.getBlockX());
            centerZ.set(mc.player.getBlockZ());
            info("中心 → 玩家: " + centerX.get() + ", " + centerZ.get());
        }
        if (clearWaypoints.get()) {
            clearWaypoints.set(false);
            int n = PointUtils.removeWaypoints("Elytra_")
                    + PointUtils.removeWaypoints("EndCity_")
                    + PointUtils.removeWaypoints("EndShip_");
            info("已清除 " + n + " 个路径点");
        }
        if (doSearch.get()) {
            doSearch.set(false);
            if (searching) {
                info("搜索进行中，请稍候");
            } else {
                performSeedSearch();
            }
        }

        if (clearCache.get()) {
            clearCache.set(false);
            if (searching) {
                cancelSearch = true;
                info("正在取消搜索，结果将被丢弃并清理");
            } else {
                foundCities.clear();
                route = Collections.emptyList();
                activeAlgorithm = null;
                searchTotal = 0;
                searchProgress = 0;
                lastError = null;
                saveRoute();
                info("已清除搜索结果与路线");
            }
        }

        // ── 原 ElytraRouteCalculate：到达标记 ──────────────────────
        markVisited();
    }

    /** 由 reportResults() 调用，或由 markVisited 内部逻辑间接触发。 */
    private void doCalculate() {
        loadVisited();
        activeAlgorithm = algorithm.get();

        if (foundCities.isEmpty()) {
            route = Collections.emptyList();
            saveRoute();
            info("未找到路径点，无法计算路线");
            return;
        }

        // 1) 提取坐标 + 去重 + 过滤已访问
        List<Vec3d> pts = new ArrayList<>();
        for (FoundCity c : foundCities) {
            BlockPos p = (c.hasShip && c.elytraPos != null) ? c.elytraPos : c.position;
            pts.add(new Vec3d(p.getX() + 0.5, 0, p.getZ() + 0.5));
        }
        Set<Long> seen = new HashSet<>();
        List<Vec3d> dedup = new ArrayList<>(pts.size());
        for (Vec3d pt : pts) {
            if (seen.add(xzKey((int) pt.x, (int) pt.z))) dedup.add(pt);
        }
        List<Vec3d> remaining = new ArrayList<>();
        for (Vec3d pt : dedup) {
            if (!visitedXZ.contains(xzKey((int) pt.x, (int) pt.z))) remaining.add(pt);
        }
        if (remaining.isEmpty()) {
            route = Collections.emptyList();
            saveRoute();
            info("未找到路径点，无法计算路线");
            return;
        }

        // 2) 计算（同步）
        double px = mc.player != null ? mc.player.getX() : 0;
        double pz = mc.player != null ? mc.player.getZ() : 0;

        long t0 = System.currentTimeMillis();
        List<Vec3d> result;
        try {
            result = useBottleneck.get()
                    ? CalculateRoute.calculateBottleneck(remaining, px, pz,
                    ilsIterations.get(), neighborK.get(), bottleneckEpsilon.get())
                    : CalculateRoute.calculateNearestNeighbor(remaining, px, pz);
        } catch (Exception ex) {
            error("路线计算出错: " + ex.getMessage());
            return;
        }
        long ms = System.currentTimeMillis() - t0;

        // 3) 写回
        if (result.isEmpty()) {
            info("未找到路径点，无法计算路线");
            return;
        }
        route = result;
        double[] st = CalculateRoute.stats(route, px, pz);
        info(String.format("已使用 %s 计算 %d 个路径点（瓶颈=%.0f 格，总长=%.0f 格，耗时 %d ms）",
                activeAlgorithm.name(), route.size(), st[0], st[1], ms));
        saveRoute();
    }

    private void markVisited() {
        ensureStateLoaded();
        if (route.isEmpty() || mc.player == null) return;
        int range = arrivalRange.get();
        double rangeSq = (double) range * range;
        Vec3d nearest = route.getFirst();
        double dx = mc.player.getX() - nearest.x;
        double dz = mc.player.getZ() - nearest.z;
        if (dx * dx + dz * dz <= rangeSq) {
            long key = xzKey((int) nearest.x, (int) nearest.z);
            if (!visitedXZ.contains(key)) {
                visitedXZ.add(key);
                info("已到达路径点 " + (int) nearest.x + "," + (int) nearest.z
                    + " 范围" + range + "内，加入黑名单（剩余 " + (route.size() - 1) + " 个点）");
                saveVisited();
                // Remove the reached point from the front of the route (no full recalculation)
                if (route.size() > 1) {
                    route = new ArrayList<>(route.subList(1, route.size()));
                } else {
                    route = Collections.emptyList();
                    // All waypoints visited – play completion sound
                    playCompletionSound();
                }
                saveRoute();
            }
        }
    }
    /**
     * 计算扇形 [startAngle, startAngle + 2Π/div] 半径 maxR 在 xz 平面上的
     * 保守外接包围盒。返回 {minX, maxX, minZ, maxZ}（世界方块坐标）。
     * div == 1 时返回以 (cx,cz) 为中心、边长 2*maxR 的完整矩形。
     */
    private static double[] sectorBoundingBox(double cx, double cz, double maxR,
                                              double startAngle, int div) {
        if (div <= 1) {
            return new double[]{cx - maxR, cx + maxR, cz - maxR, cz + maxR};
        }

        double arc = 2 * Math.PI / div;
        double endAngle = startAngle + arc;

        double minX = cx, maxX = cx, minZ = cz, maxZ = cz;  // 中心点先作初始极值

        // 用局部 helper 避免重复代码
        double[] candidates = new double[]{
                cx + maxR * Math.cos(startAngle), cz + maxR * Math.sin(startAngle),
                cx + maxR * Math.cos(endAngle),   cz + maxR * Math.sin(endAngle)
        };
        // candidates 存的是 x0,z0,x1,z1
        minX = Math.min(cx, Math.min(candidates[0], candidates[2]));
        maxX = Math.max(cx, Math.max(candidates[0], candidates[2]));
        minZ = Math.min(cz, Math.min(candidates[1], candidates[3]));
        maxZ = Math.max(cz, Math.max(candidates[1], candidates[3]));

        // 弧上轴方向极值点：0, Π/2, Π, 3Π/2
        for (double axis = 0; axis < 2 * Math.PI; axis += Math.PI / 2) {
            if (angleInSector(axis, startAngle, endAngle)) {
                double px = cx + maxR * Math.cos(axis);
                double pz = cz + maxR * Math.sin(axis);
                minX = Math.min(minX, px);
                maxX = Math.max(maxX, px);
                minZ = Math.min(minZ, pz);
                maxZ = Math.max(maxZ, pz);
            }
        }
        return new double[]{minX, maxX, minZ, maxZ};
    }

    /** 判断角度 a 是否在扇形 [start, end] 内（end 可超过 2Π 表示跨边界）。 */
    private static boolean angleInSector(double a, double start, double end) {
        a = ((a % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI);
        start = ((start % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI);
        if (end <= 2 * Math.PI) {
            return a >= start && a <= end;
        }
        return a >= start || a <= end - 2 * Math.PI;
    }

    /** 扫描单个 region；命中返回 FoundCity，否则 null。 */
    private static FoundCity tryScanRegion(
            EndCity endCity, ChunkRand rand, BiomeSource biomeSrc, TerrainGenerator terrain,
            EndCityGenerator gen, long seed, int rx, int rz,
            int cx, int cz, int maxDist, boolean requireShip,
            double sectorStart, int sectorDiv) {

        // ① 最廉价：结构位置（仅 region → CPos 的哈希/随机）
        CPos cp = endCity.getInRegion(seed, rx, rz, rand);
        if (cp == null) return null;

        // ② 廉价：世界坐标 + 半径剪枝（几次乘法）
        int bx = cp.getX() * 16 + 8, bz = cp.getZ() * 16 + 8;
        double dist = Math.sqrt((double)(bx - cx) * (bx - cx) + (bz - cz) * (bz - cz));
        if (dist > maxDist) return null;

        // ③ 廉价：扇形剪枝（一次 atan2）
        if (sectorDiv > 1) {
            double angle = Math.atan2(bz - cz, bx - cx);
            if (angle < 0) angle += 2 * Math.PI;
            double arc = 2 * Math.PI / sectorDiv;
            double end = sectorStart + arc;
            boolean inSector = (end <= 2 * Math.PI)
                    ? (angle >= sectorStart && angle < end)
                    : (angle >= sectorStart || angle < end - 2 * Math.PI);
            if (!inSector) return null;
        }

        // ④ 中价：生态/地形校验（~30-100μs/次）
        if (!endCity.canSpawn(cp, biomeSrc)) return null;
        if (!endCity.canGenerate(cp, terrain)) return null;

        // ⑤ 最贵：实际生成末地城结构（~ms/次）
        BPos elytraPos = null;
        boolean hasShip = false;
        try {
            gen.generate(terrain, cp.getX(), cp.getZ(), rand);
            hasShip = gen.hasShip();
            if (hasShip) {
                for (var e : gen.getChestsPos()) {
                    if (e.getFirst() == EndCityGenerator.LootType.SHIP_ELYTRA) {
                        elytraPos = e.getSecond();
                        break;
                    }
                }
            }
            gen.reset();
        } catch (Exception ex) { gen.reset(); }

        if (requireShip && !hasShip) return null;

        int y = terrain.getHeightInGround(bx, bz);
        if (hasShip && elytraPos != null) y = elytraPos.getY();

        return new FoundCity(
                new BlockPos(bx, y, bz),
                elytraPos != null ? new BlockPos(elytraPos.getX(), elytraPos.getY(), elytraPos.getZ()) : null,
                hasShip, (int) dist);
    }

    // ── 种子搜索 ────────────────────────────────────────────────────

    private void performSeedSearch() {
        if (searching) { info("搜索进行中，请稍候"); return; }

        long seed = getWorldSeedLong();
        if (seed == 0L) { error("请先设置世界种子"); return; }

        MCVersion ver = resolveVersion();
        if (ver == null) { error("无法解析MC版本: " + mcVersion.get()); return; }

        final long    fSeed        = seed;
        final MCVersion fVer       = ver;
        final int     fCx          = centerX.get();
        final int     fCz          = centerZ.get();
        final boolean fLimitShip   = limitShipCount.get();          // ← 新增
        final int     fTargetShips = targetShipCount.get();         // ← 新增
        // 启用按船数限制时半径失效
        final int     fRadius      = fLimitShip ? Integer.MAX_VALUE : searchRadius.get();  // ← 改
        final boolean fRequireShip = requireShip.get();
        final boolean fSkipBL      = skipBlacklisted.get();
        final int     fBLRadius    = blacklistRadius.get();
        final String  fWorld       = BlacklistUtils.worldKey();
        final double fSectorStart = sectorStartAngle.get();
        final int    fSectorDiv   = sectorDivisions.get();

        double arc = 2 * Math.PI / fSectorDiv;
        String sectorInfo = fSectorDiv > 1
                ? String.format(" sector=[%.2f, %.2f] %.0f°",
                fSectorStart, fSectorStart + arc, Math.toDegrees(arc))
                : "";
        info(String.format("种子搜索开始（后台）: seed=%d ver=%s center=(%d,%d) %s%s",
                fSeed, fVer, fCx, fCz,
                fLimitShip ? ("目标船数=" + fTargetShips) : ("r=" + fRadius),
                sectorInfo));

        clearAuxiliaryJson();

        searching = true;
        cancelSearch = false;
        searchProgress = 0;
        searchTotal = 0;
        lastError = null;
        final int mySession = searchSession.incrementAndGet();

        Thread t = new Thread(() -> {
            List<FoundCity> result = new ArrayList<>();
            String localErr = null;
            int foundShips = 0;              // ← 后台线程本地船数
            boolean reachedTarget = false;

            try {
                EndCity endCity = new EndCity(fVer);
                ChunkRand rand = new ChunkRand();
                BiomeSource biomeSrc = BiomeSource.of(Dimension.END, fVer, fSeed);
                TerrainGenerator terrain = TerrainGenerator.of(Dimension.END, biomeSrc);
                EndCityGenerator gen = new EndCityGenerator(fVer);

                int spacing = endCity.getSpacing();
                int crX = Math.floorDiv(fCx, 16 * spacing);
                int crZ = Math.floorDiv(fCz, 16 * spacing);

                int progress = 0;

                if (!fLimitShip) {
                    int rr = Math.floorDiv(fRadius, 16 * spacing) + 1;
                    int rxMin = crX - rr, rxMax = crX + rr;
                    int rzMin = crZ - rr, rzMax = crZ + rr;

                    // ── 扇形包围盒裁剪 ──
                    if (fSectorDiv > 1) {
                        double[] bb = sectorBoundingBox(fCx, fCz, fRadius, fSectorStart, fSectorDiv);
                        // 世界坐标 → 区块坐标（向外取整，保证覆盖）
                        int bbRxMin = Math.floorDiv((int) Math.floor(bb[0] - 8), 16 * spacing);
                        int bbRxMax = Math.floorDiv((int) Math.ceil (bb[1] - 8), 16 * spacing);
                        int bbRzMin = Math.floorDiv((int) Math.floor(bb[2] - 8), 16 * spacing);
                        int bbRzMax = Math.floorDiv((int) Math.ceil (bb[3] - 8), 16 * spacing);
                        // 与半径矩形取交集
                        rxMin = Math.max(rxMin, bbRxMin);
                        rxMax = Math.min(rxMax, bbRxMax);
                        rzMin = Math.max(rzMin, bbRzMin);
                        rzMax = Math.min(rzMax, bbRzMax);
                        if (rxMin > rxMax || rzMin > rzMax) {
                            // 包围盒与半径矩形无交集（理论上不会出现，防御）
                            searchTotal = 0;
                        }
                    }

                    searchTotal = (rxMax - rxMin + 1) * (rzMax - rzMin + 1);

                    outer:
                    for (int rx = rxMin; rx <= rxMax; rx++) {
                        for (int rz = rzMin; rz <= rzMax; rz++) {
                            if (cancelSearch) break outer;
                            searchProgress = ++progress;

                            FoundCity c = tryScanRegion(endCity, rand, biomeSrc, terrain, gen,
                                    fSeed, rx, rz, fCx, fCz, fRadius, fRequireShip, fSectorStart, fSectorDiv);
                            if (c != null) result.add(c);
                        }
                    }
                } else {
                    // ── 按船数限制：环扫描，由近到远，达标即停 ──
                    // 环数上界：保证不会无限跑；30,000,000 是世界边界
                    int maxRing = Math.floorDiv(30_000_000, 16 * spacing) + 1;

                    outer:
                    for (int ring = 0; ring <= maxRing; ring++) {
                        for (int rx = crX - ring; rx <= crX + ring; rx++) {
                            for (int rz = crZ - ring; rz <= crZ + ring; rz++) {
                                // 只处理当前环边界
                                if (Math.max(Math.abs(rx - crX), Math.abs(rz - crZ)) != ring) continue;
                                if (cancelSearch) break outer;
                                searchProgress = ++progress;

                                FoundCity c = tryScanRegion(endCity, rand, biomeSrc, terrain, gen,
                                        fSeed, rx, rz, fCx, fCz, Integer.MAX_VALUE, fRequireShip, fSectorStart, fSectorDiv);
                                if (c != null) {
                                    result.add(c);
                                    if (c.hasShip) foundShips++;
                                    if (foundShips >= fTargetShips) {
                                        reachedTarget = true;
                                        break outer;
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                localErr = e.getMessage();
            }

            int skippedByBL = 0;
            if (fSkipBL && fWorld != null && !result.isEmpty()) {
                int before = result.size();
                result.removeIf(c -> {
                    BlockPos p = (c.hasShip && c.elytraPos != null) ? c.elytraPos : c.position;
                    return BlacklistUtils.isNearBlacklisted(fWorld, p.getX(), p.getZ(), fBLRadius);
                });
                skippedByBL = before - result.size();
            }

            final String        fErr          = localErr;
            final List<FoundCity> fResult     = result;
            final boolean       fCancelled    = cancelSearch;
            final int           fSkippedByBL  = skippedByBL;
            final int           fFoundShips   = foundShips;
            final boolean       fReachedTarget = reachedTarget;

            mc.execute(() -> {
                if (mySession != searchSession.get()) return;
                searching = false;
                cancelSearch = false;

                if (!isActive()) return;

                if (fCancelled) {
                    foundCities.clear();
                    route = Collections.emptyList();
                    activeAlgorithm = null;
                    searchTotal = 0;
                    searchProgress = 0;
                    lastError = null;
                    saveRoute();
                    info("已取消搜索并清除结果");
                    return;
                }

                if (fErr != null) {
                    lastError = fErr;
                    searchTotal = 0;
                    searchProgress = 0;
                    error("搜索出错: " + fErr);
                    return;
                }

                foundCities.clear();
                foundCities.addAll(fResult);
                foundCities.sort(Comparator.comparingInt(a -> a.distance));
                if (fSkippedByBL > 0) {
                    info("已跳过 " + fSkippedByBL + " 艘黑名单中的末地船");
                }
                if (fLimitShip) {
                    info("找到 " + fFoundShips + " 艘末地船"
                            + (fReachedTarget ? "，达到目标 " + fTargetShips + "，停止搜索"
                            : "，未达目标 " + fTargetShips + "（已扫到边界）"));
                }
                reportResults();

                // ── 搜索成功后推进始边 ─────────────────────────
                if (fSectorDiv > 1) {
                    double arc2 = 2 * Math.PI / fSectorDiv;
                    double newStart = (fSectorStart + arc2) % (2 * Math.PI);
                    if (newStart >= 2 * Math.PI - 1e-9) newStart = 0.0;   // 浮点归零
                    sectorStartAngle.set(newStart);
                    info(String.format("已推进始边: %.3f → %.3f  (%.0f° → %.0f°)",
                            fSectorStart, newStart,
                            Math.toDegrees(fSectorStart), Math.toDegrees(newStart)));
                }
            });
        }, "ElytraSeedSearch");

        t.setDaemon(true);
        t.start();
    }

    @Override
    public String getInfoString() {
        if (lastError != null) return "err: " + lastError;

        if (searching) {
            if (limitShipCount.get()) {
                return "找船 " + searchProgress + " 区域";   // 进度条式的 searchTotal 在环扫描下无意义
            }
            if (searchTotal > 0) return "搜索中 " + searchProgress + "/" + searchTotal;
            return "搜索中...";
        }

        if (searchTotal > 0 && searchProgress < searchTotal)
            return searchProgress + "/" + searchTotal;

        if (foundCities.isEmpty()) {
            return getWorldSeedLong() != 0 ? "点击搜索" : "设置种子";
        }
        long ships = foundCities.stream().filter(c -> c.hasShip).count();
        return foundCities.size() + "城/" + ships + "船";
    }

    // ── 报告 + 路径点 ──

    private void reportResults() {
        long ships = foundCities.stream().filter(c -> c.hasShip).count();
        info(String.format("完成! %d 末地城 | %d 末地船(鞘翅) | 种子=%d",
                foundCities.size(), ships, getWorldSeedLong()));

        int show = Math.min(20, foundCities.size());
        for (int i = 0; i < show; i++) {
            FoundCity c = foundCities.get(i);
            BlockPos p = c.elytraPos != null ? c.elytraPos : c.position;
            String tag = c.hasShip ? "§a[鞘翅]" : "§e[末地城]";
            info(String.format("  #%d: %s §f%d,%d,%d §7距离:%dm",
                    i + 1, tag, p.getX(), p.getY(), p.getZ(), c.distance));
        }

        if (addWaypoints.get()) addAllWaypoints();
        doCalculate();
    }

    private void addAllWaypoints() {
        int added = 0;
        for (FoundCity c : foundCities) {
            if (c.hasShip && c.elytraPos != null) {
                BlockPos p = c.elytraPos;
                if (PointUtils.addToWaypoints(p.getX(), p.getY(), p.getZ(),
                        "Elytra_" + p.getX() + "_" + p.getZ())) added++;
            } else {
                BlockPos p = c.position;
                if (PointUtils.addToWaypoints(p.getX(), p.getY(), p.getZ(),
                        "EndCity_" + p.getX() + "_" + p.getZ())) added++;
            }
        }
        if (added > 0) info("已添加 " + added + " 个路径点到Xaero");
    }

    /** Play sound when all waypoints have been reached. */
    private void playCompletionSound() {
        if (mc.player == null) return;
        try {
            mc.player.playSound(SoundEvent.of(Identifier.of("autoelytra", "xunluend")), 1.0f, 1.0f);
            info("所有路径点已到达！");
        } catch (Exception ignored) {}
    }
    private long getWorldSeedLong() {
        try { return Long.parseLong(worldSeedStr.get().trim()); }
        catch (NumberFormatException e) { return 0L; }
    }

    private long detectWorldSeed() {
        try {
            if (mc.getServer() != null) {
                var sp = mc.getServer().getSaveProperties();
                if (sp != null) return sp.getGeneratorOptions().getSeed();
            }
        } catch (Exception ignored) {}
        return 0L;
    }

    private MCVersion resolveVersion() {
        String v = mcVersion.get().trim();
        try { return MCVersion.fromString(v); } catch (Exception ignored) {}
        // fallback: common aliases → standard name
        Map<String, String> m = new LinkedHashMap<>();
        m.put("1.21.4", "1.21.4"); m.put("1.21.3", "1.21.3"); m.put("1.21.1", "1.21");
        m.put("1.21", "1.21"); m.put("1.20.6", "1.20.5"); m.put("1.20.4", "1.20.3");
        m.put("1.20.2", "1.20"); m.put("1.20.1", "1.20"); m.put("1.20", "1.20");
        m.put("1.19.4", "1.19"); m.put("1.19.3", "1.19"); m.put("1.19.2", "1.19");
        m.put("1.19.1", "1.19"); m.put("1.19", "1.19");
        m.put("1.18.2", "1.18"); m.put("1.18.1", "1.18"); m.put("1.18", "1.18");
        m.put("1.17.1", "1.17"); m.put("1.17", "1.17");
        m.put("1.16.5", "1.16_5"); m.put("1.16", "1.16");
        if (m.containsKey(v)) {
            try { return MCVersion.fromString(m.get(v)); } catch (Exception ignored) {}
        }
        return null;
    }

    private static class FoundCity {
        final BlockPos position, elytraPos;
        final boolean hasShip;
        final int distance;
        FoundCity(BlockPos p, BlockPos ep, boolean hs, int d) {
            position = p; elytraPos = ep; hasShip = hs; distance = d;
        }
    }

    // ── Render ────────────────────────────────────────────────────────

    @EventHandler
    private void onRender3D(Render3DEvent event) {
        // ── 原 ElytraFinder：末地城/末地船方块 ─────────────
        if (!foundCities.isEmpty() && mc.player != null) {
            SettingColor cc = cityColor.get(), sc = shipColor.get();
            double hw = renderBoxSize.get() / 2.0;
            double maxSq = 500.0 * 500.0;
            double px = mc.player.getX(), py = mc.player.getY() + 1.0, pz = mc.player.getZ();
            for (FoundCity c : foundCities) {
                BlockPos pos = c.hasShip && c.elytraPos != null ? c.elytraPos : c.position;
                double dx = pos.getX() + 0.5 - px, dy = pos.getY() + 0.5 - py, dz = pos.getZ() + 0.5 - pz;
                if (dx * dx + dy * dy + dz * dz > maxSq) continue;
                SettingColor col = c.hasShip ? sc : cc;
                event.renderer.box(
                        pos.getX() + 0.5 - hw, pos.getY() + 0.5 - hw, pos.getZ() + 0.5 - hw,
                        pos.getX() + 0.5 + hw, pos.getY() + 0.5 + hw, pos.getZ() + 0.5 + hw,
                        col, col, ShapeMode.Both, 0);
            }
        }

        if (route.isEmpty()) return;
        double maxDist = renderChunks.get() * 16.0;
        double maxSq = maxDist * maxDist;
        double px = mc.player.getX(), pz = mc.player.getZ();

        // ── Route lines ──────────────────────────────────────────────
        if (showRoute.get()) {
            SettingColor c = lineColor.get();
            double y = mc.player.getY() + 1.0;

            List<Vec3d> renderPts = new ArrayList<>();
            renderPts.add(new Vec3d(px, y, pz));

            // Segment 0: player → first waypoint
            renderPts.add(new Vec3d(route.getFirst().x, y, route.getFirst().z));

            // Rest: straight at Y=100
            for (int i = 1; i < route.size(); i++) {
                renderPts.add(new Vec3d(route.get(i).x, 100.0, route.get(i).z));
            }
            for (int i = 0; i < renderPts.size() - 1; i++) {
                Vec3d a = renderPts.get(i), b = renderPts.get(i + 1);
                double dax = a.x - px, daz = a.z - pz, dbx = b.x - px, dbz = b.z - pz;
                if (dax * dax + daz * daz > maxSq && dbx * dbx + dbz * dbz > maxSq) continue;

                double dx = b.x - a.x, dz = b.z - a.z;
                double len = Math.sqrt(dx * dx + dz * dz);
                if (len < 0.001) continue;
                double ux = dx / len, uz = dz / len;
                double ex = -uz * 0.12, ez = ux * 0.12;
                double segY = (a.y + b.y) * 0.5;

                // 修复点 3 ：只渲染玩家视野内的box，防止卡死
                double toPlayerX = px - a.x, toPlayerZ = pz - a.z;
                double tNear = toPlayerX * ux + toPlayerZ * uz;
                double perpX = toPlayerX - ux * tNear;
                double perpZ = toPlayerZ - uz * tNear;
                double distToLineSq = perpX * perpX + perpZ * perpZ;
                if (distToLineSq > maxSq) continue;
                double half = Math.sqrt(maxSq - distToLineSq);
                double tStart = Math.max(0, tNear - half);
                double tEnd   = Math.min(len, tNear + half);
                if (tEnd <= tStart) continue;

                // 最多渲染200个box
                double visibleLen = tEnd - tStart;
                double step = Math.max(0.1, visibleLen / 200.0);

                double halfLen = step * 0.5;

                for (double t = tStart; t < tEnd; t += step) {
                    double cx = a.x + ux * t, cz = a.z + uz * t;
                    event.renderer.box(
                            cx - ux * halfLen - ex, segY - 0.12, cz - uz * halfLen - ez,
                            cx + ux * halfLen + ex, segY + 0.12, cz + uz * halfLen + ez,
                            c, c, ShapeMode.Sides, 0);
                }
            }
        }

        // ── Beacon beams ──────────────────────────────────────────────
        if (showBeam.get()) {
            SettingColor bc = beamColor.get();
            double bw = beamWidth.get();
            double minY = beamMinY.get();
            double maxY = beamMaxY.get();
            for (Vec3d pt : route) {
                double ddx = pt.x - px, ddz = pt.z - pz;
                if (ddx * ddx + ddz * ddz > maxSq) continue;
                event.renderer.box(
                        pt.x - bw, minY, pt.z - bw,
                        pt.x + bw, maxY, pt.z + bw,
                        bc, bc, ShapeMode.Sides, 0);
            }
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private String detectWorld() {
        if (mc == null) return null;
        try { if (mc.getCurrentServerEntry() != null) return "Multiplayer_" + mc.getCurrentServerEntry().address.replace(":", "_"); } catch (Exception ignored) {}
        try { if (mc.getServer() != null) { var sp = mc.getServer().getSaveProperties(); if (sp != null) return sp.getLevelName(); } } catch (Exception ignored) {}
        return null;
    }

    /**
     * 清空 AutoElytra/<world>/ 下的辅助坐标文件。
     * 与 LockEnd.clearZuobiao() 保持一致：写空数组 "[]"，不是空文件。
     */
    private void clearAuxiliaryJson() {
        String world = loadedWorld != null ? loadedWorld : detectWorld();
        if (world == null) {
            info("未检测到世界，跳过清空辅助坐标");
            return;
        }
        int cleared = 0;
        for (String name : AUX_JSON_FILES) {
            Path f = LUJD_DIR.resolve(world).resolve(name);
            try {
                Files.createDirectories(f.getParent());
                Files.writeString(f, "[]");
                cleared++;
            } catch (IOException e) {
                error("清空 " + name + " 失败: " + e.getMessage());
            }
        }
        if (cleared > 0) info("已清空 " + cleared + " 个辅助坐标文件（zuobiao.json / ItemFrame.json）");
    }

    private void saveVisited() {
        if (visitedXZ.isEmpty()) return;
        String world = loadedWorld != null ? loadedWorld : detectWorld();
        if (world == null) return;
        Path f = LUJD_DIR.resolve(world).resolve("visited.json");
        // If file existed before but is now gone, user deleted it → clear memory instead
        if (visitedFileExisted && !Files.isRegularFile(f)) {
            visitedXZ.clear();
            visitedFileExisted = false;
            return;
        }
        try {
            List<String> list = new ArrayList<>();
            for (long key : visitedXZ) {
                int x = (int)(key >> 32), z = (int) key;
                list.add("  {\"x\":" + x + ",\"z\":" + z + "}");
            }
            Files.createDirectories(f.getParent());
            Files.writeString(f, "[\n" + String.join(",\n", list) + "\n]");
            visitedFileExisted = true;
        } catch (IOException ignored) {}
    }

    private void loadVisited() {
        if (loadedWorld == null) return;
        Path f = LUJD_DIR.resolve(loadedWorld).resolve("visited.json");
        if (!Files.isRegularFile(f)) {
            // File was deleted externally → clear memory too
            if (visitedFileExisted) visitedXZ.clear();
            visitedFileExisted = false;
            return;
        }
        visitedFileExisted = true;
        visitedXZ.clear();
        try {
            for (String line : Files.readAllLines(f)) {
                line = line.trim();
                if (!line.startsWith("{")) continue;
                int xi = line.indexOf("\"x\":"), zi = line.indexOf("\"z\":");
                if (xi < 0 || zi < 0) continue;
                int xe = line.indexOf(",", xi + 4), ze = line.indexOf("}", zi + 4);
                if (xe < 0) xe = line.indexOf("}", xi + 4);
                if (ze < 0) ze = line.length();
                try {
                    int x = Integer.parseInt(line.substring(xi + 4, xe).trim());
                    int z = Integer.parseInt(line.substring(zi + 4, ze).trim());
                    visitedXZ.add(xzKey(x, z));
                } catch (NumberFormatException ignored) {}
            }
        } catch (IOException ignored) {}
    }

    /** Save current route to lujd/<world>/route.json so it persists across sessions. */
    private void saveRoute() {
        if (route == null) return;
        String world = loadedWorld != null ? loadedWorld : detectWorld();
        if (world == null) return;
        Path f = LUJD_DIR.resolve(world).resolve("route.json");
        try {
            List<String> list = new ArrayList<>();
            for (Vec3d pt : route) {
                list.add("  {\"x\":" + (int) pt.x + ",\"z\":" + (int) pt.z + "}");
            }
            Files.createDirectories(f.getParent());
            String algo = activeAlgorithm != null ? activeAlgorithm.name() : algorithm.get().name();
            String json = "{\n  \"algorithm\":\"" + algo + "\",\n  \"points\":[\n"
                + String.join(",\n", list) + "\n  ]\n}";
            Files.writeString(f, json);
        } catch (IOException ignored) {}
    }

    /** Load previously saved route from lujd/<world>/route.json. */
    private void loadRoute() {
        if (loadedWorld == null) return;
        Path f = LUJD_DIR.resolve(loadedWorld).resolve("route.json");
        if (!Files.isRegularFile(f)) { route = Collections.emptyList(); return; }
        try {
            String raw = Files.readString(f).trim();
            // Parse algorithm
            int algoIdx = raw.indexOf("\"algorithm\":\"");
            if (algoIdx >= 0) {
                int algoStart = algoIdx + 14;
                int algoEnd = raw.indexOf("\"", algoStart);
                if (algoEnd > algoStart) {
                    try { activeAlgorithm = Algorithm.valueOf(raw.substring(algoStart, algoEnd)); }
                    catch (IllegalArgumentException ignored) {}
                }
            }
            // Parse points array
            List<Vec3d> pts = new ArrayList<>();
            int arrStart = raw.indexOf("\"points\":[");
            if (arrStart < 0) { route = Collections.emptyList(); return; }
            int brace = raw.indexOf("{", arrStart);
            while (brace >= 0) {
                int endBrace = raw.indexOf("}", brace);
                if (endBrace < 0) break;
                String entry = raw.substring(brace, endBrace + 1);
                int xi = entry.indexOf("\"x\":"), zi = entry.indexOf("\"z\":");
                if (xi >= 0 && zi >= 0) {
                    int xe = entry.indexOf(",", xi + 4);
                    if (xe < 0) xe = entry.indexOf("}", xi + 4);
                    int ze = entry.indexOf("}", zi + 4);
                    if (ze < 0) ze = entry.length();
                    try {
                        int x = Integer.parseInt(entry.substring(xi + 4, xe).trim());
                        int z = Integer.parseInt(entry.substring(zi + 4, ze).trim());
                        pts.add(new Vec3d(x + 0.5, 0, z + 0.5));
                    } catch (NumberFormatException ignored) {}
                }
                brace = raw.indexOf("{", endBrace + 1);
            }
            // Filter out already-visited waypoints
            List<Vec3d> filtered = new ArrayList<>();
            for (Vec3d pt : pts) {
                if (!visitedXZ.contains(xzKey((int) pt.x, (int) pt.z))) {
                    filtered.add(pt);
                }
            }
            route = filtered;
        } catch (IOException e) {
            route = Collections.emptyList();
        }
    }

    private static long xzKey(int x, int z) { return (long) x << 32 | (z & 0xFFFFFFFFL); }
}
