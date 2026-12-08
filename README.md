# MLBB Match Analyst

Offline tactical assistant for **Mobile Legends: Bang Bang** — draft scoring, item counters, tournament Ban/Pick/Win meta, replay timelines, hero/skin vision datasets, and a **Live Overlay Coach** preview for ban/pick/synergy/item advice.

> **ToS note:** This tool is **offline / coach-assist**. It does not read game memory, inject inputs, or bypass anti-cheat. The Android app can scan one user-approved screen frame and requires manual confirmation of every suggested hero.

Official references:
- Rank UI: [mobilelegends.com/rank](https://www.mobilelegends.com/rank)
- Heroes: [mobilelegends.com/hero](https://www.mobilelegends.com/hero)
- Skins wiki: [Fandom Category:Skins](https://mobile-legends.fandom.com/wiki/Category:Skins)

---

## Progress log (what we built)

### Phase 0 + 1 — Core MVP
- Streamlit app with dark/light design system
- `core/models.py` — Hero, Item, DraftState, TimelineEvent, MatchTimeline
- `core/draft_analyzer.py` — synergy / counter / gap / win-condition scoring
- `core/item_analyzer.py` — counter-item suggestions
- `core/rules.py` — gold / KDA / timer commentary heuristics
- Vision pipeline (`vision/ocr.py`, `template_match.py`, `replay_processor.py`) with mock fallback
- Unit tests for draft, items, replay

### Catalog expansion
- `scripts/build_heroes_catalog.py` — builds `data/heroes.json` from local CSVs (~114+ heroes)
- Roles mapped to Jungler / Roamer / Mid / Gold / Exp
- Sample counters/synergies preserved for Tigreal, Gusion, Layla, Esmeralda, Claude

### Meta Ban / Pick / Win
- Port of `data/mlbb_bpw_analysis.ipynb` → `core/meta_analyzer.py`
- Streamlit tab: filter tournaments / tiers / stage / dates → KPI cards, Plotly chart, BPW table, CSV export
- Dataset: ~13k Liquipedia games in `data/data-20260810T160518Z-1-001/`

### Item catalog (MLBB-API)
- `scripts/build_items_catalog.py` from `MLBB-API/v1/item-meta-final.json` → **89 items**
- Stricter anti-heal tag inference; recommendation list capped/ranked

### Data-driven counters & synergies
- `scripts/mine_hero_relations.py` mines co-picks + head-to-head matchups from tournament games
- Writes `data/hero_relations.json` and merges into `heroes.json`
- Draft Analyzer weights scores by mined win rates

### Rank refresh + Live Overlay (Streamlit)
- `scripts/fetch_rank_meta.py`
  - Pulls official roster from `mapi.mobilelegends.com/hero/list`
  - Tries OpenMLBB rank API (same family of stats as the public rank page)
  - Falls back to **local S/A tournament BPW** when remote APIs are unreachable
  - Writes `data/rank_snapshot.json`
- `core/live_coach.py` — ban / pick / synergy / item advice engine
- Streamlit tab **Live Overlay Coach** (desktop HUD preview)
- Replay testing: `test/videos/` folder loader + **200 MB** upload limit (`.streamlit/config.toml`)

### Phase 2 — ML win model + Android Draft Assist
- `scripts/train_win_model.py` — L2 logistic regression on ~13k tournament drafts
  - Side-perspective rows, hero one-hots, pairwise features (`MIN_PAIR_COUNT=40`)
  - Tournament-grouped train/test split (not random rows)
  - Held-out accuracy **~53.9% vs ~50.0% majority baseline** (+3.8pp); log-loss ≈ coin-flip after C sweep
  - Artifacts: `models/win_model.joblib`, `models/win_model_schema.json`
- `core/win_model.py` — `score_draft()` with win probability, per-hero + pair contributions, `low_confidence` flags
- `core/draft_analyzer.py` — prefers win-model scores; frequency fallback if model missing
- `api_server.py` — FastAPI `/draft-advice` returns recommendations, data provenance, and item suggestions; it withholds the numerical win estimate while held-out log loss fails the baseline check
- `android/DraftAssistOverlay/` — Kotlin overlay app (minSdk 26)
  - User-approved one-frame draft scan plus manual searchable pick/ban entry over **bundled** `assets/heroes.json`
  - Foreground service + SYSTEM_ALERT_WINDOW overlay; one-tap Stop clears notification/service
  - Credits/About attribution; tournament-vs-ladder caveat on every advice card
  - No memory reads, input automation, or live Moonton calls

### Phase 3 — Hero/skin vision dataset (template match + YOLO)
- `scripts/scrape_hero_skins.py` scrapes hero names, skin tiers, portraits, and scoreboard icons
  - Official roster + default icons: `mapi.mobilelegends.com/hero/list`
  - Skin names / tiers / tags / portraits: Fandom `{Hero}/Cosmetics` pages
  - Scoreboard-sized icons: Fandom `HeroXXX-icon.png` files
  - Title fallbacks (e.g. `Popol And Kupa` → `Popol and Kupa`) + safe missing-page handling
- Output under `data/vision_dataset/`:
  - `catalog.json` — master index (hero, skin, tier, paths, YOLO class ids)
  - `heroes/{slug}/skins/{skin}/` — `icon.png` + `portrait.png` per skin
  - `templates/heroes/` — default icon per hero (OpenCV template match)
  - `templates/skins/` — all skin icon variants (`gusion__cosmic_gleam.png`, …)
  - `yolo/data.yaml` + `classification/train|val/` — Ultralytics folder-per-hero layout
  - `yolo/detection/README.md` — how to label gameplay frames for detection
- `vision/template_match.py` loads scraped templates (defaults + skin variants) and maps matches back to hero display names
- Default icons also copied to `data/reference_icons/heroes/` for the legacy matcher path
- Large image folders are **gitignored**; regenerate locally with the scraper

### Still deferred
- Scoreboard-slot cropping (ROI) for reliable in-replay hero detection
- Wiring detected heroes into draft analyzer / timeline events
- YOLO detect training on labeled gameplay frames
- Continuous live screen recognition on Android (the current scanner captures one consented frame)
- Roboflow vision workflow (credits / MCP)
- Pixel-perfect scrape of signed Moonton rank XHR

---

## Quick start

```powershell
python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -r requirements.txt

# Train / refresh win model (once)
.\.venv\Scripts\python.exe scripts\train_win_model.py

# Streamlit UI
.\.venv\Scripts\streamlit.exe run app.py

# API for Android overlay (LAN)
.\.venv\Scripts\uvicorn.exe api_server:app --host 0.0.0.0 --port 8000
```

Open `http://localhost:8501`.

### Tabs
1. **Draft & Item Analyzer** — full hero/item catalogs, synergy & counter scores
2. **Replay Timeline** — simulation, `test/videos/*.mp4`, or upload (≤ 200 MB)
3. **Meta Ban / Pick / Win** — tournament BPW filters + charts
4. **Live Overlay Coach** — ban/pick recommendations, synergy notes, counter items

---

## Refresh / rebuild data

```powershell
# Heroes from CSV
.\.venv\Scripts\python.exe scripts\build_heroes_catalog.py

# Items from MLBB-API
.\.venv\Scripts\python.exe scripts\build_items_catalog.py

# Mine counters/synergies from tournament games
.\.venv\Scripts\python.exe scripts\mine_hero_relations.py

# Roster + rank snapshot (official list + local/remote rates)
.\.venv\Scripts\python.exe scripts\fetch_rank_meta.py

# Sync Android bundled heroes.json
.\.venv\Scripts\python.exe scripts\sync_android_assets.py

# Hero/skin icons for vision (template match + YOLO classification)
.\.venv\Scripts\python.exe scripts\scrape_hero_skins.py
# Test first:  .\.venv\Scripts\python.exe scripts\scrape_hero_skins.py --heroes-limit 5
# Named set:   .\.venv\Scripts\python.exe scripts\scrape_hero_skins.py --heroes Miya Gusion Tigreal
# Metadata only (no image download):
#              .\.venv\Scripts\python.exe scripts\scrape_hero_skins.py --skip-download
```

About [mobilelegends.com/rank](https://www.mobilelegends.com/rank): the site is a JS app backed by signed Moonton GMS APIs, so a fragile HTML scrape is unreliable. This project updates rank-like data via:
1. Official hero roster API (`mapi.mobilelegends.com`)
2. Optional community rank API (`mlbb.rone.dev`) when DNS/network allows
3. Local tournament Ban/Pick/Win fallback (always offline)

---

## Vision dataset (hero + skins)

Build (or refresh) the icon library used for **template matching** and **YOLO classification**:

```powershell
.\.venv\Scripts\python.exe scripts\scrape_hero_skins.py
```

### Layout

```
data/vision_dataset/
  catalog.json                 # hero + skin metadata, YOLO class ids
  heroes/{slug}/skins/{skin}/  # icon.png + portrait.png per skin
  templates/heroes/            # default icon per hero
  templates/skins/             # all skin icon variants
  yolo/
    data.yaml                  # Ultralytics config
    classification/train|val/  # folder-per-hero for classifier training
    detection/README.md        # how to label gameplay frames
data/reference_icons/heroes/   # copied default icons (legacy path)
```

### Template matching vs YOLO

| Approach | Best for | Data needed |
|----------|----------|-------------|
| **Template match** | Fixed HUD, default skins | `templates/heroes/*.png` |
| **Template match (skins)** | Players using common skins | `templates/skins/*.png` |
| **YOLO classify** | Small icon crops, many skins | `yolo/classification/` |
| **YOLO detect** | Full scoreboard frames | Label boxes in `yolo/detection/` |

Train a hero-level classifier (skin-agnostic) after scraping:

```powershell
pip install ultralytics
yolo classify train data=data/vision_dataset/yolo/data.yaml model=yolov8n-cls.pt epochs=50
```

More detail: `data/reference_icons/README.md` and `data/vision_dataset/yolo/detection/README.md`.

---

## Test videos (200 MB)

1. Put `.mp4` files in `test/videos/`
2. In **Replay Timeline**, choose **Load from test/videos folder**
3. Uploads also allow up to **200 MB** (`.streamlit/config.toml` → `maxUploadSize = 200`)

Large local replay (`test/videos/0811.mp4`) is gitignored to keep the GitHub repo small.

---

## Repository map

```
app.py
api_server.py
.streamlit/config.toml          # maxUploadSize=200
core/
  models.py
  draft_analyzer.py
  item_analyzer.py
  meta_analyzer.py
  live_coach.py
  win_model.py
  rules.py
vision/
  ocr.py
  template_match.py             # loads vision_dataset templates + skin variants
  replay_processor.py
scripts/
  build_heroes_catalog.py
  build_items_catalog.py
  mine_hero_relations.py
  fetch_rank_meta.py
  train_win_model.py
  scrape_hero_skins.py          # hero/skin scrape → vision_dataset
  sync_android_assets.py
models/
  win_model.joblib
  win_model_schema.json
data/
  heroes.json
  hero_relations.json
  items.json
  rank_snapshot.json
  vision_dataset/               # scraped icons + YOLO layout (images gitignored)
  reference_icons/              # legacy template path + README
  Mlbb_Heroes-selected-columns.csv
  data-20260810T160518Z-1-001/data/   # tournament CSVs
  mlbb_bpw_analysis.ipynb
android/DraftAssistOverlay/     # Kotlin overlay (one-frame scan plus manual confirmation)
test/videos/                    # drop MP4s here
MLBB-API/v1/item-meta-final.json
tests/
```

---

## Tests

```powershell
.\.venv\Scripts\python.exe -m pytest tests/ -q
```

---

## Live overlay roadmap

**Shipped (Phase 2):** Android `DraftAssistOverlay` with confirmed pick/ban → `/draft-advice` → recommendations and reasoning. The numerical win estimate is withheld until validation improves.

**Shipped (Phase 3 data):** hero/skin scrape, local portrait embeddings for 133 distinct heroes, and template/YOLO dataset layout for broader recognition. Recent hero metadata and icons are from [MLBBDex / Mobile Legends Wiki](https://mlbbdex.com/en/api-doc) (CC BY-SA); run `python scripts/sync_recent_heroes.py` to refresh those assets.

**Not in this build:** continuous background detection or in-match objective calls. The experimental one-frame scanner covers 133 distinct heroes on the Pad 6 landscape draft layout. It reads the top blue/red bans and left/right picks, then asks for a single review before requesting advice. Uncertain names remain editable.

See `android/DraftAssistOverlay/README.md` for install steps.
