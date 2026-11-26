import {
  Node, NodeViewContent, NodeViewWrapper, ReactNodeViewRenderer, type NodeViewProps,
} from '@tiptap/react';
import { useRef, type KeyboardEvent } from 'react';
import { useCanvasDrag } from '../lib/canvasDrag';
import { canvasPosition, coordinateAttribute, fittedCanvasBounds, MAX_CANVAS_X, MAX_CANVAS_Y, useCanvasHeight } from '../lib/noteCanvas';

export const TEXT_BOX_WIDTH = 360;
export const TEXT_BOX_FRACTION = 0.75;

const MOVEMENT = {
  ArrowLeft: [-1, 0],
  ArrowRight: [1, 0],
  ArrowUp: [0, -1],
  ArrowDown: [0, 1],
} as const;

function NoteTextBoxView({ node, view, editor, selected, updateAttributes, deleteNode }: NodeViewProps) {
  const frame = useRef<HTMLDivElement>(null);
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
          + 'px; --note-text-width:' + TEXT_BOX_WIDTH + 'px; --note-text-fraction:' + TEXT_BOX_FRACTION * 100 + '%',
      }),
    });
  },
});
