# metrolist-anticensor-bin

`anticensor-release.yml` renders `PKGBUILD.in` and builds the Arch package from the Linux AppImage. The separate `aur-recipe` artifact contains just the tested `PKGBUILD` and `makepkg --printsrcinfo` output. The upstream `aur/PKGBUILD` is for `metrolist-git`, not this package.

## Enable publication

1. Review the [AUR submission guidelines](https://wiki.archlinux.org/title/AUR_submission_guidelines), check package ownership and review the recipe. Register a **dedicated** SSH public key on the maintainer's [AUR account](https://aur.archlinux.org/). GitHub and AUR have separate SSH keys. AUR keys grant access to the account, not just this package.
2. In `relaxxx89/Metrolist-Anticensor`, set the GitHub Actions secret `AUR_SSH_PRIVATE_KEY` to the corresponding unencrypted OpenSSH private key. Use input redirection to avoid printing it:

   ```sh
   gh secret set AUR_SSH_PRIVATE_KEY -R relaxxx89/Metrolist-Anticensor < /path/to/dedicated/private-key
   ```

3. Run **Anticensor Release** on `main` or wait for the next build. An empty secret skips AUR publication. Only the AUR job uses the key; it compares the published GitHub AppImage digest to `.SRCINFO` before pushing `PKGBUILD` and `.SRCINFO` to `master` without force.

New upstream versions start at `pkgrel=1`. For the same `pkgver`, the next build increments the latest GitHub Arch revision. The AppImage's local cache name includes `pkgrel` so `makepkg` won't reuse an older download.

Monitor failed runs: the release URL is reused within a version, so a failed AUR push can cause a checksum mismatch. Fix the issue and re-run the failed job for the latest release while its artifact is available. Never bypass checksum validation. Check dependencies and licensing on upstream changes and revoke the key in AUR if the automation is retired.
