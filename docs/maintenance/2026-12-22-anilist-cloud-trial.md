# AniList cloud comparison and trial · 22 December 2026 UTC

**FAIL: 14 of 16 required live checks passed; two failed, zero errors and zero skips.** Keep the local 06:00 America/Los_Angeles maintenance job enabled with its four-hour soft budget. No cloud daily job was created. This continues the [previous trial](2026-12-21-metadata-cloud-trial.md).

## Identical requests across environments

The diagnostic at `b581fd93a9071d06cd3e67af6fb4946989c75f89` reads the current production GraphQL query and User-Agent from source. It sends the normal public metadata POST for Full Clearing Another World, AniList ID 205896, directly to AniList and to AniWave's proxy. Local, GitHub and cloud runs all reported request SHA-256 `5e99e1b9d59a969f196a82cc8d49823d19de30eae9ba1e056c92ddda42bcf413`.

| Environment | Direct AniList | AniWave proxy |
| --- | --- | --- |
| Local | 200 JSON, expected ID, 222 description characters | 429 JSON |
| GitHub Actions | 200 JSON, expected ID, 222 description characters | 429 JSON |
| Published cloud computer | 403 HTML, Cloudflare marker | 200 JSON, expected ID, 222 description characters |

The initial cloud production POST and a minimal GraphQL POST, separated by 62 seconds, both returned Cloudflare's **Attention Required** block page with **Sorry, you have been blocked**, a `cf-ray` header and no usable retry/reset timing. A separately requested comparison using Python reproduced the direct 403. Curl and the production JVM path also encountered the denial. The HTML identifies a Cloudflare block, but its precise rule, and whether the cloud egress address or another network property triggers it, remain unknown. No raw response, cookie value, signed download URL or private network identifier is included here.

This establishes direct AniList success on GitHub rather than merely inferring it from passing catalog tests. The matching request also works locally. Reducing the query did not help in cloud. The cloud configuration's unrestricted Internet policy was enforced, inherited proxy settings and TLS verification were retained, and no explicit managed-proxy denial reason was present. No justified request-header or environment-configuration repair was found. Identifying and resolving the Cloudflare rule requires AniList or cloud-network support. AniList documents its [blocking and appeal process](https://github.com/AniList/docs/blob/master/docs/guide/rate-limiting.md#automated-blocking-and-appeals); an IP-specific diagnosis should be confirmed before an IP-block appeal.

## Published cloud trial

The same published cloud computer used an isolated worktree at `b581fd9`, with fresh title providers and no seeded descriptions. Source and latest published configuration versions matched `cecfgver_6b2976016840819c845a352a134da771`. Internet settings were unchanged. No concurrent maintenance was visible. The comparison ended at 00:40:26 UTC; the cold matrix started 87 seconds later.

| Required live check group | Passed | Failed | Errors / skips |
| --- | ---: | ---: | ---: |
| Title descriptions and genre shelves | 4 | 2 | 0 / 0 |
| Playback and captions | 5 | 0 | 0 / 0 |
| JVM network comparison | 1 | 0 | 0 / 0 |
| Provider homes | 3 | 0 | 0 / 0 |
| Cineverse preview | 1 | 0 | 0 / 0 |

Blue Box, Ecchi, Erotica and distinct genre lists passed. Aristocrat season three and Full Clearing passed title identity but failed the substantive-description assertion. Aristocrat encountered proxy HTTP 429 and direct AniList HTTP 403 HTML. Full Clearing inherited both origin cooldowns with 59 seconds remaining and made no new metadata request. The proxy's earlier 200 was therefore intermittent and did not restore reliable cold resolution. The assertions, metadata identity checks and original fallback rules were retained.

All five playback cases passed, including Death Note and both existing `.stream` bookmark routes. The JVM comparison received eight HTTP 200 responses. No independent `.stream` player integration was attempted.

## Other verification

Python passed 35 tests with one manual feasibility-branch skip, including three new diagnostic regressions for production-query extraction, denial redaction and exact metadata identity. The ordinary JUnit suites passed 195 tests, including all six established-feature checks. Gradle executed 59 tasks; all three packages passed ZIP, manifest, DEX, size and SHA-256 checks.

All 16 local documentation references, 32 distinct external documentation destinations and six documented catalog examples passed. The repaired AniList guide remained reachable. Install descriptors, indexes and published packages matched their records: AniWave Dev v192 (174346 bytes), Cineverse v147 (41991 bytes), PlutoTV v139 (62191 bytes). Pluto's separate US guest probe passed all nine requests without fetching keys or segments.

[Push CI](https://github.com/Xellarant/AniMatinee/actions/runs/50937031416), [PR CI](https://github.com/Xellarant/AniMatinee/actions/runs/50937125197) and the [GitHub live dispatch](https://github.com/Xellarant/AniMatinee/actions/runs/50937030813) passed. The local controller downloaded the runner artifact and independently verified six catalog, five playback and one network check: **12 passes, zero failures, errors or skips**, plus the direct-AniList 200 response recorded above.

## Outcome and cleanup

The optional **metadata_diagnostics** workflow input and `scripts/anilist_network.py` preserve a reproducible, bounded comparison. Scheduled live runs leave the extra requests disabled. This diagnostic improvement changes no production plugin binary; AniWave Dev remains v192. It does not repair the external denial or change the cloud trial's FAIL result.

The overall four-hour soft budget started at 00:36:41 UTC, with verification and cleanup reserved from 04:06:41 ahead of the 04:36:41 target. Cloud checks and cleanup finished 7m 55s into that budget. Generated cloud build directories and temporary helpers were removed; no active task-started helpers remained. Pre-existing Cineverse CRLF differences retained their original checksum. Sanitized comparison artifacts were retained privately for reproducibility.

The local daily job remains active, no cloud duplicate exists, and Stable was not promoted. Migration remains conditional on a passing cloud trial.
