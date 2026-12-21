# Published cloud trial · 21 December 2026

Started at 19:02:46 UTC on a fresh Linux cloud computer in `/workspace/AniMatinee`. The four-hour soft target was 23:02:46 UTC, with wrap-up reserved from 22:32:46 UTC. The runtime reported the same source and latest published revision, `cecfgver_6b2976016840819c845a352a134da771`. Private task and computer identifiers are retained in the task workspace.

The checkout matched fetched master `19b57e10877cb23bfe6baabd02b5b0342042f198`. The [trial checklist](https://github.com/Xellarant/AniMatinee/blob/957ae8cb375ceba2b6ebfff8e85d830eb3bc4670/docs/cloud-maintenance.md) came from the setup branch. The pre-existing CRLF difference in the Cineverse evidence test was left untouched. No other active maintenance run was visible.

## 1 · Environment and tooling — PASS

The prepared activation script selected OpenJDK 17.0.20.1, Gradle wrapper 8.12, Android platforms 35 and 36, build-tools 35.0.0 and 36.0.0, PowerShell 7.4.19 and the Linux curl.exe link to /usr/bin/curl. Python 3.12.14 ran 33 tooling tests. 32 passed and the manual Cineverse feasibility branch test skipped. All 14 local references across seven tracked Markdown files passed on master.

## 2 · Build and contracts — PASS

Google Maven, Maven Central and JitPack returned HTTP 200 for representative pinned dependencies with TLS verification enabled. The normal cloud proxy and CA settings were preserved.

The locked CloudStream 4.8.0 API built from source. Gradle 8.12 ran testDebugUnitTest, make and makePluginsJson with 59 tasks executed. All three archives contained manifest.json and classes.dex and passed ZIP integrity checks. The ordinary run passed 177 of 188 tests, with 11 opt-in skips and zero failures. AniWave passed 142 and skipped eight, Cineverse passed 19 and skipped two, PlutoTV passed 16 and skipped one. All three EstablishedFeaturesTest checks and three AniWaveEstablishedBehaviorTest journeys passed. Live runs below used explicit opt-ins.

## 3 · Cloud provider homes and previews — PASS

Three home tests passed with no skips. Redacted reports confirmed titled first-page results for AniWave, RetroCrush, Midnight Pulp and Pluto TV. The separate Cineverse preview test passed with no skips. It covers catalog and image access only.

## 4 · Cloud AniWave checks — FAIL

The workflow's three flags and exact class filters ran on this cloud computer. Initial JUnit counts were six passes, one failure and zero skips. All five media and caption checks passed, covering One Piece episode 1 sub and episode 2 dub via existing .stream bookmarks, episode 2 sub via .bz, Death Note episode 1 sub and Solo Leveling season 2 episode 1 dub. The JVM network test passed with eight HTTP 200 results over TLS 1.3.

The combined catalog test failed on “Missing title synopsis” before reaching the two shelf assertions. A targeted check found no synopsis in the base record for ID 205896, HTTP 429 from the AniWave metadata proxy and HTTP 403 from graphql.anilist.co. The unmodified catalog-only retry failed with the same assertion. A separate diagnostic used the original shelf assertions alone through a temporary Gradle test source. It passed once with zero skips, confirming distinct nonempty Ecchi and Erotica lists. This leaves the required combined test failed.

The Python comparison returned HTTP 200 for both catalog hosts through the normal proxy, as did curl in default and IPv4 HTTP/1.1 and HTTP/2 modes. Local DNS failed for aniwave.cx. Direct TLS sockets to aniwave.bz failed over IPv4 and IPv6. IPv6-only curl could not resolve the proxy on either request. These diagnostics are separate from the playback assertions.

## 5 · Cloud Pluto — PASS

The PowerShell VOD report recorded a completed US guest session. Startup, categories, search, items and seasons each returned HTTP 200. Both the film and episode returned HTTP 200 for master and media playlists. All nine curl exits were zero. No keys or segments were requested from Pluto.

## 6 · Links and packages — PASS · GitHub verification pending

All 27 distinct HTTP destinations in 29 Markdown links returned 200, as did six documented catalog examples. Both install descriptors matched source and both indexes loaded. Stable was empty. Each Dev package and its build.json returned 200. The versioned paths, metadata, byte counts and SHA-256 hashes matched the index.

| Module | Dev | Bytes |
| --- | ---: | ---: |
| AniWave | 176 | 160077 |
| Cineverse | 147 | 41991 |
| PlutoTV | 139 | 62191 |

The report branch exercises push CI. Its own run and manual dispatch evidence must be checked separately before cutover. No GitHub runner result is counted as a cloud test.

## 7 · Scope and handoff — migration blocked

At the nine-minute checkpoint the trial had failed criterion 4. No provider changes, issue reconciliation, Stable promotion or independent AniWaves.stream player work. Device rendering, D-pad behavior, decoding, seeking, resume, subtitles and ADB remain untested here. Keep local maintenance enabled until a separate verified cutover.
