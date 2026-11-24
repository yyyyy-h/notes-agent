package com.notesagent.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 语义布局：把高维向量投影到二维，让**相似的术语挨在一起**。
 *
 * <p>做法是 PCA（主成分分析）：
 * <ol>
 *   <li>向量先归一化（只看方向，不看长度）；</li>
 *   <li>去中心化；</li>
 *   <li>用幂迭代求前两个主成分；</li>
 *   <li>投影到这两轴上，得到 (x, y)。</li>
 * </ol>
 *
 * <p>为什么不用力导向：力导向的结果依赖随机种子，同一份数据两次刷新会不一样。
 * PCA 是**确定性**的，同样的数据画出来永远一样——这点对"知识图谱"很重要。
 */
public final class SemanticLayout {

    private SemanticLayout() {
    }

    /** 二维坐标（未缩放，范围由调用方决定）。 */
    public record Point(UUID termId, double x, double y) {
    }

    public static List<Point> project(Map<UUID, float[]> vectors) {
        List<UUID> ids = new ArrayList<>(vectors.keySet());
        ids.sort(UUID::compareTo); // 顺序固定，保证可复现

        int n = ids.size();
        if (n == 0) {
            return List.of();
        }
        int dim = vectors.get(ids.get(0)).length;

        double[][] x = new double[n][dim];
        for (int i = 0; i < n; i++) {
            float[] v = vectors.get(ids.get(i));
            double norm = 0;
            for (int d = 0; d < dim; d++) {
                norm += (double) v[d] * v[d];
            }
            norm = Math.sqrt(norm);
            for (int d = 0; d < dim; d++) {
                x[i][d] = norm == 0 ? 0 : v[d] / norm;
            }
        }

        // 去中心化
        double[] mean = new double[dim];
        for (int i = 0; i < n; i++) {
            for (int d = 0; d < dim; d++) {
                mean[d] += x[i][d] / n;
            }
        }
        for (int i = 0; i < n; i++) {
            for (int d = 0; d < dim; d++) {
                x[i][d] -= mean[d];
            }
        }

        double[] pc1 = powerIteration(x, null, dim);
        double[] pc2 = powerIteration(x, pc1, dim);

        List<Point> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            double a = 0;
            double b = 0;
            for (int d = 0; d < dim; d++) {
                a += x[i][d] * pc1[d];
                b += x[i][d] * pc2[d];
            }
            out.add(new Point(ids.get(i), a, b));
        }
        return out;
    }

    /** 幂迭代求主成分；deflate 非空时求与它正交的第二主成分。 */
    private static double[] powerIteration(double[][] x, double[] deflate, int dim) {
        int n = x.length;
        double[] v = new double[dim];
        for (int d = 0; d < dim; d++) {
            v[d] = 1.0 / Math.sqrt(dim); // 固定初始向量 → 结果确定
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
        // 符号规范化：让第一个非零分量为正，避免整体翻转造成"镜像"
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
}
