package com.aurora.addon.modules.elytra.elytracollect;

import net.minecraft.util.math.Vec3d;

import java.util.*;

public final class CalculateRoute {

    private CalculateRoute() {}

    // ── 公共入口 ──────────────────────────────────────────────

    /** 最小瓶颈 + 约束最近邻 + 2-opt/Or-opt + ILS。 */
    public static List<Vec3d> calculateBottleneck(List<Vec3d> pts, double px, double pz,
                                                  int ilsIter, int k, double epsilon) {
        int n = pts.size();
        if (n == 0) return Collections.emptyList();
        if (n == 1) return new ArrayList<>(pts);

        // 1) 距离矩阵（float）
        float[][] dist = new float[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                float dx = (float) (pts.get(i).x - pts.get(j).x);
                float dz = (float) (pts.get(i).z - pts.get(j).z);
                dist[i][j] = dist[j][i] = (float) Math.sqrt(dx * dx + dz * dz);
            }
        }

        // 2) 度约束 Kruskal 求最小瓶颈 B*
        double B = bottleneckKruskal(n, dist);
        if (B <= 0) B = 1;
        float maxHop = (float) (B * (1.0 + Math.max(0, epsilon)));

        // 3) kNN
        int kk = Math.max(4, Math.min(k, n - 1));
        int[][] knn = buildKNN(n, dist, kk);

