package com.aisre.copilot.diagnosis;

import com.aisre.copilot.config.CopilotProperties;
import com.aisre.copilot.context.ContextBuilder;
import com.aisre.copilot.context.ContextPack;
import com.aisre.copilot.diagnosis.AnalysisRepository.Source;
import com.aisre.copilot.diagnosis.Diagnosis.Hypothesis;
import com.aisre.copilot.diagnosis.Diagnosis.Investigation;
import com.aisre.copilot.diagnosis.Diagnosis.Verification;
import com.aisre.copilot.diagnosis.Ranker.RankedHypothesis;
import com.aisre.copilot.incident.IncidentRepository;
import com.aisre.copilot.incident.IncidentRepository.Incident;
import com.aisre.copilot.knowledge.KnowledgeRepository;
import com.aisre.copilot.knowledge.KnowledgeService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * The core flow: context -> retrieve -> investigator -> verifier -> rank -> save. If the LLM fails, a
 * retrieval-only FALLBACK analysis is saved so on-call still gets the most relevant runbook.
 */
@Service
public class CopilotService {

    /** A knowledge source shown to the investigator under a short id (RB1...). */
    public record SourceRef(String id, String docId, String kind, String source, String title) {}

    /** What is stored in analysis.investigation. */
    public record StoredInvestigation(String summary, List<RankedHypothesis> hypotheses, List<SourceRef> sources,
                                      List<String> gaps, String error) {}

    static final int RUNBOOKS_IN_PROMPT = 4;
    static final int MAX_SOURCE_CHARS = 1800;
    static final double FALLBACK_CONFIDENCE = 0.3;
    static final int SIGNATURE_LOCKS = 64;

    private static final Logger log = LoggerFactory.getLogger(CopilotService.class);

    private final IncidentRepository incidents;
    private final AnalysisRepository analyses;
    private final ContextBuilder contextBuilder;
    private final KnowledgeService knowledge;
    private final KnowledgeRepository knowledgeRepo;
    private final DiagnosisLlm llm;
    private final ObjectMapper mapper;
    private final Duration cacheTtl;
    /**
     * Striped locks: incidents with the same signature are analyzed one at a time, so in an alert storm the first
     * one calls the LLM and the rest reuse its answer. In-process only; a multi-instance install would need a
     * Postgres advisory lock instead.
     */
    private final ReentrantLock[] signatureLocks = new ReentrantLock[SIGNATURE_LOCKS];

    public CopilotService(IncidentRepository incidents, AnalysisRepository analyses, ContextBuilder contextBuilder,
                          KnowledgeService knowledge, KnowledgeRepository knowledgeRepo, DiagnosisLlm llm,
                          ObjectMapper mapper, CopilotProperties props) {
        this.incidents = incidents;
        this.analyses = analyses;
        this.contextBuilder = contextBuilder;
        this.knowledge = knowledge;
        this.knowledgeRepo = knowledgeRepo;
        this.llm = llm;
        this.mapper = mapper;
        this.cacheTtl = props.analysis().cacheTtl();
        for (int i = 0; i < SIGNATURE_LOCKS; i++) {
            signatureLocks[i] = new ReentrantLock();
        }
    }

    @Async
    public void analyzeAsync(UUID incidentId, boolean force) {
        try {
            analyze(incidentId, force);
        } catch (RuntimeException e) {
            log.error("analysis of incident {} failed", incidentId, e);
        }
    }

    /**
     * @param force re-analyze even if an analysis exists (POST /reanalyze), bypassing the signature cache;
     *              otherwise only OPEN incidents are analyzed
     */
    public void analyze(UUID incidentId, boolean force) {
        Incident incident = incidents.find(incidentId).orElse(null);
        if (incident == null) {
            return;
        }
        if (force) {
            analyses.delete(incidentId);
            incidents.markReanalyzing(incidentId);
        } else if (!incidents.markAnalyzing(incidentId)) {
            return; // already being analyzed, analyzed or resolved
        }
        run(incident, force);
    }

