# Step 6 review (Claude)

I read the full diff: `EvalTrace` (new), `EvalSession`, `RecipeAgent`, `ClaudeClient`, `LLMResponse`, `pom.xml`, `README.md` and `EvalTraceTest`. **Approved.** All of the step 5 review points were applied.

## Checked
- **Outside the evaluation nothing changes.** `EvalTrace.start` returns `Span.getInvalid()` when no trace is active, and every hook then calls the original code (`if (!span.isRecording()) return tool.execute(args)` / `toResponse(send.get())`). The GUI, CLI and standalone agent behave as before.
- **One trace per input**, built from that input's `otlp` settings (endpoint, `http/protobuf`, `Authorization=Bearer …`), with a `SimpleSpanProcessor` and a 3 s exporter timeout, as in the course `EvalTrace`. The controller, conversation and seeded data still last for the whole Case.
- **Spans and attribute names match what KUMA reads:**
  - `invoke_agent recipe-agent` has `gen_ai.output.messages` (the final answer);
  - `chat <model>` has `gen_ai.provider.name=anthropic`, the request and response model, `gen_ai.usage.input_tokens/output_tokens`, `gen_ai.input.messages` and `gen_ai.output.messages` (with `tool_calls` for a tool request);
  - `execute_tool <name>` has `gen_ai.tool.name/type/call.id/call.arguments/call.result`, and its status is ERROR when the result has an `"error"` field.
- **Tool calls the agent makes by itself are traced too.** The pantry and profile reads inside recipe generation and substitution go through the same `executeTool` helper.
- **Secrets:** the model key and the OTLP bearer value are replaced by `[redacted]` in span names and attribute values. Nothing new is printed to stdout. OTel's own export warnings go through java.util.logging, which writes to stderr.
- **`telemetry_export_ok`** is true only when the invocation span was exported and every export plus a final flush succeeded within 4 s. Otherwise the real answer is returned with `false`. A bad `otlp` object no longer ends the Case; the answer is still returned.
- **Tests:** 369 pass (365 + 4 new). The staged `kuma-eval/my-agent.jar` and the Docker image were not touched, so the official Cases 01–10 all ran with the original agent.

## Notes for the report (not blocking)
- **Design trade-off:** `RecipeAgent` and `ClaudeClient` now import `com.recipeagent.EvalTrace` and the OTel API. This couples the agent and LLM layers to the evaluation code. A cleaner design would inject a small tracing interface (an Observer or Decorator around `LLMClient` and `AgentTool`). This is a known limitation, accepted because of the deadline.
- **Still to check live:** live KUMA retention is not yet checked. The real preflight in Docker must show non-zero "Trace spans/models/tools" and model and tool content present in `results/.kuma/runs/<run>/submissions/step-*.json`.
