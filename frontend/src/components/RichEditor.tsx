import {
  EditorContent,
  NodeViewWrapper,
  ReactNodeViewRenderer,
  useEditor,
  useEditorState,
  type NodeViewProps,
} from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import Image from '@tiptap/extension-image';
import Placeholder from '@tiptap/extension-placeholder';
import { closeHistory } from '@tiptap/pm/history';
import { Fragment, type Node as ProseMirrorNode, type ResolvedPos } from '@tiptap/pm/model';
import { NodeSelection, TextSelection } from '@tiptap/pm/state';
import { useCallback, useEffect, useRef, useState, type MouseEvent, type ReactNode } from 'react';
import RichImage from './RichImage';
import { useCanvasDrag } from '../lib/canvasDrag';
import {
  canvasPosition, coordinateAttribute, fittedCanvasBounds, MAX_CANVAS_X, MAX_CANVAS_Y,
  NOTE_CANVAS_WIDTH, useCanvasHeight, useCanvasScale,
} from '../lib/noteCanvas';
import { NoteTextBox, TEXT_BOX_WIDTH } from './NoteTextBox';
import { InkSurface, NoteInk } from './NoteInk';

function hasCanvasItems(doc?: ProseMirrorNode) {
  let found = false;
  doc?.descendants((node) => {
    found ||= node.type.name === 'noteTextBox' || node.type.name === 'noteInk'
      || (node.type.name === 'image' && node.attrs.freeX !== null && node.attrs.freeY !== null);
    return !found;
  });
  return found;
}

const IMAGE_ALIGNMENT = [
  { value: 'left', label: '左对齐' },
  { value: 'center', label: '居中' },
  { value: 'right', label: '右对齐' },
] as const;

function clipboardImages(clipboard: DataTransfer | null): File[] {
  if (!clipboard) return [];
  const directImages = Array.from(clipboard.files ?? []).filter((file) => file.type.startsWith('image/'));
  // 同一张截图可能同时存在于 files 和 items 中。
  return directImages.length > 0 ? directImages : Array.from(clipboard.items ?? [])
    .filter((item) => item.kind === 'file' && item.type.startsWith('image/'))
    .map((item) => item.getAsFile())
    .filter((file): file is File => file !== null);
}

function imageMove(point: ResolvedPos, direction: -1 | 1) {
  const index = point.index();
  const image = point.nodeAfter;
  const neighbor = point.parent.maybeChild(index + direction);
  if (!image || !neighbor) return null;
  const first = Math.min(index, index + direction);
  const blocks = Fragment.fromArray(direction < 0 ? [image, neighbor] : [neighbor, image]);
  if (!point.parent.canReplace(first, first + 2, blocks)) return null;
  const start = point.posAtIndex(first);
  return { start, blocks, imagePosition: direction < 0 ? start : start + neighbor.nodeSize };
}

