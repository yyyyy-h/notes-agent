import { useEffect, useRef, useState } from 'react';
import {
  getLearningPreferences, getLearningPreferenceSuggestions, saveLearningPreferences,
  type LearningPreferences, type LearningPreferenceSuggestion,
} from '../api/client';

const fields = [
  { key: 'structure', label: '讲解结构', example: '先看知识地图，再讲各节点的关系' },
  { key: 'examples', label: '例子偏好', example: '尽量沿用同一个具体场景' },
  { key: 'pace', label: '学习节奏', example: '遇到卡点再展开必要的前置' },
] as const;

export default function LearningPreferencesDialog({ onClose }: { onClose: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [value, setValue] = useState<LearningPreferences>();
  const [suggestions, setSuggestions] = useState<LearningPreferenceSuggestion[]>([]);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => {
    dialog.current?.showModal();
    let active = true;
    void getLearningPreferences().then((loaded) => {
      if (active) setValue(loaded);
    }, () => {
      if (active) setError('暂时无法载入学习偏好。');
    });
    void getLearningPreferenceSuggestions().then((items) => {
      if (active) setSuggestions(items);
    }, () => undefined);
    return () => { active = false; };
  }, []);

  async function save() {
    if (!value || saving) return;
    setSaving(true);
    setError('');
    try {
      await saveLearningPreferences(value);
      onClose();
    } catch {
      setError('保存失败，请重试。');
      setSaving(false);
    }
  }

  return (
    <dialog className="learning-preferences-dialog" ref={dialog} aria-labelledby="learning-preferences-title"
      onClose={onClose}>
      <form onSubmit={(event) => { event.preventDefault(); void save(); }}>
        <h2 id="learning-preferences-title">学习偏好</h2>
        <p>保存后供不同对话的 Agent 使用。留空可清除对应偏好。</p>
        {value ? fields.map(({ key, label, example }) => (
          <label key={key}>
            {label}
            <textarea rows={2} maxLength={300} placeholder={example} value={value[key]} disabled={saving}
              onChange={(event) => setValue({ ...value, [key]: event.target.value })} />
          </label>
        )) : !error && <p role="status">正在读取偏好…</p>}
        {value && suggestions.filter((item) => !value[item.field]?.trim()).map((item) => (
          <details className="learning-preference-suggestion" key={item.text}>
            <summary>{item.text} · 来自 {item.conversations} 段对话</summary>
            {item.evidence.map((quote, index) => <blockquote key={index}>{quote}</blockquote>)}
            <button type="button" className="ghost" disabled={saving}
              onClick={() => setValue({ ...value, [item.field]: item.text })}>填入偏好</button>
          </details>
        ))}
        {error && <p role="alert">{error}</p>}
        <div className="learning-preferences-actions">
          <button type="button" className="ghost" onClick={onClose}>取消</button>
          <button type="submit" disabled={!value || saving}>{saving ? '正在保存…' : '保存'}</button>
        </div>
      </form>
    </dialog>
  );
}