    /**
     * Replaces the FALLBACK analysis of an incident the sweeper already claimed (moved to ANALYZING). The cache
     * is allowed: another incident with the same signature may have got an LLM answer since.
     */
    @Async
    public void retryClaimedAsync(UUID incidentId) {
        try {
            Incident incident = incidents.find(incidentId).orElse(null);
            if (incident != null) {
                analyses.delete(incidentId);
                run(incident, false);
            }
        } catch (RuntimeException e) {
            log.error("retry of incident {} failed", incidentId, e);
        }
    }

    /** Analyzes an incident already in ANALYZING and marks it ANALYZED. */
    private void run(Incident incident, boolean bypassCache) {
        UUID incidentId = incident.id();
        long start = System.nanoTime();

        ContextPack context = contextBuilder.build(incident, incidents.alertSummary(incidentId));
        String signature = signature(context);
        incidents.saveContext(incidentId, signature, json(context));

        if (bypassCache || !cacheable(context)) {
            diagnose(incidentId, context, start);
        } else {
            ReentrantLock lock = signatureLocks[Math.floorMod(signature.hashCode(), SIGNATURE_LOCKS)];
            lock.lock();
            try {
                if (!reuseCached(incidentId, signature, start)) {
                    diagnose(incidentId, context, start);
                }
            } finally {
                lock.unlock();
            }
        }
        incidents.markAnalyzed(incidentId);
    }

    /**
     * Only incidents with error logs of their own get cached: without them the signature is just service + alert
     * name, which would make every later alert of that kind reuse one diagnosis whatever its cause.
     */
    private boolean cacheable(ContextPack context) {
        return !cacheTtl.isZero() && context.logs().stream().anyMatch(l -> l.service().equals(context.service()));
    }

    private boolean reuseCached(UUID incidentId, String signature, long startNanos) {
        return analyses.findReusable(signature, incidentId, cacheTtl).map(original -> {
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;
            analyses.insertCopy(incidentId, original, latencyMs);
            log.info("incident {} analyzed (CACHE from incident {}, {} ms): {}", incidentId, original.incidentId(),
                    latencyMs, original.topRootCause());
            return true;
        }).orElse(false);
    }

    /** The full pipeline: retrieve runbooks, investigator, verifier, rank, save (or the retrieval-only fallback). */
    private void diagnose(UUID incidentId, ContextPack context, long start) {
        List<SourceRef> sources = new ArrayList<>();
        List<String> gaps = new ArrayList<>(context.gaps());
        StringBuilder sourcesText = new StringBuilder();
        try {
            for (KnowledgeService.Hit hit : knowledge.searchSources(context.retrievalQuery(), RUNBOOKS_IN_PROMPT)) {
                SourceRef ref = new SourceRef("RB" + (sources.size() + 1), hit.id(), hit.kind(), hit.source(), hit.title());
                sources.add(ref);
                String text = knowledgeRepo.fullText(hit.kind(), hit.source());
                sourcesText.append("[").append(ref.id()).append("] ").append(hit.title()).append('\n')
                        .append(text.length() > MAX_SOURCE_CHARS ? text.substring(0, MAX_SOURCE_CHARS) + "…" : text)
                        .append("\n\n");
            }
        } catch (RuntimeException e) {
            log.warn("knowledge retrieval failed for incident {}: {}", incidentId, e.toString());
            gaps.add("knowledge retrieval (runbooks) failed");
        }
        if (sources.isEmpty()) {
            sourcesText.append("none available\n");
        }

        Set<String> knownIds = new LinkedHashSet<>(context.evidenceIds());
        sources.forEach(s -> knownIds.add(s.id()));
        String evidence = context.render();

        try {
            DiagnosisLlm.Result<Investigation> investigation = llm.investigate(evidence, sourcesText.toString());
            Verification verification = null;
            try {
                verification = llm.verify(evidence, renderHypotheses(investigation.value())).value();
            } catch (RuntimeException e) {
                log.warn("verifier failed for incident {}, keeping unverified hypotheses: {}", incidentId, e.toString());
                gaps.add("verifier unavailable; confidences lowered");
            }
            List<RankedHypothesis> ranked = Ranker.rank(investigation.value(), verification, knownIds);
            save(incidentId, Source.LLM, new StoredInvestigation(investigation.value().summary(), ranked, sources, gaps, null),
                    verification, investigation.model(), start);
        } catch (RuntimeException e) {
            log.warn("LLM analysis failed for incident {}, saving retrieval-only fallback: {}", incidentId, e.toString());
            save(incidentId, Source.FALLBACK, fallback(context, sources, gaps, e), null, null, start);
        }
    }

