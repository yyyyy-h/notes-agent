import { useCallback, useEffect, useRef, useState } from 'react';
import {
  appendMessage,
  applyGoal,
  ask,
  adoptNote,
  createNoteDraft,
  createTerm,
  getConversation,
  getSimilar,
  lookupTerm,
  respondToDialogue,
  mergeTerm,
  listMessages,
  updatePlanState,
  confirmMastery,
  enqueueTerm,
  getSession,
  getTerm,
  nextStep,
  proposeGoal,
  restate,
  retryBlocked,
  selfConfirm,
  startSession,
  teachStream,
  readTeachingDiagram,
  type NoteReference,
  type NoteSource,
  type Plan,
  type Session,
  type SimilarTerm,
  type StoredMessage,
  type TeachingDiagram,
  type Term,
} from '../api/client';
import Markdown from '../components/Markdown';
import PlanGraph from '../components/PlanGraph';

type Msg =
  | { id: number; kind: 'agent'; text: string; meta?: string; references?: NoteReference[];
      diagram?: TeachingDiagram; lessonTermId?: string; revealedSteps?: number }
  | { id: number; kind: 'user'; text: string }
  | { id: number; kind: 'system'; text: string; tone?: 'ok' | 'warn'; pending?: boolean }
  | {
      id: number;
      kind: 'note';
      noteId: string;
      title: string;
      body: string;
      concepts: string[];
      relations: string[];
      state: 'pending' | 'adopted' | 'dismissed';
    }
  | {
      id: number;
      kind: 'audit';
      items: { name: string; why: string }[];
    }
  | {
      id: number;
      kind: 'suggest';
      items: { sourceId: string; sourceName: string; targetId: string; targetName: string; similarity: number }[];
      resolved: boolean;
    }
  | {
      id: number;
      kind: 'plan';
      goal: string;
      plan: Plan;
      state: 'pending' | 'done' | 'cancelled';
      messageId?: string;
    };

type Intent = 'new_goal' | 'deep' | 'question' | 'restatement' | 'note';

/**
 * 意图分类（确定性规则）。
 *
 * <p>关键：**"学完了"不等于"不能再问"**。之前的实现把 finished 之后的一切输入都当成
 * 新目标去规划路径，导致"对 LightRAG 做一下展开"被当成新知识点——这就是它"不理人"的原因。
 */
function classify(text: string, hasLearningContext: boolean): Intent {
  if (/^问[：:]/.test(text)) return 'question';
  if (/^复述[：:]/.test(text)) return 'restatement';
  const request = text.replace(/^(?:(?:请|麻烦|可以|能不能|能否|可不可以|帮我|给我)\s*)+/, '')
    .replace(/(?:吧|吗|一下)?[。.!！?？]*$/, '');
  if (/^把.+?(?:整理|总结|记|写|存)(?:成|为|到|进|入)?(?:一份|一篇)?笔记$/.test(request)
      || /^(?:整理|总结|记|写|做)(?:一下|一份|一篇|成|个)?笔记(?:草稿)?$/.test(request)) {
    return 'note';
  }
  if (hasLearningContext && (
    /^(?:第\s*[一二三四五六七八九十\d]+\s*步|这一步|那一步|机制图)[。.!！?？]*$/.test(text)
    || /^(?:帮我讲|讲讲|我想了解|我想问|解释|说说).*(?:第\s*[一二三四五六七八九十\d]+\s*步|这一步|那一步|刚才这段|机制图)/.test(text)
  )) {
    return 'question';
  }
  if (/^(我想学(?!习?(?:怎么|如何))|学一下|学习一下|教我)\s*/.test(text)) {
    return 'new_goal';
  }
  if (/(展开|细讲|详细讲|深入|多说一点|展开讲|多讲讲)/.test(text)) {
    return 'deep';
  }
  if (/[?？]\s*$/.test(text)) {
    return 'question';
  }
  if (/(什么|为什么|怎么|如何|是不是|能不能|可不可以|哪些|哪种|多少|区别|是什么意思|啥|呢|吗)/.test(text)) {
    return 'question';
  }
  if (/(?:没|没太|不太|有点没)(?:懂|理解|明白|(?:听|看)(?:懂|明白)|跟上|想通)|不懂|卡在|卡住|有点困惑/.test(text)) {
    return 'question';
  }
  if (/^(帮我讲|讲讲|我想了解)\s*/.test(text)) return 'question';
  return 'restatement';
}

/** 去掉"问：/复述："这类显式前缀。 */
function stripPrefix(text: string): string {
  return text.replace(/^(问|复述)[：:]\s*/, '').trim();
}