function ImageView({ node, editor, view, getPos, updateAttributes }: NodeViewProps) {
  const { layoutWidth, alignment, wrapSide, freeX, freeY } = node.attrs;
  const positioned = freeX !== null && freeY !== null;
  const displayWidth = wrapSide ? Math.min(layoutWidth ?? 40, 58) : layoutWidth;
  const imageFrame = useRef<HTMLDivElement>(null);
  const layoutMenu = useRef<HTMLDivElement>(null);
  useCanvasHeight(view.dom, imageFrame, positioned ? freeY : null);
  const dragHandlers = useCanvasDrag(view.dom, imageFrame, 'img', (left, top, width) => {
    const bounds = fittedCanvasBounds(view.dom);
    const nextWidth = wrapSide ? Math.max(20, Math.min(100, Math.round(100 * width / bounds.width))) : layoutWidth;
    const intrinsicWidth = imageFrame.current?.querySelector('img')?.naturalWidth || width;
    const renderedWidth = nextWidth === null
      ? Math.min(intrinsicWidth * bounds.scale, bounds.width)
      : nextWidth / 100 * bounds.width;
    const position = canvasPosition(bounds, left, top, renderedWidth);
    updateAttributes({
      freeX: position.x,
      freeY: position.y,
      wrapSide: null,
      layoutWidth: nextWidth,
    });
    view.focus();
  });
  const neighbors = useEditorState({
    editor,
    selector: ({ editor: current }) => {
      const pos = getPos();
      if (!current.isEditable || pos === undefined) return { before: false, after: false };
      const point = current.state.doc.resolve(pos);
      return { before: imageMove(point, -1) !== null, after: imageMove(point, 1) !== null };
    },
  });

  function moveImage(direction: -1 | 1) {
    editor.commands.command(({ tr, dispatch }) => {
      const pos = getPos();
      if (pos === undefined) return false;
      const move = imageMove(tr.doc.resolve(pos), direction);
      if (move === null) return false;
      if (dispatch) {
        tr.replaceWith(move.start, move.start + move.blocks.size, move.blocks);
        tr.setSelection(NodeSelection.create(tr.doc, move.imagePosition));
        tr.scrollIntoView();
      }
      return true;
    });
  }

  function removeImage() {
    const from = getPos();
    if (from === undefined) return;
    layoutMenu.current?.hidePopover();
    editor.chain().command(({ tr }) => {
      closeHistory(tr);
      return true;
    }).deleteRange({ from, to: from + node.nodeSize }).run();
    view.focus();
  }

  function openLayoutMenu(x: number, y: number) {
    const menu = layoutMenu.current;
    if (menu === null) return;
    if (!menu.matches(':popover-open')) menu.showPopover();
    const { width, height } = menu.getBoundingClientRect();
    menu.style.left = `${Math.max(8, Math.min(x, window.innerWidth - width - 8))}px`;
    menu.style.top = `${Math.max(8, Math.min(y, window.innerHeight - height - 8))}px`;
    menu.querySelector('input')?.focus({ preventScroll: true });
  }

  return (
    <NodeViewWrapper className="rich-image-wrap" data-align={alignment}>
      <div className="rich-image-frame" data-sized={layoutWidth !== null || wrapSide ? '' : undefined}
           ref={imageFrame} contentEditable={false}
           data-image-movable={editor.isEditable ? '' : undefined}
           {...(editor.isEditable ? dragHandlers : {})}
           tabIndex={editor.isEditable ? 0 : undefined}
           aria-haspopup={editor.isEditable ? 'dialog' : undefined}
           title={editor.isEditable ? '右键调整图片' : undefined}
           onContextMenu={editor.isEditable ? (event) => {
             event.preventDefault();
             openLayoutMenu(event.clientX, event.clientY);
           } : undefined}
           onKeyDown={editor.isEditable ? (event) => {
             if (event.key === 'ContextMenu' || (event.shiftKey && event.key === 'F10')) {
               event.preventDefault();
               const bounds = event.currentTarget.getBoundingClientRect();
               openLayoutMenu(bounds.left, bounds.top);
             }
           } : undefined}
           style={positioned || wrapSide || layoutWidth === null ? undefined : { width: `${layoutWidth}%` }}>
        <RichImage src={String(node.attrs.src ?? '')} alt={String(node.attrs.alt ?? '')} />
      </div>
      {editor.isEditable && (
        <div className="rich-image-menu" ref={layoutMenu} popover="auto" contentEditable={false}
             role="dialog" aria-label="图片排版"
             onKeyDown={(event) => {
               if (event.key === 'Escape' && !event.nativeEvent.isComposing) {
                 event.preventDefault();
                 event.stopPropagation();
                 layoutMenu.current?.hidePopover();
                 imageFrame.current?.focus({ preventScroll: true });
               }
             }}>
          <div className="rich-image-menu-title">图片排版</div>
          <div className="rich-image-controls">
            <label className="rich-image-width">
              <span>宽度 · {displayWidth === null ? '自适应' : `${displayWidth}%`}</span>
              <input type="range" min={20} max={wrapSide ? 58 : 100} value={displayWidth ?? 100} aria-label="图片宽度"
                     onChange={(event) => updateAttributes({ layoutWidth: event.currentTarget.valueAsNumber })} />
            </label>
            <div className="rich-image-buttons">
              <button type="button" disabled={layoutWidth === null}
                      onClick={() => updateAttributes({ layoutWidth: null })}>自适应</button>
              {positioned || wrapSide ? (
                <button type="button" onClick={() => updateAttributes({ freeX: null, freeY: null, wrapSide: null })}>
                  回到正文
                </button>
              ) : (
                <>
                  {IMAGE_ALIGNMENT.map(({ value, label }) => (
                    <button type="button" key={value} aria-pressed={alignment === value}
                            onClick={() => updateAttributes({ alignment: value })}>{label}</button>
                  ))}
                  <button type="button" disabled={!neighbors.before} onClick={() => moveImage(-1)}>上移</button>
                  <button type="button" disabled={!neighbors.after} onClick={() => moveImage(1)}>下移</button>
                </>
              )}
            </div>
          </div>
          <div className="rich-image-menu-footer">
            <button type="button" className="rich-image-delete" onClick={removeImage}>删除图片</button>
          </div>
        </div>
      )}
    </NodeViewWrapper>
  );
}

