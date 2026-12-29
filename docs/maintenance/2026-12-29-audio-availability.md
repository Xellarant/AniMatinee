# AniWave episode audio availability · 29 December 2026

Ghost Meets Gal episode 1 appeared playable in the app's dub edition because title loading built bookmarks from a generic episode list and the playback parser ignored explicit audio flags. The website's in-app browser showed SUB and HSUB without DUB. The normal protobuf response confirmed `hasSub=1`, `hasHardsub=1`, **`hasDub=0`**, even when requesting `dub` and receiving success plus ready server labels.

The fix reads the independent per-episode flags and stops explicitly unavailable audio before fetching frames or alternate servers. A saved dub bookmark now explains that English dub is not listed for that episode. Audio-specific title lists omit episodes with confirmed absent audio; a missing catalog recovered from AniList follows the same rule. Remaining bookmarks retain their requested audio. Unfiltered listings remain generic.

Checks are bounded: at most 24 records for a short title, or the selected episode of a longer title, three concurrent requests and eight seconds. Successful flags are cached per title/episode for five minutes, with a 256-entry limit. Unknown or failed checks preserve unverified episodes and the availability notice. No availability is inferred for a whole season from one episode, and playback always checks fresh flags.

The original 14-case live gate remains intact. A new live catalog guard compares Ghost's displayed episode-one dub availability and saved-bookmark behavior to the current API flag. It will also accept an actual future dub release. The separate optional end-to-end Ghost dub probe still requires real playback and is expected to fail while the dub is not listed.

The ordinary local suite passed **233 tests**, with 19 opt-in checks skipped, and the plugin packaged successfully. Thirteen new unit regressions cover the codec, title lists, recovered metadata, saved bookmarks, per-episode evidence, caching, cancellation and request limits. The nine strict-live-validator regressions also passed. The first compile caught a constructor injection compatibility issue, and the first test run caught a new JUnit return-type mistake; both were corrected before the passing full run.

Live results and the verified Dev version will be recorded after the GitHub checks finish. No Stable promotion or schedule change is included.