const STUDY_STAGE: Record<string, string> = {
  unknown: '未开始',
  queued: '待讲解',
  explained: '待复述',
  judging: '待确认',
  confirmed: '已掌握',
  declared_known: '已了解',
  blocked: '待重试',
  parked: '已搁置',
};

const EDGE_LABEL: Record<string, string> = {
  prerequisite: '前提',
  part_of: '属于',
  derived_from: '由…推出',
};

/**
 * 聊天式学习界面。
 *
 * 流程：说"我想学 X" → Agent 排路径 → 你点头 → 自动建图入队 → 逐个讲解/复述/判定。
 * 聊天是外壳；预算、未定义词、强制停滞仍由 Java 内核独立执行。
 */
export default function ChatView({
  conversationId,
  onConversationTouched,
  onOpenNote,
}: {
  conversationId: string | null;
  onConversationTouched: () => void;
  onOpenNote: (id: string) => void;
}) {
  const [msgs, setMsgs] = useState<Msg[]>([]);
  const [input, setInput] = useState('');
  const [session, setSession] = useState<Session | null>(null);
  const [term, setTerm] = useState<Term | null>(null);
  const [recitationId, setRecitationId] = useState<string | null>(null);
  const [noteSource, setNoteSource] = useState<NoteSource | null>(null);
  const [restoring, setRestoring] = useState(conversationId !== null);
  const [restoreError, setRestoreError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [finished, setFinished] = useState(false);
  const lastTermRef = useRef<string | null>(null);
  const seq = useRef(0);
  const bottomRef = useRef<HTMLDivElement | null>(null);

  const nextId = useCallback(() => {
    // id 必须在进入更新函数之前算好：React 会批量执行更新函数，
    // 若在函数体里自增，两次更新会拿到同一个 id。
    seq.current += 1;
    return seq.current;
  }, []);

  /** 消息落库（失败不阻塞聊天，但要能看见）。 */
  const persist = useCallback(
    (role: StoredMessage['role'], content: string, meta?: Record<string, unknown>) => {
      if (conversationId === null) {
        return;
      }
      return appendMessage(conversationId, role, content, meta)
        .then(() => onConversationTouched())
        .catch(() => undefined);
    },
    [conversationId, onConversationTouched],
  );

  /** 从服务端载入历史消息（切换对话时）。 */
  useEffect(() => {
    if (conversationId === null) {
      setMsgs([]);
      return;
    }
    let active = true;
    void (async () => {
      try {
        const [result, detail] = await Promise.all([
          listMessages(conversationId),
          getConversation(conversationId).catch(() => null),
        ]);
        if (!active) return;
        const source = detail?.noteSource ?? null;
        setNoteSource(source);
        let n = 0;
        const restored: Msg[] = [];
        for (const row of result.items) {
          n += 1;
          let meta: Record<string, unknown> | null = null;
          try {
            meta = row.meta === null ? null : (JSON.parse(row.meta) as Record<string, unknown>);
          } catch {
            meta = null;
          }
          if (row.role === 'you') {
            if (source === null || meta?.sourceNoteId !== source.noteId) {
              restored.push({ id: n, kind: 'user', text: row.content });
            }
          } else if (row.role === 'agent') {
            restored.push({
              id: n,
              kind: 'agent',
              text: row.content,
              meta: typeof meta?.meta === 'string' ? meta.meta : undefined,
              references: Array.isArray(meta?.references) ? meta.references as NoteReference[] : undefined,
              diagram: readTeachingDiagram(meta?.diagram),
              lessonTermId: typeof meta?.lessonTermId === 'string' ? meta.lessonTermId : undefined,
            });
          } else if (row.role === 'system') {
            restored.push({
              id: n,
              kind: 'system',
              text: row.content,
              tone: meta?.tone === 'ok' || meta?.tone === 'warn' ? meta.tone : undefined,
            });
          } else if (row.role === 'plan' && meta !== null) {
            restored.push({
              id: n,
              kind: 'plan',
              goal: String(meta.goal ?? ''),
              plan: meta.plan as Plan,
              state: meta.state === 'cancelled' ? 'cancelled'
                : meta.state === 'pending' && meta.restorable === true ? 'pending' : 'done',
              messageId: row.id,
            });
          }
        }
        seq.current = Math.max(seq.current, n);
        setMsgs(restored);

        if (detail?.currentSessionId) {
          const savedSession = await refresh(detail.currentSessionId);
          if (active) setFinished(savedSession.status === 'completed');
        } else if (source !== null && !restored.some((message) => message.kind === 'plan')) {
          setInput('我想学这段笔记里的核心概念');
        }
      } catch (cause) {
        if (active) setRestoreError(cause instanceof Error ? cause.message : String(cause));
      } finally {
        if (active) setRestoring(false);
      }
    })();
    return () => { active = false; };
  }, [conversationId]);

  const say = useCallback(
    (kind: 'agent' | 'user' | 'system', text: string, tone?: 'ok' | 'warn') => {
      const id = nextId();
      setMsgs((prev) => [...prev, { id, kind, text, tone } as Msg]);
      return persist(kind === 'user' ? 'you' : kind, text, tone === undefined ? undefined : { tone });
    },
    [nextId, persist],
  );

  const sayPlan = useCallback(
    async (goal: string, plan: Plan) => {
      const saved = conversationId === null ? undefined
        : await appendMessage(conversationId, 'plan', `路径：${goal}`, {
            goal, plan, state: 'pending', restorable: true,
          });
      const id = nextId();
      setMsgs((prev) => [...prev, { id, kind: 'plan', goal, plan, state: 'pending', messageId: saved?.id }]);
      if (saved !== undefined) onConversationTouched();
    },
    [conversationId, nextId, onConversationTouched],
  );

  const patch = useCallback((id: number, update: (m: Msg) => Msg) => {
    setMsgs((prev) => prev.map((m) => (m.id === id ? update(m) : m)));
  }, []);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: 'end' });
  }, [msgs]);

  const refresh = useCallback(async (sessionId: string) => {
    const s = await getSession(sessionId);
    setSession(s);
    setRecitationId(s.pendingRecitationId ?? null);
    if (s.currentTermId !== undefined) {
      lastTermRef.current = s.currentTermId;
    }
    setTerm(s.currentTermId !== undefined ? await getTerm(s.currentTermId) : null);
    return s;
  }, []);

  const status = session?.currentTermStatus ?? term?.status ?? 'idle';

  /** 只逐步展示已提交的讲解。 */
  async function doTeach(termId: string) {
    const id = nextId();
    setMsgs((prev) => [...prev, { id, kind: 'system', text: '正在准备讲解…', pending: true }]);
    let settled = false;
    let savedExplanation: Promise<void> | undefined;
    let displayedExplanation: Promise<void> | undefined;

    function replaceProgress(message: Msg) {
      patch(id, (current) => current.kind === 'system' && current.pending ? message : current);
    }

    function showFailure(text: string) {
      settled = true;
      replaceProgress({ id, kind: 'system', text, tone: 'warn' });
      void persist('system', text, { tone: 'warn' });
    }

    async function showPublished(message: Extract<Msg, { kind: 'agent' }>) {
      const reduceMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false;
      const diagram = message.diagram;
      if (reduceMotion) {
        replaceProgress(message);
        return;
      }
      const pause = () => new Promise<void>((resolve) => window.setTimeout(resolve, 160));
      if (diagram !== undefined) {
        replaceProgress({ ...message, revealedSteps: 0 });
        for (let count = 1; count <= diagram.mechanismSteps.length; count++) {
          await pause();
          patch(id, () => ({ ...message, revealedSteps: count }));
        }
      } else {
        const paragraphs = /^(?: {0,3})(?:```|~~~)/m.test(message.text)
          ? [message.text] : message.text.split(/\n\s*\n/);
        if (paragraphs.length < 2) {
          replaceProgress(message);
          return;
        }
        const step = Math.ceil(paragraphs.length / 6);
        replaceProgress({ ...message, text: paragraphs.slice(0, step).join('\n\n'), revealedSteps: 0 });
        for (let count = step * 2; count < paragraphs.length; count += step) {
          await pause();
          patch(id, () => ({ ...message, text: paragraphs.slice(0, count).join('\n\n'), revealedSteps: 0 }));
        }
      }
      await pause();
      patch(id, () => message);
    }

    try {
      await teachStream(termId, {
        onRetry: () => {
          if (!settled) replaceProgress({ id, kind: 'system', text: '正在调整讲解…', pending: true });
        },
        onDone: (result) => {
          if (settled) return;
          settled = true;
          const meta = result.newTerms.length > 0
            ? `本段引入新术语：${result.newTerms.join('、')}（已入队）`
            : undefined;
          const references = result.materialReferences;
          const diagram = result.diagram;
          const lessonTermId = termId;
          displayedExplanation = showPublished({
            id, kind: 'agent', text: result.explanation, meta, references, diagram, lessonTermId,
          });
          savedExplanation = persist('agent', result.explanation, { meta, references, diagram, lessonTermId });
          void suggestMerges(result.newTerms, result.newTermIds ?? [], termId);
          if (references === undefined && (result.materials ?? []).length > 0) {
            say('system', `参考了你的笔记：${result.materials?.join('、')}`, 'ok');
          }
        },
        onAudit: (suspected) => {
          const auditId = nextId();
          setMsgs((prev) => [...prev, { id: auditId, kind: 'audit', items: suspected }]);
        },
        onError: (code, _message, reason) => {
          if (settled) return;
          if (reason === 'TERM_UNDEFINED_USED') {
            showFailure('这次讲解反复用了路径中还没讲过的术语。输入「讲」可重试当前节点。');
          } else if (code === 'AGENT_TEACH_UNAVAILABLE') {
            showFailure('教学服务暂时不可用。输入「讲」可重试当前节点。');
          } else {
            showFailure('这次没能生成通过检查的讲解，请重试。');
          }
        },
      }, conversationId ?? undefined);
    } catch {
      if (!settled) showFailure('讲解连接中断，请重试。');
    }
    if (!settled) showFailure('讲解连接中断，请重试。');
    await Promise.all([savedExplanation, displayedExplanation]);
  }

  /**
   * 讲解引入了新词后，看看它和已有术语是不是同一个（同语言变体，阈值 0.70）。
   * 只提示，绝不自动合并。
   */
  async function suggestMerges(names: string[], ids: string[], selfTermId: string) {
    const found: {
      sourceId: string; sourceName: string; targetId: string; targetName: string; similarity: number;
    }[] = [];
    for (let i = 0; i < ids.length; i++) {
      try {
        const result = await getSimilar(ids[i], 1, 0.7);
        const hit: SimilarTerm | undefined = result.items[0];
        if (hit !== undefined && hit.termId !== selfTermId) {
          found.push({
            sourceId: ids[i],
            sourceName: names[i] ?? hit.display,
            targetId: hit.termId,
            targetName: hit.display,
            similarity: hit.similarity,
          });
        }
      } catch {
        // 相似度不可用（未启用/服务异常）就跳过，不影响学习
      }
    }
    if (found.length === 0) {
      return;
    }
    const id = nextId();
    setMsgs((prev) => [...prev, { id, kind: 'suggest', items: found, resolved: false }]);
  }

  /** 根据用户在对话里的请求生成笔记草稿。 */
  async function draftNote(termId: string) {
    try {
      const draft = await createNoteDraft(termId);
      const id = nextId();
      setMsgs((prev) => [...prev, {
        id, kind: 'note', noteId: draft.noteId, title: draft.title, body: draft.body,
        concepts: draft.concepts, relations: draft.relations, state: 'pending',
      } as Msg]);
    } catch (cause) {
      say('system', `笔记草稿生成失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    }
  }

  async function adoptDraft(msgId: number, noteId: string) {
    try {
      const result = await adoptNote(noteId);
      patch(msgId, (m) => (m.kind === 'note' ? { ...m, state: 'adopted' } : m));
      const conflicts = result.conflicts?.length ?? 0;
      say('system',
        `已采用：新建 ${result.createdTerms ?? 0} 个概念、${result.createdEdges ?? 0} 条关系`
          + (conflicts > 0 ? `；${conflicts} 条与已有关系冲突已跳过` : ''), 'ok');
    } catch (cause) {
      say('system', `采用失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    }
  }

  /** 审计建议的词：登记进待解释队列（存在则复用）。 */
  async function adoptSuspected(name: string) {
    try {
      const existing = await lookupTerm(name);
      const id = existing?.id ?? (await createTerm(name)).id;
      await enqueueTerm(id);
      say('system', `已把「${name}」加入待解释队列。`, 'ok');
    } catch (cause) {
      say('system', `登记失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    }
  }

  async function doMerge(targetId: string, sourceId: string, msgId: number) {
    try {
      await mergeTerm(targetId, sourceId);
      say('system', '已合并：新词变成了旧词的别名，不再单独学习。', 'ok');
      patch(msgId, (m) => (m.kind === 'suggest' ? { ...m, resolved: true } : m));
    } catch (cause) {
      say('system', `合并失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    }
  }

  /** 按节点状态决定"要不要讲"——已讲过的不再调 teach（会撞状态机）。 */
  async function enterCurrent(sessionId: string) {
    const { currentTermId } = await refresh(sessionId);
    if (currentTermId === undefined) {
      setFinished(true);
      say('system', '这个目标的全部前置都已确认，学习完成。想深入了解，可以说「展开讲讲…」。', 'ok');
      return;
    }

    let s = (await refresh(sessionId)).currentTermStatus ?? 'queued';
    if (s === 'unknown') {
      await enqueueTerm(currentTermId);
      s = (await refresh(sessionId)).currentTermStatus ?? 'queued';
    }

    if (s === 'queued') {
      await doTeach(currentTermId);
      await refresh(sessionId);
    } else if (s === 'explained') {
      say('system', '这个节点已经讲解过，可以直接复述。', 'warn');
    } else if (s === 'judging') {
      say('system', '上次复述已通过判定，回一句「会了」即可确认。', 'warn');
    } else if (s === 'confirmed') {
      say('system', '这个节点已掌握，回一句「下一个」继续。');
    }
  }

  /** 空闲态：说一句目标 → Agent 排路径。 */
  async function askPlan(rawText: string) {
    const goal = rawText
      .replace(/^(我想学|我想了解|帮我讲|讲讲|学一下|学习|learn)\s*/i, '')
      .trim();
    if (goal === '') {
      say('system', '告诉我你想学什么，比如「我想学线程」。');
      return;
    }
    const result = await proposeGoal(goal, noteSource === null ? undefined : conversationId ?? undefined);
    await sayPlan(goal, result.plan);
  }

  async function acceptPlan(id: number, goal: string, plan: Plan, messageId?: string) {
    setBusy(true);
    try {
      const applied = await applyGoal(goal, plan);
      const started = await startSession(applied.goalTermId);
      if (conversationId !== null && messageId !== undefined) {
        await updatePlanState(conversationId, messageId, started.sessionId);
      }
      patch(id, (m) => (m.kind === 'plan' ? { ...m, state: 'done' } : m));
      say(
        'system',
        `已加入图谱（新建 ${applied.createdNodes} 个节点、${applied.createdEdges} 条关系），按顺序开始。`,
        'ok',
      );
      setFinished(false);
      await enterCurrent(started.sessionId);
    } catch (cause) {
      say('system', `应用路径失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    } finally {
      setBusy(false);
    }
  }

  async function cancelPlan(id: number, messageId?: string) {
    setBusy(true);
    try {
      if (conversationId !== null && messageId !== undefined) {
        await updatePlanState(conversationId, messageId);
      }
      patch(id, (m) => (m.kind === 'plan' ? { ...m, state: 'cancelled' } : m));
      say('system', '好，那就先不排路径。随时说「我想学…」。');
      setFinished(true);
    } catch (cause) {
      say('system', cause instanceof Error ? cause.message : String(cause), 'warn');
    } finally {
      setBusy(false);
    }
  }

  /** 掌握之后自动进入下一个节点（不用再手动输入"下一个"）。 */
  async function advance(sessionId: string) {
    const result = await nextStep(sessionId);
    if (result.completed) {
      setFinished(true);
      say('system', '这个目标的全部前置都已确认，学习完成。想深入了解，可以说「展开讲讲…」。', 'ok');
      return;
    }
    await enterCurrent(sessionId);
  }

  /** 自认掌握（R27）：判定未过时你说了算，但证据标记为 self。 */
  async function doSelfConfirm() {
    if (session?.currentTermId === undefined) {
      return;
    }
    setBusy(true);
    try {
      await selfConfirm(session.currentTermId);
      say('system', '已标记为掌握（自认，无判定证据）。', 'ok');
      await refresh(session.sessionId);
      await advance(session.sessionId);
    } catch (cause) {
      say('system', `自认掌握失败：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    } finally {
      setBusy(false);
    }
  }

  /** 追问或展开：不推进状态，用 mode 区分深浅。 */
  async function askAbout(termId: string, text: string, mode: 'brief' | 'deep') {
    const result = await ask(termId, stripPrefix(text), mode, conversationId ?? undefined);
    const id = nextId();
    const meta = [
      result.expandedPrerequisite ? `补充前置 · ${result.expandedPrerequisite}` : undefined,
      result.newTerms.length > 0
        ? `答疑引入新术语：${result.newTerms.join('、')}（已入队）`
        : (!result.expandedPrerequisite ? (mode === 'deep' ? '展开 · 不影响学习进度' : '答疑 · 不影响学习进度') : undefined),
    ].filter(Boolean).join(' · ');
    setMsgs((prev) => [...prev, {
      id, kind: 'agent', text: result.answer, references: result.materialReferences, meta,
    } as Msg]);
    await persist('agent', result.answer, { meta, references: result.materialReferences });
    if (result.materialReferences === undefined && (result.materials ?? []).length > 0) {
      say('system', `参考了你的笔记：${(result.materials as string[]).join('、')}`, 'ok');
    }
  }

  async function send() {
    const text = input.trim();
    if (text === '' || busy || restoring) {
      return;
    }
    setInput('');
    const savedUserTurn = say('user', text);
    setBusy(true);
    try {
      let recentLessonTerm: string | undefined;
      for (let i = msgs.length - 1; i >= 0; i--) {
        const message = msgs[i];
        if (message.kind === 'agent' && message.lessonTermId !== undefined) {
          recentLessonTerm = message.lessonTermId;
          break;
        }
      }
      const contextTerm = session?.currentTermId ?? lastTermRef.current ?? recentLessonTerm;
      const intent = classify(text, contextTerm !== undefined);

      if (intent === 'note') {
        const currentUnexplained = status === 'queued' || status === 'unknown';
        const source = currentUnexplained || /刚才|上一/.test(text)
          ? recentLessonTerm ?? (currentUnexplained ? undefined : contextTerm)
          : contextTerm;
        if (source === undefined) {
          say('system', '这段对话还没有可以整理的讲解。学完一个节点后，可以说「帮我把刚才的讲解整理成笔记」。');
        } else {
          await draftNote(source);
        }
        return;
      }

      if (intent === 'new_goal') {
        await askPlan(text);
      } else if (session === null || session.status !== 'active' || session.currentTermId === undefined
          || (finished && status === 'confirmed') || contextTerm === undefined) {
        await savedUserTurn;
        const result = await respondToDialogue(text, conversationId ?? undefined);
        if (result.action === 'study') {
          await askPlan(result.goal);
        } else {
          const id = nextId();
          setMsgs((prev) => [...prev, { id, kind: 'agent', text: result.answer }]);
          if (conversationId !== null) onConversationTouched();
        }
      } else if (intent === 'deep' || intent === 'question') {
        await askAbout(contextTerm, text, intent === 'deep' ? 'deep' : 'brief');
      } else if (status === 'queued') {
        if (session.currentTermId !== undefined) {
          await doTeach(session.currentTermId);
          await refresh(session.sessionId);
        }
      } else if (status === 'explained') {
        const currentId = session.currentTermId as string;
        const result = await restate(currentId, stripPrefix(text), `${currentId}-${Date.now()}`, session.sessionId);
        if (result.status === 'judging') {
          say('system', '判定通过。觉得讲清楚了，就回一句「会了」确认掌握。', 'ok');
        } else if (result.status === 'blocked') {
          say('system', '判定服务不可用，已阻塞（不会假装通过）。', 'warn');
        } else {
          const missing = result.missingElements?.join('、') ?? '';
          say(
            'system',
            `没讲到位${missing === '' ? '' : `：缺 ${missing}`}。只指出缺什么，不补新内容——再试一次。`,
            'warn',
          );
        }
        await refresh(session.sessionId);
      } else if (status === 'judging') {
        if (recitationId === null) {
          say('system', '暂时找不到通过判定的复述记录，请重新打开此对话。', 'warn');
        } else {
          await confirmMastery(session.currentTermId as string, recitationId);
          setRecitationId(null);
          say('system', '已确认掌握（有复述与判定证据）。', 'ok');
          await refresh(session.sessionId);
          await advance(session.sessionId);
        }
      } else if (status === 'confirmed') {
        const result = await nextStep(session.sessionId);
        if (result.completed) {
          setFinished(true);
          say('system', '这个目标的全部前置都已确认，学习完成。想深入了解，可以说「展开讲讲…」。', 'ok');
        } else {
          await enterCurrent(session.sessionId);
        }
      } else if (status === 'blocked') {
        await retryBlocked(session.currentTermId as string);
        say('system', '已回到待复述，可以再试一次。');
        await refresh(session.sessionId);
      } else {
        // 兜底：既不匹配复述/确认，也不是新目标 → 当成追问，绝不"不理人"
        await askAbout(contextTerm, text, 'brief');
      }
    } catch (cause) {
      say('system', `出错了：${cause instanceof Error ? cause.message : String(cause)}`, 'warn');
    } finally {
      setBusy(false);
    }
  }

  const placeholder =
    finished || session === null
      ? '直接提问，或说「我想学线程」'
      : status === 'explained'
        ? '直接提问、复述，或说「帮我记笔记」'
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
          <h1 className="chat-title">
            {term?.names.find((name) => name.kind === 'canonical')?.display ?? '概念学习'}
          </h1>
        </div>
        {session?.status === 'completed' || (finished && status === 'confirmed')
          ? <span className="badge status-confirmed">学习完成</span>
          : term !== null && STUDY_STAGE[status] && (
            <span className={`badge status-${status}`}>{STUDY_STAGE[status]}</span>
          )}
      </header>

      <div className="chat-scroll">
        {restoring && <p className="muted">正在恢复学习对话…</p>}
        {restoreError !== null && <p className="error" role="alert">{restoreError}</p>}
        {noteSource !== null && (
          <div className="msg msg-source">
            <div className="msg-body note-source">
              <button className="chip" onClick={() => onOpenNote(noteSource.noteId)}>
                原笔记 · {noteSource.title}
              </button>
              <blockquote>{noteSource.excerpt}</blockquote>
            </div>
          </div>
        )}
        {!restoring && msgs.length === 0 && noteSource === null && (
          <div className="chat-intro">
            <h2>你想学点什么？</h2>
            <p>
              输入一个想学的概念。确认学习路径后，就可以开始讲解和复述。
            </p>
            <div className="chips">
              {['我想学线程', '我想学幂等', '我想学背压'].map((s) => (
                <button key={s} className="chip" onClick={() => setInput(s)}>
                  {s}
                </button>
              ))}
            </div>
          </div>
        )}

        {msgs.map((m) => {
          if (m.kind === 'note') {
            return (
              <div key={m.id} className="msg msg-agent">
                <div className="avatar">A</div>
                <div className="msg-body plan-card">
                  <div className="plan-head">笔记草稿：{m.title}</div>
                  <Markdown text={m.body} />
                  {m.concepts.length > 0 && (
                    <div className="muted">涉及概念：{m.concepts.join('、')}</div>
                  )}
                  {m.relations.length > 0 && (
                    <div className="muted">关系：{m.relations.join('；')}</div>
                  )}
                  {m.state === 'pending' && (
                    <div className="plan-actions">
                      <button className="primary" disabled={busy}
                              onClick={() => void adoptDraft(m.id, m.noteId)}>
                        采用（存入笔记并加入图谱）
                      </button>
                      <button className="ghost" disabled={busy}
                              onClick={() => patch(m.id, (x) => (x.kind === 'note' ? { ...x, state: 'dismissed' } : x))}>
                        丢弃
                      </button>
                    </div>
                  )}
                  {m.state === 'adopted' && <p className="ok">已存入笔记，并加入知识图谱。</p>}
                  {m.state === 'dismissed' && <p className="muted">已丢弃。</p>}
                </div>
              </div>
            );
          }
          if (m.kind === 'audit') {
            return (
              <div key={m.id} className="msg msg-agent">
                <div className="avatar">A</div>
                <div className="msg-body plan-card">
                  <div className="plan-head">这段讲解里可能还引入了这些概念</div>
                  {m.items.map((it) => (
                    <div key={it.name} className="suggest-row">
                      <span>
                        「{it.name}」
                        {it.why !== '' && <span className="muted">　{it.why}</span>}
                      </span>
                      <button
                        className="chip"
                        disabled={busy}
                        onClick={() => void adoptSuspected(it.name)}
                      >
                        + 入队
                      </button>
                    </div>
                  ))}
                  <div className="muted">不处理也没关系——它们只是提示。</div>
                </div>
              </div>
            );
          }
          if (m.kind === 'suggest') {
            return (
              <div key={m.id} className="msg msg-agent">
                <div className="avatar">A</div>
                <div className="msg-body plan-card">
                  <div className="plan-head">这两个可能是同一个概念</div>
                  {m.items.map((it) => (
                    <div key={it.sourceId} className="suggest-row">
                      <span>
                        「{it.sourceName}」和已有的「{it.targetName}」很像（
                        {it.similarity.toFixed(2)}）
                      </span>
                      {!m.resolved && (
                        <button
                          className="chip"
                          disabled={busy}
                          onClick={() => void doMerge(it.targetId, it.sourceId, m.id)}
                        >
                          合并为别名
                        </button>
                      )}
                    </div>
                  ))}
                  <div className="muted">
                    {m.resolved ? '已合并。' : '「分开」就什么都不用做——它们会各自学习。'}
                  </div>
                </div>
              </div>
            );
          }
          if (m.kind === 'plan') {
            return (
              <div key={m.id} className="msg msg-agent">
                <div className="avatar">A</div>
                <div className="msg-body plan-card learning-plan">
                  <h2 className="plan-head">为了学会「{m.plan.goal || m.goal}」</h2>
                  <ol className="plan-order">
                    {m.plan.order.map((name, i) => {
                      const node = m.plan.nodes.find((n) => n.name === name);
                      return (
                        <li key={name}>
                          <span className="plan-index">{i + 1}</span>
                          <strong>{name}</strong>
                          {node?.why ? <span className="plan-why">{node.why}</span> : null}
                          {node?.focus ? <span className="plan-why">重点 · {node.focus}</span> : null}
                          {node?.nextUse ? <span className="plan-why">后续用途 · {node.nextUse}</span> : null}
                        </li>
                      );
                    })}
                  </ol>
                  <details className="plan-details">
                    <summary>查看路径图</summary>
                    <PlanGraph plan={m.plan} />
                    {m.plan.edges.length > 0 && (
                      <ul className="plan-edges">
                        {m.plan.edges.map((e) => (
                          <li key={`${e.from}-${e.to}-${e.type}`}>
                            {e.from} —[{EDGE_LABEL[e.type] ?? e.type}]→ {e.to}
                            {e.why ? <span className="plan-why">{e.why}</span> : null}
                          </li>
                        ))}
                      </ul>
                    )}
                  </details>
                  {m.state === 'pending' && (
                    <div className="plan-actions">
                      <button
                        className="primary"
                        disabled={busy}
                        onClick={() => void acceptPlan(m.id, m.goal, m.plan, m.messageId)}
                      >
                        就这样，开始
                      </button>
                      <button className="ghost" disabled={busy} onClick={() => void cancelPlan(m.id, m.messageId)}>
                        先等等
                      </button>
                    </div>
                  )}
                  {m.state === 'done' && <p className="ok">已加入图谱。</p>}
                  {m.state === 'cancelled' && <p className="muted">未采用。</p>}
                </div>
              </div>
            );
          }

          return (
            <div key={m.id} className={`msg msg-${m.kind}`}>
              {m.kind !== 'system' && (
                <div className="avatar">{m.kind === 'agent' ? 'A' : '你'}</div>
              )}
              <div className={`msg-body ${m.kind === 'system' && m.tone !== undefined ? `tone-${m.tone}` : ''}`}>
                {m.kind === 'system' ? (
                  <div className="msg-system" role={m.pending ? 'status' : undefined}>{m.text}</div>
                ) : m.kind === 'agent' ? (
                  m.diagram ? (
                    <>
                      <section className="teaching-diagram" aria-label="知识地图">
                        <h3>知识地图</h3>
                        <Markdown text={m.diagram.knowledgeMap} />
                      </section>
                      {m.revealedSteps !== 0 && <section className="teaching-diagram" aria-label="机制图">
                        <h3>机制图</h3>
                        <ol>
                          {m.diagram.mechanismSteps.slice(0, m.revealedSteps ?? m.diagram.mechanismSteps.length).map((step) => (
                            <li key={step.id} data-teaching-step={step.id}>
                              <Markdown text={step.text} />
                            </li>
                          ))}
                        </ol>
                      </section>}
                      {m.revealedSteps === undefined && <Markdown text={m.diagram.commentary} />}
                    </>
                  ) : <Markdown text={m.text} />
                ) : (
                  m.text
                )}
                {m.kind === 'agent' && m.revealedSteps === undefined && (m.references?.length ?? 0) > 0 && (
                  <div className="msg-meta note-references">
                    <span>参考笔记</span>
                    {m.references?.map((ref) => (
                      <button key={ref.noteId} className="chip" onClick={() => onOpenNote(ref.noteId)}>
                        {ref.title}
                      </button>
                    ))}
                  </div>
                )}
                {m.kind === 'agent' && m.revealedSteps === undefined && m.meta !== undefined && (
                  <div className="msg-meta">{m.meta}</div>
                )}
              </div>
            </div>
          );
        })}
        {busy && !msgs.some((m) => (m.kind === 'system' && m.pending)
          || (m.kind === 'agent' && m.revealedSteps !== undefined)) && (
          <div className="msg msg-agent">
            <div className="avatar">A</div>
            <div className="msg-body typing">
              <span></span><span></span><span></span>
            </div>
          </div>
        )}
        <div ref={bottomRef} />
      </div>

      <div className="quick-actions">
        {status === 'explained' && (
          <button className="chip" disabled={busy} onClick={() => void doSelfConfirm()}>
            我确实懂了（自认掌握）
          </button>
        )}
        {status === 'judging' && (
          <button
            className="chip stage-action"
            disabled={busy || recitationId === null}
            onClick={() => setInput('会了')}
          >
            判定已通过 → 回「会了」确认
          </button>
        )}
        {status === 'blocked' && (
          <button className="chip" disabled={busy} onClick={() => void doSelfConfirm()}>
            我确实懂了（自认掌握）
          </button>
        )}
        {(status === 'queued' || status === 'explained') && (
          <button className="chip" disabled={busy} onClick={() => setFinished(true)}>
            先不学了
          </button>
        )}
      </div>

      <div className="chat-input">
        <textarea
          rows={2}
          aria-label="学习消息"
          value={input}
          placeholder={placeholder}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
              e.preventDefault();
              void send();
            }
          }}
        />
        <button className="primary" disabled={restoring || busy || input.trim() === ''} onClick={() => void send()}>
          发送
        </button>
      </div>
    </div>
  );
}
