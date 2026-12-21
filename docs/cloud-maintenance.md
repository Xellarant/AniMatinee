# AniMatinee cloud maintenance setup and trial

This is the setup and acceptance checklist for moving the existing local maintenance job to Codex Cloud. It does not provision an environment or change a schedule by itself. Leave the local job enabled until a trial in the published cloud environment passes and the replacement schedule is verified.

## Environment setup prompt

Prepare and publish a private, reusable Codex Cloud environment named **AniMatinee maintenance** for `https://github.com/Xellarant/AniMatinee`, starting from the latest `master`. Inspect the repository instructions and existing checkout before making changes.

Match [the build workflow](../.github/workflows/build.yml): Java 17, Python 3.10 or later, Git, curl, unzip, Android command-line tools, platform-tools, platforms 35/36 and build-tools 35.0.0/36.0.0. Use the checked-in Gradle wrapper. Configure a user-writable Android SDK and the normal SDK environment variables. Do not copy this workstation's Windows trust-store options or local files into Linux.

Enable the package and service access required by the repository's documented build and public live checks. Test requests with the cloud environment's normal proxy, DNS and TLS verification. Record service hostnames that require configuration; do not assume local or GitHub-runner reachability proves cloud reachability. Use the configured GitHub connection for the repository and verify branch push and Actions dispatch/read access. Keep production signing keys in GitHub Actions; environment setup does not need them.

The existing [Pluto VOD probe](../scripts/Test-PlutoVod.ps1) explicitly invokes `curl.exe`. Before using it on Linux, provide PowerShell and make curl executable selection portable, or implement and test an equivalent bounded probe. A successful Windows run is not evidence that this probe runs in Linux. The probe must retain its redacted reporting and avoid requesting encryption keys or media segments.

Publish the prepared environment, then run the following trial in a **new task using that published environment**. A saved configuration or a setup-chat test alone is insufficient. Record the selected environment/configuration identity and actual execution location.

## Start a fresh trial from the CLI

Codex CLI 0.175.0 supports fresh published cloud tasks through `codex exec --cloud --env <saved-environment-id>`. The installed 0.155.0 CLI's legacy `codex cloud exec` command did not list this environment. See [the supported non-interactive Cloud launch change](https://github.com/openai/codex/pull/65586). Check the installed CLI's help before choosing flags; a verified isolated official binary can avoid changing the existing installation.

Run from the repository with the existing ChatGPT sign-in and pass the saved environment selector, not the setup computer's runtime ID:

```sh
codex exec --cloud --env '<saved-environment-id>' 'Run the complete acceptance trial in docs/cloud-maintenance.md from origin/codex/cloud-maintenance-setup. Preserve the four-hour soft budget. Migrate the daily job only after a passing trial and verified environment binding.'
```

Verify the new task's actual source/latest published configuration before its tests. If a client stream disconnects, inspect the existing cloud task and continue that task as needed; do not start a duplicate trial. The [December 21 trial report](maintenance/2026-12-21-cloud-trial.md) records successful restoration, the remaining catalog failure and the decision to leave the local job active.

## Trial acceptance

Plan the trial around a four-hour soft budget from its start. Reserve about 30 minutes for verification, reporting and cleanup. Consider the remaining budget before planning and implementation commands. If the budget is exceeded, finish or safely wrap up ongoing work as soon as reasonably possible; do not forcibly kill the task at four hours.

1. Fetch the latest source, preserve unrelated changes and read repository instructions. Verify the documented Java, Python and Android SDK versions. Run the Python tooling suite and local documentation-reference checker.
2. Build/test/package all three provider modules using the documented Gradle commands. Verify normal dependency access and TLS. Exercise the established-feature contracts; do not remove existing providers, shelves or functionality to make checks pass.
3. Run opt-in home probes for AniWave, Cineverse and PlutoTV without issue reconciliation. Require titled home items from all four registered providers. Run Cineverse's public preview test. Save redacted reports inside the task workspace.
4. Run AniWave's five playback cases, catalog/title/shelf check and network comparison **on the cloud computer**, with the opt-in flags from [the live workflow](../.github/workflows/aniwave-playback.yml). Inspect JUnit counts and skips. A GitHub Actions run is supplementary evidence and does not substitute for the cloud trial.
5. Run the portable Pluto public catalog/playlist probe. Record the actual region and distinguish endpoint/manifest availability from device decoding. Never turn a network failure or skipped live test into a pass.
6. Check documentation links, install descriptors and current package metadata/URLs. Demonstrate branch push and GitHub Actions access with a justified setup change, then verify its CI. Do not promote Stable.
7. Report pass/fail for each requirement, unresolved restrictions, elapsed time and the environment identity. Stop unnecessary task processes and remove disposable intermediates while retaining evidence needed for review. Leave any incomplete setup change reviewable and clearly labeled.

Google TV rendering, decoding, remote-control behavior and ADB checks remain local. Independent AniWaves.stream player work remains outside this migration. An unresolved required check means the migration has not passed.

## Schedule cutover after a passing trial

Use the verified published environment for the replacement job. Preserve **06:00 daily in America/Los_Angeles**, including daylight-saving changes. Preserve the existing model and notification preferences when available. Verify the selected environment, next run and saved prompt; do not infer execution location from the task title. Only then disable the local job, ID `fc94622c-ac4d-49cd-81c7-1e36381de249`, and verify it is inactive. If replacement verification fails, keep the local job active and avoid leaving an unverified duplicate enabled.

Use this durable daily prompt, adding any existing task instructions that are not already captured:

> Maintain Xellarant/AniMatinee from its latest default branch in the selected published AniMatinee cloud environment. At the start, plan all work around a four-hour soft budget, reserving about 30 minutes for verification, integration, cleanup and reporting. Consider remaining time before planning and implementation commands. Do not forcibly terminate at four hours; if it is exceeded, wrap up as soon as reasonably possible. Check for newly broken links and references in documentation, installation/package metadata and relevant public provider paths, and fix confirmed defects when feasible. Complete one bounded feature, improvement or regression guard that fits the budget. Preserve established providers, categories and functionality, and run checks appropriate to the changes. Distinguish local fixture, cloud live, GitHub Actions and device evidence. Keep diagnostics redacted. Keep production release signing in GitHub Actions and do not promote Stable. Independent AniWaves.stream player work is tabled. Integrate completed work within existing authorization, verify CI/publication as applicable, clean up disposable files and unnecessary processes, and report changes, verification, unexpected difficulties and remaining device-only checks. If cloud configuration or required service access is unavailable, report the specific blocker rather than silently skipping checks or claiming success.
