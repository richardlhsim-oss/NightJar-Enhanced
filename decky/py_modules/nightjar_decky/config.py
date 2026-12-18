"""Discovery and parsing of Nightjar's local configuration files on Linux/SteamOS."""

from __future__ import annotations

import json
import os
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Mapping

FLATPAK_APP_ID = "io.github.ramazankara.nightjar"
DEFAULT_HTTP_PORT = 47989
DEFAULT_HTTPS_PORT = 47984


@dataclass(frozen=True)
class ClientIdentity:
    """Nightjar's paired client identity loaded from `identity.json`."""

    unique_id: str
    certificate_pem: str
    private_key_pem: str


@dataclass(frozen=True)
class CachedApp:
    """An app/game entry loaded from Nightjar's local cache or live `/applist`."""

    id: int
    name: str
    uuid: str = ""
    running: bool = False

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id,
            "name": self.name,
            "uuid": self.uuid,
            "running": self.running,
        }


@dataclass(frozen=True)
class PairedHost:
    """A host record read from Nightjar's `hosts.json`."""

    unique_id: str
    name: str
    alias: str | None
    address: str
    http_port: int
    https_port: int
    candidate_addresses: tuple[str, ...] = ()
    server_certificate: str | None = None
    mac: str | None = None
    wake_macs: tuple[str, ...] = ()
    own_wake_macs: tuple[str, ...] = ()
    wake_broadcasts: tuple[str, ...] = ()
    cached_apps: tuple[CachedApp, ...] = ()
    paired: bool = False

    @property
    def display_name(self) -> str:
        if self.alias and self.alias.strip():
            return self.alias.strip()
        if self.name and self.name.strip():
            return self.name.strip()
        if self.address and self.address.strip():
            return self.address.strip()
        return self.unique_id

    @property
    def cli_ref(self) -> str:
        """Stable identifier accepted by `nightjar --host` and `nightjar stream`."""
        return self.unique_id or self.name or self.address

    @property
    def can_wake(self) -> bool:
        return bool(self.own_wake_macs or self.mac or self.wake_macs)


@dataclass(frozen=True)
class ConfigSnapshot:
    """Resolved Nightjar config directory plus loaded identity and hosts."""

    config_dir: Path | None
    source: str
    identity: ClientIdentity | None
    hosts: tuple[PairedHost, ...] = field(default_factory=tuple)
    total_hosts: int = 0


