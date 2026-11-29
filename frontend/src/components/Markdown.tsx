import { useEffect, useState, type ReactNode } from 'react';
import { fetchNoteImageBlob } from '../api/client';

/**
 * 受保护的图片：用 fetch + objectURL 加载，这样 token 不必进 URL。
 */
function AuthedImage({ src, alt }: { src: string; alt: string }) {
  const [blobUrl, setBlobUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let revoked: string | null = null;
    let cancelled = false;
    // 外链直接用，不需要鉴权
    if (!src.startsWith('/api/')) {
      setBlobUrl(src);
      return () => undefined;
    }
    void (async () => {
      try {
        const url = await fetchNoteImageBlob(src);
        if (cancelled) {
          URL.revokeObjectURL(url);
          return;
        }
        revoked = url;
        setBlobUrl(url);
      } catch {
        if (!cancelled) {
          setFailed(true);
        }
      }
    })();
    return () => {
      cancelled = true;
      if (revoked !== null) {
        URL.revokeObjectURL(revoked);
      }
    };
  }, [src]);

  if (failed) {
    return <span className="muted">[图片加载失败]</span>;
  }
  if (blobUrl === null) {
    return <span className="muted">[图片加载中…]</span>;
  }
  return <img className="md-image" src={blobUrl} alt={alt} loading="lazy" />;
}

const IMAGE = /^!\[([^\]]*)\]\(([^)]+)\)\s*$/;

/**
 * 极简 Markdown 渲染（无依赖）。
 *
 * 只支持讲解里实际会用到的东西：小标题、列表、粗体、行内代码、表格、段落。
 * 对**不完整输入**是容忍的（流式输出时可能只有半个列表），不会抛错。
 */
function inline(text: string, prefix: string): ReactNode[] {
  const out: ReactNode[] = [];
  const pattern = /(\*\*[^*]+\*\*|`[^`]+`)/g;
  let last = 0;
  let match: RegExpExecArray | null;
  let i = 0;
  while ((match = pattern.exec(text)) !== null) {
    if (match.index > last) {
      out.push(text.slice(last, match.index));
    }
    const token = match[0];
    if (token.startsWith('**')) {
      out.push(<strong key={`${prefix}-b${i++}`}>{token.slice(2, -2)}</strong>);
    } else {
      out.push(<code key={`${prefix}-c${i++}`}>{token.slice(1, -1)}</code>);
    }
    last = match.index + token.length;
  }
  if (last < text.length) {
    out.push(text.slice(last));
  }
  return out;
}

const FENCE = /^\s*(`{3,}|~{3,})([\w-]*)\s*$/;
const QUOTE = /^ {0,3}> ?/;
const HEADING = /^#{1,4}\s+/;
const BULLET = /^\s*[-*]\s+/;
const ORDERED = /^\s*\d+[.)]\s+/;
const TABLE_ROW = /^\s*\|.*\|\s*$/;
const TABLE_SEP = /^\s*\|[\s:|-]+\|\s*$/;

export default function Markdown({ text }: { text: string }) {
  const lines = text.split('\n');
  const blocks: ReactNode[] = [];
  let i = 0;
  let key = 0;

  while (i < lines.length) {
    const line = lines[i];

    if (line.trim() === '') {
      i += 1;
      continue;
    }

    const fence = line.match(FENCE);
    if (fence) {
      const content: string[] = [];
      const marker = fence[1];
      i += 1;
      while (i < lines.length) {
        const close = lines[i].trim();
        if (close.length >= marker.length && [...close].every((char) => char === marker[0])) break;
        content.push(lines[i++]);
      }
      const closed = i < lines.length;
      if (closed) i += 1;
      const steps = content.map((step) => step.trim()).filter(Boolean);
      if (closed && fence[2] === 'flow' && steps.length >= 2 && steps.length <= 8
          && steps.every((step) => step.length <= 100)) {
        blocks.push(
          <ol key={key++} className="md-flow" aria-label="流程步骤">
            {steps.map((step, index) => (
              <li key={index}>{inline(step, `flow-${index}`)}</li>
            ))}
          </ol>,
        );
      } else {
        blocks.push(<pre key={key++} className="md-code"><code>{content.join('\n')}</code></pre>);
      }
      continue;
    }

    if (QUOTE.test(line)) {
      const quote: string[] = [];
      while (i < lines.length && QUOTE.test(lines[i])) {
        quote.push(lines[i++].replace(QUOTE, ''));
      }
      blocks.push(<blockquote key={key++} className="md-quote">{inline(quote.join('\n'), 'quote')}</blockquote>);
      continue;
    }

    const image = line.match(IMAGE);
    if (image !== null) {
      blocks.push(
        <p key={key++} className="md-p">
          <AuthedImage src={image[2]} alt={image[1]} />
        </p>,
      );
      i += 1;
      continue;
    }

    if (HEADING.test(line)) {
      const level = (line.match(/^#+/) ?? ['#'])[0].length;
      const content = line.replace(HEADING, '');
      blocks.push(
        <p key={key++} className={`md-h md-h${level}`} role="heading" aria-level={level + 1}>
          {inline(content, `h${key}`)}
        </p>,
      );
      i += 1;
      continue;
    }

    if (BULLET.test(line)) {
      const items: string[] = [];
      while (i < lines.length && BULLET.test(lines[i])) {
        items.push(lines[i].replace(BULLET, ''));
        i += 1;
      }
      blocks.push(
        <ul key={key++} className="md-ul">
          {items.map((t, j) => (
            <li key={j}>{inline(t, `ul${key}-${j}`)}</li>
          ))}
        </ul>,
      );
      continue;
    }

    if (ORDERED.test(line)) {
      const items: string[] = [];
      while (i < lines.length && ORDERED.test(lines[i])) {
        items.push(lines[i].replace(ORDERED, ''));
        i += 1;
      }
      blocks.push(
        <ol key={key++} className="md-ol">
          {items.map((t, j) => (
            <li key={j}>{inline(t, `ol${key}-${j}`)}</li>
          ))}
        </ol>,
      );
      continue;
    }

    if (TABLE_ROW.test(line) && i + 1 < lines.length && TABLE_SEP.test(lines[i + 1])) {
      const header = line.split('|').slice(1, -1).map((s) => s.trim());
      i += 2;
      const rows: string[][] = [];
      while (i < lines.length && TABLE_ROW.test(lines[i])) {
        rows.push(lines[i].split('|').slice(1, -1).map((s) => s.trim()));
        i += 1;
      }
      blocks.push(
        <table key={key++} className="md-table">
          <thead>
            <tr>
              {header.map((h, j) => (
                <th key={j}>{inline(h, `th${key}-${j}`)}</th>
              ))}
            </tr>
          </thead>
          <tbody>
            {rows.map((row, ri) => (
              <tr key={ri}>
                {row.map((cell, ci) => (
                  <td key={ci}>{inline(cell, `td${key}-${ri}-${ci}`)}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>,
      );
      continue;
    }

    const para: string[] = [line];
    i += 1;
    while (
      i < lines.length
      && lines[i].trim() !== ''
      && !FENCE.test(lines[i])
      && !QUOTE.test(lines[i])
      && !HEADING.test(lines[i])
      && !BULLET.test(lines[i])
      && !ORDERED.test(lines[i])
      && !TABLE_ROW.test(lines[i])
    ) {
      para.push(lines[i]);
      i += 1;
    }
    blocks.push(
      <p key={key++} className="md-p">
        {inline(para.join('\n'), `p${key}`)}
      </p>,
    );
  }

  return <div className="md">{blocks}</div>;
}
