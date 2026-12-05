package com.notesagent.study;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 从已校验的讲解中提取可引用的地图和机制步骤，原文仍用于保存与复习。 */
public record TeachingDiagram(String knowledgeMap, List<Step> mechanismSteps, String commentary, boolean inline) {
    public record Step(String id, String text) {
    }

    private static final Pattern HEADING = Pattern.compile("(?m)^#{2,3}[ \\t]+(知识地图|机制图)[ \\t]*$");
    private static final Pattern INLINE_HEADING = Pattern.compile("(?m)^#{2,3}[ \\t]+机制步骤[ \\t]*$");
    private static final Pattern NEXT_HEADING = Pattern.compile("(?m)^#{1,6}[ \\t]+");
    private static final Pattern STEP = Pattern.compile("(?m)^[ \\t]*(\\d{1,2})[.)、][ \\t]*(\\S[^\\r\\n]*)");

    public static TeachingDiagram fromExplanation(String text) {
        if (text == null) return null;
        var inline = INLINE_HEADING.matcher(text);
        if (inline.find()) {
            var next = NEXT_HEADING.matcher(text);
            int end = next.find(inline.end()) ? next.start() : text.length();
            var steps = stepsFrom(text.substring(inline.end(), end));
            return steps.isEmpty() ? null : new TeachingDiagram("", steps, "", true);
        }
        var sections = HEADING.matcher(text);
        if (!sections.find() || !"知识地图".equals(sections.group(1))) return null;
        int mapStart = sections.start();
        int mapBody = sections.end();
        if (!sections.find() || !"机制图".equals(sections.group(1))) return null;
        String map = text.substring(mapBody, sections.start()).strip();
        int mechanismBody = sections.end();
        var next = NEXT_HEADING.matcher(text);
        int end = next.find(mechanismBody) ? next.start() : text.length();
        var steps = stepsFrom(text.substring(mechanismBody, end));
        if (map.isEmpty() || steps.isEmpty()) return null;
        String commentary = (text.substring(0, mapStart).strip() + "\n\n" + text.substring(end).strip()).strip();
        return new TeachingDiagram(map, steps, commentary, false);
    }

    private static List<Step> stepsFrom(String mechanism) {
        var items = STEP.matcher(mechanism);
        List<Step> steps = new ArrayList<>();
        int lastEnd = 0;
        while (items.find()) {
            String itemText = items.group(2).strip();
            int number = steps.size() + 1;
            if (!items.group(1).equals(Integer.toString(number)) || number > 6 || itemText.length() > 500
                    || !mechanism.substring(lastEnd, items.start()).isBlank()) return List.of();
            steps.add(new Step("step-" + number, itemText));
            lastEnd = items.end();
        }
        return mechanism.substring(lastEnd).isBlank() ? List.copyOf(steps) : List.of();
    }
}
