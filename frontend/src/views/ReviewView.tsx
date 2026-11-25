import { useEffect, useState } from 'react';
import { weeklyReview, type WeeklyReview } from '../api/client';

/**
 * 复盘周报：数字来自内核的确定性统计（不调模型）。
 *
 * 为什么强调确定性：
 * · "我学了几个、掌握了几个"必须可信，不能由模型编；
 * · 同一份数据任何人算都一样，方便和上周对比。
 */
export default function ReviewView({ onBack }: { onBack: () => void }) {
  const [data, setData] = useState<WeeklyReview | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    void (async () => {
      try {
        setData(await weeklyReview());
      } catch (cause) {
        setError(cause instanceof Error ? cause.message : String(cause));
      }
    })();
  }, []);

  if (error !== null) {
    return (
      <main className="app wide notes-page">
        <p className="error" role="alert">{error}</p>
        <button className="ghost" onClick={onBack}>回到对话</button>
      </main>
    );
  }

  if (data === null) {
    return (
      <main className="app wide notes-page">
        <p className="muted">加载中…</p>
      </main>
    );
  }

  const passRate =
    data.stats.judgements === 0
      ? '—'
      : `${Math.round((data.stats.judgementsPassed / data.stats.judgements) * 100)}%`;

  return (
    <main className="app wide notes-page">
      <div className="row space-between" style={{ marginBottom: 16 }}>
        <div>
          <div className="eyebrow">复盘</div>
          <h1>最近 {data.days} 天</h1>
        </div>
        <button className="ghost" onClick={onBack}>
          回到对话
        </button>
      </div>

      <div className="card review-headline">{data.headline}</div>

      <div className="review-stats">
        <div className="review-stat">
          <div className="review-number">{data.newTerms.length}</div>
          <div className="muted">新接触概念</div>
        </div>
        <div className="review-stat">
          <div className="review-number">{data.masteredThisWeek.length}</div>
          <div className="muted">本周掌握</div>
        </div>
        <div className="review-stat">
          <div className="review-number">{data.stats.explanations}</div>
          <div className="muted">讲解次数</div>
        </div>
        <div className="review-stat">
          <div className="review-number">{data.stats.restatements}</div>
          <div className="muted">复述次数</div>
        </div>
        <div className="review-stat">
          <div className="review-number">{passRate}</div>
          <div className="muted">判定通过率</div>
        </div>
        <div className="review-stat">
          <div className="review-number">{data.stats.notesAdded}</div>
          <div className="muted">新增笔记</div>
        </div>
      </div>

      <div className="card">
        <h2>本周掌握（{data.masteredThisWeek.length}）</h2>
        {data.masteredThisWeek.length === 0 ? (
          <p className="muted">这周还没有确认掌握的节点。</p>
        ) : (
          <div className="chip-row">
            {data.masteredThisWeek.map((t) => (
              <span key={t} className="chip chip-ok">{t}</span>
            ))}
          </div>
        )}
        <p className="muted" style={{ marginTop: 8 }}>
          累计已掌握 {data.masteredTotal} 个
        </p>
      </div>

      <div className="card">
        <h2>新接触（{data.newTerms.length}）</h2>
        {data.newTerms.length === 0 ? (
          <p className="muted">这周没接触新概念。</p>
        ) : (
          <div className="chip-row">
            {data.newTerms.map((t) => (
              <span key={t} className="chip">{t}</span>
            ))}
          </div>
        )}
      </div>

      <div className="card">
        <h2>卡住的（{data.stuck.length}）</h2>
        {data.stuck.length === 0 ? (
          <p className="muted">没有卡住的节点。</p>
        ) : (
          <ul className="review-list">
            {data.stuck.map((t) => (
              <li key={t}>{t}</li>
            ))}
          </ul>
        )}
      </div>

      <div className="card">
        <h2>下一步建议（{data.nextUp.length}）</h2>
        {data.nextUp.length === 0 ? (
          <p className="muted">待解释队列是空的——可以去学新东西了。</p>
        ) : (
          <ul className="review-list">
            {data.nextUp.map((t) => (
              <li key={t}>{t}</li>
            ))}
          </ul>
        )}
      </div>
    </main>
  );
}
