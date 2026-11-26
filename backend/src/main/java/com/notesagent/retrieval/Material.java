package com.notesagent.retrieval;

/**
 * 一条"参考材料"（来自用户自己的笔记）。
 *
 * @param source 出处（笔记标题），模型可以在回答里引用
 * @param text   正文摘录
 * @param score  相似度（0–1），仅用于排序与展示
 */
public record Material(String source, String text, double score, java.util.UUID noteId) {
    public Material(String source, String text, double score) {
        this(source, text, score, null);
    }
}
