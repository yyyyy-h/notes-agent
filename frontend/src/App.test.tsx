import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import App from './App';

type Handler = [method: string, urlFragment: string, body: unknown, status?: number];

function dialogueStream(response: object) {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(new TextEncoder().encode(`event:done\ndata:${JSON.stringify(response)}\n\n`));
      controller.close();
    },
  });
}

const SSE_TEACH_DONE =
  'event:done\ndata:{"status":"explained",'
  + '"explanation":"幂等指同一请求重复执行对状态影响相同。",'
  + '"newTerms":["进程"],"newTermCount":1,'
  + '"usage":[{"role":"node","tokens_in":400,"tokens_out":80}],'
  + '"diagram":{"knowledgeMap":"重试 → 幂等","mechanismSteps":['
  + '{"id":"step-1","text":"收到第一次请求。"},{"id":"step-2","text":"重试时检查处理记录。"}],'
  + '"commentary":"幂等指同一请求重复执行对状态影响相同。"}}\n\n';

/** 简易路由式假 fetch：按「方法 + URL 片段」匹配，**最长片段优先**。 */
function mockFetch(handlers: Handler[]) {
  const ordered = [...handlers].sort((a, b) => b[1].length - a[1].length);
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    for (const [m, fragment, fixture, status = 200] of ordered) {
      if (m === method && url.includes(fragment)) {
        const body = typeof fixture === 'function' ? fixture() : fixture;
        if (body instanceof ReadableStream) {
          return new Response(body, {
            status,
            headers: { 'Content-Type': 'text/event-stream' },
          });
        }
        return new Response(JSON.stringify(body), {
          status,
          headers: { 'Content-Type': 'application/json' },
        });
      }
    }
    return new Response(JSON.stringify({ code: 'NOT_FOUND', message: '未命中' }), {
      status: 404,
      headers: { 'Content-Type': 'application/json' },
    });
  });
  vi.stubGlobal('fetch', fn);
  return fn;
}

