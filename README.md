# AniMatinee

AniMatinee is an unofficial CloudStream extension repository for free, ad-supported anime. Each plugin has its own version and release. Stable and Dev start with empty catalogs. The first planned plugin is PlutoTV on demand.

## Install

In CloudStream on Android or Android TV, open **Settings → Extensions → Add repository**. Enter the URL for the channel you want. The repository descriptors also declare the shortcodes below. Use a direct URL until its shortcode redirect has been activated and tested in CloudStream.

| Channel | Shortcode | Repository URL |
| --- | --- | --- |
| Stable · manually promoted releases | `anm` | [Stable repo.json](https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/repo.json) |
| Dev · successful builds from the default branch | `anmdev` | [Dev repo.json](https://raw.githubusercontent.com/Xellarant/AniMatinee/builds/dev/repo.json) |

The URLs become available on the first successful publication. Both channels are for use with the [official CloudStream app](https://github.com/recloudstream/cloudstream). See the [CloudStream Wiki](https://cloudstream.miraheze.org/wiki/Main_Page) for setup help.

## Plugin status

| Plugin | Release status | What needs verification |
| --- | --- | --- |
| PlutoTV | Planned · Phase 2 | The US anime VOD selection can be thin, varies by region and rotates, so saved titles may disappear. The upstream port embeds `/gsa/` in title URLs, meaning one route change could invalidate every saved link. Check a film and a series episode against the live US catalog, retain stable IDs, and identify clear HLS. Document and skip unsupported encrypted variants. [Upstream PlutoTV module](https://github.com/Bnyro/GermanProviders/tree/master/PlutoTV) |
| Cineverse · RetroCrush and Midnight Pulp | Planned · Phase 3 | Verify anonymous VOD and the catalog API on each brand, then inspect the manifest for DRM. Clear HLS takes the shorter playback path. Budget separately for Widevine integration and device testing. Proceed with Widevine only if a genuine device challenge receives a usable license with **no cookie or authorization header**. A session or token requirement ends the spike. Keep mature titles and report the media types each catalog actually serves. |
| RetroCrush distribution | Open question before Phase 3 | Check where the free, ad-supported linear channel appears in both Roku apps and whether both brands still have distinct, anonymously playable **on-demand** catalogs. Reports of a FAST channel moving between menus are insufficient to determine provider count. Register one provider if the catalogs have consolidated, or two in the same module if separate catalogs share a backend. [Roku channel report](https://www.reddit.com/r/retrocrush/comments/1uhym9d/how_to_keep_watching_the_retrocrush_channel_for/) |
| Tubi | Planned · Phase 4 | Measure guest token lifetime first and test segment requests across expiry. A token lasting hours may cover an entire title. If expiry interrupts playback, use a segment-rewriting relay for the tokenized CDN paths and test continuation at the same position on phone and TV. Stop on required device attestation. The reference implementations call this mode *video via phone*. [M6+](https://github.com/aslafy-z/cloudstream-plugins/tree/main/plugins/M6Plus) · [france.tv](https://github.com/aslafy-z/cloudstream-plugins/tree/main/plugins/FranceTV) |
| Miruro | Feasibility check before Phase 5 | Check ordinary anonymous access from the home catalog through playback. Record HTTP status, required header and cookie names (including any clearance cookie), and the first blocked step. Stop if the catalog or player requires an access challenge or a headless browser. For a publicly accessible integration, prefer Kotlin/JVM. QuickJS is an optional fallback. [Reference project](https://github.com/walterwhite-69/Miruro-API) |

## Developing a plugin

Build plugin modules with Java 17, Gradle 8.12 (wrapper), and Android SDK 35. The API baseline is **CloudStream 4.8.0**, pinned to commit `3796406e636356f556c16e04e1da4e37d6a19038`. The 4.8.0 release publishes only the APK. The first build with a module prepares a compile-only API JAR from that upstream revision and also requires Android SDK 36 for that step. The CloudStream Gradle plugin is pinned to `32895aedb6366f5075cb99bbd2e6ce0a7cac325d`. [API source revision](https://github.com/recloudstream/cloudstream/tree/3796406e636356f556c16e04e1da4e37d6a19038) · [Gradle plugin revision](https://github.com/recloudstream/gradle/tree/32895aedb6366f5075cb99bbd2e6ce0a7cac325d)

With a module present, run the following from the checkout using `gradlew.bat` on Windows or `./gradlew` on macOS and Linux.

```sh
./gradlew testDebugUnitTest make makePluginsJson
```

Each provider PR adds one module under `plugins/<Module>/`. Cineverse can register both brands from one module if the Phase 3 checks support it. Match the module’s `tvTypes` and `language` to the registered providers’ `supportedTypes` and `lang`. Use the service’s available region and the user’s language preference for requests. Each PR records the live `curl` evidence for its catalog, search, details, and playback responses, with token and cookie values removed. Stop and report a block or a headless-browser requirement before writing a parser.

Record the CloudStream version, device and result for a phone and an Android TV using a D-pad. Cover repository installation and category placement, home, search, episode selection, playback and a user-visible error for unavailable content. The nightly health check runs `getMainPage` for merged providers and reports failures through GitHub issues. Playback and remote navigation still need device tests. [Health monitoring reference](https://github.com/admknight/CloudstreamExtensions)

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
