# Cloud maintenance with GitHub live checks

The maintenance agent runs in the published **AniMatinee maintenance** cloud environment. AniList-dependent live checks run in the repository's **AniWave live playback** GitHub Actions workflow, as authorized on 22 December 2026 UTC. Direct AniList requests from the cloud computer have returned a Cloudflare block page; [the investigation](maintenance/2026-12-22-anilist-cloud-trial.md) remains valid. A hybrid pass establishes the tested division of work, not recovery of direct cloud access.

**Active configuration:** the daily task returns to the existing attached cloud chat at 06:00 America/Los_Angeles with the four-hour soft budget. The local heartbeat is paused. The [hybrid trial and scheduled provisioning probe](maintenance/2026-12-22-hybrid-cloud-trial.md) both passed before cutover.

## Run budget and work

Maintain the 06:00 **America/Los_Angeles** schedule, including daylight-saving changes. Start each run by recording its start and target wrap-up four hours later. Treat those four hours as a soft budget from the outset for planning, commands, tests and Actions waits. Reserve roughly the final 30 minutes for verification, integration, cleanup and reporting. If time runs over, safely finish or checkpoint underway work and wrap up promptly; do not kill it solely because four hours elapsed. Avoid overlapping maintenance runs.

Fetch current `master`, preserve existing edits and use an isolated `codex/` branch or worktree. Check documentation references, install catalogs, provider homes and supported playback paths. Complete exactly one additional bounded feature, improvement or regression guard; preserve the [established features](feature-regressions.md). Keep independent `.stream` player work tabled. Run relevant ordinary tests, commit and push complete work, integrate verified changes through master/Dev, verify changed catalog entries and never promote Stable automatically. Report failures without relabeling them as passes. Clean up task-created helpers and disposable files; preserve user files and required evidence.

## Required daily promotion report

Before wrapping up **every run**, including a partial or failed run, assess each plugin independently for `anmdev` → `anm`. This is routine reporting, separate from the one bounded improvement. Reserve time for it in the final 30 minutes. **Never dispatch promotion, create a promotion schedule or change Stable during maintenance.** Green is a recommendation only. Wait for explicit owner approval naming each plugin and version in a separate request. Recheck the exact signed candidate before any approved promotion.

1. After Dev publication, fetch the latest master and run `python3 scripts/readiness.py --init` with the maintenance Java environment active. It writes an exclusive `docs/maintenance/readiness/YYYY-MM-DD.json` for the Los Angeles day. Resume an existing record on retries. Never count a retry twice. Keep the generated version and hash. If Dev changed, reassess the new bytes from scratch. Never transfer evidence from a different build.
2. Fill in each plugin's checks below using `pass`, `fail` or `unknown`. Give each a nonempty `evidence` string with the source revision, run IDs or test summaries, device evidence, known exceptions, failures and next steps. Keep private URLs, tokens and headers out. Missing, skipped or inconclusive proof stays unknown. Preserve failures during retries. Only credit checks that covered that release. Do not count the nightly home probe as another maintenance run.
3. Run `python3 scripts/readiness.py`. Include the table **and** a short explanation per plugin in the daily chat and maintenance report. Name each missing check and owner action. Commit the JSON record with the maintenance notes to master, even when some checks fail. If blocked, preserve the record and report the gap. Never infer success from missing evidence.

| Field | Evidence required for a pass |
|---|---|
| tests | Required module suites, packaged feature contract, relevant packaging and required live checks passed. Follow the fresh Actions rules below for AniWave. |
| home | Supported shelves load with usable items for every provider in the module. Review overnight failures. |
| search | Search and navigation reach the right titles and episodes. |
| metadata | Verify supported artwork, descriptions, content ratings, audience scores and main voice cast where offered. |
| playback | Previously working sources, episode and audio matching, captions and saved bookmarks still work. Include Pluto US guest checks. For Cineverse check the established preview and website handoff for both brands and document the in-app limitation. |
| known_issues | Document limitations and their impact. No unresolved critical issues. |
| regressions | No new crashes, hangs, broken features, lost sources, wrong episodes or audio, or serious metadata/navigation issues against the [baseline](feature-regressions.md). |
| google_tv | Explicit successful owner device test of this exact build covering applicable navigation, playback, seeking, resume and captions. Record failures as fail. No response means unknown. |

Pre-existing gaps such as Chuhai Lips 2–8, unsupported players and graceful optional fallback failures may coexist with passing checks when required paths are independently verified. Document an external outage without declaring a regression on that basis alone. If it prevents a required check, use unknown and identify the missing proof. Keep the raw test result visible.

### Counting successful maintenance days

The [readiness reporter](../scripts/readiness.py) verifies signatures, checksums, embedded identity, catalog and current build inputs. Track each plugin independently by Dev version and file hash. A Stable recommendation requires three successful Los Angeles maintenance dates on that build, at least 72 hours since publication or the end of the latest confirmed failure day (whichever is later), and successful Google TV verification of that build.

- **Count** at most one day when all seven maintenance checks pass. The count stops at 3/3. Google TV confirmation is a separate requirement and persists for that package until superseded.
- **Pause** when infrastructure, an external outage or another evidence gap prevents verification. Record the affected checks as `unknown` and explain the blocker. Missing dates and partial runs preserve earned days and elapsed hours. They earn no credit and cannot clear a failure. The report shows the count as paused while current checks are missing and withholds a green recommendation until they pass.
- **Reset** only the affected plugin on a confirmed failure or a new build. Record a confirmed plugin failure as `fail`, including a failed owner device check. A failure takes precedence over incomplete checks, resets the streak to zero and restarts the 72-hour window at the end of that Los Angeles date. Each failed check stays blocked until it passes. A new version or file hash starts with no days or device credit from earlier packages.

