# Upstream sync

The fork tracks [MetrolistGroup/Metrolist](https://github.com/MetrolistGroup/Metrolist). Upstream releases are no longer merged directly into `main` by the release workflow. [upstream-sync.yml](../.github/workflows/upstream-sync.yml) prepares a branch and pull request every six hours (or on manual dispatch with an optional `tag` input).

`anticensor-release.yml` checks whether the latest upstream tag is already an ancestor of `main`. When it is not, it logs that the sync PR or branch is pending and builds from the current fork base instead of modifying `main`.

## SYNC_TOKEN secret

The default `GITHUB_TOKEN` cannot open the sync pull request in this repository. Add a repository secret named `SYNC_TOKEN` with a fine-grained personal access token scoped to this repository and these permissions:

- Contents: read and write
- Pull requests: read and write

With `SYNC_TOKEN`, a clean sync pushes `chore/sync-upstream-<tag>` and opens the PR automatically. Without it, the branch is still pushed and the workflow summary contains a compare link and a `gh pr create` command for opening the PR manually.

If the merge conflicts, the workflow writes the conflicted file list to the run summary, aborts the merge, leaves `main` and remote branches untouched, and fails the run.

## Resolve a sync branch or conflict

When a sync PR appears, or the workflow fails on a conflict:

```bash
git fetch origin main
# Add the upstream remote once if needed:
# git remote add upstream https://github.com/MetrolistGroup/Metrolist.git
git fetch upstream "refs/tags/<tag>:refs/tags/upstream-<tag>"

# Conflicted runs push nothing, so create the branch from origin/main.
# For an existing pushed sync PR branch, use:
#   git fetch origin "refs/heads/chore/sync-upstream-<tag>:refs/remotes/origin/chore/sync-upstream-<tag>"
#   git switch --track "origin/chore/sync-upstream-<tag>"
git switch --create "chore/sync-upstream-<tag>" origin/main
git merge --no-edit -m "chore(sync): merge upstream <tag>" "refs/tags/upstream-<tag>"
```

Resolve conflicts by preserving both upstream behavior and the fork features below. Do not accept one side wholesale. Validate the merge, commit the resolution, push the sync branch, and update or open the PR into `main`.

If an AI agent resolves the conflicts, the PR body must contain a visible line naming every model used, for example `AI usage: <model and version>`. Tool names alone are not a disclosure. Keep `AI usage: No AI was used.` only when no AI authored or modified the code.

## Invariants checklist

Preserve all of these on every sync:

- `shared/src/commonMain/kotlin/com/metrolist/shared/settings/Settings.kt`: `nonPortableKeys` is the union of fork keys (`DesktopProxy*`, uncensor keys, and the existing entries) with upstream additions (`AudioOutputDeviceKey`, `AudioOutputDeviceNameKey`, and newer upstream keys). Keep `audioNormalization` defaulting to `true`, keep the uncensor preferences, and keep `backupCredentialKeys`/`backupExcludedKeys` derived from it.
- `androidApp/src/main/kotlin/com/metrolist/android/playback/MusicService.kt`: keep the fork uncensor routing (`uncensorAllowed`, uncensored stream selection and A/B switching) alongside upstream offline and session cache paths.
- `androidApp/src/main/kotlin/com/metrolist/android/playback/ExoPlaybackPlayer.kt`: every `OkHttpDataSource.Factory` (including direct, range, podcast and fallback paths) stays wrapped by `OfflineModeDataSourceFactory`; keep the other media data-source wrappers on that path.
- `shared/src/jvmSharedMain/kotlin/com/metrolist/shared/network/SharedHttp.kt`: keep the fork environment proxy support (`proxySelectorForEnv`, `EnvProxyAuthenticator`, `systemProxyAuthenticator`) and upstream `refuseInOfflineMode()` plus the offline call tracker/cancellation hooks.
- `shared/src/desktopMain/kotlin/com/metrolist/shared/playback/VideoPlayer.kt`: keep `applyEnvProxyOptions` (environment proxy) and upstream `ensureAllowedByOfflineMode` (offline allowlist). Keep Android `VideoPlayer` on `OfflineModeDataSourceFactory`.
- `shared/src/commonMain/kotlin/meow/nyx/spotlib/` and `shared/src/commonMain/kotlin/com/metrolist/shared/api/artwork/DirectCanvasProvider.kt`: keep the fork `commonMain` migration and merge upstream fixes into those files. Do not resurrect the old `jvmSharedMain` copies or add platform duplicates.
- `shared/src/commonMain/kotlin/com/metrolist/shared/ui/settings/SettingsRegistrySchema.kt`: keep `SettingsPageId.UNCENSOR`, its registry entry in `MetrolistSettingsRegistry.kt`, root-page entry, search text and status subtitle wiring.
- Purple duotone hooks: keep `PurpleDuotone.kt`, the `purpleGradeEnabled` setting/UI, and `purpleDuotoneFilterIfChopped()` hooks in artwork and backgrounds (`CrossfadeArtwork.kt`, `FullscreenArtworkBleed.kt`, `PlayerArtworkBackground.kt`, `QueueScreen.kt`) while merging upstream artwork changes.
- Lyrics motion: keep the fork `withLyricsMotion` wrapping in the lyrics composables and `LyricsAnimationFrames.kt` without the upstream 16 ms `PacedLyricsFrameClock`/`LYRICS_FRAME_INTERVAL_MS` pacing.
- Strings and generated files: add only English keys to `shared/src/commonMain/composeResources/values/strings.xml`. Never hand-edit locale catalogs (`values-*/strings.xml`, Crowdin owns them) or generated files (`MetrolistIcons*.kt`, `AiCuratedModels.kt`, `shared/schemas/com.metrolist.shared.db.MusicDatabase/*.json`); regenerate them with their scripts/Gradle tasks when upstream changes require it.
- `gradle.properties` `appVersion` must equal the upstream release tag without its leading `v`.

## Verify

Run the repository checks from [checks.md](checks.md) and the CI script list in [ci.yml](../.github/workflows/ci.yml):

```bash
git diff --check
git grep -nE '^(<<<<<<<|>>>>>>>) ' -- . || true

node --test .github/scripts/*.test.cjs
python3 scripts/ffmpeg/build.py check
bash -n scripts/build_ios.sh
python3 scripts/check_compose_resource_escapes.py
python3 scripts/test_compose_resource_escapes.py
python3 scripts/check_translation_mechanics.py
python3 scripts/check_released_schemas.py
python3 scripts/test_translation_mechanics.py
python3 scripts/test_hooks.py
python3 scripts/test_build_ios.py
python3 scripts/test_metromem.py
python3 -m unittest discover -s .github/tests
python3 -m unittest discover -s scripts/desktop-native-image -p test_native_pipeline.py
python3 scripts/test_build_appimage.py
python3 scripts/test_linux_appimage_apprun.py
python3 scripts/test_distribution.py
python3 scripts/test_generate_altstore_source.py
python3 scripts/test_update_ai_models.py
python3 .github/actions/upload-desktop-sentry/test_verify_metadata.py
```

Run the affected Gradle checks:

```bash
# Android
./gradlew :androidApp:assembleStandardDebug :androidApp:lintStandardDebug :androidApp:testStandardDebugUnitTest :shared:testAndroidHostTest :androidApp:ktlintCheck

# Desktop and shared
./gradlew :desktopApp:build :shared:desktopTest :shared:ktlintCheck :listenTogetherProto:ktlintCheck

# iOS, on macOS with Xcode
./gradlew :shared:iosSimulatorArm64Test
```

Alternatively, dispatch [ci.yml](../.github/workflows/ci.yml) on the sync branch (`gh workflow run ci.yml --ref chore/sync-upstream-<tag>`) to run all selected platform jobs, including the macOS iOS job.

Verify `appVersion` matches the tag before releasing:

```bash
sed -n 's/^appVersion=//p' gradle.properties | head -n 1
```

## Merge and rollback

Merge the sync PR with a merge commit only. Never squash, rebase or force-push `main`; upstream ancestry is what lets the workflows detect synced releases.

To roll back a bad sync merge, revert the merge commit with the mainline flag and push/merge the revert normally:

```bash
git switch main
git pull --ff-only origin main
git revert -m 1 <merge-commit-sha>
```

After the merge reaches `main`, `Anticensor Release` runs on the push; dispatch it manually if the release build needs to be restarted.
