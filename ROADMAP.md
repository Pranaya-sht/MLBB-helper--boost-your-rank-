# MLBB Match Analyst: current state and next work

Status checked on 2026-10-11. This is an offline prototype with a Streamlit UI,
FastAPI draft endpoint, Android manual-entry overlay, tournament data, and a
partially built replay vision pipeline.

## Current evidence

- Python test suite: 31 passing tests.
- Draft model: 53.86% held-out accuracy versus 50.02% majority baseline. Its
  held-out log loss is 0.69335, slightly worse than a 0.69315 coin-flip
  baseline. Treat displayed probabilities as experimental until calibration is
  validated.
- Catalogs: 128 heroes and 89 items. The model schema contains 122 heroes.
- Rank snapshot: local tournament fallback, generated 2026-08-10, with 123 hero
  rows. The underlying matches end 2023-12-17, so it is not a current ladder snapshot.
- Vision catalog metadata lists 10 heroes and 61 skins, while local templates
  cover 55 distinct heroes and 512 portraits. The experimental Pad 6 scanner
  recognizes selected draft slots from one consented frame, then requires
  manual confirmation. Its icon coverage and accuracy still need measurement.
- Android debug build succeeded and the manual overlay was tested on a Xiaomi
  Pad 6. A new one-frame screen scan and confirmation flow has compiled but
  still needs an on-device capture test. The API is reached through USB forwarding.
- The API now reports the tournament data cutoff and withholds the numerical
  win estimate because the saved model did not beat baseline log loss.

## Priorities

1. **Make advice trustworthy.** Refresh match and rank data with verified
   provenance and patch coverage. Evaluate probability calibration on a held-out
   tournament group and compare against a simple baseline. Show source, date,
   sample support, and uncertainty for each recommendation. The API now hides
   the numerical win estimate on the failed log-loss check and rejects invalid
   or duplicate picks and bans.
2. **Measure screen recognition.** Label Pad 6 draft screenshots for bans,
   ally picks, and enemy picks; measure precision, recall, and per-slot latency.
   Expand the current 55-hero template set and reject ambiguous portraits.
   Keep manual confirmation before draft analysis.
3. **Speed up the meta tab.** Benchmark `MetaAnalyzer.compute_bpw_table` on the
   full dataset. Replace the per-hero deep copy and row-wise scan with
   precomputed pick/ban records; compare every output column with the current
   implementation on fixed fixtures before switching.
4. **Prepare the Android and API release path.** Add a reproducible Android
   build, test on a device, validate API inputs, and narrow the LAN server's
   access and CORS policy. Keep cleartext HTTP confined to local development.
5. **Keep data reproducible.** Add a catalog integrity check and a documented
   refresh workflow for heroes, items, rank snapshots, model artifacts, and
   vision assets. Pin tested dependency versions in a lock file or constraints
   file, then run Python and Android checks in CI.

The next milestone is a trustworthy draft-advice beta: calibrated or clearly
qualified model output, validated inputs, current data provenance, and a
reproducible Android build. Vision-based automation follows measured replay
accuracy rather than the presence of template images alone.
