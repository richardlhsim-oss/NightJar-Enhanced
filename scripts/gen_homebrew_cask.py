#!/usr/bin/env python3
"""Generates Homebrew Casks/nightjar.rb from packaging/homebrew/Casks/nightjar.rb.in.

Usage (Universal .dmg, Nightjar 7.4+):
  gen_homebrew_cask.py --version 7.4.0 --sha256sums SHA256SUMS-7.4.0.txt --out Casks/nightjar.rb
  gen_homebrew_cask.py --version 7.4.0 --universal-dmg nightjar-desktop-7.4.0-macos-universal.dmg --out Casks/nightjar.rb
  gen_homebrew_cask.py --version 7.4.0 --sha256-universal <hex> --out Casks/nightjar.rb

Backwards-compatible legacy split-architecture ZIP usage (Nightjar <= 7.3):
  gen_homebrew_cask.py --version 7.2.0 --sha256sums SHA256SUMS-7.2.0.txt --out Casks/nightjar.rb
  gen_homebrew_cask.py --version 7.2.0 --arm64-zip ... --x86_64-zip ... --out Casks/nightjar.rb
  gen_homebrew_cask.py --version 7.2.0 --sha256-arm64 <hex> --sha256-x86_64 <hex> --out Casks/nightjar.rb
"""

from __future__ import annotations

import argparse
import hashlib
import re
from pathlib import Path

DEFAULT_TEMPLATE = Path(__file__).resolve().parent.parent / "packaging" / "homebrew" / "Casks" / "nightjar.rb.in"
HEX64 = re.compile(r"^[0-9a-f]{64}$")
VERSION_RE = re.compile(r"^[0-9]+(?:\.[0-9]+){1,3}(?:-[A-Za-z0-9._-]+)?$")

UNIVERSAL_BLOCK = (
    '  version "@VERSION@"\n'
    '  sha256 "@SHA256@"\n'
    '\n'
    '  url "https://github.com/RamazanKara/nightjar/releases/download/v#{version}/nightjar-desktop-#{version}-macos-universal.dmg"\n'
)
SPLIT_BLOCK = (
    '  arch arm: "arm64", intel: "x86_64"\n'
    '\n'
    '  version "@VERSION@"\n'
    '  sha256 arm:   "@SHA256_ARM64@",\n'
    '         intel: "@SHA256_X86_64@"\n'
    '\n'
    '  url "https://github.com/RamazanKara/nightjar/releases/download/v#{version}/nightjar-desktop-#{version}-macos-#{arch}.zip"\n'
)


def validate_version(version: str) -> str:
    if not VERSION_RE.match(version):
        raise ValueError(f"invalid release version: {version!r}")
    return version


def validate_sha256(digest: str, label: str) -> str:
    lowered = digest.strip().lower()
    if not HEX64.match(lowered):
        raise ValueError(f"{label} must be a 64-character hex SHA-256 digest: {digest!r}")
    return lowered


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _iter_sha256sums(path: Path) -> dict[str, str]:
    found: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped:
            continue
        parts = stripped.split(maxsplit=1)
        if len(parts) != 2:
            continue
        digest, name = parts[0], parts[1].lstrip("*").strip()
        basename = Path(name).name
        found[basename] = digest
    return found


def parse_sha256sums_universal(path: Path, version: str) -> str | None:
    """Extracts the universal macOS .dmg SHA-256 for `version` if present, else None."""
    entries = _iter_sha256sums(path)
    for candidate in (
        f"nightjar-desktop-{version}-macos-universal.dmg",
        f"Nightjar-{version}-macos-universal.dmg",
    ):
        if candidate in entries:
            return validate_sha256(entries[candidate], candidate)
    return None


def parse_sha256sums(path: Path, version: str) -> tuple[str, str]:
    """Extracts legacy (arm64_sha256, x86_64_sha256) for `version` from a SHA256SUMS file."""
    arm_name = f"nightjar-desktop-{version}-macos-arm64.zip"
    intel_name = f"nightjar-desktop-{version}-macos-x86_64.zip"
    entries = _iter_sha256sums(path)
    found: dict[str, str] = {}
    for name in (arm_name, intel_name):
        if name in entries:
            found[name] = validate_sha256(entries[name], name)
    missing = [name for name in (arm_name, intel_name) if name not in found]
    if missing:
        raise ValueError(f"{path} is missing SHA-256 entries for: {', '.join(missing)}")
    return found[arm_name], found[intel_name]


