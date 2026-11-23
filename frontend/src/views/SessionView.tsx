import { useCallback, useEffect, useRef, useState } from 'react';
import {
  confirmMastery,
  enqueueTerm,
  getSession,
  getTerm,
  nextStep,
  restate,
  retryBlocked,
  teach,
  type Session,
  type StudyResult,
  type Term,
} from '../api/client';

type Message =
  | { kind: 'agent'; text: string; newTerms?: string[] }
  | { kind: 'user'; text: string }
  | { kind: 'system'; text: string; tone?: 'ok' | 'warn' | 'muted' };

/**
 * 学习会话——**Agent 讲，你复述**。
 *
 * 界面严格跟着状态走：没到某一步就不显示那一步的入口。
 * 注意：这是体验层的引导，不是安全边界——服务端仍会独立拒绝越权调用。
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
  const [messages, setMessages] = useState<Message[]>([]);
  const [restatement, setRestatement] = useState('');
  const [lastResult, setLastResult] = useState<StudyResult | null>(null);
  const [completed, setCompleted] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  const load = useCallback(async () => {
    const s = await getSession(sessionId);
    setSession(s);
    setTerm(s.currentTermId !== undefined ? await getTerm(s.currentTermId) : null);
    return s;
  }, [sessionId]);

  useEffect(() => {
    void load().catch((cause) =>
      setError(cause instanceof Error ? cause.message : String(cause)),
    );
  }, [load]);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: 'end' });
  }, [messages]);

  const display = term?.names.find((n) => n.kind === 'canonical')?.display ?? '(未知术语)';
  const status = session?.currentTermStatus ?? term?.status ?? 'unknown';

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

  function say(message: Message) {
    setMessages((prev) => [...prev, message]);
  }

  return (
    <main className="app">
      <header className="session-header">
        <div>
          <div className="eyebrow">学习中</div>
          <h1 className="session-title">
            {display} <span className={`badge status-${status}`}>{status}</span>
          </h1>
        </div>
        <button className="ghost" onClick={onExit}>
          返回
        </button>
      </header>

      <section className="chat">
        {messages.length === 0 && (
          <p className="chat-empty">
            这里会显示 Agent 的讲解和你的复述。
          </p>
        )}
        {messages.map((m, i) => (
          <div key={i} className={`bubble bubble-${m.kind === 'system' ? 'system' : m.kind}`}>
            {m.kind === 'agent' && <span className="who">Agent</span>}
            {m.kind === 'user' && <span className="who">你</span>}
            <div className="bubble-text">{m.text}</div>
            {m.kind === 'agent' && m.newTerms !== undefined && m.newTerms.length > 0 && (
              <div className="bubble-meta">
                本段引入新术语：{m.newTerms.join('、')}（已自动入队）
              </div>
            )}
            {m.kind === 'system' && m.tone === 'warn' && <></>}
          </div>
        ))}
        <div ref={bottomRef} />
      </section>

      <section className="composer">
        {status === 'unknown' && (
          <div className="action-row">
            <p className="muted">这个术语还没入队。规则 3：先入队，再由 Agent 解释。</p>
            <button
              disabled={busy}
              onClick={() =>
                run(async () => {
                  if (term !== null) {
                    await enqueueTerm(term.id);
                    say({ kind: 'system', text: '已入队。现在可以让 Agent 讲解。', tone: 'muted' });
                  }
                })
              }
            >
              入队
            </button>
          </div>
        )}

        {status === 'queued' && (
          <button
            className="primary big"
            disabled={busy || term === null}
            onClick={() =>
              run(async () => {
                if (term === null) {
                  return;
                }
                const result = await teach(term.id);
                say({
                  kind: 'agent',
                  text: result.explanation,
                  newTerms: result.newTerms,
                });
              })
            }
          >
            {busy ? 'Agent 正在讲解…' : '让 Agent 讲解'}
          </button>
        )}

        {status === 'explained' && (
          <div className="restate-box">
            <label>
              轮到你了：用自己的话复述一遍（判卷看是否讲对，不要求背诵）
              <textarea
                rows={4}
                value={restatement}
                onChange={(e) => setRestatement(e.target.value)}
                placeholder="例如：它解决……；前提是……；它和……是前提关系"
              />
            </label>
            <button
              className="primary"
              disabled={busy || restatement.trim() === '' || term === null}
              onClick={() =>
                run(async () => {
                  if (term === null) {
                    return;
                  }
                  const text = restatement.trim();
                  const result = await restate(term.id, text, `${term.id}-${Date.now()}`);
                  setLastResult(result);
                  say({ kind: 'user', text });
                  setRestatement('');
                  if (result.status === 'judging') {
                    say({ kind: 'system', text: '判定通过。还需要你亲自确认。', tone: 'ok' });
                  } else if (result.status === 'blocked') {
                    say({ kind: 'system', text: '判定服务不可用，已阻塞（不会假装通过）。', tone: 'warn' });
                  } else {
                    const missing = result.missingElements?.join('、') ?? '';
                    say({
                      kind: 'system',
                      text: `判定未通过${missing === '' ? '' : `：缺 ${missing}`}。只纠正，不补新内容。`,
                      tone: 'warn',
                    });
                  }
                })
              }
            >
              提交复述
            </button>
          </div>
        )}

        {status === 'judging' && (
          <button
            className="primary big"
            disabled={busy || term === null || lastResult?.recitationId === undefined}
            onClick={() =>
              run(async () => {
                if (term === null || lastResult?.recitationId === undefined) {
                  return;
                }
                await confirmMastery(term.id, lastResult.recitationId);
                say({ kind: 'system', text: '已确认掌握（有复述与判定证据）。', tone: 'ok' });
                setLastResult(null);
              })
            }
          >
            我确实会了
          </button>
        )}

        {status === 'blocked' && (
          <button
            className="primary"
            disabled={busy || term === null}
            onClick={() =>
              run(async () => {
                if (term !== null) {
                  await retryBlocked(term.id);
                  say({ kind: 'system', text: '已回到待复述，可以再试一次。', tone: 'muted' });
                }
              })
            }
          >
            重新尝试判定
          </button>
        )}

        {status === 'confirmed' && !completed && (
          <button
            className="primary big"
            disabled={busy}
            onClick={() =>
              run(async () => {
                const result = await nextStep(sessionId);
                if (result.completed) {
                  setCompleted(true);
                  say({ kind: 'system', text: '这个目标的全部前置都已确认，学习完成。', tone: 'ok' });
                } else {
                  say({ kind: 'system', text: '进入下一个节点。', tone: 'muted' });
                }
              })
            }
          >
            下一个
          </button>
        )}

        {completed && <p className="done-note">已完成。可以返回术语台选下一个目标。</p>}

        {lastResult?.missingElements !== undefined && lastResult.missingElements.length > 0 && (
          <p className="missing">
            判定反馈：缺 {lastResult.missingElements.join('、')}（只指出缺什么，不补充内容）
          </p>
        )}

        {error !== null && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
      </section>
    </main>
  );
}
