package com.aisre.copilot.knowledge;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class RunbookTest {

    @Test
    void splitsByHeading() {
        Runbook rb = Runbook.parse("x", """
                # Database down

                ## Symptoms
                - errors

                ## Mitigate now
                Restore it.
                ## Empty

                """);

        assertThat(rb.title()).isEqualTo("Database down");
        assertThat(rb.sections()).extracting(Runbook.Section::heading).containsExactly("Symptoms", "Mitigate now");
        assertThat(rb.chunkText(rb.sections().get(1))).isEqualTo("Runbook: Database down\nSection: Mitigate now\nRestore it.");
    }

    @Test
    void everyShippedRunbookFollowsTheTemplate() throws IOException {
        List<String> required = List.of("Symptoms", "Likely causes", "Confirm", "Mitigate now", "Permanent fix");
        try (Stream<Path> files = Files.list(Path.of("../runbooks"))) {
            List<Path> runbooks = files.filter(p -> p.toString().endsWith(".md")).toList();
            assertThat(runbooks).hasSizeGreaterThanOrEqualTo(15);
            for (Path p : runbooks) {
                Runbook rb = Runbook.parse(p.getFileName().toString(), Files.readString(p));
                assertThat(rb.sections()).as(p.toString()).extracting(Runbook.Section::heading).containsAll(required);
            }
        }
    }
}
