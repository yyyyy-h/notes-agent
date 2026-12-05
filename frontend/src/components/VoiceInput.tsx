import { useEffect, useRef, useState } from 'react';
import { Mic, Square } from 'lucide-react';

type Recognition = {
  lang: string;
  continuous: boolean;
  interimResults: boolean;
  onresult: ((event: { resultIndex: number; results: ArrayLike<{ isFinal: boolean; 0: { transcript: string } }> }) => void) | null;
  onend: (() => void) | null;
  onerror: ((event: { error: string }) => void) | null;
  start: () => void;
  stop: () => void;
  abort: () => void;
};

export default function VoiceInput({ disabled, onText }: { disabled: boolean; onText: (text: string) => void }) {
  const recognition = useRef<Recognition | null>(null);
  const [listening, setListening] = useState(false);
  const [error, setError] = useState('');

  useEffect(() => () => {
    const active = recognition.current;
    if (!active) return;
    active.onend = active.onerror = active.onresult = null;
    active.abort();
  }, []);

  useEffect(() => {
    if (disabled) recognition.current?.abort();
  }, [disabled]);

  function toggle() {
    if (recognition.current) {
      recognition.current.stop();
      return;
    }
    const browser = window as typeof window & {
      SpeechRecognition?: new () => Recognition;
      webkitSpeechRecognition?: new () => Recognition;
    };
    const Speech = browser.SpeechRecognition ?? browser.webkitSpeechRecognition;
    if (!Speech) {
      setError('当前浏览器不支持语音转文字');
      return;
    }
    setError('');
    const instance = new Speech();
    instance.lang = navigator.language || 'zh-CN';
    instance.continuous = true;
    instance.interimResults = false;
    instance.onresult = (event) => {
      const text = Array.from(event.results).slice(event.resultIndex)
        .filter((result) => result.isFinal).map((result) => result[0].transcript.trim()).filter(Boolean).join(' ');
      if (text) onText(text);
    };
    instance.onend = () => {
      recognition.current = null;
      setListening(false);
    };
    instance.onerror = ({ error }) => {
      if (error === 'aborted') return;
      setError(error === 'not-allowed' ? '需要允许麦克风权限' : '未能识别语音，请重试');
      recognition.current = null;
      setListening(false);
    };
    try {
      instance.start();
      recognition.current = instance;
      setListening(true);
    } catch {
      setError('无法启动语音输入');
    }
  }

  const label = listening ? '停止语音输入' : '语音输入';
  return (
    <div className="voice-input">
      <button type="button" className="workspace-icon-button" disabled={disabled} title={label}
        aria-label={label} aria-pressed={listening} onClick={toggle}>
        {listening ? <Square size={16} strokeWidth={1.7} aria-hidden="true" /> : <Mic size={17} strokeWidth={1.7} aria-hidden="true" />}
      </button>
      {(error || listening) && <span role="status" className="voice-input-status">{error || '正在听写'}</span>}
    </div>
  );
}
