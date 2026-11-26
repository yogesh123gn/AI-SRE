package com.aisre.copilot.knowledge;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Retrieval over runbooks (and, from M5, past incidents). Only ACTIVE knowledge is returned. */
@Service
public class KnowledgeService {

    /** One retrieved chunk. {@code id} is what the LLM cites as [source:id]. */
    public record Hit(String id, String kind, String source, String title, String section, double similarity,
                      String content) {}

    private final VectorStore vectorStore;

    public KnowledgeService(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    /** Top-k chunks, any kind. */
    public List<Hit> search(String query, int topK) {
        List<Document> docs = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(topK)
                .filterExpression("status == 'ACTIVE'")
                .build());
        List<Hit> hits = new ArrayList<>();
        for (Document d : docs == null ? List.<Document>of() : docs) {
            Map<String, Object> m = d.getMetadata();
            hits.add(new Hit(d.getId(), str(m.get("kind")), str(m.get("source")), str(m.get("title")),
                    str(m.get("section")), d.getScore() == null ? 0 : d.getScore(), d.getText()));
        }
        return hits;
    }

    /** Top-k distinct sources (e.g. runbooks), each represented by its best-matching chunk. */
    public List<Hit> searchSources(String query, int topK) {
        Map<String, Hit> best = new LinkedHashMap<>();
        for (Hit hit : search(query, topK * 4)) {
            best.putIfAbsent(hit.source(), hit);
            if (best.size() == topK) {
                break;
            }
        }
        return List.copyOf(best.values());
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}
