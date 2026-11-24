package com.notesagent.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 语义布局：让**相似的术语聚在一起、不相似的被推开**，且不重叠。
 *
 * <p>四步（全部确定性，同一份数据每次结果相同）：
 * <ol>
 *   <li><b>PCA 起步</b>：把 1024 维投到二维，得到一个合理的初始形状；</li>
 *   <li><b>相似度力导向</b>：相似度高的互相吸引，所有点之间都有排斥力；</li>
 *   <li><b>碰撞消解</b>：把矩形重叠的节点推开，避免字叠字；</li>
 *   <li><b>边界夹紧</b>：保证所有节点都落在画布内（含节点自身的宽高）。</li>
 * </ol>
 *
 * <p>为什么不用随机初始化的力导向：那样同一份数据刷新两次会画出不同的图。
 * 这里初始位置来自 PCA、迭代次数固定、遍历顺序固定，所以结果是可复现的。
 */
public final class SemanticLayout {

    /** 画布与节点尺寸（与前端 GraphView 保持一致）。 */
    public static final double CANVAS_W = 1200;
    public static final double CANVAS_H = 780;
    public static final double NODE_W = 104;
    public static final double NODE_H = 32;
    private static final double PADDING = 28;

    /** 力导向迭代次数（固定，保证可复现）。 */
    private static final int FORCE_ITERATIONS = 320;
    /** 相似度高于它就产生吸引。 */
    private static final double SIM_THRESHOLD = 0.42;
    private static final double ATTRACT = 0.9;
    /** 排斥只在半径内生效（Fruchterman-Reingold 的做法，避免远处也在推）。 */
    private static final double REPEL_RADIUS = 150.0;
    private static final double REPEL_STRENGTH = 2.4;
    /** 长程排斥：让不同主题的簇彼此拉开（否则所有簇都挤在中间）。 */
    private static final double GLOBAL_REPEL = 5000.0;
    /** 边界力：靠近画布边缘才往回推，代替"向心力"。 */
    private static final double BOUNDARY_MARGIN = 90.0;
    private static final double BOUNDARY_FORCE = 0.12;
    private static final double MAX_STEP = 7.0;
    /** 节点数超过这个量级就不做力导向（相似度矩阵太大）。 */
    private static final int MAX_FORCE_NODES = 220;

    private SemanticLayout() {
    }

    public record Point(UUID termId, double x, double y) {
    }

    public static List<Point> project(Map<UUID, float[]> vectors) {
        List<UUID> ids = new ArrayList<>(vectors.keySet());
        ids.sort(UUID::compareTo);
        int n = ids.size();
        if (n == 0) {
            return List.of();
        }
        int dim = vectors.get(ids.get(0)).length;

        double[][] unit = unitVectors(ids, vectors, dim);
        double[][] centered = center(unit);

        double[] pc1 = powerIteration(centered, null, dim);
        double[] pc2 = powerIteration(centered, pc1, dim);

        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            for (int d = 0; d < dim; d++) {
                xs[i] += centered[i][d] * pc1[d];
                ys[i] += centered[i][d] * pc2[d];
            }
        }
        scaleToCanvas(xs, ys);

        if (n > 1 && n <= MAX_FORCE_NODES) {
            double[][] sim = similarity(centered);
            runForce(xs, ys, sim, n);
        }
        resolveCollisions(xs, ys, n);
        clamp(xs, ys, n);

