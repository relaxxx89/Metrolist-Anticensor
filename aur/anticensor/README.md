# metrolist-anticensor-bin

`aur-publish.yml` builds and publishes `metrolist-anticensor-bin` on its own: it builds the Linux AppImage, renders `PKGBUILD.in`, verifies `.SRCINFO` with `makepkg --printsrcinfo` in `archlinux:base-devel` and pushes `PKGBUILD` and `.SRCINFO` to the AUR `master` branch. `anticensor-release.yml` only dispatches this workflow after its `sync`, `build` and `arch` jobs succeed. The `arch` job in `anticensor-release.yml` renders the same `PKGBUILD.in` with the versioned release tag and builds the package from the AppImage artifact. The upstream `aur/PKGBUILD` is for `metrolist-git`, not this package.

## Storage and triggers

The AppImage assets live in the prerelease tag `aur`, created and updated by `aur-publish.yml`. The tag is storage only: published assets are never overwritten or deleted, so every AUR revision keeps downloading the exact file its checksum names. Each asset is named `Metrolist-Anticensor-linux-x64-<appVersion>-<pkgrel>.AppImage`.

`aur-publish.yml` runs on `workflow_dispatch`, on pushes to `main` that touch the build inputs listed in its `paths` filter (desktop app, shared modules, Gradle configuration, AppImage/FFmpeg/icon scripts, Flatpak metainfo, used composite actions, `aur/anticensor/PKGBUILD.in` and the workflow itself), and when the `trigger-aur` job in `anticensor-release.yml` dispatches it after `sync`, `build` and `arch` succeed. `trigger-aur` does not wait for `publish`, so an Android, iOS or Windows failure does not block the AUR release. The workflow is serialized by the `aur-metrolist-anticensor-bin` concurrency group.

Unless `dry_run` is enabled, the `resolve` job refuses to continue outside `relaxxx89/Metrolist-Anticensor` on `refs/heads/main`; a dry run is allowed on any branch or fork. The push trigger is limited to `main`, so a push in a fork fails this guard and does not publish.

The version comes from `gradle.properties` (`appVersion`), not from `PKGBUILD.in`, and `PKGBUILD.in` keeps placeholders for version, `pkgrel`, repository, checksum and release tag. `pkgrel` comes from the current AUR `PKGBUILD`: the same `pkgver` increments `pkgrel`, while a new `pkgver` starts at `1`. The resolve job also increments `pkgrel` until the AppImage name is unused in the `aur` release, so a failed build or an interrupted AUR push cannot overwrite an existing asset.

## Enable publication

1. Review the [AUR submission guidelines](https://wiki.archlinux.org/title/AUR_submission_guidelines), check package ownership and review the recipe. Register a **dedicated** SSH public key on the maintainer's [AUR account](https://aur.archlinux.org/). GitHub and AUR have separate SSH keys. AUR keys grant access to the account, not just this package.
2. In `relaxxx89/Metrolist-Anticensor`, set the GitHub Actions secret `AUR_SSH_PRIVATE_KEY` to the corresponding unencrypted OpenSSH private key. Use input redirection to avoid printing it:

   ```sh
   gh secret set AUR_SSH_PRIVATE_KEY -R relaxxx89/Metrolist-Anticensor < /path/to/dedicated/private-key
   ```

3. Run **Publish AUR package** on `main`, push a matching change to `main`, or let `trigger-aur` dispatch it after a successful `anticensor-release.yml` `sync`, `build` and `arch`. An empty secret logs a warning and skips the AUR push after the AppImage has been stored in the `aur` release. The publish job clones the AUR repository over SSH, refuses to publish an equal or older version unless the checksum already matches, and pushes `PKGBUILD` and `.SRCINFO` to `master` without force. A rejected non-fast-forward push is retried once after fetching `master` and re-checking the version.

## Dry run

Dispatch **Publish AUR package** with `dry_run` enabled to build the AppImage, store its checksum in the job summary, render `PKGBUILD`, check `.SRCINFO` and print the diff against the current AUR recipe. A dry run bypasses the repository and branch guard, does not upload the AppImage, does not require `AUR_SSH_PRIVATE_KEY` and does not push to AUR.

```sh
gh workflow run aur-publish.yml -R relaxxx89/Metrolist-Anticensor --ref main -f dry_run=true
```

## Rollback and key handling

Roll back by reverting the recipe in a new AUR commit with a higher `pkgrel`; never force-push or delete old `aur` release assets while older AUR revisions reference them. Never edit the version in `PKGBUILD.in`: it comes from `gradle.properties` `appVersion`, and `pkgrel` is resolved from the current AUR `PKGBUILD` and stored `aur` assets.

Monitor failed runs. If the AppImage was uploaded but the AUR push failed, re-run the workflow: the next resolve recomputes `pkgrel` from the current AUR `PKGBUILD` and skips asset names already present in the `aur` release. Never bypass checksum validation. Check dependencies and licensing on upstream changes and revoke the AUR key if the automation is retired.
