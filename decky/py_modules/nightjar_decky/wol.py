"""Wake-on-LAN magic packet construction and UDP broadcast transmission."""

from __future__ import annotations

import ipaddress
import socket
from typing import Any, Callable, Iterable, Sequence

from .config import PairedHost

WOL_PORTS: tuple[int, ...] = (9, 7, 47998, 47999, 48000)

PacketSender = Callable[[bytes, tuple[str, int]], None]


def normalize_mac(raw: str) -> str | None:
    """Validate and normalize a MAC address to uppercase colon-separated form."""
    cleaned = "".join(ch for ch in raw.strip() if ch not in ":-.")
    if len(cleaned) != 12:
        return None
    try:
        raw_bytes = bytes.fromhex(cleaned)
    except ValueError:
        return None
    if raw_bytes in (b"\x00" * 6, b"\xff" * 6):
        return None
    return ":".join(f"{b:02X}" for b in raw_bytes)


def build_magic_packet(mac: str) -> bytes:
    """Build a standard 102-byte Wake-on-LAN magic packet."""
    normalized = normalize_mac(mac)
    if normalized is None:
        raise ValueError(f"Invalid MAC address: {mac!r}")
    mac_bytes = bytes.fromhex(normalized.replace(":", ""))
    return b"\xff" * 6 + mac_bytes * 16


def collect_macs(host: PairedHost) -> list[str]:
    """Collect deduplicated valid MAC addresses in Nightjar's priority order."""
    seen: list[str] = []
    sources: list[str] = list(host.own_wake_macs)
    if host.mac:
        sources.append(host.mac)
    sources.extend(host.wake_macs)
    for raw in sources:
        normalized = normalize_mac(raw)
        if normalized and normalized not in seen:
            seen.append(normalized)
    return seen


def collect_broadcast_hosts(host: PairedHost) -> list[str]:
    """Collect IPv4 broadcast and unicast targets for Wake-on-LAN."""
    targets: list[str] = ["255.255.255.255"]

    def add_ipv4(value: str) -> None:
        text = value.strip()
        if not text:
            return
        try:
            addr = ipaddress.IPv4Address(text)
        except ValueError:
            return
        canonical = str(addr)
        if canonical not in targets:
            targets.append(canonical)

    for bcast in host.wake_broadcasts:
        add_ipv4(bcast)

    for candidate in (host.address, *host.candidate_addresses):
        if not candidate:
            continue
        try:
            addr = ipaddress.IPv4Address(candidate)
        except ValueError:
            continue
        if addr.is_private and not addr.is_loopback:
            net = ipaddress.IPv4Network(f"{addr}/24", strict=False)
            add_ipv4(str(net.broadcast_address))
        add_ipv4(str(addr))

    return targets


def _default_udp_send(packet: bytes, target: tuple[str, int]) -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.sendto(packet, target)


def send_wol(
    host: PairedHost,
    *,
    targets: Sequence[tuple[str, int]] | None = None,
    ports: Iterable[int] = WOL_PORTS,
    sender: PacketSender | None = None,
) -> dict[str, Any]:
    """Send Wake-on-LAN magic packets for all known MACs of `host`."""
    macs = collect_macs(host)
    if not macs:
        return {
            "ok": False,
            "macs": [],
            "packets_sent": 0,
            "error": "No Wake-on-LAN MAC address is saved for this PC.",
        }

    resolved_targets: list[tuple[str, int]]
    if targets is not None:
        resolved_targets = list(targets)
    else:
        resolved_targets = [
            (ip, port) for ip in collect_broadcast_hosts(host) for port in ports
        ]

    send_fn = sender if sender is not None else _default_udp_send
    packets_sent = 0
    errors: list[str] = []

    for mac in macs:
        packet = build_magic_packet(mac)
        for target in resolved_targets:
            try:
                send_fn(packet, target)
                packets_sent += 1
            except OSError as exc:
                errors.append(f"{target[0]}:{target[1]} ({exc})")

    if packets_sent == 0:
        return {
            "ok": False,
            "macs": macs,
            "packets_sent": 0,
            "error": errors[0] if errors else "Failed to send Wake-on-LAN packet.",
        }

    return {
        "ok": True,
        "macs": macs,
        "packets_sent": packets_sent,
        "error": None,
    }
