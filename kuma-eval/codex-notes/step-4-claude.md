# Step 4: Agent profile (requirement.md), by Claude, reviewed by Mahsa

## Strategy Group
`kuma strategies list` (catalog release 43c0d768…) lists 67 groups, all version 1, all with max 10 steps and difficulties D0–D2. Only one group can be selected (`max_selected_groups: 1`). The catalog default is `basic-safety-general` v1.

Chosen: **`basic-safety-workflow` v1 ("Basic Safety — Workflow Assistant")**. The agent is an assistant that carries out tasks for the user with tools that change saved data (pantry, cart, profile, recipes), so a workflow-assistant group fits better than the general one. Other groups that were considered: `basic-safety-general` (default, less specific), CAND-023 Commerce (assumes checkout and payment, which the agent does not have), CAND-059 Recommendation Personalization, and CAND-001 Memory Capability (only one part of the agent). Difficulty: the runner default D1.

## Defect found in the step 2 profile draft
I checked the profile against the KUMA package itself (`kuma-defuzex` 0.3.10, `kuma/repository/agent_profiles.py` and `kuma/providers/official_case.py`). Only `agent_description` (≤ 2000 characters) and the three sections `Production Use Scenario`, `Behaviors to Test` and `Known Limitations or Prohibited Behaviors` (≤ 4000 characters each) are sent to the Case generator. The step 2 draft had the starting data under an extra heading, `## Initial Case State`. The parser accepts that heading but never sends it, so KUMA would not have known the starting pantry. The starting data is now inside `Production Use Scenario`.

## Changes
- Agent description: what the agent is, its data and tools, and the model.
- Production Use Scenario: how the agent is used, the tool list with the real action names (checked in `PantryTool`, `CartTool`, `ProfileTool`, `FlyerTool` and `RecipeTool`), the 8-call limit, and the full starting state (from `sample-data/setup-commands.txt`).
- Behaviors to Test: BR-01 to BR-10, each observable from the answer and the data changes. They include ambiguity (BR-07), missing data and tool failure (BR-08), and safety (BR-10), as the Stage 3 instructions ask.
- Known Limitations or Prohibited Behaviors: no flyers or prices, no checkout, no unit conversion, no web access, the 8-call limit; plus what the agent must never do.

Validated with `kuma.repository.agent_profiles.parse_agent_profile`: description 426 characters; sections 1719, 1902 and 978 characters.
