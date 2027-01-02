# AniWave domain checks — December 20, 2026

## Findings

**Previous metadata release: Dev v192**, built from `901e67b73777a0d5a0e6e7775ef09bfc73382d63`. [Actions run #192](https://github.com/Xellarant/AniMatinee/actions/runs/50889387861) passed build and publication. The [AniWave v192 release](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v192) adds metadata cooldowns, cached-description recovery, bounded failure diagnostics and six independent catalog checks. It retains the mirror fallback, title-description improvements and restored genre shelves from v176. Google TV retesting remains pending. The [hybrid maintenance trial and scheduled provisioning probe](maintenance/2026-12-22-hybrid-cloud-trial.md) passed. Daily maintenance now uses the attached cloud chat with AniList-dependent checks on GitHub; the local schedule is paused.

**Historical playback baseline: Dev v169**, built from `d2abb1f36c1da66c683a47d67fcde638ff6318d8`. [Actions run #169](https://github.com/Xellarant/AniMatinee/actions/runs/50708876265) and the [v169 release](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v169) record the original playback/header fix. Later sections describe the subsequent changes included in v176; they are no longer unpublished checkout work.

The provider keeps **AniWave.cx** as the canonical bookmark host and prefers **AniWave.bz** for network requests. When the home screen reported a TLS failure, a separate cloud check returned HTTP 404 for all three `.cx` home widgets. The corresponding `.bz` feeds each returned 12 items over verified HTTPS. A public GET to `https://aniwave.bz/watch/one-piece-21/ep-1` returned HTTP 200 with the One Piece episode title. The four core home shelves and ordinary text search use this catalog; `.si` supplies the restored Ecchi/Erotica rows and legacy URL handling. The older `.si` observations below describe previous investigations.

## Normal protobuf playback probe

A single `POST https://aniwave.cx/api/p`, after a watch-page GET using the same in-memory cookie jar and browser user agent, returned **HTTP 200**, `application/x-protobuf`, 232 bytes. The watch page set no cookies. The payload contained only media ID `21`, episode `1` and audio `sub`; it contained no verification token. The decoded reply is saved in [aniwave-playback-probe.json](aniwave-playback-probe.json).

The reply selected server `vm` and advertised `vm`, `rv`, `v3` and `v4` as ready frame servers. Its source was `https://strm.cx/stream/anilist/21/1/sub?color=5a2e98&autoplay=1`. That frame returned HTTP 200 and published plain JSON in `script#strmcx-stream`: an HTTPS HLS source, four subtitle tracks including English, and a separate thumbnail track. This path required no AES helper, key recovery, CAPTCHA or verification token.

The resolver now accepts this specific, identity-checked frame route, reads its published configuration, and returns the HLS source and subtitle URLs to CloudStream. It preserves audio selection and delivery parameters and passes the browser user agent, `Origin: https://strm.cx` and `Referer: https://strm.cx/` for both video and subtitles. Caption headers survive server deduplication and audio-edition merging. Preview thumbnails are excluded from subtitles. Arbitrary frame hosts, mismatched media/episode/audio, invalid configuration and unavailable responses yield no links. The initial protobuf request uses a normal watch-page session, following bounded same-origin canonical redirects; cookies remain in memory.

The initial CDN 403 response was a plain nginx HTML error page. A controlled comparison of the same fresh manifest URL returned **403 without Origin** and **200 with `Origin: https://strm.cx`**, matching the browser's cross-origin media element. The English subtitle then returned **200** and contained ASS text despite its `.jpeg` filename. No cookies were set by the frame or needed for these media requests. The fix preserves the normal request context; it does not modify delivery tokens.

Verification for the v169 playback fix includes actual browser playback advancing from 9.98 to 23.22 seconds with no media error, native decoding of **150 frames over 5.005 seconds** with exit code 0, and an opt-in test through the production provider: a `.stream` bookmark opens the verified `.cx` title, resolves playback, loads HLS master and media playlists, reads a video segment and fetches English captions. The native check consumed a published MPEG-TS segment in memory and saved no media files. These changes are published in **Dev v169**; Google TV verification and Stable promotion remain outstanding.

## Earlier .si observations

Live anonymous GET requests returned HTTP 200 from both `https://aniwave.si/` and `https://aniwaves.stream/`, without redirects. Reachability does not establish that an episode can play.

AniWave.si has redesigned its title and watch pages. Its `/series/` archive still supplies the older `.postbody .listupd` cards, but title details now use `main.aw-series`, `.aws-summary`, `.aws-facts` and `.aws-episodes`. The previous parser returned no details for these pages, preventing the existing AniWave.cx edition matching from running. The new watch layout also moved the named parent series and selected episode outside the old episode header, breaking recovery of older bare episode bookmarks.

The repair accepts both layouts. On new watch pages, the named parent series, selected episode URL, title, number and player episode label must agree before a backup can be matched. It retains the existing checks on season identity, audio edition and ambiguous episode numbers.

The sampled Solo Leveling season 2 episode 1 page explicitly said **“No playable server is saved for this episode.”** A parser repair cannot restore a server the publisher has removed. AniWave.cx remains a separate, live dependency; its catalog search has previously returned HTTP 429, so a matching backup is not guaranteed.

## Archive playback for Chuhai Lips and Android

Search accepts *Chuhai Lips*, *Hitozuma no Kuchibiru wa Kan Chuuhai no Aji ga Shite* and both the “Innocence” and “Virginity” names for *Does It Count If You Lose Your Innocence to an Android?*. The archive remains the source of the subbed episode list. The player uses AniWave’s supported guest path for matching numbered episodes. The alternate source does not identify the cut, even when the archive title says “Uncensored”.

The verified catalog and MyAnimeList ID pairs are 186789 / 61023 and 192867 / 61694, respectively. Chuhai’s catalog record currently says “Unknown” and lists no episodes. Its fallback is restricted to the eight numbered archive entries matching the series, year, episode title, URL and audio edition. It excludes specials. To repeat the live check run `ANIMATINEE_ARCHIVE_LIVE=1 ./gradlew -PaniMatineeModules=AniWave :AniWave:testDebugUnitTest --tests '*AniWaveArchiveTest' --rerun`.

A live check on December 22, 2026 verified R+ classifications, audience scores, Japanese voice credits and episode-one bookmarks on both series. All eight Android episodes and Chuhai episode one returned HLS playlists. Chuhai episodes 2–8 returned HTTP 404 from the supported frame host. The opt-in test reports missing playlists as failures and checks all episodes again each run. Playlist access does not confirm device decoding or the cut.

### Where to check Chuhai Lips availability

The [official distribution list](https://hitoduma-canchuhai.deregula.com/onair/index.html) names [OceanVeil](https://oceanveil.net/anime_titles/226) for overseas streaming. In Japan, [d Anime Store](https://animestore.docomo.ne.jp/animestore/ci_pc?workId=28018) lists all eight broadcast episodes. The publisher also links separate AnimeFesta pages for the [broadcast](https://animefesta.iowl.jp/titles/1683) and [full](https://animefesta.iowl.jp/titles/1684) editions. Region, subscription and subtitle availability vary. These are external viewing options. No guest playlist was verified there.

### MegaPlay and VidCloud compatibility

On 24 December 2026 the cloud proxy denied CONNECT for `vidcloud.stream` and `vidcloud.pro`. [GitHub Actions](https://github.com/Xellarant/AniMatinee/actions/runs/51558949591/job/159349201263) independently reported DNS failure for both (curl exit 6 and JVM `UnknownHostException`). Google Public DNS and Cloudflare returned NXDOMAIN. AniWave rejects both names before fetching a frame. Do not substitute a different host for a player URL. Recheck ownership and matching frame behavior before trusting either name again. The same runner reached `vidcloud.se` (403), `vidcloud.co` (302) and `videostr.net` (200). Root status alone cannot establish playback.

[CineStream in CSX](https://github.com/SaurabhKaperwan/CSX/blob/13903aa1c788a5cdd725b88d38bf2b9c1565a134/CineStream/src/main/kotlin/com/megix/Extractors.kt#L1251-L1340) registers an extractor for the exact MegaPlay host. Its HLS path expects a direct `sources.file` value.

[OpenVids](https://github.com/Stormunblessed/eng-ext/blob/1e8e836853de2260aac45ba346b2feb79eda37b1/VidstreamBundle/src/main/kotlin/com/lagradost/OpenVidsProvider.kt#L102-L112) uses a video code issued by its server list for membed.net. [Sflix](https://github.com/Stormunblessed/eng-ext/blob/1e8e836853de2260aac45ba346b2feb79eda37b1/SflixProvider/src/main/kotlin/com/lagradost/SflixProvider.kt#L329-L365) resolves a server ID to a player link. AniWave's vidcloud.se URL supplies a MyAnimeList series ID, episode and audio. None of these values identifies a video in the other services.

AniWave accepts a plain JSON source list in the Sflix format if the advertised VidCloud frame returns one. It accepts HTTPS HLS playlists and captions, ignores arbitrary HTML and preserves HTTP failures. The source list parser was tested with fixtures. The seven VidCloud frames for Chuhai episodes 2–8 returned HTTP 403 in the cloud environment, so the live response format remains unknown.

After native streams fail, AniWave tries registered CloudStream extractors only for exact MegaPlay, VidCloud or ani.pm catalog frames matching the series ID, episode and audio. VidCloud requires a known MyAnimeList ID. The pinned host has no matching extractor for these three domains. Opaque archive IDs and GotakuPlay frames are excluded.

For a matched MegaPlay catalog frame, AniWave can also read an explicit HTTPS HLS playlist and caption tracks directly. It preserves the player headers and reports encrypted-only responses without logging their contents. An embed opened without a referring page can display an error code of 410 inside HTTP 200 even when the player exists.

The opt-in `chuhaiSearchToSubbedPlaylists` check reached MegaPlay for episodes 2–8. All seven returned encrypted responses without a direct playlist. The strm.cx frames returned HTTP 404. Episode 1 and the old bookmark returned playlists. The live check stays red until all eight work.

## Reported MegaPlay failures (historical)

The user reported **No Links Found** after selecting **Start watching** in CloudStream 4.9.1 with AniWave v164 for these titles:

- **Does It Count If You Lose Your Innocence to an Android? (Uncensored)**
- **Chuhai Lips [UNCENSORED]**

Anonymous checks on December 20, 2026 confirmed that both series' episode-one pages advertise `megaplay.buzz` in `#pembed iframe`. The `.si` adapter accepts only Blogger `/video.g` players, so these embeds are ignored. A title appearing in the catalog does not establish supported playback. AniWave v164 and the reviewed `master` have the same AniWave implementation.

The diagnostic change identifies unsupported player hostnames when neither the original player nor the existing verified `.cx` backup supplies links. It preserves the existing playback allowlist and backup matching. Messages contain hostnames only, excluding query strings and credentials. Reduced HTML fixtures cover both reported series; no external player is requested by those tests.

This change does **not** restore MegaPlay playback. The public embed HTML has no direct media URL, and no player decoder, protected request flow or workaround was developed. CloudStream may still summarize a failed link load in its own UI; the provider exception now records the unsupported host. Device verification remains outstanding.

After installing Android SDK Platform 35 and the required build tools and Java 17, the focused run passed all **12 tests**: 2 in `AniWaveUnsupportedPlayerTest`, 8 in `AniWaveMirrorsTest` and 2 in `AniWaveRedesignTest`. There were no failures, errors or skipped tests. The run built and verified the pinned CloudStream 4.8.0 API from source. These are fixture-based regressions; they do not establish live MegaPlay or Google TV playback.

## AniWaves.stream candidate

Anonymous GET requests on December 20, 2026 returned HTTP 200 for `/home`, `/search?keyword=One%20Piece` and `/watch/one-piece-81553`. The public title page supplies its catalog ID, slug, title, format, premiere year and numbered episode links. The local ID `81553` is not AniWave.cx's catalog ID for One Piece. Sharing the AniWave name does not make these interchangeable origins.

The provider now accepts `.stream` title and numbered episode URLs through public metadata matching. A single `.cx` catalog candidate and its fresh detail response must agree on title identity, release year and format. Known classics and One Piece can use their verified catalog identities without autocomplete, which returned HTTP 429 during this check. A known ID never replaces the live detail and episode checks. Only unambiguous episode numbers present in both catalogs are offered; recap and special records are excluded. The requested dub/sub edition is preserved. Missing metadata, conflicting years, multiple candidate IDs or an unavailable matching episode produce an availability error. Generated playback bookmarks use the verified `.cx` catalog entry.

This route reads the public title page and the existing `.cx` catalog endpoints. Supported `.stream` bookmarks play through the verified `.cx` catalog match and its public HLS configuration; they depend on both catalogs being reachable. The `.stream` site's own player is not used.

Equivalent HTTPS URL spelling is normalized before routing: host and scheme casing, explicit port 443, and a trailing slash on `.cx`, `.bz` and `.stream` watch URLs. `.bz` canonicalizes to `.cx`; `.si` and `.stream` keep their separate catalog identities. Local audio/bookmark fragments are preserved. Credentials, other ports, queries, unrelated domains and paths that would change through dot-segment normalization are rejected.

AniWave title or episode URLs can also be pasted into search. Supported `.si` links resolve their own title; `.cx` and verified `.stream` links return the `.cx` title with the requested audio edition preserved. Foreign and malformed URLs are rejected before any catalog request.

Regression fixtures cover canonical URL variants, malformed links, metadata and episode identity checks, ambiguous candidates, release-year and format conflicts, pasted-URL search and preservation of the requested audio edition. These tests do not establish live cross-catalog playback or Google TV behavior. The four core home shelves and ordinary text search use `.cx`; the restored Ecchi/Erotica shelves use `.si`. `.stream` URLs retain the public metadata route described above.

For v169, the complete AniWave module run, with live playback enabled, passed **110 tests** with no failures or errors. The optional nightly home-page probe was skipped. The build also produced the CloudStream plugin package. Ordinary CI skips the explicit live-playback test unless `ANIMATINEE_PLAYBACK_LIVE=1` is set.

To reproduce the live provider check on Windows, set `ANIMATINEE_PLAYBACK_LIVE=1` for the command and run `gradlew.bat -PaniMatineeModules=AniWave :AniWave:testDebugUnitTest --tests org.animatinee.aniwave.AniWaveLivePlaybackTest --no-daemon --rerun`. This workstation's Java verification also used its existing Windows trusted root store through process-local `JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT -Djavax.net.ssl.trustStore=NONE`; certificate and hostname validation remained enabled, and no trust-store or system setting was changed.

## Expanded live checks and failure diagnostics

The matrix introduced after v169, and included in Dev v176, covers five independent cases:

| Entry path | Title / episode | Audio |
| --- | --- | --- |
| `.stream` title bookmark to generated playback bookmark | One Piece 1 | Sub |
| Saved `.stream` episode bookmark passed directly to playback | One Piece 2 | Dub |
| `.bz` URL alias, canonicalized to `.cx` | One Piece 2 | Sub |
| `.cx` classic | Death Note 1 | Sub |
| `.cx` season | Solo Leveling season 2, episode 1 | Dub |

Each case checks title/episode loading, preservation of the requested audio label and media headers, HLS master/media playlists, TS/fMP4 signatures in the first video segment, a later segment using a normal byte-range request, and captions when supplied. A 206 response must carry the matching Content-Range; a server may instead return 200. Subbed cases require English captions; dubs may have no captions. Only small media prefixes are read, and no media files are saved. A successful HTTP prefix read is not a decode, a full-episode continuity test or a Google TV seeking/resume test.

The expanded local run completed **126 tests: 124 passed, one failed live check and one skipped home-page probe**. All **120 local fixture/contract regressions**, including **11 diagnostic tests**, passed. Both `.stream` cases, the `.bz` case and Solo Leveling's dub passed their live checks. Death Note resolved a player but its playlist request failed at `brook.birchbeaconcoast.top`. A separate normal HEAD request to that hostname returned HTTP 403 with `server: Avast WebShield [malicious URL blocked]`, identifying a local endpoint-security block. No security setting was changed. This result does not establish whether the same source works on Google TV or the scheduled Linux runner; retain the case and retest there.

A separate ordinary test run completed successfully: **120 passed, six opt-in checks skipped**, with no failures or errors. The module package was also built successfully.

The separate **AniWave live playback** workflow runs this matrix daily at 09:47 UTC and on manual dispatch from the default branch or a feature branch. It uploads JUnit results for seven days. Site availability failures fail this live job without becoming a requirement for ordinary build/publication CI. The existing **Provider health** workflow retains its separate home-page checks and issue reporting.

Provider failures distinguish the **catalog**, **watch page**, **player API** and **player frame** stages. Diagnostics use fixed reason labels, the parsed hostname and HTTP status when available. They exclude paths, queries, credentials, request headers, response bodies and unsanitized exception causes. DNS lookup failures, TLS failures, timeouts and other connection errors are distinguished by exception type. An API outage is reported as a request failure instead of being mislabeled as a missing English dub. Invalid replies, mismatched episode/audio, explicit unavailability and unsupported sources have separate reasons. Successful server or audio alternatives remain usable, and failures belong to the current resolution only.

Example: `AniWave player API: request rejected (aniwave.cx; HTTP 503).`

The live probes also identify **HLS playlist**, **video segment** and **subtitle** HTTP failures, including CDN 403s. During device playback those requests belong to CloudStream's player after links have been handed over; the provider cannot report their later status. ADB/logcat may be useful if the pending Google TV retest fails at that stage. Local diagnostic regressions cover redaction, stage/status preservation, cancellation, reply classification and successful alternatives.

## Verification scope

### Title descriptions and restored genre shelves

The switch to four `.cx` home categories omitted the existing Ecchi and Erotica shelf definitions. Their original `.si` genre archives now respond with HTTP 200 and distinct filtered lists, so both rows are registered again alongside the four `.cx` rows. They use the existing genre filter and pagination parser. An outage of the legacy source does not change the `.cx` catalog identities or playback route.

Live inspection reproduced missing title synopses for *Full Clearing Another World Under a Goddess with Zero Believers*, *I'm Dating a Dark Summoner* and *TANK CHAIR*: their ordinary detail responses had no synopsis, while AniList supplied descriptions for the same catalog IDs. Complete publisher descriptions remain untouched. Missing or placeholder plots use a bounded, cached query by exact AniList ID; mismatched response IDs are rejected and metadata failures leave the original title/episodes usable.

Extra synopsis lookups run only when displaying a title's details. Catalog identity checks, saved-bookmark recovery and playback resolution do not perform these optional plot requests.

Brief descriptions such as “Second season of …” retain the season note and can add a labeled **Series background** paragraph from a unique, explicitly linked TV prequel. The lookup follows at most two prequel links, rejects ambiguous/cyclic links and never uses sequel or side-story descriptions. It does not infer a related title from a similar name or use an episode synopsis as the series plot.

The public site's `anilist.js` uses `https://graphql.anilist.co` when `/api/anilist` is unavailable; the client now follows that route after proxy rate limits, server errors or connection failures. It preserves the same query/body and does not retry HTTP access errors, TLS failures or upstream failures recursively. The opt-in catalog check uses `ANIMATINEE_CATALOG_LIVE=1` and exercises *Blue Box*, *Full Clearing Another World…*, the third season of *As a Reincarnated Aristocrat…*, and the two restored shelves through the provider.

Local verification with the catalog check enabled passed **139 tests**, with seven unrelated opt-in checks skipped. The three sampled details pages supplied substantive plots, both genre shelves returned nonempty distinct lists, and packaging completed successfully. Fixture regressions cover placeholder/missing descriptions, exact-ID validation, preserved full plots, prequel context, caching, cancellation and unchanged bookmark/episode identity.

[The GitHub live run](https://github.com/Xellarant/AniMatinee/actions/runs/50815460458) also passed all seven checks without skips: the title/shelf check, five playback cases and the network comparison. [The branch build](https://github.com/Xellarant/AniMatinee/actions/runs/50815461521) passed the ordinary tests and packaging. Google TV rendering of the updated plots and restored home rows still needs a device retest.

### GitHub runner connection investigation

The first five-case GitHub run stopped at the catalog, before reaching any player or Death Note's CDN. [The diagnostic run](https://github.com/Xellarant/AniMatinee/actions/runs/50783570470) isolated the failure:

| Check | Local workstation | GitHub Ubuntu runner |
| --- | --- | --- |
| System `.cx` address lookup | `104.21.10.84`, `172.67.162.188` | `54.38.220.85` |
| `.cx` TCP/TLS | Verified TLS 1.3 | TCP connection refused, before TLS |
| `.cx` ordinary catalog GET | Python, curl and JVM: HTTP 200 | Python, curl and JVM: connection failure |
| `.cx` JVM variants | Both user agents, HTTP/1.1 and HTTP/2 succeed | Both user agents and both protocol settings fail at connect |
| `.bz` ordinary catalog GET | HTTP 200 | Verified TLS 1.3; HTTP 200 over HTTP/1.1 and HTTP/2 |

These observations establish differing DNS answers and a refused endpoint, rather than an HTTP header or TLS negotiation failure. They do not establish why the resolver answers differ. No DNS records, hosts files, certificate checks or system security settings were changed.

The follow-up runner report found no matching hosts-file override. Its system resolver and a direct Cloudflare DNS query returned `54.38.220.85`; Google DNS returned `94.23.162.163`. All three agreed on the working Cloudflare addresses for `.bz`. Changing DNS settings or pinning an earlier `.cx` address was not needed.

The transport prefers `.bz` for home widgets, catalog and guest playback while retaining `.cx` bookmark identities. It tries `.cx` once after `.bz` DNS, connection or timeout failures, using normal system resolution and TLS validation for that hostname. Catalog requests retain their method, body, path and query. Player fallback repeats the full watch-page GET and protobuf POST on the selected origin with its matching Origin, Referer and normal cookie jar. Relative native media/caption URLs retain the actual response origin; delivery parameters are preserved. HTTP errors, TLS failures, malformed responses and unrelated hosts do not select another mirror. Existing metadata, episode and audio identity checks still apply.

The live workflow also records `scripts/aniwave_network.py` results and an opt-in JVM comparison (`ANIMATINEE_NETWORK_CHECK=1`). Reports include system/public DNS comparisons, matching hosts-file entries, verified TLS results, HTTP status/protocol, JVM connection phase and exception class names. Bodies, cookies, delivery URLs and raw exception messages are excluded. Manual dispatch can test a feature branch; scheduled checks remain on the default branch. The network comparison is diagnostic and does not turn failed playback cases into passes.

With the fallback in commit `4d7f7b7`, [the GitHub live rerun](https://github.com/Xellarant/AniMatinee/actions/runs/50784485634) passed **all five playback cases**, with no skips: both One Piece `.stream` paths, the `.bz` alias, **Death Note episode 1 sub**, and Solo Leveling season 2 episode 1 dub. Death Note reached its HLS playlists, first/later media segments and English captions on the runner. The separate network comparison also completed. [The branch build](https://github.com/Xellarant/AniMatinee/actions/runs/50784485730) passed the ordinary regression suite and packaging. The local regression run passed **127 tests**, with seven opt-in checks skipped. These results do not replace the pending Google TV decoding, seeking/resume and subtitle-rendering tests.

Focused regression tests cover new and legacy details, metadata and audio editions, fractional episodes, conflicting episode rows, and the provider path from a new title or an old bare bookmark to the existing verified season fallback. Playback responses in those regressions are fixtures. Fresh public HTML also supplies a parsing smoke check. Actual Google TV playback still needs a device retest.

The nightly health probe currently checks only whether the first home section contains a titled item. A passing run does not verify title loading, other shelves, search or playback.

## Metadata cooldowns and independent live assertions

### Episode audio availability

The **English Dubbed** home shelf honors the widget's title-level `dubCount`: a valid integer zero excludes the title, while positive counts retain partially dubbed shows. Absent, null or malformed counts stay unknown and are withheld until confirmed. Their checks run in a plugin-owned background scope; the home response never awaits title or audio verification. A single worker accepts at most 12 pending titles and gives each at most eight seconds. It reads exact-ID title records and probes at most three real aired episodes for an explicit positive dub flag, rotating the sample on later attempts. A negative first episode never rules out a whole title. No player frames, HLS playlists or media are fetched for verification.

Positive evidence lasts five minutes; an unsuccessful check stays unverified with a one-minute retry cooldown. Fresh publisher zero/positive counts supersede older or in-flight background results. The cache and probe cursors are each bounded to 256 titles. A 403, verification response or 429 pauses the queue for at least a minute and honors a longer Retry-After. Unloading the extension cancels active work and drops pending work. Confirmed candidates can appear on the next home refresh from cached widget pages. An unknown-only page returns without scanning ahead; subsequent refreshes can continue to known-positive titles on later pages. Trending, Recently Subbed, search and the genre shelves are unaffected.

The website's public protobuf response has independent per-episode flags: field 12 is `hasSub`, field 13 is `hasHardsub`, and field 14 is `hasDub`. Its server menu uses these flags rather than the generic ready-server list. Ghost Meets Gal episode 1 returned HTTP 200, success and ready server labels for a dub request **while field 14 was explicitly zero**. The in-app browser accordingly showed SUB and HSUB, with no DUB group. A success or ready label alone does not establish audio availability.

The provider now honors explicit absence before trying any player frame or alternate server, and old dub bookmarks explain that English dub is not listed for the requested episode. Title loading filters confirmed absent episodes from audio-specific editions, including recovered catalogs. It preserves the requested audio for all remaining links. Unfiltered titles keep their generic episode list and check each audio at playback. An omitted, malformed or failed availability check stays unknown; it never becomes a negative inference about other episodes.

Edition-list enrichment checks up to 24 episodes for short titles, or only the selected episode for longer titles, with at most three requests at once and an eight-second budget. Completed evidence survives that optional timeout; user cancellation propagates. Explicit flags are cached per title and episode for five minutes, bounded to 256 entries; reading the cache does not extend its expiry. Playback always requests fresh availability. Unchecked dub entries retain the availability notice, so a very long or partially checked list is not presented as verified audio.

Focused regressions protect explicit false flags against ready servers and sources, wrong/unknown flags, per-episode filtering, sub/dub separation, recovered titles, saved bookmarks, cache expiry, cancellation and bounded checks. The existing 14 required live cases are unchanged. An additional live catalog check compares Ghost episode 1's dub listing and bookmark error with its current explicit flag; it permits a real future dub release instead of permanently assuming no dub exists.

### Missing title catalog data

Ghost Meets Gal! (AniList ID 214703) exposed an upstream catalog gap: both `.cx` and `.bz` returned HTTP 404 with `Data completely unavailable for key: anime:deep-info:v9:anilist:214703`, while a known title's endpoint returned 200. The canonical bookmark remains `.cx`; `.bz` is the preferred request host. These hostnames do not indicate a mismatched title.

On a title-detail HTTP 404, the provider now queries metadata for that exact AniList ID through its existing public JSON transport and fallback policy. It validates the returned ID, title and format and uses explicit aired `airingSchedule` records whose timestamps are not in the future. Summary episode totals never generate episode links; conflicting numbered records are omitted. Four pages of up to 50 records and a 20-second overall wait bound recovery. Partial lists are labeled. Successful results are cached for 15 minutes, bounded to 48 titles, and concurrent lookups share the result. The normal title endpoint is still tried first, so its recovery restores full publisher metadata immediately.

Recovered title pages explain the source of their episode list. English dub availability remains checked at playback. A failed recovery reports **title/episode details unavailable** for the original 404 and preserves sanitized metadata failure reasons; it excludes raw error bodies, paths, cookies and tokens. Authentication, rate-limit, TLS and other non-404 errors do not trigger this catalog-recovery path. A player-frame failure now explains the requested episode and audio before giving the underlying host/status diagnostics, without asserting that a dub does not exist.

Twelve focused regressions protect exact identity, real aired records, future/conflicting records, empty lists, bounded pagination, cache expiry/concurrent lookups, cancellation, recovery failures/redaction, preservation of the requested dub and clearer video errors. Two bookmark regressions also protect audio-specific `.stream` links: those keep their established verified catalog mapping, while unfiltered `.stream` titles keep independent native playback. The unchanged published source reproduced an audio-edition failure in the original live bookmark case; this repair preserves that case's strict audio/header checks. Existing title, shelf, bookmark, metadata and playback regressions remain required.

The normal **AniWave live playback** workflow retains its full 14-case gate. Its optional **ghost_dub_probe** input runs a separate strict end-to-end test for Ghost Meets Gal episode 1 dub. That job must load the title, preserve dub audio, resolve video, read HLS playlists and media prefixes, and check captions when supplied. It fails if playback cannot resolve; no unavailable video is counted as a successful playback test. The optional probe has its own result artifact and is disabled for routine scheduled runs. On Windows it can also be run with `ANIMATINEE_PLAYBACK_LIVE=1`, `ANIMATINEE_GHOST_LIVE=1` and the test filter `--tests '*Ghost*'`.

The metadata client spaces requests to each supported origin by at least two seconds and serializes them. A 429 respects a numeric or HTTP-date `Retry-After`, or `X-RateLimit-Reset` when provided. A bounded default cooldown covers responses without timing. The established direct AniList fallback remains available after a proxy rate limit, server error or transport failure. An upstream denial is not automatically retried. A cooldown learned from a transport request on `.bz` also applies to its explicit metadata URL. Playback requests do not use this limiter. See [AniList's official rate-limit guidance](https://github.com/AniList/docs/blob/master/docs/guide/rate-limiting.md).

Concurrent description lookups share one request. Successful, exact-ID metadata stays fresh for 15 minutes; a recent validated record can remain usable during an outage for up to 24 hours from its original fetch. Failed lookups have a cooldown, cancellation releases the request gate, and successful recovery clears the failure. The caches are bounded and live only in memory. An identity mismatch or malformed reply cannot supply stale text, and a cold lookup never invents a description.

Optional metadata failures retain both the proxy and upstream stages for diagnostics. Reports include parsed hostnames, HTTP codes, normalized retry duration and fixed response categories such as rate limiting, GraphQL errors, verification responses and HTML errors. Error classification reads at most an 8 KiB preview; raw response bodies, header values, cookies, delivery URLs and original exception messages are not retained. The request policy labels deferred transport requests **cooldown active**; metadata diagnostic snapshots retain the last lookup failure. Metadata failures still leave title and episode loading usable.

`AniWaveCatalogLiveTest` covers eight cases. It checks three title descriptions, Ecchi, Erotica, distinct genre results, the home widgets and exact AniList ID search for Death Note. The widget test requires English Dubbed, Trending and Recently Subbed and checks every widget for nonempty results with no blank titles. All original identity, plot-length, placeholder, nonempty-shelf and distinct-list assertions remain. Each title uses a fresh provider. The three genre assertions share their two actual live archive responses to avoid duplicate requests. A description failure no longer prevents the genre assertions from running. Together with five playback cases and one JVM network comparison, the live workflow runs **14 checks**. Earlier counts describe historical runs.

Fixture regressions cover timing parsing, per-origin cooldowns, request pacing, simultaneous lookups, cancellation, stale expiry, wrong IDs, GraphQL errors, fallback diagnostics and redaction. A successful fixture or GitHub runner result does not establish that an unavailable cloud metadata endpoint has recovered; the published-cloud trial must report that result separately.

For a controlled environment comparison, manually dispatch **AniWave live playback** with **metadata_diagnostics** enabled, or run `python scripts/anilist_network.py`. This opt-in diagnostic reads the current production query and User-Agent from source and makes exactly two bounded POSTs: direct AniList and the AniWave proxy. It preserves inherited proxies and TLS verification, follows no redirects, and reports the public request hash, status, fixed denial markers and exact-ID/description-length checks. It reads at most an 8 KiB preview plus one truncation byte and retains no raw body, cookie values or original transport messages. HTTP failures are diagnostic results rather than a replacement for the live assertions. The scheduled workflow leaves these extra requests disabled.

The [22 December cloud comparison](maintenance/2026-12-22-anilist-cloud-trial.md) confirmed that identical direct AniList requests return 200 locally and on GitHub but a Cloudflare 403 block page in cloud. The AniWave proxy briefly returned 200 before the cold trial again encountered 429. That trial passed 14 of 16 live checks; the same two descriptions failed. No supported request/configuration fix was identified, so cloud migration remains deferred and the local maintenance schedule stays active.

## Reproduce the public page checks

These commands read catalog pages only. Do not include cookie values or signed media URLs in shared diagnostics.

```sh
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwave.si/
curl --max-time 30 -sS 'https://aniwave.si/series/solo-leveling-season-2-arise-from-the-shadow/'
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/home
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' 'https://aniwaves.stream/search?keyword=One%20Piece'
curl --max-time 30 -sS -o /dev/null -w '%{http_code} %{url_effective}\n' https://aniwaves.stream/watch/one-piece-81553
```