def render_cask(
    *,
    version: str,
    sha256_universal: str | None = None,
    sha256_arm64: str | None = None,
    sha256_x86_64: str | None = None,
    template_path: Path = DEFAULT_TEMPLATE,
) -> str:
    ver = validate_version(version)
    template = template_path.read_text(encoding="utf-8")

    if sha256_universal is not None:
        uni_sha = validate_sha256(sha256_universal, "sha256_universal")
        rendered = template.replace("@VERSION@", ver).replace("@SHA256@", uni_sha)
        for leftover in ("@VERSION@", "@SHA256@", "@SHA256_ARM64@", "@SHA256_X86_64@"):
            if leftover in rendered:
                raise ValueError(f"template placeholder remained unreplaced: {leftover}")
        return rendered

    if sha256_arm64 is not None and sha256_x86_64 is not None:
        arm_sha = validate_sha256(sha256_arm64, "sha256_arm64")
        intel_sha = validate_sha256(sha256_x86_64, "sha256_x86_64")
        if "@SHA256_ARM64@" not in template and UNIVERSAL_BLOCK in template:
            template = template.replace(UNIVERSAL_BLOCK, SPLIT_BLOCK, 1)
        rendered = (
            template.replace("@VERSION@", ver)
            .replace("@SHA256_ARM64@", arm_sha)
            .replace("@SHA256_X86_64@", intel_sha)
        )
        for leftover in ("@VERSION@", "@SHA256@", "@SHA256_ARM64@", "@SHA256_X86_64@"):
            if leftover in rendered:
                raise ValueError(f"template placeholder remained unreplaced: {leftover}")
        return rendered

    raise ValueError("provide sha256_universal or both sha256_arm64 and sha256_x86_64")


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--version", required=True, help="Nightjar release version (without leading v)")
    parser.add_argument("--template", type=Path, default=DEFAULT_TEMPLATE, help="path to nightjar.rb.in")
    parser.add_argument(
        "--sha256sums",
        type=Path,
        help="SHA256SUMS-<version>.txt containing the universal macOS .dmg (or legacy arm64/x86_64 zips)",
    )
    parser.add_argument("--universal-dmg", type=Path, help="macOS universal release .dmg to hash")
    parser.add_argument(
        "--sha256-universal",
        "--sha256",
        dest="sha256_universal",
        help="explicit SHA-256 hex digest for macOS universal .dmg",
    )
    parser.add_argument("--arm64-zip", type=Path, help="legacy macOS arm64 release ZIP to hash")
    parser.add_argument("--x86_64-zip", type=Path, help="legacy macOS x86_64 release ZIP to hash")
    parser.add_argument("--sha256-arm64", help="legacy explicit SHA-256 hex digest for macOS arm64 ZIP")
    parser.add_argument("--sha256-x86_64", help="legacy explicit SHA-256 hex digest for macOS x86_64 ZIP")
    parser.add_argument("--out", required=True, type=Path, help="output path for Casks/nightjar.rb")
    args = parser.parse_args(argv)

    universal_sha = args.sha256_universal
    arm_sha = args.sha256_arm64
    intel_sha = args.sha256_x86_64

    if args.universal_dmg is not None:
        universal_sha = sha256_file(args.universal_dmg)
    if args.arm64_zip is not None:
        arm_sha = sha256_file(args.arm64_zip)
    if args.x86_64_zip is not None:
        intel_sha = sha256_file(args.x86_64_zip)

    if args.sha256sums is not None and not universal_sha and not (arm_sha and intel_sha):
        parsed_universal = parse_sha256sums_universal(args.sha256sums, args.version)
        if parsed_universal is not None:
            universal_sha = parsed_universal
        else:
            parsed_arm, parsed_intel = parse_sha256sums(args.sha256sums, args.version)
            arm_sha = arm_sha or parsed_arm
            intel_sha = intel_sha or parsed_intel

    if universal_sha:
        content = render_cask(
            version=args.version,
            sha256_universal=universal_sha,
            template_path=args.template,
        )
    elif arm_sha and intel_sha:
        content = render_cask(
            version=args.version,
            sha256_arm64=arm_sha,
            sha256_x86_64=intel_sha,
            template_path=args.template,
        )
    else:
        parser.error(
            "provide --universal-dmg / --sha256-universal, --sha256sums, "
            "or legacy --arm64-zip/--x86_64-zip (or --sha256-arm64/--sha256-x86_64)"
        )

    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(content, encoding="utf-8", newline="\n")
    print(f"Wrote {args.out}")


if __name__ == "__main__":
    main()
