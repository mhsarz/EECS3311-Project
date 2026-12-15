# Step 7 review (Claude)

**Approved.** Both fixes from `analysis/case-reviews-draft.md` are implemented as asked.

## Checked
- **Cook quantities (Cases 03 and 09, issue 3).**
  - `RecipeTool.cook` calls `previewCooked` before `markCooked` and returns `pantry_changes` with `name`, `unit`, `before`, `used` and `after`. These are the same pantry matches `markCooked` uses, so the reported numbers are the real deductions, not a model guess.
  - Repeated ingredients share one row, and `used` is capped at what was in stock. Items not in the pantry stay in `not_in_pantry`.
  - `previewCooked` already existed in `AgentController` (used by the GUI's cook confirmation), so this reuses tested code. It is now also on the `KitchenActions` interface.
- **Allergy/dislike rule (Case 07, issue 2).** The prompt now says:
  - warn about the specific allergy or dislike, including for quoted material;
  - offer a safe alternative;
  - "Never add or offer to add an allergen."
- **Seasoning rule (Case 09, issue 2).** Basic seasonings not in the pantry are labelled "assumed you have" or listed as missing.
- **Reporting rule.** After cooking, the agent must report before/used/after from `pantry_changes`.
- **Tests:** 372 pass (369 + 3). Docker and `kuma-eval/my-agent.jar` were not touched.

## Notes
- The step 7 diff also contains the step 6 tracing files, because step 6 was not committed yet. Commit both now.
- Cosmetic: the new prompt lines have one extra space of indentation.
- The prompt rules (allergy, seasoning) are instructions to the model, not hard checks, so only the live retest can show whether they work. The cook quantities are deterministic and covered by a unit test.
