"""Smoke-test a built Nightjar.app using only the system libraries and its own Frameworks."""
import argparse
import json
from pathlib import Path
import platform
import plistlib
import subprocess
import tempfile


def check_links(binary, frameworks, *, executable):
    # The first entry for a dylib is its LC_ID_DYLIB, not a dependency.
    lines = subprocess.check_output(["otool", "-L", binary], text=True).splitlines()
    for line in lines[1 if executable else 2:]:
        name = line.strip().rsplit(" (compatibility version ", 1)[0]
        if name.startswith(("/usr/lib/", "/System/Library/")):
            continue
        base = "@executable_path/../Frameworks/" if executable else "@loader_path/"
        if not name.startswith(base):
            raise ValueError(f"{binary.name} loads a library outside the bundle: {name}")
        relative = name.removeprefix(base)
        if Path(relative).name != relative or not (frameworks / relative).is_file():
            raise ValueError(f"{binary.name} references a missing bundled library: {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("app", type=Path)
    parser.add_argument("--arch", choices=["arm64", "x86_64"], default=platform.machine(),
                        help="architecture expected in the executable and every bundled dylib")
    parser.add_argument("--kosmickrisp", action="store_true",
                        help="the app was packaged with --vulkan: the driver, its manifest and the loader must be there")
    parser.add_argument("--inspect-only", action="store_true",
                        help="check a cross build on a Mac that cannot execute it")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="Nightjar relocation ") as folder:
        app = Path(folder) / "Nightjar.app"
        subprocess.run(["ditto", args.app, app], check=True)
        subprocess.run(["codesign", "--verify", "--deep", "--strict", app], check=True)
        contents = app / "Contents"
        info = plistlib.loads((contents / "Info.plist").read_bytes())
        icns_path = contents / "Resources" / info["CFBundleIconFile"]
        icns = icns_path.read_bytes()
        if not icns.startswith(b"icns") or b"ic10" not in icns:
            raise ValueError(f"{icns_path.name} is missing the icns header or 1024px ic10 entry")
        binary = contents / "MacOS" / info["CFBundleExecutable"]
        frameworks = contents / "Frameworks"
        for item in [binary, *frameworks.glob("*.dylib")]:
            slices = subprocess.check_output(["lipo", "-archs", item], text=True).split()
            if slices != [args.arch]:
                raise ValueError(f"{item.name}: expected {args.arch}, found {slices}")
            check_links(item, frameworks, executable=item == binary)
        # The executable opens Vulkan and the PyroWave SDK at run time only, so a Mac without them
        # (Intel, macOS before 26) starts.
        linked = subprocess.check_output(["otool", "-L", binary], text=True)
        for name in ("libvulkan", "libpyrowave"):
            if name in linked:
                raise ValueError(f"{binary.name} links {name}; it must open it at run time")
        icd = contents / "Resources/vulkan/icd.d/kosmickrisp_icd.json"
        if args.kosmickrisp and not icd.exists():
            raise ValueError(f"KosmicKrisp was asked for but {icd} is missing")
        # The bundled FFmpeg is patched (ffmpeg-patches/macos); the LGPL wants the changes shipped.
        patches = Path(__file__).resolve().parents[2] / "desktop-media/ffmpeg-patches/macos"
        missing = [change.name for change in sorted(patches.glob("*.patch"))
                   if not (contents / "Resources/Licenses/FFmpeg" / change.name).is_file()]
        if missing:
            raise ValueError(f"FFmpeg is bundled without its patches: {', '.join(missing)}")
        if args.kosmickrisp:
            # macos-vulkan.sh copies these from the sources it builds; the app must carry them.
            missing = [name for name in (
                "Mesa/MIT", "Mesa/KosmicKrisp-copyright.txt", "SPIRV-Tools/LICENSE",
                "SPIRV-Headers/LICENSE", "Vulkan-Loader/LICENSE.txt",
            ) if not (contents / "Resources/Licenses" / name).is_file()]
            if missing:
                raise ValueError(f"KosmicKrisp is bundled without license texts: {', '.join(missing)}")
        if icd.exists():
            if args.arch != "arm64":
                raise ValueError("KosmicKrisp is bundled in a build for Intel Macs")
            manifest = json.loads(icd.read_text())
            driver = (icd.parent / manifest["ICD"]["library_path"]).resolve()
            if not driver.is_file() or driver.parent != frameworks.resolve():
                raise ValueError(f"the KosmicKrisp manifest points to {driver}, not a bundled library")
            if not (frameworks / "libvulkan.1.dylib").is_file():
                raise ValueError("KosmicKrisp is bundled without the Vulkan loader")
            print(f"KosmicKrisp bundled: {manifest['ICD']['library_path']}")
        if args.inspect_only:
            print(f"Inspected relocated, signed {args.arch} app for macOS {info['LSMinimumSystemVersion']} or later")
            return
        version = subprocess.check_output([binary, "--version"], cwd=folder, text=True).strip()
        if version != "Nightjar " + info["CFBundleShortVersionString"]:
            raise ValueError(f"Unexpected version from relocated app: {version}")
        print(f"{version} launched from a relocated, signed {args.arch} bundle")


if __name__ == "__main__":
    main()
