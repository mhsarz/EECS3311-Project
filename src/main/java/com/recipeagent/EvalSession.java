package com.recipeagent;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.recipeagent.cli.CLIApp;
import com.recipeagent.config.AppConfig;
import com.recipeagent.controller.AgentController;
import com.recipeagent.llm.LLMException;
import com.recipeagent.llm.LLMUnavailableException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/** Runs one Recipe Agent session for a Kuma Case over UTF-8 JSON lines. */
final class EvalSession {
    private static final String SEED = "/sample-data/setup-commands.txt";
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    private EvalSession() {
    }

    static int launch(InputStream in, PrintStream out, PrintStream err) {
        AppConfig config = AppConfig.load(null, System.getenv());
        return run(in, out, err, data -> AgentController.create(
                config.with(AppConfig.KEY_DATA_DIR, data.toString())),
                settings -> EvalTrace.fromSettings(settings, config.getApiKey().orElse("")));
    }

    static int run(InputStream in, PrintStream out, PrintStream err,
                   Function<Path, AgentController> createController) {
        return run(in, out, err, createController, settings -> EvalTrace.fromSettings(settings, ""));
    }

    static int run(InputStream in, PrintStream out, PrintStream err,
                   Function<Path, AgentController> createController, Function<JsonObject, EvalTrace> createTrace) {
        Path data = null;
        try {
            data = Files.createTempDirectory("recipe-agent-eval-");
            AgentController controller = createController.apply(data);
            seed(controller, err);
            try (BufferedReader requests = new BufferedReader(new InputStreamReader(
                    in, StandardCharsets.UTF_8.newDecoder()))) {
                PrintWriter replies = new PrintWriter(out, true, StandardCharsets.UTF_8);
                String line;
                while ((line = requests.readLine()) != null) {
                    Request request = parseRequest(line);
                    Answer answer = answer(request.otlp(), createTrace, err, () -> request.input().isBlank()
                            ? "Please type a request." : controller.chat(request.input()));
                    JsonObject reply = new JsonObject();
                    reply.addProperty("id", request.id());
                    reply.addProperty("output", answer.text());
                    reply.addProperty("telemetry_export_ok", answer.exported());
                    replies.println(JSON.toJson(reply));
                    if (replies.checkError()) {
                        throw new IOException("could not write a reply to stdout");
                    }
                }
            }
            return 0;
        } catch (JsonParseException e) {
            err.println("Evaluation failed: expected a JSON object with a string id, string input and object otlp.");
        } catch (LLMUnavailableException e) {
            if (e.getCause() == null && e.getMessage() != null && e.getMessage().startsWith("No LLM API key")) {
                err.println("Evaluation failed: set LLM_API_KEY in the process environment.");
            } else {
                err.println("Evaluation failed: the model is unavailable. Check credentials, model and call limit.");
            }
        } catch (LLMException e) {
            err.println("Evaluation failed: the model request failed.");
        } catch (IOException e) {
            err.println("Evaluation I/O failed: " + e.getMessage());
        } catch (RuntimeException e) {
            err.println("Evaluation failed while setting up or running the agent (" + e.getClass().getSimpleName() + ").");
        } finally {
            if (data != null) {
                deleteData(data, err);
            }
        }
        return 1;
    }

    private static Answer answer(JsonObject settings, Function<JsonObject, EvalTrace> createTrace,
                                 PrintStream err, Supplier<String> answerInput) {
        EvalTrace trace;
        try {
            trace = createTrace.apply(settings);
        } catch (RuntimeException e) {
            err.println("Evaluation trace could not start. Check the OTLP settings.");
            return new Answer(answerInput.get(), false);
        }

        try {
            String text = trace.invoke(answerInput);
            boolean exported = false;
            try {
                exported = trace.delivered();
            } catch (RuntimeException e) {
                // The answer is already computed. Report delivery failure below.
            }
            if (!exported) {
                err.println("Trace export incomplete; returning the actual answer.");
            }
            return new Answer(text, exported);
        } finally {
            closeTrace(trace, err);
        }
    }

    private static void closeTrace(EvalTrace trace, PrintStream err) {
        try {
            if (trace.shutdown()) {
                return;
            }
        } catch (RuntimeException e) {
            // Shutdown can fail independently of the answer and export.
        }
        err.println("Evaluation trace did not shut down cleanly.");
    }

    private static void seed(AgentController controller, PrintStream err) throws IOException {
        try (InputStream script = EvalSession.class.getResourceAsStream(SEED)) {
            if (script == null) {
                throw new IOException("missing packaged seed script " + SEED);
            }
            List<String> commands = new String(script.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            CLIApp cli = new CLIApp(controller, InputStream.nullInputStream(), err);
            if (cli.runCommands(commands, SEED) != 0) {
                throw new IOException("could not load the evaluation seed data");
            }
        }
    }

    private static Request parseRequest(String line) {
        JsonObject request = JSON.fromJson(line, JsonObject.class);
        if (request == null || !isString(request.get("id")) || !isString(request.get("input"))
                || !request.has("otlp") || !request.get("otlp").isJsonObject()) {
            throw new JsonParseException("Invalid evaluation input");
        }
        return new Request(request.get("id").getAsString(), request.get("input").getAsString(),
                request.getAsJsonObject("otlp"));
    }

    private static boolean isString(JsonElement value) {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
    }

    private static void deleteData(Path data, PrintStream err) {
        try {
            List<Path> paths;
            try (var walk = Files.walk(data)) {
                paths = walk.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path path : paths) {
                Files.delete(path);
            }
        } catch (IOException e) {
            err.println("Could not remove evaluation data: " + e.getMessage());
        }
    }

    private record Request(String id, String input, JsonObject otlp) {
    }

    private record Answer(String text, boolean exported) {
    }
}
