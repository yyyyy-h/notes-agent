import { useEffect, useState } from 'react';
import { listNotes, type NoteItem } from '../api/client';
import Markdown from '../components/Markdown';

/** 笔记库：所有已采用的笔记（Agent 草稿要你点「采用」才会出现在这里）。 */
export default function NotesView({ onBack }: { onBack: () => void }) {
  const [notes, setNotes] = useState<NoteItem[]>([]);
  const [open, setOpen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    void (async () => {
      try {
        const result = await listNotes();
        setNotes(result.items);
      } catch (cause) {
        setError(cause instanceof Error ? cause.message : String(cause));
      }
    })();
  }, []);

  return (
    <main className="app">
      <div className="row space-between" style={{ marginBottom: 18 }}>
        <div>
          <div className="eyebrow">知识库</div>
          <h1>笔记（{notes.length}）</h1>
        </div>
        <button className="ghost" onClick={onBack}>
          回到对话
        </button>
      </div>

      {error !== null && <p className="error" role="alert">{error}</p>}

      {notes.length === 0 && (
        <p className="muted">
          还没有笔记。学习时 Agent 会生成草稿，点「采用」后会存入这里。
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
                {n.source === 'agent' ? 'Agent 生成' : '手动'} ·{' '}
                {new Date(n.updatedAt).toLocaleString()}
              </span>
              <span className="note-toggle">{open === n.id ? '收起' : '展开'}</span>
            </div>
            {open === n.id && (
              <div className="note-body">
                <Markdown text={n.body} />
              </div>
            )}
          </li>
        ))}
      </ul>
    </main>
  );
}
