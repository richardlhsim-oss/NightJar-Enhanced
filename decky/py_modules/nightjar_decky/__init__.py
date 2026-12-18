"""Nightjar Decky Loader plugin backend package.

Discovers Nightjar's paired hosts and identity on SteamOS / Linux, probes host
reachability and running game status, sends Wake-on-LAN packets, launches or
resumes Nightjar Flatpak sessions, and checks/applies Flatpak updates.

Architectural reference: punktfunk/punktfunk (clients/decky, MIT/Apache-2.0).
"""

__all__ = [
    "config",
    "flatpak",
    "host_probe",
    "launcher",
    "wol",
]
