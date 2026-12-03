package com.aisre.copilot.api;

import com.aisre.copilot.knowledge.KnowledgeRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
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
    private final KnowledgeRepository repo;
    private final RunbookLoader loader;

    public KnowledgeController(KnowledgeService knowledge, KnowledgeRepository repo, RunbookLoader loader) {
        this.knowledge = knowledge;
        this.repo = repo;
        this.loader = loader;
    }

    /** Knowledge sources with their feedback score and status, worst first ({@code ?status=QUARANTINED}). */
    @GetMapping("/sources")
    public List<KnowledgeRepository.SourceStatus> sources(@RequestParam(required = false) String status) {
        return repo.sources(status == null ? null : status.toUpperCase());
    }

    /** Puts a quarantined source back into retrieval with score 0 (e.g. after fixing the runbook). */
    @PostMapping("/sources/{kind}/{source}/activate")
    public KnowledgeRepository.SourceStatus activate(@PathVariable String kind, @PathVariable String source) {
        return repo.activate(kind.toUpperCase(), source)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "knowledge source not found"));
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
