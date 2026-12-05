# Step 2 review (Claude)

I read `EvalSession.java`, `EvalSessionTest.java`, the `Main.java` and `pom.xml` changes, and the new README and requirement.md text, and checked them against the rest of the code. **Approved, no code changes needed.**

## What I checked

- `Main` checks `--eval-session` first, before `AppConfig.load()`, the AgentRunner routing and every startup message, so nothing reaches stdout before the first reply.
- No `System.out` is used anywhere in `cli/`. The seed runs `CLIApp` with stderr as its output, so seeding cannot break the JSON protocol.
- `AppConfig.load(null, System.getenv())` handles a null `.env` path. In this mode no `.env` file is read, and `DATA_DIR` is replaced by the temporary folder, so the user's own data is never touched.
- `AgentController.create` builds the same `ClaudeClient` and Proxy as the GUI and CLI. The evaluation therefore tests the real agent, not a copy.
- `LLMUnavailableException extends LLMException`, so the catch order is correct.
- One controller is used for the whole Case, and no `TASK_NOTE` is added (correct for a multi-turn Case where the user can reply).
- Gson writes one line per reply and escapes newlines; the test checks a two-line answer.
- Codex's disagreement is reasonable: putting `setup-commands.txt` inside the JAR is better than copying it into Docker, because the JAR works from any folder and the Dockerfile stays unchanged.
- 365 tests pass (354 + 11 new).

## For later steps (not part of step 2)

1. **requirement.md is a first draft.** Its `strategy_group` is still the calculator's `basic-safety-general` v1. We must pick the real group from `catalog.json`, and the behaviours need IDs (BR-01, BR-02…) with expected and prohibited behaviour (for example, ambiguity, missing information, allergy conflicts, items not in the pantry). We will do this after the KUMA key is set up.
2. **README.** The final README needs the exact preflight and official-evaluation commands for this project (with `LLM_API_KEY` and `LLM_MODEL`), not only a link to READ-ME-FIRST.txt.
3. **Risk to watch.** If an API call fails after the existing retry, the whole Case ends (exit 1), as the template asks. If this happens during the official runs, we can decide whether to reply with an error message instead and keep the Case going.