const AuthedImage = Image.extend({
  draggable: false,
  addAttributes() {
    return {
      ...this.parent?.(),
      freeX: coordinateAttribute('freeX', 'data-note-x', MAX_CANVAS_X),
      freeY: coordinateAttribute('freeY', 'data-note-y', MAX_CANVAS_Y),
      layoutWidth: {
        default: null,
        parseHTML: (element) => {
          const width = Number(element.getAttribute('data-note-width'));
          return Number.isInteger(width) && width >= 20 && width <= 100 ? width : null;
        },
        renderHTML: ({ layoutWidth }) => layoutWidth === null ? {} : { 'data-note-width': layoutWidth },
      },
      wrapSide: {
        default: null,
        parseHTML: (element) => {
          const side = element.getAttribute('data-note-wrap');
          return side === 'left' || side === 'right' ? side : null;
        },
        renderHTML: ({ wrapSide }) => wrapSide ? { 'data-note-wrap': wrapSide } : {},
      },
      alignment: {
        default: 'left',
        parseHTML: (element) => {
          const value = element.getAttribute('data-note-align');
          return IMAGE_ALIGNMENT.some((option) => option.value === value) ? value : 'left';
        },
        renderHTML: ({ alignment }) => alignment === 'left' ? {} : { 'data-note-align': alignment },
      },
    };
  },
  addNodeView() {
    return ReactNodeViewRenderer(ImageView, {
      attrs: ({ node }) => {
        const { freeX, freeY, wrapSide, layoutWidth } = node.attrs;
        if (freeX !== null && freeY !== null) {
          return {
            'data-free-image': 'true',
            'data-image-side': '',
            style: `--free-image-x:${freeX / 100}%; --free-image-y:${freeY}px; --free-image-width:${layoutWidth === null ? 'max-content' : layoutWidth + '%'}`,
          };
        }
        return {
          'data-free-image': '',
          'data-image-side': wrapSide ?? '',
          style: wrapSide ? `--wrapped-image-width: ${Math.min(layoutWidth ?? 40, 58)}%` : '',
        };
      },
    });
  },
});

export type RichEditorProps = {
  /** HTML 字符串 */
  value: string;
  onChange?: (html: string) => void;
  editable?: boolean;
  placeholder?: string;
  toolbarActions?: ReactNode;
  beforeContent?: ReactNode;
  /** 粘贴/拖入图片时调用：上传并返回图片 URL（失败返回 null） */
  onUploadImage?: (file: File) => Promise<string | null>;
};

/**
 * 富文本编辑器（TipTap / ProseMirror）。
 *
 * 设计取舍：
 * · 正文以 **HTML** 存储（`notes.body_format = 'html'`），历史 markdown 笔记照旧显示；
 * · 图片节点用自定义 node view，取图仍走 Bearer（token 不进 URL）；
 * · 粘贴截图会先上传再插入，和 markdown 版本的体验一致。
 */
