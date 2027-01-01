---
description: Build one PRD requirement and open its pull request for Jeli
argument-hint: <ID, for example R1.2 or E1.1>
---

Build the PRD requirement `$ARGUMENTS`, and only that one.

1. Read `CLAUDE.md`, and of `docs/plans/` only the section of `$ARGUMENTS` (`grep -n` for the ID finds it). `R` is the camera
   (`xlab-universal-upgrade-prd.md`), `E` the editor (`xlab-editor-prd.md`). If the ID is empty, not found or already `[x]`, say so and stop.
2. Start a new branch from the newest `origin/main`.
3. Implement that requirement only, with targeted tests that fail before and pass after. Do not touch unrelated files.
4. Change only its box to `- [x]`. If a part of it could not be done or tested here, say which, and leave the box open if the requirement is not met.
5. Commit, then run these and fix what they find:
   - `tools/related_tests.py`
   - `python3 tools/check_rules.py --diff --base origin/main`
   - `python3 tools/pr_scope.py --base origin/main` (exactly one ticked box)
6. Open a pull request for Jeli that says what changed, what might break, and what was not tested on a real phone. Send Jeli the same, briefly.

## The app for Roja

No APK after a single requirement. Only when every requirement of the phase (all of `R1.x`, or all of `E1.x`) is `[x]` on `origin/main`,
which means after the last one was merged: build the app from `origin/main`, sign it with `tools/sign.sh`, and send Roja the APK with short
steps to try on the Redmi, a line for each requirement. If the signing key is not there, ask Roja to attach its zip. Never put the key in
the repository.