describe('App（聊天式）', () => {
  it('在标题区显示对话名称，并从右侧导航跳到某条提问', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    mockFetch([
      ['GET', '/api/conversations/c1/messages', { items: [
        { id: 'one', role: 'you', content: '第一条问题', meta: null },
        { id: 'two', role: 'you', content: '第二条问题', meta: null },
      ] }],
      ['GET', '/api/conversations/c1', { currentSessionId: null }],
      ['GET', '/api/conversations', { items: [{ id: 'c1', title: '回看讨论' }], total: 1 }],
    ]);
    render(<App />);
    expect(await screen.findByRole('heading', { name: '回看讨论' })).toBeInTheDocument();
    const scroll = screen.getByRole('region', { name: '对话消息' });
    const scrollTo = vi.fn();
    Object.defineProperty(scroll, 'scrollTo', { value: scrollTo });
    const first = await screen.findByRole('button', { name: '第 1 条提问' });
    expect(screen.getByRole('button', { name: '第 2 条提问' })).toHaveAttribute('aria-current', 'location');
    fireEvent.click(first);
    expect(scrollTo).toHaveBeenCalledOnce();
    expect(first).toHaveAttribute('aria-current', 'location');
  });

  beforeEach(() => {
    sessionStorage.clear();
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it('未登录时显示登录表单', () => {
    render(<App />);
    expect(screen.getByRole('button', { name: '登录' })).toBeInTheDocument();
    expect(screen.getByText(/注册已关闭/)).toBeInTheDocument();
  });

  it('可从聊天顶部修改已保存的跨会话学习偏好', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['GET', '/api/learning-preferences', { structure: '', examples: '', pace: '' }],
      ['GET', '/api/learning-preferences/suggestions', [{
        field: 'structure', text: '先看整体关系', conversations: 2, evidence: ['先看整体让我理解了'],
      }]],
      ['PUT', '/api/learning-preferences', { structure: '先看整体关系', examples: '', pace: '' }],
    ]);
    render(<App />);
    const dialogPrototype = HTMLDialogElement.prototype;
    const nativeShowModal = Object.getOwnPropertyDescriptor(dialogPrototype, 'showModal');
    if (!nativeShowModal) {
      Object.defineProperty(dialogPrototype, 'showModal', {
        configurable: true,
        value(this: HTMLDialogElement) { this.open = true; },
      });
    }
    try {
      fireEvent.click(screen.getByRole('button', { name: '学习偏好' }));
    } finally {
      if (!nativeShowModal) Reflect.deleteProperty(dialogPrototype, 'showModal');
    }
    fireEvent.click(await screen.findByText(/来自 2 段对话/));
    fireEvent.click(await screen.findByRole('button', { name: '填入偏好' }));
    expect(screen.getByRole('textbox', { name: '讲解结构' })).toHaveValue('先看整体关系');
    expect(fetchMock.mock.calls.some(([, init]) => init?.method === 'PUT')).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: '保存' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    const saved = fetchMock.mock.calls.find(([url, init]) => url === '/api/learning-preferences' && init?.method === 'PUT');
    expect(JSON.parse(String(saved?.[1]?.body)).structure).toBe('先看整体关系');
  });

  it('登录失败时显示后端错误信息', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(JSON.stringify({ code: 'INVALID_CREDENTIALS', message: '用户名或密码错误' }), {
          status: 401,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
    );

    render(<App />);
    fireEvent.change(screen.getByLabelText('用户名'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('密码'), { target: { value: 'wrong-pass' } });
    fireEvent.click(screen.getByRole('button', { name: '登录' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('用户名或密码错误');
  });

  it('登录后主界面是聊天框，并给出引导', async () => {
    mockFetch([['POST', '/api/auth/login', { token: 't-1', user: { id: 'u1', username: 'd' } }]]);

    render(<App />);
    fireEvent.change(screen.getByLabelText('用户名'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('密码'), { target: { value: 'pass-1234' } });
    fireEvent.click(screen.getByRole('button', { name: '登录' }));

    expect(await screen.findByText('你想学点什么？')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '发送' })).toBeInTheDocument();
  });

  it('把同一对话的正式学习交接引用传给规划并保存到路径卡', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['GET', '/api/conversations/c1/messages', { items: [] }],
      ['GET', '/api/conversations/c1', { currentSessionId: null }],
      ['GET', '/api/conversations', { items: [{ id: 'c1', title: '并发可见性' }], total: 1 }],
      ['POST', '/api/conversations/c1/messages', { id: 'saved' }],
      ['POST', '/api/conversations/respond/stream', () => new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(new TextEncoder().encode(
            'event:done\ndata:{"action":"study","goal":"可见性","studyHandoffId":"h1"}\n\n'));
          controller.close();
        },
      })],
      ['POST', '/api/goals/propose', { goal: '可见性', plan: {
        goal: '可见性', nodes: [{ name: '可见性', status: 'unknown', why: '本次目标' }],
        edges: [], order: ['可见性'], rationale: '', studyHandoffId: 'h1',
      } }],
    ]);
    render(<App />);
    await screen.findByRole('heading', { name: '并发可见性' });
    await waitFor(() => expect(screen.queryByText('正在恢复学习对话…')).toBeNull());
    fireEvent.change(screen.getByRole('textbox', { name: '学习消息' }), { target: { value: '我想系统学可见性' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText(/为了学会「可见性」/)).toBeInTheDocument();
    const proposal = fetchMock.mock.calls.find(([url]) => url === '/api/goals/propose');
    expect(JSON.parse(String(proposal?.[1]?.body))).toEqual({
      conversationId: 'c1', goal: '可见性', studyHandoffId: 'h1',
    });
    const saved = fetchMock.mock.calls.filter(([url, init]) => url === '/api/conversations/c1/messages' && init?.method === 'POST');
    expect(JSON.parse(String(saved.at(-1)?.[1]?.body)).meta.plan.studyHandoffId).toBe('h1');
  });

  it('输入「我想学幂等」→ 建术语 → 开会话 → 展示 Agent 讲解', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const term = {
      id: 't1',
      status: 'unknown',
      definition: null,
      names: [{ display: '幂等', kind: 'canonical' }],
    };
    const session = {
      sessionId: 's1',
      targetTermId: 't1',
      status: 'active',
      currentTermId: 't1',
      currentTermStatus: 'queued',
    };
    let teaching!: ReadableStreamDefaultController<Uint8Array>;
    const stream = new ReadableStream<Uint8Array>({ start: (controller) => { teaching = controller; } });
    const encoder = new TextEncoder();
    const fetchMock = mockFetch([
      ['POST', '/api/conversations/respond/stream', () => new ReadableStream<Uint8Array>({
        start(controller) {
          controller.enqueue(encoder.encode('event:done\ndata:{"action":"study","goal":"幂等"}\n\n'));
          controller.close();
        },
      })],
      ['POST', '/api/goals/propose', {
        goal: '幂等',
        plan: {
          goal: '幂等',
          nodes: [
            { name: '重试', status: 'unknown', why: '幂等用来兜住重试' },
            { name: '幂等', status: 'unknown', why: '本次目标' },
          ],
          edges: [{ from: '重试', to: '幂等', type: 'prerequisite', why: '先懂重试' }],
          order: ['重试', '幂等'],
          rationale: '幂等是重试的前提',
        },
      }],
      ['POST', '/api/goals/apply', {
        goal: '幂等', goalTermId: 't1', createdNodes: 2, createdEdges: 1, order: ['重试', '幂等'],
      }],
      ['POST', '/api/sessions', session],
      ['GET', '/api/terms/t1/teach/stream', stream],
      ['GET', '/api/sessions/s1', session],
      ['GET', '/api/terms/t1', { ...term, status: 'explained' }],
    ]);

    render(<App />);
    fireEvent.change(screen.getByPlaceholderText(/直接提问/), {
      target: { value: '我想学幂等' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    // ① 先出路径卡，等你点头
    expect(await screen.findByText(/为了学会「幂等」/)).toBeInTheDocument();
    fireEvent.click(screen.getByText('查看路径图'));
    expect(screen.getByRole('figure', { name: '学习路径关系图' })).toBeInTheDocument();
    fireEvent.click(screen.getByText('关系说明'));
    expect(screen.getByRole('list', { name: '节点关系说明' })).toHaveTextContent('重试 —[前置]→ 幂等先懂重试');

    // ② 点头后才落库并开始讲解
    fireEvent.click(screen.getByRole('button', { name: /就这样/ }));
    expect(await screen.findByText('正在准备讲解…')).toBeInTheDocument();
    await act(async () => {
      teaching.enqueue(encoder.encode('event:delta\ndata:{"text":"这是一段未校验的讲解"}\n\n'));
    });
    expect(screen.queryByText('这是一段未校验的讲解')).toBeNull();
    teaching.enqueue(encoder.encode('event:retry\ndata:{"attempt":1}\n\n'));
    expect(await screen.findByText('正在调整讲解…')).toBeInTheDocument();
    teaching.enqueue(encoder.encode(SSE_TEACH_DONE));
    teaching.close();

    expect(await screen.findByRole('region', { name: '知识地图' })).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: '机制图' })).toBeNull();
    expect(
      await screen.findByText('幂等指同一请求重复执行对状态影响相同。', {}, { timeout: 4000 }),
    ).toBeInTheDocument();
    expect(screen.queryByText('正在调整讲解…')).toBeNull();
    expect(screen.getByLabelText('查看最近模型用量')).toHaveTextContent('480 tok');
    expect(screen.getByLabelText('查看最近模型用量')).not.toHaveAttribute('aria-description');
    expect(screen.getByRole('region', { name: '知识地图' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: '机制图' })).toHaveTextContent('重试时检查处理记录。');
    expect(screen.queryByRole('button', { name: /追问/ })).toBeNull();
    await waitFor(() =>
      expect(screen.getByText(/本段引入新术语：进程/)).toBeInTheDocument(),
    );
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/note-draft'))).toBe(false);
  });

  it('没有学习节点时，现实问题和后续补充交给对话规划，不自动排课', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    let stream: ReadableStreamDefaultController<Uint8Array>;
    const fetchMock = mockFetch([
      ['GET', '/api/conversations/c1/messages', { items: [] }],
      ['GET', '/api/conversations/c1', { currentSessionId: null }],
      ['GET', '/api/conversations', { items: [{ id: 'c1', title: '讨论' }], total: 1 }],
      ['POST', '/api/conversations/c1/messages', { id: 'saved-turn' }],
      ['POST', '/api/conversations/respond/stream', () => new ReadableStream<Uint8Array>({
        start(controller) { stream = controller; },
      })],
    ]);
    const push = (event: string, value: unknown) => stream.enqueue(
      new TextEncoder().encode(`event:${event}\ndata:${JSON.stringify(value)}\n\n`),
    );
    const finish = () => {
      push('done', { action: 'reply', answer: '先看休息后能从哪里接上。\n\n再决定下一步。', usage: [
        { role: 'planner', status: 'ok', tokens_in: 1600, tokens_out: 200, cached_tokens: 800,
          context: { budget: 320000, system_tokens: 600, context_tokens: 200, history_tokens: 800 } },
        { role: 'node', status: 'ok', tokens_in: 4000, tokens_out: 200, cached_tokens: 2000,
          context: { budget: 320000, system_tokens: 600, context_tokens: 900, history_tokens: 2500 } },
      ] });
      stream.close();
    };
    render(<App />);
    await screen.findByRole('heading', { name: '讨论' });
    await waitFor(() => expect(screen.queryByText('正在恢复学习对话…')).toBeNull());
    const box = await screen.findByRole('textbox', { name: '学习消息' });
    const send = screen.getByRole('button', { name: '发送' });
    fireEvent.change(box, { target: { value: '怎么判断我是在调整计划还是逃避？' } });
    await waitFor(() => expect(send).toBeEnabled());
    fireEvent.click(send);
    await screen.findByText('正在思考');
    await waitFor(() => expect(stream).toBeDefined());
    await act(async () => push('stage', 'planner'));
    expect(await screen.findByText('梳理问题与学习目标')).toHaveAttribute('aria-current', 'step');
    await act(async () => push('stage', 'node'));
    expect(await screen.findByText('组织回答')).toHaveAttribute('aria-current', 'step');
    await act(async () => finish());
    expect(screen.getByText('先看休息后能从哪里接上。')).toBeInTheDocument();
    expect(screen.queryByText('再决定下一步。')).not.toBeInTheDocument();
    expect(await screen.findByText('再决定下一步。')).toBeInTheDocument();
    expect(screen.getByText(/已完成处理/)).toBeInTheDocument();
    expect(screen.getByText('缓存命中 50%')).toBeInTheDocument();
    const usage = screen.getByLabelText('查看最近模型用量');
    expect(usage).toHaveAccessibleDescription('预算峰值 1.3%');
    expect(screen.getByTitle('预算峰值 1.3%').firstElementChild)
      .toHaveStyle({ '--usage-progress': '1.25%' });
    fireEvent.click(usage);
    expect(screen.getByText('对话规划 Agent')).toBeInTheDocument();
    expect(screen.getByText('节点 Agent')).toBeInTheDocument();
    fireEvent.change(box, { target: { value: '其实我怕一停就回不来' } });
    await waitFor(() => expect(send).toBeEnabled());
    fireEvent.click(send);
    await waitFor(() => expect(fetchMock.mock.calls.filter(([url]) =>
      String(url).endsWith('/respond/stream'))).toHaveLength(2));
    await act(async () => finish());
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/goals/propose'))).toBe(false);
  });

  it('从加号开启单次规划，取消后不采用路径', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['POST', '/api/goals/propose', {
        goal: '幂等',
        plan: { goal: '幂等', nodes: [{ name: '幂等', status: 'unknown', why: '目标' }], edges: [], order: ['幂等'], rationale: '' },
      }],
    ]);

    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '对话选项' }));
    fireEvent.click(screen.getByRole('button', { name: '开启学习规划' }));
    fireEvent.change(screen.getByPlaceholderText('输入想规划的学习主题'), {
      target: { value: '幂等' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    fireEvent.click(await screen.findByRole('button', { name: '先等等' }));

    await waitFor(() => expect(screen.getByText('未采用。')).toBeInTheDocument());
    // 只有一次 propose 调用，没有 apply
    const calls = fetchMock.mock.calls.map((c) => String(c[0]));
    expect(calls.some((u) => u.includes('/api/goals/apply'))).toBe(false);
    expect(calls.some((u) => u.includes('/api/conversations/respond'))).toBe(false);
    expect(screen.getByPlaceholderText(/直接提问/)).toBeInTheDocument();
  });

  it('左侧列出历史对话，点开能读回消息', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    mockFetch([
      ['GET', '/api/conversations', {
        items: [
          { id: 'c1', title: '线程学习', updatedAt: '2025-01-01', messageCount: 3 },
          { id: 'c2', title: '求导是什么', updatedAt: '2025-01-02', messageCount: 1 },
        ],
        total: 2,
      }],
      ['GET', '/api/conversations/c1', {
        id: 'c1', title: '线程学习', currentSessionId: null, lastRecitationId: null,
      }],
      ['GET', '/api/conversations/c1/messages', { items: [], total: 0 }],
      ['GET', '/api/conversations/c2', {
        id: 'c2', title: '求导是什么', currentSessionId: null, lastRecitationId: null,
      }],
      ['GET', '/api/conversations/c2/messages', {
        items: [
          { id: 'm1', role: 'you', content: '求导是什么', meta: null, createdAt: '' },
        ],
        total: 1,
      }],
    ]);

    render(<App />);

    // 两个对话都在侧栏
    expect(await screen.findByText('线程学习', { selector: '.conv-title' })).toBeInTheDocument();
    const secondConversation = screen.getByText('求导是什么', { selector: '.conv-title' });
    expect(secondConversation).toBeInTheDocument();

    // 点第二个 → 读回它的消息
    fireEvent.click(secondConversation);
    expect(await screen.findByText('求导是什么', { selector: '.msg-body' })).toBeInTheDocument();
  });

  it('在侧栏新建笔记本，支持取消、就地报错和创建后切换', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 0 }],
      ['GET', '/api/notes', { items: [] }],
      ['POST', '/api/notebooks', { code: 'NOTEBOOK_NAME_TAKEN', message: '已有同名笔记本' }, 409],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(screen.getByRole('button', { name: /新建笔记本/ }));
    const name = screen.getByRole('textbox', { name: '笔记本名称' });
    expect(name).toHaveFocus();
    const create = screen.getByRole('button', { name: '创建' });
    expect(create).toBeDisabled();

    fireEvent.change(name, { target: { value: ' 阅读笔记 ' } });
    fireEvent.click(create);
    expect(await screen.findByRole('alert')).toHaveTextContent('已有同名笔记本');
    expect(name).toHaveValue(' 阅读笔记 ');
    expect(fetchMock.mock.calls.some(([path, init]) =>
      path === '/api/notebooks' && init?.body === JSON.stringify({ name: '阅读笔记' }))).toBe(true);

    fireEvent.keyDown(name, { key: 'Escape' });
    await waitFor(() => expect(screen.getByRole('button', { name: /新建笔记本/ })).toHaveFocus());

    const notebook = { id: 'b1', name: '学习记录', noteCount: 0 };
    const createFetch = mockFetch([
      ['GET', '/api/notebooks', { items: [notebook], unfiledCount: 0 }],
      ['GET', '/api/notes', { items: [] }],
      ['POST', '/api/notebooks', notebook],
    ]);
    fireEvent.click(screen.getByRole('button', { name: /新建笔记本/ }));
    fireEvent.change(screen.getByRole('textbox', { name: '笔记本名称' }), {
      target: { value: notebook.name },
    });
    fireEvent.click(screen.getByRole('button', { name: '创建' }));
    expect((await screen.findByText(notebook.name)).closest('.notebook-item')).toHaveClass('active');
    await waitFor(() => expect(createFetch.mock.calls.some(([path]) =>
      String(path) === '/api/notes?notebookId=b1')).toBe(true));
  });

  it('Agent 笔记单独归类，确认后才删除', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const note = {
      id: 'agent-note', title: 'Agent 整理的笔记', body: '机制图补充',
      bodyFormat: 'markdown', source: 'agent', status: 'active',
      createdAt: '2026-11-29T00:00:00Z', updatedAt: '2026-11-29T00:00:00Z', notebookId: null,
    };
    let deleted = false;
    const notes = () => ({ items: deleted ? [] : [note] });
    const fetchMock = mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', () => ({ items: [], unfiledCount: 0, agentCount: deleted ? 0 : 1 })],
      ['GET', '/api/notes?agentGenerated=true', notes],
      ['GET', '/api/notes', notes],
      ['DELETE', '/api/notes/agent-note', () => { deleted = true; return { ok: true }; }],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Agent 生成，1 篇' }));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledWith('/api/notes?agentGenerated=true', expect.anything()));
    fireEvent.click(await screen.findByRole('button', { name: /Agent 整理的笔记/ }));
    fireEvent.click(screen.getByRole('button', { name: '删除' }));
    expect(deleted).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: '确认删除' }));
    expect(await screen.findByRole('button', { name: 'Agent 生成，0 篇' })).toBeInTheDocument();
    expect(screen.queryByText('Agent 整理的笔记')).not.toBeInTheDocument();
  });

  it('在文本框粘贴同时出现在 files 和 items 的截图时只插入一次', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 0 }],
      ['GET', '/api/notes', { items: [] }],
      ['POST', '/api/notes/images', { id: 'i1', url: '/test-image.png' }],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(screen.getByRole('button', { name: /写笔记/ }));
    const editor = await screen.findByRole('textbox', { name: '笔记正文' });
    fireEvent.click(screen.getByRole('button', { name: '文本框' }));
    fireEvent.click(editor, { clientX: 50, clientY: 80 });
    const textBox = await waitFor(() => {
      const paragraph = editor.querySelector('.note-text-box-content p');
      if (paragraph === null) throw new Error('文本框还未就绪');
      return paragraph;
    });

    const screenshot = new File(['fixture'], 'clipboard.png', { type: 'image/png' });
    const getAsFile = vi.fn(() => screenshot);
    fireEvent.paste(textBox, {
      clipboardData: {
        getData: () => '',
        files: [screenshot],
        items: [{ kind: 'file', type: 'image/png', getAsFile }],
      },
    });

    expect(await screen.findByRole('img', { name: '图片' })).toBeInTheDocument();
    expect(getAsFile).not.toHaveBeenCalled();
    expect(fetchMock.mock.calls.filter(([path, init]) =>
      path === '/api/notes/images' && init?.method === 'POST')).toHaveLength(1);
  });

  it('在缩放且滚动后的画布按粘贴瞬间的鼠标位置插图', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 0 }],
      ['GET', '/api/notes', { items: [] }],
      ['POST', '/api/notes/images', { id: 'i1', url: '/test-image.png' }],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(screen.getByRole('button', { name: /写笔记/ }));
    const title = screen.getByRole('textbox', { name: '标题' });
    const editor = await screen.findByRole('textbox', { name: '笔记正文' });
    fireEvent.change(title, { target: { value: '我的笔记' } });
    vi.spyOn(editor, 'getBoundingClientRect').mockReturnValue(new DOMRect(40, -100, 550, 800));
    const originalHitTest = Object.getOwnPropertyDescriptor(document, 'elementFromPoint');
    Object.defineProperty(document, 'elementFromPoint', { configurable: true, value: () => editor });
    try {
      fireEvent.mouseMove(editor, { clientX: 150, clientY: 100 });
      fireEvent.paste(title, {
        clipboardData: { files: [new File(['fixture'], 'clipboard.png', { type: 'image/png' })] },
      });
      fireEvent.mouseMove(editor, { clientX: 200, clientY: 150 });

      const image = await screen.findByRole('img', { name: '图片' });
      const frame = image.closest('[data-free-image="true"]') as HTMLElement;
      expect(frame.style.getPropertyValue('--free-image-x')).toBe('40%');
      expect(frame.style.getPropertyValue('--free-image-y')).toBe('400px');
      expect(title).toHaveValue('我的笔记');
      expect(title).toHaveFocus();
    } finally {
      if (originalHitTest) Object.defineProperty(document, 'elementFromPoint', originalHitTest);
      else Reflect.deleteProperty(document, 'elementFromPoint');
    }
  });

  it('正文行的空白处单击保留光标，双击在当前位置创建文本框', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const note = {
      id: 'n1', title: '长笔记', body: '<p>正文</p>'.repeat(60), bodyFormat: 'html',
      source: 'user', notebookId: null,
    };
    mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 1 }],
      ['GET', '/api/notes', { items: [note] }],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(await screen.findByText(note.title));
    fireEvent.click(screen.getByRole('button', { name: '编辑' }));
    const editor = await screen.findByRole('textbox', { name: '笔记正文' });
    vi.spyOn(editor, 'getBoundingClientRect').mockReturnValue(new DOMRect(40, -1200, 1100, 1800));
    const paragraph = editor.querySelector('p:last-child')!;
    const createRange = document.createRange.bind(document);
    const rangeSpy = vi.spyOn(document, 'createRange').mockImplementation(() =>
      Object.assign(createRange(), { getClientRects: () => [new DOMRect(40, 490, 36, 20)] }),
    );
    try {
      fireEvent.doubleClick(paragraph, { clientX: 53, clientY: 500 });
      expect(editor.querySelector('.node-noteTextBox')).toBeNull();

      const blank = { clientX: 340, clientY: 500 };
      expect(fireEvent.mouseDown(paragraph, blank)).toBe(false);
      expect(editor.querySelector('.node-noteTextBox')).toBeNull();
      fireEvent.doubleClick(paragraph, blank);

      const box = editor.querySelector<HTMLElement>('.node-noteTextBox');
      expect(box?.style.getPropertyValue('--note-text-y')).toBe('1700px');
    } finally {
      rangeSpy.mockRestore();
    }
  });

  it('编辑已有笔记默认全屏，退出全屏保留同一个编辑器和未保存的内容', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const note = {
      id: 'n1', title: '已有笔记', body: '<p>原正文</p>', bodyFormat: 'html',
      source: 'user', notebookId: null, updatedAt: '2026-11-26T00:00:00Z',
    };
    mockFetch([
      ['GET', '/api/conversations', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 1 }],
      ['GET', '/api/notes', { items: [note] }],
    ]);
    render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(await screen.findByText(note.title));
    fireEvent.click(screen.getByRole('button', { name: '编辑' }));
    const title = screen.getByRole('textbox', { name: '标题' });
    const editor = await screen.findByRole('textbox', { name: '笔记正文' });
    expect(title.closest('main')).toHaveClass('notes-fullscreen');
    fireEvent.change(title, { target: { value: '还未保存的标题' } });
    expect(screen.getByRole('textbox', { name: '笔记正文' })).toBe(editor);
    expect(screen.getByRole('navigation', { name: '主导航' })).toBeInTheDocument();

    fireEvent.keyDown(title, { key: 'Escape' });
    expect(title.closest('main')).not.toHaveClass('notes-fullscreen');
    expect(title).toHaveValue('还未保存的标题');
    expect(screen.getByRole('textbox', { name: '笔记正文' })).toBe(editor);
    fireEvent.click(screen.getByRole('button', { name: '全屏' }));
    expect(title.closest('main')).toHaveClass('notes-fullscreen');
  });

  it('从笔记选区创建对话，刷新后继续确认并从讲解打开原笔记', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const excerpt = '线程是进程中的执行单元。';
    const note = {
      id: 'n1', title: '并发笔记', body: `<p>导言。</p><p>${excerpt}</p>`,
      bodyFormat: 'html', status: 'active', source: 'manual', termId: null,
      notebookId: null, updatedAt: '2026-11-25T00:00:00Z',
    };
    const conversations = {
      items: [{ id: 'c0', title: '另一个对话', messageCount: 0 },
        { id: 'c1', title: '学习：并发笔记', messageCount: 1 }], total: 2,
    };
    const noteSource = { noteId: 'n1', title: note.title, excerpt };
    const session = { sessionId: 's1', targetTermId: 't1', status: 'active',
      currentTermId: 't1', currentTermStatus: 'judging', pendingRecitationId: 'r1' };
    const handlers: Handler[] = [
      ['GET', '/api/conversations', conversations],
      ['POST', '/api/conversations', { id: 'c1', title: '学习：并发笔记' }],
      ['GET', '/api/conversations/c0/messages', { items: [] }],
      ['GET', '/api/notebooks', { items: [], unfiledCount: 1 }],
      ['GET', '/api/notes', { items: [note] }],
      ['GET', '/api/conversations/c1/messages', { items: [] }],
      ['GET', '/api/conversations/c1', { currentSessionId: null, noteSource }],
    ];
    const first = mockFetch(handlers);
    const view = render(<App />);
    fireEvent.click(screen.getByRole('button', { name: '笔记' }));
    fireEvent.click(await screen.findByText(note.title));
    const paragraph = await screen.findByText(excerpt);
    const range = document.createRange();
    range.selectNodeContents(paragraph);
    const selection = window.getSelection();
    selection?.removeAllRanges();
    selection?.addRange(range);
    fireEvent(document, new Event('selectionchange'));
    const studySelection = screen.getByRole('button', { name: '学习选中内容' });
    expect(studySelection).toBeEnabled();
    fireEvent.click(studySelection);
    expect(await screen.findByRole('button', { name: '原笔记 · 并发笔记' })).toBeInTheDocument();
    expect(first.mock.calls.some(([, init]) =>
      init?.body === JSON.stringify({ noteId: 'n1', excerpt }))).toBe(true);
    view.unmount();

    const second = mockFetch([
      ...handlers.filter(([, path]) => !path.includes('/c1') && path !== '/api/notes'),
      ['GET', '/api/notes', { items: [] }],
      ['GET', '/api/conversations/c1', { currentSessionId: 's1', noteSource }],
      ['GET', '/api/conversations/c1/messages', { items: [{
        id: 'm1', role: 'agent', content: '线程与进程共享一部分资源。',
        meta: JSON.stringify({ references: [{ noteId: 'n1', title: note.title }], lessonTermId: 't1',
          diagram: { knowledgeMap: '进程 → 线程', mechanismSteps: [{ id: 'step-1', text: '线程共享进程资源。' }],
            commentary: '线程与进程共享一部分资源。' } }),
      }] }],
      ['GET', '/api/sessions/s1', session],
      ['GET', '/api/terms/t1', { id: 't1', names: [{ display: '线程', kind: 'canonical' }] }],
      ['POST', '/api/conversations/respond/stream', () => dialogueStream({ action: 'workflow', studyAction: 'confirm' })],
      ['POST', '/api/terms/t1/confirm', { status: 'confirmed' }],
      ['POST', '/api/sessions/s1/next', { completed: true }],
      ['GET', '/api/notes/n1', note],
    ]);
    render(<App />);
    const confirm = await screen.findByRole('button', { name: /判定已通过/ });
    expect(screen.getByRole('region', { name: '机制图' })).toHaveTextContent('线程共享进程资源。');
    expect(confirm).toBeEnabled();
    fireEvent.click(confirm);
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText(/已确认掌握/)).toBeInTheDocument();
    expect(second.mock.calls.some(([, init]) =>
      init?.body === JSON.stringify({ recitationId: 'r1' }))).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: note.title }));
    expect(await screen.findByText(excerpt)).toBeInTheDocument();
  });

  it('刷新后可取消尚未处理的路径卡', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['GET', '/api/conversations', { items: [{ id: 'c1', title: '并发', messageCount: 1 }] }],
      ['GET', '/api/conversations/c1', { currentSessionId: null }],
      ['GET', '/api/conversations/c1/messages', { items: [{
        id: 'm1', role: 'plan', content: '路径：线程',
        meta: JSON.stringify({ goal: '线程', state: 'pending', restorable: true, plan: {
          goal: '线程', nodes: [{ name: '线程', status: 'unknown' }], edges: [], order: ['线程'],
        } }),
      }] }],
      ['PATCH', '/api/conversations/c1/messages/m1/plan-state', null],
    ]);
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: '先等等' }));
    expect(await screen.findByText('未采用。')).toBeInTheDocument();
    expect(fetchMock.mock.calls.some(([url, init]) =>
      String(url).endsWith('/m1/plan-state') && init?.method === 'PATCH')).toBe(true);
  });

  it('学习途中可以追问：答疑不改变进度', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    let draftAttempts = 0;
    const responses = [
      { action: 'reply', answer: '实体是文本里能指代某样东西的片段。', meta: '已记录节点纠正 v1' },
      { action: 'workflow', studyAction: 'recite' },
      { action: 'reply', answer: '我还不确定你这轮想问什么。' },
      { action: 'workflow', studyAction: 'note_current' },
      { action: 'workflow', studyAction: 'note_current' },
    ];
    const session = {
      sessionId: 's1', targetTermId: 't1', status: 'active',
      currentTermId: 't1', currentTermStatus: 'explained',
    };
    const fetchMock = mockFetch([
      ['GET', '/api/conversations', {
        items: [{ id: 'c1', title: '实体识别', updatedAt: '', messageCount: 2 }], total: 1,
      }],
      ['GET', '/api/conversations/c1', {
        id: 'c1', title: '实体识别', currentSessionId: 's1', lastRecitationId: null,
      }],
      ['GET', '/api/conversations/c1/messages', { items: [], total: 0 }],
      ['GET', '/api/sessions/s1', session],
      ['GET', '/api/terms/t1', {
        id: 't1', status: 'explained', definition: null,
        names: [{ display: '实体识别', kind: 'canonical' }],
      }],
      ['POST', '/api/conversations/respond/stream', () => dialogueStream({ ...responses.shift(), usage: [{
        role: 'node', tokens_in: 100, tokens_out: 10,
        context: { budget: 320000, system_tokens: 40, context_tokens: 30, history_tokens: 30 },
      }] })],
      ['POST', '/api/conversations/c1/messages', { id: 'saved-correction' }],
      ['POST', '/api/terms/t1/self-confirm', { status: 'confirmed' }],
      ['POST', '/api/terms/t1/restatement', { status: 'explained', missingElements: ['边界'] }],
      ['POST', '/api/sessions/s1/next', { completed: true }],
      ['POST', '/api/terms/t1/note-draft', () => {
        draftAttempts += 1;
        if (draftAttempts === 1) throw new TypeError('connection lost');
        return { noteId: 'n1', title: '实体识别草稿', body: '整理已讲过的内容', concepts: [], relations: [],
          usage: [{ role: 'note', tokens_in: 200, tokens_out: 40 }] };
      }],
    ]);

    render(<App />);
    // 等学习进度恢复完成（占位提示变成"复述"）
    const box = await screen.findByPlaceholderText(/直接提问、复述/);

    fireEvent.change(box, {
      target: { value: '第1步我懂了，我卡的是第2步的边界' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    expect(
      await screen.findByText('实体是文本里能指代某样东西的片段。'),
    ).toBeInTheDocument();
    expect(screen.getByText(/已记录节点纠正 v1/)).toBeInTheDocument();
    const urls = fetchMock.mock.calls.map((c) => String(c[0]));
    expect(urls.some((u) => u.includes('/ask') || u.includes('/study-intent'))).toBe(false);
    expect(urls.some((u) => u.includes('/restatement'))).toBe(false);
    const askCall = fetchMock.mock.calls.find(([url]) => String(url).endsWith('/respond/stream'));
    expect(JSON.parse(String(askCall?.[1]?.body))).toMatchObject({
      text: '第1步我懂了，我卡的是第2步的边界', sessionId: 's1',
    });
    fireEvent.change(box, { target: { value: '第一步标出候选片段，第二步判断这些片段的类型。' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText(/缺 边界/)).toBeInTheDocument();
    fireEvent.change(box, { target: { value: '嗯……' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText(/我还不确定你这轮/)).toBeInTheDocument();
    expect(fetchMock.mock.calls.filter(([url]) => String(url).includes('/restatement'))).toHaveLength(1);
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/note-draft'))).toBe(false);

    fireEvent.change(box, { target: { value: '可以，记入笔记吧' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText(/暂时没能获取笔记草稿/)).toBeInTheDocument();
    const operationId = sessionStorage.getItem('notes-agent.draft-operation:c1:t1');
    expect(operationId).toBeTruthy();
    fireEvent.change(box, { target: { value: '可以，记入笔记吧' } });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));
    expect(await screen.findByText('笔记草稿：实体识别草稿')).toBeInTheDocument();
    expect(screen.getByLabelText('查看最近模型用量')).toHaveTextContent('350 tok');
    expect(screen.getByText('笔记草稿生成')).toBeInTheDocument();
    const draftCalls = fetchMock.mock.calls.filter(([url]) => String(url).includes('/note-draft'));
    const noteIntents = fetchMock.mock.calls.filter(([url, init]) => String(url).endsWith('/respond/stream')
      && JSON.parse(String(init?.body)).text === '可以，记入笔记吧');
    expect(noteIntents).toHaveLength(2);
    expect(JSON.parse(String(noteIntents[0][1]?.body)).sessionId).toBe('s1');
    expect(draftCalls.map(([, init]) => new Headers(init?.headers).get('Idempotency-Key')))
      .toEqual([operationId, operationId]);
    expect(sessionStorage.getItem('notes-agent.draft-operation:c1:t1')).toBeNull();
    const selfConfirmButton = await screen.findByRole('button', { name: /我确实懂了/ });
    await waitFor(() => expect(selfConfirmButton).toBeEnabled());
    fireEvent.click(selfConfirmButton);
    expect(await screen.findByText(/学习完成。想深入了解/)).toBeInTheDocument();
    expect(fetchMock.mock.calls.filter(([url]) => String(url).includes('/note-draft'))).toHaveLength(2);
  });
});