def host_cache_key(host_id: str) -> str | None:
    """Match `nightjar-desktop-config`'s `store::host_key` filename derivation."""
    if not host_id:
        return None
    clean = "".join(ch for ch in host_id if ch.isascii() and (ch.isalnum() or ch == "-"))
    if len(clean) == len(host_id):
        return clean
    fnv_hash = 0xCBF29CE484222325
    for byte in host_id.encode("utf-8"):
        fnv_hash ^= byte
        fnv_hash = (fnv_hash * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    if not clean:
        return f"h-{fnv_hash:016x}"
    return f"{clean}-h-{fnv_hash:016x}"


def resolve_config_dir(
    home: Path | None = None,
    env: Mapping[str, str] | None = None,
) -> tuple[Path | None, str]:
    """Locate Nightjar's config directory (env override, Flatpak sandbox, or native XDG)."""
    environ = os.environ if env is None else env
    override = (environ.get("NIGHTJAR_CONFIG_DIR") or "").strip()
    if override:
        return Path(override), "env"

    home_dir = home if home is not None else Path(environ.get("HOME") or Path.home())
    flatpak_dir = home_dir / ".var" / "app" / FLATPAK_APP_ID / "config" / "nightjar"

    xdg_config = (environ.get("XDG_CONFIG_HOME") or "").strip()
    native_base = Path(xdg_config) if xdg_config else (home_dir / ".config")
    native_dir = native_base / "nightjar"

    candidates = ((flatpak_dir, "flatpak"), (native_dir, "native"))
    # Prefer the config dir that actually contains paired hosts.
    for path, source in candidates:
        if (path / "hosts.json").is_file():
            return path, source
    for path, source in candidates:
        if (path / "identity.json").is_file() or path.is_dir():
            return path, source
    return None, "none"


def _read_json(path: Path) -> Any | None:
    try:
        raw = path.read_text(encoding="utf-8")
    except OSError:
        return None
    try:
        return json.loads(raw)
    except ValueError:
        return None


def load_identity(config_dir: Path) -> ClientIdentity | None:
    """Read Nightjar's `identity.json` if valid and complete."""
    data = _read_json(config_dir / "identity.json")
    if not isinstance(data, dict):
        return None
    unique_id = _non_empty_str(data.get("unique_id"))
    cert_pem = _non_empty_str(data.get("certificate_pem"))
    key_pem = _non_empty_str(data.get("private_key_pem"))
    if not (unique_id and cert_pem and key_pem):
        return None
    return ClientIdentity(
        unique_id=unique_id,
        certificate_pem=cert_pem,
        private_key_pem=key_pem,
    )


def load_cached_apps(config_dir: Path, host_unique_id: str) -> tuple[CachedApp, ...]:
    """Read cached native library or classic app list for a host from disk."""
    key = host_cache_key(host_unique_id)
    if not key:
        return ()

    apps: list[CachedApp] = []
    seen_ids: set[int] = set()

    native_data = _read_json(config_dir / "library" / f"{key}.json")
    if isinstance(native_data, dict) and isinstance(native_data.get("games"), list):
        for entry in native_data["games"]:
            if not isinstance(entry, dict):
                continue
            if entry.get("added") is False or entry.get("launchable") is False:
                continue
            app_id = _safe_int(entry.get("app_id"))
            title = _non_empty_str(entry.get("title"))
            if app_id <= 0 or not title or app_id in seen_ids:
                continue
            seen_ids.add(app_id)
            apps.append(
                CachedApp(
                    id=app_id,
                    name=title,
                    uuid=_non_empty_str(entry.get("install_id")) or "",
                    running=bool(entry.get("running", False)),
                )
            )

    classic_data = _read_json(config_dir / "apps" / f"{key}.json")
    if isinstance(classic_data, dict) and isinstance(classic_data.get("apps"), list):
        for entry in classic_data["apps"]:
            if not isinstance(entry, dict):
                continue
            app_id = _safe_int(entry.get("id"))
            name = _non_empty_str(entry.get("name"))
            if app_id <= 0 or not name or app_id in seen_ids:
                continue
            seen_ids.add(app_id)
            apps.append(
                CachedApp(
                    id=app_id,
                    name=name,
                    uuid=_non_empty_str(entry.get("uuid")) or "",
                    running=False,
                )
            )

    return tuple(apps)


def load_hosts(config_dir: Path, *, paired_only: bool = True) -> tuple[tuple[PairedHost, ...], int]:
    """Load hosts from `hosts.json`, skipping malformed entries safely."""
    raw = _read_json(config_dir / "hosts.json")
    if not isinstance(raw, list):
        return (), 0

    parsed: list[PairedHost] = []
    total_valid = 0
    for entry in raw:
        if not isinstance(entry, dict):
            continue
        host = _parse_host_entry(entry, config_dir)
        if host is None:
            continue
        total_valid += 1
        if paired_only and not host.paired:
            continue
        parsed.append(host)

    return tuple(parsed), total_valid


def load_snapshot(
    home: Path | None = None,
    env: Mapping[str, str] | None = None,
    *,
    paired_only: bool = True,
) -> ConfigSnapshot:
    """Resolve Nightjar's config directory and load identity + hosts."""
    config_dir, source = resolve_config_dir(home=home, env=env)
    if config_dir is None:
        return ConfigSnapshot(config_dir=None, source=source, identity=None)
    identity = load_identity(config_dir)
    hosts, total_hosts = load_hosts(config_dir, paired_only=paired_only)
    return ConfigSnapshot(
        config_dir=config_dir,
        source=source,
        identity=identity,
        hosts=hosts,
        total_hosts=total_hosts,
    )


def _parse_host_entry(entry: Mapping[str, Any], config_dir: Path) -> PairedHost | None:
    unique_id = _non_empty_str(entry.get("unique_id")) or ""
    name = _non_empty_str(entry.get("name")) or ""
    alias = _non_empty_str(entry.get("alias"))
    address = _non_empty_str(entry.get("address")) or ""

    candidates = _collect_candidate_addresses(entry)
    if not address and candidates:
        address = candidates[0]
    if not (unique_id or name or address):
        return None

    http_port = _valid_port(entry.get("http_port")) or DEFAULT_HTTP_PORT
    https_port = _valid_port(entry.get("https_port"))
    if not https_port:
        https_port = (
            http_port - 5
            if http_port != DEFAULT_HTTP_PORT and http_port > 5
            else DEFAULT_HTTPS_PORT
        )

    server_cert = _non_empty_str(entry.get("server_certificate"))
    paired = bool(server_cert and "BEGIN CERTIFICATE" in server_cert)

    cached_apps = load_cached_apps(config_dir, unique_id) if unique_id else ()

    return PairedHost(
        unique_id=unique_id,
        name=name,
        alias=alias,
        address=address,
        http_port=http_port,
        https_port=https_port,
        candidate_addresses=candidates,
        server_certificate=server_cert,
        mac=_non_empty_str(entry.get("mac")),
        wake_macs=_string_tuple(entry.get("wake_macs")),
        own_wake_macs=_string_tuple(entry.get("own_wake_macs")),
        wake_broadcasts=_string_tuple(entry.get("wake_broadcasts")),
        cached_apps=cached_apps,
        paired=paired,
    )


def _collect_candidate_addresses(entry: Mapping[str, Any]) -> tuple[str, ...]:
    ordered: list[str] = []

    def add(raw: Any) -> None:
        if isinstance(raw, dict):
            raw = raw.get("address")
        text = _non_empty_str(raw)
        if not text:
            return
        # Strip optional brackets around IPv6 addresses for socket calls.
        cleaned = text.strip()
        if cleaned.startswith("[") and cleaned.endswith("]"):
            cleaned = cleaned[1:-1]
        if cleaned and cleaned not in ordered:
            ordered.append(cleaned)

    # Respect Nightjar's pinned address first if configured.
    add(entry.get("pinned_address"))
    add(entry.get("pinned_endpoint"))
    add(entry.get("address"))
    add(entry.get("local_endpoint"))
    add(entry.get("manual_endpoint"))
    other = entry.get("other_addresses")
    if isinstance(other, list):
        for item in other:
            add(item)
    add(entry.get("ipv6_endpoint"))
    add(entry.get("remote_address"))
    add(entry.get("remote_endpoint"))
    return tuple(ordered)


def _non_empty_str(value: Any) -> str | None:
    if isinstance(value, str):
        stripped = value.strip()
        if stripped:
            return stripped
    return None


def _safe_int(value: Any) -> int:
    if isinstance(value, bool):
        return 0
    if isinstance(value, int):
        return value
    if isinstance(value, str):
        try:
            return int(value.strip())
        except ValueError:
            return 0
    return 0


def _valid_port(value: Any) -> int:
    port = _safe_int(value)
    return port if 1 <= port <= 65535 else 0


def _string_tuple(value: Any) -> tuple[str, ...]:
    if not isinstance(value, list):
        return ()
    out: list[str] = []
    for item in value:
        text = _non_empty_str(item)
        if text and text not in out:
            out.append(text)
    return tuple(out)
