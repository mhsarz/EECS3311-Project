package com.recipeagent;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Owns the provider, credentials and delivery status for one evaluation input. */
public final class EvalTrace {
    private static final ContextKey<EvalTrace> ACTIVE = ContextKey.named("recipe-agent-eval-trace");
    private static final String AUTHORIZATION = "Authorization=Bearer ";
    private static final long WAIT_SECONDS = 4;

    private final CheckedExporter exporter;
    private final SdkTracerProvider provider;
    private final Tracer tracer;
    private final List<String> secrets;
    private String invocationId;

    EvalTrace(SpanExporter delegate, List<String> secrets) {
        this.secrets = secrets.stream().filter(secret -> !secret.isBlank()).toList();
        exporter = new CheckedExporter(delegate);
        provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        tracer = provider.get("com.recipeagent.eval");
    }

    static EvalTrace fromSettings(JsonObject settings, String modelKey) {
        URI endpoint = URI.create(requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT"));
        String protocol = requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL");
        String headers = requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_HEADERS");
        if (!"http/protobuf".equals(protocol)
                || !headers.startsWith(AUTHORIZATION) || headers.substring(AUTHORIZATION.length()).isBlank()
                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
                || endpoint.getHost() == null || endpoint.getRawUserInfo() != null
                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
            throw new IllegalArgumentException("Invalid evaluation trace settings");
        }
        SpanExporter delegate = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint.toString())
                .addHeader("Authorization", headers.substring("Authorization=".length()))
                .setTimeout(Duration.ofSeconds(3))
                .build();
        return new EvalTrace(delegate, List.of(modelKey, headers.substring(AUTHORIZATION.length())));
    }

    private static String requiredString(JsonObject settings, String key) {
        JsonElement value = settings.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("Invalid evaluation trace settings");
        }
        return value.getAsString();
    }

    String invoke(Supplier<String> answerInput) {
        try (Scope traceScope = Context.root().with(ACTIVE, this).makeCurrent()) {
            Span span = start("invoke_agent recipe-agent", "invoke_agent", SpanKind.INTERNAL);
            invocationId = span.getSpanContext().getSpanId();
            try (Scope spanScope = span.makeCurrent()) {
                String answer = answerInput.get();
                setMessages(span, "gen_ai.output.messages", message("assistant", answer));
                span.setStatus(StatusCode.OK);
                return answer;
            } catch (RuntimeException e) {
                span.setStatus(StatusCode.ERROR);
                throw e;
            } finally {
                span.end();
            }
        }
    }

    public static Span start(String name, String operation, SpanKind kind) {
        EvalTrace trace = Context.current().get(ACTIVE);
        return trace == null ? Span.getInvalid() : trace.tracer.spanBuilder(trace.redact(name))
                .setSpanKind(kind).setAttribute("gen_ai.operation.name", operation).startSpan();
    }

    public static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        if (content != null) {
            message.addProperty("content", content);
        }
        return message;
    }

    public static void setMessages(Span span, String key, JsonObject message) {
        JsonArray messages = new JsonArray();
        messages.add(message);
        setText(span, key, messages.toString());
    }

    public static void setText(Span span, String key, String value) {
        EvalTrace trace = Context.current().get(ACTIVE);
        if (trace != null && value != null) {
            span.setAttribute(key, trace.redact(value));
        }
    }

    private String redact(String text) {
        for (String secret : secrets) {
            String quoted = new JsonPrimitive(secret).toString();
            text = text.replace(secret, "[redacted]").replace(quoted.substring(1, quoted.length() - 1), "[redacted]");
        }
        return text;
    }

    boolean delivered() {
        List<CompletableResultCode> results = new ArrayList<>(exporter.results);
        results.add(provider.forceFlush());
        return exporter.exportedInvocation(invocationId)
                && CompletableResultCode.ofAll(results).join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
    }

    boolean shutdown() {
        return provider.shutdown().join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
    }

    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final List<CompletableResultCode> results = new ArrayList<>();
        private final List<String> spanIds = new ArrayList<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            // SimpleSpanProcessor calls export on the thread ending the span.
            spans.forEach(span -> spanIds.add(span.getSpanId()));
            CompletableResultCode result;
            try {
                result = delegate.export(spans);
            } catch (RuntimeException e) {
                result = CompletableResultCode.ofFailure();
            }
            results.add(result);
            return result;
        }

        boolean exportedInvocation(String spanId) {
            return spanIds.contains(spanId);
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
