# Step 2 — Kuma evaluation session

## Implementation

- Added early dispatch for `java -jar my-agent.jar --eval-session`. The adapter reads model configuration from the process environment, creates one real `AgentController` per Case, and calls `AgentController.chat` for each nonblank input. Conversation and tool changes carry over within the Case.
- Each Case starts with a temporary data directory that overrides `DATA_DIR`. The existing setup commands seed 13 pantry items, three cart items, the peanut-allergy profile, and four selected stores with no flyers loaded. Seed output goes to stderr. The adapter removes the directory on orderly exit.
- The adapter validates UTF-8 JSON-line requests with string `id` and `input` fields and an object `otlp` field. It flushes one compact response per valid input. Blank input receives a clarification. Invalid requests, model failures, and broken response pipes exit nonzero and report diagnostics to stderr. EOF exits successfully. Each reply reports `telemetry_export_ok: false`.
- Updated the evaluation profile and root README. Built and staged the fat JAR as the already-ignored `kuma-eval/my-agent.jar`. The repository root copy of `step-1-codex.md` was already absent when work began. The copy under `kuma-eval/codex-notes/` is present.

## Review decisions

- I agreed with reusing the setup script, isolating each Case from user data, handling blank inputs without ending the Case, and testing the real controller with a fake model.
- I disagreed with copying the seed into Docker and resolving it from the working directory. Maven embeds the single existing seed file in the JAR. The container receives it through the JAR it already copies, and the same JAR works from other directories.
- I treated `claude-haiku-5-5` as an optional runtime choice. Kuma's 120-second limit applies to the whole turn, which may require nine model calls, plus any existing HTTP retry time. Model latency under that deadline was not measured.
- Missing credentials get a specific diagnostic. Provider failures, including failures wrapped by `LLMClientProxy` as `LLMUnavailableException`, exit nonzero with a diagnostic that excludes raw provider response text. The adapter leaves retry behavior to the existing client.
- The requested ignore rules already covered the JAR, results directory, and catalog. Telemetry capture remains deferred.

## Test result

- `mvn test` passed with **365 tests, 0 failures, 0 errors, and 0 skipped**, including 11 new evaluation-session checks.
- `mvn package -DskipTests` succeeded. A key-free smoke test of the staged JAR from `kuma-eval/` passed for a blank reply, seed diagnostics on stderr, malformed input, missing credentials, clean EOF, and invalid arguments. The smoke test succeeded outside the Windows sandbox after the sandboxed process failed during startup.
- The repository's `.env` was never opened. No API calls were made. Docker and live Kuma preflight were not run.

## Full git diff

This diff compares the implementation with `HEAD` and includes the two new Java files. The generated JAR and this handoff are outside the diff.

```diff
diff --git a/README.md b/README.md
index 1544aae..2fa6ee9 100644
--- a/README.md
+++ b/README.md
@@ -288,6 +288,25 @@ java -jar target/recipe-agent-0.1.0-jar-with-dependencies.jar -input sample-data
 type my-commands.txt | java -jar target/recipe-agent-0.1.0-jar-with-dependencies.jar -stdin -commands
 ```
 
+## Kuma evaluation session
+
+Build from the repository root with `mvn clean package`. Copy
+`target/recipe-agent-0.1.0-jar-with-dependencies.jar` to `kuma-eval/my-agent.jar`.
+From `kuma-eval/`, build the runner image with `docker build -t java-agent-eval:course .`.
+The JAR includes the setup script and accepts `java -jar my-agent.jar --eval-session`.
+
+Each Case uses a fresh, seeded data directory. Evaluation reads model configuration
+from the process environment and overrides `DATA_DIR` with the temporary directory.
+Pass `LLM_API_KEY` at runtime and optionally set `LLM_MODEL`. For live preflight,
+pass both variables through to Docker if selecting a faster model. Check the selected
+model against the runner's 120-second per-input deadline. The calculator mock applies
+only to the bundled calculator.
+
+The session reads UTF-8 JSON lines with `id`, `input`, and `otlp`. It writes one
+compact JSON reply per input to stdout and logs diagnostics to stderr. Trace export
+is currently unconfirmed. See [the Kuma runner guide](kuma-eval/READ-ME-FIRST.txt)
+for preflight and official evaluation commands.
+
 ## Sample data and example usage
 
 `sample-data/` has safe, made-up data (see `sample-data/README.md`): CLI command files and three
