#!/usr/bin/env python3
"""Backfill a published version's changelog from CHANGELOG.md.

Releases already carry the notes automatically (``release.yml`` extracts the
section and passes it to both publishers). This helper exists for versions that
were published before that wiring existed, or whose notes were wrong: it reads
the same ``CHANGELOG.md`` section and compares it with what the platform shows.

* Modrinth: ``PATCH /v2/version/{id}`` accepts a new ``changelog`` - but only once the project is
  approved: while a project is under review every read/edit route answers 404 (verified on 1.0.0,
  ``YtOsCTk5``, both with and without the token), so the backfill cannot run before approval.
* Hangar: the public API has no endpoint to edit a published version's changelog
  (``PATCH``/``POST`` on the version path answer 405), so this script only reports
  the text to paste in the web UI instead of pretending to fix it.

Dry-run is the default; ``--apply`` writes. Idempotent: matching content is a no-op.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from release_notes import DEFAULT_CHANGELOG, ReleaseNotesError, notes_for  # noqa: E402

MODRINTH_API = "https://api.modrinth.com/v2"
USER_AGENT = "OrzMC/PluginTemplate version-changelog"


def http_request_json(method: str, url: str, token: str | None, payload: dict | None) -> tuple[int, dict | None]:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"User-Agent": USER_AGENT, "Accept": "application/json"}
    if data is not None:
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = token
    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            body = response.read().decode("utf-8", errors="replace")
            return response.status, json.loads(body) if body.strip() else None
    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(body) if body.strip() else None
        except json.JSONDecodeError:
            parsed = None
        return error.code, parsed
    except urllib.error.URLError as error:
        raise RuntimeError(f"cannot reach {url}: {error.reason}") from error


def find_version(versions: list[dict], number: str) -> dict | None:
    for version in versions:
        if str(version.get("version_number")) == number:
            return version
    return None


def sync_modrinth(
    project_id: str,
    number: str,
    changelog: str,
    token: str | None,
    *,
    apply: bool,
    version_id: str | None = None,
    request_json=http_request_json,
) -> dict:
    # A project still under review answers 404 to every public read, so the caller may
    # pass the version ID printed by Minotaur and skip the (unavailable) listing.
    if version_id:
        if not apply:
            return {"platform": "modrinth", "version": number, "action": "would update (direct id)"}
        if not token:
            raise RuntimeError("MODRINTH_TOKEN is required to write a version changelog")
        status, _ = request_json("PATCH", f"{MODRINTH_API}/version/{version_id}", token, {"changelog": changelog})
        if status not in (200, 204):
            raise RuntimeError(f"Modrinth rejected the changelog update (HTTP {status})")
        return {"platform": "modrinth", "version": number, "action": f"updated {version_id}"}

    status, versions = request_json("GET", f"{MODRINTH_API}/project/{project_id}/version", None, None)
    if status != 200 or not isinstance(versions, list):
        raise RuntimeError(f"cannot list Modrinth versions (HTTP {status})")
    version = find_version(versions, number)
    if version is None:
        raise RuntimeError(f"Modrinth project {project_id} has no version {number}")
    current = (version.get("changelog") or "").strip()
    if current == changelog.strip():
        return {"platform": "modrinth", "version": number, "action": "unchanged"}
    if not apply:
        return {"platform": "modrinth", "version": number, "action": "would update"}
    if not token:
        raise RuntimeError("MODRINTH_TOKEN is required to write a version changelog")
    status, _ = request_json("PATCH", f"{MODRINTH_API}/version/{version['id']}", token, {"changelog": changelog})
    if status not in (200, 204):
        raise RuntimeError(f"Modrinth rejected the changelog update (HTTP {status})")
    return {"platform": "modrinth", "version": number, "action": "updated"}


def report_hangar(slug: str, number: str) -> dict:
    return {
        "platform": "hangar",
        "version": number,
        "action": "manual",
        "detail": (
            f"Hangar has no API to edit a published version; open "
            f"https://hangar.papermc.io/{slug}/versions/{number} and paste the notes into the changelog field"
        ),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--version", required=True, help="published version, e.g. 1.0.0")
    parser.add_argument("--changelog", type=Path, default=DEFAULT_CHANGELOG)
    parser.add_argument("--modrinth-id", default="khS9imv8")
    parser.add_argument(
        "--modrinth-version-id",
        default="",
        help="Modrinth version ID (printed by Minotaur); use it while the project is still under review",
    )
    parser.add_argument("--hangar-slug", default="PluginTemplate")
    parser.add_argument("--modrinth-token", default=None, help="defaults to $MODRINTH_TOKEN")
    parser.add_argument("--apply", action="store_true")
    parser.add_argument(
        "--tolerate-unavailable",
        action="store_true",
        help="treat a 404 (project still under review) as pending instead of an error; scheduled runs use this",
    )
    args = parser.parse_args(argv)

    try:
        notes = notes_for(args.version, args.changelog)
    except ReleaseNotesError as error:
        print(f"version changelog: error: {error}", file=sys.stderr)
        return 2

    results: list[dict] = []
    errors: list[str] = []
    try:
        results.append(
            sync_modrinth(
                args.modrinth_id,
                args.version,
                notes,
                args.modrinth_token or os.environ.get("MODRINTH_TOKEN"),
                apply=args.apply,
                version_id=args.modrinth_version_id or None,
                request_json=http_request_json,
            )
        )
    except RuntimeError as error:
        message = str(error)
        if args.tolerate_unavailable and "HTTP 404" in message:
            results.append({"platform": "modrinth", "version": args.version, "action": "pending", "detail": message})
        else:
            errors.append(message)
    results.append(report_hangar(args.hangar_slug, args.version))

    print(f"mode: {'apply' if args.apply else 'dry-run'}")
    for item in results:
        print(f"{item['platform']:8} {item['version']}: {item['action']}" + (f" — {item['detail']}" if item.get("detail") else ""))
    for error in errors:
        print(f"error: {error}", file=sys.stderr)
    if results and any(item["action"] == "manual" for item in results):
        print("\n--- changelog to paste on Hangar ---\n" + notes)
    return 2 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