        List<Point> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(new Point(ids.get(i), xs[i], ys[i]));
        }
        return out;
    }

    // ---------- 1) PCA ----------

    private static double[][] unitVectors(List<UUID> ids, Map<UUID, float[]> vectors, int dim) {
        double[][] u = new double[ids.size()][dim];
        for (int i = 0; i < ids.size(); i++) {
            float[] v = vectors.get(ids.get(i));
            double norm = 0;
            for (int d = 0; d < dim; d++) {
                norm += (double) v[d] * v[d];
            }
            norm = Math.sqrt(norm);
            for (int d = 0; d < dim; d++) {
                u[i][d] = norm == 0 ? 0 : v[d] / norm;
            }
        }
        return u;
    }

    private static double[][] center(double[][] u) {
        int n = u.length;
        int dim = u[0].length;
        double[] mean = new double[dim];
        for (double[] row : u) {
            for (int d = 0; d < dim; d++) {
                mean[d] += row[d] / n;
            }
        }
        double[][] c = new double[n][dim];
        for (int i = 0; i < n; i++) {
            for (int d = 0; d < dim; d++) {
                c[i][d] = u[i][d] - mean[d];
            }
        }
        return c;
    }

    private static void scaleToCanvas(double[] xs, double[] ys) {
        double minX = min(xs);
        double maxX = max(xs);
        double minY = min(ys);
        double maxY = max(ys);
        double spanX = Math.max(maxX - minX, 1e-9);
        double spanY = Math.max(maxY - minY, 1e-9);
        double usableW = CANVAS_W - 2 * PADDING - NODE_W;
        double usableH = CANVAS_H - 2 * PADDING - NODE_H;
        for (int i = 0; i < xs.length; i++) {
            xs[i] = PADDING + (xs[i] - minX) / spanX * usableW;
            ys[i] = PADDING + (ys[i] - minY) / spanY * usableH;
        }
    }

    // ---------- 2) 相似度力导向 ----------

    private static double[][] similarity(double[][] centered) {
        int n = centered.length;
        double[][] sim = new double[n][n];
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                double dot = 0;
                for (int d = 0; d < centered[i].length; d++) {
                    dot += centered[i][d] * centered[j][d];
                }
                double norm = Math.sqrt(sq(centered[i]) * sq(centered[j]));
                double s = norm == 0 ? 0 : dot / norm;
                sim[i][j] = s;
                sim[j][i] = s;
            }
        }
        return sim;
    }

    private static void runForce(double[] xs, double[] ys, double[][] sim, int n) {
        double[] dx = new double[n];
        double[] dy = new double[n];
        for (int iter = 0; iter < FORCE_ITERATIONS; iter++) {
            java.util.Arrays.fill(dx, 0);
            java.util.Arrays.fill(dy, 0);
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    double vx = xs[i] - xs[j];
                    double vy = ys[i] - ys[j];
                    double d2 = vx * vx + vy * vy;
                    if (d2 < 1e-6) {
                        vx = (i - j) * 0.01 + 0.001;
                        vy = (j - i) * 0.01 + 0.002;
                        d2 = vx * vx + vy * vy;
                    }
                    double d = Math.sqrt(d2);

                    // 排斥：只在 REPEL_RADIUS 内，线性衰减
                    if (d < REPEL_RADIUS) {
                        double f = REPEL_STRENGTH * (REPEL_RADIUS - d) / REPEL_RADIUS;
                        dx[i] += vx / d * f;
                        dy[i] += vy / d * f;
                        dx[j] -= vx / d * f;
                        dy[j] -= vy / d * f;
                    }
                    // 长程排斥：不设截断，让不同主题的簇分开
                    double g = GLOBAL_REPEL / Math.max(d2, 400);
                    dx[i] += vx / d * g;
                    dy[i] += vy / d * g;
                    dx[j] -= vx / d * g;
                    dy[j] -= vy / d * g;

                    // 吸引：相似度越高，拉得越紧
                    double s = sim[i][j];
                    if (s > SIM_THRESHOLD) {
                        double a = ATTRACT * (s - SIM_THRESHOLD) * Math.min(d, 90) / 30;
                        dx[i] -= vx / d * a;
                        dy[i] -= vy / d * a;
                        dx[j] += vx / d * a;
                        dy[j] += vy / d * a;
                    }
                }
            }
            for (int i = 0; i < n; i++) {
                applyBoundary(xs[i], ys[i], dx, dy, i);

                double len = Math.sqrt(dx[i] * dx[i] + dy[i] * dy[i]);
                double step = Math.min(len, MAX_STEP);
                if (len > 1e-9) {
                    xs[i] += dx[i] / len * step;
                    ys[i] += dy[i] / len * step;
                }
            }
            clamp(xs, ys, n);
        }
    }

    /** 只在靠近边缘时往回推，代替会压扁簇的向心力。 */
    private static void applyBoundary(double x, double y, double[] dx, double[] dy, int i) {
        double left = BOUNDARY_MARGIN;
        double right = CANVAS_W - NODE_W - BOUNDARY_MARGIN;
        double top = BOUNDARY_MARGIN;
        double bottom = CANVAS_H - NODE_H - BOUNDARY_MARGIN;
        if (x < left) {
            dx[i] += (left - x) * BOUNDARY_FORCE;
        } else if (x > right) {
            dx[i] -= (x - right) * BOUNDARY_FORCE;
        }
        if (y < top) {
            dy[i] += (top - y) * BOUNDARY_FORCE;
        } else if (y > bottom) {
            dy[i] -= (y - bottom) * BOUNDARY_FORCE;
        }
    }

    // ---------- 3) 碰撞消解 ----------

    private static void resolveCollisions(double[] xs, double[] ys, int n) {
        double needW = NODE_W + 14;
        double needH = NODE_H + 12;
        for (int round = 0; round < 80; round++) {
            boolean moved = false;
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    double ox = needW - Math.abs(xs[i] - xs[j]);
                    double oy = needH - Math.abs(ys[i] - ys[j]);
                    if (ox > 0 && oy > 0) {
                        // 沿重叠更小的轴推开，位移更自然
                        if (ox < oy) {
                            double push = (ox / 2) + 1;
                            double dir = xs[i] <= xs[j] ? -1 : 1;
                            xs[i] += dir * push;
                            xs[j] -= dir * push;
                        } else {
                            double push = (oy / 2) + 1;
                            double dir = ys[i] <= ys[j] ? -1 : 1;
                            ys[i] += dir * push;
                            ys[j] -= dir * push;
                        }
                        moved = true;
                    }
                }
            }
            clamp(xs, ys, n);
            if (!moved) {
                break;
            }
        }
    }

    // ---------- 4) 边界 ----------

    private static void clamp(double[] xs, double[] ys, int n) {
        double maxX = CANVAS_W - PADDING - NODE_W;
        double maxY = CANVAS_H - PADDING - NODE_H;
        for (int i = 0; i < n; i++) {
            xs[i] = Math.max(PADDING, Math.min(maxX, xs[i]));
            ys[i] = Math.max(PADDING, Math.min(maxY, ys[i]));
        }
    }

    // ---------- PCA 工具 ----------

    private static double[] powerIteration(double[][] x, double[] deflate, int dim) {
        int n = x.length;
        double[] v = new double[dim];
        for (int d = 0; d < dim; d++) {
            v[d] = 1.0 / Math.sqrt(dim);
        }
        if (deflate != null) {
            subtractProjection(v, deflate);
        }
        for (int iter = 0; iter < 60; iter++) {
            double[] next = new double[dim];
            for (int i = 0; i < n; i++) {
                double dot = 0;
                for (int d = 0; d < dim; d++) {
                    dot += x[i][d] * v[d];
                }
                for (int d = 0; d < dim; d++) {
                    next[d] += dot * x[i][d];
                }
            }
            if (deflate != null) {
                subtractProjection(next, deflate);
            }
            double norm = 0;
            for (int d = 0; d < dim; d++) {
                norm += next[d] * next[d];
            }
            norm = Math.sqrt(norm);
            if (norm < 1e-12) {
                break;
            }
            for (int d = 0; d < dim; d++) {
                v[d] = next[d] / norm;
            }
        }
        for (int d = 0; d < dim; d++) {
            if (Math.abs(v[d]) > 1e-9) {
                if (v[d] < 0) {
                    for (int k = 0; k < dim; k++) {
                        v[k] = -v[k];
                    }
                }
                break;
            }
        }
        return v;
    }

    private static void subtractProjection(double[] v, double[] basis) {
        double dot = 0;
        for (int d = 0; d < v.length; d++) {
            dot += v[d] * basis[d];
        }
        for (int d = 0; d < v.length; d++) {
            v[d] -= dot * basis[d];
        }
    }

    private static double sq(double[] v) {
        double s = 0;
        for (double x : v) {
            s += x * x;
        }
        return s;
    }

    private static double min(double[] v) {
        double m = Double.MAX_VALUE;
        for (double x : v) {
            m = Math.min(m, x);
        }
        return m;
    }

    private static double max(double[] v) {
        double m = -Double.MAX_VALUE;
        for (double x : v) {
            m = Math.max(m, x);
        }
        return m;
    }
}
