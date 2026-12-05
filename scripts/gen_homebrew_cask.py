#!/usr/bin/env python3
"""Generates Homebrew Casks/nightjar.rb from packaging/homebrew/Casks/nightjar.rb.in.

Usage:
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


def parse_sha256sums(path: Path, version: str) -> tuple[str, str]:
    """Extracts (arm64_sha256, x86_64_sha256) for `version` from a SHA256SUMS file."""
    arm_name = f"nightjar-desktop-{version}-macos-arm64.zip"
    intel_name = f"nightjar-desktop-{version}-macos-x86_64.zip"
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
        if basename in (arm_name, intel_name):
            found[basename] = validate_sha256(digest, basename)
    missing = [name for name in (arm_name, intel_name) if name not in found]
    if missing:
        raise ValueError(f"{path} is missing SHA-256 entries for: {', '.join(missing)}")
    return found[arm_name], found[intel_name]


def render_cask(
    *,
    version: str,
    sha256_arm64: str,
    sha256_x86_64: str,
    template_path: Path = DEFAULT_TEMPLATE,
) -> str:
    ver = validate_version(version)
    arm_sha = validate_sha256(sha256_arm64, "sha256_arm64")
    intel_sha = validate_sha256(sha256_x86_64, "sha256_x86_64")
    template = template_path.read_text(encoding="utf-8")
    rendered = (
        template.replace("@VERSION@", ver)
        .replace("@SHA256_ARM64@", arm_sha)
        .replace("@SHA256_X86_64@", intel_sha)
    )
    for leftover in ("@VERSION@", "@SHA256_ARM64@", "@SHA256_X86_64@"):
        if leftover in rendered:
            raise ValueError(f"template placeholder remained unreplaced: {leftover}")
    return rendered


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--version", required=True, help="Nightjar release version (without leading v)")
    parser.add_argument("--template", type=Path, default=DEFAULT_TEMPLATE, help="path to nightjar.rb.in")
    parser.add_argument("--sha256sums", type=Path, help="SHA256SUMS-<version>.txt containing both macOS zips")
    parser.add_argument("--arm64-zip", type=Path, help="macOS arm64 release ZIP to hash")
    parser.add_argument("--x86_64-zip", type=Path, help="macOS x86_64 release ZIP to hash")
    parser.add_argument("--sha256-arm64", help="explicit SHA-256 hex digest for macOS arm64 ZIP")
    parser.add_argument("--sha256-x86_64", help="explicit SHA-256 hex digest for macOS x86_64 ZIP")
    parser.add_argument("--out", required=True, type=Path, help="output path for Casks/nightjar.rb")
    args = parser.parse_args(argv)

    arm_sha = args.sha256_arm64
    intel_sha = args.sha256_x86_64
    if args.sha256sums is not None:
        parsed_arm, parsed_intel = parse_sha256sums(args.sha256sums, args.version)
        arm_sha = arm_sha or parsed_arm
        intel_sha = intel_sha or parsed_intel
    if args.arm64_zip is not None:
        arm_sha = sha256_file(args.arm64_zip)
    if args.x86_64_zip is not None:
        intel_sha = sha256_file(args.x86_64_zip)

    if not arm_sha or not intel_sha:
        parser.error("provide --sha256sums, both --arm64-zip/--x86_64-zip, or both --sha256-arm64/--sha256-x86_64")

    content = render_cask(
        version=args.version,
        sha256_arm64=arm_sha,
        sha256_x86_64=intel_sha,
        template_path=args.template,
    )
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(content, encoding="utf-8", newline="\n")
    print(f"Wrote {args.out}")


if __name__ == "__main__":
    main()
