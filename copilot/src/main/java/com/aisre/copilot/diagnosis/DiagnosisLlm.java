package com.aisre.copilot.diagnosis;

import com.aisre.copilot.diagnosis.Diagnosis.Investigation;
import com.aisre.copilot.diagnosis.Diagnosis.Verification;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/** The two LLM calls. The verifier never sees the investigator's prompt, sources or reasoning, only its claims. */
@Component
public class DiagnosisLlm {

    public record Result<T>(T value, String model) {}

    private final ChatClient chat;
    private final Resource investigatorSystem;
    private final Resource investigatorUser;
    private final Resource verifierSystem;
    private final Resource verifierUser;

    public DiagnosisLlm(ChatClient.Builder builder,
                        @Value("classpath:prompts/investigator-system.st") Resource investigatorSystem,
                        @Value("classpath:prompts/investigator-user.st") Resource investigatorUser,
                        @Value("classpath:prompts/verifier-system.st") Resource verifierSystem,
                        @Value("classpath:prompts/verifier-user.st") Resource verifierUser) {
        this.chat = builder.build();
        this.investigatorSystem = investigatorSystem;
        this.investigatorUser = investigatorUser;
        this.verifierSystem = verifierSystem;
        this.verifierUser = verifierUser;
    }

    public Result<Investigation> investigate(String evidence, String sources) {
        ResponseEntity<ChatResponse, Investigation> r = chat.prompt()
                .system(investigatorSystem)
                .user(u -> u.text(investigatorUser).param("evidence", evidence).param("sources", sources))
                .call()
                .responseEntity(Investigation.class);
        return new Result<>(require(r.entity(), "investigation"), model(r.response()));
    }

    public Result<Verification> verify(String evidence, String hypotheses) {
        ResponseEntity<ChatResponse, Verification> r = chat.prompt()
                .system(verifierSystem)
                .user(u -> u.text(verifierUser).param("evidence", evidence).param("hypotheses", hypotheses))
                .call()
                .responseEntity(Verification.class);
        return new Result<>(require(r.entity(), "verification"), model(r.response()));
    }

    private static <T> T require(T value, String what) {
        if (value == null) {
            throw new IllegalStateException("LLM returned no " + what);
        }
        return value;
    }

    private static String model(ChatResponse response) {
        return response == null || response.getMetadata() == null ? null : response.getMetadata().getModel();
    }
}
