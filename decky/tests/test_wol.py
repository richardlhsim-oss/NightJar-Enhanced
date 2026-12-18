"""Tests for Wake-on-LAN MAC handling, magic packet layout, and loopback UDP send."""

from __future__ import annotations

import socket
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "py_modules"))

from nightjar_decky.config import PairedHost
from nightjar_decky.wol import (
    build_magic_packet,
    collect_broadcast_hosts,
    collect_macs,
    normalize_mac,
    send_wol,
)


class WolTests(unittest.TestCase):
    def test_normalize_mac_and_magic_packet(self) -> None:
        self.assertEqual(normalize_mac("aa:bb:cc:dd:ee:ff"), "AA:BB:CC:DD:EE:FF")
        self.assertEqual(normalize_mac("aa-bb-cc-dd-ee-01"), "AA:BB:CC:DD:EE:01")
        self.assertEqual(normalize_mac("112233445566"), "11:22:33:44:55:66")
        self.assertIsNone(normalize_mac("00:00:00:00:00:00"))
        self.assertIsNone(normalize_mac("ff:ff:ff:ff:ff:ff"))
        self.assertIsNone(normalize_mac("not-a-mac"))

        pkt = build_magic_packet("aa:bb:cc:dd:ee:01")
        self.assertEqual(len(pkt), 102)
        self.assertEqual(pkt[:6], b"\xff" * 6)
        self.assertEqual(pkt[6:], bytes.fromhex("aabbccddee01") * 16)

    def test_collect_macs_and_broadcast_hosts(self) -> None:
        host = PairedHost(
            unique_id="h1",
            name="PC",
            alias=None,
            address="192.168.4.42",
            http_port=47989,
            https_port=47984,
            candidate_addresses=("192.168.4.42", "fd00::1"),
            mac="aa:bb:cc:dd:ee:01",
            own_wake_macs=("11-22-33-44-55-66", "invalid"),
            wake_macs=("AA:BB:CC:DD:EE:01", "77:88:99:aa:bb:cc"),
            wake_broadcasts=("10.0.0.255",),
            paired=True,
        )
        self.assertEqual(
            collect_macs(host),
            ["11:22:33:44:55:66", "AA:BB:CC:DD:EE:01", "77:88:99:AA:BB:CC"],
        )
        self.assertEqual(
            collect_broadcast_hosts(host),
            ["255.255.255.255", "10.0.0.255", "192.168.4.255", "192.168.4.42"],
        )

    def test_send_wol_over_loopback_udp(self) -> None:
        host = PairedHost(
            unique_id="h1",
            name="PC",
            alias=None,
            address="127.0.0.1",
            http_port=47989,
            https_port=47984,
            mac="de:ad:be:ef:00:01",
            paired=True,
        )
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as recv:
            recv.bind(("127.0.0.1", 0))
            recv.settimeout(2.0)
            port = int(recv.getsockname()[1])

            res = send_wol(host, targets=[("127.0.0.1", port)])
            self.assertTrue(res["ok"])
            self.assertEqual(res["packets_sent"], 1)
            self.assertEqual(res["macs"], ["DE:AD:BE:EF:00:01"])

            data, _ = recv.recvfrom(256)
            self.assertEqual(data, build_magic_packet("DE:AD:BE:EF:00:01"))

    def test_send_wol_without_mac_fails_gracefully(self) -> None:
        host = PairedHost(
            unique_id="h-nomac",
            name="PC",
            alias=None,
            address="192.168.4.42",
            http_port=47989,
            https_port=47984,
            paired=True,
        )
        res = send_wol(host)
        self.assertFalse(res["ok"])
        self.assertEqual(res["packets_sent"], 0)
        self.assertIn("MAC", res["error"])


if __name__ == "__main__":
    unittest.main()
