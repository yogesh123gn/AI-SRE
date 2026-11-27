package com.aisre.copilot.context;

import com.aisre.copilot.connectors.LogSource.LogLine;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Groups error log entries by a normalized signature (root exception + first application frame, with ids,
 * numbers and timestamps removed), so hundreds of lines become a handful of distinct errors with counts.
 */
public final class Fingerprinter {

    /** One distinct error. {@code sample} is a real (not yet redacted) example, trimmed. */
    public record Signature(String signature, int count, Instant firstSeen, Instant lastSeen, String sample) {}

    private static final Pattern EXCEPTION_LINE = Pattern.compile(
            "^\\s*(?:Caused by: )?((?:[a-zA-Z_$][\\w$]*\\.)+[\\w$]*(?:Exception|Error|Throwable)\\b.*)$");
    private static final Pattern FRAME = Pattern.compile("^\\s*at ([\\w$./]+)\\(([^)]*)\\)");
    private static final Pattern LEVEL_THREAD = Pattern.compile("^\\s*(?:TRACE|DEBUG|INFO|WARN|ERROR)\\s+\\[[^]]*]\\s+");
    private static final Pattern ROOT_CAUSE_IN_HEAD = Pattern.compile("with root cause\\s*$");
    private static final Pattern LEVEL = Pattern.compile("^\\s*(TRACE|DEBUG|INFO|WARN|ERROR)\\b");
    private static final Pattern EXCEPTION_IN_TEXT = Pattern.compile(
            "(?:[a-zA-Z_$][\\w$]*\\.){2,}[\\w$]*(?:Exception|Error)\\b(?::[^;\\]\\n]{0,160})?");

    private static final Pattern[] NOISE = {
            Pattern.compile("\\d{4}-\\d{2}-\\d{2}[T ][\\d:.]+(?:Z|[+-]\\d{2}:?\\d{2})?"),
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"),
            Pattern.compile("\\b0x[0-9a-fA-F]+\\b|\\b[0-9a-fA-F]{12,}\\b"),
            Pattern.compile("\\d+"),
    };
    private static final String[] NOISE_REPLACEMENT = {"<ts>", "<uuid>", "<hex>", "<n>"};

    private static final int MAX_SAMPLE = 400;

    private Fingerprinter() {}

    public static List<Signature> fingerprint(List<LogLine> lines, int top) {
        Map<String, List<LogLine>> groups = new LinkedHashMap<>();
        Map<String, Parsed> firstParsed = new LinkedHashMap<>();
        for (LogLine line : lines) {
            Parsed p = parse(line.line());
            groups.computeIfAbsent(p.signature, k -> new ArrayList<>()).add(line);
            firstParsed.putIfAbsent(p.signature, p);
        }
        record Ranked(Signature signature, int level, boolean hasStack) {}
        List<Ranked> ranked = new ArrayList<>();
        groups.forEach((sig, entries) -> {
            Parsed p = firstParsed.get(sig);
            ranked.add(new Ranked(new Signature(sig, entries.size(),
                    entries.stream().map(LogLine::ts).min(Comparator.naturalOrder()).orElse(null),
                    entries.stream().map(LogLine::ts).max(Comparator.naturalOrder()).orElse(null),
                    p.sample), p.level, p.hasStack));
        });
        // most frequent first; on ties prefer ERROR over WARN and entries with a real stack trace (root cause)
        ranked.sort(Comparator.comparingInt((Ranked r) -> r.signature().count()).reversed()
                .thenComparing(Comparator.comparingInt(Ranked::level).reversed())
                .thenComparing(r -> !r.hasStack())
                .thenComparing(r -> r.signature().firstSeen(), Comparator.nullsLast(Comparator.naturalOrder())));
        return ranked.stream().limit(top).map(Ranked::signature).toList();
    }

    private record Parsed(String signature, String sample, int level, boolean hasStack) {}

    private static Parsed parse(String entry) {
        String[] rows = entry.replace("\r", "").split("\n");
        Matcher levelMatcher = LEVEL.matcher(rows[0]);
        int level = levelMatcher.find() ? levelRank(levelMatcher.group(1)) : 0;
        String head = LEVEL_THREAD.matcher(rows[0]).replaceFirst("").trim();
        int firstBodyRow = 1;
        // "logger - " with the message on the next line (e.g. Spring Boot's startup failure report)
        while (head.endsWith(" -") && firstBodyRow < rows.length && !isStackRow(rows[firstBodyRow])) {
            if (!rows[firstBodyRow].isBlank()) {
                head = head + " " + rows[firstBodyRow].trim();
            }
            firstBodyRow++;
        }
        String rootException = null;
        String appFrame = null;
        String anyFrame = null;
        for (int i = firstBodyRow; i < rows.length; i++) {
            Matcher ex = EXCEPTION_LINE.matcher(rows[i]);
            if (ex.matches()) {
                rootException = ex.group(1).trim();
                appFrame = null; // the frame we want belongs to the deepest (root) exception
                anyFrame = null;
                continue;
            }
            Matcher f = FRAME.matcher(rows[i]);
            if (f.find() && rootException != null) {
                String method = f.group(1).replaceFirst("^[\\w.]+/", ""); // drop "java.base/" module prefix
                if (anyFrame == null) {
                    anyFrame = method;
                }
                if (appFrame == null && !isLibrary(method)) {
                    appFrame = method;
                }
            }
        }
        boolean hasStack = rootException != null;
        if (rootException == null) {
            // single-line entry that names exceptions inside its message: the last one is the innermost
            Matcher nested = EXCEPTION_IN_TEXT.matcher(head);
            while (nested.find()) {
                rootException = nested.group().trim();
            }
        }
        String frame = appFrame != null ? appFrame : anyFrame;
        String basis = rootException != null ? rootException : ROOT_CAUSE_IN_HEAD.matcher(head).replaceFirst("");
        String signature = normalize(basis) + (frame != null ? " @ " + frame : "");
        StringBuilder sample = new StringBuilder(truncate(head, 250));
        if (rootException != null) {
            sample.append("\n  root cause: ").append(truncate(rootException, 200));
        }
        if (frame != null) {
            sample.append("\n  at ").append(frame);
        }
        return new Parsed(signature, truncate(sample.toString(), MAX_SAMPLE), level, hasStack);
    }

    private static boolean isStackRow(String row) {
        return EXCEPTION_LINE.matcher(row).matches() || FRAME.matcher(row).find();
    }

    private static int levelRank(String level) {
        return switch (level) {
            case "ERROR" -> 3;
            case "WARN" -> 2;
            case "INFO" -> 1;
            default -> 0;
        };
    }

    private static final List<String> LIBRARY_PREFIXES = List.of("java.", "javax.", "jakarta.", "jdk.", "sun.",
            "com.sun.", "org.springframework.", "org.apache.", "org.postgresql.", "com.zaxxer.", "io.micrometer.",
            "org.hibernate.", "com.fasterxml.", "io.netty.", "reactor.", "kotlin.");

    private static boolean isLibrary(String method) {
        return LIBRARY_PREFIXES.stream().anyMatch(method::startsWith);
    }

    static String normalize(String s) {
        String out = s;
        for (int i = 0; i < NOISE.length; i++) {
            out = NOISE[i].matcher(out).replaceAll(NOISE_REPLACEMENT[i]);
        }
        return truncate(out.replaceAll("\\s+", " ").trim(), 300);
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
