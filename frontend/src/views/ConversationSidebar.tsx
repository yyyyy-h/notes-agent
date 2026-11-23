import type { Conversation } from '../api/client';

/** 左侧对话列表：像网页版助手那样，可以开多个对话。 */
export default function ConversationSidebar({
  conversations,
  currentId,
  onSelect,
  onNew,
  onDelete,
  busy,
}: {
  conversations: Conversation[];
  currentId: string | null;
  onSelect: (id: string) => void;
  onNew: () => void;
  onDelete: (id: string) => void;
  busy: boolean;
}) {
  return (
    <aside className="sidebar">
      <button className="new-chat" disabled={busy} onClick={onNew}>
        + 新对话
      </button>

      <ul className="conv-list">
        {conversations.map((c) => (
          <li key={c.id} className={c.id === currentId ? 'active' : undefined}>
            <button className="conv-item" onClick={() => onSelect(c.id)} title={c.title}>
              <span className="conv-title">{c.title}</span>
              <span className="conv-count">{c.messageCount}</span>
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
