# Homebrew Cask for Nightjar

This folder holds the template (`Casks/nightjar.rb.in`) for publishing Nightjar to a self-hosted Homebrew tap (`RamazanKara/homebrew-tap`).

## Generating `Casks/nightjar.rb`

From the `client/` root (or the `RamazanKara/nightjar` repository root):

```sh
python3 scripts/gen_homebrew_cask.py \
  --version 7.2.0 \
  --sha256sums path/to/SHA256SUMS-7.2.0.txt \
  --out path/to/homebrew-tap/Casks/nightjar.rb
```

You can also pass `--arm64-zip` / `--x86_64-zip` (hashes computed directly from the ZIP archives) or explicit `--sha256-arm64` / `--sha256-x86_64` digests. The release workflow (`release.yml`) automatically generates `Casks/nightjar.rb`, uploads it as a `homebrew-cask` workflow artifact whenever both macOS builds succeed, and pushes it to `RamazanKara/homebrew-tap` on stable releases when the `HOMEBREW_TAP_TOKEN` repository secret (a fine-grained PAT with `Contents: Read and write` on `RamazanKara/homebrew-tap`) is configured.

## Installing from `RamazanKara/homebrew-tap`

macOS users can install and update Nightjar with:

```sh
brew tap ramazankara/tap
brew install --cask --no-quarantine ramazankara/tap/nightjar
brew upgrade --cask --no-quarantine nightjar
```

## Signing and official `homebrew-cask`

Nightjar's macOS release builds currently use an ad-hoc signature and are not notarized with an Apple Developer ID certificate. Because macOS Gatekeeper blocks quarantined unsigned/ad-hoc apps, users installing from a self-hosted tap need `--no-quarantine` (or `xattr -dr com.apple.quarantine /Applications/Nightjar.app`). Official `homebrew-cask` requires Apple Developer ID signing and notarization (at least for Apple Silicon); once Nightjar ships notarized macOS builds, the same cask definition without the quarantine caveat can be submitted upstream.
