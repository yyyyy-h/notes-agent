import type { Conversation } from '../api/client';

/** 左侧对话列表：像网页版助手那样，可以开多个对话。 */
export default function ConversationSidebar({
  conversations,
  currentId,
  mobileOpen,
  onSelect,
  onNew,
  onDelete,
  busy,
}: {
  conversations: Conversation[];
  currentId: string | null;
  mobileOpen: boolean;
  onSelect: (id: string) => void;
  onNew: () => void;
  onDelete: (id: string) => void;
  busy: boolean;
}) {
  return (
    <aside id="conversation-sidebar" className={`sidebar${mobileOpen ? ' sidebar-open' : ''}`}
           aria-label="学习对话">
      <h2>学习对话</h2>
      <button className="new-chat" disabled={busy} onClick={onNew}>
        + 新对话
      </button>

      <ul className="conv-list">
        {conversations.map((c) => (
          <li key={c.id} className={c.id === currentId ? 'active' : undefined}>
            <button className="conv-item" aria-current={c.id === currentId ? 'true' : undefined}
                    onClick={() => onSelect(c.id)} title={c.title}>
              <span className="conv-title">{c.title}</span>
            </button>
            <button
              className="conv-delete"
              title="删除这个对话"
              disabled={busy}
              onClick={() => onDelete(c.id)}
            >
              ×
            </button>
          </li>
        ))}
        {conversations.length === 0 && <li className="conv-empty">还没有对话</li>}
      </ul>
    </aside>
  );
}
