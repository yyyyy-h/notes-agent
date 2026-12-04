import { useCallback, useEffect, useRef, useState } from 'react';
import { getToken, setToken, type Conversation } from './api/client';
import {
  createConversation,
  deleteConversation,
  listConversations,
} from './api/client';
import ChatView from './views/ChatView';
import LearningPreferencesDialog from './components/LearningPreferencesDialog';
import UserMemoryDialog from './components/UserMemoryDialog';
import AppRail, { type RailView } from './components/AppRail';
import ConversationSidebar, { ConversationSidebarToggle } from './views/ConversationSidebar';
import DashboardView from './views/DashboardView';
import LoginView from './views/LoginView';
import GraphView from './views/GraphView';
import NotesView from './views/NotesView';
import ReviewView from './views/ReviewView';

const ACTIVE_CONVERSATION_KEY = 'notes-agent.activeConversation';
const SIDEBAR_KEY = 'notes-agent.conversationSidebarCollapsed';
const MOBILE_LAYOUT = '(max-width: 720px)';

/**
 * 应用外壳：左侧对话列表 + 右侧聊天。术语库是它的管理视图。
 *
 * 会话存在服务端，换设备/刷新都能读回来（V8）。
 */
export default function App() {
  const [showPreferences, setShowPreferences] = useState(false);
  const [showMemory, setShowMemory] = useState(false);
  const [loggedIn, setLoggedIn] = useState(getToken() !== null);
  const [view, setView] = useState<RailView>('chat');
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [currentId, setCurrentId] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const submittedTurns = useRef(new Set<string>());
  const [showConversations, setShowConversations] = useState(false);
  const [mobileLayout, setMobileLayout] = useState(() => window.matchMedia?.(MOBILE_LAYOUT).matches ?? false);
  const [sidebarCollapsed, setSidebarCollapsed] = useState(() => {
    try {
      return localStorage.getItem(SIDEBAR_KEY) === 'true';
    } catch {
      return false;
    }
  });
  const sidebarVisible = mobileLayout ? showConversations : !sidebarCollapsed;
  const sidebarToggle = useRef<HTMLButtonElement>(null);
  const moveToggleFocus = useRef(false);
  const [openingNoteId, setOpeningNoteId] = useState<string | null>(null);

  useEffect(() => {
    const media = window.matchMedia?.(MOBILE_LAYOUT);
    if (!media) return;
    const update = () => setMobileLayout(media.matches);
    media.addEventListener('change', update);
    return () => media.removeEventListener('change', update);
  }, []);

  useEffect(() => {
    if (!moveToggleFocus.current) return;
    moveToggleFocus.current = false;
    sidebarToggle.current?.focus();
  }, [sidebarCollapsed]);

  function toggleSidebar() {
    if (mobileLayout) {
      setShowConversations((open) => !open);
      return;
    }
    const collapsed = !sidebarCollapsed;
    moveToggleFocus.current = true;
    setSidebarCollapsed(collapsed);
    try {
      localStorage.setItem(SIDEBAR_KEY, String(collapsed));
    } catch {
      // The toggle still works when browser storage is unavailable.
    }
  }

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
          const savedId = sessionStorage.getItem(ACTIVE_CONVERSATION_KEY);
          setCurrentId(items.find((item) => item.id === savedId)?.id ?? items[0].id);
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

  useEffect(() => {
    if (loggedIn && currentId !== null) {
      sessionStorage.setItem(ACTIVE_CONVERSATION_KEY, currentId);
    }
  }, [loggedIn, currentId]);

  async function studyExcerpt(noteId: string, excerpt: string) {
    const created = await createConversation(undefined, { noteId, excerpt });
    setCurrentId(created.id);
    setView('chat');
    void reload().catch(() => undefined);
  }

  async function newConversation() {
    setBusy(true);
    try {
      const created = await createConversation();
      await reload();
      setCurrentId(created.id);
      setShowConversations(false);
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

  function logout() {
    setToken(null);
    sessionStorage.removeItem(ACTIVE_CONVERSATION_KEY);
    setCurrentId(null);
    setLoggedIn(false);
  }

  if (!loggedIn) {
    return <LoginView onLoggedIn={() => setLoggedIn(true)} />;
  }

  return (
    <div className="shell">
      {showPreferences && <LearningPreferencesDialog onClose={() => setShowPreferences(false)} />}
      {showMemory && <UserMemoryDialog onClose={() => setShowMemory(false)}
        onOpenNote={(id) => { setShowMemory(false); setOpeningNoteId(id); setView('notes'); }}
        onOpenConversation={(id) => { setShowMemory(false); setCurrentId(id); setView('chat'); }} />}
      {/* 一级导航：知识库入口只在这里，不在对话侧栏、也不在页面右上角 */}
      <AppRail view={view} onChange={(next) => {
        setShowConversations(false);
        if (next !== 'notes') {
          setOpeningNoteId(null);
        }
        setView(next);
      }} />

      {/* 侧栏是"上下文相关"的：聊天时是对话列表，其它视图不占位 */}
      {view === 'chat' && (
        <ConversationSidebar
          conversations={conversations}
          currentId={currentId}
          visible={sidebarVisible}
          mobileOpen={mobileLayout && showConversations}
          headerAction={!mobileLayout && sidebarVisible && (
            <ConversationSidebarToggle ref={sidebarToggle} expanded onClick={toggleSidebar} />
          )}
          onSelect={(id) => {
            setCurrentId(id);
            setShowConversations(false);
            setView('chat');
          }}
          onNew={() => void newConversation()}
          onDelete={(id) => void removeConversation(id)}
          busy={busy}
        />
      )}

      <div className={`main-pane ${view === 'chat' ? '' : 'main-pane-scroll'}`}>
        {view !== 'chat' && (
          <div className="topbar"><button className="ghost" onClick={logout}>退出登录</button></div>
        )}
        {view === 'terms' ? (
          <DashboardView />
        ) : view === 'notes' ? (
          <NotesView key={openingNoteId ?? 'notes'} initialNoteId={openingNoteId} onStudyExcerpt={studyExcerpt} />
        ) : view === 'graph' ? (
          <GraphView />
        ) : view === 'review' ? (
          <ReviewView />
        ) : (
          <ChatView
            key={currentId ?? 'none'}
            conversationId={currentId}
            submittedTurns={submittedTurns.current}
            conversationTitle={conversations.find((item) => item.id === currentId)?.title}
            headerStart={(mobileLayout || !sidebarVisible) && (
              <ConversationSidebarToggle ref={sidebarToggle} expanded={sidebarVisible} onClick={toggleSidebar} />
            )}
            headerActions={(
              <>
                <button className="ghost" onClick={() => setShowPreferences(true)}>学习偏好</button>
                <button className="ghost" onClick={() => setShowMemory(true)}>Agent 记忆</button>
                <button className="ghost" onClick={logout}>退出登录</button>
              </>
            )}
            onConversationTouched={() => void reload().catch(() => undefined)}
            onOpenNote={(id) => {
              setOpeningNoteId(id);
              setView('notes');
            }}
          />
        )}
      </div>
    </div>
  );
}
