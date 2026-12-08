"""
FastAPI backend for Draft Assist Overlay.

Run:
  .\\.venv\\Scripts\\uvicorn.exe api_server:app --host 0.0.0.0 --port 8000
"""
from __future__ import annotations

import csv
import base64
import binascii
from pathlib import Path
from typing import Any, Dict, List, Optional

from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from pydantic import BaseModel, Field

from core.draft_analyzer import DraftAnalyzer
from core.item_analyzer import ItemAnalyzer
from core.live_coach import LiveCoach
from core.models import DraftState

app = FastAPI(
    title="MLBB Match Analyst API",
    version="2.0.0",
    description="Draft advice backed by tournament win model + catalogs",
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

draft_anal = DraftAnalyzer()
item_anal = ItemAnalyzer()
try:
    live_coach = LiveCoach()
except Exception:
    live_coach = None


def _tournament_data_through() -> Optional[str]:
    games_path = (
        Path(__file__).resolve().parent
        / "data"
        / "data-20260810T160518Z-1-001"
        / "data"
        / "consolidated_game_data.csv"
    )
    if not games_path.exists():
        return None
    with games_path.open(newline="", encoding="utf-8") as games_file:
        dates = (
            row["date"]
            for row in csv.DictReader(games_file)
            if len(row.get("date", "")) == 8 and row["date"].isdigit()
        )
        latest = max(dates, default=None)
    return f"{latest[:4]}-{latest[4:6]}-{latest[6:]}" if latest else None


TOURNAMENT_DATA_THROUGH = _tournament_data_through()


def _win_probability_validated() -> bool:
    model = draft_anal._get_win_model()
    if model is None:
        return False
    metrics = model.schema.get("metrics", {})
    loss = metrics.get("heldout_log_loss")
    baseline = metrics.get("coinflip_baseline_log_loss")
    return loss is not None and baseline is not None and float(loss) < float(baseline)


class DraftAdviceRequest(BaseModel):
    allies: List[str] = Field(default_factory=list)
    enemies: List[str] = Field(default_factory=list)
    banned: List[str] = Field(default_factory=list)
    enemy_items: List[str] = Field(default_factory=list)
    first_pick_side: str = "blue"


class DraftScreenRequest(BaseModel):
    image_base64: str


@app.post("/detect-draft")
def detect_draft(payload: DraftScreenRequest) -> Dict[str, Any]:
    if len(payload.image_base64) > 8_000_000:
        raise HTTPException(status_code=413, detail="Screen image is too large")
    try:
        import cv2
        import numpy as np
        from vision.draft_screen_detector import detect_draft_screen

        image_bytes = base64.b64decode(payload.image_base64, validate=True)
        frame = cv2.imdecode(np.frombuffer(image_bytes, dtype=np.uint8), cv2.IMREAD_COLOR)
        if frame is None:
            raise ValueError("Unable to decode screen image")
        detections, supported = detect_draft_screen(frame)
    except (ValueError, binascii.Error) as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc
    except FileNotFoundError as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    return {
        "detections": detections,
        "supported_heroes": supported,
        "confirmation_required": True,
    }


@app.get("/health")
def health() -> Dict[str, Any]:
    return {
        "ok": True,
        "heroes": len(draft_anal.heroes_db),
        "items": len(item_anal.items_db),
        "win_model": draft_anal._get_win_model() is not None,
    }


@app.get("/heroes")
def list_heroes() -> Dict[str, Any]:
    heroes = sorted(draft_anal.heroes_db.keys())
    return {"heroes": heroes, "count": len(heroes)}


@app.post("/draft-advice")
def draft_advice(payload: DraftAdviceRequest) -> Dict[str, Any]:
    if len(payload.allies) > 5 or len(payload.enemies) > 5 or len(payload.banned) > 10:
        raise HTTPException(status_code=422, detail="Draft exceeds pick or ban limits")
    drafted = payload.allies + payload.enemies + payload.banned
    if len({name.casefold() for name in drafted}) != len(drafted):
        raise HTTPException(status_code=422, detail="A hero can appear only once in a draft")
    unknown = [name for name in drafted if name not in draft_anal.heroes_db]
    if unknown:
        raise HTTPException(status_code=422, detail=f"Unknown hero: {unknown[0]}")
    if payload.first_pick_side not in {"blue", "red"}:
        raise HTTPException(status_code=422, detail="first_pick_side must be blue or red")
    state = DraftState(allies=payload.allies, enemies=payload.enemies)
    analysis = draft_anal.analyze_draft(state, first_pick_side=payload.first_pick_side)
    items = item_anal.suggest_counters(
        enemy_heroes=payload.enemies,
        enemy_items=payload.enemy_items,
    )

    ban_recs: List[Dict[str, Any]] = []
    pick_recs: List[Dict[str, Any]] = []
    if live_coach is not None:
        ban_recs = live_coach.recommend_bans(
            payload.allies, payload.enemies, payload.banned
        )
        pick_recs = live_coach.recommend_picks(
            payload.allies, payload.enemies, payload.banned
        )

    # Normalize low-confidence pair chips for the overlay
    synergy_chips = []
    for detail in analysis.get("synergy_details", [])[:12]:
        synergy_chips.append(
            {
                "text": detail,
                "low_confidence": "limited data" in detail.lower(),
            }
        )
    counter_chips = []
    for detail in analysis.get("counter_details", [])[:12]:
        counter_chips.append(
            {
                "text": detail,
                "low_confidence": "limited data" in detail.lower(),
            }
        )

    suggested_item = items[0] if items else None

    probability_validated = _win_probability_validated()
    provenance = {
        "tournament_data_through": TOURNAMENT_DATA_THROUGH,
        "rank_source": live_coach.rank_meta.get("source") if live_coach else None,
        "rank_snapshot_created_at": live_coach.rank_meta.get("updated_at") if live_coach else None,
        "win_probability_validated": probability_validated,
    }
    disclaimer = analysis.get("disclaimer") or "Modeled from tournament draft data; ladder meta may differ"
    if TOURNAMENT_DATA_THROUGH:
        disclaimer += f". Tournament matches through {TOURNAMENT_DATA_THROUGH}"
    if not probability_validated:
        disclaimer += ". Win percentage withheld: held-out model log loss did not beat baseline"
    disclaimer += ". Pick and ban suggestions are heuristic"
    model = draft_anal._get_win_model()
    if model is not None:
        unmodeled = [name for name in payload.allies + payload.enemies if name not in model.hero_index]
        if unmodeled:
            disclaimer += f". Limited tournament model data for: {', '.join(unmodeled)}"

    return {
        "win_probability": analysis.get("win_probability") if probability_validated else None,
        "hero_contributions": analysis.get("hero_contributions", []),
        "pair_contributions": analysis.get("pair_contributions", []),
        "synergy_score": analysis.get("synergy_score"),
        "counter_score": analysis.get("counter_score"),
        "overall_score": analysis.get("overall_score"),
        "gaps": analysis.get("gaps", []),
        "win_condition": analysis.get("win_condition"),
        "synergy_chips": synergy_chips,
        "counter_chips": counter_chips,
        "ban_recommendations": ban_recs,
        "pick_recommendations": pick_recs,
        "item_recommendations": items,
        "suggested_item": suggested_item,
        "scoring_source": analysis.get("scoring_source"),
        "data_provenance": provenance,
        "disclaimer": disclaimer,
    }
