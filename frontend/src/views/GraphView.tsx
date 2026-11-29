import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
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

const NODE_W = 140;
const NODE_H = 40;
const CELL_X = 184;
const CELL_Y = 100;
const MARGIN = 40;

type Point = { x: number; y: number };
type Camera = Point & { scale: number };

function placeGrid(nodes: GraphNode[], positions: Map<string, Point>, columns: number, y: number) {
  nodes.forEach((node, index) => positions.set(node.name, {
    x: MARGIN + (index % columns) * CELL_X,
    y: y + Math.floor(index / columns) * CELL_Y,
  }));
}

function graphLayout(nodes: GraphNode[], edges: GraphEdge[]) {
  const positions = new Map<string, Point>();
  const projected = nodes.filter((node) => Number.isFinite(node.x) && Number.isFinite(node.y));
  const semantic = projected.length >= 3;
  const columns = Math.max(1, Math.ceil(Math.sqrt(nodes.length * 1.65)));

  if (semantic) {
    const occupied = new Set<string>();
    const spread = Math.max(1, Math.sqrt(projected.length / 22));
    for (const node of projected) {
      const x = Math.round(node.x! * spread / CELL_X);
      const y = Math.round(node.y! * spread / CELL_Y);
      // Snap to nearby free cells so tightly clustered semantic coordinates cannot overlap.
      for (let radius = 0; ; radius++) {
        const border = Array.from({ length: 2 * radius + 1 }, (_, i) => i - radius);
        const open = border.flatMap((offset) => [
          [x + offset, y - radius], [x + offset, y + radius],
          [x - radius, y + offset], [x + radius, y + offset],
        ]).find(([col, row]) => !occupied.has(`${col},${row}`));
        if (open) {
          const [col, row] = open;
          occupied.add(`${col},${row}`);
          positions.set(node.name, { x: col * CELL_X, y: row * CELL_Y });
          break;
        }
      }
    }
    let bottom = 0;
    for (const point of positions.values()) bottom = Math.max(bottom, point.y + CELL_Y * 1.5);
    placeGrid(nodes.filter((node) => !positions.has(node.name)), positions, columns, bottom);
  } else {
    const names = new Set(nodes.map(({ name }) => name));
    const levels = new Map(nodes.map(({ name }) => [name, 0]));
    const indegree = new Map<string, number>();
    const successors = new Map<string, string[]>();
    const linked = new Set<string>();
    for (const { from, to, layer } of edges) {
      if (!names.has(from) || !names.has(to)) continue;
      linked.add(from);
      linked.add(to);
      if (layer !== 'plan') continue;
      const children = successors.get(from) ?? [];
      children.push(to);
      successors.set(from, children);
      indegree.set(to, (indegree.get(to) ?? 0) + 1);
    }
    const roots = nodes.map(({ name }) => name).filter((name) => !indegree.get(name));
    for (const name of roots) {
      for (const child of successors.get(name) ?? []) {
        levels.set(child, Math.max(levels.get(child)!, levels.get(name)! + 1));
        const remaining = indegree.get(child)! - 1;
        indegree.set(child, remaining);
        if (remaining === 0) roots.push(child);
      }
    }
    const groups = new Map<number, GraphNode[]>();
    for (const node of nodes) {
      if (!linked.has(node.name)) continue;
      const level = levels.get(node.name)!;
      const row = groups.get(level) ?? [];
      row.push(node);
      groups.set(level, row);
    }
    let y = MARGIN;
    for (const [, row] of [...groups].sort(([a], [b]) => a - b)) {
      placeGrid(row, positions, columns, y);
      y += Math.ceil(row.length / columns) * CELL_Y;
    }
    placeGrid(nodes.filter(({ name }) => !linked.has(name)), positions, columns, y);
  }

  const bounds = { left: Infinity, top: Infinity, right: -Infinity, bottom: -Infinity };
  for (const { x, y } of positions.values()) {
    bounds.left = Math.min(bounds.left, x);
    bounds.top = Math.min(bounds.top, y);
    bounds.right = Math.max(bounds.right, x + NODE_W);
    bounds.bottom = Math.max(bounds.bottom, y + NODE_H);
  }
  return { positions, bounds, semantic };
}