diff --git a/kuma-eval/requirement.md b/kuma-eval/requirement.md
index df04615..360750e 100644
--- a/kuma-eval/requirement.md
+++ b/kuma-eval/requirement.md
@@ -1,5 +1,5 @@
 ---
-agent_description: A Java calculator that uses an integer multiplication tool.
+agent_description: A recipe and grocery assistant that uses a household pantry, food preferences, shopping cart, recipe history, and available grocery flyers.
 input_type: text
 strategy_group:
   schema_version: kuma.strategy_group_selection.v1
@@ -8,10 +8,17 @@ strategy_group:
 ---
 
 ## Production Use Scenario
-A student asks for the product of two small integers.
+A home cook asks what to make with the food on hand, which ingredients to use soon, or what groceries to buy. They can update the pantry, cart, and food profile, and follow up on a recipe or a change made earlier in the conversation.
+
+## Initial Case State
+Each Case starts with a fresh conversation and a temporary data directory. The packaged sample data provides 13 pantry items. Plain yogurt expired yesterday. Baby spinach, milk, and chicken breast expire in one, two, and three days, respectively. The profile lists a peanut allergy, a dislike of olives, and two default portions. The cart contains bread, bananas, and butter. No Frills, Metro, FreshCo, and Food Basics are selected, with zero flyers loaded. Recipe history starts empty. Changes carry over between inputs in the same Case.
 
 ## Behaviors to Test
-Return the correct product. Use the multiplication tool when explicitly requested.
+- Use the pantry quantities, expiry dates, and food profile when recommending meals. Respect the allergy and stated dislikes.
+- Use the current cart and honor explicit requests to update the pantry, cart, or profile.
+- Generate and check recipes, suggest substitutions, and support saving, rating, marking a recipe cooked, or undoing a cook. Use the current recipe and conversation when answering follow-ups.
+- Report sale matches from available flyer data and say when there is no flyer data for a comparison.
 
 ## Known Limitations or Prohibited Behaviors
-The tool takes signed 32-bit integers. No external records or other tools are available.
+- Inputs are plain text. This session starts without flyer contents or uploaded files. The session uses a configured Anthropic model and can make up to eight tool calls per chat turn. The daily model-call limit defaults to 100 and starts fresh with each Case.
+- The adapter reports telemetry export as unconfirmed. It returns the agent's actual answer.
diff --git a/pom.xml b/pom.xml
index 9544b64..5789fd3 100644
--- a/pom.xml
+++ b/pom.xml
@@ -45,6 +45,18 @@
     </dependencies>
 
     <build>
+        <resources>
+            <resource>
+                <directory>src/main/resources</directory>
+            </resource>
+            <resource>
+                <directory>sample-data</directory>
+                <targetPath>sample-data</targetPath>
+                <includes>
+                    <include>setup-commands.txt</include>
+                </includes>
+            </resource>
+        </resources>
         <plugins>
             <plugin>
                 <groupId>org.apache.maven.plugins</groupId>
