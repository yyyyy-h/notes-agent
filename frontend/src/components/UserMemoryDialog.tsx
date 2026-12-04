import { useEffect, useRef, useState } from 'react';
import {
  getUserMemory, listNotebooks, listNotes, removeUserMemory, saveUserMemory, setPersonalNotebook,
  type MemoryInput, type MemoryKind, type Notebook, type NoteItem, type UserMemorySettings,
} from '../api/client';

const kinds: Record<MemoryKind, string> = {
  preference: '偏好', constraint: '现实约束', interest: '兴趣爱好', tendency: '性格与行为倾向', recent: '近期状态',
};

function blankMemory(): MemoryInput {
  const date = new Date();
  const observedOn = [date.getFullYear(), date.getMonth() + 1, date.getDate()]
    .map((part) => String(part).padStart(2, '0')).join('-');
  return { kind: 'interest', content: '', observedOn, sourceNoteId: null };
}

export default function UserMemoryDialog({ onClose, onOpenNote, onOpenConversation }: {
  onClose: () => void;
  onOpenNote: (id: string) => void;
  onOpenConversation: (id: string) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [settings, setSettings] = useState<UserMemorySettings>();
  const [notebooks, setNotebooks] = useState<Notebook[]>([]);
  const [entries, setEntries] = useState<NoteItem[]>([]);
  const [notebook, setNotebook] = useState('');
  const [draft, setDraft] = useState<MemoryInput>();
  const [editing, setEditing] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    dialog.current?.showModal();
    let active = true;
    void Promise.all([getUserMemory(), listNotebooks()]).then(([memory, books]) => {
      if (active) {
        setSettings(memory);
        setNotebooks(books.items);
      }
    }, () => { if (active) setError('暂时无法读取 Agent 记忆。'); });
    return () => { active = false; };
  }, []);

  useEffect(() => {
    if (!notebook) return;
    let active = true;
    void listNotes(notebook === 'unfiled' ? { unfiled: true } : { notebookId: notebook }).then(({ items }) => {
      if (active) setEntries(items.filter((item) => item.status === 'active'));
    }, () => { if (active) setError('暂时无法读取该笔记本。'); });
    return () => { active = false; };
  }, [notebook]);

  async function mutate(action: () => Promise<UserMemorySettings>) {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      setSettings(await action());
      setDraft(undefined);
      setEditing(undefined);
      setNotebook('');
      setEntries([]);
    } catch {
      setError('保存失败，请重试。');
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog ref={dialog} className="learning-preferences-dialog user-memory-dialog"
      aria-labelledby="user-memory-title" onClose={onClose}>
      <header className="user-memory-heading">
        <h2 id="user-memory-title">Agent 记忆</h2>
        <button type="button" className="ghost" onClick={onClose}>关闭</button>
      </header>
      {error && <p role="alert">{error}</p>}
      {settings && (
        <>
          <section>
            <h3>可作上下文的笔记本</h3>
            <p>在理解你的意图、讲解或规划时，Agent 可以按需回看这些笔记。</p>
            {notebooks.length === 0 && <p>还没有笔记本。</p>}
            <div className="user-memory-notebooks">
              {notebooks.map((book) => (
                <label key={book.id}>
                  <input type="checkbox" checked={settings.notebookIds.includes(book.id)} disabled={busy || !!draft}
                    onChange={(event) => {
                      const enabled = event.target.checked;
                      void mutate(() => setPersonalNotebook(book.id, enabled));
                    }} />
                  {book.name}
                </label>
              ))}
            </div>
          </section>
          <section>
            <div className="user-memory-heading">
              <h3>跨对话记忆</h3>
              <button type="button" className="ghost" disabled={busy || !!draft}
                onClick={() => setDraft(blankMemory())}>添加记忆</button>
            </div>
            {!draft && settings.entries.length === 0 && <p>还没有记忆条目。</p>}
            {draft && (
              <form className="user-memory-form" onSubmit={(event) => {
                event.preventDefault();
                if (draft.content.trim()) void mutate(() => saveUserMemory(draft, editing));
              }}>
                <label>类型
                  <select value={draft.kind} onChange={(event) =>
                    setDraft({ ...draft, kind: event.target.value as MemoryKind })}>
                    {Object.entries(kinds).map(([kind, label]) => <option key={kind} value={kind}>{label}</option>)}
                  </select>
                </label>
                <label>内容
                  <textarea required rows={3} maxLength={500} value={draft.content}
                    onChange={(event) => setDraft({ ...draft, content: event.target.value })} />
                </label>
                <label>记录日期
                  <input type="date" required value={draft.observedOn}
                    onChange={(event) => setDraft({ ...draft, observedOn: event.target.value })} />
                </label>
                {(
                  <>
                    <label>来源笔记本
                      <select value={notebook} onChange={(event) => {
                        setEntries([]);
                        setNotebook(event.target.value);
                        setDraft({ ...draft, sourceNoteId: null });
                      }}>
                        <option value="">可选</option>
                        <option value="unfiled">未分类</option>
                        {notebooks.map((book) => (
                          <option key={book.id} value={book.id}>{book.name}</option>
                        ))}
                      </select>
                    </label>
                    {notebook && (
                      <label>来源笔记
                        <select value={draft.sourceNoteId ?? ''} onChange={(event) =>
                          setDraft({ ...draft, sourceNoteId: event.target.value || null })}>
                          <option value="">可选</option>
                          {entries.filter((note) =>
                            note.personalContext ?? settings.notebookIds.includes(notebook)).map((note) => (
                            <option key={note.id} value={note.id}>{note.title}</option>
                          ))}
                        </select>
                      </label>
                    )}
                  </>
                )}
                {draft.sourceNoteId && !notebook && (
                  <button type="button" className="ghost" onClick={() =>
                    setDraft({ ...draft, sourceNoteId: null })}>取消关联来源</button>
                )}
                <div className="learning-preferences-actions">
                  <button type="button" className="ghost" disabled={busy} onClick={() => {
                    setDraft(undefined); setEditing(undefined); setNotebook(''); setEntries([]);
                  }}>取消</button>
                  <button type="submit" disabled={busy || !draft.content.trim()}>保存记忆</button>
                </div>
              </form>
            )}
            {settings.entries.map((entry) => (
              <article className="user-memory-entry" key={entry.id}>
                <small>{kinds[entry.kind]} · {entry.observedOn}{entry.state === 'candidate' ? ' · 待确认' : ''}</small>
                <p>{entry.content}</p>
                {entry.evidence && <blockquote>{entry.evidence}</blockquote>}
                <div className="user-memory-actions">
                  {entry.sourceNoteId && <button type="button" className="ghost"
                    onClick={() => onOpenNote(entry.sourceNoteId!)}>{entry.sourceNoteTitle ?? '来源笔记'}</button>}
                  {entry.conversationId && <button type="button" className="ghost"
                    onClick={() => onOpenConversation(entry.conversationId!)}>来源对话</button>}
                  <button type="button" className="ghost" disabled={busy || !!draft}
                    onClick={() => { setEditing(entry.id); setDraft(entry); }}>
                    {entry.state === 'candidate' ? '查看并确认' : '编辑'}
                  </button>
                  <button type="button" className="ghost" disabled={busy || !!draft}
                    onClick={() => void mutate(() => removeUserMemory(entry.id))}>移除</button>
                </div>
              </article>
            ))}
          </section>
        </>
      )}
    </dialog>
  );
}
