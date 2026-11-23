import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import App from './App';

/** 按 URL 分发的假 fetch。 */
function mockFetch(routes: Record<string, unknown>) {
  const fn = vi.fn(async (input: RequestInfo | URL) => {
    const url = typeof input === 'string' ? input : String(input);
    for (const [fragment, body] of Object.entries(routes)) {
      if (url.includes(fragment)) {
        return new Response(JSON.stringify(body), {
          status: 200,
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

const term = (name: string, status = 'unknown') => ({
  id: `id-${name}`,
  status,
  definition: null,
  names: [{ display: name, kind: 'canonical' }],
});

describe('App', () => {
  beforeEach(() => {
    sessionStorage.clear();
  });

  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it('未登录时显示登录表单（注册已关闭的提示也在）', () => {
    render(<App />);
    expect(screen.getByRole('button', { name: '登录' })).toBeInTheDocument();
    expect(screen.getByText(/注册已关闭/)).toBeInTheDocument();
  });

  it('登录成功后进入术语台并列出术语', async () => {
    mockFetch({
      '/api/auth/login': { token: 't-1', user: { id: 'u1', username: 'demo' } },
      '/api/terms': { items: [term('幂等', 'queued')], total: 1 },
    });

    render(<App />);
    fireEvent.change(screen.getByLabelText('用户名'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('密码'), { target: { value: 'pass-1234' } });
    fireEvent.click(screen.getByRole('button', { name: '登录' }));

    expect(await screen.findByText('幂等')).toBeInTheDocument();
    expect(screen.getByText('queued')).toBeInTheDocument();
    expect(sessionStorage.getItem('notes-agent.token')).toBe('t-1');
  });

  it('没有术语时给出空态提示', async () => {
    mockFetch({
      '/api/auth/login': { token: 't-2', user: { id: 'u1', username: 'demo' } },
      '/api/terms': { items: [], total: 0 },
    });

    render(<App />);
    fireEvent.change(screen.getByLabelText('用户名'), { target: { value: 'demo' } });
    fireEvent.change(screen.getByLabelText('密码'), { target: { value: 'pass-1234' } });
    fireEvent.click(screen.getByRole('button', { name: '登录' }));

    await waitFor(() =>
      expect(screen.getByText('还没有术语。先建一个。')).toBeInTheDocument(),
    );
  });

  it('登录失败时显示后端错误信息，不静默', async () => {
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
});