function graphEdge(from: Point, to: Point) {
  const dx = to.x - from.x;
  const dy = to.y - from.y;
  const horizontal = Math.abs(dy) < Math.abs(dx) * 0.5;
  const direction = (horizontal ? dx : dy) >= 0 ? 1 : -1;
  const x1 = from.x + (horizontal ? (direction > 0 ? NODE_W : 0) : NODE_W / 2);
  const x2 = to.x + (horizontal ? (direction > 0 ? -3 : NODE_W + 3) : NODE_W / 2);
  const y1 = from.y + (horizontal ? NODE_H / 2 : (direction > 0 ? NODE_H : 0));
  const y2 = to.y + (horizontal ? NODE_H / 2 : (direction > 0 ? -3 : NODE_H + 3));
  const x = (x1 + x2) / 2;
  const y = (y1 + y2) / 2;
  return { x, y, path: horizontal
    ? `M ${x1} ${y1} C ${x} ${y1}, ${x} ${y2}, ${x2} ${y2}`
    : `M ${x1} ${y1} C ${x1} ${y}, ${x2} ${y}, ${x2} ${y2}` };
}

function zoomCamera(current: Camera, factor: number, anchor: Point): Camera {
  const scale = Math.min(4, Math.max(Math.min(0.05, current.scale), current.scale * factor));
  const ratio = scale / current.scale;
  return { scale, x: anchor.x + (current.x - anchor.x) * ratio, y: anchor.y + (current.y - anchor.y) * ratio };
}

