# Hybrid cloud maintenance trial · 22 December 2026 UTC

**PASS: all 16 required live assertions passed, with zero failures, errors or skips.** The cloud task dispatched the AniWave matrix through GitHub Actions; cloud retained ordinary, package, documentation and other-provider checks. This tests the user-authorized hybrid arrangement, while the [direct cloud AniList denial](2026-12-22-anilist-cloud-trial.md) remains unresolved.

## Source and fresh remote proof

The published environment's source and latest versions matched `cecfgver_6b2976016840819c845a352a134da771`. The isolated trial source was `6c0c71d9db0bd7c8a4f3e93026d091361a085ffd` on `codex/hybrid-maintenance`. Internet settings and existing files were preserved.

Cloud dispatched [Actions run 50966110236](https://github.com/Xellarant/AniMatinee/actions/runs/50966110236) at 03:46:45 UTC. It was created at 03:46:46 with correlation UUID `8f9da3e6-a0d5-4f94-a496-0453ac71a0aa`. The exact workflow path, `workflow_dispatch` event, branch, full head SHA, unique title token and creation time matched. The run, [playback job](https://github.com/Xellarant/AniMatinee/actions/runs/50966110236/job/157340028209) and **Verify required live checks passed** step all concluded success on the first attempt. The local controller independently verified these API records. Metadata diagnostics stayed disabled; no artifact download was required.

The strict JUnit step requires the actual established case identities, rejects missing suites/cases, duplicates, inconsistent counters, failures, errors and skips, and allows additional passing cases. Seven focused regressions protect these rules. Passing job metadata therefore supplies mandatory proof without depending on artifact hosts denied from cloud.

## Acceptance results

| Required live group | Executor | Passed | Failures / errors / skips |
| --- | --- | ---: | ---: |
| Title descriptions and genre shelves | GitHub | 6 | 0 / 0 / 0 |
| Playback and captions | GitHub | 5 | 0 / 0 / 0 |
| JVM network comparison | GitHub | 1 | 0 / 0 / 0 |
| Provider homes, covering all four providers | Cloud | 3 | 0 / 0 / 0 |
| Cineverse preview | Cloud | 1 | 0 / 0 / 0 |

Cloud ordinary JUnit passed 195 tests, including all six established-feature checks. Sixteen opt-in cases were excluded from ordinary execution and covered above. Python passed 42 tests with one manual feasibility-branch skip. Gradle executed 59 tasks; package archive, manifest, DEX, size and SHA-256 checks passed. Documentation checks passed 21 local references, 35 external destinations and six documented catalog examples. Install descriptors and Dev packages matched AniWave v192, Cineverse v147 and PlutoTV v139. The separate US Pluto guest probe passed all nine requests without fetching keys or segments.

[Push CI](https://github.com/Xellarant/AniMatinee/actions/runs/50965947082) and [PR CI](https://github.com/Xellarant/AniMatinee/actions/runs/50966041196) also passed. No production plugin binary changed. Independent `.stream` player work remained tabled, and Stable was not promoted.

## Budget, cleanup and cutover

The four-hour soft budget started at 03:43:43 UTC, with verification/cleanup reserved from 07:13:43 before the 07:43:43 target. Cloud checks and cleanup finished 5m 44s into that budget. Generated build directories were removed, task-started helpers stopped, and the original Cineverse checksum remained unchanged. Private proof was retained for reproducibility.

The [hybrid runbook](../cloud-maintenance.md) preserves the 06:00 America/Los_Angeles schedule, four-hour soft budget and existing maintenance scope. Actual cloud schedule binding and a scheduled provisioning probe must pass before disabling the local heartbeat. This trial's PASS alone does not claim that cutover has occurred.

## Scheduler provisioning probe — FAIL; local remains active

The cloud-bound trial thread created one candidate schedule. Creation and read-back confirmed 06:00 America/Los_Angeles, new-chat mode and the temporary verification prompt, but returned `environment_selection: inherited` with null environment details. No documented creation/update input allowed selecting the saved configuration. The candidate was paused pending an actual execution test.

The manual `run_now` action returned `404: Action not found`. A one-time trigger on the same record was therefore scheduled for 03:58:53 UTC. It fired at 04:01:22 and automatically finished disabled. The run-history API omitted the run and result; the controller located the new Codex chat through recent thread metadata and inspected its completed execution.

That execution reported **No execution environment is selected for this turn** on both shell attempts. It could read GitHub and the runbook, but could not create a worktree, verify restored tools, run local checks or dispatch Actions. Its source was `3042ca1806d2994003d202ddb230746026a3e06b`; it finished after 32 seconds without changing files, settings or schedules. This is a separate provisioning failure, not a regression in the passing hybrid checks.

The candidate cloud task was restored to the full daily maintenance prompt, 06:00 America/Los_Angeles timing and four-hour soft budget, **paused**. The existing local heartbeat remains **active**. No duplicate active maintenance job exists. Environment attachment and a successful scheduled execution are still required for cutover. The available scheduling tools expose binding metadata but no binding selector; browser controls were unavailable for completing that attachment. [Master build and publication](https://github.com/Xellarant/AniMatinee/actions/runs/50967133780) passed, with production plugin versions unchanged.
