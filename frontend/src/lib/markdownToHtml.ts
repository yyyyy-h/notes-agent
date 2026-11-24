/**
 * 极简 Markdown → HTML（只覆盖笔记里实际会出现的语法）。
 *
 * 用途：把**历史 markdown 笔记**加载进富文本编辑器。
 * 不做通用转换（表格、引用等交给编辑器自己），保证行为可预测、可测试。
 */
export function markdownToHtml(markdown: string): string {
  const lines = markdown.split('\n');
  const out: string[] = [];
  let list: 'ul' | 'ol' | null = null;

  const closeList = (): void => {
    if (list !== null) {
      out.push(`</${list}>`);
      list = null;
    }
  };

  const inline = (text: string): string =>
    text
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/`([^`]+)`/g, '<code>$1</code>');

  for (const raw of lines) {
    const line = raw.replace(/\s+$/, '');

    if (line.trim() === '') {
      closeList();
      continue;
    }

    const image = line.match(/^!\[([^\]]*)\]\(([^)]+)\)$/);
    if (image !== null) {
      closeList();
      out.push(`<p><img src="${image[2]}" alt="${image[1]}"></p>`);
      continue;
    }

    const heading = line.match(/^(#{1,3})\s+(.*)$/);
    if (heading !== null) {
      closeList();
      const level = heading[1].length;
      out.push(`<h${level}>${inline(heading[2])}</h${level}>`);
      continue;
    }

    const bullet = line.match(/^\s*[-*]\s+(.*)$/);
    if (bullet !== null) {
      if (list !== 'ul') {
        closeList();
        out.push('<ul>');
        list = 'ul';
      }
      out.push(`<li><p>${inline(bullet[1])}</p></li>`);
      continue;
    }

    const ordered = line.match(/^\s*\d+[.)]\s+(.*)$/);
    if (ordered !== null) {
      if (list !== 'ol') {
        closeList();
        out.push('<ol>');
        list = 'ol';
      }
      out.push(`<li><p>${inline(ordered[1])}</p></li>`);
      continue;
    }

    closeList();
    out.push(`<p>${inline(line)}</p>`);
  }
  closeList();
  return out.join('');
}

/** 判断一段正文是不是 HTML（历史数据是 markdown）。 */
export function looksLikeHtml(body: string): boolean {
  return /<(p|h[1-6]|ul|ol|li|div|img|strong|em|code|blockquote)\b/i.test(body);
}

/** 把任意笔记正文转成编辑器可用的 HTML。 */
export function toEditorHtml(body: string, bodyFormat?: string | null): string {
  if (bodyFormat === 'html') {
    return body;
  }
  if (bodyFormat === 'markdown' || bodyFormat === undefined || bodyFormat === null) {
    return looksLikeHtml(body) ? body : markdownToHtml(body);
  }
  return body;
}
