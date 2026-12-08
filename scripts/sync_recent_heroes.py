"""Add released heroes missing from the older official icon feed.

The names below are checked against the official Mobile Legends hero list.
Profile metadata and portrait icons come from MLBBDex (Mobile Legends Wiki,
CC BY-SA); see https://mlbbdex.com/en/api-doc.
Run: python scripts/sync_recent_heroes.py
"""
from __future__ import annotations

import json
import re
import urllib.request
from pathlib import Path

import cv2
import numpy as np


ROOT = Path(__file__).resolve().parents[1]
CATALOG = ROOT / "data" / "heroes.json"
ICONS = ROOT / "data" / "current_hero_icons"
NAMES = ("Hirara", "Marcel", "Sora", "Obsidia", "Zetian", "Kalea", "Lukas", "Suyou", "Zhuxin")
LANES = {"Jungle": "Jungler", "Roam": "Roamer", "Gold": "Gold Laner", "Mid": "Mid Laner", "Exp": "Exp Laner"}


def _get(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "DraftAssist/1.0"})
    with urllib.request.urlopen(request, timeout=25) as response:
        return response.read()


def main() -> None:
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    existing = {row["name"].casefold() for row in catalog}
    ICONS.mkdir(parents=True, exist_ok=True)
    added = []
    for name in NAMES:
        slug = re.sub(r"[^a-z0-9]+", "-", name.lower()).strip("-")
        icon = ICONS / f"{slug}.png"
        if name.casefold() in existing and icon.exists():
            continue
        profile = json.loads(_get(f"https://mlbbdex.com/api/v1/heroes/{slug}"))["data"]
        if profile["name"].casefold() != name.casefold():
            raise ValueError(f"Unexpected hero at {slug}: {profile['name']}")
        if not icon.exists():
            raw = _get("https://mlbbdex.com" + profile["images"]["icon"])
            image = cv2.imdecode(np.frombuffer(raw, dtype=np.uint8), cv2.IMREAD_COLOR)
            if image is None or min(image.shape[:2]) < 64:
                raise ValueError(f"Invalid icon for {name}")
            if not cv2.imwrite(str(icon), image):
                raise OSError(f"Could not write {icon}")
        if name.casefold() not in existing:
            catalog.append({
                "name": name,
                "role": LANES.get(profile["lanes"][0], profile["lanes"][0]) if profile.get("lanes") else "",
                "damage_type": profile.get("damageType", ""),
                "counters": [],
                "synergies": [],
                "tags": list(dict.fromkeys(tag.lower() for tag in profile.get("roles", []) + profile.get("specialties", []))),
            })
            existing.add(name.casefold())
            added.append(name)
    if added:
        # Keep the repository's existing CRLF formatting and alphabetical order.
        catalog.sort(key=lambda row: row["name"].casefold())
        newline = "\r\n" if b"\r\n" in CATALOG.read_bytes() else "\n"
        CATALOG.write_bytes((json.dumps(catalog, ensure_ascii=False, indent=2) + "\n").replace("\n", newline).encode("utf-8"))
    print(f"Added {len(added)} heroes: {', '.join(added) if added else 'none'}; {len(list(ICONS.glob('*.png')))} current icons")


if __name__ == "__main__":
    main()
