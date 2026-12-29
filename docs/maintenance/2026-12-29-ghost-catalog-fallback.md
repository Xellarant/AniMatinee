# Ghost Meets Gal catalog recovery · 29 December 2026

AniWave's title-information endpoint returns HTTP 404 for AniList ID **214703**, Ghost Meets Gal, on both `.cx` and `.bz`. Its JSON reports that the detailed catalog record is unavailable. Search and the watch page can still exist independently. The error previously stopped title loading before playback could be attempted.

The provider now recovers that exact identity and explicit aired episode records from AniList after a title-detail 404. The live metadata query returned the title, description and **14 aired records**. Recovered and partial lists are labeled. No episode links are generated from summary totals. Recovery is bounded to four pages and 20 seconds, cached for 15 minutes, and preserves cancellation. Authentication, rate limiting and other non-404 failures remain visible.

Missing catalog data now has its own diagnostic. Video failures explain the requested episode and audio edition and retain sanitized host/status details. An unsuccessful metadata recovery preserves both the original catalog failure and the metadata reason.

## English dub availability

**Episode 1 English dub did not play in either the local or GitHub probe.** The normal player request accepted the exact title ID, episode 1 and `dub`, reporting ready servers. Actual player resolution then found no supported sources on `ani.pm`, HTTP 404 on `strm.cx`, and an invalid response on `megaplay.buzz`. Catalog recovery cannot supply a missing video.

The [runner probe](https://github.com/Xellarant/AniMatinee/actions/runs/52460559378) records this failure explicitly. The new optional `ghost_dub_probe` job remains a strict availability check, with a separate artifact; it does not convert unavailable playback into a pass or change the ordinary 14-case live gate. Google TV playback and decoding remain unverified.

## Regression protection

The local ordinary suite passed **220 tests**, with 18 opt-in checks skipped, and the plugin packaged successfully. Twelve new tests cover catalog identity, aired/future/conflicting records, pagination, cache/concurrency, cancellation, safe failures, dub selection and video errors. Two more protect audio-specific `.stream` bookmarks and independent unfiltered `.stream` titles.

The live gate also caught an existing audio-edition regression on the unchanged published source: [control run](https://github.com/Xellarant/AniMatinee/actions/runs/52461081255). Explicit `.stream` `#sub`/`#dub` bookmarks now retain their established verified AniWave catalog mapping. Unfiltered `.stream` titles retain native independent playback. The strict audio/header assertions and all existing required cases are unchanged.

The [final-source live run](https://github.com/Xellarant/AniMatinee/actions/runs/52462016574/job/162292947233) passed **14/14**, with zero skipped required cases: eight catalog checks, five complete playback cases and one network comparison. Downloaded JUnit results passed the unchanged strict validator. [Branch CI](https://github.com/Xellarant/AniMatinee/actions/runs/52462024035) also passed. [PR #29](https://github.com/Xellarant/AniMatinee/pull/29) was merged without changing the tested tree. These successes do not change the separate negative Ghost dub availability result.

## Dev v266 · ready for Google TV testing

[Build and publication 266](https://github.com/Xellarant/AniMatinee/actions/runs/52462412943) passed both jobs. The [published release](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v266) contains the five expected assets, signed against the configured certificate. The downloaded release, Dev catalog and raw catalog package agree. The embedded manifest, size, checksum, build source `f809707614898a1d187c2c34d1aa421b63cca3e3` and source fingerprint were verified. Package size **249,379 bytes**, SHA-256 `930be64dec9865d3098955d4bc761843d9376066f66791a587bed8ac4f0b463c`.

In CloudStream on Google TV, refresh **anmdev** under **Settings → Extensions** and update **AniWave to v266**. Open **Ghost Meets Gal** in English dub. Its details, description and 14 aired episode records should now load with a recovery notice. Try episode 1 and check that a video failure identifies the requested English dub and the actual player host/status. The upstream video failure may persist. Also retest a saved `.stream` sub/dub bookmark and confirm the chosen audio, captions, seeking and resume.

Stable was unchanged; Cineverse remains Dev v261 and PlutoTV v139. No schedule change is included. Temporary diagnostic scripts and task helpers were removed; test and release verification records remain in the ignored local build directory for reproducibility.
