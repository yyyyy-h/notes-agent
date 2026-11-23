import { useState } from 'react';
import { getToken, setToken } from './api/client';
import ChatView from './views/ChatView';
import DashboardView from './views/DashboardView';
import LoginView from './views/LoginView';

/**
 * 主界面就是**一个聊天框**；术语库是它的管理视图。
 *
 * 刻意不引入路由库：只有一个开关（M75）。
 */
export default function App() {
  const [loggedIn, setLoggedIn] = useState(getToken() !== null);
  const [view, setView] = useState<'chat' | 'terms'>('chat');

  if (!loggedIn) {
    return <LoginView onLoggedIn={() => setLoggedIn(true)} />;
  }

  return (
    <>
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
      ) : (
        <ChatView onOpenTerms={() => setView('terms')} />
      )}
    </>
  );
}
