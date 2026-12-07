package com.example.agent.controller;

import com.example.agent.config.SafeMessage;
import com.example.agent.llm.CompletionResult;
import com.example.agent.llm.LlmProvider;
import com.example.agent.model.ChatMessage;
import com.example.agent.tools.ToolSpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

/** The SSE error event gets the same hygiene as the REST advice (#154). */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "agent.workspace=${java.io.tmpdir}/agent-test-workspace-sse-error",
        "agent.llm.provider=stub",
        "agent.auth.enabled=false",
        "agent.storage.type=memory",
        "agent.rate-limit.enabled=false"
})
class ChatStreamErrorIT {

    static final String SECRET = "sk-secret-token at /etc/internal/path";

    @Autowired MockMvc mvc;

    @TestConfiguration
    static class ThrowingCfg {
        @Bean @Primary
        LlmProvider throwingStub() {
            return new LlmProvider() {
                @Override public String name() { return "stub"; }
                @Override public CompletionResult complete(String sys, List<ChatMessage> hist, List<ToolSpec> tools, String sessionId) {
                    throw new RuntimeException(SECRET);
                }
            };
        }
    }

    @SafeMessage
    static class Visible extends RuntimeException {
        Visible(String m) { super(m); }
    }

    @Test
    void aProviderFailureDoesNotLeakItsMessageButCarriesTheRequestId() throws Exception {
        MvcResult async = mvc.perform(post("/api/chat/stream").contentType(APPLICATION_JSON)
                        .content("{\"message\":\"hi\"}"))
                .andExpect(request().asyncStarted()).andReturn();
        String body;
        try {
            body = mvc.perform(asyncDispatch(async)).andReturn().getResponse().getContentAsString();
        } catch (Exception e) {
            body = async.getResponse().getContentAsString();
        }
        assertThat(body).contains("event:error");
        assertThat(body).doesNotContain("sk-secret-token").doesNotContain("/etc/internal/path");
        assertThat(body).contains("Internal error.").contains("requestId");
    }

    @Test
    void aSafeMessageStillReachesTheClientAndAnUnsafeOneDoesNot() {
        assertThat(AgentController.errorPayload(new Visible("visible text"), "r1"))
                .containsEntry("error", "visible text").containsEntry("requestId", "r1");
        assertThat(AgentController.errorPayload(new RuntimeException(SECRET), "r1"))
                .containsEntry("error", "Internal error.").containsEntry("requestId", "r1");
    }
}
