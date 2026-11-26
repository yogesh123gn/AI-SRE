package com.aisre.copilot.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * A Markdown runbook: {@code # Title}, then {@code ## Section} blocks
 * (Symptoms, Likely causes, Confirm, Mitigate now, Permanent fix).
 */
public record Runbook(String id, String title, List<Section> sections) {

    public record Section(String heading, String body) {}

    /** @param id stable identifier, usually the file name without {@code .md} */
    public static Runbook parse(String id, String markdown) {
        String title = id;
        List<Section> sections = new ArrayList<>();
        String heading = null;
        StringBuilder body = new StringBuilder();
        for (String line : markdown.replace("\r\n", "\n").split("\n")) {
            if (line.startsWith("## ")) {
                addSection(sections, heading, body);
                heading = line.substring(3).trim();
                body.setLength(0);
            } else if (line.startsWith("# ") && heading == null && sections.isEmpty()) {
                title = line.substring(2).trim();
            } else {
                body.append(line).append('\n');
            }
        }
        addSection(sections, heading, body);
        if (sections.isEmpty() && !body.isEmpty()) {
            sections.add(new Section("Overview", body.toString().trim()));
        }
        return new Runbook(id, title, List.copyOf(sections));
    }

    private static void addSection(List<Section> sections, String heading, StringBuilder body) {
        String text = body.toString().trim();
        if (heading != null && !text.isEmpty()) {
            sections.add(new Section(heading, text));
        }
    }

    /** Text that gets embedded for one section: the title gives every chunk its topic. */
    public String chunkText(Section section) {
        return "Runbook: " + title + "\nSection: " + section.heading() + "\n" + section.body();
    }

    public String fullText() {
        StringBuilder sb = new StringBuilder("# ").append(title).append('\n');
        sections.forEach(s -> sb.append("\n## ").append(s.heading()).append('\n').append(s.body()).append('\n'));
        return sb.toString();
    }
}
