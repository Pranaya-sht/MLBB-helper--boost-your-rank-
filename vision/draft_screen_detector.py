"""Conservative portrait suggestions for the Pad 6 MLBB draft layout.

Only the ban strip and locked-pick slots are inspected. The hero selection grid
is deliberately excluded. Suggestions always require confirmation in Android.
"""
from __future__ import annotations

import hashlib
import re
from pathlib import Path
from typing import Any

import cv2
import numpy as np


ROOT = Path(__file__).resolve().parents[1]
TEMPLATE_ROOT = ROOT / "data" / "vision_dataset" / "templates"
SEED_ROOT = ROOT / "data" / "draft_seed_templates"
OFFICIAL_ROOT = ROOT / "data" / "official_hero_icons"
CURRENT_ROOT = ROOT / "data" / "current_hero_icons"
CACHE_PATH = ROOT / "models" / "hero_icon_embeddings.npz"

BAN_X = (0.035, 0.093, 0.151, 0.207, 0.265, 0.735, 0.793, 0.850, 0.908, 0.965)
PICK_Y = (0.205, 0.345, 0.490, 0.630, 0.770)


def _slots() -> list[tuple[str, float, float, float]]:
    slots = [("ban", x, 0.085, 0.022) for x in BAN_X]
    slots += [("ally", 0.050, y, 0.025) for y in PICK_Y]
    slots += [("enemy", 0.950, y, 0.030) for y in PICK_Y]
    return slots


def _tensor(image: np.ndarray):
    import torch

    rgb = cv2.cvtColor(cv2.resize(image, (224, 224)), cv2.COLOR_BGR2RGB)
    normalized = rgb.astype(np.float32) / 255.0
    normalized = (normalized - np.array([0.485, 0.456, 0.406])) / np.array(
        [0.229, 0.224, 0.225]
    )
    return torch.from_numpy(normalized.transpose(2, 0, 1)).float()


