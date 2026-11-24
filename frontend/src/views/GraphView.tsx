import { useEffect, useMemo, useState } from 'react';
import { listGraph, type GraphEdge, type GraphNode } from '../api/client';

const EDGE_LABEL: Record<string, string> = {
  prerequisite: '前提',
  part_of: '属于',
  derived_from: '由…推出',
  used_for: '用于',
  contrast: '对比',
  causes: '导致',
  instance_of: '实例',
  equivalent_to: '等价',
};

const STATUS_LABEL: Record<string, string> = {
  unknown: '未学',
  declared_known: '本来就会',
  queued: '待解释',
  explained: '已讲解',
  judging: '判定中',
  confirmed: '已掌握',
  blocked: '阻塞',
  parked: '已放弃',
};

const NODE_W = 104;
const NODE_H = 32;
const GAP_X = 22;
const GAP_Y = 76;
const CANVAS_W = 1200;
const CANVAS_H = 780;

/**
 * 知识图谱（只读）。
 *
 * 布局：按计划层的依赖分层（无依赖的在第 0 层），同一层横向排列；
 * 没有任何关系的节点放在最后的"未关联"区。
 * 知识层关系用虚线画，和计划层区分开。
 */
export default function GraphView({ onBack }: { onBack: () => void }) {
  const [nodes, setNodes] = useState<GraphNode[]>([]);
  const [edges, setEdges] = useState<GraphEdge[]>([]);
  const [selected, setSelected] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    void (async () => {
      try {
        const g = await listGraph();
        setNodes(g.nodes);
        setEdges(g.edges);
      } catch (cause) {
        setError(cause instanceof Error ? cause.message : String(cause));
      }
    })();
  }, []);

  const layout = useMemo(() => {
    // 后端给了语义坐标（PCA 投影）就直接用：相似的术语会挨在一起
    const withXY = nodes.filter((n) => n.x !== undefined && n.y !== undefined);
    if (withXY.length >= 3) {
      const pos = new Map<string, { x: number; y: number }>();
      for (const n of withXY) {
        pos.set(n.name, { x: n.x as number, y: n.y as number });
      }
      // 没有坐标的节点（新词还没回填向量）放到底部一排
      const rest = nodes.filter((n) => n.x === undefined || n.y === undefined);
      let bx = 60;
      let restBottom = 0;
      for (const n of rest) {
        pos.set(n.name, { x: bx, y: CANVAS_H + 30 });
        bx += NODE_W + GAP_X;
        restBottom = CANVAS_H + 30 + NODE_H;
      }
      // 画布按**实际节点包围盒**算，保证没有节点被裁掉
      let maxX = 0;
      let maxY = 0;
      for (const p of pos.values()) {
        maxX = Math.max(maxX, p.x + NODE_W);
        maxY = Math.max(maxY, p.y + NODE_H);
      }
      return {
        pos,
        width: Math.max(CANVAS_W, maxX + 40, bx + 40),
        height: Math.max(CANVAS_H, maxY + 40, restBottom + 40),
        semantic: true,
      };
    }

    const planEdges = edges.filter((e) => e.layer === 'plan');
    const preds = new Map<string, string[]>();
    for (const e of planEdges) {
      preds.set(e.to, [...(preds.get(e.to) ?? []), e.from]);
    }
    const depth = new Map<string, number>();
    const visit = (name: string, seen: Set<string>): number => {
      const cached = depth.get(name);
      if (cached !== undefined) {
        return cached;
      }
      if (seen.has(name)) {
        return 0;
      }
      seen.add(name);
      const ps = preds.get(name) ?? [];
      const d = ps.length === 0 ? 0 : Math.max(...ps.map((p) => visit(p, new Set(seen)))) + 1;
      depth.set(name, d);
      return d;
    };
    nodes.forEach((n) => visit(n.name, new Set()));

    const linked = new Set<string>();
    for (const e of edges) {
      linked.add(e.from);
      linked.add(e.to);
    }

    const rows = new Map<number, GraphNode[]>();
    const orphans: GraphNode[] = [];
    for (const n of nodes) {
      if (!linked.has(n.name)) {
        orphans.push(n);
        continue;
      }
      const d = depth.get(n.name) ?? 0;
      rows.set(d, [...(rows.get(d) ?? []), n]);
    }

    const maxRow = Math.max(1, ...[...rows.values()].map((r) => r.length));
    const width = Math.max(maxRow * (NODE_W + GAP_X) + 40, 420);
    const rowCount = rows.size + (orphans.length > 0 ? 1 : 0);
    const height = Math.max(rowCount * GAP_Y + 40, 240);

    const pos = new Map<string, { x: number; y: number }>();
    let y = 24;
    for (const [, list] of [...rows.entries()].sort((a, b) => a[0] - b[0])) {
      const total = list.length * NODE_W + (list.length - 1) * GAP_X;
      let x = (width - total) / 2;
      for (const n of list) {
        pos.set(n.name, { x, y });
        x += NODE_W + GAP_X;
      }
      y += GAP_Y;
    }
    if (orphans.length > 0) {
      const total = orphans.length * NODE_W + (orphans.length - 1) * GAP_X;
      let x = (width - total) / 2;
      for (const n of orphans) {
        pos.set(n.name, { x, y });
        x += NODE_W + GAP_X;
      }
    }
    return { pos, width, height, semantic: false };
  }, [nodes, edges]);

  const byName = new Map(nodes.map((n) => [n.name, n]));
  const sel = selected === null ? null : byName.get(selected) ?? null;

  return (
    <main className="app wide">
      <div className="row space-between" style={{ marginBottom: 14 }}>
        <div>
          <div className="eyebrow">知识库</div>
          <h1>知识图谱（{nodes.length} 个节点 / {edges.length} 条关系）</h1>
        </div>
        <button className="ghost" onClick={onBack}>
          回到对话
        </button>
      </div>

      {error !== null && <p className="error" role="alert">{error}</p>}
      {nodes.length === 0 && (
        <p className="muted">还没有节点。在对话里说「我想学…」，点头后会生成路径并建节点。</p>
      )}

      <div className="graph-legend">
        <span><i className="dot status-confirmed" />已掌握</span>
        <span><i className="dot status-explained" />已讲解</span>
        <span><i className="dot status-queued" />待解释</span>
        <span><i className="dot" />未学</span>
        <span className="sep">
          {layout.semantic ? '布局：语义聚类（相似的术语挨在一起）' : '布局：按依赖分层'}
          　实线=计划层　虚线=知识层
        </span>
      </div>

      <div className="graph-canvas">
        <svg width={layout.width} height={layout.height} role="img">
          <defs>
            <marker id="g-arrow" viewBox="0 0 10 10" refX="9" refY="5"
                    markerWidth="6" markerHeight="6" orient="auto-start-reverse">
              <path d="M 0 0 L 10 5 L 0 10 z" fill="currentColor" />
            </marker>
          </defs>

          {edges.map((e) => {
            const a = layout.pos.get(e.from);
            const b = layout.pos.get(e.to);
            if (a === undefined || b === undefined) {
              return null;
            }
            const x1 = a.x + NODE_W / 2;
            const y1 = a.y + NODE_H;
            const x2 = b.x + NODE_W / 2;
            const y2 = b.y - 1;
            const midY = (y1 + y2) / 2;
            return (
              <g key={`${e.layer}-${e.from}-${e.to}-${e.type}`}
                 className={e.layer === 'plan' ? 'g-edge' : 'g-edge dashed'}>
                <path d={`M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`}
                      fill="none" stroke="currentColor" strokeWidth="1.4"
                      strokeDasharray={e.layer === 'plan' ? undefined : '5 4'}
                      markerEnd="url(#g-arrow)" />
                <text x={(x1 + x2) / 2} y={midY + 4} textAnchor="middle" className="g-edge-label">
                  {EDGE_LABEL[e.type] ?? e.type}
                </text>
              </g>
            );
          })}

          {nodes.map((n) => {
            const p = layout.pos.get(n.name);
            if (p === undefined) {
              return null;
            }
            return (
              <g key={n.id} onClick={() => setSelected(n.name)} style={{ cursor: 'pointer' }}>
                <rect x={p.x} y={p.y} width={NODE_W} height={NODE_H} rx={9}
                      className={`g-node g-node-${n.status}`} />
                <text x={p.x + NODE_W / 2} y={p.y + NODE_H / 2 + 5}
                      textAnchor="middle" className="g-node-label">{n.name}</text>
              </g>
            );
          })}
        </svg>
      </div>

      {sel !== null && (
        <div className="card">
          <h2>
            {sel.name}
            <span className={`badge status-${sel.status}`}>{STATUS_LABEL[sel.status] ?? sel.status}</span>
          </h2>
          <div className="muted">
            {edges.filter((e) => e.from === sel.name || e.to === sel.name).length} 条关系
          </div>
        </div>
      )}
    </main>
  );
}
