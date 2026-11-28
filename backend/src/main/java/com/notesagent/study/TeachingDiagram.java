package com.notesagent.study;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 从已校验的讲解中提取可引用的地图和机制步骤，原文仍用于保存与复习。 */
public record TeachingDiagram(String knowledgeMap, List<Step> mechanismSteps, String commentary) {
    public record Step(String id, String text) {
    }

    private static final Pattern HEADING = Pattern.compile("(?m)^#{2,3}[ \\t]+(知识地图|机制图)[ \\t]*$");
    private static final Pattern NEXT_HEADING = Pattern.compile("(?m)^#{1,6}[ \\t]+");
    private static final Pattern STEP = Pattern.compile("(?m)^[ \\t]*(\\d{1,2})[.)、][ \\t]*(\\S[^\\r\\n]*)");

    public static TeachingDiagram fromExplanation(String text) {
        if (text == null) return null;
        var sections = HEADING.matcher(text);
        if (!sections.find() || !"知识地图".equals(sections.group(1))) return null;
        int mapStart = sections.start();
        int mapBody = sections.end();
        if (!sections.find() || !"机制图".equals(sections.group(1))) return null;
        String map = text.substring(mapBody, sections.start()).strip();
        int mechanismBody = sections.end();
        var next = NEXT_HEADING.matcher(text);
        int end = next.find(mechanismBody) ? next.start() : text.length();
        var items = STEP.matcher(text.substring(mechanismBody, end));
        List<Step> steps = new ArrayList<>();
        String mechanism = text.substring(mechanismBody, end).strip();
        int lastEnd = 0;
        while (items.find()) {
            String itemText = items.group(2).strip();
            int number = steps.size() + 1;
            if (!items.group(1).equals(Integer.toString(number)) || number > 6 || itemText.length() > 500
                    || !text.substring(mechanismBody + lastEnd, mechanismBody + items.start()).isBlank()) return null;
            steps.add(new Step("step-" + number, itemText));
            lastEnd = items.end();
        }
        if (map.isEmpty() || steps.isEmpty() || mechanism.isEmpty()
                || !text.substring(mechanismBody + lastEnd, end).isBlank()) return null;
        String commentary = (text.substring(0, mapStart).strip() + "\n\n" + text.substring(end).strip()).strip();
        return new TeachingDiagram(map, List.copyOf(steps), commentary);
    }
}