        // 4) 起点：离玩家最近的点
        int start = 0;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            double dx = pts.get(i).x - px, dz = pts.get(i).z - pz;
            double d = dx * dx + dz * dz;
            if (d < bestD) { bestD = d; start = i; }
        }

        // 5) 约束最近邻构造
        List<Integer> path = constrainedNN(n, dist, knn, start, maxHop);
        int[] pos = new int[n];
        for (int i = 0; i < n; i++) pos[path.get(i)] = i;

        // 6) 2-opt + Or-opt 交替收敛
        for (int round = 0; round < 25; round++) {
            boolean imp = false;
            while (twoOptPass(path, dist, maxHop, knn, pos)) imp = true;
            while (orOptPass(path, dist, maxHop, pos)) imp = true;
            if (!imp) break;
        }

        // 7) ILS
        if (ilsIter > 0) {
            Random rng = new Random(0x5EEDL);
            List<Integer> best = new ArrayList<>(path);
            double bestLen = pathLength(best, dist);
            List<Integer> current = new ArrayList<>(path);
            for (int it = 0; it < ilsIter; it++) {
                List<Integer> p = doubleBridge(current, rng);
                int[] ppos = new int[n];
                for (int i = 0; i < n; i++) ppos[p.get(i)] = i;
                for (int r = 0; r < 25; r++) {
                    boolean imp = twoOptPass(p, dist, maxHop, knn, ppos);
                    if (orOptPass(p, dist, maxHop, ppos)) imp = true;
                    if (!imp) break;
                }
                double len = pathLength(p, dist);
                if (len < bestLen) {
                    bestLen = len;
                    best = new ArrayList<>(p);
                    current = p;
                } else if (len < bestLen * 1.02) {
                    current = p;
                }
            }
            path = best;
        }

        // 转回 Vec3d
        List<Vec3d> result = new ArrayList<>(n);
        for (int idx : path) result.add(pts.get(idx));
        return result;
    }

    /** 无约束最近邻。 */
    public static List<Vec3d> calculateNearestNeighbor(List<Vec3d> pts, double px, double pz) {
        int n = pts.size();
        List<Vec3d> out = new ArrayList<>(n);
        boolean[] used = new boolean[n];
        while (out.size() < n) {
            int best = -1;
            double bestD = Double.MAX_VALUE;
            for (int i = 0; i < n; i++) {
                if (used[i]) continue;
                double dx, dz;
                if (out.isEmpty()) {
                    dx = pts.get(i).x - px;
                    dz = pts.get(i).z - pz;
                } else {
                    Vec3d last = out.getLast();
                    dx = pts.get(i).x - last.x;
                    dz = pts.get(i).z - last.z;
                }
                double d = dx * dx + dz * dz;
                if (d < bestD) { bestD = d; best = i; }
            }
            if (best < 0) break;
            used[best] = true;
            out.add(pts.get(best));
        }
        return out;
    }

    /** 返回 {瓶颈, 总长}，用于日志。 */
    public static double[] stats(List<Vec3d> route, double px, double pz) {
        if (route.isEmpty()) return new double[]{0, 0};
        double maxD = 0, sum = 0;
        double prevX = px, prevZ = pz;
        for (Vec3d p : route) {
            double dx = p.x - prevX, dz = p.z - prevZ;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d > maxD) maxD = d;
            sum += d;
            prevX = p.x; prevZ = p.z;
        }
        return new double[]{maxD, sum};
    }

    // ── 以下全部是原 RouteOptimizer 的私有实现 ─────────────────

    private static final class KEdge implements Comparable<KEdge> {
        final int u, v;
        final float w;
        KEdge(int u, int v, float w) { this.u = u; this.v = v; this.w = w; }
        @Override public int compareTo(KEdge o) { return Float.compare(this.w, o.w); }
    }

    private static int find(int[] p, int x) {
        while (p[x] != x) { p[x] = p[p[x]]; x = p[x]; }
        return x;
    }

    private static double bottleneckKruskal(int n, float[][] dist) {
        if (n <= 1) return 0;
        int E = n * (n - 1) / 2;
        KEdge[] edges = new KEdge[E];
        int idx = 0;
        for (int i = 0; i < n; i++)
            for (int j = i + 1; j < n; j++)
                edges[idx++] = new KEdge(i, j, dist[i][j]);
        Arrays.sort(edges);

        int[] parent = new int[n];
        int[] deg = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        int added = 0;
        for (KEdge e : edges) {
            int ru = find(parent, e.u), rv = find(parent, e.v);
            if (ru == rv) continue;
            if (deg[e.u] >= 2 || deg[e.v] >= 2) continue;
            parent[ru] = rv;
            deg[e.u]++; deg[e.v]++;
            if (++added == n - 1) return e.w;
        }
        return edges[edges.length - 1].w;
    }

    private static int[][] buildKNN(int n, float[][] dist, int k) {
        int kk = Math.min(k, n - 1);
        int[][] knn = new int[n][kk];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        for (int i = 0; i < n; i++) {
            final int fi = i;
            Arrays.sort(order, (a, b) -> Float.compare(dist[fi][a], dist[fi][b]));
            int c = 0;
            for (int idx = 0; idx < n && c < kk; idx++) {
                if (order[idx] == i) continue;
                knn[i][c++] = order[idx];
            }
        }
        return knn;
    }

    private static List<Integer> constrainedNN(int n, float[][] dist, int[][] knn,
                                               int start, float maxHop) {
        List<Integer> path = new ArrayList<>(n);
        boolean[] used = new boolean[n];
        path.add(start);
        used[start] = true;
        int cur = start;
        for (int step = 1; step < n; step++) {
            int best = -1;
            float bestD = Float.MAX_VALUE;
            for (int cand : knn[cur]) {
                if (used[cand]) continue;
                float d = dist[cur][cand];
                if (d <= maxHop + 1e-3f && d < bestD) { bestD = d; best = cand; }
            }
            if (best < 0) {
                for (int i = 0; i < n; i++) {
                    if (used[i]) continue;
                    float d = dist[cur][i];
                    if (d < bestD) { bestD = d; best = i; }
                }
            }
            if (best < 0) break;
            path.add(best);
            used[best] = true;
            cur = best;
        }
        return path;
    }

    private static boolean twoOptPass(List<Integer> path, float[][] dist,
                                      float maxHop, int[][] knn, int[] pos) {
        int n = path.size();
        if (n < 4) return false;
        boolean improved = false;
        for (int i = 0; i < n - 1; i++) {
            int a = path.get(i);
            for (int cand : knn[a]) {
                int j = pos[cand];
                if (j <= i + 1) continue;
                float newD1 = dist[a][path.get(j)];
                if (newD1 > maxHop + 1e-3f) continue;
                float delta;
                if (j < n - 1) {
                    float newD2 = dist[path.get(i + 1)][path.get(j + 1)];
                    if (newD2 > maxHop + 1e-3f) continue;
                    float oldD1 = dist[a][path.get(i + 1)];
                    float oldD2 = dist[path.get(j)][path.get(j + 1)];
                    delta = newD1 + newD2 - oldD1 - oldD2;
                } else {
                    float oldD1 = dist[a][path.get(i + 1)];
                    delta = newD1 - oldD1;
                }
                if (delta < -1e-3f) {
                    reverseSegment(path, i + 1, j, pos);
                    improved = true;
                    break;
                }
            }
        }
        return improved;
    }

    private static void reverseSegment(List<Integer> path, int i, int j, int[] pos) {
        while (i < j) {
            int a = path.get(i), b = path.get(j);
            path.set(i, b); path.set(j, a);
            pos[a] = j; pos[b] = i;
            i++; j--;
        }
    }

    private static boolean orOptPass(List<Integer> path, float[][] dist,
                                     float maxHop, int[] pos) {
        int n = path.size();
        if (n < 4) return false;
        for (int i = 0; i < n; i++) {
            int v = path.get(i);
            int prev = i > 0 ? path.get(i - 1) : -1;
            int next = i < n - 1 ? path.get(i + 1) : -1;
            float removeGain;
            if (prev >= 0 && next >= 0)
                removeGain = dist[prev][v] + dist[v][next] - dist[prev][next];
            else if (prev >= 0) removeGain = dist[prev][v];
            else if (next >= 0) removeGain = dist[v][next];
            else continue;

            for (int j = 0; j < n - 1; j++) {
                if (j == i - 1 || j == i) continue;
                int jp = path.get(j), jn = path.get(j + 1);
                if (dist[jp][v] > maxHop + 1e-3f) continue;
                if (dist[v][jn] > maxHop + 1e-3f) continue;
                float add = dist[jp][v] + dist[v][jn] - dist[jp][jn];
                if (add - removeGain < -1e-3f) {
                    List<Integer> np = new ArrayList<>(n);
                    for (int k = 0; k < n; k++) {
                        if (k == i) continue;
                        np.add(path.get(k));
                        if (k == j) np.add(v);
                    }
                    path.clear();
                    path.addAll(np);
                    for (int k = 0; k < n; k++) pos[path.get(k)] = k;
                    return true;
                }
            }
        }
        return false;
    }

    private static List<Integer> doubleBridge(List<Integer> path, Random rng) {
        int n = path.size();
        if (n < 8) return new ArrayList<>(path);
        int a = 1 + rng.nextInt(n - 3);
        int b = a + 1 + rng.nextInt(n - a - 2);
        int c = b + 1 + rng.nextInt(n - b - 1);
        List<Integer> r = new ArrayList<>(n);
        r.addAll(path.subList(0, a));
        r.addAll(path.subList(b, c));
        r.addAll(path.subList(a, b));
        r.addAll(path.subList(c, n));
        return r;
    }

    private static double pathLength(List<Integer> path, float[][] dist) {
        double sum = 0;
        for (int i = 0; i < path.size() - 1; i++) {
            sum += dist[path.get(i)][path.get(i + 1)];
        }
        return sum;
    }
}