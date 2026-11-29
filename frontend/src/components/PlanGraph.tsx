import { useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { Plan, PlanEdge } from '../api/client';

const EDGE_LABEL: Record<string, string> = {
  prerequisite: '前置',
  part_of: '属于',
  derived_from: '由其推出',
};

function hasIndirectPath(from: string, to: string, successors: Map<string, string[]>) {
  const pending = (successors.get(from) ?? []).filter((name) => name !== to);
  const seen = new Set(pending);
  for (const name of pending) {
    for (const next of successors.get(name) ?? []) {
      if (next === to) return true;
      if (!seen.has(next)) {
        seen.add(next);
        pending.push(next);
      }
    }
  }
  return false;
}

function layout(plan: Plan) {
  const names = [...new Set([...plan.order, ...plan.nodes.map(({ name }) => name)])];
  const depth = new Map(names.map((name) => [name, 0]));
  const incoming = new Map(names.map((name) => [name, 0]));
  const edges = plan.edges.filter(({ from, to }) => from !== to && depth.has(from) && depth.has(to));
  const prerequisites = edges.filter(({ type }) => type === 'prerequisite');
  const successors = new Map<string, string[]>();
  for (const { from, to } of prerequisites) {
    incoming.set(to, incoming.get(to)! + 1);
    const children = successors.get(from) ?? [];
    children.push(to);
    successors.set(from, children);
  }

  const ready = names.filter((name) => incoming.get(name) === 0);
  for (const name of ready) {
    for (const to of successors.get(name) ?? []) {
      depth.set(to, Math.max(depth.get(to)!, depth.get(name)! + 1));
      const remaining = incoming.get(to)! - 1;
      incoming.set(to, remaining);
      if (remaining === 0) ready.push(to);
    }
  }

  const acyclic = ready.length === names.length;
  const visibleEdges = acyclic
    ? edges.filter(({ from, to, type }) => type !== 'prerequisite' || !hasIndirectPath(from, to, successors))
    : edges;

  if (acyclic) {
    // Place short branches just above their first dependent instead of spanning empty rows.
    for (const name of [...ready].reverse()) {
      const children = successors.get(name);
      if (children?.length) depth.set(name, Math.min(...children.map((child) => depth.get(child)!)) - 1);
    }
  }

  const rows: string[][] = [];
  for (const name of names) {
    // Incomplete or cyclic prerequisites do not prevent a plan from being rendered.
    const rank = depth.get(name)!;
    (rows[rank] ??= []).push(name);
  }
  return { rows: rows.filter(Boolean), edges, visibleEdges, depth };
}

function portX(
  edge: PlanEdge,
  endpoint: 'from' | 'to',
  edges: PlanEdge[],
  nodes: Map<string | undefined, DOMRect>,
  box: DOMRect,
) {
  const opposite = endpoint === 'from' ? 'to' : 'from';
  const centerX = (name: string) => {
    const rect = nodes.get(name);
    return rect ? rect.left + rect.width / 2 : 0;
  };
  const siblings = edges.filter((item) => item[endpoint] === edge[endpoint])
    .sort((a, b) => centerX(a[opposite]) - centerX(b[opposite]));
  return box.left + box.width * (0.2 + 0.6 * (siblings.indexOf(edge) + 1) / (siblings.length + 1));
}

export default function PlanGraph({ plan }: { plan: Plan }) {
  const { rows, edges, visibleEdges, depth } = useMemo(() => layout(plan), [plan]);
  const canvas = useRef<HTMLDivElement>(null);
  const [paths, setPaths] = useState<string[]>([]);
  const markerId = useId();

  useLayoutEffect(() => {
    const surface = canvas.current;
    if (surface === null) return;
    function update() {
      if (!surface || surface.clientWidth === 0) return;
      const area = surface.getBoundingClientRect();
      const nodes = new Map(Array.from(surface.querySelectorAll<HTMLElement>('[data-plan-node]'), (node) =>
        [node.dataset.planNode, node.getBoundingClientRect()] as const));
      const next = visibleEdges.map((edge, index) => {
        const { from, to, type } = edge;
        const source = nodes.get(from);
        const target = nodes.get(to);
        if (!source || !target) return '';
        const startX = portX(edge, 'from', visibleEdges, nodes, source) - area.left;
        const endX = portX(edge, 'to', visibleEdges, nodes, target) - area.left;
        const startY = source.bottom - area.top;
        const endY = target.top - area.top - 3;
        const gap = endY - startY;
        const interveningRow = [...nodes.values()].some((node) =>
          node.top >= source.bottom && node.bottom <= target.top);
        if (type === 'prerequisite' && depth.get(to)! - depth.get(from)! === 1 && gap >= 14 && !interveningRow) {
          const middle = startY + gap / 2;
          return `M ${startX} ${startY} C ${startX} ${middle}, ${endX} ${middle}, ${endX} ${endY}`;
        }
        const clearance = 8 + (index % 3) * 4;
        const lane = index % 2 === 0 ? clearance : area.width - clearance;
        return `M ${startX} ${startY} v ${clearance} H ${lane} V ${endY - clearance} H ${endX} V ${endY}`;
      });
      setPaths((current) => current.length === next.length && current.every((path, i) => path === next[i])
        ? current : next);
    }
    update();
    const observer = typeof ResizeObserver !== 'undefined' ? new ResizeObserver(update) : null;
    observer?.observe(surface);
    for (const node of surface.querySelectorAll<HTMLElement>('[data-plan-node]')) observer?.observe(node);
    return () => observer?.disconnect();
  }, [depth, visibleEdges]);

  return (
    <figure className="plan-graph" aria-label="学习路径关系图">
      <div className="plan-graph-canvas" ref={canvas}>
        <svg className="plan-graph-lines" aria-hidden="true">
          <defs>
            <marker id={markerId} viewBox="0 0 8 8" refX="7" refY="4" markerWidth="5" markerHeight="5" orient="auto">
              <path d="M 1 1 L 7 4 L 1 7" />
            </marker>
          </defs>
          {visibleEdges.map(({ from, to, type }, index) => paths[index] && (
            <path key={`${from}-${to}-${type}`} d={paths[index]}
                  className={type === 'prerequisite' ? undefined : 'plan-graph-secondary'}
                  markerEnd={`url(#${markerId})`} />
          ))}
        </svg>
        {rows.map((names, index) => (
          <ul key={index} className="plan-graph-layer">
            {names.map((name) => {
              const step = plan.order.indexOf(name);
              const goal = name === plan.goal;
              return (
                <li key={name} data-plan-node={name} className={goal ? 'plan-graph-node is-goal' : 'plan-graph-node'}>
                  {step >= 0 && <span className="plan-graph-index" aria-label={`第 ${step + 1} 步`}>{step + 1}</span>}
                  <strong>{name}</strong>
                  {goal && <small>学习目标</small>}
                </li>
              );
            })}
          </ul>
        ))}
      </div>
      {edges.length > 0 && (
        <>
          <div className="plan-graph-key">
            {edges.some(({ type }) => type === 'prerequisite') && <span>实线 · 前置</span>}
            {edges.some(({ type }) => type !== 'prerequisite') && <span>虚线 · 其他关联</span>}
          {visibleEdges.length < edges.length && <span>间接前置见关系说明</span>}
          </div>
          <details className="plan-graph-explanations">
            <summary>关系说明</summary>
            <ul aria-label="节点关系说明">
              {edges.map(({ from, to, type, why }) => (
                <li key={`${from}-${to}-${type}`}>
                  <strong>{from}</strong><span> —[{EDGE_LABEL[type] ?? type}]→ </span><strong>{to}</strong>
                  {why && <p>{why}</p>}
                </li>
              ))}
            </ul>
          </details>
        </>
      )}
    </figure>
  );
}
