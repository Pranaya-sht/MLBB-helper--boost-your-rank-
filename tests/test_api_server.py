from fastapi.testclient import TestClient
import base64
import cv2
import numpy as np

from api_server import app
import api_server

client = TestClient(app)


def test_health():
    res = client.get("/health")
    assert res.status_code == 200
    body = res.json()
    assert body["ok"] is True
    assert body["heroes"] > 0


def test_draft_advice_includes_win_model_fields():
    res = client.post(
        "/draft-advice",
        json={
            "allies": ["Tigreal", "Khufra", "Mathilda"],
            "enemies": ["Layla", "Claude", "Wanwan"],
            "banned": ["Fanny"],
            "enemy_items": [],
            "first_pick_side": "blue",
        },
    )
    assert res.status_code == 200
    body = res.json()
    assert "win_probability" in body
    assert "hero_contributions" in body
    assert "synergy_chips" in body
    assert "counter_chips" in body
    assert "disclaimer" in body
    assert "tournament" in body["disclaimer"].lower() or "ladder" in body["disclaimer"].lower()
    provenance = body["data_provenance"]
    assert provenance["tournament_data_through"] == "2023-12-17"
    assert "2023-12-17" in body["disclaimer"]
    # An unvalidated model must not present a precise win percentage.
    if body.get("scoring_source") == "win_model":
        if provenance["win_probability_validated"]:
            assert 0.0 <= float(body["win_probability"]) <= 1.0
        else:
            assert body["win_probability"] is None
        assert isinstance(body["hero_contributions"], list)


def test_draft_advice_does_not_recompute_draft(monkeypatch):
    if api_server.live_coach is None:
        return
    monkeypatch.setattr(api_server.live_coach, "advise", lambda **kwargs: (_ for _ in ()).throw(AssertionError("duplicate analysis")))
    res = client.post("/draft-advice", json={"allies": ["Tigreal"], "enemies": ["Layla"]})
    assert res.status_code == 200
    assert res.json()["pick_recommendations"]


def test_draft_advice_recommends_available_heroes_for_red_first_pick():
    res = client.post(
        "/draft-advice",
        json={
            "allies": ["Tigreal"],
            "enemies": ["Layla"],
            "banned": ["Fanny"],
            "first_pick_side": "red",
        },
    )
    assert res.status_code == 200
    body = res.json()
    assert body["pick_recommendations"]
    assert body["ban_recommendations"]
    suggested = {row["hero"] for row in body["pick_recommendations"]}
    assert suggested.isdisjoint({"Tigreal", "Layla", "Fanny"})


def test_draft_advice_rejects_duplicate_and_unknown_heroes():
    duplicate = client.post(
        "/draft-advice", json={"allies": ["Tigreal"], "enemies": ["Tigreal"]}
    )
    unknown = client.post(
        "/draft-advice", json={"allies": ["Not A Hero"]}
    )
    assert duplicate.status_code == 422
    assert unknown.status_code == 422


def test_detect_draft_requires_confirmation_and_rejects_bad_image(monkeypatch):
    from vision import draft_screen_detector

    monkeypatch.setattr(
        draft_screen_detector,
        "detect_draft_screen",
        lambda frame: ([{"hero": "Gloo", "side": "ban", "confidence": 0.8}], 55),
    )
    success, encoded = cv2.imencode(".png", np.zeros((20, 32, 3), dtype=np.uint8))
    assert success
    image = base64.b64encode(encoded.tobytes()).decode("ascii")
    response = client.post("/detect-draft", json={"image_base64": image})
    assert response.status_code == 200
    assert response.json()["confirmation_required"] is True
    assert response.json()["detections"][0]["hero"] == "Gloo"

    bad = client.post("/detect-draft", json={"image_base64": "invalid image"})
    assert bad.status_code == 422