    private void save(UUID incidentId, Source source, StoredInvestigation inv, Verification verification,
                      String model, long startNanos) {
        RankedHypothesis top = inv.hypotheses().isEmpty() ? null : inv.hypotheses().getFirst();
        long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;
        boolean saved = analyses.insert(incidentId, source, json(inv), verification == null ? null : json(verification),
                top == null ? null : top.hypothesis().rootCause(), top == null ? null : top.hypothesis().confidence(),
                model, latencyMs);
        log.info("incident {} analyzed ({}, {} ms): {}", incidentId, source, latencyMs,
                saved ? (top == null ? "no hypothesis" : top.hypothesis().rootCause()) : "analysis already existed");
    }

    /** Retrieval-only answer: the best runbooks' own mitigation steps, at low confidence. */
    private StoredInvestigation fallback(ContextPack context, List<SourceRef> sources, List<String> gaps, Exception error) {
        List<RankedHypothesis> hypotheses = new ArrayList<>();
        for (SourceRef s : sources.stream().limit(2).toList()) {
            String mitigate = knowledgeRepo.section(s.kind(), s.source(), "Mitigate now");
            String fix = knowledgeRepo.section(s.kind(), s.source(), "Permanent fix");
            double confidence = hypotheses.isEmpty() ? FALLBACK_CONFIDENCE : FALLBACK_CONFIDENCE / 2;
            Hypothesis h = new Hypothesis("Possibly: " + s.title() + " (runbook match only; LLM unavailable)",
                    context.service(), List.of(), List.of(), confidence, mitigate, fix, List.of(s.id()));
            hypotheses.add(new RankedHypothesis(h, confidence, null, List.of()));
        }
        List<String> allGaps = new ArrayList<>(gaps);
        allGaps.add("LLM analysis failed; showing best-matching runbooks only");
        return new StoredInvestigation("LLM unavailable. Closest runbooks for this alert are listed below.",
                hypotheses, sources, allGaps, error.toString());
    }

    private String renderHypotheses(Investigation inv) {
        StringBuilder sb = new StringBuilder();
        List<Hypothesis> hs = inv.hypotheses() == null ? List.of() : inv.hypotheses();
        for (int i = 0; i < hs.size(); i++) {
            Hypothesis h = hs.get(i);
            sb.append("Hypothesis ").append(i).append(": ").append(h.rootCause())
                    .append(" (service ").append(h.service()).append(", claimed confidence ").append(h.confidence()).append(")\n");
            if (h.evidenceFor() != null) {
                h.evidenceFor().forEach(e -> sb.append("  claimed evidence: ").append(e).append('\n'));
            }
        }
        return sb.toString();
    }

    /**
     * Same service, alert, top error signatures and recent changes => same signature. Changes are part of it so a
     * new deploy (or a rollback) gets a fresh diagnosis instead of the one from before it.
     */
    static String signature(ContextPack context) {
        String basis = context.service() + "|" + context.alertname() + "|" + context.logs().stream()
                .filter(l -> l.service().equals(context.service())).limit(5)
                .map(ContextPack.LogEvidence::signature).collect(Collectors.joining("|"))
                + "|changes:" + context.changes().stream()
                .map(ContextPack.ChangeEvidence::changeId).sorted().collect(Collectors.joining(","));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(basis.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
