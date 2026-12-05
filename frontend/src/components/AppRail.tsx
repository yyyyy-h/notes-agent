import { useState } from 'react';
import { BookOpen, ChevronRight, FolderOpen, MessageCircle, Moon, Network, NotebookText, CalendarDays, Sun, UserRound } from 'lucide-react';
import { readTheme, saveTheme } from '../theme';

export type RailView = 'chat' | 'notes' | 'library' | 'graph' | 'review' | 'terms' | 'profile';

const entries = {
  chat: { label: '对话', Icon: MessageCircle },
  notes: { label: '笔记', Icon: NotebookText },
  library: { label: '知识库', Icon: FolderOpen },
  graph: { label: '图谱', Icon: Network },
  review: { label: '复盘', Icon: CalendarDays },
  terms: { label: '术语库', Icon: BookOpen },
  profile: { label: '个人画像', Icon: UserRound },
} as const;

type Props = { view: RailView; onChange: (view: RailView) => void };

export function WorkspaceMark() {
  return <img className="workspace-mark" src="/a-sage-icon.png?v=3" alt="" width={28} height={28} />;
}

export function WorkspaceAppearance() {
  const [dark, setDark] = useState(() => readTheme() === 'dark'
    || (readTheme() === null && !!window.matchMedia?.('(prefers-color-scheme: dark)').matches));
  const label = dark ? '切换为浅色' : '切换为深色';
  const Icon = dark ? Sun : Moon;
  return <button type="button" className="workspace-icon-button" aria-label={label} title={label} onClick={() => {
    saveTheme(dark ? 'paper' : 'dark');
    setDark(!dark);
  }}><Icon size={16} strokeWidth={1.65} aria-hidden="true" /></button>;
}

export function WorkspaceLinks({ view, onChange }: Props) {
  function links(pages: RailView[]) {
    return pages.map((page) => {
      const { label, Icon } = entries[page];
      return <button key={page} type="button" className="workspace-nav-item"
        aria-current={page === view ? 'page' : undefined} onClick={() => onChange(page)}>
        <Icon size={16} strokeWidth={1.7} aria-hidden="true" />{label}
      </button>;
    });
  }
  return (
    <nav aria-label="主导航" className="grid gap-1">
      <details open>
        <summary className="workspace-nav-group"><ChevronRight size={14} aria-hidden="true" />资料</summary>
        <div className="workspace-nav-children">{links(['library', 'notes'])}</div>
      </details>
      <details open>
        <summary className="workspace-nav-group"><ChevronRight size={14} aria-hidden="true" />学习工具</summary>
        <div className="workspace-nav-children">{links(['graph', 'review', 'terms'])}</div>
      </details>
      {links(['profile'])}
    </nav>
  );
}

export default function AppRail({ view, onChange, onAccount }: Props & { onAccount: () => void }) {
  return (
    <nav className="workspace-compact flex shrink-0 flex-col items-center gap-2 border-r px-2 py-4" aria-label="主导航">
      <WorkspaceMark />
      {Object.entries(entries).map(([key, { label, Icon }]) => (
        <button type="button" key={key} className="workspace-icon-button" title={label} aria-label={label}
          aria-current={view === key ? 'page' : undefined} onClick={() => onChange(key as RailView)}>
          <Icon size={18} strokeWidth={1.7} aria-hidden="true" />
        </button>
      ))}
      <div className="workspace-compact-appearance"><WorkspaceAppearance /></div>
      <button type="button" className="workspace-icon-button" aria-haspopup="dialog" aria-label="用户中心" title="用户中心"
        onClick={onAccount}><UserRound size={18} strokeWidth={1.7} aria-hidden="true" /></button>
    </nav>
  );
}
