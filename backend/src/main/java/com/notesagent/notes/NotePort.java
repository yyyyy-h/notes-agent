package com.notesagent.notes;

import java.util.List;

/**
 * 笔记生成端口（Python `/v1/note`）。
 *
 * <p>一次调用同时产出**笔记正文**和**概念/关系抽取**——
 * 分开调两次既慢又容易不一致。
 */
public interface NotePort {

    record Concept(String name, String definition) {
    }

    record Relation(String from, String to, String type, String why) {
    }

    record Draft(String title, String body, List<Concept> concepts, List<Relation> relations,
                 String promptVersion, String model) {
    }

    boolean enabled();

    Draft generate(String termName, String explanation, List<String> anchors);
}