For example, a build with 2/3 days before an executor outage keeps 2/3 throughout the outage. The next complete successful maintenance date brings it to 3/3. Yellow distinguishes gathering evidence from waiting only on Google TV. Red identifies failed checks or regressions. Green candidates can be proposed for weekly owner review. Already-Stable versions need no new promotion.

The separate nightly Provider health summary reads the latest maintenance records and home reports. Before 06:00 it can use yesterday's completed record. Missing, incomplete or failed home probes prevent a green recommendation. Each module must report every provider in the [established inventory](feature-regressions.md), including both RetroCrush and Midnight Pulp for Cineverse. Additional providers are allowed and their failures still count. It never records a daily success or promotes anything.

## Fresh Actions evidence

Use the `gh` CLI's configured repository connection. Do not put credentials in commands or reports. For each final source revision requiring live verification:

1. Push the branch and record its exact commit SHA. Generate a new UUID correlation token and record UTC dispatch time.
2. Dispatch `aniwave-playback.yml` on that branch with `maintenance_run` set to the token. Keep `metadata_diagnostics` false during routine runs. For example, pass structured JSON on stdin to `gh api --method POST repos/Xellarant/AniMatinee/actions/workflows/aniwave-playback.yml/dispatches --input -` with `ref` and `inputs.maintenance_run`.
3. Find the uniquely matching workflow run through the Actions API. Require workflow path `.github/workflows/aniwave-playback.yml`, event `workflow_dispatch`, expected branch, exact expected `head_sha`, the token in `display_title` and creation at or after dispatch. Never accept an unrelated or older green run. If the branch moved and the SHA differs, verify the intended source and dispatch a fresh token.
4. Poll that run within the remaining soft budget, with reasonable intervals, and retain its ID and URL. Queued, missing, timed-out, canceled, skipped or failed results are not passes. Do not automatically rerun a service failure until it turns green.
5. Require the completed run's `conclusion` to be `success`. Read `GET /repos/Xellarant/AniMatinee/actions/runs/<id>/jobs` and require the completed `playback` job and the step **Verify required live checks passed** to both conclude `success`.

The verification step parses actual JUnit records and requires every established case exactly once: six description and genre assertions, one home-widget check, one exact AniList ID search, two dub availability checks, six playback and caption cases and one JVM network comparison. It rejects absent suites, missing/duplicate cases, inconsistent counts, failures, errors and skips. Extra passing cases are allowed. Its source is [verify_aniwave_live.py](../scripts/verify_aniwave_live.py); focused regressions include zero-test and skipped-description false positives. The normal assertions remain unchanged. A failed test command also fails the workflow before this step.

GitHub's run and job APIs provide the mandatory proof. Azure artifact downloads have been denied from cloud, so they are optional for review rather than required for orchestration. Do not fall back to a cached artifact or infer success from an HTTP 200 response to the dispatch API. If dispatch or job-proof access fails, report the gate as blocked and retain the local job until migration is verified.

## Cloud checks and cutover

Cloud retains ordinary suites, packaged-provider contracts, relevant packaging checks, documentation/install checks, three live provider-home cases, the Cineverse preview, Pluto series metadata and the separate Pluto US guest probe. GitHub runs 17 required AniWave cases. The home-widget check requires titled items from English Dubbed, Trending and Recently Subbed. The [two dub checks](maintenance/2026-12-29-audio-availability.md) compare Ghost Meets Gal episode 1 and its saved dub bookmark with the live audio flag, and check that the English Dubbed shelf excludes titles reporting zero dubs. The sixth playback case opens the unfiltered One Piece episode 1 bookmark and checks the advertised BYFMS player. Leave the separate optional `ghost_dub_probe` off during maintenance. The five cloud cases bring the required total to 22. Keep the cold description matrix on GitHub.

Run the Pluto provider check in the US alongside the separate guest playlist probe. Require one passing JUnit case with zero skips. It searches for Yu-Gi-Oh!, opens the matching series and verifies title identity, plot, artwork and a named episode bookmark. If the catalog differs by region, record the actual region and missing evidence. This test never starts playback.

```sh
PLUTO_LIVE_METADATA=1 bash gradlew --no-daemon -PaniMatineeModules=PlutoTV :PlutoTV:testDebugUnitTest --tests org.animatinee.pluto.PlutoLiveMetadataTest --rerun
```

Use `existing_chat` mode from the already attached maintenance cloud chat. Our `new_chat` probe started without an execution environment; returning to the attached chat preserved the exact saved cloud configuration. Keep that chat's AniMatinee environment attached. Verify the saved record through `peek`, including its target thread, environment configuration, timezone, next occurrence and full prompt. An update response can omit inherited environment details even when read-back supplies them.

Before cutover, run the complete hybrid trial and a scheduled provisioning probe with fresh Actions evidence. The manual `run_now` action returned 404 during setup, so a supported one-time timer tested actual execution. Leave the source chat idle after scheduling it so the probe can start there. Run history omitted the initial probe; inspecting the actual scheduled chat supplied decisive execution evidence. A due time or `last_run_time` alone does not prove successful provisioning.

After the probe passes, update the same verified task to the full daily prompt and 06:00 America/Los_Angeles schedule. Preserve the four-hour soft budget and repository instructions. Read back the enabled cloud configuration, then pause the local heartbeat and verify its saved state. On a wrong binding or execution failure, pause the cloud candidate and keep local maintenance enabled. Retain failed probe evidence disabled; never leave duplicate active maintenance jobs.