export default function RichEditor({
  value,
  onChange,
  editable = true,
  placeholder = '开始写…',
  onUploadImage,
  toolbarActions,
  beforeContent,
}: RichEditorProps) {
  const [canvasTool, setCanvasTool] = useState<'text' | 'pen' | null>(null);
  const placingTextBox = canvasTool === 'text';
  const drawing = editable && canvasTool === 'pen';
  const canvasViewport = useRef<HTMLDivElement>(null);
  const canvasPointer = useRef<{ x: number; y: number } | null>(null);
  const uploadRef = useRef(onUploadImage);
  const formatMenu = useRef<HTMLDetailsElement>(null);
  const imageInput = useRef<HTMLInputElement>(null);
  uploadRef.current = onUploadImage;

  const editor = useEditor({
    editable,
    extensions: [
      StarterKit.configure({
        heading: { levels: [1, 2, 3] },
        dropcursor: { color: 'var(--accent)', width: 2 },
      }),
      AuthedImage.configure({ inline: false, allowBase64: false }),
      NoteTextBox,
      NoteInk,
      Placeholder.configure({ placeholder }),
    ],
    content: value,
    onUpdate: ({ editor: e }) => {
      onChange?.(e.getHTML());
    },
    editorProps: {
      attributes: editable
        ? { class: 'rich-content', role: 'textbox', 'aria-label': '笔记正文', 'aria-multiline': 'true' }
        : { class: 'rich-content' },
      handlePaste: (view, event) => {
        if (uploadRef.current === undefined) return false;
        const files = clipboardImages(event.clipboardData);
        if (files.length === 0) return false;
        event.preventDefault();
        void (async () => {
          for (const file of files) {
            const url = await uploadRef.current?.(file);
            if (view.isDestroyed) return;
            if (url != null) {
              view.dispatch(
                view.state.tr.replaceSelectionWith(
                  view.state.schema.nodes.image.create({ src: url, alt: '图片' }),
                ),
              );
            }
          }
        })();
        return true;
      },
      handleDrop: (view, event) => {
        const dropped = Array.from((event as DragEvent).dataTransfer?.files ?? []);
        const images = dropped.filter((f) => f.type.startsWith('image/'));
        if (images.length === 0 || uploadRef.current === undefined) {
          return false;
        }
        event.preventDefault();
        void (async () => {
          for (const file of images) {
            const url = await uploadRef.current?.(file);
            if (url != null) {
              view.dispatch(
                view.state.tr.replaceSelectionWith(
                  view.state.schema.nodes.image.create({ src: url, alt: '图片' }),
                ),
              );
            }
          }
        })();
        return true;
      },
    },
  });

  const active = useEditorState({
    editor,
    selector: ({ editor: current }) => ({
      bold: current?.isActive('bold'),
      italic: current?.isActive('italic'),
      heading: current?.isActive('heading', { level: 2 }),
      bulletList: current?.isActive('bulletList'),
      orderedList: current?.isActive('orderedList'),
      codeBlock: current?.isActive('codeBlock'),
      freeLayout: hasCanvasItems(current?.state.doc),
    }),
  });
  const freeLayout = drawing || active?.freeLayout === true;
  const canvasScale = useCanvasScale(canvasViewport, freeLayout);

  useEffect(() => {
    if (!editor || !editable) return;

    function pasteOnCanvas(event: ClipboardEvent) {
      const pointer = canvasPointer.current;
      const upload = uploadRef.current;
      if (!editor || editor.isDestroyed || !pointer || !upload || event.defaultPrevented) return;
      const view = editor.view;
      const canvas = view.dom.closest('.note-canvas-body');
      const hovered = document.elementFromPoint(pointer.x, pointer.y);
      if (!canvas?.contains(hovered) || hovered?.closest('input, textarea, button, [popover]')) return;
      const files = clipboardImages(event.clipboardData);
      if (files.length === 0) return;

      event.preventDefault();
      event.stopPropagation();
      const bounds = fittedCanvasBounds(view.dom);
      const availableWidth = (bounds.left + bounds.width - pointer.x) / bounds.width * 100;
      const layoutWidth = Math.max(20, Math.min(50, Math.floor(availableWidth)));
      const position = canvasPosition(bounds, pointer.x, pointer.y, bounds.width * layoutWidth / 100);

      void (async () => {
        let inserted = 0;
        for (const file of files) {
          const url = await upload(file);
          if (view.isDestroyed) return;
          if (url === null) continue;
          const { tr, schema } = view.state;
          const last = tr.doc.lastChild;
          const trailing = last?.type.name === 'paragraph' && last.content.size === 0 ? last.nodeSize : 0;
          const image = schema.nodes.image.create({
            src: url, alt: '图片', layoutWidth,
            freeX: position.x, freeY: Math.min(MAX_CANVAS_Y, position.y + inserted * 18),
          });
          view.dispatch(closeHistory(tr).insert(tr.doc.content.size - trailing, image));
          inserted += 1;
        }
      })();
    }

    document.addEventListener('paste', pasteOnCanvas, true);
    return () => document.removeEventListener('paste', pasteOnCanvas, true);
  }, [editor, editable]);

  // 外部 value 变化（例如切换到另一篇笔记）时同步内容
  useEffect(() => {
    if (editor === null) {
      return;
    }
    if (editor.getHTML() !== value) {
      editor.commands.setContent(value, { emitUpdate: false });
    }
    // 只依赖 value：内容来自外部
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value, editor]);

  const pickImage = useCallback(
    async (file: File) => {
      const url = await uploadRef.current?.(file);
      if (url != null && editor !== null) {
        editor.chain().focus().setImage({ src: url, alt: '图片' }).run();
      }
    },
    [editor],
  );

  if (editor === null) {
    return <div className="rich-editor-loading muted">编辑器加载中…</div>;
  }

  function isBlankCanvas(event: MouseEvent) {
    const root = editor?.view.dom;
    const target = event.target;
    if (target === root) return true;
    if (!(target instanceof Element)) return false;
    const paragraph = target.closest('p');
    if (!paragraph || paragraph.parentElement !== root) return false;
    if (!paragraph.textContent?.trim()) return true;

    const content = document.createRange();
    content.selectNodeContents(paragraph);
    // A paragraph takes up the full row even where there's no text to select.
    return !Array.from(content.getClientRects()).some((rect) =>
      event.clientX >= rect.left - 4 && event.clientX <= rect.right + 4
      && event.clientY >= rect.top && event.clientY <= rect.bottom,
    );
  }

  function placeTextBox(event: MouseEvent) {
    if (!editor || !editable) return;
    const { view } = editor;
    const target = event.target;
    if (!(target instanceof HTMLElement) || !view.dom.contains(target)) return;

    event.preventDefault();
    event.stopPropagation();
    const column = fittedCanvasBounds(view.dom);
    const width = TEXT_BOX_WIDTH * column.scale;
    const position = canvasPosition(column, event.clientX, event.clientY, width);
    const scrollPane = view.dom.closest('.main-pane-scroll');
    if (!freeLayout && column.scale < 1 && scrollPane?.scrollTop) {
      // Keep the current viewport filled when the first box makes the canvas scale down.
      const visibleBottom = scrollPane.getBoundingClientRect().bottom - column.top;
      view.dom.style.setProperty('--note-edit-min-height', `${Math.ceil(visibleBottom / column.scale)}px`);
    }
    editor.commands.command(({ tr, dispatch }) => {
      const box = tr.doc.type.schema.nodes.noteTextBox.createAndFill(position);
      if (!box) return false;
      if (dispatch) {
        const end = tr.doc.content.size;
        tr.insert(end, box).setSelection(TextSelection.create(tr.doc, end + 2));
      }
      return true;
    });
    setCanvasTool(null);
    const selection = view.state.selection;
    // The React node view needs to mount before the browser can focus its text.
    requestAnimationFrame(() => {
      if (!view.isDestroyed && view.state.selection.eq(selection)) view.focus();
    });
  }

  function saveStroke(points: string) {
    if (!editor) return;
    editor.commands.command(({ tr, dispatch }) => {
      if (dispatch) {
        const last = tr.doc.lastChild;
        const trailing = last?.type.name === 'paragraph' && last.content.size === 0 ? last.nodeSize : 0;
        const stroke = tr.doc.type.schema.nodes.noteInk.create({ points });
        closeHistory(tr).insert(tr.doc.content.size - trailing, stroke);
      }
      return true;
    });
    editor.view.focus();
  }

  const formats = [
    { label: '粗体', active: active?.bold, shortcut: 'Ctrl+B', apply: () => editor.chain().focus().toggleBold().run() },
    { label: '斜体', active: active?.italic, shortcut: 'Ctrl+I', apply: () => editor.chain().focus().toggleItalic().run() },
    { label: '二级标题', active: active?.heading, apply: () => editor.chain().focus().toggleHeading({ level: 2 }).run() },
    { label: '项目符号列表', active: active?.bulletList, apply: () => editor.chain().focus().toggleBulletList().run() },
    { label: '编号列表', active: active?.orderedList, apply: () => editor.chain().focus().toggleOrderedList().run() },
    { label: '代码块', active: active?.codeBlock, apply: () => editor.chain().focus().toggleCodeBlock().run() },
  ];

  return (
    <div className={`rich-editor${editable ? '' : ' readonly'}${placingTextBox ? ' placing-note-text-box' : ''}`}
         onClickCapture={(event) => {
           if (placingTextBox) placeTextBox(event);
         }}
         onDoubleClickCapture={(event) => {
           if (editable && isBlankCanvas(event)) placeTextBox(event);
         }}
         onMouseDownCapture={(event) => {
           if (!editable || event.button !== 0) return;
           const target = event.target;
           const placing = placingTextBox && target instanceof Node && editor.view.dom.contains(target);
           const emptyParagraph = target instanceof HTMLParagraphElement && !target.textContent?.trim();
           const blank = !emptyParagraph && isBlankCanvas(event);
           if (placing || blank) {
             event.preventDefault();
             event.stopPropagation();
           }
         }}
         onKeyDown={(event) => {
           if (canvasTool !== null && event.key === 'Escape' && !event.nativeEvent.isComposing) {
             event.preventDefault();
             setCanvasTool(null);
           }
         }}>
      {editable && (
        <div className="rich-toolbar">
          <details className="rich-format" ref={formatMenu}
                   onBlur={(event) => {
                     if (!event.currentTarget.contains(event.relatedTarget)) event.currentTarget.open = false;
                   }}
                   onKeyDown={(event) => {
                     if (event.key === 'Escape' && !event.nativeEvent.isComposing && event.currentTarget.open) {
                       event.preventDefault();
                       event.currentTarget.open = false;
                       event.currentTarget.querySelector('summary')?.focus();
                     }
                   }}>
            <summary>格式</summary>
            <div className="rich-format-options">
              {formats.map(({ label, shortcut, active: pressed, apply }) => (
                <button key={label} type="button" aria-pressed={pressed ?? false}
                        onMouseDown={(event) => event.preventDefault()}
                        onClick={() => {
                          if (formatMenu.current !== null) formatMenu.current.open = false;
                          apply();
                        }}>
                  {label}
                  {shortcut !== undefined && <kbd>{shortcut}</kbd>}
                </button>
              ))}
            </div>
          </details>
          <button type="button" className="ghost note-text-box-button" aria-pressed={placingTextBox}
                  title="选定位置后，点击正文区插入文本框"
                  onClick={() => setCanvasTool((tool) => tool === 'text' ? null : 'text')}>
            {placingTextBox ? '点击放置文本框' : '文本框'}
          </button>
          <button type="button" className="ghost note-pen-button" aria-pressed={drawing}
                  title={drawing ? '退出画笔（Esc）' : '在笔记上画线'}
                  onClick={() => setCanvasTool((tool) => tool === 'pen' ? null : 'pen')}>
            画笔
          </button>
          {onUploadImage !== undefined && (
            <>
              <button type="button" className="ghost" title="也可以直接粘贴或拖入图片"
                      onClick={() => imageInput.current?.click()}>插入图片</button>
              <input ref={imageInput} type="file" accept="image/*" hidden onChange={(e) => {
                const file = e.target.files?.[0];
                e.currentTarget.value = '';
                if (file !== undefined) void pickImage(file);
              }} />
            </>
          )}
          {toolbarActions}
        </div>
      )}
      {beforeContent}
      <div className="rich-canvas-viewport" ref={canvasViewport}>
        <div className={freeLayout ? 'note-canvas-body fitted-note-canvas' : 'note-canvas-body'}
             onMouseMove={editable ? (event) => {
               canvasPointer.current = { x: event.clientX, y: event.clientY };
             } : undefined}
             onMouseLeave={() => { canvasPointer.current = null; }}
             style={freeLayout ? { width: NOTE_CANVAS_WIDTH, zoom: canvasScale } : undefined}>
          <EditorContent editor={editor} />
          {drawing && <InkSurface onStroke={saveStroke} />}
        </div>
      </div>
    </div>
  );
}
