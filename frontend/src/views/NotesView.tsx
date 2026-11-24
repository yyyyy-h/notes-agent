import { useEffect, useRef, useState } from 'react';
import {
  createNote,
  listNotes,
  updateNote,
  uploadNoteImage,
  type NoteItem,
} from '../api/client';
import Markdown from '../components/Markdown';

/**
 * 笔记库：浏览 + 手写。
 *
 * 手写支持**直接粘贴截图**：粘贴时把剪贴板里的图片上传，并在光标处插入
 * `![图片](/api/notes/images/xxx)`；渲染时用 fetch + objectURL 加载（token 不进 URL）。
 */
export default function NotesView({ onBack }: { onBack: () => void }) {
  const [notes, setNotes] = useState<NoteItem[]>([]);
  const [open, setOpen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  // 编辑器状态
  const [editing, setEditing] = useState<{ id: string | null; title: string; body: string } | null>(null);
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState(false);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);

  async function reload() {
    try {
      const result = await listNotes();
      setNotes(result.items);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  useEffect(() => {
    void reload();
  }, []);

  /** 粘贴时：图片先上传，再把 markdown 插到光标处。 */
  async function onPaste(event: React.ClipboardEvent<HTMLTextAreaElement>) {
    const files = Array.from(event.clipboardData?.files ?? []).filter((f) =>
      f.type.startsWith('image/'),
    );
    if (files.length === 0 || editing === null) {
      return;
    }
    event.preventDefault();
    setUploading(true);
    try {
      let body = editing.body;
      for (const file of files) {
        const uploaded = await uploadNoteImage(file);
        const snippet = `\n![图片](${uploaded.url})\n`;
        const el = textareaRef.current;
        const at = el?.selectionStart ?? body.length;
        body = body.slice(0, at) + snippet + body.slice(at);
      }
      setEditing({ ...editing, body });
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    } finally {
      setUploading(false);
    }
  }

  async function save() {
    if (editing === null) {
      return;
    }
    if (editing.title.trim() === '') {
      setError('标题不能为空');
      return;
    }
    setSaving(true);
    setError(null);
    try {
      if (editing.id === null) {
        await createNote(editing.title.trim(), editing.body);
      } else {
        await updateNote(editing.id, editing.title.trim(), editing.body);
      }
      setEditing(null);
      await reload();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    } finally {
      setSaving(false);
    }
  }

  return (
    <main className="app">
      <div className="row space-between" style={{ marginBottom: 18 }}>
        <div>
          <div className="eyebrow">知识库</div>
          <h1>笔记（{notes.length}）</h1>
        </div>
        <div className="row" style={{ gap: 8 }}>
          <button
            className="primary"
            onClick={() => setEditing({ id: null, title: '', body: '' })}
          >
            + 写笔记
          </button>
          <button className="ghost" onClick={onBack}>
            回到对话
          </button>
        </div>
      </div>

      {error !== null && <p className="error" role="alert">{error}</p>}

      {editing !== null && (
        <div className="card note-editor">
          <input
            className="note-title-input"
            placeholder="标题"
            value={editing.title}
            onChange={(e) => setEditing({ ...editing, title: e.target.value })}
          />
          <textarea
            ref={textareaRef}
            className="note-body-input"
            placeholder={'正文（markdown）。可以直接 Ctrl+V 粘贴截图。'}
            rows={14}
            value={editing.body}
            onChange={(e) => setEditing({ ...editing, body: e.target.value })}
            onPaste={(e) => void onPaste(e)}
          />
          <div className="row space-between">
            <span className="muted">
              {uploading ? '图片上传中…' : '支持 markdown；粘贴截图会自动上传'}
            </span>
            <div className="row" style={{ gap: 8 }}>
              <button className="ghost" onClick={() => setEditing(null)} disabled={saving}>
                取消
              </button>
              <button className="primary" onClick={() => void save()} disabled={saving || uploading}>
                {saving ? '保存中…' : '保存笔记'}
              </button>
            </div>
          </div>
        </div>
      )}

      {notes.length === 0 && editing === null && (
        <p className="muted">
          还没有笔记。可以点「+ 写笔记」自己写，学习时 Agent 生成的草稿点「采用」也会存到这里。
        </p>
      )}

      <ul className="list">
        {notes.map((n) => (
          <li key={n.id} className="note-item">
            <div className="note-head" onClick={() => setOpen(open === n.id ? null : n.id)}>
              <strong>{n.title}</strong>
              <span className={`badge ${n.status === 'draft' ? 'status-queued' : 'status-confirmed'}`}>
                {n.status === 'draft' ? '草稿' : '已采用'}
              </span>
              <span className="muted note-source">
                {n.source === 'agent' ? 'Agent 生成' : '手写'} ·{' '}
                {new Date(n.updatedAt).toLocaleString()}
              </span>
              <span className="note-toggle">{open === n.id ? '收起' : '展开'}</span>
            </div>
            {open === n.id && (
              <div className="note-body">
                <Markdown text={n.body} />
                <div className="row" style={{ marginTop: 10, gap: 8 }}>
                  <button
                    className="ghost"
                    onClick={() => setEditing({ id: n.id, title: n.title, body: n.body })}
                  >
                    编辑
                  </button>
                </div>
              </div>
            )}
          </li>
        ))}
      </ul>
    </main>
  );
}
