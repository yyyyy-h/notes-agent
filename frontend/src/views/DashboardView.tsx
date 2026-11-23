import { useEffect, useState } from 'react';
import { createTerm, enqueueTerm, listTerms, type Term } from '../api/client';

/** 术语库：管理术语（建、查状态、入队）。学习入口在聊天里。 */
export default function DashboardView({ onBack }: { onBack: () => void }) {
  const [terms, setTerms] = useState<Term[]>([]);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function refresh() {
    try {
      const result = await listTerms();
      setTerms(result.items);
      setError(null);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }

  useEffect(() => {
    void refresh();
  }, []);

  async function run(action: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await action();
      await refresh();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="app">
      <div className="row space-between" style={{ marginBottom: 18 }}>
        <div>
          <div className="eyebrow">管理</div>
          <h1>术语库</h1>
        </div>
        <button className="ghost" onClick={onBack}>
          回到对话
        </button>
      </div>

      <p className="hint">
        这里只管理术语。学习请回到对话里说一句「我想学 XXX」，Agent 会开始讲解。
      </p>

      <section className="card">
        <h2>新建术语</h2>
        <div className="row">
          <input
            placeholder="术语名，例如 幂等"
            value={name}
            onChange={(e) => setName(e.target.value)}
          />
          <button
            className="primary"
            disabled={busy || name.trim() === ''}
            onClick={() =>
              run(async () => {
                await createTerm(name.trim());
                setName('');
              })
            }
          >
            创建
          </button>
        </div>
      </section>

      {error !== null && (
        <p className="error" role="alert">
          {error}
        </p>
      )}

      <section className="card">
        <h2>全部术语（{terms.length}）</h2>
        {terms.length === 0 && <p className="muted">还没有术语。先建一个，或者直接在对话里说你想学什么。</p>}
        <ul className="list">
          {terms.map((term) => {
            const canonical =
              term.names.find((n) => n.kind === 'canonical')?.display ?? term.id;
            return (
              <li key={term.id}>
                <div className="term-main">
                  <strong>{canonical}</strong>
                  <span className={`badge status-${term.status}`}>{term.status}</span>
                </div>
                <div className="term-actions">
                  <button
                    disabled={busy || term.status !== 'unknown'}
                    onClick={() => run(async () => enqueueTerm(term.id))}
                  >
                    入队
                  </button>
                </div>
              </li>
            );
          })}
        </ul>
      </section>
    </main>
  );
}
