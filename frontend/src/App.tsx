import { useCallback, useEffect, useState } from 'react';
import { getToken, setToken, type Conversation } from './api/client';
import {
  createConversation,
  deleteConversation,
  listConversations,
} from './api/client';
import ChatView from './views/ChatView';
import ConversationSidebar from './views/ConversationSidebar';
import DashboardView from './views/DashboardView';
import LoginView from './views/LoginView';
import GraphView from './views/GraphView';
import NotesView from './views/NotesView';
import ReviewView from './views/ReviewView';

/**
 * 应用外壳：左侧对话列表 + 右侧聊天。术语库是它的管理视图。
 *
 * 会话存在服务端，换设备/刷新都能读回来（V8）。
 */
export default function App() {
  const [loggedIn, setLoggedIn] = useState(getToken() !== null);
  const [view, setView] = useState<'chat' | 'terms' | 'notes' | 'graph' | 'review'>('chat');
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [currentId, setCurrentId] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async (): Promise<Conversation[]> => {
    const result = await listConversations();
    setConversations(result.items);
    return result.items;
  }, []);

  // 登录后加载对话；没有就建一个空的
  useEffect(() => {
    if (!loggedIn) {
      return;
    }
    void (async () => {
      try {
        const items = await reload();
        if (items.length > 0) {
          setCurrentId(items[0].id);
        } else {
          const created = await createConversation();
          setCurrentId(created.id);
          await reload();
        }
      } catch {
        // 拉不到对话不应该阻塞聊天（例如接口暂时不可用）
        setCurrentId(null);
      }
    })();
  }, [loggedIn, reload]);

  async function newConversation() {
    setBusy(true);
    try {
      const created = await createConversation();
      await reload();
      setCurrentId(created.id);
      setView('chat');
    } finally {
      setBusy(false);
    }
  }

  async function removeConversation(id: string) {
    setBusy(true);
    try {
      await deleteConversation(id);
      const items = await reload();
      if (id === currentId) {
        setCurrentId(items.length > 0 ? items[0].id : null);
        if (items.length === 0) {
          const created = await createConversation();
          setCurrentId(created.id);
          await reload();
        }
      }
    } catch {
      // 忽略：UI 不因删除失败而崩
    } finally {
      setBusy(false);
    }
  }

  if (!loggedIn) {
    return <LoginView onLoggedIn={() => setLoggedIn(true)} />;
  }

  return (
    <div className={`shell ${view === 'chat' ? '' : 'shell-knowledge'}`}>
      {/* 知识视图（笔记/图谱/复盘/术语库）不显示对话列表：它在这里只是噪音 */}
      {view === 'chat' && (
        <ConversationSidebar
        conversations={conversations}
        currentId={currentId}
        onSelect={(id) => {
          setCurrentId(id);
          setView('chat');
        }}
        onNew={() => void newConversation()}
        onDelete={(id) => void removeConversation(id)}
          busy={busy}
        />
      )}

      <div className={`main-pane ${view === 'chat' ? '' : 'main-pane-scroll'}`}>
        <div className="topbar">
          <button
            className="ghost"
            onClick={() => {
              setToken(null);
              setLoggedIn(false);
            }}
          >
            退出登录
          </button>
        </div>
        {view === 'terms' ? (
          <DashboardView onBack={() => setView('chat')} />
        ) : view === 'notes' ? (
          <NotesView onBack={() => setView('chat')} />
        ) : view === 'graph' ? (
          <GraphView onBack={() => setView('chat')} />
        ) : view === 'review' ? (
          <ReviewView onBack={() => setView('chat')} />
        ) : (
          <ChatView
            key={currentId ?? 'none'}
            conversationId={currentId}
            onConversationTouched={() => void reload()}
            onOpenTerms={() => setView('terms')}
            onOpenNotes={() => setView('notes')}
            onOpenGraph={() => setView('graph')}
            onOpenReview={() => setView('review')}
          />
        )}
      </div>
    </div>
  );
}
