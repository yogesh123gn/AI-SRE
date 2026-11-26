package com.aisre.copilot.api;

import com.aisre.copilot.knowledge.KnowledgeService;
import com.aisre.copilot.knowledge.RunbookLoader;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeController {

    private final KnowledgeService knowledge;
    private final RunbookLoader loader;

    public KnowledgeController(KnowledgeService knowledge, RunbookLoader loader) {
        this.knowledge = knowledge;
        this.loader = loader;
    }

    /** Debug endpoint: which runbooks would be retrieved for this text? */
    @GetMapping("/search")
    public List<KnowledgeService.Hit> search(@RequestParam("q") String query,
                                             @RequestParam(defaultValue = "3") int k,
                                             @RequestParam(defaultValue = "true") boolean distinct) {
        int topK = Math.clamp(k, 1, 20);
        return distinct ? knowledge.searchSources(query, topK) : knowledge.search(query, topK);
    }

    /** Re-reads the runbook folder; unchanged files are skipped. */
    @PostMapping("/reload")
    public RunbookLoader.SyncReport reload() {
        return loader.sync();
    }
}
