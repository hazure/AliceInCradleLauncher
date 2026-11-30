#!/usr/bin/env python3
"""Validate catalog.json against the AICL catalog v2 specification."""

import datetime
import json
import re
import sys
from pathlib import Path

ALLOWED_CATEGORIES = {
    "MOD",
    "DRIVER_PACK",
    "AICP",
    "VANILLA_GAME",
    "MODPACK",
    "PYTHON",
}
ALLOWED_CHANNELS = {"STABLE", "BETA"}
ALLOWED_SOURCE_TYPES = {"NETDISK", "OFFICIAL_WEB", "MIRROR_WEB", "GITHUB", "GITEE"}
ALLOWED_ORIGIN_TYPES = {"ORIGINAL", "REPOST"}

REQUIRED_ITEM_FIELDS = (
    "id",
    "name",
    "version",
    "category",
    "channel",
    "sourceType",
    "originType",
    "license",
    "author",
    "releaseDate",
)

SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
URL_RE = re.compile(r"^https?://\S+$")


def _validate_iso_datetime(value: str, field_name: str, errors: list[str]) -> None:
    if not isinstance(value, str) or not value.strip():
        errors.append(f"{field_name}: must be a non-empty ISO-8601 string")
        return
    normalized = value.strip()
    if normalized.endswith("Z"):
        normalized = normalized[:-1] + "+00:00"
    try:
        datetime.datetime.fromisoformat(normalized)
    except ValueError as exc:
        errors.append(f"{field_name}: invalid ISO-8601 timestamp '{value}' ({exc})")


def _validate_release_date(value: str, prefix: str, errors: list[str]) -> None:
    if not isinstance(value, str) or not value.strip():
        errors.append(f"{prefix}.releaseDate: must be non-empty ISO-8601 date")
        return
    raw = value.strip()
    normalized = raw[:-1] + "+00:00" if raw.endswith("Z") else raw
    try:
        datetime.date.fromisoformat(raw)
        return
    except ValueError:
        pass
    try:
        datetime.datetime.fromisoformat(normalized)
    except ValueError as exc:
        errors.append(f"{prefix}.releaseDate: invalid ISO-8601 date '{value}' ({exc})")


def _validate_optional_url(item: dict, key: str, prefix: str, errors: list[str]) -> None:
    val = item.get(key)
    if val is None or (isinstance(val, str) and val.strip() == ""):
        return
    if not isinstance(val, str) or not URL_RE.match(val.strip()):
        errors.append(f"{prefix}.{key}: must be a valid http:// or https:// URL when provided")


def validate_catalog(data: dict) -> list[str]:
    errors: list[str] = []
    if not isinstance(data, dict):
        return ["root: must be a JSON object"]

    if data.get("schemaVersion") != 2:
        errors.append(f"schemaVersion: expected 2, got {data.get('schemaVersion')!r}")

    _validate_iso_datetime(data.get("updatedAt", ""), "updatedAt", errors)

    items = data.get("items")
    if not isinstance(items, list) or len(items) == 0:
        errors.append("items: must be a non-empty array")
        return errors

    seen_ids: set[str] = set()
    for idx, item in enumerate(items):
        prefix = f"items[{idx}]"
        if not isinstance(item, dict):
            errors.append(f"{prefix}: must be a JSON object")
            continue

        for req in REQUIRED_ITEM_FIELDS:
            val = item.get(req)
            if not isinstance(val, str) or not val.strip():
                errors.append(f"{prefix}.{req}: required non-empty string")

        item_id = item.get("id")
        if isinstance(item_id, str) and item_id.strip():
            clean_id = item_id.strip()
            if clean_id in seen_ids:
                errors.append(f"{prefix}.id: duplicate id '{clean_id}'")
            seen_ids.add(clean_id)

        category = item.get("category")
        if isinstance(category, str) and category not in ALLOWED_CATEGORIES:
            errors.append(f"{prefix}.category: invalid value '{category}', expected one of {sorted(ALLOWED_CATEGORIES)}")

        channel = item.get("channel")
        if isinstance(channel, str) and channel not in ALLOWED_CHANNELS:
            errors.append(f"{prefix}.channel: invalid value '{channel}', expected one of {sorted(ALLOWED_CHANNELS)}")

        source_type = item.get("sourceType")
        if isinstance(source_type, str) and source_type not in ALLOWED_SOURCE_TYPES:
            errors.append(
                f"{prefix}.sourceType: invalid value '{source_type}', expected one of {sorted(ALLOWED_SOURCE_TYPES)}"
            )

        origin_type = item.get("originType")
        if isinstance(origin_type, str) and origin_type not in ALLOWED_ORIGIN_TYPES:
            errors.append(
                f"{prefix}.originType: invalid value '{origin_type}', expected one of {sorted(ALLOWED_ORIGIN_TYPES)}"
            )

        _validate_release_date(item.get("releaseDate", ""), prefix, errors)

        sha256 = item.get("sha256")
        if sha256 is not None and str(sha256).strip() != "":
            if not isinstance(sha256, str) or not SHA256_RE.match(sha256.strip()):
                errors.append(f"{prefix}.sha256: must be 64 hexadecimal characters")

        size_bytes = item.get("sizeBytes")
        if size_bytes is not None and (not isinstance(size_bytes, int) or isinstance(size_bytes, bool) or size_bytes < 0):
            errors.append(f"{prefix}.sizeBytes: must be a non-negative integer")

        for url_key in ("iconUrl", "downloadUrl", "sourceUrl", "originalUrl"):
            _validate_optional_url(item, url_key, prefix, errors)

        for list_key in ("tags", "compatibleGameVersions"):
            val = item.get(list_key)
            if val is not None and (not isinstance(val, list) or not all(isinstance(x, str) for x in val)):
                errors.append(f"{prefix}.{list_key}: must be an array of strings")

    return errors


def main(argv: list[str]) -> int:
    target = Path(argv[1]) if len(argv) > 1 else Path(__file__).resolve().parent.parent / "catalog.json"
    if not target.is_file():
        print(f"[FAIL] Catalog file not found: {target}", file=sys.stderr)
        return 1
    try:
        payload = json.loads(target.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"[FAIL] Failed reading/parsing {target}: {exc}", file=sys.stderr)
        return 1

    errors = validate_catalog(payload)
    if errors:
        print(f"[FAIL] {target} failed catalog v2 validation ({len(errors)} error(s)):", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(f"[OK] {target} passed catalog v2 validation ({len(payload.get('items', []))} item(s))")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
