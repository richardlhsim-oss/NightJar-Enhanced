"""Tests for Nightjar config discovery and hosts/identity/cache parsing."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "py_modules"))

from nightjar_decky.config import (
    DEFAULT_HTTP_PORT,
    DEFAULT_HTTPS_PORT,
    FLATPAK_APP_ID,
    host_cache_key,
    load_cached_apps,
    load_hosts,
    load_identity,
    load_snapshot,
    resolve_config_dir,
)

SAMPLE_CERT = "-----BEGIN CERTIFICATE-----\nAQIDBA==\n-----END CERTIFICATE-----"


class ConfigTests(unittest.TestCase):
    def test_host_cache_key_matches_store_sanitization(self) -> None:
        self.assertIsNone(host_cache_key(""))
        self.assertEqual(host_cache_key("abc-123-DEF"), "abc-123-DEF")
        # Non-alphanumeric characters trigger deterministic FNV-1a suffixing.
        key_a = host_cache_key("host:1")
        key_b = host_cache_key("host/1")
        self.assertIsNotNone(key_a)
        self.assertIsNotNone(key_b)
        self.assertNotEqual(key_a, key_b)
        self.assertTrue(key_a.startswith("host1-h-"))  # type: ignore[union-attr]

    def test_resolve_config_dir_precedence(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp)
            flatpak_dir = home / ".var" / "app" / FLATPAK_APP_ID / "config" / "nightjar"
            native_dir = home / ".config" / "nightjar"

            # Neither exists yet.
            found, source = resolve_config_dir(home=home, env={})
            self.assertIsNone(found)
            self.assertEqual(source, "none")

            # Native exists with hosts.json, flatpak does not.
            native_dir.mkdir(parents=True)
            (native_dir / "hosts.json").write_text("[]", encoding="utf-8")
            found, source = resolve_config_dir(home=home, env={})
            self.assertEqual(found, native_dir)
            self.assertEqual(source, "native")

            # Flatpak also has hosts.json -> Flatpak wins on Steam Deck.
            flatpak_dir.mkdir(parents=True)
            (flatpak_dir / "hosts.json").write_text("[]", encoding="utf-8")
            found, source = resolve_config_dir(home=home, env={})
            self.assertEqual(found, flatpak_dir)
            self.assertEqual(source, "flatpak")

            # Explicit NIGHTJAR_CONFIG_DIR override wins over everything.
            override = home / "custom-nightjar"
            found, source = resolve_config_dir(
                home=home,
                env={"NIGHTJAR_CONFIG_DIR": str(override)},
            )
            self.assertEqual(found, override)
            self.assertEqual(source, "env")

    def test_load_hosts_identity_and_cached_apps(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cfg = Path(tmp)
            (cfg / "identity.json").write_text(
                json.dumps(
                    {
                        "unique_id": "0123456789ABCDEF",
                        "certificate_pem": SAMPLE_CERT,
                        "private_key_pem": "dummy-key-material-for-parser-test",
                    }
                ),
                encoding="utf-8",
            )

            hosts_payload = [
                {
                    "unique_id": "host-uuid-1",
                    "name": "DESKTOP-MAIN",
                    "alias": "Living Room PC",
                    "address": "192.168.1.50",
                    "pinned_address": "192.168.1.99",
                    "other_addresses": ["192.168.1.50", "[fd00::1]"],
                    "remote_address": "203.0.113.10",
                    "http_port": 48089,
                    "https_port": 0,
                    "server_certificate": SAMPLE_CERT,
                    "mac": "AA:BB:CC:DD:EE:01",
                    "own_wake_macs": ["AA:BB:CC:DD:EE:02"],
                    "wake_broadcasts": ["192.168.1.255"],
                },
                {
                    "unique_id": "host-unpaired",
                    "name": "Unpaired Box",
                    "address": "192.168.1.60",
                    "server_certificate": None,
                },
                "malformed-entry",
                {},
            ]
            (cfg / "hosts.json").write_text(json.dumps(hosts_payload), encoding="utf-8")

            # Cached native library + classic apps for host-uuid-1.
            (cfg / "library").mkdir()
            (cfg / "library" / "host-uuid-1.json").write_text(
                json.dumps(
                    {
                        "revision": "r1",
                        "games": [
                            {
                                "install_id": "steam:367520",
                                "app_id": 1001,
                                "title": "Hollow Knight",
                                "running": True,
                            },
                            {
                                "install_id": "steam:unadded",
                                "app_id": 1099,
                                "title": "Unadded Game",
                                "added": False,
                            },
                            {
                                "install_id": "steam:unlaunchable",
                                "app_id": 1098,
                                "title": "Unlaunchable Game",
                                "launchable": False,
                            },
                        ],
                    }
                ),
                encoding="utf-8",
            )
            (cfg / "apps").mkdir()
            (cfg / "apps" / "host-uuid-1.json").write_text(
                json.dumps(
                    {
                        "version": 1,
                        "apps": [
                            {"id": 1001, "name": "Hollow Knight Duplicate", "uuid": ""},
                            {"id": 1002, "name": "Desktop", "uuid": "app-desktop"},
                        ],
                    }
                ),
                encoding="utf-8",
            )

            identity = load_identity(cfg)
            self.assertIsNotNone(identity)
            assert identity is not None
            self.assertEqual(identity.unique_id, "0123456789ABCDEF")

            paired_hosts, total = load_hosts(cfg, paired_only=True)
            self.assertEqual(total, 2)
            self.assertEqual(len(paired_hosts), 1)

            host = paired_hosts[0]
            self.assertEqual(host.display_name, "Living Room PC")
            self.assertEqual(host.cli_ref, "host-uuid-1")
            self.assertEqual(host.http_port, 48089)
            self.assertEqual(host.https_port, 48084)
            self.assertEqual(
                host.candidate_addresses,
                ("192.168.1.99", "192.168.1.50", "fd00::1", "203.0.113.10"),
            )
            self.assertTrue(host.can_wake)
            self.assertEqual([app.name for app in host.cached_apps], ["Hollow Knight", "Desktop"])
            self.assertEqual(host.cached_apps[0].uuid, "steam:367520")

            # Also verify default ports when zeroed out.
            snap = load_snapshot(env={"NIGHTJAR_CONFIG_DIR": str(cfg)}, paired_only=False)
            self.assertEqual(snap.source, "env")
            self.assertEqual(len(snap.hosts), 2)
            unpaired = snap.hosts[1]
            self.assertEqual(unpaired.http_port, DEFAULT_HTTP_PORT)
            self.assertEqual(unpaired.https_port, DEFAULT_HTTPS_PORT)
            self.assertEqual(load_cached_apps(cfg, "missing-host"), ())


if __name__ == "__main__":
    unittest.main()
