import type { Plan } from '../api/client';

const EDGE_LABEL: Record<string, string> = {
  prerequisite: '前提',
  part_of: '属于',
  derived_from: '由…推出',
};

/**
 * 路径图（带箭头的迷你依赖图）。
 *
 * 分层布局：没有前置的节点在第 0 层，其余按最长前置链往下排。
 * 用 SVG 画，文字不会乱码；点不需要交互，纯展示。
 */
export default function PlanGraph({ plan }: { plan: Plan }) {
  const nodeW = 96;
  const nodeH = 30;
  const gapX = 16;

  const depth = new Map<string, number>();
  const edgesOf = (name: string) => plan.edges.filter((e) => e.to === name);

  const compute = (name: string, seen: Set<string>): number => {
    const cached = depth.get(name);
    if (cached !== undefined) {
      return cached;
    }
    if (seen.has(name)) {
      return 0; // 环（不该出现）：就地当根，避免无限递归
    }
    seen.add(name);
    const preds = edgesOf(name);
    const d = preds.length === 0
      ? 0
      : Math.max(...preds.map((p) => compute(p.from, new Set(seen)))) + 1;
    depth.set(name, d);
    return d;
  };

  plan.nodes.forEach((n) => compute(n.name, new Set()));

  const rows = new Map<number, string[]>();
  for (const name of plan.order) {
    const d = depth.get(name) ?? 0;
    const list = rows.get(d) ?? [];
    list.push(name);
    rows.set(d, list);
  }

  const maxDepth = Math.max(0, ...rows.keys());
  const rowWidth = (count: number) => count * nodeW + Math.max(0, count - 1) * gapX;
  const width = Math.max(...[...rows.values()].map((r) => rowWidth(r.length)), nodeW) + 20;
  const height = (maxDepth + 1) * (nodeH + 20) + 6;

  const pos = new Map<string, { x: number; y: number }>();
  for (const [d, names] of rows) {
    const total = rowWidth(names.length);
    let x = (width - total) / 2;
    const y = 8 + d * (nodeH + 20);
    for (const name of names) {
      pos.set(name, { x, y });
      x += nodeW + gapX;
    }
  }

  return (
    <svg
      className="plan-graph"
      width={width}
      height={height}
      viewBox={`0 0 ${width} ${height}`}
      role="img"
    >
      <defs>
        <marker
          id="plan-arrow"
          viewBox="0 0 10 10"
          refX="9"
          refY="5"
          markerWidth="7"
          markerHeight="7"
          orient="auto-start-reverse"
        >
          <path d="M 0 0 L 10 5 L 0 10 z" fill="currentColor" />
        </marker>
      </defs>

      {plan.edges.map((e) => {
        const from = pos.get(e.from);
        const to = pos.get(e.to);
        if (from === undefined || to === undefined) {
          return null;
        }
        const x1 = from.x + nodeW / 2;
        const y1 = from.y + nodeH;
        const x2 = to.x + nodeW / 2;
        const y2 = to.y - 1;
        const midY = (y1 + y2) / 2;
        return (
          <g key={`${e.from}-${e.to}-${e.type}`} className="plan-edge">
            <path
              d={`M ${x1} ${y1} C ${x1} ${midY}, ${x2} ${midY}, ${x2} ${y2}`}
              fill="none"
              stroke="currentColor"
              strokeWidth="1.6"
              markerEnd="url(#plan-arrow)"
            />
            <text x={(x1 + x2) / 2} y={midY + 4} textAnchor="middle" className="plan-edge-label">
              {EDGE_LABEL[e.type] ?? e.type}
            </text>
          </g>
        );
      })}

      {plan.nodes.map((n) => {
        const p = pos.get(n.name);
        if (p === undefined) {
          return null;
        }
        const isGoal = n.name === plan.goal;
        return (
          <g key={n.name}>
            <rect
              x={p.x}
              y={p.y}
              width={nodeW}
              height={nodeH}
              rx={10}
              className={isGoal ? 'plan-node plan-node-goal' : 'plan-node'}
            />
            <text
              x={p.x + nodeW / 2}
              y={p.y + nodeH / 2 + 5}
              textAnchor="middle"
              className="plan-node-label"
            >
              {n.name}
            </text>
          </g>
        );
      })}
    </svg>
  );
}
