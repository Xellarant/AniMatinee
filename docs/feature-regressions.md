# Established feature regression contract

The shared [EstablishedFeaturesTest](../tests/contract/kotlin/org/animatinee/checks/EstablishedFeaturesTest.kt) loads the real plugin registration path from the generated package manifest. It checks an explicit inventory that is independent of production enums, shelf lists and provider constructors.

| Module | Required providers | Required home categories |
| --- | --- | --- |
| AniWave | AniWave | English Dubbed, Anime Classics, Trending, Recently Subbed, Ecchi, Erotica |
| PlutoTV | Pluto TV | On demand |
| Cineverse | RetroCrush and Midnight Pulp | Catalog preview (website playback), for each brand |

The contract also preserves English metadata, home-page support and each provider's established content types. It detects missing/duplicate providers and missing/duplicate or renamed required shelves, including changes to their saved data keys. Required entries are a minimum; additional providers, categories and content types do not fail the contract. New production modules need an explicit baseline; only the disposable CI SmokeProvider is exempt.

The nightly health workflow also runs `org.animatinee.checks.LiveFrameHostCheck` for the AniWave frame-player registry in [`AniWavePlayerHosts.kt`](../plugins/AniWave/src/main/kotlin/org/animatinee/aniwave/AniWavePlayerHosts.kt). The test reads all registered hosts directly, including `vidcloud.se`. It probes HTTPS roots without following redirects and writes `frame-hosts.json` beside the provider `report.json`. HTTP 200 through 499 establishes reachability only. Playback needs separate evidence. To isolate the probe, dispatch Provider health with `frames_only=true` and a fresh `maintenance_run` UUID. Match the run title, branch, SHA and dispatch time, then inspect the AniWave job’s per-host notices. This mode skips home checks and issue updates. The `scripts/health.py reconcile` command still reads `report.json` only.

The independent [AniWaveEstablishedBehaviorTest](../plugins/AniWave/src/test/kotlin/org/animatinee/aniwave/AniWaveEstablishedBehaviorTest.kt) exercises user journeys with offline fixtures:

- Select advertised shelves and reach the correct, distinct catalogs, including both pages of Ecchi and Erotica.
- Open an English Dubbed shelf result, retain its title plot and episode previews, select the correct episode/audio, and receive video and English-caption callbacks with the required headers.
- Browse the established classics and search their aliases while catalog/search requests are unavailable.

These checks complement the existing URL/bookmark, edition matching, mirror/session, subtitle, description and unavailable-player regressions. They use injected fixture transports and need no external service. The separate live workflow checks current service availability and delivery; Google TV still verifies the actual UI, decoding, seeking/resume and subtitle rendering.

## Making changes

Keep the required inventory independent of the implementation. Do not regenerate it from the current shelf enum or replace required membership with a shelf-count assertion: those patterns can approve the same accidental deletion in both code and tests. An intentional removal or rename should explicitly change the contract and document the product reason in its review. Additions should retain the established entries.

Normal build CI runs these tests before publication. `scripts/releases.py` already detects changes under `tests/contract/` and runs the tests for all existing modules; module-specific test changes exercise their module even when the production binary fingerprint is unchanged. A test-only commit publishes no replacement binary: the current runtime build remains available in Dev.

Run the shared contracts and AniWave journeys locally with Java/Android SDK prerequisites installed:

```sh
./gradlew :AniWave:testDebugUnitTest --tests org.animatinee.checks.EstablishedFeaturesTest --tests org.animatinee.aniwave.AniWaveEstablishedBehaviorTest :Cineverse:testDebugUnitTest --tests org.animatinee.checks.EstablishedFeaturesTest :PlutoTV:testDebugUnitTest --tests org.animatinee.checks.EstablishedFeaturesTest --no-daemon --rerun
```

Use `gradlew.bat` on Windows. No live-check environment flags are needed.

Unknown dub counts must not advertise an unverified title or delay the home response. `AniWaveDubShelfVerifierTest`, `AniWaveDubShelfProbeTest` and `AniWaveUnknownDubShelfTest` protect background confirmation, later-episode dubs, rotating bounded samples, queue/cache limits, coalescing, expiry, verification-response backoff, cancellation/unload and refresh/pagination behavior. Existing shelf-to-playback fixtures explicitly declare their known positive dub counts; their navigation, audio, caption and header assertions remain intact.

## Verification

All six focused checks passed: the shared contract for each of the three modules and the three AniWave journeys. A temporary local removal of the Erotica registration made the packaged contract fail with `AniWave lost or duplicated established shelf EROTICA (Erotica)`. The provider source was then restored byte-for-byte and all six checks passed again. The simulated removal is not part of the committed change.

[GitHub build #177](https://github.com/Xellarant/AniMatinee/actions/runs/50818129370) passed the full module tests, including the new contracts. The old AniWave shelf-count assertion is no longer a fixed total; the required inventory and distinct category journeys protect existing shelves while allowing additions.
