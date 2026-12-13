#!/usr/bin/env python3
"""Extract the release notes for one version from CHANGELOG.md.

The release workflow uses this text three times, so users see the same wording
everywhere: the GitHub release notes, the Hangar version changelog and the
Modrinth version changelog. A missing or empty section is a hard error - a
release without release notes is worse than a failed release.

Usage:
    python3 scripts/release_notes.py --version 1.0.0            # print
    python3 scripts/release_notes.py --version 1.0.0 -o notes.md # write
    python3 scripts/release_notes.py --check                    # validate manifest version
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_CHANGELOG = ROOT / "CHANGELOG.md"
DEFAULT_MANIFEST = ROOT / "template-manifest.json"

HEADING = re.compile(r"^##\s*\[?(?P<version>\d+\.\d+\.\d+)\]?(?P<rest>.*)$", re.MULTILINE)
MIN_NOTES_LENGTH = 40


class ReleaseNotesError(RuntimeError):
    """CHANGELOG.md has no usable section for the requested version."""


def section(version: str, text: str) -> str:
    """Return the notes body for ``version`` or raise :class:`ReleaseNotesError`."""
    headings = list(HEADING.finditer(text))
    for index, heading in enumerate(headings):
        if heading.group("version") != version:
            continue
        end = headings[index + 1].start() if index + 1 < len(headings) else len(text)
        body = text[heading.end():end]
        body = re.sub(r"^\[[^\]]+\]:\s*\S+\s*$", "", body, flags=re.MULTILINE)  # link definitions
        body = body.strip()
        if not body:
            raise ReleaseNotesError(f"CHANGELOG.md section [{version}] is empty")
        if len(body) < MIN_NOTES_LENGTH or "\n- " not in "\n" + body:
            raise ReleaseNotesError(
                f"CHANGELOG.md section [{version}] is too thin; describe the changes as a bullet list"
            )
        return body + "\n"
    available = ", ".join(heading.group("version") for heading in headings) or "none"
    raise ReleaseNotesError(
        f"CHANGELOG.md has no '## [{version}]' section (sections found: {available}); "
        "add the release notes before tagging"
    )


def notes_for(version: str, changelog: Path = DEFAULT_CHANGELOG) -> str:
    try:
        text = changelog.read_text(encoding="utf-8")
    except OSError as error:
        raise ReleaseNotesError(f"cannot read {changelog}: {error}") from error
    return section(version, text)


def manifest_version(manifest: Path = DEFAULT_MANIFEST) -> str:
    try:
        data = json.loads(manifest.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise ReleaseNotesError(f"cannot read {manifest}: {error}") from error
    try:
        return str(data["template"]["version"])
    except (KeyError, TypeError) as error:
        raise ReleaseNotesError(f"{manifest} has no template.version") from error


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", help="semantic version whose section should be extracted")
    parser.add_argument("--changelog", type=Path, default=DEFAULT_CHANGELOG)
    parser.add_argument("-o", "--output", type=Path, help="write the notes to this file instead of stdout")
    parser.add_argument(
        "--check",
        action="store_true",
        help="only verify that template-manifest.json's version has notes",
    )
    args = parser.parse_args(argv)

    try:
        if args.check:
            version = args.version or manifest_version()
            notes_for(version, args.changelog)
            print(f"CHANGELOG.md has release notes for {version}")
            return 0
        if not args.version:
            parser.error("--version is required unless --check is used")
        notes = notes_for(args.version, args.changelog)
    except ReleaseNotesError as error:
        print(f"release notes: error: {error}", file=sys.stderr)
        return 2

    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(notes, encoding="utf-8")
        print(f"wrote {len(notes)} characters of release notes to {args.output}")
    else:
        sys.stdout.write(notes)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
