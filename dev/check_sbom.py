#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 missing-foss
#
# SPDX-License-Identifier: GPL-3.0-or-later
"""The release SBOM that `./gradlew :app:cyclonedxDirectBom` wrote is one
that may be handed over (releases.md, The SBOM), or this exits non-zero:

- one file, named trobar-<versionName>.apk.cdx.json;
- CycloneDX 1.7, describing the app at that version;
- every component has a version, none is listed twice, and none nests
  components of its own (the plugin writes a flat list; a nested one would
  go unchecked);
- its components are exactly what app/gradle.lockfile pins for
  releaseRuntimeClasspath, plus the vendored modules, so an SBOM that lost
  or gained a dependency fails here rather than shipping;
- each vendored module is listed once, at the version, and with the licence
  and upstream URL its UPSTREAM.md records.

Run by the forge's CI after the SBOM task, from the repository root:

    python3 dev/check_sbom.py app/build/sbom
"""
import json
import pathlib
import re
import sys

SPEC = "1.7"
CONFIG = "releaseRuntimeClasspath"
# Project modules of this repository that ship in the APK: group:name, and
# the UPSTREAM.md that records their source and licence.
VENDORED = {"org.woheller69:freedroidwarn": "freedroidwarn/UPSTREAM.md"}


def version_name(build_file: pathlib.Path) -> str:
    match = re.search(r'^\s*versionName\s*=\s*"([^"]+)"', build_file.read_text(), re.MULTILINE)
    if not match:
        raise SystemExit(f"no versionName in {build_file}")
    return match.group(1)


def locked(lockfile: pathlib.Path) -> set[str]:
    """group:name:version for each lockfile line that names CONFIG."""
    pinned = set()
    for line in lockfile.read_text().splitlines():
        if line.startswith("#") or "=" not in line:
            continue
        coordinate, configs = line.split("=", 1)
        if CONFIG in configs.split(","):
            pinned.add(coordinate.strip())
    return pinned


def upstream(md: pathlib.Path) -> tuple[str, str, str]:
    """(upstream URL, version, SPDX licence id) from a vendored module's
    UPSTREAM.md."""
    text = md.read_text()
    url = re.search(r"^- \*\*Upstream:\*\* (https://\S+)", text, re.MULTILINE)
    version = re.search(r"^- \*\*Version:\*\* ([^\s,]+),", text, re.MULTILINE)
    licence = re.search(r"^- \*\*Licence:\*\* ([A-Za-z0-9.+-]+),", text, re.MULTILINE)
    if not url or not version or not licence:
        raise SystemExit(f"{md} lacks its '- **Upstream:**', '- **Version:**' or '- **Licence:**' line")
    return url.group(1), version.group(1), licence.group(1)


def problems(sbom_dir: pathlib.Path, root: pathlib.Path) -> list[str]:
    version = version_name(root / "app" / "build.gradle.kts")
    found = sorted(p.name for p in sbom_dir.glob("*.cdx.json")) if sbom_dir.is_dir() else []
    want = f"trobar-{version}.apk.cdx.json"
    if found != [want]:
        return [f"expected only {want} in {sbom_dir}, found {found or 'nothing'}"]
    try:
        bom = json.loads((sbom_dir / want).read_text())
    except ValueError as e:
        return [f"{want} is not JSON: {e}"]

    out = []
    if bom.get("specVersion") != SPEC:
        out.append(f"specVersion is {bom.get('specVersion')!r}, not {SPEC!r}")
    app = (bom.get("metadata") or {}).get("component") or {}
    if (app.get("name"), app.get("version")) != ("trobar", version):
        out.append(f"describes {app.get('name')!r} {app.get('version')!r}, not 'trobar' {version!r}")

    components = bom.get("components") or []
    if not components:
        out.append("no components")
    unversioned = sorted(c.get("name", "?") for c in components
                         if not c.get("version") or c.get("version") == "unspecified")
    if unversioned:
        out.append(f"components with no version: {', '.join(unversioned)}")

    nesting = sorted(c.get("name", "?") for c in components if c.get("components"))
    if nesting:
        out.append(f"components that nest others: {', '.join(nesting)}")
    coordinates = [f"{c.get('group')}:{c.get('name')}:{c.get('version')}" for c in components]
    listed = set(coordinates)
    twice = sorted(c for c in listed if coordinates.count(c) > 1)
    if twice:
        out.append(f"listed more than once: {', '.join(twice)}")
    pinned = locked(root / "app" / "gradle.lockfile")
    if not pinned:
        out.append(f"app/gradle.lockfile pins nothing for {CONFIG}")
    missing = sorted(pinned - listed)
    extra = sorted(c for c in listed - pinned if c.rsplit(":", 1)[0] not in VENDORED)
    if missing:
        out.append(f"locked for {CONFIG} but not in the SBOM: {', '.join(missing)}")
    if extra:
        out.append(f"in the SBOM but not locked for {CONFIG}: {', '.join(extra)}")
    for key, md in VENDORED.items():
        entries = [c for c in components if f"{c.get('group')}:{c.get('name')}" == key]
        url, wanted, licence = upstream(root / md)
        if len(entries) != 1:
            out.append(f"{key}: listed {len(entries)} times, not once")
            continue
        c = entries[0]
        if c.get("version") != wanted:
            out.append(f"{key}: version {c.get('version')!r}, not {wanted!r} as {md} says")
        ids = [(lic.get("license") or {}).get("id") for lic in c.get("licenses") or []]
        refs = [r.get("url") for r in c.get("externalReferences") or [] if r.get("type") == "vcs"]
        if ids != [licence]:
            out.append(f"{key}: licence {ids}, not [{licence!r}] as {VENDORED[key]} says")
        if refs != [url]:
            out.append(f"{key}: source {refs}, not [{url!r}] as {VENDORED[key]} says")
    if not out:
        print(f"OK {want}: CycloneDX {SPEC}, {len(components)} components, "
              f"{len(pinned)} locked for {CONFIG} and {len(VENDORED)} vendored")
    return out


def main(argv: list[str]) -> int:
    if len(argv) != 2:
        print(__doc__)
        return 2
    found = problems(pathlib.Path(argv[1]), pathlib.Path("."))
    for problem in found:
        print(f"SBOM: {problem}")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
