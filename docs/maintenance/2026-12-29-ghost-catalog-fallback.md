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

Runner verification and Dev publication will be recorded here after the final source passes its required checks. No Stable promotion or schedule change is included.
