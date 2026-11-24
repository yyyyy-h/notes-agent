import { useEffect, useRef, useState } from 'react';
import {
  createNote,
  createNotebook,
  deleteNotebook,
  listNotebooks,
  listNotes,
  moveNote,
  renameNotebook,
  updateNote,
  uploadNoteImage,
  type Notebook,
  type NoteItem,
} from '../api/client';
import Markdown from '../components/Markdown';

/** 当前选中的"柜子"：全部 / 未分类 / 某个笔记本。 */
type Filter = { kind: 'all' } | { kind: 'unfiled' } | { kind: 'notebook'; id: string };

/**
 * 笔记库：左栏笔记本，右栏笔记 + 大编辑器（像 OneNote）。
 *
 * 手写支持**直接粘贴截图**：粘贴时上传图片，并在光标处插入 `![图片](/api/notes/images/xxx)`；
 * 渲染时用 fetch + objectURL 加载（token 不进 URL）。
 */
export default function NotesView({ onBack }: { onBack: () => void }) {
  const [notebooks, setNotebooks] = useState<Notebook[]>([]);
  const [unfiledCount, setUnfiledCount] = useState(0);
  const [notes, setNotes] = useState<NoteItem[]>([]);
  const [filter, setFilter] = useState<Filter>({ kind: 'all' });
  const [open, setOpen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [editing, setEditing] = useState<{
    id: string | null;
    title: string;
    body: string;
    notebookId: string | null;
  } | null>(null);
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState(false);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);

  async function reload() {
    try {
      const [nb, list] = await Promise.all([
        listNotebooks(),
        listNotes(
          filter.kind === 'notebook'
            ? { notebookId: filter.id }
            : filter.kind === 'unfiled'
              ? { unfiled: true }
              : undefined,
        ),
      ]);
      setNotebooks(nb.items);
      setUnfiledCount(nb.unfiledCount);
      setNotes(list.items);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  useEffect(() => {
    void reload();
    // 只在筛选变化时重新拉取
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [filter]);

  function currentNotebookId(): string | null {
    return filter.kind === 'notebook' ? filter.id : null;
  }

  function startNew() {
    setEditing({ id: null, title: '', body: '', notebookId: currentNotebookId() });
  }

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
        await createNote(editing.title.trim(), editing.body, editing.notebookId);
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

  async function newNotebook() {
    const name = window.prompt('笔记本名称（例如：人际沟通 / Agent 技术）');
    if (name === null || name.trim() === '') {
      return;
    }
    try {
      const created = await createNotebook(name.trim());
      setFilter({ kind: 'notebook', id: created.id });
      await reload();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  async function rename(id: string, oldName: string) {
    const name = window.prompt('改名', oldName);
    if (name === null || name.trim() === '' || name.trim() === oldName) {
      return;
    }
    try {
      await renameNotebook(id, name.trim());
      await reload();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  async function removeNotebook(id: string, name: string) {
    if (!window.confirm(`删除笔记本「${name}」？里面的笔记会移到「未分类」，不会删除。`)) {
      return;
    }
    try {
      await deleteNotebook(id);
      setFilter({ kind: 'all' });
      await reload();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  async function moveTo(id: string, notebookId: string | null) {
    try {
      await moveNote(id, notebookId);
      await reload();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  const total = notebooks.reduce((sum, n) => sum + n.noteCount, 0) + unfiledCount;

  return (
    <main className="app wide">
      <div className="row space-between" style={{ marginBottom: 14 }}>
        <div>
          <div className="eyebrow">知识库</div>
          <h1>笔记（{total}）</h1>
        </div>
        <div className="row" style={{ gap: 8 }}>
          <button className="primary" onClick={startNew}>
            + 写笔记
          </button>
          <button className="ghost" onClick={onBack}>
            回到对话
          </button>
        </div>
      </div>

      {error !== null && (
        <p className="error" role="alert">
          {error}
        </p>
      )}

      <div className="notes-layout">
        <aside className="notebook-rail">
          <button
            className={`notebook-item ${filter.kind === 'all' ? 'active' : ''}`}
            onClick={() => setFilter({ kind: 'all' })}
          >
            <span>全部笔记</span>
            <span className="notebook-count">{total}</span>
          </button>
          <button
            className={`notebook-item ${filter.kind === 'unfiled' ? 'active' : ''}`}
            onClick={() => setFilter({ kind: 'unfiled' })}
          >
            <span>未分类</span>
            <span className="notebook-count">{unfiledCount}</span>
          </button>

          <div className="notebook-sep">笔记本</div>
          {notebooks.map((n) => (
            <div
              key={n.id}
              className={`notebook-item ${
                filter.kind === 'notebook' && filter.id === n.id ? 'active' : ''
              }`}
              onClick={() => setFilter({ kind: 'notebook', id: n.id })}
            >
              <span className="notebook-name">{n.name}</span>
              <span className="notebook-count">{n.noteCount}</span>
              <span
                className="notebook-actions"
                onClick={(e) => {
                  e.stopPropagation();
                  void rename(n.id, n.name);
                }}
              >
                改名
              </span>
              <span
                className="notebook-actions danger"
                onClick={(e) => {
                  e.stopPropagation();
                  void removeNotebook(n.id, n.name);
                }}
              >
                删
              </span>
            </div>
          ))}
          <button className="notebook-add" onClick={() => void newNotebook()}>
            + 新建笔记本
          </button>
        </aside>

        <section className="notes-main">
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
                rows={20}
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
                  <button
                    className="primary"
                    onClick={() => void save()}
                    disabled={saving || uploading}
                  >
                    {saving ? '保存中…' : '保存笔记'}
                  </button>
                </div>
              </div>
            </div>
          )}

          {notes.length === 0 && editing === null && (
            <p className="muted">
              {filter.kind === 'all'
                ? '还没有笔记。点「+ 写笔记」自己写，或在学习时采用 Agent 的草稿。'
                : '这个笔记本还是空的。'}
            </p>
          )}

          <ul className="list">
            {notes.map((n) => (
              <li key={n.id} className="note-item">
                <div className="note-head" onClick={() => setOpen(open === n.id ? null : n.id)}>
                  <strong>{n.title}</strong>
                  <span
                    className={`badge ${
                      n.status === 'draft' ? 'status-queued' : 'status-confirmed'
                    }`}
                  >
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
                        onClick={() =>
                          setEditing({
                            id: n.id,
                            title: n.title,
                            body: n.body,
                            notebookId: n.notebookId ?? null,
                          })
                        }
                      >
                        编辑
                      </button>
                      <select
                        className="note-move"
                        value={n.notebookId ?? ''}
                        onChange={(e) =>
                          void moveTo(n.id, e.target.value === '' ? null : e.target.value)
                        }
                      >
                        <option value="">未分类</option>
                        {notebooks.map((nb) => (
                          <option key={nb.id} value={nb.id}>
                            {nb.name}
                          </option>
                        ))}
                      </select>
                    </div>
                  </div>
                )}
              </li>
            ))}
          </ul>
        </section>
      </div>
    </main>
  );
}
