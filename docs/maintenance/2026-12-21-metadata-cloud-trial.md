# Metadata resilience cloud trial · 21 December 2026

**FAIL. Keep local maintenance enabled.** Two cold title descriptions failed on the published cloud computer. A separate documentation URL also returned 403 and was repaired during closeout. The trial made no schedule changes, Stable promotion, issue reconciliation, provider modifications or independent AniWaves.stream player changes.

The overall clock started at 19:35:17 UTC. This fresh task first observed the clock at 19:54:50. Cloud checks finished at 20:04:20, 29m 03s into the overall budget. Verification and cleanup were reserved from 23:05:17 ahead of the 23:35:17 soft target.

## Environment and source — PASS

Source and latest published versions both matched `cecfgver_6b2976016840819c845a352a134da771`. The connected Linux computer ran the tests in `/workspace/trial` with the restored maintenance activation, normal proxy and CA verification. Runtime identifiers are private. The isolated branch started at `5ea67a2a206142986837acdda6ea97302c0b00cd`, equal to the explicitly fetched metadata-resilience head. The original checkout retained its Cineverse CRLF difference. The setup checklist came from `138efd2f5294fc61fb427be222493282f1ea6f5a`. No concurrent maintenance was visible.

OpenJDK 17.0.20.1, Python 3.12.14, Gradle wrapper 8.12, Android command-line tools 19.0, platform-tools, platforms 35 and 36, build-tools 35.0.0 and 36.0.0, PowerShell 7.4.19 and the prepared curl.exe symlink were available. Python passed 32 of 33 with one manual feasibility-branch skip. All 14 local references in seven Markdown files passed.

## Build and established features — PASS

Google Maven, Maven Central and JitPack returned 200 for pinned POMs. The locked CloudStream 4.8.0 API compiled from source. Gradle executed 59 tasks across testDebugUnitTest, make and makePluginsJson. Each CS3 passed ZIP integrity, contained manifest.json and classes.dex, and matched its generated index size and SHA-256.

| Ordinary JUnit | Passed | Opt-in skips | Failures or errors |
| --- | ---: | ---: | ---: |
| AniWave | 160 | 13 | 0 |
| Cineverse | 19 | 2 | 0 |
| PlutoTV | 16 | 1 | 0 |

All three packaged provider contracts and all three established AniWave journeys passed.

## Homes and previews — PASS

Three live home tests passed. AniWave, RetroCrush, Midnight Pulp and Pluto TV each returned titled items. The Cineverse public preview test also passed. Zero skips or errors across these four tests.

## AniWave on this computer — FAIL

The workflow's three opt-ins and class filters ran unchanged. JUnit recorded 12 tests, 10 passes, two failures, zero errors and zero skips. Fresh title providers ran without seeded metadata.

| Catalog assertion | Result |
| --- | --- |
| Blue Box (170942) | PASS |
| As a Reincarnated Aristocrat, season three (185756) | FAIL · synopsis length |
| Full Clearing Another World (205896) | FAIL · synopsis length |
| Ecchi titles | PASS |
| Erotica titles | PASS |
| Different genre lists | PASS |

Both failing titles passed identity validation. The first failure retained the rate-limited proxy and denied upstream stages. The second explicitly reported active cooldowns for both stages. The provider did not issue a second pair of requests for that title. After the cooldown, one bounded private diagnostic per endpoint used the original production request. No raw responses were retained. No assertion or fallback was changed.

The proxy at `aniwave.cx/api/anilist` returned **HTTP 429** with a JSON rate-limit response. The fallback at `graphql.anilist.co` returned **HTTP 403** with an HTML denial. The later Full Clearing assertion recorded 59/60-second active cooldowns. The permitted diagnostic requests reproduced both responses; neither supplied usable retry/reset timing. The precise issuer of the HTML denial remains unconfirmed.

All five media and caption cases passed. These covered One Piece 1 sub and 2 dub via existing stream bookmarks, One Piece 2 sub via the bz alias, Death Note 1 sub and Solo Leveling season two episode 1 dub. The JVM comparison passed with eight HTTP 200 results over TLS 1.3. Python and ordinary curl requests reached both catalogs. Separate direct socket TLS probes failed for both address families, and IPv6-only curl failed proxy resolution on both hosts.

## Pluto public probe — PASS

The guest session was assigned US. Guest startup, categories, search, VOD items, series seasons, film master, film media playlist, episode master and episode media playlist each returned HTTP 200 with curl exit zero. No Pluto keys or segments were requested. Google TV rendering, playback, D-pad and ADB checks remain device-only.

## Documentation reachability — repaired · Installation and packages — PASS

Of 30 external Markdown links, 27 of 28 distinct destinations returned 200. The AniList rate-limit guide returned 403. Its source file exists in the official AniList/docs tree at 9054fce63f901c0aa2747454a51497ab74244e6e. All six documented catalog examples returned 200.

After that frozen-source check, the reference was repaired to [the official GitHub source](https://github.com/AniList/docs/blob/master/docs/guide/rate-limiting.md). Exactly one bounded GET from the same cloud computer returned **200**, confirming the repository identity, guide heading and rate-limit header references. This repairs the documentation reference while leaving the two metadata API failures unchanged.

Stable and Dev descriptors matched the checkout. Both indexes loaded and Stable was empty. Each Dev artifact and build.json returned 200. Versioned URL, plugin record, repository, source and fingerprint formats, size and SHA-256 were checked against the published records.

Packages at trial time, before publication of the metadata improvements:

| Module | Dev | Bytes | SHA-256 |
| --- | ---: | ---: | --- |
| AniWave | 176 | 160077 | afde402bce5f4a2dc6d2ae1ddbef6af6944716899c92d1614051ce0e6d851849 |
| Cineverse | 147 | 41991 | f086b064faec6d52c78f66d6c77abf874b8e758d5794f34af245d0812d21eaff |
| PlutoTV | 139 | 62191 | c3df0c546bb3d0960cb5a223448e07f8fa62a9e1f249cbcd61803f3c449152bf |

## Review

The implementation passed [push CI](https://github.com/Xellarant/AniMatinee/actions/runs/50885259187) and [PR CI](https://github.com/Xellarant/AniMatinee/actions/runs/50885470069). The cloud report also exercised branch push and build-workflow dispatch. The updated [GitHub live workflow](https://github.com/Xellarant/AniMatinee/actions/runs/50887876355) passed on the same runtime source. Its JUnit artifacts were independently verified: **six catalog checks, five playback cases and one network check**, with zero failures, errors or skips. Runner results cannot replace the two cloud failures. No cloud daily job was created; the local 06:00 America/Los_Angeles job and four-hour soft budget remain unchanged. Schedule binding remains unverified because the trial failed before cutover.

## Publication closeout

[PR #24](https://github.com/Xellarant/AniMatinee/pull/24) merged the verified implementation and repaired reference as `901e67b73777a0d5a0e6e7775ef09bfc73382d63`. [Master run #192](https://github.com/Xellarant/AniMatinee/actions/runs/50889387861) passed build and publication. AniWave **Dev v192** is indexed in **anmdev**; its 174346-byte package matches catalog SHA-256 `45bfa1bae658e3d6544a0f2b0992d604230a88c334cdff94917dd60e2059fa46`, has a valid ZIP and version 192 manifest, and its build metadata records that source commit. Cineverse v147 and PlutoTV v139 remained unchanged. Stable was not promoted. Publication does not change the failed cloud-trial result or authorize the conditional schedule cutover.
