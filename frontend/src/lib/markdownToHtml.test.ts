import { describe, expect, it } from 'vitest';
import { looksLikeHtml, markdownToHtml, toEditorHtml } from './markdownToHtml';

/**
 * 历史笔记是 markdown，富文本编辑器要 HTML。
 * 转换必须可预测：能进编辑器的内容不会丢、不会串。
 */
describe('markdownToHtml', () => {
  it('标题、列表、粗体、行内代码都能转', () => {
    const html = markdownToHtml('# 标题\n\n- 第一点\n- 第二点\n\n**重点** 与 `code`');
    expect(html).toContain('<h1>标题</h1>');
    expect(html).toContain('<ul>');
    expect(html).toContain('<li><p>第一点</p></li>');
    expect(html).toContain('<strong>重点</strong>');
    expect(html).toContain('<code>code</code>');
    expect(html).toContain('</ul>');
  });

  it('有序列表用 ol', () => {
    const html = markdownToHtml('1. 甲\n2. 乙');
    expect(html).toContain('<ol>');
    expect(html).toContain('<li><p>甲</p></li>');
  });

  it('图片行转成 <img>，src 原样保留（渲染时再走鉴权）', () => {
    const html = markdownToHtml('![图片](/api/notes/images/abc)');
    expect(html).toContain('<img src="/api/notes/images/abc" alt="图片">');
  });

  it('HTML 特殊字符被转义，不会注入', () => {
    const html = markdownToHtml('看 <script>alert(1)</script> 这段');
    expect(html).not.toContain('<script>');
    expect(html).toContain('&lt;script&gt;');
  });

  it('段落之间空行分段', () => {
    const html = markdownToHtml('第一段\n\n第二段');
    expect(html).toBe('<p>第一段</p><p>第二段</p>');
  });
});

describe('toEditorHtml', () => {
  it('html 格式原样返回', () => {
    expect(toEditorHtml('<p>已有</p>', 'html')).toBe('<p>已有</p>');
  });

  it('markdown 格式转成 HTML', () => {
    expect(toEditorHtml('# 标题', 'markdown')).toContain('<h1>');
  });

  it('没有格式信息时按内容猜：已经是 HTML 就不动', () => {
    expect(toEditorHtml('<p>已经是 HTML</p>')).toBe('<p>已经是 HTML</p>');
    expect(toEditorHtml('纯文本')).toBe('<p>纯文本</p>');
  });
});

describe('looksLikeHtml', () => {
  it('识别常见 HTML 标签', () => {
    expect(looksLikeHtml('<p>x</p>')).toBe(true);
    expect(looksLikeHtml('<img src="a">')).toBe(true);
    expect(looksLikeHtml('**加粗**')).toBe(false);
  });
});
