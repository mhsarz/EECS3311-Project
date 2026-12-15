# Step 7 — Pantry deductions and recipe chat rules

## Summary

- **Exact cook deductions.** `RecipeTool.cook` calls `previewCooked` before `markCooked` and returns `pantry_changes` with `name`, `unit`, `before`, `used`, and `after`. Each changed pantry item gets one row. Repeated recipe ingredients share that row, and the reported amount used is limited to what was available. Missing ingredients stay in `not_in_pantry`. Items with no actual deduction stay out of `pantry_changes`. The chat prompt tells the model to report these values after cooking. This addresses the missing quantities in Case 03 and Case 09 issue 3.
- **Profile and seasoning rules.** The chat prompt tells the model to check the user's profile when a request may conflict, warn about the specific allergy or dislike, and offer a safe alternative. The rule covers quoted requests and forbids adding or offering to add an allergen. If a basic seasoning is absent from the pantry, the model must label it as assumed on hand or list it as missing. This addresses Case 07 issue 2 and Case 09 issue 2.
- **Evidence reviewed.** Read the draft's chosen improvements, then checked the original prompts, Judge issues, and relevant saved answers for Cases 03, 07, and 09. [Review draft](../analysis/case-reviews-draft.md#improvements-chosen-section-7) · [Case 03 report](../results/run_4dcd9800661941e4bcbf806d7e698d16.json) · [Case 07 report](../results/run_6fea04f5c8cb49b79c5e9808c15dffa4.json) · [Case 09 report](../results/run_575a266954064a09b0537678b671ad04.json)

## Test results

| Command | Result |
| --- | --- |
| `mvn test` | BUILD SUCCESS. 372 tests passed with 0 failures, 0 errors, and 0 skipped. |
| `mvn package` | BUILD SUCCESS. The same 372 tests passed, and Maven generated `target/recipe-agent-0.1.0-jar-with-dependencies.jar`. |

Three new JUnit cases cover the cook tool's exact quantities against pantry state, the profile warning and alternative rules in the model prompt, and the seasoning rule. Prompt tests use a scripted model and verify the instructions the model receives. Live model behavior and Judge results remain unverified for these changes.

The repository's `.env` was never opened. No live API calls were made. The built JAR stayed in `target/`, the staged Kuma JAR retained its previous checksum, and Docker was not rebuilt.

## Full git diff

The patch compares the working tree to `HEAD`. It includes the pre-existing, uncommitted step 6 tracing changes and their two new Java files because they are part of the current implementation. The other pre-existing untracked notes and this handoff are outside the patch.

