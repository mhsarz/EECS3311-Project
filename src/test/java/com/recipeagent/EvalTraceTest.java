package com.recipeagent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.recipeagent.controller.AgentController;
import com.recipeagent.llm.AnthropicApi;
import com.recipeagent.llm.Attachment;
import com.recipeagent.llm.ClaudeClient;
import com.recipeagent.llm.LLMClient;
import com.recipeagent.storage.JsonStorage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class EvalTraceTest {
    private static final String MODEL_KEY = "test-model-key";
    private static final String OTLP_TOKEN = "test-otlp-bearer";
    private static final String TOOL_PROPOSAL = """
            {"model":"test-model","stop_reason":"tool_use","content":[{"type":"tool_use",
              "id":"toolu_1","name":"cart","input":{"action":"add","name":"rice noodles"}}],
              "usage":{"input_tokens":20,"output_tokens":5}}
            """;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    void exportsSeparateAgentModelAndToolSpansForEachInput() {
        Queue<String> scriptedReplies = new ArrayDeque<>(List.of(TOOL_PROPOSAL, textReply("Added rice noodles.\nDone."),
                TOOL_PROPOSAL.replace("toolu_1", "toolu_2").replace(",\"name\":\"rice noodles\"", ""),
                textReply("The cart tool needs a name.")));
        List<JsonObject> actualRequests = new ArrayList<>();
        LLMClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
            @Override
            public JsonObject createMessage(JsonObject params) {
                actualRequests.add(params);
                return JsonParser.parseString(scriptedReplies.remove()).getAsJsonObject();
            }
        }, "test-model", 100);
        MemoryExporter first = new MemoryExporter();
        MemoryExporter second = new MemoryExporter();
        String inputs = """
                {"id":"1","input":"Add rice noodles. test-model-key test-otlp-bearer","otlp":{"step":1}}
                {"id":"2","input":"Try adding a cart item without a name.","otlp":{"step":2}}
                """;
        assertEquals(0, run(inputs, client, settings -> new EvalTrace(
                settings.get("step").getAsInt() == 1 ? first : second, List.of(MODEL_KEY, OTLP_TOKEN))));

        List<JsonObject> replies = replies();
        assertEquals(2, replies.size());
        assertReply(replies.get(0), "1", "Added rice noodles.\nDone.", true);
        assertReply(replies.get(1), "2", "The cart tool needs a name.", true);
        assertEquals(4, actualRequests.size());
        assertTrue(actualRequests.get(0).toString().contains(MODEL_KEY));
        assertTrue(actualRequests.get(2).toString().contains("Added rice noodles."));

        SpanData firstAgent = assertTree(first.spans);
        SpanData secondAgent = assertTree(second.spans);
        assertNotEquals(firstAgent.getTraceId(), secondAgent.getTraceId());
        assertEquals("Added rice noodles.\nDone.", content(firstAgent, "gen_ai.output.messages").get("content").getAsString());
        assertEquals("The cart tool needs a name.", content(secondAgent, "gen_ai.output.messages").get("content").getAsString());

        List<SpanData> models = first.spans.stream().filter(span -> span.getName().startsWith("chat ")).toList();
        JsonObject prompt = content(models.get(0), "gen_ai.input.messages");
        assertEquals("user", prompt.get("role").getAsString());
        assertTrue(prompt.get("content").getAsString().contains("Add rice noodles."));
        assertTrue(prompt.get("content").getAsString().contains("[redacted]"));
        JsonObject proposal = content(models.get(0), "gen_ai.output.messages")
                .getAsJsonArray("tool_calls").get(0).getAsJsonObject();
        assertEquals("toolu_1", proposal.get("id").getAsString());
        assertEquals("cart", proposal.getAsJsonObject("function").get("name").getAsString());
        assertEquals("Added rice noodles.\nDone.", content(models.get(1), "gen_ai.output.messages").get("content").getAsString());

        SpanData tool = named(first.spans, "execute_tool cart");
        assertEquals("toolu_1", attribute(tool, "gen_ai.tool.call.id"));
        assertEquals("rice noodles", objectAttribute(tool, "gen_ai.tool.call.arguments").get("name").getAsString());
        assertEquals("rice noodles", objectAttribute(tool, "gen_ai.tool.call.result").get("added").getAsString());
        assertEquals(StatusCode.OK, tool.getStatus().getStatusCode());
        SpanData toolError = named(second.spans, "execute_tool cart");
        assertEquals("toolu_2", attribute(toolError, "gen_ai.tool.call.id"));
        assertEquals(StatusCode.ERROR, toolError.getStatus().getStatusCode());
        assertTrue(objectAttribute(toolError, "gen_ai.tool.call.result").has("error"));

        for (List<SpanData> spans : List.of(first.spans, second.spans)) {
            for (SpanData span : spans) {
                String attributes = span.getAttributes().toString();
                assertFalse(attributes.contains(MODEL_KEY));
                assertFalse(attributes.contains(OTLP_TOKEN));
                assertFalse(attributes.contains("Authorization"));
                assertFalse(attributes.contains("hidden reasoning"));
            }
        }
    }

    @Test
    void exporterFailureKeepsTheAnswerAndReportsFalse() {
        MemoryExporter failed = new MemoryExporter() {
            @Override
            public CompletableResultCode export(Collection<SpanData> spans) {
                return spans.stream().anyMatch(span -> span.getName().startsWith("chat "))
                        ? CompletableResultCode.ofFailure() : super.export(spans);
            }
        };
        LLMClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
            @Override
            public JsonObject createMessage(JsonObject params) {
                return JsonParser.parseString(textReply("The actual answer.")).getAsJsonObject();
            }
        }, "test-model", 100);
        assertEquals(0, run("""
                {"id":"failed","input":"Hello","otlp":{}}
                """, client, settings -> new EvalTrace(failed, List.of())));
        assertEquals(1, replies().size());
        assertReply(replies().get(0), "failed", "The actual answer.", false);
        assertEquals("invoke_agent recipe-agent", named(failed.spans, "invoke_agent recipe-agent").getName());
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("Trace export incomplete"));
    }

    @Test
    void attachmentCallExportsOnlyVisibleContent() {
        MemoryExporter exporter = new MemoryExporter();
        Attachment pdf = Attachment.pdf(new byte[]{10, 20, 30, 40}, "fixture.pdf");
        ClaudeClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
            @Override
            public JsonObject createMessage(JsonObject params, Duration timeout) {
                assertTrue(params.toString().contains(pdf.toBase64()));
                return JsonParser.parseString(textReply("A visible reply.")).getAsJsonObject();
            }
        }, "test-model", 100);
        EvalTrace trace = new EvalTrace(exporter, List.of(MODEL_KEY));
        try {
            assertEquals("A visible reply.", trace.invoke(
                    () -> client.generate("Read this flyer.", List.of(), List.of(pdf)).getText()));
            assertTrue(trace.delivered());
        } finally {
            trace.shutdown();
        }
        SpanData model = named(exporter.spans, "chat test-model");
        assertEquals("Read this flyer.", content(model, "gen_ai.input.messages").get("content").getAsString());
        assertEquals("A visible reply.", content(model, "gen_ai.output.messages").get("content").getAsString());
        assertFalse(model.getAttributes().toString().contains(pdf.toBase64()));
        assertFalse(model.getAttributes().toString().contains("hidden reasoning"));
    }

    @Test
    void validSettingsCanCreateAndCloseAnOtlpExporterWithoutSendingAnything() {
        JsonObject settings = JsonParser.parseString("""
                {"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT":"http://127.0.0.1:4318/v1/traces",
                 "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL":"http/protobuf",
                 "OTEL_EXPORTER_OTLP_TRACES_HEADERS":"Authorization=Bearer test-otlp-bearer"}
                """).getAsJsonObject();
        assertTrue(EvalTrace.fromSettings(settings, MODEL_KEY).shutdown());
    }

    private int run(String input, LLMClient client, Function<JsonObject, EvalTrace> createTrace) {
        return EvalSession.run(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                data -> new AgentController(client, 100, new JsonStorage(data), Clock.systemDefaultZone()), createTrace);
    }

    private List<JsonObject> replies() {
        return out.toString(StandardCharsets.UTF_8).lines()
                .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
    }

    private static SpanData assertTree(List<SpanData> spans) {
        assertEquals(4, spans.size());
        SpanData root = named(spans, "invoke_agent recipe-agent");
        assertFalse(root.getParentSpanContext().isValid());
        assertEquals(2, spans.stream().filter(span -> span.getName().startsWith("chat ")).count());
        assertEquals(1, spans.stream().filter(span -> span.getName().startsWith("execute_tool ")).count());
        spans.stream().filter(span -> span != root).forEach(span -> {
            assertEquals(root.getTraceId(), span.getTraceId());
            assertEquals(root.getSpanId(), span.getParentSpanId());
        });
        return root;
    }

    private static SpanData named(List<SpanData> spans, String name) {
        return spans.stream().filter(span -> span.getName().equals(name)).findFirst().orElseThrow();
    }

    private static String attribute(SpanData span, String key) {
        return span.getAttributes().get(AttributeKey.stringKey(key));
    }

    private static JsonObject objectAttribute(SpanData span, String key) {
        return JsonParser.parseString(attribute(span, key)).getAsJsonObject();
    }

    private static JsonObject content(SpanData span, String key) {
        return JsonParser.parseString(attribute(span, key)).getAsJsonArray().get(0).getAsJsonObject();
    }

    private static void assertReply(JsonObject reply, String id, String answer, boolean exported) {
        assertEquals(id, reply.get("id").getAsString());
        assertEquals(answer, reply.get("output").getAsString());
        assertEquals(exported, reply.get("telemetry_export_ok").getAsBoolean());
    }

    private static String textReply(String text) {
        return """
                {"content":[{"type":"thinking","thinking":"hidden reasoning"},
                {"type":"text","text":%s}],"stop_reason":"end_turn"}
                """.formatted(new JsonPrimitive(text));
    }

    private static class MemoryExporter implements SpanExporter {
        private final InMemorySpanExporter delegate = InMemorySpanExporter.create();
        private List<SpanData> spans = List.of();

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            return delegate.export(spans);
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            spans = delegate.getFinishedSpanItems();
            return delegate.shutdown();
        }
    }
}
