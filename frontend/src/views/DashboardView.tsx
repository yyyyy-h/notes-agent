import { useEffect, useState } from 'react';
import {
  createTerm,
  enqueueTerm,
  listTerms,
  startSession,
  type Term,
} from '../api/client';

/** 术语台：查看/创建术语、入队、开始一次学习。 */
export default function DashboardView({
  onStartSession,
}: {
  onStartSession: (sessionId: string) => void;
}) {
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
      <h1>术语台</h1>
      <p className="hint">
        先建术语 → 入队 → 开始学习。学习过程中：讲解（可引入新词）→ 复述 → 判定 → 你确认。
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
        <h2>我的术语（{terms.length}）</h2>
        {terms.length === 0 && <p className="muted">还没有术语。先建一个。</p>}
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
                  <button
                    disabled={busy}
                    onClick={() =>
                      run(async () => {
                        const session = await startSession(term.id);
                        onStartSession(session.sessionId);
                      })
                    }
                  >
                    开始学习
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
