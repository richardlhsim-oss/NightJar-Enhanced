#!/usr/bin/env python3
"""Generates Flatpak .flatpakref and .flatpakrepo files for Nightjar's GitHub Pages OSTree repo.

Usage: gen_flatpak_repo_meta.py --repo-url https://ramazankara.github.io/nightjar/flatpak/repo/
                                --out-dir <dir> [--gpg-key-file <pub.gpg> | --gpg-key-b64 <b64>]
"""

from __future__ import annotations

import argparse
import base64
from pathlib import Path

DEFAULT_APP_ID = "io.github.ramazankara.nightjar"
DEFAULT_TITLE = "Nightjar"
DEFAULT_BRANCH = "stable"
DEFAULT_REMOTE_NAME = "nightjar"
DEFAULT_RUNTIME_REPO = "https://dl.flathub.org/repo/flathub.flatpakrepo"
DEFAULT_HOMEPAGE = "https://github.com/RamazanKara/nightjar"
DEFAULT_ICON_URL = "https://ramazankara.github.io/nightjar/assets/launcher.png"


def _require_https(url: str, label: str) -> str:
    if not url.startswith("https://") or len(url) <= len("https://"):
        raise ValueError(f"{label} must be an https:// URL: {url!r}")
    return url


def normalize_gpg_key(gpg_key_b64: str | None = None, gpg_key_file: Path | None = None) -> str | None:
    """Returns a single-line base64-encoded binary OpenPGP public key, or None if unsigned."""
    if gpg_key_b64 is not None and gpg_key_file is not None:
        raise ValueError("pass either gpg_key_b64 or gpg_key_file, not both")
    if gpg_key_file is not None:
        raw = gpg_key_file.read_bytes()
        if not raw:
            raise ValueError(f"GPG key file is empty: {gpg_key_file}")
        return base64.b64encode(raw).decode("ascii")
    if gpg_key_b64 is None:
        return None
    cleaned = "".join(gpg_key_b64.split())
    if not cleaned:
        return None
    try:
        decoded = base64.b64decode(cleaned, validate=True)
    except Exception as exc:
        raise ValueError(f"invalid base64 GPG key: {exc}") from exc
    if not decoded:
        raise ValueError("GPG key is empty")
    return base64.b64encode(decoded).decode("ascii")


def render_flatpakref(
    *,
    repo_url: str,
    app_id: str = DEFAULT_APP_ID,
    title: str = DEFAULT_TITLE,
    branch: str = DEFAULT_BRANCH,
    remote_name: str = DEFAULT_REMOTE_NAME,
    runtime_repo: str = DEFAULT_RUNTIME_REPO,
    gpg_key: str | None = None,
) -> str:
    repo = _require_https(repo_url, "repo_url").rstrip("/") + "/"
    runtime = _require_https(runtime_repo, "runtime_repo")
    lines = [
        "[Flatpak Ref]",
        f"Title={title}",
        f"Name={app_id}",
        f"Branch={branch}",
        f"Url={repo}",
        f"SuggestRemoteName={remote_name}",
        f"RuntimeRepo={runtime}",
        "IsRuntime=false",
    ]
    if gpg_key:
        lines.append(f"GPGKey={gpg_key}")
    return "\n".join(lines) + "\n"


def render_flatpakrepo(
    *,
    repo_url: str,
    title: str = DEFAULT_TITLE,
    homepage: str = DEFAULT_HOMEPAGE,
    icon_url: str = DEFAULT_ICON_URL,
    gpg_key: str | None = None,
) -> str:
    repo = _require_https(repo_url, "repo_url").rstrip("/") + "/"
    home = _require_https(homepage, "homepage")
    icon = _require_https(icon_url, "icon_url")
    lines = [
        "[Flatpak Repo]",
        f"Title={title}",
        f"Url={repo}",
        f"Homepage={home}",
        f"Icon={icon}",
    ]
    if gpg_key:
        lines.append(f"GPGKey={gpg_key}")
    return "\n".join(lines) + "\n"


def write_meta(
    *,
    repo_url: str,
    out_dir: Path,
    app_id: str = DEFAULT_APP_ID,
    title: str = DEFAULT_TITLE,
    branch: str = DEFAULT_BRANCH,
    remote_name: str = DEFAULT_REMOTE_NAME,
    runtime_repo: str = DEFAULT_RUNTIME_REPO,
    homepage: str = DEFAULT_HOMEPAGE,
    icon_url: str = DEFAULT_ICON_URL,
    gpg_key_b64: str | None = None,
    gpg_key_file: Path | None = None,
) -> tuple[Path, Path]:
    gpg_key = normalize_gpg_key(gpg_key_b64=gpg_key_b64, gpg_key_file=gpg_key_file)
    out_dir.mkdir(parents=True, exist_ok=True)
    ref_file = out_dir / "nightjar.flatpakref"
    repo_file = out_dir / "nightjar.flatpakrepo"
    ref_file.write_text(
        render_flatpakref(
            repo_url=repo_url,
            app_id=app_id,
            title=title,
            branch=branch,
            remote_name=remote_name,
            runtime_repo=runtime_repo,
            gpg_key=gpg_key,
        ),
        encoding="utf-8",
        newline="\n",
    )
    repo_file.write_text(
        render_flatpakrepo(
            repo_url=repo_url,
            title=title,
            homepage=homepage,
            icon_url=icon_url,
            gpg_key=gpg_key,
        ),
        encoding="utf-8",
        newline="\n",
    )
    return ref_file, repo_file


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--repo-url", required=True, help="public HTTPS URL of the Flatpak OSTree repo/")
    parser.add_argument("--out-dir", required=True, type=Path, help="directory for nightjar.flatpakref and nightjar.flatpakrepo")
    parser.add_argument("--app-id", default=DEFAULT_APP_ID)
    parser.add_argument("--title", default=DEFAULT_TITLE)
    parser.add_argument("--branch", default=DEFAULT_BRANCH)
    parser.add_argument("--remote-name", default=DEFAULT_REMOTE_NAME)
    parser.add_argument("--runtime-repo", default=DEFAULT_RUNTIME_REPO)
    parser.add_argument("--homepage", default=DEFAULT_HOMEPAGE)
    parser.add_argument("--icon-url", default=DEFAULT_ICON_URL)
    parser.add_argument("--gpg-key-file", type=Path, help="binary OpenPGP public key file (gpg --export)")
    parser.add_argument("--gpg-key-b64", help="base64-encoded binary OpenPGP public key")
    args = parser.parse_args(argv)

    ref_file, repo_file = write_meta(
        repo_url=args.repo_url,
        out_dir=args.out_dir,
        app_id=args.app_id,
        title=args.title,
        branch=args.branch,
        remote_name=args.remote_name,
        runtime_repo=args.runtime_repo,
        homepage=args.homepage,
        icon_url=args.icon_url,
        gpg_key_b64=args.gpg_key_b64,
        gpg_key_file=args.gpg_key_file,
    )
    print(f"Wrote {ref_file} and {repo_file}")


if __name__ == "__main__":
    main()
