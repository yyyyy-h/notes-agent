import { useState } from 'react';
import { getToken, setToken } from './api/client';
import DashboardView from './views/DashboardView';
import LoginView from './views/LoginView';
import SessionView from './views/SessionView';

/**
 * 极简路由：登录 → 术语台 → 学习会话。
 *
 * 刻意不引入路由库：现在只有三个界面，多加一个依赖不值得（规则 4）。
 */
export default function App() {
  const [loggedIn, setLoggedIn] = useState(getToken() !== null);
  const [sessionId, setSessionId] = useState<string | null>(null);

  if (!loggedIn) {
    return <LoginView onLoggedIn={() => setLoggedIn(true)} />;
  }

  if (sessionId !== null) {
    return <SessionView sessionId={sessionId} onExit={() => setSessionId(null)} />;
  }

  return (
    <div>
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
      <DashboardView onStartSession={setSessionId} />
    </div>
  );
}