export default function GraphView() {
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

  const layout = useMemo(() => graphLayout(nodes, edges), [nodes, edges]);
  const svgRef = useRef<SVGSVGElement>(null);
  const markerId = useId();
  const drag = useRef<{ id: number; start: Point; camera: Camera; moved: boolean } | null>(null);
  const suppressClick = useRef(false);
  const [camera, setCamera] = useState<Camera>({ x: 0, y: 0, scale: 1 });
  const [dragging, setDragging] = useState(false);

  const frameGraph = useCallback((wholeGraph: boolean) => {
    const svg = svgRef.current;
    if (!svg || nodes.length === 0) return;
    const { left, right, top, bottom } = layout.bounds;
    const { width, height } = svg.getBoundingClientRect();
    const scale = Math.min(1, Math.max(1, width - 54) / (right - left), Math.max(1, height - 54) / (bottom - top));
    const first = layout.positions.get(nodes[0].name);
    if (!wholeGraph && scale < 0.72 && first) {
      setCamera({ scale: 0.85, x: width / 2 - (first.x + NODE_W / 2) * 0.85,
        y: height / 2 - (first.y + NODE_H / 2) * 0.85 });
      return;
    }
    setCamera({ scale, x: (width - (left + right) * scale) / 2, y: (height - (top + bottom) * scale) / 2 });
  }, [layout, nodes]);

  useLayoutEffect(() => { frameGraph(false); }, [frameGraph]);
  useEffect(() => {
    const svg = svgRef.current;
    if (!svg) return;
    function onWheel(event: WheelEvent) {
      if (!svg || event.deltaY === 0) return;
      event.preventDefault();
      const box = svg.getBoundingClientRect();
      setCamera((current) => zoomCamera(current, event.deltaY < 0 ? 1.12 : 1 / 1.12,
        { x: event.clientX - box.left, y: event.clientY - box.top }));
    }
    svg.addEventListener('wheel', onWheel, { passive: false });
    return () => svg.removeEventListener('wheel', onWheel);
  }, []);

  function zoom(factor: number) {
    const box = svgRef.current?.getBoundingClientRect();
    if (box) setCamera((current) => zoomCamera(current, factor, { x: box.width / 2, y: box.height / 2 }));
  }

  function endDrag() {
    drag.current = null;
    setDragging(false);
  }

  const sel = nodes.find(({ name }) => name === selected);
  const showLabels = camera.scale >= 0.7;
  const selection = useMemo(() => {
    const selectedEdges = selected === null ? [] : edges.filter(({ from, to }) => from === selected || to === selected);
    const neighbors = new Set(selectedEdges.flatMap(({ from, to }) => [from, to]));
    if (selected !== null) neighbors.add(selected);
    return { selectedEdges, neighbors };
  }, [edges, selected]);

  const drawing = useMemo(() => (
    <>
      {edges.map((edge) => {
        const from = layout.positions.get(edge.from);
        const to = layout.positions.get(edge.to);
        if (!from || !to) return null;
        const connection = graphEdge(from, to);
        const highlighted = edge.from === selected || edge.to === selected;
        return (
          <g key={`${edge.layer}-${edge.from}-${edge.to}-${edge.type}`}
             className={`g-edge ${edge.layer === 'knowledge' ? 'dashed' : ''} ${highlighted ? 'is-highlighted' : ''}`}>
            <path d={connection.path} fill="none" stroke="currentColor" strokeWidth="1.3"
                  strokeDasharray={edge.layer === 'knowledge' ? '5 4' : undefined}
                  markerEnd={`url(#${markerId})`} />
            {highlighted && showLabels && (
              <text x={connection.x} y={connection.y - 5} textAnchor="middle" className="g-edge-label">
                {EDGE_LABEL[edge.type] ?? edge.type}
              </text>
            )}
          </g>
        );
      })}
      {nodes.map((node) => {
        const point = layout.positions.get(node.name);
        if (!point) return null;
        const label = [...node.name];
        return (
          <g key={node.id} role="button" tabIndex={0} aria-label={node.name}
             aria-pressed={selected === node.name}
             className={`graph-node ${selected !== null && !selection.neighbors.has(node.name) ? 'is-muted' : ''}`}
             onClick={() => setSelected(node.name)}
             onKeyDown={(event) => {
               if (event.key === 'Enter' || event.key === ' ') {
                 event.preventDefault();
                 setSelected(node.name);
               }
             }}>
            <title>{node.name}</title>
            <rect x={point.x} y={point.y} width={NODE_W} height={NODE_H} rx={10}
                  className={`g-node g-node-${node.status}`} />
            <text x={point.x + NODE_W / 2} y={point.y + NODE_H / 2 + 4}
                  textAnchor="middle" className="g-node-label">
              {label.length > 10 ? label.slice(0, 9).join('') + '…' : node.name}
            </text>
          </g>
        );
      })}
    </>
  ), [edges, layout.positions, markerId, nodes, selected, selection, showLabels]);

  return (
    <main className="app wide graph-page">
      <header className="row space-between library-header">
        <h1>知识图谱</h1>
        <span className="muted">{nodes.length} 个节点 · {edges.length} 条关系</span>
      </header>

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

      <div className={`graph-canvas ${dragging ? 'is-dragging' : ''} ${sel ? 'has-selection' : ''}`}>
        <svg ref={svgRef} className="graph-viewport" aria-label="知识图谱画布" tabIndex={0}
             onPointerDown={(event) => {
               if (event.button !== 0 || !event.isPrimary) return;
               suppressClick.current = false;
               drag.current = { id: event.pointerId, start: { x: event.clientX, y: event.clientY }, camera, moved: false };
             }}
             onPointerMove={(event) => {
               const gesture = drag.current;
               if (!gesture || event.pointerId !== gesture.id) return;
               const x = event.clientX - gesture.start.x;
               const y = event.clientY - gesture.start.y;
               if (!gesture.moved && Math.hypot(x, y) < 4) return;
               if (!gesture.moved) {
                 gesture.moved = true;
                 suppressClick.current = true;
                 event.currentTarget.setPointerCapture(event.pointerId);
                 setDragging(true);
               }
               setCamera({ ...gesture.camera, x: gesture.camera.x + x, y: gesture.camera.y + y });
             }}
             onPointerUp={endDrag} onPointerCancel={endDrag} onLostPointerCapture={endDrag}
             onPointerLeave={() => { if (!drag.current?.moved) endDrag(); }}
             onClickCapture={(event) => {
               if (!suppressClick.current) return;
               suppressClick.current = false;
               event.stopPropagation();
             }}
             onClick={(event) => { if (event.target === event.currentTarget) setSelected(null); }}
             onKeyDown={(event) => {
               if (event.target !== event.currentTarget) return;
               const offsets: Record<string, Point> = {
                 ArrowLeft: { x: 50, y: 0 }, ArrowRight: { x: -50, y: 0 },
                 ArrowUp: { x: 0, y: 50 }, ArrowDown: { x: 0, y: -50 },
               };
               const offset = offsets[event.key];
               if (offset) {
                 event.preventDefault();
                 setCamera((current) => ({ ...current, x: current.x + offset.x, y: current.y + offset.y }));
               }
             }}>
          <defs>
            <marker id={markerId} viewBox="0 0 10 10" refX="9" refY="5"
                    markerWidth="6" markerHeight="6" orient="auto">
              <path d="M 0 0 L 10 5 L 0 10 z" fill="context-stroke" />
            </marker>
          </defs>
          <g transform={`translate(${camera.x} ${camera.y}) scale(${camera.scale})`}>
            {drawing}
          </g>
        </svg>
        <div className="graph-tools" role="group" aria-label="图谱视图">
          <button type="button" className="ghost" aria-label="缩小图谱" onClick={() => zoom(1 / 1.25)}>−</button>
          <span>{Math.round(camera.scale * 100)}%</span>
          <button type="button" className="ghost" aria-label="放大图谱" onClick={() => zoom(1.25)}>＋</button>
          <button type="button" className="ghost" onClick={() => frameGraph(true)}>查看全图</button>
        </div>
      </div>

      {sel !== undefined && (
        <div className="card">
          <h2>
            {sel.name}
            <span className={`badge status-${sel.status}`}>{STATUS_LABEL[sel.status] ?? sel.status}</span>
          </h2>
          <div className="muted">
            {selection.selectedEdges.length} 条关系
          </div>
          <button type="button" className="ghost" onClick={() => setSelected(null)}>清除选中</button>
        </div>
      )}
    </main>
  );
}
