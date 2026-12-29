# AniWave episode audio availability · 29 December 2026

The current test build is **Dev v274**, including both the episode and shelf fixes. The initial v270 release is recorded below as history; current test steps are in the shelf follow-up.

Ghost Meets Gal episode 1 appeared playable in the app's dub edition because title loading built bookmarks from a generic episode list and the playback parser ignored explicit audio flags. The website's in-app browser showed SUB and HSUB without DUB. The normal protobuf response confirmed `hasSub=1`, `hasHardsub=1`, **`hasDub=0`**, even when requesting `dub` and receiving success plus ready server labels.

The fix reads the independent per-episode flags and stops explicitly unavailable audio before fetching frames or alternate servers. A saved dub bookmark now explains that English dub is not listed for that episode. Audio-specific title lists omit episodes with confirmed absent audio; a missing catalog recovered from AniList follows the same rule. Remaining bookmarks retain their requested audio. Unfiltered listings remain generic.

Checks are bounded: at most 24 records for a short title, or the selected episode of a longer title, three concurrent requests and eight seconds. Successful flags are cached per title/episode for five minutes, with a 256-entry limit. Unknown or failed checks preserve unverified episodes and the availability notice. No availability is inferred for a whole season from one episode, and playback always checks fresh flags.

The original 14-case live gate remains intact. A new live catalog guard compares Ghost's displayed episode-one dub availability and saved-bookmark behavior to the current API flag. It will also accept an actual future dub release. The separate optional end-to-end Ghost dub probe still requires real playback and is expected to fail while the dub is not listed.

The ordinary local suite passed **233 tests**, with 19 opt-in checks skipped, and the plugin packaged successfully. Thirteen new unit regressions cover the codec, title lists, recovered metadata, saved bookmarks, per-episode evidence, caching, cancellation and request limits. The nine strict-live-validator regressions also passed.

The real-provider Ghost availability guard passed locally and on [GitHub](https://github.com/Xellarant/AniMatinee/actions/runs/52464993369). The runner passed **15 live checks with zero skips**: the original eight catalog, five playback/caption and one network cases, plus the new Ghost availability guard. Downloaded JUnit results passed the unchanged strict validator, and the added case was verified separately. [Branch CI](https://github.com/Xellarant/AniMatinee/actions/runs/52465044554) passed. [PR #30](https://github.com/Xellarant/AniMatinee/pull/30) merged as `f4b3c1fed585743e08318166b02023255eb18faa` with the exact tested tree.

## Dev v270 · ready for Google TV testing

[Build and publication 270](https://github.com/Xellarant/AniMatinee/actions/runs/52465433199) passed both jobs. The [release](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v270) contains all five expected assets. Its signature was verified against the configured certificate. The actual release, Dev catalog and raw catalog download agree. Embedded identity/version, size, checksums, source commit and source fingerprint were independently verified. Package size **258,054 bytes**, SHA-256 `ea5d04135c8fc8a275dd2d01279a21360fd75520c428911c2fbcaccb4462710c`.

Refresh **anmdev** in CloudStream's **Settings → Extensions** and update **AniWave to v270**. Reopen Ghost Meets Gal's details. Episode 1 should be absent from the English-dub edition while the unfiltered title keeps its aired records. An old episode-one dub bookmark should say **English dub is not listed for episode 1**, without a player-frame 404. A real future dub release will be picked up by fresh playback checks and, within five minutes, cached title-list evidence.

Also retest known available audio: One Piece episode 2 dub and sub, and Solo Leveling season 2 episode 1 dub. Confirm the selected audio, captions, seeking and resume. Google TV rendering and decoding remain manual checks. The new build does not create a Ghost dub or establish that the website's other audio sources play.

Stable was unchanged, Cineverse remains Dev v261 and PlutoTV v139, and no schedule changed. The merged task branch and disposable release downloads were removed. Small local test and release-verification records remain in the ignored build directory; no task-started JVM remains running.

## English Dubbed shelf follow-up

The live `updated-dub` widget included Ghost Meets Gal with **`dubCount: 0`**, along with another zero-count title. The shelf previously discarded that field and advertised every released widget item as dubbed. It now excludes valid integer zero counts from this shelf only. Positive counts keep partially dubbed titles, and missing or malformed counts retain their unknown status. No title is excluded based on episode one's audio, and no extra playback requests are made.

Four added fixture regressions cover zero, positive and unknown counts, other shelves, fully filtered pages, deduplication and termination when the source wraps. The full ordinary suite passed **237 tests**, with 20 opt-in checks skipped, and packaging passed. The local live shelf snapshot excluded two zero-count titles and retained ten titles, without extra POST requests.

The [GitHub live run](https://github.com/Xellarant/AniMatinee/actions/runs/52468726954) passed **16/16** with zero skips: the original 14 cases, the episode-audio guard and the new shelf guard. Downloaded JUnit results passed the unchanged strict validator, and both additional cases were checked explicitly. [PR CI](https://github.com/Xellarant/AniMatinee/actions/runs/52468742794) passed. [PR #31](https://github.com/Xellarant/AniMatinee/pull/31) merged as `b97f480ff8a898910903be630069e91fac94cf4a` with the exact tested tree.

[Dev v274](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v274) published successfully in [build 274](https://github.com/Xellarant/AniMatinee/actions/runs/52469130770). All five release assets were present. The signature, configured certificate, embedded manifest, exact source fingerprint, size and checksums verified; the actual release and raw Dev catalog download agreed. Package size **258,117 bytes**, SHA-256 `9b3e0a564163e0747b8efdd4edd0dcc5e66bc83baa5860c60097c29f717a5854`. Stable, Cineverse v261 and PlutoTV v139 were unchanged.

On Google TV, refresh **anmdev**, update **AniWave to v274**, and refresh the home shelves. Ghost Meets Gal should be absent from **English Dubbed** while remaining searchable and browsable in other relevant catalogs. Partially dubbed titles should remain. Retest an available dub and a saved Ghost episode-one dub bookmark to confirm the earlier audio checks remain. No schedule changed; task branches and disposable downloads were removed, with small verification records retained in the ignored build directory.
