"""Download the official roster's hero icons for local draft recognition.

Run: python scripts/sync_official_hero_icons.py
The images are cached in data/official_hero_icons and reused by the detector.
"""
from __future__ import annotations

import concurrent.futures
from pathlib import Path

import cv2
import numpy as np

from scrape_hero_skins import fetch_official_roster, http_get, slugify


ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT / "data" / "official_hero_icons"


def _download(row: dict[str, str]) -> tuple[str, str]:
    slug = slugify(row["name"])
    target = OUTPUT / f"{slug}.png"
    if target.exists():
        return slug, "cached"
    raw = http_get(row["official_icon_url"])
    image = cv2.imdecode(np.frombuffer(raw, dtype=np.uint8), cv2.IMREAD_COLOR)
    if image is None or min(image.shape[:2]) < 64:
        raise ValueError(f"Invalid official icon for {row['name']}")
    temporary = target.with_suffix(".tmp.png")
    if not cv2.imwrite(str(temporary), image):
        raise OSError(f"Could not write {temporary}")
    temporary.replace(target)
    return slug, "downloaded"


def main() -> None:
    OUTPUT.mkdir(parents=True, exist_ok=True)
    roster = fetch_official_roster()
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        results = list(pool.map(_download, roster))
    print(f"Official roster: {len(roster)} heroes; "
          f"downloaded {sum(state == 'downloaded' for _, state in results)}, "
          f"cached {sum(state == 'cached' for _, state in results)}")


if __name__ == "__main__":
    main()
