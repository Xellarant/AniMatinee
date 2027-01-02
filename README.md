# AniMatinee

AniMatinee is an unofficial CloudStream extension repository for free, ad-supported anime. Each plugin has its own version and release.

## Install

In CloudStream on Google TV, open **Settings → Extensions → Add repository** and enter the shortcode or full URL for your channel.

| Channel | Shortcode | Repository URL |
| --- | --- | --- |
| Stable · manually promoted releases | `anm` | [Stable repo.json](https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/repo.json) |
| Dev · successful builds from the default branch | `anmdev` | [Dev repo.json](https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/dev/repo.json) |

Both channels are for use with the [official CloudStream app](https://github.com/recloudstream/cloudstream). See the [CloudStream Wiki](https://cloudstream.miraheze.org/wiki/Main_Page) for setup help.

## Plugin status

| Plugin | Release status | What needs verification |
| --- | --- | --- |
| AniWave | [Dev catalog](https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/dev/plugins.json), merged AniWave catalog and native playback | The home page combines AniWave.cx, AniWave.bz, AniWave.si and AniWaves.stream into category shelves for latest, popular, movies, TV, OVAs, ONAs, specials and genres. Stream records are preferred when they provide a match, while the other catalogs enrich plots, genres, ratings, age guidance, credits, recommendations, artwork and episode previews. Native `.stream` playback resolves direct MP4, HLS and fallback servers and carries returned subtitles into CloudStream. Google TV device playback, seeking and long-running live use still need a final device retest. |
| PlutoTV | Dev, on-demand playback tested on Google TV | The home screen looks for Pluto’s **Anime Favorites in English** shelf and puts it first when available. The US guest catalog contained 41 titles in this shelf on December 9, 2026. *One-Punch Man*, *Naruto* and *Inuyasha* episode 1 each offered five video qualities, English audio and English subtitles. Pluto decides availability by region. An earlier Dev build played *Yowamushi Pedal* on Google TV. Google TV still showed missing thumbnails on the earlier build. The provider now skips Pluto's shared placeholder when selecting episode stills. Episode artwork, the English shelf and captions await a Google TV retest. [Upstream PlutoTV module](https://github.com/Bnyro/GermanProviders/tree/2589f45f9cace1e01ac53d82a825a1a8d400b070/PlutoTV) |
| Cineverse (RetroCrush and Midnight Pulp) | Dev, catalog preview | Both catalogs show title artwork and details. Browsing uses the public free shelves and checks individual titles for guest availability. Playback in CloudStream is unavailable. Both publishers' watch pages use session-aware requests, and an anonymous stream or Widevine license is still unverified. [Catalog and playback checks](https://github.com/Xellarant/AniMatinee/pull/18) |
| RetroCrush distribution | Open question before Phase 3 | Check where the free, ad-supported linear channel appears in both Roku apps and whether both brands still have distinct, anonymously playable **on-demand** catalogs. Reports of a FAST channel moving between menus are insufficient to determine provider count. Register one provider if the catalogs have consolidated, or two in the same module if separate catalogs share a backend. [Roku channel report](https://www.reddit.com/r/retrocrush/comments/1uhym9d/how_to_keep_watching_the_retrocrush_channel_for/) |
| Tubi | Planned · Phase 4 | Measure guest token lifetime first and test segment requests across expiry. A token lasting hours may cover an entire title. If expiry interrupts playback, use a segment-rewriting relay for the tokenized CDN paths and test continuation at the same position on Google TV. Stop on required device attestation. The reference implementations call this mode *video via phone*. [M6+](https://github.com/aslafy-z/cloudstream-plugins/tree/main/plugins/M6Plus) · [france.tv](https://github.com/aslafy-z/cloudstream-plugins/tree/main/plugins/FranceTV) |
| Miruro | Feasibility check before Phase 5 | Check ordinary anonymous access from the home catalog through playback. Record HTTP status, required header and cookie names (including any clearance cookie), and the first blocked step. Stop if the catalog or player requires an access challenge or a headless browser. For a publicly accessible integration, prefer Kotlin/JVM. QuickJS is an optional fallback. [Reference project](https://github.com/walterwhite-69/Miruro-API) |

AniWave treats shelves as categories rather than domains. The provider merges the `.cx`, `.bz`, `.si` and `.stream` catalogs, keeps canonical bookmark routes, and uses exact title, format, year and episode matching when it crosses between catalogs. `.stream` is preferred for native playback when its server list is available; `.cx` playback remains available as a fallback. Subbed, dubbed and unfiltered bookmarks retain their requested audio edition, and a source that is temporarily unavailable no longer hides usable results from another catalog. See the [domain investigation and verification limits](docs/aniwave-domain-checks.md).

Playback resolves the normal protobuf API and reads the public HLS/subtitle configuration from supported `strm.cx` frames. Video and captions retain the frame's Origin and Referer headers, fixing CDN 403 responses. The `.stream` resolver covers direct MP4, HLS, fallback links, BYFMS/Byse aliases and returned subtitle URLs; emitted URLs must use HTTPS on port 443 and cannot contain embedded credentials or fragments. One Piece episode-one playback was verified in a browser, with a five-second native decode and a live provider test from an AniWaves.stream bookmark through its verified catalog match. Google TV playback needs a retest. See the [domain investigation and verification limits](docs/aniwave-domain-checks.md).

Dev v192 was published from `901e67b` after [Actions run #192](https://github.com/Xellarant/AniMatinee/actions/runs/50889387861) passed. Refresh **anmdev** and install the latest AniWave version to test the current features. The [hybrid maintenance trial](docs/maintenance/2026-12-22-hybrid-cloud-trial.md) passed all 16 live checks by running AniList-dependent checks on GitHub Actions. Daily maintenance now runs at **6 a.m. Los Angeles time** in the existing attached cloud chat, preserving the **four-hour soft budget**. Scheduled provisioning and a fresh Actions handoff passed before cutover; the local job is paused. See the [cloud maintenance runbook](docs/cloud-maintenance.md). The earlier v169 playback checks remain documented as historical evidence.

AniWave title pages show audience scores and age classifications when available. Main characters are paired with their credited voice actors. Dubbed entries use English voices, subbed entries use Japanese voices, and unfiltered titles prefer Japanese voices with English as a fallback. The provider uses AniWave and AniList metadata, with MyAnimeList as a fallback for classifications, scores and Japanese credits. Classifications follow the source rating system.

**Find an exact anime on Google TV with [AniWave Dev v230](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v230).** Refresh **anmdev** and install the latest AniWave version. Exact search is available from v230 onward. In AniWave search, type `al 1535` for *Death Note* or `al 170942` for *Blue Box*. You can also paste an AniList anime link such as `https://anilist.co/anime/1535/Death-Note/`. AniWave checks the ID against its own catalog, so this works when autocomplete is rate-limited as long as title details are available. Searching for a number alone (for example, `86`) still searches by title.

Paste an AniWave.cx, AniWave.bz, legacy AniWave.si or AniWaves.stream title or episode URL into the AniWave provider's search to open its matching title. Dub/sub choices saved in the URL are preserved. Home, catalog and player requests use `.bz` first and try `.cx` once on DNS, connection or timeout failures. The player repeats its watch-page preflight on the selected origin; TLS and HTTP failures do not trigger a mirror retry. Saved catalog identities remain canonical `.cx` URLs.

If AniWave's title-information endpoint returns 404, the provider can recover the exact title and aired episode records from AniList. Recovered listings are labeled, retain the requested dub/sub choice and never create episodes from a summary count. Playback still checks the site's current sources. A missing title record and a missing video source now have distinct explanations. See [catalog recovery and Ghost Meets Gal checks](docs/aniwave-domain-checks.md#missing-title-catalog-data).

[Dev v274](https://github.com/Xellarant/AniMatinee/releases/tag/AniWave-v274) honors explicit episode audio availability and retains catalog recovery. The English Dubbed shelf excludes titles reporting zero dubbed episodes, including Ghost Meets Gal; partially dubbed titles and unknown counts remain. Ghost episode 1 is also omitted from the dub edition, and old dub bookmarks explain the missing audio before fetching player frames. Refresh **anmdev**, update AniWave and refresh the home shelves to test. All 16 live checks passed, preserving the original 14-case gate and both availability guards. See [verification and Google TV test steps](docs/maintenance/2026-12-29-audio-availability.md#english-dubbed-shelf-follow-up).

Audio-specific `.stream` bookmarks (`#sub` or `#dub`) retain their verified AniWave catalog route. Unfiltered `.stream` titles retain independent native playback. This keeps an available native player from overriding an explicitly requested audio edition.

Unknown-count dub verification is implemented in [PR #33](https://github.com/Xellarant/AniMatinee/pull/33), pending successful live verification. It holds unknown titles off English Dubbed until background checks confirm a dubbed episode, then makes them available on refresh without awaiting those checks during home loading. This follow-up is not yet published; current AniWave verification responses block live acceptance. See [implementation and test evidence](docs/maintenance/2027-01-01-unknown-dub-verification.md).

Search by genre with `genre:<name>`, such as `genre:Action` or `genre:Slice of Life`. The query is normalized to AniWave's genre archive slug, so genres outside the home shelves can also be searched.

**Ecchi** and **Erotica** are restored as separate home shelves using the original AniWave.si genre archives. They retain their original genre definitions and pagination. Missing title descriptions use the exact AniList catalog ID; short sequel notes can include clearly labeled background from an explicitly linked prequel. Existing complete descriptions are preserved. The metadata client follows the site's direct AniList fallback when its proxy is rate limited or unavailable. See [description and shelf verification](docs/aniwave-domain-checks.md#title-descriptions-and-restored-genre-shelves).

On Google TV with CloudStream 4.9.1, open the controls during playback and choose **Source → Subtitles → English → Apply** when the stream offers English captions. **Load from Internet** in the same menu can search for additional subtitles when an online subtitle provider is active. For streams with multiple audio tracks, choose **Tracks → Audio tracks**.

## Developing a plugin

Build plugin modules with Java 17, Gradle 8.12 (wrapper), and Android SDK 35. The API baseline is **CloudStream 4.8.0**, pinned to commit `3796406e636356f556c16e04e1da4e37d6a19038`. The 4.8.0 release publishes only the APK. The first build with a module prepares a compile-only API JAR from that upstream revision and also requires Android SDK 36 for that step. The CloudStream Gradle plugin is pinned to `32895aedb6366f5075cb99bbd2e6ce0a7cac325d`. [API source revision](https://github.com/recloudstream/cloudstream/tree/3796406e636356f556c16e04e1da4e37d6a19038) · [Gradle plugin revision](https://github.com/recloudstream/gradle/tree/32895aedb6366f5075cb99bbd2e6ce0a7cac325d)

With a module present, run the following from the checkout using `gradlew.bat` on Windows or `./gradlew` on macOS and Linux.

```sh
./gradlew testDebugUnitTest make makePluginsJson
```

AniWave's opt-in live playback matrix checks `.stream` bookmarks, the `.bz` URL alias, sub/dub selection, a later episode and a separate classic/season. It reads HLS playlists, small prefixes of first/later video segments, and published captions. It does not establish device decoding, seeking, resume or subtitle rendering. Run it with `ANIMATINEE_PLAYBACK_LIVE=1` and `./gradlew -PaniMatineeModules=AniWave :AniWave:testDebugUnitTest --tests org.animatinee.aniwave.AniWaveLivePlaybackTest --no-daemon --rerun`; on PowerShell, use `$env:ANIMATINEE_PLAYBACK_LIVE='1'` and `./gradlew.bat`. The separate **AniWave live playback** workflow schedules the same matrix daily and supports manual dispatch from the default branch or a feature branch. Ordinary build CI keeps it disabled. See [live cases and diagnostic limits](docs/aniwave-domain-checks.md#expanded-live-checks-and-failure-diagnostics).

Each provider PR adds one module under `plugins/<Module>/`. Cineverse can register both brands from one module if the Phase 3 checks support it. Match the module’s `tvTypes` and `language` to the registered providers’ `supportedTypes` and `lang`. Use the service’s available region and the user’s language preference for requests. Each PR records the live `curl` evidence for its catalog, search, details, and playback responses, with token and cookie values removed. Stop and report a block or a headless-browser requirement before writing a parser.

[Established-feature contracts](docs/feature-regressions.md) protect the registered providers, existing home categories and content types independently of production configuration. AniWave also has fixture-based journeys covering shelf routing/pagination, plots, episode previews, dub playback, caption headers and classics during outages. CI runs these regressions for test-only changes as well as runtime changes. Additions remain allowed; intentional removals or renames should explicitly update the contract and explain the product change.

`python scripts/check_references.py` checks tracked Markdown files for missing local targets, broken heading/HTML anchors, undefined reference labels and invalid source-line ranges. It runs in build CI without network access. See [reference-check coverage and limits](docs/reference-checks.md).

Test on Google TV using a D-pad and record the CloudStream version, device and results. Cover repository installation and category placement, home, search, episode selection, playback and a user-visible error for unavailable content. The nightly health check runs `getMainPage` for merged providers and reports failures through GitHub issues. [Health monitoring reference](https://github.com/admknight/CloudstreamExtensions)

## Releases and promotion

Enable GitHub Actions and Issues on the fork. Actions builds the catalogs, and the nightly workflow uses Issues to report provider failures.

**Build and publish Dev** uses its GitHub Actions run number as the integer version for each affected plugin. Each `<Module>-v<version>` release carries the `.cs3`, build metadata, a signed SHA-256 checksum list and the public signing certificate. Versioned copies on `builds` back the public catalogs. Pull request runs exercise packaging and promotion with a temporary signing key and a CI-only module. The public indexes exclude that module.

Set the following repository Actions secrets and variable before the first provider release. Keep the private keystore outside the checkout.

| GitHub setting | Value |
| --- | --- |
| Secret `PLUGIN_KEYSTORE_B64` | Base64-encoded PKCS#12 keystore containing the RSA signing key |
| Secret `PLUGIN_KEYSTORE_PASSWORD` | Keystore and private key password |
| Secret `PLUGIN_KEY_ALIAS` | Alias of the signing key |
| Variable `PLUGIN_SIGNING_CERT_SHA256` | SHA-256 of the public certificate in DER format, in lowercase hex |

Run **Actions → Promote to Stable** from the default branch. `all-latest` selects all current Dev builds. `one-plugin` selects one module's latest Dev build, or the specified release for that module. Promotion verifies the signed checksums and updates the Stable index to serve those same bytes.

## License and credits

AniMatinee is distributed under the GNU General Public License, version 3 or any later version (`GPL-3.0-or-later`). The Gradle wrapper is distributed under Apache-2.0. Include the original author, source revision and license in each ported source file. [Project license](LICENSE) · [Gradle wrapper license](LICENSES/Apache-2.0.txt) · [PlutoTV upstream license](https://github.com/Bnyro/GermanProviders#license)

AniMatinee uses the official [plugin template](https://github.com/recloudstream/TestPlugins) and the release design from [aslafy-z/cloudstream-plugins](https://github.com/aslafy-z/cloudstream-plugins). This independent project has no affiliation with CloudStream or the streaming services. The services host the media and determine which titles are available in each region.
