package com.aisre.copilot;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Scripted LLM for tests: answers the investigator and the verifier with canned JSON, or fails on demand. */
public class FakeChatModel implements ChatModel {

    /**
     * OK: canned answers. FAIL: every call fails (transient). VERIFIER_FAILS: only the verifier fails.
     * FAIL_ONCE: the next call fails, later ones succeed. SLOW: calls hang far past the test timeout.
     * BAD_KEY: a permanent (non-transient) error such as HTTP 401.
     */
    public enum Mode { OK, FAIL, VERIFIER_FAILS, FAIL_ONCE, SLOW, BAD_KEY }

    public static final String MODEL = "fake-model";

    public static final String INVESTIGATION = """
            {"summary": "Payments started failing right after the v2 deploy.",
             "hypotheses": [
               {"rootCause": "payments-service v2 deploy introduced a bug", "service": "payments-service",
                "evidenceFor": ["deploy 2 minutes before the alert [CH1]"], "evidenceAgainst": [],
                "confidence": 0.7, "mitigateNow": "Roll back payments-service to v1",
                "fixProperly": "Fix the bug and add a test", "sourceIds": ["CH1", "RB9"]},
               {"rootCause": "payments database unreachable", "service": "payments-service",
                "evidenceFor": ["errors on payments"], "evidenceAgainst": ["no connection errors seen"],
                "confidence": 0.2, "mitigateNow": "Restore the database", "fixProperly": "HA database",
                "sourceIds": []}
             ]}""";

    public static final String VERIFICATION = """
            {"verdicts": [
              {"index": 0, "supported": true, "adjustedConfidence": 0.8, "reason": "deploy right before errors [CH1]"},
              {"index": 1, "supported": false, "adjustedConfidence": 0.2, "reason": "no DB errors in evidence"}
            ]}""";

    private volatile Mode mode = Mode.OK;
    private final AtomicInteger calls = new AtomicInteger();
    private final List<String> prompts = new CopyOnWriteArrayList<>();

    public void mode(Mode mode) {
        this.mode = mode;
    }

    public int calls() {
        return calls.get();
    }

    public List<String> prompts() {
        return prompts;
    }

    public void reset() {
        mode = Mode.OK;
        calls.set(0);
        prompts.clear();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        calls.incrementAndGet();
        String system = prompt.getInstructions().stream().filter(m -> m.getMessageType() == MessageType.SYSTEM)
                .map(Message::getText).findFirst().orElse("");
        prompts.add(prompt.getContents());
        boolean verifier = system.contains("skeptical");
        switch (mode) {
            case FAIL -> throw new IllegalStateException("simulated LLM outage");
            case VERIFIER_FAILS -> {
                if (verifier) {
                    throw new IllegalStateException("simulated LLM outage");
                }
            }
            case FAIL_ONCE -> {
                mode = Mode.OK;
                throw new IllegalStateException("simulated transient LLM error");
            }
            case SLOW -> {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("slow LLM call was interrupted");
            }
            case BAD_KEY -> throw new NonTransientAiException("401 - simulated invalid API key");
            case OK -> { }
        }
        String json = verifier ? VERIFICATION : INVESTIGATION;
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json))),
                ChatResponseMetadata.builder().model(MODEL).build());
    }
}