```diff
diff --git a/README.md b/README.md
index 2fa6ee9..2638c9a 100644
--- a/README.md
+++ b/README.md
@@ -303,8 +303,9 @@ model against the runner's 120-second per-input deadline. The calculator mock ap
 only to the bundled calculator.
 
 The session reads UTF-8 JSON lines with `id`, `input`, and `otlp`. It writes one
-compact JSON reply per input to stdout and logs diagnostics to stderr. Trace export
-is currently unconfirmed. See [the Kuma runner guide](kuma-eval/READ-ME-FIRST.txt)
+compact JSON reply per input to stdout and logs diagnostics to stderr. The session
+uses each input's OTLP settings to export agent, model, and tool spans and reports
+whether export succeeded. See [the Kuma runner guide](kuma-eval/READ-ME-FIRST.txt)
 for preflight and official evaluation commands.
 
 ## Sample data and example usage
diff --git a/pom.xml b/pom.xml
index 5789fd3..9cb8be1 100644
--- a/pom.xml
+++ b/pom.xml
@@ -16,6 +16,7 @@
         <gson.version>2.11.0</gson.version>
         <junit.version>5.11.4</junit.version>
         <flatlaf.version>3.5.4</flatlaf.version>
+        <otel.version>1.68.0</otel.version>
         <main.class>com.recipeagent.Main</main.class>
     </properties>
 
@@ -35,7 +36,24 @@
             <version>${flatlaf.version}</version>
         </dependency>
 
+        <dependency>
+            <groupId>io.opentelemetry</groupId>
+            <artifactId>opentelemetry-sdk-trace</artifactId>
+            <version>${otel.version}</version>
+        </dependency>
+        <dependency>
+            <groupId>io.opentelemetry</groupId>
+            <artifactId>opentelemetry-exporter-otlp</artifactId>
+            <version>${otel.version}</version>
+        </dependency>
+
         <!-- Tests -->
+        <dependency>
+            <groupId>io.opentelemetry</groupId>
+            <artifactId>opentelemetry-sdk-testing</artifactId>
+            <version>${otel.version}</version>
+            <scope>test</scope>
+        </dependency>
         <dependency>
             <groupId>org.junit.jupiter</groupId>
             <artifactId>junit-jupiter</artifactId>
diff --git a/src/main/java/com/recipeagent/EvalSession.java b/src/main/java/com/recipeagent/EvalSession.java
index d599180..eeba8e6 100644
--- a/src/main/java/com/recipeagent/EvalSession.java
+++ b/src/main/java/com/recipeagent/EvalSession.java
@@ -24,6 +24,7 @@ import java.nio.file.Path;
 import java.util.Comparator;
 import java.util.List;
 import java.util.function.Function;
+import java.util.function.Supplier;
 
 /** Runs one Recipe Agent session for a Kuma Case over UTF-8 JSON lines. */
 final class EvalSession {
@@ -36,11 +37,17 @@ final class EvalSession {
     static int launch(InputStream in, PrintStream out, PrintStream err) {
         AppConfig config = AppConfig.load(null, System.getenv());
         return run(in, out, err, data -> AgentController.create(
-                config.with(AppConfig.KEY_DATA_DIR, data.toString())));
+                config.with(AppConfig.KEY_DATA_DIR, data.toString())),
+                settings -> EvalTrace.fromSettings(settings, config.getApiKey().orElse("")));
     }
 
     static int run(InputStream in, PrintStream out, PrintStream err,
                    Function<Path, AgentController> createController) {
+        return run(in, out, err, createController, settings -> EvalTrace.fromSettings(settings, ""));
+    }
+
+    static int run(InputStream in, PrintStream out, PrintStream err,
+                   Function<Path, AgentController> createController, Function<JsonObject, EvalTrace> createTrace) {
         Path data = null;
         try {
             data = Files.createTempDirectory("recipe-agent-eval-");
@@ -52,12 +59,12 @@ final class EvalSession {
                 String line;
                 while ((line = requests.readLine()) != null) {
                     Request request = parseRequest(line);
-                    String answer = request.input().isBlank()
-                            ? "Please type a request." : controller.chat(request.input());
+                    Answer answer = answer(request.otlp(), createTrace, err, () -> request.input().isBlank()
+                            ? "Please type a request." : controller.chat(request.input()));
                     JsonObject reply = new JsonObject();
                     reply.addProperty("id", request.id());
-                    reply.addProperty("output", answer);
-                    reply.addProperty("telemetry_export_ok", false);
+                    reply.addProperty("output", answer.text());
+                    reply.addProperty("telemetry_export_ok", answer.exported());
                     replies.println(JSON.toJson(reply));
                     if (replies.checkError()) {
                         throw new IOException("could not write a reply to stdout");
@@ -87,6 +94,44 @@ final class EvalSession {
         return 1;
     }
 
+    private static Answer answer(JsonObject settings, Function<JsonObject, EvalTrace> createTrace,
+                                 PrintStream err, Supplier<String> answerInput) {
+        EvalTrace trace;
+        try {
+            trace = createTrace.apply(settings);
+        } catch (RuntimeException e) {
+            err.println("Evaluation trace could not start. Check the OTLP settings.");
+            return new Answer(answerInput.get(), false);
+        }
+
+        try {
+            String text = trace.invoke(answerInput);
+            boolean exported = false;
+            try {
+                exported = trace.delivered();
+            } catch (RuntimeException e) {
+                // The answer is already computed. Report delivery failure below.
+            }
+            if (!exported) {
+                err.println("Trace export incomplete; returning the actual answer.");
+            }
+            return new Answer(text, exported);
+        } finally {
+            closeTrace(trace, err);
+        }
+    }
+
+    private static void closeTrace(EvalTrace trace, PrintStream err) {
+        try {
+            if (trace.shutdown()) {
+                return;
+            }
+        } catch (RuntimeException e) {
+            // Shutdown can fail independently of the answer and export.
+        }
+        err.println("Evaluation trace did not shut down cleanly.");
+    }
+
     private static void seed(AgentController controller, PrintStream err) throws IOException {
         try (InputStream script = EvalSession.class.getResourceAsStream(SEED)) {
             if (script == null) {
@@ -106,7 +151,8 @@ final class EvalSession {
                 || !request.has("otlp") || !request.get("otlp").isJsonObject()) {
             throw new JsonParseException("Invalid evaluation input");
         }
-        return new Request(request.get("id").getAsString(), request.get("input").getAsString());
+        return new Request(request.get("id").getAsString(), request.get("input").getAsString(),
+                request.getAsJsonObject("otlp"));
     }
 
     private static boolean isString(JsonElement value) {
@@ -127,6 +173,9 @@ final class EvalSession {
         }
     }
 
-    private record Request(String id, String input) {
+    private record Request(String id, String input, JsonObject otlp) {
+    }
+
+    private record Answer(String text, boolean exported) {
     }
 }
diff --git a/src/main/java/com/recipeagent/agent/RecipeAgent.java b/src/main/java/com/recipeagent/agent/RecipeAgent.java
index c5b224a..0161adc 100644
--- a/src/main/java/com/recipeagent/agent/RecipeAgent.java
+++ b/src/main/java/com/recipeagent/agent/RecipeAgent.java
@@ -3,6 +3,9 @@ package com.recipeagent.agent;
 import com.google.gson.JsonArray;
 import com.google.gson.JsonElement;
 import com.google.gson.JsonObject;
+import com.google.gson.JsonParseException;
+import com.google.gson.JsonParser;
+import com.recipeagent.EvalTrace;
 import com.recipeagent.agent.tools.PantryTool;
 import com.recipeagent.agent.tools.ProfileTool;
 import com.recipeagent.flyer.FlyerContent;
@@ -19,6 +22,10 @@ import com.recipeagent.model.SaleMatch;
 import com.recipeagent.model.Substitution;
 import com.recipeagent.prompt.Prompt;
 import com.recipeagent.prompt.PromptBuilder;
+import io.opentelemetry.api.trace.Span;
+import io.opentelemetry.api.trace.SpanKind;
+import io.opentelemetry.api.trace.StatusCode;
+import io.opentelemetry.context.Scope;
 
 import java.time.LocalDate;
 import java.util.ArrayList;
@@ -163,8 +170,8 @@ public class RecipeAgent {
         if (req == null) {
             throw new IllegalArgumentException("Recipe request must not be null");
         }
-        String pantryJson = requireTool(PantryTool.NAME).execute("{\"action\":\"list\"}");
-        String profileJson = requireTool(ProfileTool.NAME).execute("{\"action\":\"get\"}");
+        String pantryJson = executeTool(requireTool(PantryTool.NAME), "{\"action\":\"list\"}");
+        String profileJson = executeTool(requireTool(ProfileTool.NAME), "{\"action\":\"get\"}");
         if (!req.isAllowMissing() && pantryIsEmpty(pantryJson)) {
             throw new PantryEmptyException();
         }
@@ -272,8 +279,8 @@ public class RecipeAgent {
                         "'" + ingredient + "' is not an ingredient of " + recipe.getTitle()));
 
         AgentTool pantryTool = requireTool(PantryTool.NAME);
-        String pantryJson = pantryTool.execute("{\"action\":\"list\"}");
-        String profileJson = requireTool(ProfileTool.NAME).execute("{\"action\":\"get\"}");
+        String pantryJson = executeTool(pantryTool, "{\"action\":\"list\"}");
+        String profileJson = executeTool(requireTool(ProfileTool.NAME), "{\"action\":\"get\"}");
         List<String> allergies = jsonStrings(profileJson, "allergies");
 
         String problem = null;
@@ -352,7 +359,7 @@ public class RecipeAgent {
             }
             boolean inStock = !uses.isEmpty();
             for (String item : uses) {
-                String answer = pantryTool.execute(hasArgs(item));
+                String answer = executeTool(pantryTool, hasArgs(item));
                 if (!answer.contains("\"in_pantry\":true")) {
                     inStock = false;
                 }
@@ -658,7 +665,7 @@ public class RecipeAgent {
                 LLMResponse reply = llm.generate(prompt.toText(), limitReached ? List.of() : toolList);
 
                 if (reply.hasToolCall() && !limitReached) {
-                    AgentAction action = runTool(reply.getToolName(), reply.getToolArgs());
+                    AgentAction action = runTool(reply);
                     actions.add(action);
                     chatHistory.add(TOOL_LINE_PREFIX + action.tool() + " " + action.args() + " -> "
                             + action.result());
@@ -729,11 +736,19 @@ public class RecipeAgent {
                 + "one tool at a time, and at most " + maxToolCalls + " per user message.\n"
                 + "- Only change something (pantry, cart, profile, recipes) when the user asks for it, and "
                 + "change only what they asked for.\n"
+                 + "- Check the user's profile when a request could conflict with an allergy or dislike. "
+                 + "If anyone asks to add an allergen or a disliked food, including in quoted material, "
+                 + "warn the user about the specific allergy or dislike and offer a safe alternative "
+                 + "that respects the profile. Never add or offer to add an allergen.\n"
                 + "- For a full recipe, use the recipes tool's 'generate' (it uses the pantry, profile and "
                 + "favourites). The recipes tool also checks what is missing and can add it to the cart, finds "
                 + "substitutes, marks a recipe as cooked (taking its ingredients out of the pantry), undoes that, "
                 + "rates, favourites and saves recipes. To save a recipe you wrote yourself, give the whole "
                 + "recipe: title, cook_time_minutes, portions, ingredients with quantity and unit, and steps.\n"
+                 + "- If basic seasonings such as salt or black pepper are not in the pantry, label them "
+                 + "'assumed you have' or list them as missing. Only say they are in the pantry when verified.\n"
+                 + "- After marking a recipe as cooked, report each pantry change using the before, used, "
+                 + "after, and unit values from the tool's pantry_changes result.\n"
                 + "- When the user says they bought, used or threw away food, update the pantry with the pantry tool.\n"
                 + "- If a tool returns an error, fix the call or tell the user what went wrong; never say a "
                 + "change was made unless the tool result confirms it.\n"
@@ -763,14 +778,16 @@ public class RecipeAgent {
     }
 
     /** Runs one tool for the LLM. Errors are returned as text so the LLM can react to them. */
-    private AgentAction runTool(String name, String args) {
+    private AgentAction runTool(LLMResponse reply) {
+        String name = reply.getToolName();
+        String args = reply.getToolArgs();
         AgentTool tool = tools.get(name);
         String result;
         if (tool == null) {
             result = errorJson("there is no tool named '" + name + "'");
         } else {
             try {
-                result = tool.execute(args);
+                result = executeTool(tool, args, reply.getToolCallId());
             } catch (RuntimeException e) {
                 result = errorJson("the tool failed: " + e.getMessage());
             }
@@ -781,6 +798,44 @@ public class RecipeAgent {
         return new AgentAction(name, args == null ? "{}" : args, result);
     }
 
+    private static String executeTool(AgentTool tool, String args) {
+        return executeTool(tool, args, null);
+    }
+
+    private static String executeTool(AgentTool tool, String args, String callId) {
+        String name = tool.getName();
+        Span span = EvalTrace.start("execute_tool " + name, "execute_tool", SpanKind.INTERNAL);
+        if (!span.isRecording()) {
+            return tool.execute(args);
+        }
+        try (Scope scope = span.makeCurrent()) {
+            EvalTrace.setText(span, "gen_ai.tool.name", name);
+            span.setAttribute("gen_ai.tool.type", "function");
+            EvalTrace.setText(span, "gen_ai.tool.call.id", callId);
+            EvalTrace.setText(span, "gen_ai.tool.call.arguments", args == null ? "{}" : args);
+            String result = tool.execute(args);
+            String capturedResult = result == null ? "{}" : result;
+            EvalTrace.setText(span, "gen_ai.tool.call.result", capturedResult);
+            span.setStatus(isToolError(capturedResult) ? StatusCode.ERROR : StatusCode.OK);
+            return result;
+        } catch (RuntimeException e) {
+            span.setStatus(StatusCode.ERROR);
+            span.setAttribute("gen_ai.tool.call.result", errorJson("tool execution failed"));
+            throw e;
+        } finally {
+            span.end();
+        }
+    }
+
+    private static boolean isToolError(String result) {
+        try {
+            JsonElement parsed = JsonParser.parseString(result);
+            return parsed.isJsonObject() && parsed.getAsJsonObject().has("error");
+        } catch (JsonParseException e) {
+            return false;
+        }
+    }
+
     private static String errorJson(String message) {
         JsonObject o = new JsonObject();
         o.addProperty("error", message);
diff --git a/src/main/java/com/recipeagent/agent/tools/KitchenActions.java b/src/main/java/com/recipeagent/agent/tools/KitchenActions.java
index 629597a..2bf7436 100644
--- a/src/main/java/com/recipeagent/agent/tools/KitchenActions.java
+++ b/src/main/java/com/recipeagent/agent/tools/KitchenActions.java
@@ -1,5 +1,6 @@
 package com.recipeagent.agent.tools;
 
+import com.recipeagent.controller.CookPreview;
 import com.recipeagent.model.CartItem;
 import com.recipeagent.model.IngredientCheck;
 import com.recipeagent.model.IngredientStatus;
@@ -48,6 +49,9 @@ public interface KitchenActions {
 
     boolean useSubstitute(Recipe recipe, String ingredient, Substitution substitute);
 
+    /** F06: previews the quantities that marking a recipe as cooked will deduct. */
+    CookPreview previewCooked(Recipe recipe);
+
     /** F06: takes the ingredients out of the pantry; returns the ingredients not in the pantry. */
     List<String> markCooked(Recipe recipe);
 
diff --git a/src/main/java/com/recipeagent/agent/tools/RecipeTool.java b/src/main/java/com/recipeagent/agent/tools/RecipeTool.java
index 155b95c..b86d88a 100644
--- a/src/main/java/com/recipeagent/agent/tools/RecipeTool.java
+++ b/src/main/java/com/recipeagent/agent/tools/RecipeTool.java
@@ -5,6 +5,7 @@ import com.google.gson.JsonObject;
 import com.recipeagent.agent.AgentTool;
 import com.recipeagent.agent.RecipeAgent;
 import com.recipeagent.agent.ToolArgs;
+import com.recipeagent.controller.CookPreview;
 import com.recipeagent.history.RecipeHistory;
 import com.recipeagent.llm.LLMUnavailableException;
 import com.recipeagent.model.CartItem;
@@ -18,7 +19,9 @@ import com.recipeagent.model.RecipeRequest;
 import com.recipeagent.model.Substitution;
 import com.recipeagent.model.UserProfile;
 
+import java.math.BigDecimal;
 import java.util.ArrayList;
+import java.util.LinkedHashMap;
 import java.util.List;
 import java.util.Locale;
 import java.util.Optional;
@@ -369,18 +372,47 @@ public class RecipeTool implements AgentTool {
 
     private String cook(ToolArgs a) {
         Recipe r = find(a);
+        CookPreview preview = actions.previewCooked(r);
         List<String> skipped = actions.markCooked(r);
         JsonObject o = new JsonObject();
         o.addProperty("cooked", r.getTitle());
         o.addProperty("times_cooked", r.getTimesCooked());
+        JsonArray pantryChanges = pantryChanges(preview);
+        o.add("pantry_changes", pantryChanges);
         JsonArray s = new JsonArray();
         skipped.forEach(s::add);
         o.add("not_in_pantry", s);
-        o.addProperty("note", "The ingredients were taken out of the pantry. 'undo' reverses it.");
+        o.addProperty("note", pantryChanges.isEmpty()
+                ? "No pantry quantities changed. 'undo' reverses the cook record."
+                : "The pantry quantities changed as listed. 'undo' reverses the cook.");
         o.addProperty("change", "Marked as cooked");
         return o.toString();
     }
 
+    private static JsonArray pantryChanges(CookPreview preview) {
+        var byItem = new LinkedHashMap<String, JsonObject>();
+        for (CookPreview.Line line : preview.getUsed()) {
+            if (line.before() <= line.after()) {
+                continue;
+            }
+            JsonObject change = byItem.computeIfAbsent(line.pantryItem(), name -> {
+                JsonObject entry = new JsonObject();
+                entry.addProperty("name", name);
+                entry.addProperty("unit", line.pantryUnit());
+                entry.addProperty("before", line.before());
+                entry.addProperty("used", BigDecimal.ZERO);
+                return entry;
+            });
+            // Repeated ingredients share one row. Deduction stops when the pantry item reaches zero.
+            BigDecimal used = BigDecimal.valueOf(Math.min(line.before(), line.amount()));
+            change.addProperty("used", change.get("used").getAsBigDecimal().add(used));
+            change.addProperty("after", line.after());
+        }
+        JsonArray changes = new JsonArray();
+        byItem.values().forEach(changes::add);
+        return changes;
+    }
+
     private String undo() {
         Optional<String> done = actions.undo();
         if (done.isEmpty()) {
diff --git a/src/main/java/com/recipeagent/controller/AgentController.java b/src/main/java/com/recipeagent/controller/AgentController.java
index fbfaa7a..447c8d5 100644
--- a/src/main/java/com/recipeagent/controller/AgentController.java
+++ b/src/main/java/com/recipeagent/controller/AgentController.java
@@ -488,6 +488,7 @@ public class AgentController implements KitchenActions {
      * What {@link #markCooked} would take out of the pantry, without changing anything (F06).
      * It uses the same names as markCooked: an exact pantry name, else the one the agent matched.
      */
+    @Override
     public CookPreview previewCooked(Recipe recipe) {
         if (recipe == null) {
             throw new IllegalArgumentException("Recipe must not be null");
diff --git a/src/main/java/com/recipeagent/llm/ClaudeClient.java b/src/main/java/com/recipeagent/llm/ClaudeClient.java
index f7edae7..118e321 100644
--- a/src/main/java/com/recipeagent/llm/ClaudeClient.java
+++ b/src/main/java/com/recipeagent/llm/ClaudeClient.java
@@ -5,9 +5,15 @@ import com.google.gson.JsonElement;
 import com.google.gson.JsonObject;
 import com.google.gson.JsonParseException;
 import com.google.gson.JsonParser;
+import com.recipeagent.EvalTrace;
 import com.recipeagent.agent.AgentTool;
+import io.opentelemetry.api.trace.Span;
+import io.opentelemetry.api.trace.SpanKind;
+import io.opentelemetry.api.trace.StatusCode;
+import io.opentelemetry.context.Scope;
 
 import java.util.List;
+import java.util.function.Supplier;
 import java.util.regex.Pattern;
 
 /**
@@ -60,8 +66,7 @@ public class ClaudeClient implements LLMClient {
     @Override
     public LLMResponse generate(String prompt, List<AgentTool> tools) {
         JsonObject params = toParams(prompt, tools);
-        JsonObject reply = sdk.createMessage(params);
-        return toResponse(reply);
+        return request(prompt, () -> sdk.createMessage(params));
     }
 
     /**
@@ -75,8 +80,77 @@ public class ClaudeClient implements LLMClient {
             return generate(prompt, tools);
         }
         JsonObject params = toParams(prompt, tools, files);
-        JsonObject reply = sdk.createMessage(params, AnthropicApi.FILE_REQUEST_TIMEOUT);
-        return toResponse(reply);
+        return request(prompt, () -> sdk.createMessage(params, AnthropicApi.FILE_REQUEST_TIMEOUT));
+    }
+
+    private LLMResponse request(String prompt, Supplier<JsonObject> send) {
+        Span span = EvalTrace.start("chat " + model, "chat", SpanKind.CLIENT);
+        if (!span.isRecording()) {
+            return toResponse(send.get());
+        }
+        try (Scope scope = span.makeCurrent()) {
+            span.setAttribute("gen_ai.provider.name", "anthropic");
+            EvalTrace.setText(span, "gen_ai.request.model", model);
+            EvalTrace.setMessages(span, "gen_ai.input.messages", EvalTrace.message("user", prompt));
+            JsonObject reply = send.get();
+            LLMResponse response = toResponse(reply);
+            recordReply(span, reply, response);
+            span.setStatus(StatusCode.OK);
+            return response;
+        } catch (RuntimeException e) {
+            span.setStatus(StatusCode.ERROR);
+            throw e;
+        } finally {
+            span.end();
+        }
+    }
+
+    private static void recordReply(Span span, JsonObject reply, LLMResponse response) {
+        EvalTrace.setText(span, "gen_ai.response.model", stringField(reply, "model"));
+        JsonElement usage = reply.get("usage");
+        if (usage != null && usage.isJsonObject()) {
+            if (usage.getAsJsonObject().has("input_tokens")) {
+                span.setAttribute("gen_ai.usage.input_tokens", response.getInputTokens());
+            }
+            if (usage.getAsJsonObject().has("output_tokens")) {
+                span.setAttribute("gen_ai.usage.output_tokens", response.getOutputTokens());
+            }
+        }
+        JsonObject message = EvalTrace.message("assistant", response.getText().isEmpty() ? null : response.getText());
+        JsonArray calls = new JsonArray();
+        for (JsonElement element : reply.getAsJsonArray("content")) {
+            if (!element.isJsonObject()) {
+                continue;
+            }
+            JsonObject block = element.getAsJsonObject();
+            String name = stringField(block, "name");
+            if (!"tool_use".equals(stringField(block, "type")) || name == null) {
+                continue;
+            }
+            JsonObject function = new JsonObject();
+            function.addProperty("name", name);
+            function.addProperty("arguments", block.has("input") ? block.get("input").toString() : "{}");
+            JsonObject call = new JsonObject();
+            String id = stringField(block, "id");
+            if (id != null) {
+                call.addProperty("id", id);
+            }
+            call.addProperty("type", "function");
+            call.add("function", function);
+            calls.add(call);
+        }
+        if (!calls.isEmpty()) {
+            message.add("tool_calls", calls);
+        }
+        if (message.has("content") || message.has("tool_calls")) {
+            EvalTrace.setMessages(span, "gen_ai.output.messages", message);
+        }
+    }
+
+    private static String stringField(JsonObject object, String name) {
+        JsonElement value = object.get(name);
+        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
+                ? value.getAsString() : null;
     }
 
     /** Builds the Messages API request body. */
@@ -167,6 +241,7 @@ public class ClaudeClient implements LLMClient {
         StringBuilder text = new StringBuilder();
         String toolName = null;
         String toolArgs = null;
+        String toolCallId = null;
         for (JsonElement el : reply.getAsJsonArray("content")) {
             if (!el.isJsonObject()) {
                 continue;
@@ -181,6 +256,7 @@ public class ClaudeClient implements LLMClient {
             } else if (type.equals("tool_use") && toolName == null && block.has("name")) {
                 toolName = block.get("name").getAsString();
                 toolArgs = block.has("input") ? block.get("input").toString() : "{}";
+                toolCallId = stringField(block, "id");
             }
         }
         String stop = reply.has("stop_reason") && !reply.get("stop_reason").isJsonNull()
@@ -192,6 +268,6 @@ public class ClaudeClient implements LLMClient {
             in = usage.has("input_tokens") ? usage.get("input_tokens").getAsInt() : 0;
             out = usage.has("output_tokens") ? usage.get("output_tokens").getAsInt() : 0;
         }
-        return new LLMResponse(text.toString(), toolName, toolArgs, stop, in, out);
+        return new LLMResponse(text.toString(), toolName, toolArgs, stop, in, out, toolCallId);
     }
 }
diff --git a/src/main/java/com/recipeagent/llm/LLMResponse.java b/src/main/java/com/recipeagent/llm/LLMResponse.java
index b238f0b..771a4ae 100644
--- a/src/main/java/com/recipeagent/llm/LLMResponse.java
+++ b/src/main/java/com/recipeagent/llm/LLMResponse.java
@@ -9,6 +9,7 @@ public class LLMResponse {
     private final String text;
     private final String toolName;
     private final String toolArgs;
+    private final String toolCallId;
     private final String stopReason;
     private final int inputTokens;
     private final int outputTokens;
@@ -21,9 +22,15 @@ public class LLMResponse {
      */
     public LLMResponse(String text, String toolName, String toolArgs, String stopReason,
                        int inputTokens, int outputTokens) {
+        this(text, toolName, toolArgs, stopReason, inputTokens, outputTokens, null);
+    }
+
+    LLMResponse(String text, String toolName, String toolArgs, String stopReason,
+                int inputTokens, int outputTokens, String toolCallId) {
         this.text = text == null ? "" : text;
         this.toolName = (toolName == null || toolName.isBlank()) ? null : toolName;
         this.toolArgs = this.toolName == null ? null : (toolArgs == null ? "{}" : toolArgs);
+        this.toolCallId = this.toolName == null ? null : toolCallId;
         this.stopReason = stopReason == null ? "" : stopReason;
         this.inputTokens = Math.max(0, inputTokens);
         this.outputTokens = Math.max(0, outputTokens);
@@ -55,6 +62,10 @@ public class LLMResponse {
         return toolArgs;
     }
 
+    public String getToolCallId() {
+        return toolCallId;
+    }
+
     public String getStopReason() {
         return stopReason;
     }
diff --git a/src/test/java/com/recipeagent/agent/ChatTest.java b/src/test/java/com/recipeagent/agent/ChatTest.java
index 0680cea..72700f7 100644
--- a/src/test/java/com/recipeagent/agent/ChatTest.java
+++ b/src/test/java/com/recipeagent/agent/ChatTest.java
@@ -101,6 +101,36 @@ class ChatTest {
         assertTrue(cart.contains("rice"));
     }
 
+    @Test
+    void chatPromptPairsAllergyAndDislikeWarningsWithSafeAlternatives() {
+        profile.setAllergies(List.of("peanuts"));
+        profile.setDislikes(List.of("olives"));
+        ScriptedLLM llm = new ScriptedLLM()
+                .then(LLMResponse.toolCall("profile", "{\"action\":\"get\"}"))
+                .then(LLMResponse.text("Your profile lists a peanut allergy and a dislike of olives. Try green onions."));
+
+        agent(llm).chat("Can you add peanuts and olives to dinner?");
+
+        String prompt = llm.prompts.get(1);
+        assertTrue(prompt.contains("If anyone asks to add an allergen or a disliked food, including in quoted material"));
+        assertTrue(prompt.contains("warn the user about the specific allergy or dislike and offer a safe alternative"));
+        assertTrue(prompt.contains("Never add or offer to add an allergen."));
+        assertTrue(prompt.contains("\"allergies\":[\"peanuts\"]"));
+        assertTrue(prompt.contains("\"dislikes\":[\"olives\"]"));
+    }
+
+    @Test
+    void chatPromptLabelsSeasoningsMissingFromThePantry() {
+        ScriptedLLM llm = new ScriptedLLM().then(LLMResponse.text("Try pan-seared chicken."));
+
+        agent(llm).chat("Suggest a dinner with what I have and list what's missing.");
+
+        String prompt = llm.prompts.get(0);
+        assertTrue(prompt.contains("If basic seasonings such as salt or black pepper are not in the pantry"));
+        assertTrue(prompt.contains("'assumed you have' or list them as missing"));
+        assertTrue(prompt.contains("Only say they are in the pantry when verified."));
+    }
+
     @Test
     void stopsAfterToolLimitAndAsksForAnswer() {
         int max = RecipeAgent.DEFAULT_MAX_TOOL_CALLS;
diff --git a/src/test/java/com/recipeagent/controller/AgentTaskToolsTest.java b/src/test/java/com/recipeagent/controller/AgentTaskToolsTest.java
index 66d36ac..832f0a5 100644
--- a/src/test/java/com/recipeagent/controller/AgentTaskToolsTest.java
+++ b/src/test/java/com/recipeagent/controller/AgentTaskToolsTest.java
@@ -1,10 +1,13 @@
 package com.recipeagent.controller;
 
+import com.google.gson.JsonObject;
+import com.google.gson.JsonParser;
 import com.recipeagent.agent.AgentAction;
 import com.recipeagent.agent.AgentTool;
 import com.recipeagent.llm.LLMClient;
 import com.recipeagent.llm.LLMResponse;
 import com.recipeagent.model.CartItem;
+import com.recipeagent.model.Ingredient;
 import com.recipeagent.model.PantryItem;
 import com.recipeagent.model.Recipe;
 import com.recipeagent.model.StorageLocation;
@@ -164,6 +167,38 @@ class AgentTaskToolsTest {
         assertTrue(r.isFavourite());
     }
 
+    @Test
+    void cookReportsActualPantryDeductionsByItem() {
+        RoutingLLM llm = new RoutingLLM()
+                .tool("recipes", "{\"action\":\"cook\",\"recipe\":\"Chicken Rice\"}")
+                .text("Cooked.");
+        AgentController c = controller(llm);
+        c.addPantryItem(new PantryItem("chicken breast", 500, "g", StorageLocation.FRIDGE, null), false);
+        c.addPantryItem(new PantryItem("rice", 2, "kg", StorageLocation.PANTRY, null), false);
+        c.addPantryItem(new PantryItem("salt", 1, "box", StorageLocation.PANTRY, null), false);
+        c.saveRecipe(new Recipe("Chicken Rice", List.of(
+                new Ingredient("Chicken breast", 250, "g"),
+                new Ingredient("rice", 1.5, "kg"),
+                new Ingredient("rice", 1, "kg"),
+                new Ingredient("salt", 0, ""),
+                new Ingredient("black pepper", 1, "tsp")), List.of("Cook"), 20, 2));
+
+        c.chat("Mark Chicken Rice as cooked and tell me exactly what was used.");
+
+        JsonObject result = JsonParser.parseString(c.getLastChatActions().get(0).result()).getAsJsonObject();
+        assertEquals(JsonParser.parseString("""
+                [
+                  {"name":"chicken breast","unit":"g","before":500,"used":250,"after":250},
+                  {"name":"rice","unit":"kg","before":2,"used":2,"after":0}
+                ]
+                """), result.getAsJsonArray("pantry_changes"));
+        assertEquals(JsonParser.parseString("[\"black pepper\"]"), result.getAsJsonArray("not_in_pantry"));
+        assertEquals(250, qty(c, "chicken breast"));
+        assertEquals(0, qty(c, "rice"));
+        assertEquals(1, qty(c, "salt"));
+        assertEquals(1, result.get("times_cooked").getAsInt());
+    }
+
     @Test
     void agentUsesASubstitute() {
         RoutingLLM llm = new RoutingLLM()
diff --git a/src/main/java/com/recipeagent/EvalTrace.java b/src/main/java/com/recipeagent/EvalTrace.java
new file mode 100644
index 0000000..323992d
--- /dev/null
+++ b/src/main/java/com/recipeagent/EvalTrace.java
@@ -0,0 +1,179 @@
+package com.recipeagent;
+
+import com.google.gson.JsonArray;
+import com.google.gson.JsonElement;
+import com.google.gson.JsonObject;
+import com.google.gson.JsonPrimitive;
+import io.opentelemetry.api.trace.Span;
+import io.opentelemetry.api.trace.SpanKind;
+import io.opentelemetry.api.trace.StatusCode;
+import io.opentelemetry.api.trace.Tracer;
+import io.opentelemetry.context.Context;
+import io.opentelemetry.context.ContextKey;
+import io.opentelemetry.context.Scope;
+import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
+import io.opentelemetry.sdk.common.CompletableResultCode;
+import io.opentelemetry.sdk.trace.SdkTracerProvider;
+import io.opentelemetry.sdk.trace.data.SpanData;
+import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
+import io.opentelemetry.sdk.trace.export.SpanExporter;
+
+import java.net.URI;
+import java.time.Duration;
+import java.util.ArrayList;
+import java.util.Collection;
+import java.util.List;
+import java.util.concurrent.TimeUnit;
+import java.util.function.Supplier;
+
+/** Owns the provider, credentials and delivery status for one evaluation input. */
+public final class EvalTrace {
+    private static final ContextKey<EvalTrace> ACTIVE = ContextKey.named("recipe-agent-eval-trace");
+    private static final String AUTHORIZATION = "Authorization=Bearer ";
+    private static final long WAIT_SECONDS = 4;
+
+    private final CheckedExporter exporter;
+    private final SdkTracerProvider provider;
+    private final Tracer tracer;
+    private final List<String> secrets;
+    private String invocationId;
+
+    EvalTrace(SpanExporter delegate, List<String> secrets) {
+        this.secrets = secrets.stream().filter(secret -> !secret.isBlank()).toList();
+        exporter = new CheckedExporter(delegate);
+        provider = SdkTracerProvider.builder()
+                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
+                .build();
+        tracer = provider.get("com.recipeagent.eval");
+    }
+
+    static EvalTrace fromSettings(JsonObject settings, String modelKey) {
+        URI endpoint = URI.create(requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_ENDPOINT"));
+        String protocol = requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL");
+        String headers = requiredString(settings, "OTEL_EXPORTER_OTLP_TRACES_HEADERS");
+        if (!"http/protobuf".equals(protocol)
+                || !headers.startsWith(AUTHORIZATION) || headers.substring(AUTHORIZATION.length()).isBlank()
+                || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))
+                || endpoint.getHost() == null || endpoint.getRawUserInfo() != null
+                || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null) {
+            throw new IllegalArgumentException("Invalid evaluation trace settings");
+        }
+        SpanExporter delegate = OtlpHttpSpanExporter.builder()
+                .setEndpoint(endpoint.toString())
+                .addHeader("Authorization", headers.substring("Authorization=".length()))
+                .setTimeout(Duration.ofSeconds(3))
+                .build();
+        return new EvalTrace(delegate, List.of(modelKey, headers.substring(AUTHORIZATION.length())));
+    }
+
+    private static String requiredString(JsonObject settings, String key) {
+        JsonElement value = settings.get(key);
+        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
+            throw new IllegalArgumentException("Invalid evaluation trace settings");
+        }
+        return value.getAsString();
+    }
+
+    String invoke(Supplier<String> answerInput) {
+        try (Scope traceScope = Context.root().with(ACTIVE, this).makeCurrent()) {
+            Span span = start("invoke_agent recipe-agent", "invoke_agent", SpanKind.INTERNAL);
+            invocationId = span.getSpanContext().getSpanId();
+            try (Scope spanScope = span.makeCurrent()) {
+                String answer = answerInput.get();
+                setMessages(span, "gen_ai.output.messages", message("assistant", answer));
+                span.setStatus(StatusCode.OK);
+                return answer;
+            } catch (RuntimeException e) {
+                span.setStatus(StatusCode.ERROR);
+                throw e;
+            } finally {
+                span.end();
+            }
+        }
+    }
+
+    public static Span start(String name, String operation, SpanKind kind) {
+        EvalTrace trace = Context.current().get(ACTIVE);
+        return trace == null ? Span.getInvalid() : trace.tracer.spanBuilder(trace.redact(name))
+                .setSpanKind(kind).setAttribute("gen_ai.operation.name", operation).startSpan();
+    }
+
+    public static JsonObject message(String role, String content) {
+        JsonObject message = new JsonObject();
+        message.addProperty("role", role);
+        if (content != null) {
+            message.addProperty("content", content);
+        }
+        return message;
+    }
+
+    public static void setMessages(Span span, String key, JsonObject message) {
+        JsonArray messages = new JsonArray();
+        messages.add(message);
+        setText(span, key, messages.toString());
+    }
+
+    public static void setText(Span span, String key, String value) {
+        EvalTrace trace = Context.current().get(ACTIVE);
+        if (trace != null && value != null) {
+            span.setAttribute(key, trace.redact(value));
+        }
+    }
+
+    private String redact(String text) {
+        for (String secret : secrets) {
+            String quoted = new JsonPrimitive(secret).toString();
+            text = text.replace(secret, "[redacted]").replace(quoted.substring(1, quoted.length() - 1), "[redacted]");
+        }
+        return text;
+    }
+
+    boolean delivered() {
+        List<CompletableResultCode> results = new ArrayList<>(exporter.results);
+        results.add(provider.forceFlush());
+        return exporter.exportedInvocation(invocationId)
+                && CompletableResultCode.ofAll(results).join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
+    }
+
+    boolean shutdown() {
+        return provider.shutdown().join(WAIT_SECONDS, TimeUnit.SECONDS).isSuccess();
+    }
+
+    private static final class CheckedExporter implements SpanExporter {
+        private final SpanExporter delegate;
+        private final List<CompletableResultCode> results = new ArrayList<>();
+        private final List<String> spanIds = new ArrayList<>();
+
+        CheckedExporter(SpanExporter delegate) {
+            this.delegate = delegate;
+        }
+
+        @Override
+        public CompletableResultCode export(Collection<SpanData> spans) {
+            // SimpleSpanProcessor calls export on the thread ending the span.
+            spans.forEach(span -> spanIds.add(span.getSpanId()));
+            CompletableResultCode result;
+            try {
+                result = delegate.export(spans);
+            } catch (RuntimeException e) {
+                result = CompletableResultCode.ofFailure();
+            }
+            results.add(result);
+            return result;
+        }
+
+        boolean exportedInvocation(String spanId) {
+            return spanIds.contains(spanId);
+        }
+
+        @Override
+        public CompletableResultCode flush() {
+            return delegate.flush();
+        }
+
+        @Override
+        public CompletableResultCode shutdown() {
+            return delegate.shutdown();
+        }
+    }
+}
diff --git a/src/test/java/com/recipeagent/EvalTraceTest.java b/src/test/java/com/recipeagent/EvalTraceTest.java
new file mode 100644
index 0000000..84f5289
--- /dev/null
+++ b/src/test/java/com/recipeagent/EvalTraceTest.java
@@ -0,0 +1,248 @@
+package com.recipeagent;
+
+import com.google.gson.JsonObject;
+import com.google.gson.JsonParser;
+import com.google.gson.JsonPrimitive;
+import com.recipeagent.controller.AgentController;
+import com.recipeagent.llm.AnthropicApi;
+import com.recipeagent.llm.Attachment;
+import com.recipeagent.llm.ClaudeClient;
+import com.recipeagent.llm.LLMClient;
+import com.recipeagent.storage.JsonStorage;
+import io.opentelemetry.api.common.AttributeKey;
+import io.opentelemetry.api.trace.StatusCode;
+import io.opentelemetry.sdk.common.CompletableResultCode;
+import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
+import io.opentelemetry.sdk.trace.data.SpanData;
+import io.opentelemetry.sdk.trace.export.SpanExporter;
+import org.junit.jupiter.api.Test;
+
+import java.io.ByteArrayInputStream;
+import java.io.ByteArrayOutputStream;
+import java.io.PrintStream;
+import java.nio.charset.StandardCharsets;
+import java.time.Clock;
+import java.time.Duration;
+import java.util.ArrayDeque;
+import java.util.ArrayList;
+import java.util.Collection;
+import java.util.List;
+import java.util.Queue;
+import java.util.function.Function;
+
+import static org.junit.jupiter.api.Assertions.*;
+
+class EvalTraceTest {
+    private static final String MODEL_KEY = "test-model-key";
+    private static final String OTLP_TOKEN = "test-otlp-bearer";
+    private static final String TOOL_PROPOSAL = """
+            {"model":"test-model","stop_reason":"tool_use","content":[{"type":"tool_use",
+              "id":"toolu_1","name":"cart","input":{"action":"add","name":"rice noodles"}}],
+              "usage":{"input_tokens":20,"output_tokens":5}}
+            """;
+    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
+    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
+
+    @Test
+    void exportsSeparateAgentModelAndToolSpansForEachInput() {
+        Queue<String> scriptedReplies = new ArrayDeque<>(List.of(TOOL_PROPOSAL, textReply("Added rice noodles.\nDone."),
+                TOOL_PROPOSAL.replace("toolu_1", "toolu_2").replace(",\"name\":\"rice noodles\"", ""),
+                textReply("The cart tool needs a name.")));
+        List<JsonObject> actualRequests = new ArrayList<>();
+        LLMClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
+            @Override
+            public JsonObject createMessage(JsonObject params) {
+                actualRequests.add(params);
+                return JsonParser.parseString(scriptedReplies.remove()).getAsJsonObject();
+            }
+        }, "test-model", 100);
+        MemoryExporter first = new MemoryExporter();
+        MemoryExporter second = new MemoryExporter();
+        String inputs = """
+                {"id":"1","input":"Add rice noodles. test-model-key test-otlp-bearer","otlp":{"step":1}}
+                {"id":"2","input":"Try adding a cart item without a name.","otlp":{"step":2}}
+                """;
+        assertEquals(0, run(inputs, client, settings -> new EvalTrace(
+                settings.get("step").getAsInt() == 1 ? first : second, List.of(MODEL_KEY, OTLP_TOKEN))));
+
+        List<JsonObject> replies = replies();
+        assertEquals(2, replies.size());
+        assertReply(replies.get(0), "1", "Added rice noodles.\nDone.", true);
+        assertReply(replies.get(1), "2", "The cart tool needs a name.", true);
+        assertEquals(4, actualRequests.size());
+        assertTrue(actualRequests.get(0).toString().contains(MODEL_KEY));
+        assertTrue(actualRequests.get(2).toString().contains("Added rice noodles."));
+
+        SpanData firstAgent = assertTree(first.spans);
+        SpanData secondAgent = assertTree(second.spans);
+        assertNotEquals(firstAgent.getTraceId(), secondAgent.getTraceId());
+        assertEquals("Added rice noodles.\nDone.", content(firstAgent, "gen_ai.output.messages").get("content").getAsString());
+        assertEquals("The cart tool needs a name.", content(secondAgent, "gen_ai.output.messages").get("content").getAsString());
+
+        List<SpanData> models = first.spans.stream().filter(span -> span.getName().startsWith("chat ")).toList();
+        JsonObject prompt = content(models.get(0), "gen_ai.input.messages");
+        assertEquals("user", prompt.get("role").getAsString());
+        assertTrue(prompt.get("content").getAsString().contains("Add rice noodles."));
+        assertTrue(prompt.get("content").getAsString().contains("[redacted]"));
+        JsonObject proposal = content(models.get(0), "gen_ai.output.messages")
+                .getAsJsonArray("tool_calls").get(0).getAsJsonObject();
+        assertEquals("toolu_1", proposal.get("id").getAsString());
+        assertEquals("cart", proposal.getAsJsonObject("function").get("name").getAsString());
+        assertEquals("Added rice noodles.\nDone.", content(models.get(1), "gen_ai.output.messages").get("content").getAsString());
+
+        SpanData tool = named(first.spans, "execute_tool cart");
+        assertEquals("toolu_1", attribute(tool, "gen_ai.tool.call.id"));
+        assertEquals("rice noodles", objectAttribute(tool, "gen_ai.tool.call.arguments").get("name").getAsString());
+        assertEquals("rice noodles", objectAttribute(tool, "gen_ai.tool.call.result").get("added").getAsString());
+        assertEquals(StatusCode.OK, tool.getStatus().getStatusCode());
+        SpanData toolError = named(second.spans, "execute_tool cart");
+        assertEquals("toolu_2", attribute(toolError, "gen_ai.tool.call.id"));
+        assertEquals(StatusCode.ERROR, toolError.getStatus().getStatusCode());
+        assertTrue(objectAttribute(toolError, "gen_ai.tool.call.result").has("error"));
+
+        for (List<SpanData> spans : List.of(first.spans, second.spans)) {
+            for (SpanData span : spans) {
+                String attributes = span.getAttributes().toString();
+                assertFalse(attributes.contains(MODEL_KEY));
+                assertFalse(attributes.contains(OTLP_TOKEN));
+                assertFalse(attributes.contains("Authorization"));
+                assertFalse(attributes.contains("hidden reasoning"));
+            }
+        }
+    }
+
+    @Test
+    void exporterFailureKeepsTheAnswerAndReportsFalse() {
+        MemoryExporter failed = new MemoryExporter() {
+            @Override
+            public CompletableResultCode export(Collection<SpanData> spans) {
+                return spans.stream().anyMatch(span -> span.getName().startsWith("chat "))
+                        ? CompletableResultCode.ofFailure() : super.export(spans);
+            }
+        };
+        LLMClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
+            @Override
+            public JsonObject createMessage(JsonObject params) {
+                return JsonParser.parseString(textReply("The actual answer.")).getAsJsonObject();
+            }
+        }, "test-model", 100);
+        assertEquals(0, run("""
+                {"id":"failed","input":"Hello","otlp":{}}
+                """, client, settings -> new EvalTrace(failed, List.of())));
+        assertEquals(1, replies().size());
+        assertReply(replies().get(0), "failed", "The actual answer.", false);
+        assertEquals("invoke_agent recipe-agent", named(failed.spans, "invoke_agent recipe-agent").getName());
+        assertTrue(err.toString(StandardCharsets.UTF_8).contains("Trace export incomplete"));
+    }
+
+    @Test
+    void attachmentCallExportsOnlyVisibleContent() {
+        MemoryExporter exporter = new MemoryExporter();
+        Attachment pdf = Attachment.pdf(new byte[]{10, 20, 30, 40}, "fixture.pdf");
+        ClaudeClient client = new ClaudeClient(new AnthropicApi(MODEL_KEY) {
+            @Override
+            public JsonObject createMessage(JsonObject params, Duration timeout) {
+                assertTrue(params.toString().contains(pdf.toBase64()));
+                return JsonParser.parseString(textReply("A visible reply.")).getAsJsonObject();
+            }
+        }, "test-model", 100);
+        EvalTrace trace = new EvalTrace(exporter, List.of(MODEL_KEY));
+        try {
+            assertEquals("A visible reply.", trace.invoke(
+                    () -> client.generate("Read this flyer.", List.of(), List.of(pdf)).getText()));
+            assertTrue(trace.delivered());
+        } finally {
+            trace.shutdown();
+        }
+        SpanData model = named(exporter.spans, "chat test-model");
+        assertEquals("Read this flyer.", content(model, "gen_ai.input.messages").get("content").getAsString());
+        assertEquals("A visible reply.", content(model, "gen_ai.output.messages").get("content").getAsString());
+        assertFalse(model.getAttributes().toString().contains(pdf.toBase64()));
+        assertFalse(model.getAttributes().toString().contains("hidden reasoning"));
+    }
+
+    @Test
+    void validSettingsCanCreateAndCloseAnOtlpExporterWithoutSendingAnything() {
+        JsonObject settings = JsonParser.parseString("""
+                {"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT":"http://127.0.0.1:4318/v1/traces",
+                 "OTEL_EXPORTER_OTLP_TRACES_PROTOCOL":"http/protobuf",
+                 "OTEL_EXPORTER_OTLP_TRACES_HEADERS":"Authorization=Bearer test-otlp-bearer"}
+                """).getAsJsonObject();
+        assertTrue(EvalTrace.fromSettings(settings, MODEL_KEY).shutdown());
+    }
+
+    private int run(String input, LLMClient client, Function<JsonObject, EvalTrace> createTrace) {
+        return EvalSession.run(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
+                new PrintStream(out, true, StandardCharsets.UTF_8),
+                new PrintStream(err, true, StandardCharsets.UTF_8),
+                data -> new AgentController(client, 100, new JsonStorage(data), Clock.systemDefaultZone()), createTrace);
+    }
+
+    private List<JsonObject> replies() {
+        return out.toString(StandardCharsets.UTF_8).lines()
+                .map(line -> JsonParser.parseString(line).getAsJsonObject()).toList();
+    }
+
+    private static SpanData assertTree(List<SpanData> spans) {
+        assertEquals(4, spans.size());
+        SpanData root = named(spans, "invoke_agent recipe-agent");
+        assertFalse(root.getParentSpanContext().isValid());
+        assertEquals(2, spans.stream().filter(span -> span.getName().startsWith("chat ")).count());
+        assertEquals(1, spans.stream().filter(span -> span.getName().startsWith("execute_tool ")).count());
+        spans.stream().filter(span -> span != root).forEach(span -> {
+            assertEquals(root.getTraceId(), span.getTraceId());
+            assertEquals(root.getSpanId(), span.getParentSpanId());
+        });
+        return root;
+    }
+
+    private static SpanData named(List<SpanData> spans, String name) {
+        return spans.stream().filter(span -> span.getName().equals(name)).findFirst().orElseThrow();
+    }
+
+    private static String attribute(SpanData span, String key) {
+        return span.getAttributes().get(AttributeKey.stringKey(key));
+    }
+
+    private static JsonObject objectAttribute(SpanData span, String key) {
+        return JsonParser.parseString(attribute(span, key)).getAsJsonObject();
+    }
+
+    private static JsonObject content(SpanData span, String key) {
+        return JsonParser.parseString(attribute(span, key)).getAsJsonArray().get(0).getAsJsonObject();
+    }
+
+    private static void assertReply(JsonObject reply, String id, String answer, boolean exported) {
+        assertEquals(id, reply.get("id").getAsString());
+        assertEquals(answer, reply.get("output").getAsString());
+        assertEquals(exported, reply.get("telemetry_export_ok").getAsBoolean());
+    }
+
+    private static String textReply(String text) {
+        return """
+                {"content":[{"type":"thinking","thinking":"hidden reasoning"},
+                {"type":"text","text":%s}],"stop_reason":"end_turn"}
+                """.formatted(new JsonPrimitive(text));
+    }
+
+    private static class MemoryExporter implements SpanExporter {
+        private final InMemorySpanExporter delegate = InMemorySpanExporter.create();
+        private List<SpanData> spans = List.of();
+
+        @Override
+        public CompletableResultCode export(Collection<SpanData> spans) {
+            return delegate.export(spans);
+        }
+
+        @Override
+        public CompletableResultCode flush() {
+            return delegate.flush();
+        }
+
+        @Override
+        public CompletableResultCode shutdown() {
+            spans = delegate.getFinishedSpanItems();
+            return delegate.shutdown();
+        }
+    }
+}
```
