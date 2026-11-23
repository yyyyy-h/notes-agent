import { useEffect, useState } from 'react';
import { fetchHealth, type Health } from './api/health';

/**
 * 阶段 2 的骨架页面：只做一件事——证明前端与后端能通。
 *
 * 这里刻意没有任何业务逻辑：笔记、术语、学习会话都还没开始。
 */
export default function App() {
  const [health, setHealth] = useState<Health | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    fetchHealth(controller.signal)
      .then(setHealth)
      .catch((cause: unknown) => {
        if (cause instanceof DOMException && cause.name === 'AbortError') {
          return;
        }
        setError(cause instanceof Error ? cause.message : String(cause));
      });
    return () => controller.abort();
  }, []);

  return (
    <main className="app">
      <h1>笔记 + 学习 Agent</h1>
      <p className="hint">
        阶段 2 骨架：这一页只验证前后端连通。学习机制、术语节点、状态机都还没开始。
      </p>

      <section className="card">
        <h2>后端状态</h2>
        {error !== null && (
          <p className="error" role="alert">
            连接失败：{error}
          </p>
        )}
        {error === null && health === null && <p className="muted">检查中…</p>}
        {health !== null && (
          <dl>
            <dt>status</dt>
            <dd>
              <strong>{health.status}</strong>
            </dd>
            <dt>service</dt>
            <dd>{health.service}</dd>
            <dt>apiVersion</dt>
            <dd>{health.apiVersion}</dd>
          </dl>
        )}
      </section>
    </main>
  );
}