def _hero_slug(name: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", name.lower().replace("'", "").replace(".", "")).strip("_")


def _filled_ban_slot(frame: np.ndarray, x: float) -> bool:
    """The empty '?' token is flat; portraits have much more internal detail."""
    height, width = frame.shape[:2]
    radius = int(0.018 * width)
    cx, cy = int(x * width), int(0.085 * height)
    crop = frame[cy - radius : cy + radius, cx - radius : cx + radius]
    gray = cv2.cvtColor(crop, cv2.COLOR_BGR2GRAY)
    mask = np.zeros(gray.shape, np.uint8)
    cv2.circle(mask, (radius, radius), int(0.75 * radius), 255, -1)
    return float(gray[mask > 0].std()) >= 18.0


def _is_draft_layout(frame: np.ndarray) -> bool:
    """Recognize the Pad 6's blue-left/red-right strip below the ban icons."""
    height, width = frame.shape[:2]
    y = int(0.12 * height)
    left = frame[y - 2 : y + 3, int(0.02 * width) : int(0.28 * width)]
    right = frame[y - 2 : y + 3, int(0.72 * width) : int(0.98 * width)]
    left_blue = np.median(left[:, :, 0].astype(np.int16) - left[:, :, 2])
    right_red = np.median(right[:, :, 2].astype(np.int16) - right[:, :, 0])
    return bool(left_blue > 45 and right_red > 12)


class DraftScreenDetector:
    def __init__(self):
        import torch

        torch.set_num_threads(min(4, torch.get_num_threads()))
        hub = Path(torch.hub.get_dir())
        code = hub / "facebookresearch_dinov2_main"
        weights = hub / "checkpoints" / "dinov2_vits14_pretrain.pth"
        if not code.exists() or not weights.exists():
            raise FileNotFoundError("DINOv2 vision model is not installed locally")
        self.model = torch.hub.load(str(code), "dinov2_vits14", source="local", pretrained=False)
        self.model.load_state_dict(torch.load(weights, map_location="cpu", weights_only=False))
        self.model.eval()

        self.paths = (
            sorted(TEMPLATE_ROOT.glob("heroes/*.png"))
            + sorted(TEMPLATE_ROOT.glob("skins/*.png"))
            + sorted(SEED_ROOT.glob("*.png"))
            + sorted(OFFICIAL_ROOT.glob("*.png"))
            + sorted(CURRENT_ROOT.glob("*.png"))
        )
        if not self.paths:
            raise FileNotFoundError("Hero portrait templates are missing")
        self.names = [path.stem.split("__", 1)[0] for path in self.paths]
        signature = np.array(
            [
                f"{path.relative_to(ROOT)}:{hashlib.sha256(path.read_bytes()).hexdigest()}"
                for path in self.paths
            ]
        )
        if CACHE_PATH.exists():
            with np.load(CACHE_PATH) as cache:
                cached_signature = cache["signature"]
                cached_features = cache["features"]
                if np.array_equal(cached_signature, signature):
                    self.features = torch.from_numpy(cached_features)
                else:
                    self.features = self._build_features(
                        signature, cached_signature, cached_features
                    )
        else:
            self.features = self._build_features(signature)

        import json

        heroes = json.loads((ROOT / "data" / "heroes.json").read_text(encoding="utf-8"))
        self.display_names = {}
        for row in heroes:
            slug = _hero_slug(row["name"])
            if slug not in self.display_names or "_" not in row["name"]:
                self.display_names[slug] = row["name"]
        self.supported_heroes = len(set(self.names))

    def _build_features(
        self,
        signature: np.ndarray,
        cached_signature: np.ndarray | None = None,
        cached_features: np.ndarray | None = None,
    ):
        import torch
        import torch.nn.functional as functional

        # A new portrait should only require one embedding, not a full rebuild.
        prior = {}
        if cached_signature is not None and cached_features is not None:
            prior = {
                str(value).rsplit(":", 1)[-1]: torch.from_numpy(feature)
                for value, feature in zip(cached_signature, cached_features)
            }
        features = [prior.get(str(value).rsplit(":", 1)[-1]) for value in signature]
        missing = [index for index, feature in enumerate(features) if feature is None]
        with torch.no_grad():
            for offset in range(0, len(missing), 24):
                indices = missing[offset : offset + 24]
                icons = [_tensor(cv2.imread(str(self.paths[index]))) for index in indices]
                batch = functional.normalize(self.model(torch.stack(icons)), dim=1)
                for index, feature in zip(indices, batch):
                    features[index] = feature
        result = torch.stack(features)
        CACHE_PATH.parent.mkdir(parents=True, exist_ok=True)
        np.savez_compressed(CACHE_PATH, signature=signature, features=result.numpy())
        return result

    def detect(self, frame: np.ndarray) -> list[dict[str, Any]]:
        import torch
        import torch.nn.functional as functional

        height, width = frame.shape[:2]
        if not 1.5 <= width / height <= 1.9:
            return []
        # Character cards on the loading screen can resemble the ten ban
        # portraits. Require the blue/red draft strip before classifying slots.
        if not _is_draft_layout(frame):
            return []
        slots = _slots()
        crops = []
        for _, x, y, relative_radius in slots:
            cx, cy, radius = int(x * width), int(y * height), int(relative_radius * width)
            crop = frame[max(0, cy - radius) : cy + radius, max(0, cx - radius) : min(width, cx + radius)]
            crops.append(_tensor(crop))
        with torch.no_grad():
            queries = functional.normalize(self.model(torch.stack(crops)), dim=1)
        similarities = (queries @ self.features.T).numpy()
        found = []
        for slot_number, ((side, x, y, _), row) in enumerate(zip(slots, similarities)):
            if side == "ban" and not _filled_ban_slot(frame, x):
                continue
            by_hero: dict[str, float] = {}
            for name, score in zip(self.names, row):
                by_hero[name] = max(float(score), by_hero.get(name, -1.0))
            ranked = sorted(by_hero.items(), key=lambda pair: pair[1], reverse=True)
            (slug, best), (_, second) = ranked[:2]
            # Large pick portraits often show a skin that differs from the
            # reference icon. Every proposed name still needs human review.
            min_score, min_margin = (0.60, 0.055) if side == "ban" else (0.80, 0.04)
            if side != "ban" and best < 0.56:
                continue
            strong = best >= min_score and best - second >= min_margin
            # Avoid inventing a name for a portrait unlike the local references.
            hero = self.display_names.get(slug, "") if best >= 0.60 else ""
            alternatives = [
                self.display_names[name]
                for name, score in ranked[:3]
                if name in self.display_names and score >= 0.45
                and self.display_names[name] != hero
            ]
            found.append({
                "hero": hero,
                "confidence": round(best, 3),
                "side": side,
                "team": "blue" if x < 0.5 else "red",
                "slot": (slot_number % 5) + 1,
                "x": x,
                "y": y,
                "review_needed": not strong or not hero,
                "alternatives": alternatives,
            })

        # One hero cannot occupy two draft slots. Preserve the stronger match
        # and leave the other slot editable instead of claiming both are right.
        best_by_hero: dict[str, dict[str, Any]] = {}
        for detection in found:
            hero = detection["hero"]
            if not hero:
                continue
            prior = best_by_hero.get(hero)
            if prior is None or detection["confidence"] > prior["confidence"]:
                best_by_hero[hero] = detection
        for detection in found:
            hero = detection["hero"]
            if hero and best_by_hero[hero] is not detection:
                detection["alternatives"] = [hero] + detection["alternatives"]
                detection["hero"] = ""
                detection["review_needed"] = True
        return found


_detector: DraftScreenDetector | None = None


def detect_draft_screen(frame: np.ndarray) -> tuple[list[dict[str, Any]], int]:
    global _detector
    if _detector is None:
        _detector = DraftScreenDetector()
    return _detector.detect(frame), _detector.supported_heroes
