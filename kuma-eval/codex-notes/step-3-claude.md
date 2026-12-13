# Step 3 review (Claude)

Codex's report is accurate and honest. It did not claim a pass it didn't get.

- **Maven:** both builds succeeded. The calculator example built, and our project ran `mvn clean package` with 365 tests passing. The seed file was copied into the JAR ("Copying 1 resource from sample-data").
- **The JAR:** `kuma-eval/my-agent.jar` is our Recipe Agent JAR (1.65 MB; the SHA-256 matches `target/`). The 35 MB calculator JAR stays in `java-example/target/`, which the existing `target/` rule in `.gitignore` already ignores.
- **Blocker:** Docker is not installed (no `docker` command, no WSL). Python is also missing on Windows, but that is fine, because the runner's Python lives inside the Docker image.

## Next

1. Install WSL 2 and Docker Desktop, then check that `docker version` and `docker run hello-world` work in a new PowerShell window.
2. Re-run step 3 with Codex (the same prompt), restarting Codex first so it sees the new `docker` command.
3. Run the real preflight with the key, in Mahsa's own terminal (not through Codex).

## Retry review (after installing Docker)

- The calculator preflight passed: `Preflight: execution PASS; 2 Inputs in one Java session`, with 391 then 782. The saved evidence (`results/.kuma/runs/run_f88901d0…/submissions/step-0001.json`) has a model span with the prompt and reply, and no tool record (`trace_attribute_not_allowlisted`, partial). This matches what READ-ME-FIRST.txt says to expect.
- The image was rebuilt with our JAR, and Codex compared the checksum inside the image with `kuma-eval/my-agent.jar` (both `4a7ce3cd…`). The image therefore really contains the Recipe Agent.
- Still to do: the real-model preflight for our agent, with the key, run in Mahsa's own terminal.

### What the calculator evidence tells us
KUMA keeps, for every input, the model calls (prompt and reply) and the tool calls, if the Java side exports them. Our agent sends `telemetry_export_ok: false`, so the Judge will see only our text answers. It cannot check what our tools actually did (for example, whether an item really went into the cart). This makes `insufficient_evidence` likely. Recommendation: after the real preflight, have Codex add OTel spans around the model call and each tool call, using the `otlp` settings in each request (as `EvalTrace` does in the example), **before** the 10 official runs.
