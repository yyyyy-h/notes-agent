import { useEffect, useState, type ReactNode, type Ref } from 'react';
import type { Conversation } from '../api/client';

export function ConversationSidebarToggle({ expanded, onClick, ref }: {
  expanded: boolean;
  onClick: () => void;
  ref: Ref<HTMLButtonElement>;
}) {
  const label = expanded ? '收起对话边栏' : '展开对话边栏';
  return (
    <button type="button" className="conversation-toggle" aria-expanded={expanded}
            aria-controls="conversation-sidebar" aria-label={label} title={label} onClick={onClick} ref={ref}>
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65"
           strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <rect x="3.5" y="4.5" width="17" height="15" rx="2.5" />
        <path d="M9 5v14" />
      </svg>
    </button>
  );
}

const groupLabels = ['今天', '昨天', '7 天内', '更早'] as const;

function localDay(date: Date) {
  return Date.UTC(date.getFullYear(), date.getMonth(), date.getDate()) / 86_400_000;
}

/** 左侧对话列表按本地日历和最后更新时间分组。 */
export default function ConversationSidebar({
  conversations,
  currentId,
  visible,
  mobileOpen,
  headerAction,
  onSelect,
  onNew,
  onDelete,
  busy,
}: {
  conversations: Conversation[];
  currentId: string | null;
  visible: boolean;
  mobileOpen: boolean;
  headerAction?: ReactNode;
  onSelect: (id: string) => void;
  onNew: () => void;
  onDelete: (id: string) => void;
  busy: boolean;
}) {
  const [today, setToday] = useState(() => localDay(new Date()));
  useEffect(() => {
    let timer: number;
    function syncDay() {
      window.clearTimeout(timer);
      const now = new Date();
      setToday(localDay(now));
      const midnight = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1);
      timer = window.setTimeout(syncDay, midnight.getTime() - now.getTime());
    }
    syncDay();
    document.addEventListener('visibilitychange', syncDay);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener('visibilitychange', syncDay);
    };
  }, []);

  const groups: Conversation[][] = groupLabels.map(() => []);
  for (const conversation of conversations) {
    const age = today - localDay(new Date(conversation.updatedAt));
    const index = age <= 0 ? 0 : age === 1 ? 1 : age < 7 ? 2 : 3;
    groups[index].push(conversation);
  }

  return (
    <aside id="conversation-sidebar" className={`sidebar${mobileOpen ? ' sidebar-open' : ''}`}
           inert={!visible} aria-hidden={!visible} aria-label="学习对话">
      <div className="sidebar-content">
        <div className="sidebar-heading">
          <h2>学习对话</h2>
          {headerAction}
        </div>
        <button className="new-chat" disabled={busy} onClick={onNew}>
          + 新对话
        </button>

        <div className="conv-list">
          {conversations.length === 0 && <p className="conv-empty">还没有对话</p>}
          {groups.map((group, index) => group.length > 0 && (
            <section key={groupLabels[index]} className="conv-group">
              <h3>{groupLabels[index]}</h3>
              <ul>
                {group.map((c) => (
                  <li key={c.id} className={c.id === currentId ? 'active' : undefined}>
                    <button className="conv-item" aria-current={c.id === currentId ? 'true' : undefined}
                            onClick={() => onSelect(c.id)} title={c.title}>
                      <span className="conv-title">{c.title}</span>
                    </button>
                    <button className="conv-delete" title="删除这个对话" disabled={busy}
                            onClick={() => onDelete(c.id)}>
                      ×
                    </button>
                  </li>
                ))}
              </ul>
            </section>
          ))}
        </div>
      </div>
    </aside>
  );
}
