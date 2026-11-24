import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import App from './App';

type Handler = [method: string, urlFragment: string, body: unknown, status?: number];

/** 流式讲解的 SSE 响应（增量 → 完成）。 */
const SSE_TEACH: string =
  'sse:event:delta\ndata:{"text":"幂等指同一请求"}\n\n'
  + 'event:delta\ndata:{"text":"重复执行对状态影响相同。"}\n\n'
  + 'event:done\ndata:{"status":"explained",'
  + '"explanation":"幂等指同一请求重复执行对状态影响相同。",'
  + '"newTerms":["进程"],"newTermCount":1}\n\n';

/** 简易路由式假 fetch：按「方法 + URL 片段」匹配，**最长片段优先**。 */
function mockFetch(handlers: Handler[]) {
  const ordered = [...handlers].sort((a, b) => b[1].length - a[1].length);
  const fn = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    for (const [m, fragment, body, status = 200] of ordered) {
      if (m === method && url.includes(fragment)) {
        // 以 sse: 开头表示"这是 SSE 原始响应"
        if (typeof body === 'string' && body.startsWith('sse:')) {
          return new Response(body.slice(4), {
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
    mockFetch([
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
      ['GET', '/api/terms/t1/teach/stream', SSE_TEACH],
      ['GET', '/api/sessions/s1', session],
      ['GET', '/api/terms/t1', { ...term, status: 'explained' }],
    ]);

    render(<App />);
    fireEvent.change(screen.getByPlaceholderText(/说一个想学的知识点/), {
      target: { value: '我想学幂等' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    // ① 先出路径卡，等你点头
    expect(await screen.findByText(/为了学会「幂等」/)).toBeInTheDocument();
    // 路径图（SVG）+ 顺序列表里都会出现节点名
    expect(screen.getAllByText('重试').length).toBeGreaterThan(0);

    // ② 点头后才落库并开始讲解
    fireEvent.click(screen.getByRole('button', { name: /就这样/ }));

    expect(
      await screen.findByText('幂等指同一请求重复执行对状态影响相同。', {}, { timeout: 4000 }),
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByText(/本段引入新术语：进程/)).toBeInTheDocument(),
    );
  });

  it('路径卡可以点「先等等」取消，不落库', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
    const fetchMock = mockFetch([
      ['POST', '/api/goals/propose', {
        goal: '幂等',
        plan: { goal: '幂等', nodes: [{ name: '幂等', status: 'unknown', why: '目标' }], edges: [], order: ['幂等'], rationale: '' },
      }],
    ]);

    render(<App />);
    fireEvent.change(screen.getByPlaceholderText(/说一个想学的知识点/), {
      target: { value: '我想学幂等' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    fireEvent.click(await screen.findByRole('button', { name: '先等等' }));

    await waitFor(() => expect(screen.getByText('未采用。')).toBeInTheDocument());
    // 只有一次 propose 调用，没有 apply
    const calls = fetchMock.mock.calls.map((c) => String(c[0]));
    expect(calls.some((u) => u.includes('/api/goals/apply'))).toBe(false);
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
    expect(await screen.findByText('线程学习')).toBeInTheDocument();
    expect(screen.getByText('求导是什么')).toBeInTheDocument();

    // 点第二个 → 读回它的消息
    fireEvent.click(screen.getByText('求导是什么'));
    expect(await screen.findByText('求导是什么', { selector: '.msg-body' })).toBeInTheDocument();
  });

  it('学习途中可以追问：答疑不改变进度', async () => {
    sessionStorage.setItem('notes-agent.token', 't-1');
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
      ['POST', '/api/terms/t1/ask', {
        termId: 't1', status: 'answered',
        answer: '实体是文本里能指代某样东西的片段。', newTerms: [],
      }],
    ]);

    render(<App />);
    // 等学习进度恢复完成（占位提示变成"复述"）
    const box = await screen.findByPlaceholderText(/复述一遍/);

    fireEvent.change(box, {
      target: { value: '为什么实体要分类型？' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    expect(
      await screen.findByText('实体是文本里能指代某样东西的片段。'),
    ).toBeInTheDocument();
    // 走的是答疑接口，不是复述接口
    const urls = fetchMock.mock.calls.map((c) => String(c[0]));
    expect(urls.some((u) => u.includes('/ask'))).toBe(true);
    expect(urls.some((u) => u.includes('/restatement'))).toBe(false);
  });
});
