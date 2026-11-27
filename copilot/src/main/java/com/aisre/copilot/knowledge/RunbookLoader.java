package com.aisre.copilot.knowledge;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.knowledge.KnowledgeRepository.StoredSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Loads Markdown runbooks into the vector store, one document per section. Files whose content (and embedding
 * model) did not change are skipped; deleted files are removed. Feedback status and score survive a reload.
 */
@Component
public class RunbookLoader {

    public static final String KIND = "RUNBOOK";
    /** Bump when the stored document layout changes, so every runbook is re-embedded once. */
    static final String LAYOUT_VERSION = "2";

    public record SyncReport(int loaded, int unchanged, int removed, int chunks) {}

    private static final Logger log = LoggerFactory.getLogger(RunbookLoader.class);

    private final VectorStore vectorStore;
    private final KnowledgeRepository repo;
    private final CopilotProperties.Knowledge config;
    private final String embeddingModel;

    public RunbookLoader(VectorStore vectorStore, KnowledgeRepository repo, CopilotProperties props,
                         @Value("${spring.ai.openai.embedding.options.model:unknown}") String embeddingModel) {
        this.vectorStore = vectorStore;
        this.repo = repo;
        this.config = props.knowledge();
        this.embeddingModel = embeddingModel;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void loadOnStartup() {
        if (!config.loadOnStartup()) {
            return;
        }
        // off the main thread: a slow or unreachable embedding API must not block startup
        Thread.ofVirtual().name("runbook-loader").start(() -> {
            try {
                sync();
            } catch (RuntimeException e) {
                log.error("runbook load failed; retrieval will use whatever is already stored: {}", e.toString());
            }
        });
    }

    public synchronized SyncReport sync() {
        Path dir = Path.of(config.path()).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            log.warn("runbook folder {} not found; skipping (copilot.knowledge.path)", dir);
            return new SyncReport(0, 0, 0, 0);
        }
        Map<String, StoredSource> stored = repo.sourcesOfKind(KIND);
        List<String> present = new ArrayList<>();
        int loaded = 0;
        int unchanged = 0;
        int chunks = 0;
        for (Path file : markdownFiles(dir)) {
            String id = file.getFileName().toString().replaceFirst("\\.md$", "");
            present.add(id);
            String markdown = read(file);
            String hash = sha256(LAYOUT_VERSION + "\n" + embeddingModel + "\n" + markdown);
            StoredSource existing = stored.get(id);
            if (existing != null && hash.equals(existing.hash())) {
                unchanged++;
                continue;
            }
            Runbook runbook = Runbook.parse(id, markdown);
            List<Document> docs = toDocuments(runbook, hash, existing);
            repo.deleteSource(KIND, id);
            vectorStore.add(docs);
            loaded++;
            chunks += docs.size();
        }
        int removed = (int) stored.keySet().stream().filter(s -> !present.contains(s)).count();
        if (removed > 0) {
            repo.deleteSourcesNotIn(KIND, present);
        }
        var report = new SyncReport(loaded, unchanged, removed, chunks);
        log.info("runbooks synced from {}: {}", dir, report);
        return report;
    }

    private List<Document> toDocuments(Runbook runbook, String hash, StoredSource previous) {
        String status = previous != null && previous.status() != null ? previous.status() : "ACTIVE";
        double score = previous != null ? previous.score() : 0;
        List<Document> docs = new ArrayList<>();
        for (int i = 0; i < runbook.sections().size(); i++) {
            Runbook.Section section = runbook.sections().get(i);
            String docId = UUID.nameUUIDFromBytes((KIND + ":" + runbook.id() + ":" + i).getBytes(StandardCharsets.UTF_8)).toString();
            docs.add(Document.builder()
                    .id(docId)
                    .text(runbook.chunkText(section))
                    .metadata(Map.of(
                            "kind", KIND,
                            "source", runbook.id(),
                            "title", runbook.title(),
                            "section", section.heading(),
                            "position", i,
                            "status", status,
                            "score", score,
                            "hash", hash,
                            "embeddingModel", embeddingModel))
                    .build());
        }
        return docs;
    }

    private static List<Path> markdownFiles(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> p.toString().endsWith(".md")).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
