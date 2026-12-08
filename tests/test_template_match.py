import numpy as np
import cv2

import vision.template_match as template_match
from vision.template_match import TemplateMatcher


def test_missing_templates_do_not_produce_mock_detections():
    matcher = TemplateMatcher.__new__(TemplateMatcher)
    matcher.templates = {"heroes": {}, "items": {}, "objectives": {}}
    frame = np.zeros((32, 32, 3), dtype=np.uint8)

    assert matcher.detect_active_elements(frame, "heroes") == []
    assert matcher.detect_active_elements(frame, "items") == []
    assert matcher.detect_active_elements(frame, "objectives") == []


def test_scraped_heroes_do_not_hide_reference_items(tmp_path, monkeypatch):
    vision_templates = tmp_path / "vision"
    hero_dir = vision_templates / "heroes"
    hero_dir.mkdir(parents=True)
    reference_dir = tmp_path / "reference"
    item_dir = reference_dir / "items"
    item_dir.mkdir(parents=True)
    icon = np.full((16, 16, 3), 127, dtype=np.uint8)
    assert cv2.imwrite(str(hero_dir / "tigreal.png"), icon)
    assert cv2.imwrite(str(item_dir / "dominance_ice.png"), icon)
    monkeypatch.setattr(template_match, "VISION_TEMPLATES", str(vision_templates))
    monkeypatch.setattr(template_match, "CATALOG_PATH", str(tmp_path / "missing.json"))

    matcher = TemplateMatcher(reference_dir=str(reference_dir))

    assert "tigreal" in matcher.templates["heroes"]
    assert "dominance_ice" in matcher.templates["items"]

    replay_matcher = TemplateMatcher(
        reference_dir=str(reference_dir), load_hero_templates=False
    )
    assert replay_matcher.templates["heroes"] == {}
    assert "dominance_ice" in replay_matcher.templates["items"]
