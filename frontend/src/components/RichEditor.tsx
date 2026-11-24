import {
  EditorContent,
  NodeViewWrapper,
  ReactNodeViewRenderer,
  useEditor,
  type NodeViewProps,
} from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import Image from '@tiptap/extension-image';
import Placeholder from '@tiptap/extension-placeholder';
import { useCallback, useEffect, useRef } from 'react';
import RichImage from './RichImage';

/** 用带鉴权的组件渲染图片节点（而不是裸 <img>）。 */
function ImageView({ node }: NodeViewProps) {
  const src = String(node.attrs.src ?? '');
  return (
    <NodeViewWrapper className="rich-image-wrap">
      <RichImage src={src} alt={String(node.attrs.alt ?? '')} />
    </NodeViewWrapper>
  );
}

const AuthedImage = Image.extend({
  addNodeView() {
    return ReactNodeViewRenderer(ImageView);
  },
});

export type RichEditorProps = {
  /** HTML 字符串 */
  value: string;
  onChange?: (html: string) => void;
  editable?: boolean;
  placeholder?: string;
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
}: RichEditorProps) {
  const uploadRef = useRef(onUploadImage);
  uploadRef.current = onUploadImage;

  const editor = useEditor({
    editable,
    extensions: [
      StarterKit.configure({ heading: { levels: [1, 2, 3] } }),
      AuthedImage.configure({ inline: false, allowBase64: false }),
      Placeholder.configure({ placeholder }),
    ],
    content: value,
    onUpdate: ({ editor: e }) => {
      onChange?.(e.getHTML());
    },
    editorProps: {
      attributes: { class: 'rich-content' },
      handlePaste: (view, event) => {
        const clipboard = event.clipboardData;
        if (clipboard === null || uploadRef.current === undefined) {
          return false;
        }
        const files = [
          ...Array.from(clipboard.files ?? []),
          ...Array.from(clipboard.items ?? [])
            .filter((item) => item.kind === 'file' && item.type.startsWith('image/'))
            .map((item) => item.getAsFile())
            .filter((f): f is File => f !== null),
        ].filter((f) => f.type.startsWith('image/'));
        if (files.length === 0) {
          return false;
        }
        event.preventDefault();
        void (async () => {
          for (const file of files) {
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

  return (
    <div className={`rich-editor ${editable ? '' : 'readonly'}`}>
      {editable && (
        <div className="rich-toolbar">
          <button
            type="button"
            title="粗体 (Ctrl+B)"
            className={`chip ${editor.isActive('bold') ? 'chip-active' : ''}`}
            onClick={() => editor.chain().focus().toggleBold().run()}
          >
            <strong>B</strong>
          </button>
          <button
            type="button"
            className={`chip ${editor.isActive('italic') ? 'chip-active' : ''}`}
            onClick={() => editor.chain().focus().toggleItalic().run()}
            title="斜体 (Ctrl+I)"
          >
            <em>I</em>
          </button>
          <span className="rich-sep" />
          <button
            type="button"
            className={`chip ${editor.isActive('heading', { level: 2 }) ? 'chip-active' : ''}`}
            onClick={() => editor.chain().focus().toggleHeading({ level: 2 }).run()}
            title="大标题"
          >
            H2
          </button>
          <button
            type="button"
            className={`chip ${editor.isActive('bulletList') ? 'chip-active' : ''}`}
            onClick={() => editor.chain().focus().toggleBulletList().run()}
            title="项目符号列表"
          >
            • 列表
          </button>
          <button
            type="button"
            className={`chip ${editor.isActive('orderedList') ? 'chip-active' : ''}`}
            onClick={() => editor.chain().focus().toggleOrderedList().run()}
            title="编号列表"
          >
            1. 列表
          </button>
          <span className="rich-sep" />
          <button
            type="button"
            className="chip"
            onClick={() => editor.chain().focus().toggleCodeBlock().run()}
            title="代码块"
          >
            代码
          </button>
          {onUploadImage !== undefined && (
            <label className="chip upload-chip" title="插入图片（也可以直接 Ctrl+V 粘贴）">
              图片
              <input
                type="file"
                accept="image/*"
                hidden
                onChange={(e) => {
                  const file = e.target.files?.[0];
                  e.currentTarget.value = '';
                  if (file !== undefined) {
                    void pickImage(file);
                  }
                }}
              />
            </label>
          )}
        </div>
      )}
      <EditorContent editor={editor} />
    </div>
  );
}
