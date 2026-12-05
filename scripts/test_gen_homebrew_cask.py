#!/usr/bin/env python3
"""Tests for gen_homebrew_cask.py and packaging/homebrew/Casks/nightjar.rb.in."""

from __future__ import annotations

import hashlib
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SCRIPTS_DIR))
import gen_homebrew_cask  # noqa: E402


class GenHomebrewCaskTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def test_renders_cask_from_sha256sums_file(self):
        arm_sha = "a" * 64
        intel_sha = "b" * 64
        sums = self.root / "SHA256SUMS-7.2.0.txt"
        sums.write_text(
            f"{arm_sha}  nightjar-desktop-7.2.0-macos-arm64.zip\n"
            f"{intel_sha}  nightjar-desktop-7.2.0-macos-x86_64.zip\n"
            f"{'c' * 64}  nightjar-7.2.0.apk\n",
            encoding="utf-8",
            newline="\n",
        )
        out = self.root / "Casks" / "nightjar.rb"
        gen_homebrew_cask.main(["--version", "7.2.0", "--sha256sums", str(sums), "--out", str(out)])

        text = out.read_text(encoding="utf-8")
        self.assertNotIn("\r", text)
        self.assertIn('cask "nightjar" do\n', text)
        self.assertIn('arch arm: "arm64", intel: "x86_64"\n', text)
        self.assertIn('version "7.2.0"\n', text)
        self.assertIn(f'sha256 arm:   "{arm_sha}",\n', text)
        self.assertIn(f'intel: "{intel_sha}"\n', text)
        self.assertIn('url "https://github.com/RamazanKara/nightjar/releases/download/v#{version}/nightjar-desktop-#{version}-macos-#{arch}.zip"\n', text)
        self.assertIn('depends_on macos: ">= :ventura"\n', text)
        self.assertIn('app "Nightjar.app"\n', text)
        self.assertIn("--no-quarantine", text)
        self.assertNotIn("@VERSION@", text)
        self.assertNotIn("@SHA256_ARM64@", text)
        self.assertNotIn("@SHA256_X86_64@", text)

    def test_hashes_zip_files_directly(self):
        arm_zip = self.root / "nightjar-desktop-7.2.0-macos-arm64.zip"
        intel_zip = self.root / "nightjar-desktop-7.2.0-macos-x86_64.zip"
        arm_zip.write_bytes(b"arm64-zip-bytes")
        intel_zip.write_bytes(b"intel-zip-bytes")
        out = self.root / "nightjar.rb"

        gen_homebrew_cask.main(
            [
                "--version",
                "7.2.0",
                "--arm64-zip",
                str(arm_zip),
                "--x86_64-zip",
                str(intel_zip),
                "--out",
                str(out),
            ]
        )
        text = out.read_text(encoding="utf-8")
        self.assertIn(hashlib.sha256(b"arm64-zip-bytes").hexdigest(), text)
        self.assertIn(hashlib.sha256(b"intel-zip-bytes").hexdigest(), text)

    def test_rejects_bad_version_bad_hash_or_missing_macos_entry(self):
        with self.assertRaisesRegex(ValueError, "invalid release version"):
            gen_homebrew_cask.render_cask(version="v7.2.0", sha256_arm64="a" * 64, sha256_x86_64="b" * 64)
        with self.assertRaisesRegex(ValueError, "64-character hex"):
            gen_homebrew_cask.render_cask(version="7.2.0", sha256_arm64="not-a-hash", sha256_x86_64="b" * 64)

        incomplete = self.root / "SHA256SUMS.txt"
        incomplete.write_text(f"{'a' * 64}  nightjar-desktop-7.2.0-macos-arm64.zip\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "macos-x86_64.zip"):
            gen_homebrew_cask.parse_sha256sums(incomplete, "7.2.0")


if __name__ == "__main__":
    unittest.main()