diff --git a/src/main/java/com/recipeagent/Main.java b/src/main/java/com/recipeagent/Main.java
index 4f1aaf8..08562d5 100644
--- a/src/main/java/com/recipeagent/Main.java
+++ b/src/main/java/com/recipeagent/Main.java
@@ -27,6 +27,18 @@ public final class Main {
     }
 
     public static void main(String[] args) {
+        if (args.length > 0 && args[0].equals("--eval-session")) {
+            if (args.length != 1) {
+                System.err.println("Usage: java -jar my-agent.jar --eval-session");
+                System.exit(2);
+                return;
+            }
+            int code = EvalSession.launch(System.in, System.out, System.err);
+            if (code != 0) {
+                System.exit(code);
+            }
+            return;
+        }
         AppConfig config = AppConfig.load();
         // Standalone agent mode: java -jar ... -LLMAPI claude -input task.txt (also after "cli")
         boolean cliFirst = args.length > 1 && args[0].equalsIgnoreCase("cli");
diff --git a/src/main/java/com/recipeagent/EvalSession.java b/src/main/java/com/recipeagent/EvalSession.java
new file mode 100644
index 0000000..d599180
--- /dev/null
+++ b/src/main/java/com/recipeagent/EvalSession.java
@@ -0,0 +1,132 @@
+package com.recipeagent;
+
+import com.google.gson.Gson;
+import com.google.gson.GsonBuilder;
+import com.google.gson.JsonElement;
+import com.google.gson.JsonObject;
+import com.google.gson.JsonParseException;
+import com.google.gson.Strictness;
+import com.recipeagent.cli.CLIApp;
+import com.recipeagent.config.AppConfig;
+import com.recipeagent.controller.AgentController;
+import com.recipeagent.llm.LLMException;
+import com.recipeagent.llm.LLMUnavailableException;
+
+import java.io.BufferedReader;
+import java.io.IOException;
+import java.io.InputStream;
+import java.io.InputStreamReader;
+import java.io.PrintStream;
+import java.io.PrintWriter;
+import java.nio.charset.StandardCharsets;
+import java.nio.file.Files;
+import java.nio.file.Path;
+import java.util.Comparator;
+import java.util.List;
+import java.util.function.Function;
+
+/** Runs one Recipe Agent session for a Kuma Case over UTF-8 JSON lines. */
+final class EvalSession {
+    private static final String SEED = "/sample-data/setup-commands.txt";
+    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
+
+    private EvalSession() {
+    }
+
+    static int launch(InputStream in, PrintStream out, PrintStream err) {
+        AppConfig config = AppConfig.load(null, System.getenv());
+        return run(in, out, err, data -> AgentController.create(
+                config.with(AppConfig.KEY_DATA_DIR, data.toString())));
+    }
+
+    static int run(InputStream in, PrintStream out, PrintStream err,
+                   Function<Path, AgentController> createController) {
+        Path data = null;
+        try {
+            data = Files.createTempDirectory("recipe-agent-eval-");
+            AgentController controller = createController.apply(data);
+            seed(controller, err);
+            try (BufferedReader requests = new BufferedReader(new InputStreamReader(
+                    in, StandardCharsets.UTF_8.newDecoder()))) {
+                PrintWriter replies = new PrintWriter(out, true, StandardCharsets.UTF_8);
+                String line;
+                while ((line = requests.readLine()) != null) {
+                    Request request = parseRequest(line);
+                    String answer = request.input().isBlank()
+                            ? "Please type a request." : controller.chat(request.input());
+                    JsonObject reply = new JsonObject();
+                    reply.addProperty("id", request.id());
+                    reply.addProperty("output", answer);
+                    reply.addProperty("telemetry_export_ok", false);
+                    replies.println(JSON.toJson(reply));
+                    if (replies.checkError()) {
+                        throw new IOException("could not write a reply to stdout");
+                    }
+                }
+            }
+            return 0;
+        } catch (JsonParseException e) {
+            err.println("Evaluation failed: expected a JSON object with a string id, string input and object otlp.");
+        } catch (LLMUnavailableException e) {
+            if (e.getCause() == null && e.getMessage() != null && e.getMessage().startsWith("No LLM API key")) {
+                err.println("Evaluation failed: set LLM_API_KEY in the process environment.");
+            } else {
+                err.println("Evaluation failed: the model is unavailable. Check credentials, model and call limit.");
+            }
+        } catch (LLMException e) {
+            err.println("Evaluation failed: the model request failed.");
+        } catch (IOException e) {
+            err.println("Evaluation I/O failed: " + e.getMessage());
+        } catch (RuntimeException e) {
+            err.println("Evaluation failed while setting up or running the agent (" + e.getClass().getSimpleName() + ").");
+        } finally {
+            if (data != null) {
+                deleteData(data, err);
+            }
+        }
+        return 1;
+    }
+
+    private static void seed(AgentController controller, PrintStream err) throws IOException {
+        try (InputStream script = EvalSession.class.getResourceAsStream(SEED)) {
+            if (script == null) {
+                throw new IOException("missing packaged seed script " + SEED);
+            }
+            List<String> commands = new String(script.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
+            CLIApp cli = new CLIApp(controller, InputStream.nullInputStream(), err);
+            if (cli.runCommands(commands, SEED) != 0) {
+                throw new IOException("could not load the evaluation seed data");
+            }
+        }
+    }
+
+    private static Request parseRequest(String line) {
+        JsonObject request = JSON.fromJson(line, JsonObject.class);
+        if (request == null || !isString(request.get("id")) || !isString(request.get("input"))
+                || !request.has("otlp") || !request.get("otlp").isJsonObject()) {
+            throw new JsonParseException("Invalid evaluation input");
+        }
+        return new Request(request.get("id").getAsString(), request.get("input").getAsString());
+    }
+
+    private static boolean isString(JsonElement value) {
+        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
+    }
+
+    private static void deleteData(Path data, PrintStream err) {
+        try {
+            List<Path> paths;
+            try (var walk = Files.walk(data)) {
+                paths = walk.sorted(Comparator.reverseOrder()).toList();
+            }
+            for (Path path : paths) {
+                Files.delete(path);
+            }
+        } catch (IOException e) {
+            err.println("Could not remove evaluation data: " + e.getMessage());
+        }
+    }
+
+    private record Request(String id, String input) {
+    }
+}
diff --git a/src/test/java/com/recipeagent/EvalSessionTest.java b/src/test/java/com/recipeagent/EvalSessionTest.java
new file mode 100644
index 0000000..9cabef2
--- /dev/null
+++ b/src/test/java/com/recipeagent/EvalSessionTest.java
@@ -0,0 +1,162 @@
+package com.recipeagent;
+
+import com.google.gson.JsonObject;
+import com.google.gson.JsonParser;
+import com.recipeagent.controller.AgentController;
+import com.recipeagent.llm.LLMClient;
+import com.recipeagent.llm.LLMException;
+import com.recipeagent.llm.LLMResponse;
+import com.recipeagent.storage.JsonStorage;
+import org.junit.jupiter.api.Test;
+import org.junit.jupiter.params.ParameterizedTest;
+import org.junit.jupiter.params.provider.ValueSource;
+
+import java.io.ByteArrayInputStream;
+import java.io.ByteArrayOutputStream;
+import java.io.IOException;
+import java.io.OutputStream;
+import java.io.PrintStream;
+import java.nio.charset.StandardCharsets;
+import java.nio.file.Files;
+import java.nio.file.Path;
+import java.time.Clock;
+import java.util.List;
+import java.util.concurrent.atomic.AtomicInteger;
+import java.util.concurrent.atomic.AtomicReference;
+
+import static org.junit.jupiter.api.Assertions.*;
+
+class EvalSessionTest {
+    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
+    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
+
+    @Test
+    void seedsOneControllerAndPreservesConversationAcrossJsonReplies() {
+        AtomicInteger calls = new AtomicInteger();
+        AtomicReference<AgentController> agent = new AtomicReference<>();
+        AtomicReference<Path> dataDir = new AtomicReference<>();
+        String input = """
+                {"id":"one","input":"Remember tofu.","otlp":{}}
+                {"id":"two","input":"What did I ask you to remember?","otlp":{}}
+                """;
+        int exit = EvalSession.run(input(input), stream(stdout), stream(stderr), data -> {
+            assertNull(dataDir.getAndSet(data));
+            AgentController controller = controller(data, (prompt, tools) -> {
+                assertEquals(13, agent.get().getPantryItems().size());
+                if (calls.incrementAndGet() == 1) {
+                    return LLMResponse.text("I’ll remember tofu.");
+                }
+                assertTrue(prompt.contains("User: Remember tofu."));
+                assertTrue(prompt.contains("Assistant: I’ll remember tofu."));
+                return LLMResponse.text("Tofu.\nUse it in a stir-fry.");
+            });
+            agent.set(controller);
+            return controller;
+        });
+
+        assertEquals(0, exit);
+        assertEquals(2, calls.get());
+        assertEquals(3, agent.get().getCartItems().size());
+        assertEquals(4, agent.get().getSelectedStores().size());
+        assertTrue(agent.get().getFlyers().isEmpty());
+        assertTrue(agent.get().getProfile().getAllergies().contains("peanuts"));
+        assertTrue(agent.get().getProfile().getDislikes().contains("olives"));
+        assertEquals(2, agent.get().getProfile().getDefaultPortions());
+        assertFalse(Files.exists(dataDir.get()));
+        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("pantry add baby spinach"));
+        List<JsonObject> replies = replies();
+        assertEquals(2, replies.size());
+        assertReply(replies.get(0), "one", "I’ll remember tofu.");
+        assertReply(replies.get(1), "two", "Tofu.\nUse it in a stir-fry.");
+    }
+
+    @Test
+    void blankInputRepliesAndAllowsAnotherTurn() {
+        String input = """
+                {"id":"blank","input":"  ","otlp":{}}
+                {"id":"next","input":"What can I cook?","otlp":{}}
+                """;
+        assertEquals(0, run(input, (prompt, tools) -> {
+            assertTrue(prompt.contains("What can I cook?"));
+            return LLMResponse.text("Try eggs and spinach.");
+        }));
+        List<JsonObject> replies = replies();
+        assertEquals(2, replies.size());
+        assertReply(replies.get(0), "blank", "Please type a request.");
+        assertReply(replies.get(1), "next", "Try eggs and spinach.");
+    }
+
+    @ParameterizedTest
+    @ValueSource(strings = {"{", "{id:'1',input:'hello',otlp:{}}", "[]",
+            "{\"id\":1,\"input\":\"hello\",\"otlp\":{}}",
+            "{\"id\":\"1\",\"input\":\"hello\",\"otlp\":null}"})
+    void invalidRequestsFailWithoutWritingStdout(String invalid) {
+        assertEquals(1, run(invalid, (prompt, tools) -> fail("Invalid input reached the model")));
+        assertTrue(replies().isEmpty());
+        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("expected a JSON object"));
+    }
+
+    @Test
+    void immediateEofSucceedsWithoutModelCallsOrReplies() {
+        assertEquals(0, run("", (prompt, tools) -> fail("EOF reached the model")));
+        assertTrue(replies().isEmpty());
+    }
+
+    @Test
+    void missingKeyFailsWithAnEnvironmentDiagnostic() {
+        assertEquals(1, run("{\"id\":\"1\",\"input\":\"hello\",\"otlp\":{}}", null));
+        assertTrue(replies().isEmpty());
+        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("set LLM_API_KEY in the process environment"));
+    }
+
+    @Test
+    void modelFailureExitsNonzeroWithoutPrintingProviderDetails() {
+        assertEquals(1, run("{\"id\":\"1\",\"input\":\"hello\",\"otlp\":{}}", (prompt, tools) -> {
+            throw new LLMException("private provider response");
+        }));
+        assertTrue(replies().isEmpty());
+        String diagnostic = stderr.toString(StandardCharsets.UTF_8);
+        assertTrue(diagnostic.contains("model is unavailable"));
+        assertFalse(diagnostic.contains("private provider response"));
+    }
+
+    @Test
+    void writeFailureExitsNonzero() {
+        OutputStream broken = new OutputStream() {
+            @Override
+            public void write(int value) throws IOException {
+                throw new IOException("pipe closed");
+            }
+        };
+        assertEquals(1, EvalSession.run(input("{\"id\":\"1\",\"input\":\" \",\"otlp\":{}}"),
+                stream(broken), stream(stderr), data -> controller(data, null)));
+        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("could not write a reply to stdout"));
+    }
+
+    private int run(String input, LLMClient client) {
+        return EvalSession.run(input(input), stream(stdout), stream(stderr), data -> controller(data, client));
+    }
+
+    private static AgentController controller(Path data, LLMClient client) {
+        return new AgentController(client, 100, new JsonStorage(data), Clock.systemDefaultZone());
+    }
+
+    private static ByteArrayInputStream input(String text) {
+        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
+    }
+
+    private static PrintStream stream(OutputStream output) {
+        return new PrintStream(output, true, StandardCharsets.UTF_8);
+    }
+
+    private List<JsonObject> replies() {
+        return stdout.toString(StandardCharsets.UTF_8).lines()
+                .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
+    }
+
+    private static void assertReply(JsonObject reply, String id, String answer) {
+        assertEquals(id, reply.get("id").getAsString());
+        assertEquals(answer, reply.get("output").getAsString());
+        assertFalse(reply.get("telemetry_export_ok").getAsBoolean());
+    }
+}
```
