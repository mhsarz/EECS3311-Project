# Step 1 review (Claude)

I checked Codex's answer against the source code. All six points are correct:

- `AgentController.chat()` → `RecipeAgent.chat()`.
- The chat history keeps up to 200 lines, and the last 30 go into the prompt (`MAX_HISTORY_LINES`, `HISTORY_IN_PROMPT`).
- `AppConfig` reads `LLM_API_KEY` and `LLM_MODEL`; non-blank environment values win over `.env`.
- The runnable JAR is `recipe-agent-0.1.0-jar-with-dependencies.jar`.
- The stdout sources it lists are right.
- `Main` sends `--eval-session` to AgentRunner, which rejects it with exit code 2.

The plan is sound. Add the points below when you implement it (step 2).

## Points to add to the plan

1. **What `chat()` throws.** `RecipeAgent.chat` throws `IllegalArgumentException` for an empty message, `LLMUnavailableException` when there is no key, and `LLMException` when the API call fails. The eval mode should handle each one differently:
   - Empty or blank input: reply with a normal output (for example "Please type a request.") and keep the session going. KUMA may send odd inputs, and one of them should not end the whole Case.
   - No key (`LLMUnavailableException`): print a clear message to stderr and exit nonzero. This is a setup error.
   - `LLMException` after the existing retry: print to stderr and exit nonzero, as the template says for agent execution failures.
2. **Starting data: use the existing seed file.** `sample-data/setup-commands.txt` needs no AI and uses relative dates (`--expires +1`), so the expiry alerts work on any day. Run it through `CLIApp` into a new temporary data folder, with all CLI output sent to **stderr**, before the first JSON line is read. Ignore `DATA_DIR` in this mode, so the data in the user's own `data/` folder is never touched. The seed gives a known state for requirement.md: 13 pantry items (one already expired, three expiring within 3 days), a profile (peanut allergy, dislikes olives, 2 portions), 3 cart items, and 4 stores picked with **no flyers loaded**.
3. **Docker needs the seed file.** Copy `sample-data/setup-commands.txt` into the image (`/workspace/sample-data/`). Add it to the `.dockerignore` allowlist and the Dockerfile `COPY`. The eval mode should find it relative to the working directory (`/workspace`).
4. **Model and time limit.** `java_session.py` waits at most 120 s per input, and one chat turn can make up to 9 model calls. Use `LLM_MODEL=claude-haiku-5-5` in Docker (pass it with `-e`; don't hard-code it). The daily limit (`LLM_DAILY_LIMIT`, default 100) starts fresh in each temporary folder, so it is not a problem.
5. **One compact JSON line per reply.** Use `new Gson()` without pretty printing. Make sure a multi-line answer is escaped inside the JSON string and never prints as raw newlines (Gson does this, but test it).
6. **Tests to include** (fake LLM, no key):
   - the ids match;
   - a second input sees the first (state is kept);
   - stdout has only JSON lines, even while seeding;
   - blank input gets a reply;
   - bad JSON input exits nonzero;
   - EOF exits 0;
   - the seed creates the expected pantry.
7. **Where files go.** Keep the notes in `kuma-eval/codex-notes/`. The `step-1-codex.md` in the repo root should be moved there. Git-ignore `kuma-eval/my-agent.jar` and `kuma-eval/results/` (and `catalog.json` if it is written there).

## Not needed now

- Telemetry: `telemetry_export_ok: false` is right for now. Recording spans around the LLM and tool calls is a good later "improve and retest" item if the Judge reports insufficient evidence.
