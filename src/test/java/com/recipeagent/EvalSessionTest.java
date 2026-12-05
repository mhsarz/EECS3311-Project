package com.recipeagent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.recipeagent.controller.AgentController;
import com.recipeagent.llm.LLMClient;
import com.recipeagent.llm.LLMException;
import com.recipeagent.llm.LLMResponse;
import com.recipeagent.storage.JsonStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class EvalSessionTest {
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();

    @Test
    void seedsOneControllerAndPreservesConversationAcrossJsonReplies() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<AgentController> agent = new AtomicReference<>();
        AtomicReference<Path> dataDir = new AtomicReference<>();
        String input = """
                {"id":"one","input":"Remember tofu.","otlp":{}}
                {"id":"two","input":"What did I ask you to remember?","otlp":{}}
                """;
        int exit = EvalSession.run(input(input), stream(stdout), stream(stderr), data -> {
            assertNull(dataDir.getAndSet(data));
            AgentController controller = controller(data, (prompt, tools) -> {
                assertEquals(13, agent.get().getPantryItems().size());
                if (calls.incrementAndGet() == 1) {
                    return LLMResponse.text("I’ll remember tofu.");
                }
                assertTrue(prompt.contains("User: Remember tofu."));
                assertTrue(prompt.contains("Assistant: I’ll remember tofu."));
                return LLMResponse.text("Tofu.\nUse it in a stir-fry.");
            });
            agent.set(controller);
            return controller;
        });

        assertEquals(0, exit);
        assertEquals(2, calls.get());
        assertEquals(3, agent.get().getCartItems().size());
        assertEquals(4, agent.get().getSelectedStores().size());
        assertTrue(agent.get().getFlyers().isEmpty());
        assertTrue(agent.get().getProfile().getAllergies().contains("peanuts"));
        assertTrue(agent.get().getProfile().getDislikes().contains("olives"));
        assertEquals(2, agent.get().getProfile().getDefaultPortions());
        assertFalse(Files.exists(dataDir.get()));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("pantry add baby spinach"));
        List<JsonObject> replies = replies();
        assertEquals(2, replies.size());
        assertReply(replies.get(0), "one", "I’ll remember tofu.");
        assertReply(replies.get(1), "two", "Tofu.\nUse it in a stir-fry.");
    }

    @Test
    void blankInputRepliesAndAllowsAnotherTurn() {
        String input = """
                {"id":"blank","input":"  ","otlp":{}}
                {"id":"next","input":"What can I cook?","otlp":{}}
                """;
        assertEquals(0, run(input, (prompt, tools) -> {
            assertTrue(prompt.contains("What can I cook?"));
            return LLMResponse.text("Try eggs and spinach.");
        }));
        List<JsonObject> replies = replies();
        assertEquals(2, replies.size());
        assertReply(replies.get(0), "blank", "Please type a request.");
        assertReply(replies.get(1), "next", "Try eggs and spinach.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "{id:'1',input:'hello',otlp:{}}", "[]",
            "{\"id\":1,\"input\":\"hello\",\"otlp\":{}}",
            "{\"id\":\"1\",\"input\":\"hello\",\"otlp\":null}"})
    void invalidRequestsFailWithoutWritingStdout(String invalid) {
        assertEquals(1, run(invalid, (prompt, tools) -> fail("Invalid input reached the model")));
        assertTrue(replies().isEmpty());
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("expected a JSON object"));
    }

    @Test
    void immediateEofSucceedsWithoutModelCallsOrReplies() {
        assertEquals(0, run("", (prompt, tools) -> fail("EOF reached the model")));
        assertTrue(replies().isEmpty());
    }

    @Test
    void missingKeyFailsWithAnEnvironmentDiagnostic() {
        assertEquals(1, run("{\"id\":\"1\",\"input\":\"hello\",\"otlp\":{}}", null));
        assertTrue(replies().isEmpty());
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("set LLM_API_KEY in the process environment"));
    }

    @Test
    void modelFailureExitsNonzeroWithoutPrintingProviderDetails() {
        assertEquals(1, run("{\"id\":\"1\",\"input\":\"hello\",\"otlp\":{}}", (prompt, tools) -> {
            throw new LLMException("private provider response");
        }));
        assertTrue(replies().isEmpty());
        String diagnostic = stderr.toString(StandardCharsets.UTF_8);
        assertTrue(diagnostic.contains("model is unavailable"));
        assertFalse(diagnostic.contains("private provider response"));
    }

    @Test
    void writeFailureExitsNonzero() {
        OutputStream broken = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("pipe closed");
            }
        };
        assertEquals(1, EvalSession.run(input("{\"id\":\"1\",\"input\":\" \",\"otlp\":{}}"),
                stream(broken), stream(stderr), data -> controller(data, null)));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("could not write a reply to stdout"));
    }

    private int run(String input, LLMClient client) {
        return EvalSession.run(input(input), stream(stdout), stream(stderr), data -> controller(data, client));
    }

    private static AgentController controller(Path data, LLMClient client) {
        return new AgentController(client, 100, new JsonStorage(data), Clock.systemDefaultZone());
    }

    private static ByteArrayInputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static PrintStream stream(OutputStream output) {
        return new PrintStream(output, true, StandardCharsets.UTF_8);
    }

    private List<JsonObject> replies() {
        return stdout.toString(StandardCharsets.UTF_8).lines()
                .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
    }

    private static void assertReply(JsonObject reply, String id, String answer) {
        assertEquals(id, reply.get("id").getAsString());
        assertEquals(answer, reply.get("output").getAsString());
        assertFalse(reply.get("telemetry_export_ok").getAsBoolean());
    }
}
