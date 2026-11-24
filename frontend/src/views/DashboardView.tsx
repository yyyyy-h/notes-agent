import { useEffect, useState } from 'react';
import { addAlias, createTerm, listTerms, type Term } from '../api/client';

/** 术语库：管理术语（建、查状态、入队）。学习入口在聊天里。 */
export default function DashboardView({ onBack }: { onBack: () => void }) {
  const [terms, setTerms] = useState<Term[]>([]);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [aliasFor, setAliasFor] = useState<string | null>(null);
  const [aliasText, setAliasText] = useState('');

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
        这里只管理术语。入队是**自动**的：Agent 在讲解里引入的新词会自动进入待解释队列，不需要手动点。学习请回到对话里说「我想学 XXX」。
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
                  <button
                    className="chip"
                    disabled={busy}
                    onClick={() => {
                      setAliasFor(term.id);
                      setAliasText('');
                    }}
                  >
                    别名
                  </button>
                </div>

                {aliasFor === term.id && (
                  <div className="alias-row">
                    <input
                      value={aliasText}
                      placeholder="例如 idempotency"
                      onChange={(e) => setAliasText(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' && aliasText.trim() !== '') {
                          void run(async () => {
                            await addAlias(term.id, aliasText.trim());
                            setAliasFor(null);
                            setAliasText('');
                          });
                        }
                      }}
                    />
                    <button
                      className="primary"
                      disabled={busy || aliasText.trim() === ''}
                      onClick={() =>
                        run(async () => {
                          await addAlias(term.id, aliasText.trim());
                          setAliasFor(null);
                          setAliasText('');
                        })
                      }
                    >
                      登记
                    </button>
                    <button className="ghost" disabled={busy} onClick={() => setAliasFor(null)}>
                      取消
                    </button>
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      </section>
    </main>
  );
}
