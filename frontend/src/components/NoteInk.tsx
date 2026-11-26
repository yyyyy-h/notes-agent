import { Node, NodeViewWrapper, ReactNodeViewRenderer, type NodeViewProps } from '@tiptap/react';
import { useRef, type PointerEvent } from 'react';
import { fittedCanvasBounds, MAX_CANVAS_Y, NOTE_CANVAS_WIDTH, useCanvasHeight } from '../lib/noteCanvas';

type InkPoint = readonly [number, number];
const POINT_LIMIT = 1600;

function decodeStroke(value: string): InkPoint[] {
  if (value.length > POINT_LIMIT * 12 || !/^\d{1,4},\d{1,6}( \d{1,4},\d{1,6})*$/.test(value)) return [];
  const points = value.split(' ').map((point) => point.split(',').map(Number) as [number, number]);
  return points.length <= POINT_LIMIT && points.every(([x, y]) => x <= NOTE_CANVAS_WIDTH && y <= MAX_CANVAS_Y)
    ? points : [];
}

function strokePath(points: readonly InkPoint[]) {
  return points.length === 1
    ? 'M ' + points[0].join(' ') + ' h 0.01'
    : points.map((point, index) => (index === 0 ? 'M ' : 'L ') + point.join(' ')).join(' ');
}

function NoteInkView({ node, view }: NodeViewProps) {
  const frame = useRef<HTMLDivElement>(null);
  const points = decodeStroke(node.attrs.points);
  const top = points.length ? Math.max(0, Math.min(...points.map(([, y]) => y)) - 3) : 0;
  const height = Math.max(0, ...points.map(([, y]) => y)) - top + 4;
  useCanvasHeight(view.dom, frame, points.length ? top : null);
  return (
    <NodeViewWrapper ref={frame} className="note-ink-stroke" style={{ top }} aria-hidden="true">
      {points.length > 0 && (
        <svg width={NOTE_CANVAS_WIDTH} height={height} viewBox={`0 ${top} ${NOTE_CANVAS_WIDTH} ${height}`}>
          <path className="note-ink-path" d={strokePath(points)} />
        </svg>
      )}
    </NodeViewWrapper>
  );
}

export const NoteInk = Node.create({
  name: 'noteInk',
  group: 'block',
  atom: true,
  selectable: false,
  addAttributes() {
    return {
      points: {
        default: '',
        parseHTML: (el) => {
          const raw = el.getAttribute('data-note-ink') ?? '';
          return decodeStroke(raw).length > 0 ? raw : '';
        },
        renderHTML: ({ points }) => ({ 'data-note-ink': points }),
      },
    };
  },
  parseHTML() {
    return [{ tag: 'div[data-note-ink]' }];
  },
  renderHTML({ HTMLAttributes }) {
    return ['div', HTMLAttributes];
  },
  addNodeView() {
    return ReactNodeViewRenderer(NoteInkView);
  },
});

export function InkSurface({ onStroke }: { onStroke: (points: string) => void }) {
  const active = useRef<{ pointerId: number; points: InkPoint[] } | null>(null);
  const preview = useRef<SVGPathElement>(null);

  function point(event: PointerEvent<SVGSVGElement>): InkPoint {
    const bounds = fittedCanvasBounds(event.currentTarget);
    return [
      Math.round(Math.max(0, Math.min(NOTE_CANVAS_WIDTH, (event.clientX - bounds.left) / bounds.scale))),
      Math.round(Math.max(0, Math.min(MAX_CANVAS_Y, event.currentTarget.clientHeight,
        (event.clientY - bounds.top) / bounds.scale))),
    ];
  }

  function finish(event: PointerEvent<SVGSVGElement>, save: boolean) {
    const stroke = active.current;
    if (!stroke || stroke.pointerId !== event.pointerId) return;
    active.current = null;
    preview.current?.removeAttribute('d');
    if (save) onStroke(stroke.points.map((sample) => sample.join(',')).join(' '));
  }

  return (
    <svg className="note-ink-surface" aria-hidden="true"
         onPointerDown={(event) => {
           if (event.button !== 0 || active.current) return;
           event.preventDefault();
           event.currentTarget.setPointerCapture(event.pointerId);
           const points = [point(event)];
           active.current = { pointerId: event.pointerId, points };
           preview.current?.setAttribute('d', strokePath(points));
         }}
         onPointerMove={(event) => {
           const stroke = active.current;
           if (!stroke || stroke.pointerId !== event.pointerId) return;
           const sample = point(event);
           const [x, y] = stroke.points[stroke.points.length - 1];
           if (Math.hypot(sample[0] - x, sample[1] - y) < 2) return;
           if (stroke.points.length >= POINT_LIMIT) {
             stroke.points = stroke.points.filter((_, index) => index % 2 === 0);
           }
           stroke.points.push(sample);
           preview.current?.setAttribute('d', strokePath(stroke.points));
         }}
         onPointerUp={(event) => finish(event, true)}
         onPointerCancel={(event) => finish(event, false)}
         onLostPointerCapture={(event) => finish(event, false)}>
      <path className="note-ink-path" ref={preview} />
    </svg>
  );
}
