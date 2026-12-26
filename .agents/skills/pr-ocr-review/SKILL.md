---
name: pr-ocr-review
description: >-
  Use this skill whenever fixing bugs, performance issues, or security findings
  in omalexy, opening or updating PRs, reviewing PR deltas with OCR, or checking
  merge readiness. Enforces individual PRs, delta-scoped OCR review loops,
  finding validation, CI verification, and waiting for explicit merge approval.
---

# Omalexy PR & OCR Review Process

Follow this workflow after every bug fix, performance fix, or security fix.

## 1. Open individual PRs

- Put each logical fix in its own focused, zero-overlap PR.
- Stack PRs only when strictly required for compilation.
- Link every PR you create, take over, or push to.
- When merging stacked PRs, use merge commits (not squash) and note that deleting a base branch on GitHub auto-closes stacked PRs pointing at it; retarget or recreate against `main` cleanly if needed.

## 2. Run delta-scoped OCR review

Review only the **unreviewed delta** (`<last-reviewed-commit>..HEAD` or explicit commit SHA), not the whole branch.

### When `ocr_review` tool is available

1. Preview the scope first:
   ```json
   {
     "from": "<last-reviewed-commit>",
     "to": "HEAD",
     "exclude": "docs/**,backend/scripts/**,**/*.test.ts,/*.spec.ts",
     "preview": true
   }
   ```
2. Run the review with a focused time budget:
   ```json
   {
     "from": "<last-reviewed-commit>",
     "to": "HEAD",
     "exclude": "docs/**,backend/scripts/**,**/*.test.ts,/*.spec.ts",
     "background": "FINAL MERGE GATE ...",
     "concurrency": 6,
     "timeoutMinutes": 6,
     "overallTimeoutMinutes": 20,
     "maxTools": 50
   }
   ```

### When using the `ocr` CLI

Pass explicit commit SHAs so switching branches does not change the review target (`--max-tools` minimum is `50`):

```bash
ocr review \
  --from <last-reviewed-commit> \
  --to <head-sha> \
  --concurrency 6 \
  --timeout 6 \
  --max-tools 50 \
  --format json \
  --audience agent \
  --background "FINAL MERGE GATE ... Score 0-5, verdict SAFE TO MERGE or NEEDS ANOTHER REVIEW, blocking/high-impact findings only." \
  -o <scratch-output.json>
```

### Required verdict format

Ask for a blocking-only verdict containing:
- Score `0–5` (`5` = safe now);
- `SAFE TO MERGE` or `NEEDS ANOTHER REVIEW`;
- Only blocking/high-impact findings with file and line;
- Product invariants and recent fixes as context.

## 3. Validate, fix, and re-review

1. Validate every OCR finding against the current code before changing anything.
2. Skip false positives and record why briefly.
3. Fix confirmed blockers and high-impact issues, commit, and push.
   - If the PR has stacked child PRs, sync the fix commit into them.
4. Rerun the delta review over the **new** delta (`<previous-reviewed-sha>..<new-head-sha>`).
5. Repeat until no unresolved high/critical blockers remain and the latest delta scores `4/5` or `5/5` (`SAFE TO MERGE`).

## 4. Verify CI & repo checks

Confirm checks are green for every affected PR:
- **Desktop (`Test/Build and test`):** Arch Linux C++/Qt6 build and `OmalexyTests` (includes i18n catalog sync between `src/i18n/en.json` and `src/i18n/da.json`, and zero-warning QML loading of `src/Main.qml`).
- **Android & Watch (`Android/Build debug APKs`):** Builds `:app:assembleDebug :watch:assembleDebug` when `android/**` changes.
- **Quick local checks** (no bytecode artifacts):
  - Python: `python3 -c 'import ast; ast.parse(open("<file>").read())'`
  - Shell: `bash -n <file>`
  - JSON: `python3 -m json.tool <file> > /dev/null`
- **GitHub CLI note:** If the shell inherits a fine-grained `GH_TOKEN` that cannot access `10tor/omalexy`, run `env -u GH_TOKEN gh ...` (for example, `env -u GH_TOKEN gh pr checks --repo 10tor/omalexy <n>`).

## 5. Merge readiness

Merge **only** when **all** are true:
1. Required tests, type-check, and builds pass.
2. Deployment/CI checks are green.
3. No unresolved blocking review findings remain.
4. The latest delta scores `4/5` or `5/5` on the OCR gate with no high/critical blockers (or the user accepts a documented exception).
5. The user explicitly asked to merge.

**Never treat an OCR score as permission to merge by itself.**
