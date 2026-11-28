import {
  Node, NodeViewContent, NodeViewWrapper, ReactNodeViewRenderer, type NodeViewProps,
} from '@tiptap/react';
import { useRef, type KeyboardEvent, type PointerEvent } from 'react';
import { useCanvasDrag } from '../lib/canvasDrag';
import { canvasPosition, coordinateAttribute, fittedCanvasBounds, MAX_CANVAS_X, MAX_CANVAS_Y, NOTE_CANVAS_WIDTH, useCanvasHeight } from '../lib/noteCanvas';

export const TEXT_BOX_WIDTH = 360;
const MIN_TEXT_BOX_WIDTH = 120;

const MOVEMENT = {
  ArrowLeft: [-1, 0],
  ArrowRight: [1, 0],
  ArrowUp: [0, -1],
  ArrowDown: [0, 1],
} as const;

function NoteTextBoxView({ node, view, editor, selected, getPos, updateAttributes, deleteNode }: NodeViewProps) {
  const frame = useRef<HTMLDivElement>(null);
  const resize = useRef<{ pointerId: number; startX: number; rect: DOMRect; outer: HTMLElement } | null>(null);
  useCanvasHeight(view.dom, frame, node.attrs.y);
  const dragHandlers = useCanvasDrag(view.dom, frame, '.note-text-box-content', (left, top, width) => {
    updateAttributes(canvasPosition(fittedCanvasBounds(view.dom), left, top, width));
  });

  function moveByKey(event: KeyboardEvent<HTMLButtonElement>) {
    if (!(event.key in MOVEMENT) || !frame.current) return;
    event.preventDefault();
    event.stopPropagation();
    const [dx, dy] = MOVEMENT[event.key as keyof typeof MOVEMENT];
    const step = event.shiftKey ? 24 : 6;
    const box = frame.current.getBoundingClientRect();
    updateAttributes(canvasPosition(fittedCanvasBounds(view.dom),
      box.left + dx * step, box.top + dy * step, box.width));
  }

  function resizeAttributes(rect: DOMRect, delta: number) {
    const bounds = fittedCanvasBounds(view.dom);
    const available = (bounds.left + bounds.width - rect.left) / bounds.scale;
    const width = Math.round(Math.max(MIN_TEXT_BOX_WIDTH, Math.min(available, (rect.width + delta) / bounds.scale)));
    // The saved x is a fraction of the space beside the box, so it changes with width.
    const { x } = canvasPosition(bounds, rect.left, rect.top, width * bounds.scale);
    return { width, x };
  }

  function startResize(event: PointerEvent<HTMLButtonElement>) {
    if (event.button !== 0 || resize.current || !frame.current) return;
    const pos = getPos();
    const outer = pos === undefined ? null : view.nodeDOM(pos);
    if (!(outer instanceof HTMLElement)) return;
    event.preventDefault();
    event.currentTarget.setPointerCapture(event.pointerId);
    resize.current = { pointerId: event.pointerId, startX: event.clientX, rect: frame.current.getBoundingClientRect(), outer };
    outer.dataset.resizing = '';
  }

  function previewResize(event: PointerEvent<HTMLButtonElement>) {
    const drag = resize.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    const { width, x } = resizeAttributes(drag.rect, event.clientX - drag.startX);
    drag.outer.style.setProperty('--note-text-preview-width', `${width}px`);
    drag.outer.style.setProperty('--note-text-preview-x', `${x / 100}%`);
  }

  function finishResize(event: PointerEvent<HTMLButtonElement>) {
    const drag = resize.current;
    if (!drag || drag.pointerId !== event.pointerId) return;
    resize.current = null;
    delete drag.outer.dataset.resizing;
    drag.outer.style.removeProperty('--note-text-preview-width');
    drag.outer.style.removeProperty('--note-text-preview-x');
    if (event.type === 'pointerup' && event.clientX !== drag.startX) {
      commitResize(drag.rect, event.clientX - drag.startX);
    }
  }

  function commitResize(rect: DOMRect, delta: number) {
    const next = resizeAttributes(rect, delta);
    if (next.width !== (node.attrs.width ?? TEXT_BOX_WIDTH)) updateAttributes(next);
  }

  function resizeByKey(event: KeyboardEvent<HTMLButtonElement>) {
    if ((event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') || !frame.current) return;
    event.preventDefault();
    event.stopPropagation();
    const step = event.shiftKey ? 48 : 12;
    commitResize(frame.current.getBoundingClientRect(), event.key === 'ArrowRight' ? step : -step);
  }

  return (
    <NodeViewWrapper ref={frame} className="note-text-box"
                     data-active={editor.isEditable && selected ? '' : undefined}
                     data-editable={editor.isEditable ? '' : undefined}>
      <NodeViewContent className="note-text-box-content" />
      {editor.isEditable && (
        <>
          <button type="button" className="note-text-box-move" contentEditable={false}
                  aria-label="移动文本框" title="拖动文本框，或按方向键移动"
                  onKeyDown={moveByKey} {...dragHandlers}>
            <span aria-hidden="true">⠿</span>
          </button>
          <button type="button" className="note-text-box-delete" contentEditable={false}
                  aria-label="删除文本框" title="删除文本框"
                  onClick={deleteNode}>×</button>
          <button type="button" className="note-text-box-resize" contentEditable={false}
                  aria-label="调整文本框宽度" title="拖动右边缘，或按左右方向键调整宽度"
                  onPointerDown={startResize} onPointerMove={previewResize} onPointerUp={finishResize}
                  onPointerCancel={finishResize} onLostPointerCapture={finishResize} onKeyDown={resizeByKey} />
        </>
      )}
    </NodeViewWrapper>
  );
}

export const NoteTextBox = Node.create({
  name: 'noteTextBox',
  group: 'block',
  content: '(paragraph|heading|bulletList|orderedList|codeBlock|blockquote|horizontalRule)+',
  defining: true,
  isolating: true,
  addAttributes() {
    return {
      x: coordinateAttribute('x', 'data-note-text-x', MAX_CANVAS_X, 0),
      y: coordinateAttribute('y', 'data-note-text-y', MAX_CANVAS_Y, 0),
      width: coordinateAttribute('width', 'data-note-text-width', NOTE_CANVAS_WIDTH, null, MIN_TEXT_BOX_WIDTH),
    };
  },
  parseHTML() {
    return [{ tag: 'div[data-note-text-box]' }];
  },
  renderHTML({ HTMLAttributes }) {
    return ['div', { 'data-note-text-box': '', ...HTMLAttributes }, 0];
  },
  addNodeView() {
    return ReactNodeViewRenderer(NoteTextBoxView, {
      selectedOnTextSelection: true,
      attrs: ({ node }) => ({
        style: '--note-text-x:' + node.attrs.x / 100 + '%; --note-text-y:' + node.attrs.y
          + 'px; --note-text-width:' + (node.attrs.width ?? TEXT_BOX_WIDTH) + 'px',
      }),
    });
  },
});
