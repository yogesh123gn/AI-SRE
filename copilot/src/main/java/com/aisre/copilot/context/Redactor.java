package com.aisre.copilot.context;

import com.aisre.copilot.config.CopilotProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks personal data and secrets before any text reaches a prompt. Built-in rules are chosen with
 * {@code copilot.privacy.redact}; company-specific regexes come from {@code copilot.privacy.extra-patterns}.
 */
@Component
public class Redactor {

    private record Rule(String name, Pattern pattern, String replacement) {}

    private static final Map<String, Rule> BUILT_IN = new LinkedHashMap<>();

    static {
        // order matters: JWTs and secrets before e-mails/IPs so their parts are not partially masked
        BUILT_IN.put("jwt", new Rule("jwt",
                Pattern.compile("\\beyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}"), "[JWT]"));
        BUILT_IN.put("secret", new Rule("secret",
                Pattern.compile("(?i)\\b(password|passwd|pwd|secret|api[_-]?key|access[_-]?token|token|authorization)(\\s*[=:]\\s*)(bearer\\s+)?[^\\s,;\"']+"),
                "$1$2[SECRET]"));
        BUILT_IN.put("email", new Rule("email",
                Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[EMAIL]"));
        BUILT_IN.put("ip", new Rule("ip",
                Pattern.compile("\\b(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1?\\d?\\d)){3}\\b"), "[IP]"));
    }

    private static final Pattern CARD_CANDIDATE = Pattern.compile("\\b\\d(?:[ -]?\\d){12,18}\\b");

    private final List<Rule> rules = new ArrayList<>();
    private final boolean cards;

    public Redactor(CopilotProperties props) {
        CopilotProperties.Privacy privacy = props.privacy();
        List<String> enabled = privacy == null ? List.copyOf(BUILT_IN.keySet()) : privacy.redact();
        BUILT_IN.forEach((name, rule) -> {
            if (enabled.contains(name) || "secret".equals(name)) { // secrets are always masked
                rules.add(rule);
            }
        });
        this.cards = enabled.contains("card");
        if (privacy != null) {
            for (String regex : privacy.extraPatterns()) {
                rules.add(new Rule("custom", Pattern.compile(regex), "[REDACTED]"));
            }
        }
    }

    public String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String out = text;
        for (Rule rule : rules) {
            out = rule.pattern().matcher(out).replaceAll(rule.replacement());
        }
        return cards ? redactCards(out) : out;
    }

    /** Only digit runs that pass the Luhn check, so timestamps and ids survive. */
    private static String redactCards(String text) {
        Matcher m = CARD_CANDIDATE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String digits = m.group().replaceAll("[ -]", "");
            m.appendReplacement(sb, luhn(digits) ? "[CARD]" : Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static boolean luhn(String digits) {
        if (digits.length() < 13 || digits.length() > 19) {
            return false;
        }
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }
}
