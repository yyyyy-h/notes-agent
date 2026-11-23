import { useCallback, useEffect, useState } from 'react';
import {
  confirmMastery,
  enqueueTerm,
  explain,
  getSession,
  getTerm,
  nextStep,
  restate,
  retryBlocked,
  type Session,
  type StudyResult,
  type Term,
} from '../api/client';

/**
 * 学习会话视图——产品的核心闭环。
 *
 * 界面严格跟着状态走：**当前术语没到某一步，就不显示那一步的入口**。
 * 这不是 UI 便利，而是把"强制停滞"如实体现在界面上（服务端仍然会独立拒绝越权调用）。
 */
export default function SessionView({
  sessionId,
  onExit,
}: {
  sessionId: string;
  onExit: () => void;
}) {
  const [session, setSession] = useState<Session | null>(null);
  const [term, setTerm] = useState<Term | null>(null);
  const [explanation, setExplanation] = useState('');
  const [newTerms, setNewTerms] = useState('');
  const [restatement, setRestatement] = useState('');
  const [result, setResult] = useState<StudyResult | null>(null);
  const [completed, setCompleted] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const s = await getSession(sessionId);
      setSession(s);
      if (s.currentTermId !== undefined) {
        setTerm(await getTerm(s.currentTermId));
      } else {
        setTerm(null);
      }
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    }
  }, [sessionId]);

  useEffect(() => {
    void load();
  }, [load]);

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await action();
      await load();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : String(cause));
    } finally {
      setBusy(false);
    }
  }

  const display = term?.names.find((n) => n.kind === 'canonical')?.display ?? '(未知术语)';
  const status = session?.currentTermStatus ?? term?.status ?? 'unknown';

  return (
    <main className="app">
      <div className="row space-between">
        <h1>学习中</h1>
        <button className="ghost" onClick={onExit}>
          返回术语台
        </button>
      </div>

      <section className="card">
        <h2>
          {display} <span className={`badge status-${status}`}>{status}</span>
        </h2>

        {status === 'unknown' && (
          <div>
            <p className="muted">这个术语还没入队。规则 3：新术语必须先入队、先解释。</p>
            <button
              disabled={busy}
              onClick={() =>
                term !== null && run(async () => {
                  await enqueueTerm(term.id);
                })
              }
            >
              入队
            </button>
          </div>
        )}

        {status === 'queued' && (
          <div className="stack">
            <label>
              讲解（可以引入新术语，但一段最多 2 个）
              <textarea
                rows={5}
                value={explanation}
                onChange={(e) => setExplanation(e.target.value)}
                placeholder="用最小的一段话讲清这个术语；需要引入新词时，在下面声明"
              />
            </label>
            <label>
              本段引入的新术语（逗号分隔，可留空）
              <input
                value={newTerms}
                onChange={(e) => setNewTerms(e.target.value)}
                placeholder="例如：幂等, 重试"
              />
            </label>
            <button
              disabled={busy || explanation.trim() === '' || term === null}
              onClick={() =>
                term !== null && run(async () => {
                  const names = newTerms
                    .split(/[,，]/)
                    .map((s) => s.trim())
                    .filter((s) => s !== '')
                    .map((n) => ({ name: n }));
                  await explain(term.id, explanation.trim(), names);
                  setExplanation('');
                  setNewTerms('');
                })
              }
            >
              提交讲解
            </button>
          </div>
        )}

        {status === 'explained' && (
          <div className="stack">
            <p className="muted">
              轮到你了：用自己的话复述一遍。判定只看是否讲对，不要求背诵。
            </p>
            <label>
              我的复述
              <textarea
                rows={5}
                value={restatement}
                onChange={(e) => setRestatement(e.target.value)}
              />
            </label>
            <button
              disabled={busy || restatement.trim() === '' || term === null}
              onClick={() =>
                term !== null && run(async () => {
                  const key = `${term.id}-${Date.now()}`;
                  const r = await restate(term.id, restatement.trim(), key);
                  setResult(r);
                  setRestatement('');
                })
              }
            >
              提交复述
            </button>
          </div>
        )}

        {status === 'judging' && (
          <div className="stack">
            <p className="ok">判定通过。但"掌握"需要你亲自确认（双条件）。</p>
            <button
              disabled={busy || result?.recitationId === undefined || term === null}
              onClick={() =>
                term !== null && result?.recitationId !== undefined &&
                run(async () => {
                  await confirmMastery(term.id, result.recitationId as string);
                  setResult(null);
                })
              }
            >
              我确实会了
            </button>
          </div>
        )}

        {status === 'blocked' && (
          <div className="stack">
            <p className="error">判定不可用，已按 fail-closed 阻塞——不会假装通过。</p>
            <button
              disabled={busy || term === null}
              onClick={() =>
                term !== null && run(async () => {
                  await retryBlocked(term.id);
                })
              }
            >
              重新尝试判定
            </button>
          </div>
        )}

        {status === 'confirmed' && (
          <div className="stack">
            <p className="ok">已掌握（有复述与判定证据）。</p>
            <button
              disabled={busy}
              onClick={() =>
                run(async () => {
                  const r = await nextStep(sessionId);
                  if (r.completed) {
                    setCompleted(true);
                  }
                })
              }
            >
              下一个
            </button>
          </div>
        )}
      </section>

      {result?.missingElements !== undefined && result.missingElements.length > 0 && (
        <section className="card warn">
          <h2>判定反馈（只指出缺什么）</h2>
          <ul className="list plain">
            {result.missingElements.map((m) => (
              <li key={m}>{m}</li>
            ))}
          </ul>
        </section>
      )}

      {completed && (
        <section className="card ok-card">
          <h2>这个目标学完了</h2>
          <p className="muted">所有前置节点都已确认。</p>
          <button onClick={onExit}>返回术语台</button>
        </section>
      )}

      {error !== null && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
    </main>
  );
}
