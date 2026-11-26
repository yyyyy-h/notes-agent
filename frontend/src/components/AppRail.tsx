import { useEffect, useRef, useState, type ReactNode } from 'react';
import { readTheme, saveTheme, type Theme } from '../theme';

/**
 * 左侧一级导航栏（rail）。
 *
 * 设计约定：
 * · 只放"去哪"（对话 / 笔记 / 图谱 / 复盘 / 术语库），不放系统操作；
 * · 知识库入口**只在这里**，不再出现在对话侧栏或页面右上角（避免重复入口）；
 * · 图标用内联 SVG：比 emoji 一致，不额外引依赖。
 */
export type RailView = 'chat' | 'notes' | 'graph' | 'review' | 'terms';

type Item = { view: RailView; label: string; icon: ReactNode };

const CHAT = (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <path d="M4 5h16a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H9l-5 4v-4H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2z" />
  </svg>
);

const NOTE = (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <path d="M6 2h9l5 5v13a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2z" />
    <path d="M14 2v6h6" fill="none" stroke="currentColor" strokeWidth="1.6" />
  </svg>
);

const GRAPH = (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <circle cx="6" cy="6" r="3" />
    <circle cx="18" cy="8" r="3" />
    <circle cx="12" cy="18" r="3" />
    <path d="M8.2 7.6 15 9.4M7.6 8.7l3.2 6.6M16.6 10.7l-3.2 5.4"
          fill="none" stroke="currentColor" strokeWidth="1.6" />
  </svg>
);

const REVIEW = (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <rect x="3" y="4" width="18" height="17" rx="2" />
    <path d="M3 9h18M8 2v4M16 2v4" fill="none" stroke="currentColor" strokeWidth="1.6" />
    <path d="M8 13l2.5 2.5L16 11" fill="none" stroke="currentColor" strokeWidth="2" />
  </svg>
);

const TERM = (
  <svg viewBox="0 0 24 24" aria-hidden="true">
    <path d="M4 5a2 2 0 0 1 2-2h13v18H6a2 2 0 0 1-2-2z" />
    <path d="M8 7h7M8 11h7M8 15h4" fill="none" stroke="currentColor" strokeWidth="1.6" />
  </svg>
);

const ITEMS: Item[] = [
  { view: 'chat', label: '对话', icon: CHAT },
  { view: 'notes', label: '笔记', icon: NOTE },
  { view: 'graph', label: '图谱', icon: GRAPH },
  { view: 'review', label: '复盘', icon: REVIEW },
  { view: 'terms', label: '术语库', icon: TERM },
];

const THEMES: { value: Theme; label: string }[] = [
  { value: 'paper', label: '纸感' },
  { value: 'blue', label: '蓝色' },
  { value: 'dark', label: '深色' },
];

export default function AppRail({
  view,
  onChange,
}: {
  view: RailView;
  onChange: (view: RailView) => void;
}) {
  const [theme, setTheme] = useState(() => readTheme());
  const [systemDark, setSystemDark] = useState(() =>
    window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? false,
  );
  const trigger = useRef<HTMLButtonElement>(null);
  const popover = useRef<HTMLDivElement>(null);
  const currentTheme = theme ?? (systemDark ? 'dark' : 'paper');

  useEffect(() => {
    const media = window.matchMedia?.('(prefers-color-scheme: dark)');
    if (!media) return;
    const update = () => setSystemDark(media.matches);
    media.addEventListener('change', update);
    return () => media.removeEventListener('change', update);
  }, []);

  function selectTheme(value: Theme) {
    saveTheme(value);
    setTheme(value);
    popover.current?.hidePopover();
    trigger.current?.focus();
  }

  return (
    <nav className="rail" aria-label="主导航">
      <button type="button" className="rail-logo" ref={trigger} aria-label="切换主题"
              title="切换主题" popoverTarget="theme-picker">N</button>
      <div id="theme-picker" ref={popover} className="theme-picker" popover="auto"
           role="group" aria-labelledby="theme-picker-label">
        <div id="theme-picker-label" className="theme-picker-label">主题</div>
        {THEMES.map(({ value, label }) => (
          <button type="button" className="theme-option" key={value}
                  aria-pressed={currentTheme === value} onClick={() => selectTheme(value)}>
            <span className={`theme-swatch theme-swatch-${value}`} aria-hidden="true" />
            {label}
            {currentTheme === value && <span className="theme-check" aria-hidden="true">✓</span>}
          </button>
        ))}
      </div>
      {ITEMS.map((item) => (
        <button
          key={item.view}
          className={`rail-item ${view === item.view ? 'active' : ''}`}
          title={item.label}
          aria-label={item.label}
          aria-current={view === item.view ? 'page' : undefined}
          onClick={() => onChange(item.view)}
        >
          {item.icon}
          <span aria-hidden="true">{item.label}</span>
        </button>
      ))}
    </nav>
  );
}
