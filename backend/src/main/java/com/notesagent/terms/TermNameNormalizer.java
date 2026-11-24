package com.notesagent.terms;

import java.text.Normalizer.Form;
import java.util.Locale;

/**
 * 名称归一化（Q5 / M20）。
 *
 * <p>规则必须是**纯函数、可测试、可版本化**——因为 `name_key` 是唯一键的一部分，
 * 换规则会导致历史数据"同一术语被当成两个"。
 *
 * <p>`normalize_v1` 做的事（顺序不可换）：
 * <ol>
 *   <li>Unicode **NFKC**：全角转半角、兼容字符归一（"Ａ" → "A"）；</li>
 *   <li>去首尾空白，内部连续空白折叠为一个空格；</li>
 *   <li>**Unicode casefold**（用 {@code toLowerCase(Locale.ROOT)} 近似，中英文均安全）；</li>
 *   <li>连字符统一为标准 {@code -}（−–— 等一律归并）；</li>
 *   <li>去掉首尾的常见标点（括号/引号不删，它们可能改变语义）。</li>
 * </ol>
 *
 * <p>**明确不做**：单复数归并、中英互译、同义词扩展、模糊匹配。
 * 这些交给人工登记别名——自动化的"聪明"在这里只会制造不可复现的合并。
 */
public final class TermNameNormalizer {

    /** 归一化算法版本，随 name_key 一起落库。改规则必须升版本并写迁移。 */
    public static final int VERSION = 1;

    private TermNameNormalizer() {
    }

    public static String normalizeV1(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("名称不能为空");
        }

        // 1) NFKC
        String s = java.text.Normalizer.normalize(raw, Form.NFKC);

        // 4) 连字符统一（放在空白处理前，避免影响判断）
        s = s.replaceAll("[\\u2010\\u2011\\u2012\\u2013\\u2014\\u2212]", "-");

        // 2) 空白折叠 + 去首尾
        s = s.trim().replaceAll("\\s+", " ");

        // 3) casefold
        s = s.toLowerCase(Locale.ROOT);

        // 5) 去首尾标点（只动两端，不动中间）
        s = s.replaceAll("^[\\p{Punct}&&[^()\\[\\]{}]]+", "");
        s = s.replaceAll("[\\p{Punct}&&[^()\\[\\]{}]]+$", "");
        s = s.trim();

        if (s.isEmpty()) {
            throw new IllegalArgumentException("名称归一化后为空: " + raw);
        }
        return s;
    }

    /**
     * 查重键：在 v1 归一化基础上再做**繁转简**。
     *
     * <p>用途：识别"幂等 / 冪等"这类只是字形不同的同一个概念。
     * **不用于身份**（name_key 仍是唯一键）——所以不会影响历史数据。
     */
    public static String lookupKey(String raw) {
        String base = normalizeV1(raw);
        try {
            return com.github.houbb.opencc4j.util.ZhConverterUtil.toSimple(base)
                    .toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            // 转换失败就退回原键，不能因为字形库问题阻塞主流程
            return base;
        }
    }

    /** 归一化后的键（当前用 v1）。 */
    public static String key(String raw) {
        return normalizeV1(raw);
    }
}
