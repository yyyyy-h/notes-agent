import { useEffect, useState } from 'react';
import {
  createNote,
  createNotebook,
  deleteNotebook,
  listNotebooks,
  listNotes,
  moveNote,
  renameNotebook,
  searchNotes,
  updateNote,
  uploadNoteImage,
  type Notebook,
  type NoteItem,
} from '../api/client';
import RichEditor from '../components/RichEditor';
import { toEditorHtml } from '../lib/markdownToHtml';

/** 当前选中的"柜子"：全部 / 未分类 / 某个笔记本。 */
type Filter = { kind: 'all' } | { kind: 'unfiled' } | { kind: 'notebook'; id: string };

/** 把富文本正文压成一行摘要（列表里显示）。 */
function snippet(body: string, limit = 80): string {
  const text = body
    .replace(/<[^>]*>/g, ' ')
    .replace(/[#*`>|-]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  return text.length <= limit ? text : `${text.slice(0, limit)}…`;
}

/**
 * 笔记库：三栏（笔记本 / 笔记列表 / 正文或编辑器）。
 *
 * 布局参照 NoteFlow：左边选柜子，中间是带摘要的列表，右边是正文。
 * 这样"找笔记"和"读笔记"在同一屏完成，不用来回展开折叠。
 */
export default function NotesView({ onBack }: { onBack: () => void }) {
  const [notebooks, setNotebooks] = useState<Notebook[]>([]);
  const [unfiledCount, setUnfiledCount] = useState(0);
  const [notes, setNotes] = useState<NoteItem[]>([]);
  const [filter, setFilter] = useState<Filter>({ kind: 'all' });
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [query, setQuery] = useState('');
  const [results, setResults] = useState<
    { id: string; title: string; snippet: string; score: number }[]
  >([]);
  const [searching, setSearching] = useState(false);

  const [editing, setEditing] = useState<{
    id: string | null;
    title: string;
    body: string;
    bodyFormat: 'markdown' | 'html';
    notebookId: string | null;
  } | null>(null);
  const [saving, setSaving] = useState(false);
  const [uploading, setUploading] = useState(false);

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
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [filter]);

  // 语义搜索（和 RAG 用同一套向量）
  useEffect(() => {
    if (query.trim() === '') {
      setResults([]);
      return;
    }
    setSearching(true);
    const timer = window.setTimeout(() => {
      void (async () => {
        try {
          setResults((await searchNotes(query.trim(), 8)).items);
        } catch (cause) {
          setError(cause instanceof Error ? cause.message : String(cause));
        } finally {
          setSearching(false);
        }
      })();
    }, 300);
    return () => window.clearTimeout(timer);
  }, [query]);

  const selected = notes.find((n) => n.id === selectedId) ?? null;
  const total = notebooks.reduce((sum, n) => sum + n.noteCount, 0) + unfiledCount;

  function startNew() {
    setEditing({
      id: null,
      title: '',
      body: '',
      bodyFormat: 'html',
      notebookId: filter.kind === 'notebook' ? filter.id : null,
    });
  }

  function startEdit(note: NoteItem) {
    setEditing({
      id: note.id,
      title: note.title,
      body: toEditorHtml(note.body, note.bodyFormat),
      bodyFormat: 'html',
      notebookId: note.notebookId ?? null,
    });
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
      const saved =
        editing.id === null
          ? await createNote(
              editing.title.trim(), editing.body, editing.notebookId, editing.bodyFormat)
          : await updateNote(editing.id, editing.title.trim(), editing.body, editing.bodyFormat);
      setEditing(null);
      setSelectedId(saved.id);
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

  const listRows =
    query.trim() === ''
      ? notes
      : results.map((r) => ({
          id: r.id,
          title: r.title,
          body: r.snippet,
          bodyFormat: 'markdown' as const,
          status: 'active' as const,
          source: 'user' as const,
          termId: null,
          notebookId: null,
          createdAt: '',
          updatedAt: '',
        }));

  return (
    <main className="app wide notes-page">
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

      <div className="notes-3col">
        {/* ① 笔记本 */}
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

        {/* ② 列表 + 搜索 */}
        <section className="note-list-pane">
          <input
            className="note-search-input"
            placeholder="搜自己的笔记（语义搜索）…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
          {searching && <p className="muted">搜索中…</p>}
          {query.trim() !== '' && !searching && results.length === 0 && (
            <p className="muted">没有相关笔记</p>
          )}

          <ul className="note-rows">
            {listRows.map((n) => (
              <li
                key={n.id}
                className={`note-row ${selectedId === n.id ? 'active' : ''}`}
                onClick={() => {
                  setSelectedId(n.id);
                  setEditing(null);
                }}
              >
                <div className="note-row-title">{n.title}</div>
                <div className="note-row-snippet">{snippet(n.body)}</div>
                <div className="note-row-meta">
                  <span className={`badge ${n.source === 'agent' ? 'status-confirmed' : ''}`}>
                    {n.source === 'agent' ? 'Agent' : '手写'}
                  </span>
                  {n.updatedAt !== '' && <span>{n.updatedAt.slice(0, 10)}</span>}
                </div>
              </li>
            ))}
          </ul>
          {query.trim() === '' && notes.length === 0 && (
            <p className="muted">
              {filter.kind === 'all' ? '还没有笔记，点「+ 写笔记」开始。' : '这个笔记本还是空的。'}
            </p>
          )}
        </section>

        {/* ③ 正文 / 编辑器 */}
        <section className="note-content-pane">
          {editing !== null ? (
            <>
              <input
                className="note-title-input"
                placeholder="标题"
                value={editing.title}
                onChange={(e) => setEditing({ ...editing, title: e.target.value })}
              />
              <RichEditor
                value={editing.body}
                onChange={(html) => setEditing({ ...editing, body: html })}
                placeholder="开始写…（可以直接 Ctrl+V 粘贴截图）"
                onUploadImage={async (file) => {
                  setUploading(true);
                  try {
                    return (await uploadNoteImage(file)).url;
                  } catch (cause) {
                    setError(cause instanceof Error ? cause.message : String(cause));
                    return null;
                  } finally {
                    setUploading(false);
                  }
                }}
              />
              <div className="row space-between">
                <span className="muted">
                  {uploading ? '图片上传中…' : '粘贴截图会自动上传'}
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
            </>
          ) : selected !== null ? (
            <>
              <div className="row space-between note-content-head">
                <h2>{selected.title}</h2>
                <div className="row" style={{ gap: 8 }}>
                  <select
                    className="note-move"
                    value={selected.notebookId ?? ''}
                    onChange={(e) =>
                      void moveTo(selected.id, e.target.value === '' ? null : e.target.value)
                    }
                  >
                    <option value="">未分类</option>
                    {notebooks.map((nb) => (
                      <option key={nb.id} value={nb.id}>
                        {nb.name}
                      </option>
                    ))}
                  </select>
                  <button className="ghost" onClick={() => startEdit(selected)}>
                    编辑
                  </button>
                </div>
              </div>
              <p className="muted" style={{ marginTop: 0 }}>
                {selected.source === 'agent' ? 'Agent 生成' : '手写'} ·{' '}
                {new Date(selected.updatedAt).toLocaleString()}
              </p>
              <RichEditor
                value={
                  selected.bodyFormat === 'html'
                    ? selected.body
                    : toEditorHtml(selected.body, selected.bodyFormat)
                }
                editable={false}
              />
            </>
          ) : (
            <div className="note-empty">
              <div className="note-empty-icon">📄</div>
              <p>选择一篇笔记</p>
              <p className="muted">从中间列表点一篇，或者新建一篇。</p>
              <button className="primary" onClick={startNew}>
                + 新建笔记
              </button>
            </div>
          )}
        </section>
      </div>
    </main>
  );
}
