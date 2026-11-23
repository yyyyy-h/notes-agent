import { render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import App from './App';

describe('App', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('后端可用时展示健康状态', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: true,
        json: async () => ({ status: 'UP', service: 'notes-agent', apiVersion: 'v1' }),
      }),
    );

    render(<App />);

    expect(await screen.findByText('UP')).toBeInTheDocument();
    expect(screen.getByText('notes-agent')).toBeInTheDocument();
  });

  it('后端不可用时给出错误提示，而不是静默空白', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('网络断了')));

    render(<App />);

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('连接失败');
  });

  it('非 2xx 响应也要报错', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 500 }));

    render(<App />);

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('HTTP 500');
  });
});
