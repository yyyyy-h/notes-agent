import { useCallback, useEffect, useRef, useState } from 'react';
import {
  confirmMastery,
  createTerm,
  enqueueTerm,
  getSession,
  getTerm,
  lookupTerm,
  nextStep,
  restate,
  retryBlocked,
  startSession,
  teachStream,
  type Session,
  type Term,
} from '../api/client';

type Role = 'agent' | 'user' | 'system';

type Msg = {
  id: number;
  role: Role;
  text: string;
  meta?: string;
  tone?: 'ok' | 'warn';
  streaming?: boolean;
};

const RECITATION_KEY = 'notes-agent.lastRecitation';

/**
 * 聊天式学习界面。
 *
 * <p>形态说明：**聊天框是外壳，硬规则仍在内核**。
 * 你发的每一条消息，系统按"当前学习状态"解释它的含义（讲解 / 复述 / 确认 / 下一步），
 * 服务端依然独立校验预算、未定义词、强制停滞——聊天不会让规则失效。
 */
export default function ChatView({ onOpenTerms }: { onOpenTerms: () => void }) {
  const [msgs, setMsgs] = useState<Msg[]>([]);
  const [input, setInput] = useState('');
  const [session, setSession] = useState<Session | null>(null);
  const [term, setTerm] = useState<Term | null>(null);
  const [recitationId, setRecitationId] = useState<string | null>(
    sessionStorage.getItem(RECITATION_KEY),
  );
  const [busy, setBusy] = useState(false);
  const [finished, setFinished] = useState(false);
  const seq = useRef(0);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  const say = useCallback((role: Role, text: string, meta?: string, tone?: 'ok' | 'warn') => {
    // id 必须在**进更新函数之前**算好：React 会批量执行更新函数，
    // 若在函数体里自增，两次更新会拿到同一个 id，导致 key 冲突与误改旧消息。
    const id = seq.current + 1;
    seq.current = id;
    setMsgs((prev) => [...prev, { id, role, text, meta, tone }]);
  }, []);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: 'end', behavior: 'smooth' });
  }, [msgs]);

  const refresh = useCallback(async (sessionId: string) => {
    const s = await getSession(sessionId);
    setSession(s);
    const t = s.currentTermId !== undefined ? await getTerm(s.currentTermId) : null;
    setTerm(t);
    return { s, t };
  }, []);

  const status = session?.currentTermStatus ?? term?.status ?? 'idle';

  /**
   * 让 Agent 讲解（流式）。
   *
   * 流给用户看的是**草稿**：校验通过才转正（去掉 streaming 标记），
   * 被内核拒绝则整条草稿丢弃并说明原因——不能让用户以为非法讲解已经成立。
   */
  async function doTeach(termId: string) {
    const draftId = seq.current + 1;
    seq.current = draftId;
    setMsgs((prev) => [...prev, { id: draftId, role: 'agent', text: '', streaming: true }]);

    let acc = '';
    let settled = false;

    await teachStream(termId, {
      onDelta: (delta) => {
        acc += delta;
        setMsgs((prev) => prev.map((m) => (m.id === draftId ? { ...m, text: acc } : m)));
      },
      onDone: (result) => {
        settled = true;
        setMsgs((prev) =>
          prev.map((m) =>
            m.id === draftId
              ? {
                  ...m,
                  text: result.explanation,
                  streaming: false,
                  meta:
                    result.newTerms.length > 0
                      ? `本段引入新术语：${result.newTerms.join('、')}（已入队）`
                      : undefined,
                }
              : m,
          ),
        );
      },
      onError: (code, message) => {
        settled = true;
        setMsgs((prev) => prev.filter((m) => m.id !== draftId));
        say('system', `Agent 讲解被内核拦下了（${code}）：${message}`, undefined, 'warn');
      },
    });

    if (!settled) {
      setMsgs((prev) => prev.filter((m) => m.id !== draftId));
      say('system', '讲解流意外中断，请重试。', undefined, 'warn');
    }
  }

  /**
   * 进入当前节点的正确入口：根据节点状态决定"要不要让 Agent 讲"。
   * 已讲过（explained）的节点再调 teach 会撞状态机，这里必须先分流。
   */
  async function enterCurrent(sessionId: string) {
    const { s } = await refresh(sessionId);
    const currentId = s.currentTermId;
    if (currentId === undefined) {
      setFinished(true);
      say('system', '这个目标的全部前置都已确认，学习完成。', undefined, 'ok');
      return;
    }
    if (s.currentTermStatus === 'unknown') {
      await enqueueTerm(currentId);
    }
    const statusNow = (await refresh(sessionId)).s.currentTermStatus ?? 'queued';

    if (statusNow === 'queued') {
      await doTeach(currentId);
      await refresh(sessionId);
    } else if (statusNow === 'explained') {
      say('system', '这个节点上次已经讲过（历史未保留），直接复述即可。', undefined, 'warn');
    } else if (statusNow === 'judging') {
      say('system', '上次复述已通过判定，回一句「会了」即可确认。', undefined, 'warn');
    } else if (statusNow === 'confirmed') {
      say('system', '这个节点已掌握，回一句「下一个」继续。');
    }
  }

  /** 空闲态：把一句话变成"开始学这个知识点"。 */
  async function beginLearning(rawText: string) {
    const name = rawText
      .replace(/^(我想学|我想了解|帮我讲|讲讲|学一下|学习|learn)\s*/i, '')
      .trim();
    if (name === '') {
      say('system', '告诉我你想学什么，比如「我想学幂等」。');
      return;
    }

    let target = await lookupTerm(name);
    if (target === null) {
      target = await createTerm(name);
      say('system', `已创建术语「${name}」。`);
    }
    const started = await startSession(target.id);
    say('system', `开始学习「${name}」。`);
    await enterCurrent(started.sessionId);
  }

  async function send() {
    const text = input.trim();
    if (text === '' || busy) {
      return;
    }
    setInput('');
    say('user', text);
    setBusy(true);
    try {
      if (finished || session === null) {
        await beginLearning(text);
      } else if (status === 'queued') {
        const currentId = session.currentTermId;
        if (currentId !== undefined) {
          await doTeach(currentId);
          await refresh(session.sessionId);
        }
      } else if (status === 'explained') {
        const currentId = session.currentTermId as string;
        const result = await restate(currentId, text, `${currentId}-${Date.now()}`);
        if (result.recitationId !== undefined) {
          setRecitationId(result.recitationId);
          sessionStorage.setItem(RECITATION_KEY, result.recitationId);
        }
        if (result.status === 'judging') {
          say('system', '判定通过。你觉得讲清楚了，就回一句「会了」确认掌握。', undefined, 'ok');
        } else if (result.status === 'blocked') {
          say('system', '判定服务不可用，已阻塞（不会假装通过）。', undefined, 'warn');
        } else {
          const missing = result.missingElements?.join('、') ?? '';
          say('system', `没讲到位${missing === '' ? '' : `：缺 ${missing}`}。只指出缺什么，不补新内容——再试一次。`, undefined, 'warn');
        }
        await refresh(session.sessionId);
      } else if (status === 'judging') {
        if (recitationId === null) {
          say('system', '找不到这次复述的记录（刷新导致），请重新开一次这个术语的学习。', undefined, 'warn');
        } else {
          await confirmMastery(session.currentTermId as string, recitationId);
          setRecitationId(null);
          sessionStorage.removeItem(RECITATION_KEY);
          say('system', '已确认掌握（有复述与判定证据）。', undefined, 'ok');
          await refresh(session.sessionId);
        }
      } else if (status === 'confirmed') {
        const result = await nextStep(session.sessionId);
        if (result.completed) {
          setFinished(true);
          say('system', '这个目标的全部前置都已确认，学习完成。', undefined, 'ok');
        } else {
          await enterCurrent(session.sessionId);
        }
      } else if (status === 'blocked') {
        await retryBlocked(session.currentTermId as string);
        say('system', '已回到待复述，可以再试一次。');
        await refresh(session.sessionId);
      }
    } catch (cause) {
      say('system', `出错了：${cause instanceof Error ? cause.message : String(cause)}`, undefined, 'warn');
    } finally {
      setBusy(false);
    }
  }

  const placeholder =
    finished || session === null
      ? '输入你想学的知识点，例如「我想学幂等」'
      : status === 'explained'
        ? '用自己的话复述一遍（不要求背诵）'
        : status === 'judging'
          ? '输入「会了」确认掌握'
          : status === 'confirmed'
            ? '输入「下一个」继续'
            : status === 'blocked'
              ? '输入任意内容重试判定'
              : '输入「讲」让 Agent 开始讲解';

  return (
    <div className="chat-page">
      <header className="chat-header">
        <div>
          <div className="eyebrow">概念学习</div>
          <div className="chat-title">
            {term !== null
              ? term.names.find((n) => n.kind === 'canonical')?.display
              : '开始一个知识点'}
            {term !== null && <span className={`badge status-${status}`}>{status}</span>}
          </div>
        </div>
        <button className="ghost" onClick={onOpenTerms}>
          术语库
        </button>
      </header>

      <div className="chat-scroll">
        {msgs.length === 0 && (
          <div className="chat-intro">
            <h2>你想学点什么？</h2>
            <p>直接说一个概念。Agent 会先讲解，然后请你复述——复述通过并确认后，才算学会。</p>
            <div className="chips">
              {['我想学幂等', '我想学背压', '我想学一致性与可用性'].map((s) => (
                <button key={s} className="chip" onClick={() => setInput(s)}>
                  {s}
                </button>
              ))}
            </div>
          </div>
        )}

        {msgs.map((m) => (
          <div key={m.id} className={`msg msg-${m.role}`}>
            {m.role !== 'system' && (
              <div className="avatar">{m.role === 'agent' ? 'A' : '你'}</div>
            )}
            <div className={`msg-body ${m.tone !== undefined ? `tone-${m.tone}` : ''}`}>
              {m.role === 'system' ? <div className="msg-system">{m.text}</div> : m.text}
              {m.streaming === true && <span className="caret" />}
              {m.meta !== undefined && <div className="msg-meta">{m.meta}</div>}
            </div>
          </div>
        ))}
        {busy && (
          <div className="msg msg-agent">
            <div className="avatar">A</div>
            <div className="msg-body typing">
              <span></span><span></span><span></span>
            </div>
          </div>
        )}
        <div ref={bottomRef} />
      </div>

      <div className="chat-input">
        <textarea
          rows={2}
          value={input}
          placeholder={placeholder}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey) {
              e.preventDefault();
              void send();
            }
          }}
        />
        <button className="primary" disabled={busy || input.trim() === ''} onClick={() => void send()}>
          发送
        </button>
      </div>
    </div>
  );
}
