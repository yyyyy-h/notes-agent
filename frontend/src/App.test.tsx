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
      ['GET', '/api/terms/lookup', { code: 'TERM_NOT_FOUND', message: '术语不存在' }, 404],
      ['POST', '/api/terms', term],
      ['POST', '/api/queue', { termId: 't1', position: 1 }],
      ['POST', '/api/sessions', session],
      ['GET', '/api/terms/t1/teach/stream', SSE_TEACH],
      ['GET', '/api/sessions/s1', session],
      ['GET', '/api/terms/t1', { ...term, status: 'explained' }],
    ]);

    render(<App />);
    fireEvent.change(screen.getByPlaceholderText(/输入你想学的知识点/), {
      target: { value: '我想学幂等' },
    });
    fireEvent.click(screen.getByRole('button', { name: '发送' }));

    expect(
      await screen.findByText('幂等指同一请求重复执行对状态影响相同。', {}, { timeout: 4000 }),
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByText(/本段引入新术语：进程/)).toBeInTheDocument(),
    );
  });
});
