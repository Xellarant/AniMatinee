# Cloud maintenance with GitHub live checks

The maintenance agent runs in the published **AniMatinee maintenance** cloud environment. AniList-dependent live checks run in the repository's **AniWave live playback** GitHub Actions workflow, as authorized on 22 December 2026 UTC. Direct AniList requests from the cloud computer have returned a Cloudflare block page; [the investigation](maintenance/2026-12-22-anilist-cloud-trial.md) remains valid. A hybrid pass establishes the tested division of work, not recovery of direct cloud access.

**Active configuration:** the daily task returns to the existing attached cloud chat at 06:00 America/Los_Angeles with the four-hour soft budget. The local heartbeat is paused. The [hybrid trial and scheduled provisioning probe](maintenance/2026-12-22-hybrid-cloud-trial.md) both passed before cutover.

## Run budget and work

Maintain the 06:00 **America/Los_Angeles** schedule, including daylight-saving changes. Start each run by recording its start and target wrap-up four hours later. Treat those four hours as a soft budget from the outset for planning, commands, tests and Actions waits. Reserve roughly the final 30 minutes for verification, integration, cleanup and reporting. If time runs over, safely finish or checkpoint underway work and wrap up promptly; do not kill it solely because four hours elapsed. Avoid overlapping maintenance runs.

Fetch current `master`, preserve existing edits and use an isolated `codex/` branch or worktree. Check documentation references, install catalogs, provider homes and supported playback paths. Complete exactly one additional bounded feature, improvement or regression guard; preserve the [established features](feature-regressions.md). Keep independent `.stream` player work tabled. Run relevant ordinary tests, commit and push complete work, integrate verified changes through master/Dev, verify changed catalog entries and never promote Stable automatically. Report failures without relabeling them as passes. Clean up task-created helpers and disposable files; preserve user files and required evidence.

## Fresh Actions evidence

Use the `gh` CLI's configured repository connection. Do not put credentials in commands or reports. For each final source revision requiring live verification:

1. Push the branch and record its exact commit SHA. Generate a new UUID correlation token and record UTC dispatch time.
2. Dispatch `aniwave-playback.yml` on that branch with `maintenance_run` set to the token. Keep `metadata_diagnostics` false during routine runs. For example, pass structured JSON on stdin to `gh api --method POST repos/Xellarant/AniMatinee/actions/workflows/aniwave-playback.yml/dispatches --input -` with `ref` and `inputs.maintenance_run`.
3. Find the uniquely matching workflow run through the Actions API. Require workflow path `.github/workflows/aniwave-playback.yml`, event `workflow_dispatch`, expected branch, exact expected `head_sha`, the token in `display_title` and creation at or after dispatch. Never accept an unrelated or older green run. If the branch moved and the SHA differs, verify the intended source and dispatch a fresh token.
4. Poll that run within the remaining soft budget, with reasonable intervals, and retain its ID and URL. Queued, missing, timed-out, canceled, skipped or failed results are not passes. Do not automatically rerun a service failure until it turns green.
5. Require the completed run's `conclusion` to be `success`. Read `GET /repos/Xellarant/AniMatinee/actions/runs/<id>/jobs` and require the completed `playback` job and the step **Verify required live checks passed** to both conclude `success`.

The verification step parses actual JUnit records and requires every established case exactly once: six catalog/description/genre assertions, five playback/caption cases and one JVM network comparison. It rejects absent suites, missing/duplicate cases, inconsistent counts, failures, errors and skips. Extra passing cases are allowed. Its source is [verify_aniwave_live.py](../scripts/verify_aniwave_live.py); focused regressions include zero-test and skipped-description false positives. The normal assertions remain unchanged. A failed test command also fails the workflow before this step.

GitHub's run and job APIs provide the mandatory proof. Azure artifact downloads have been denied from cloud, so they are optional for review rather than required for orchestration. Do not fall back to a cached artifact or infer success from an HTTP 200 response to the dispatch API. If dispatch or job-proof access fails, report the gate as blocked and retain the local job until migration is verified.

## Cloud checks and cutover

Cloud retains ordinary suites, packaged-provider contracts, relevant packaging checks, documentation/install checks, three live provider-home cases, the Cineverse preview and the separate Pluto US guest probe. GitHub runs the complete 12-case AniWave matrix, which includes the six AniList-dependent catalog checks. This preserves all 16 required live assertions across the two executors; do not run the known-failing cold description matrix again in cloud as a migration gate.

Use `existing_chat` mode from the already attached maintenance cloud chat. Our `new_chat` probe started without an execution environment; returning to the attached chat preserved the exact saved cloud configuration. Keep that chat's AniMatinee environment attached. Verify the saved record through `peek`, including its target thread, environment configuration, timezone, next occurrence and full prompt. An update response can omit inherited environment details even when read-back supplies them.

Before cutover, run the complete hybrid trial and a scheduled provisioning probe with fresh Actions evidence. The manual `run_now` action returned 404 during setup, so a supported one-time timer tested actual execution. Leave the source chat idle after scheduling it so the probe can start there. Run history omitted the initial probe; inspecting the actual scheduled chat supplied decisive execution evidence. A due time or `last_run_time` alone does not prove successful provisioning.

After the probe passes, update the same verified task to the full daily prompt and 06:00 America/Los_Angeles schedule. Preserve the four-hour soft budget and repository instructions. Read back the enabled cloud configuration, then pause the local heartbeat and verify its saved state. On a wrong binding or execution failure, pause the cloud candidate and keep local maintenance enabled. Retain failed probe evidence disabled; never leave duplicate active maintenance jobs.
