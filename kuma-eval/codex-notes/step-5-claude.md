# Step 5 plan review (Claude)

**Approved, with the changes below.** The diagnosis is right: `EvalSession` validates `otlp` but never uses it, so every turn gives "Trace spans/models/tools: 0 0 0", and the Judge returns `insufficient_evidence` (Case 01, run_f1718c4f…).

## Checked against the KUMA package (kuma-defuzex 0.3.10)
The attribute names in the plan are the ones KUMA reads:
- model content: `gen_ai.input.messages` and `gen_ai.output.messages` (`kuma/evidence/trace_model_content.py`);
- tool content: `gen_ai.tool.call.arguments` and `gen_ai.tool.call.result`, plus `gen_ai.tool.name`, `gen_ai.tool.type` and `gen_ai.tool.call.id` (`trace_tool_content.py`);
- span attributes kept: `gen_ai.operation.name`, `gen_ai.provider.name`, `gen_ai.request.model`, `gen_ai.response.model`, `gen_ai.system`, and the `gen_ai.usage.*`, `gen_ai.token.usage.*` and `gen_ai.latency.*` prefixes (`trace_mapping.py`).

Any other attribute key, and any key containing words like "prompt", "content", "token", "secret" or "authorization", is dropped or reported as `trace_attribute_not_allowlisted`. So keep only these.

## Changes requested
1. **Put the agent's final answer on the agent span.** For `invoke_agent` spans, KUMA reads `gen_ai.output.messages` as the agent's output (`trace_mapping.py`, `_AGENT_OUTPUT_OPERATIONS = {"invoke_agent", "invoke_workflow"}`). Set it on `invoke_agent recipe-agent` to `[{"role":"assistant","content":"<final answer>"}]`.
2. **Use `SimpleSpanProcessor`, as `EvalTrace` does**, not a batch processor. A turn has about 10 spans at most, and a local exporter with a 3 s timeout per span is well inside the 120 s budget. It is simpler and is the pattern the course template has already shown to work.
3. **Keep the testing small (deadline today).** Required:
   - unit tests with the OTel SDK's `InMemorySpanExporter`: span counts, parent links, the four content attributes, a tool error marked as an error, no key or Authorization text in any attribute, and stdout still JSON-only;
   - one test where the exporter fails: the same answer is returned with `telemetry_export_ok: false`;
   - `mvn test` and `mvn package`.

   Skip the loopback Anthropic fixture with KUMA's `OtlpTraceReceiver`. Mahsa will check the real result herself with a key in Docker preflight; it should now show non-zero "Trace spans/models/tools".
4. **Do NOT copy the JAR to `kuma-eval/my-agent.jar` and do NOT rebuild the Docker image yet.** The official Cases 02–10 are still running and use `java-agent-eval:course` on each run. Rebuilding now would mix the old and new agent in the original ten Cases. Build only into `target/`.
5. Keep the plan's other points: one trace per input from that input's `otlp` settings; trace content copied and filtered (no attachment bytes, thinking, headers or error bodies); stdout JSON-only; `.env` never opened; no API calls.
