package com.notesagent.study.teach;

/**
 * 从"流式到达的 JSON"里**渐进提取 explanation 字段**的可见文本。
 *
 * <p>为什么需要它：模型输出的是 JSON（`{"explanation":"...","new_terms":[...]}`），
 * 直接把 JSON 流给用户看是一堆引号和转义符。这里在流到一半时就把
 * `explanation` 的值解出来，让用户看到的是干净的中文。
 *
 * <p>设计取舍：每次 accept 后**重新扫描整个缓冲**（O(n²)），
 * 因为单次讲解只有几 KB，换取实现简单与正确性（转义、Unicode 都不容易出错）。
 *
 * <p>如果模型没有按约定先给 explanation，本类返回 null，上层退化为"不流式"。
 */
public final class ExplanationTextExtractor {

    private static final String KEY = "\"explanation\"";

    private final StringBuilder raw = new StringBuilder();
    private int valueStart = -1;
    private String lastVisible = null;

    /**
     * 喂入一段增量，返回"当前可见文本"（未找到字段时返回 null）。
     */
    public String accept(String chunk) {
        if (chunk != null && !chunk.isEmpty()) {
            raw.append(chunk);
        }
        lastVisible = decodeSoFar();
        return lastVisible;
    }

    /** 当前已解码的完整可见文本（未找到字段时为 null）。 */
    public String visible() {
        return lastVisible;
    }

    /** 原始缓冲（供上层做最终 JSON 解析）。 */
    public String raw() {
        return raw.toString();
    }

    private String decodeSoFar() {
        if (valueStart < 0) {
            int keyAt = raw.indexOf(KEY);
            if (keyAt < 0) {
                return null;
            }
            int colon = raw.indexOf(":", keyAt + KEY.length());
            if (colon < 0) {
                return null;
            }
            int quote = raw.indexOf("\"", colon + 1);
            if (quote < 0) {
                return null;
            }
            valueStart = quote + 1;
        }

        StringBuilder out = new StringBuilder();
        boolean escaping = false;
        for (int i = valueStart; i < raw.length(); i++) {
            char c = raw.charAt(i);

            if (escaping) {
                switch (c) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case 'u' -> {
                        // 代理对/中文：等满 4 位再解
                        if (i + 4 < raw.length()) {
                            String hex = raw.substring(i + 1, i + 5);
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                out.append("\\u");
                            }
                        } else {
                            // 还没收全，先停在这里，等下一段
                            return out.toString();
                        }
                    }
                    default -> out.append(c);
                }
                escaping = false;
                continue;
            }

            if (c == '\\') {
                escaping = true;
                continue;
            }
            if (c == '"') {
                // 值结束
                return out.toString();
            }
            out.append(c);
        }
        return out.toString();
    }
}
