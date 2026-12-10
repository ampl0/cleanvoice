# Project journey — from idea to v1.1.0 (the whole story in one file)

This document consolidates everything that was asked, researched, built,
tested, fixed, enhanced and published — in order. Deep dives live in the
linked files; this is the map.

Companion docs: [`IDEA-AND-PROCESS.md`](IDEA-AND-PROCESS.md) (v1.0
architecture rationale) · [`AI-REPRODUCE-GUIDE.md`](AI-REPRODUCE-GUIDE.md)
(step-by-step reproduction) · [`../TESTING.md`](../TESTING.md) (measured
test results) · `test-evidence/` (raw captures).

---

## 1. The original ask

> Use the Fast-DPDFNet audio samples. Create a tiny, optimized, fast,
> really user-friendly Android app that denoises audios and does multiple
> tasks. Build it, and test it with the PenguDroid fast-test-kit method.

Interpreted “multiple tasks” as a small studio: **denoise files, analyze
them (waveform/stats), record voice, listen before/after, save/share** —
including several files at once.

## 2. Research findings that shaped everything

From [`suyash-singh101/fast-dpdfnet`](https://github.com/suyash-singh101/fast-dpdfnet):

- Ceva‑IP/DPDFNet removes **competing background voices** (not just steady
  noise) — the hard case. Published: WB‑PESQ 2.87, STOI 0.914, SI‑SNR
  13.84 dB; INT8 variant 2.8 MB at −84% CPU (batch=8) vs upstream.
- The trick that makes it mobile-viable: export a batched `[B,T]` streaming
  ONNX (100 ms chunks, weights stay in cache) + per-channel INT8.
- Its sample page gave two 8.9 s fixtures (café voices; traffic+horns) with
  noisy/upstream/fast reference WAVs — reused here as demo content *and*
  ground-truth tests.

From [`ampl0/pengudroid-fast-test-kit`](https://github.com/ampl0/pengudroid-fast-test-kit):

- Test **cheapest first**: static checks (<1 s) → host engine (seconds) →
  headless PenguDroid UI (~32 s to first frame) → real device (only for
  mic/playback/consent). Never boot a runtime to read a symbol table.
- Proof beats screenshots: OCR a string reachable only after the risky
  code ran; grep launch logs clean; check files written downstream.
- Headless input works via **synth MotionEvents**
  (`PENGUDROID_SYNTH_CLICK`, `PENGUDROID_CLICK_TEXT`, synth keys) — the
  host `pengudroid tap` (uinput) silently no-ops in containers.

## 3. v1.0 — first working app

Single-screen Views app (no AndroidX/Compose): try-sample / pick daw /
record → Clean → waveform+stats → play original/cleaned → save/share.
Engine: a **pure-Java port** of Fast-DPDFNet's Python streamer
(own 320‑point radix‑2/5 FFT — Android has no FFT API — ERB features,
running normalization, one ONNX pass per 100 ms chunk, overlap-add),
plus a spectral-gating DSP fallback. Per-ABI split APKs
(arm64-v8a 9.3 MB / x86_64 11 MB), INT8 model 2.9 MB, **no INTERNET
permission** (offline by construction).

Hurdles hit *during* v1.0 (full detail in IDEA-AND-PROCESS.md §Process):

- Upstream hub URL 404s (`onnx/dpdfnet_baseline.onnx` → really
  `onnx/baseline.onnx` on Hugging Face).
- Exporter hardcodes old initializer names: current checkpoint is offset
  by **−421**, and grouped linears are now single `[G,Cin,Cout]` stacks.
  `tools/make_assets.py` patches a *copy* of the exporter accordingly.
- Validated before any Android work: batched models match the
  same-checkpoint T=1 reference at 65 dB (FP32) / 53 dB (INT8) aligned SNR.

## 4. Testing v1.0 (the kit method, rung by rung)

| Rung | Result |
|---|---|
| Host engine | FFT vs naive DFT 4e‑6; WAV roundtrip 3e‑5; **Java vs Python streamer 65.0 dB SNR**; voices noise floor −34.1 → −91.5 dB, ~2.5× RT |
| Static | `pd-jni-check` CONSISTENT · `pd-doctor` “runs on ART”, 2/2 loadable |
| Headless UI | Boots and renders; OCR proof *“AI model ready: Fast-DPDFNet INT8 (2.9 MB), offline”*; logs clean of FATAL/UnsatisfiedLink |
| In-guest clean | Guest-written WAV: noise floor −91.9 dB, **65.05 dB SI‑SNR vs host run** (only delta = auto-level gain) |
| Real taps | `pd-click` text-tap: before *“Nothing selected”* → after *“Selected: Traffic…”*; multi-tap sequence Traffic→Voices in one session; tap→Tab×5→Enter cleaned a below-fold button (noise floor −92.3 dB) |

Environment failures fixed along the way (each one real): root refusal →
`pengu` user; missing `fsck.erofs` → `erofs-utils`; daemon not on PATH →
wrapper mirrors AppImage entrypoint; legacy descriptor rejected by the
component loader → upstream HEAD's `from_root_if_component` + a one-line
compat tolerance; `pd-click.sh` shipped quoting bug (literal
`$(basename)` passed to `setsid`) → pd-fast's quoting form;
`/tmp/pengudroid-art-*` 393 MB/launch leak → reaped per run.

### The missing AppImage detour

Mid-testing, the kit's pinned upstream AppImage (446 MB, SHA
`dc3fa8c1…bef064`) started returning **404**: upstream had deleted the
v0.3.0 release *and all tags* (the release commit `5fb0f6e5` remains in
history; no Wayback/Common Crawl/SWH/hosted copy exists anywhere —
exhaustive search trail in the kit repo's `docs/TEST-EXPERIENCE.md`).
Fix shipped: a locally built **lite AppImage** (HEAD binaries + portable
packaging, 68 MB) published as release `pengudroid-lite-v0.3.0` on
`ampl0/pengudroid-fast-test-kit`, with automatic fallback (separate
pinned SHA) in `pd-common.sh`/`pd-fast.sh`. Also proven: a lite build of
the exact 0.3.0 commit *fails* the legacy-runtime path — HEAD is the
right base for kit/`--download` use; the official all-in-one needs the
maintainer-local component store + bridge, which are not in the repo.

## 5. Enhancement round — “doesn't look production-ready”

Feedback on v1.0: samples/test voices sat at the top like a demo, one
long page, no persistence, weak player controls. Brainstorm → v1.1.0:

| v1.0 problem | v1.1 solution |
|---|---|
| Test-voice buttons are the first thing you see | **Home = library**: hero Pick/Record card first; demo clips demoted to a small `DEMO · Hear the difference` card shown only while the library is empty |
| Everything on one scrolling page | Three screens: **Home** (library) · **Editor** (per file) · **Settings**, framework back-nav, no heavyweight navigation lib |
| Playback is two blind buttons | Transport: big play/pause, seek bar + `0:00 / 0:08` labels, **tap/scrub the waveform** (playhead + dimmed remainder), instant **Original ⇄ Cleaned A/B segment** (position preserved across switches) |
| No memory between launches | Persistent history: originals+cleaned in app `files/`, metadata in prefs, waveform thumbs + `CLEANED`/`TO CLEAN` chips, delete per file, clear-all in Settings |
| Cleaning is a black box | Progress + % everywhere, **Cancel** button (cooperative via progress callback), button states (Loading AI… / Cleaned · tap to clean again), delta chip (“Noise floor −58.2 dB · cleaner”) |
| Settings mixed into the main flow | Dedicated Settings screen (AI on/off, auto-level, about, delete-all) behind a tune icon |
| Visuals are debug-grade | Pill buttons with vector icons (mic, file+, play/pause, share, download, sparkle, back, tune, delete), hero gradient card, card elevations, status pill |

Verified on the final v1.1.0 APK headlessly: doctor/JNI pass; home
renders with AI-ready OCR; tap demo → editor opens; **one session**:
tap demo (`211,1185`) → tap Clean (`360,795`) → tap Cleaned segment
(`540,645`, after a 30 s guest-cleaning gap) → tap Play (`105,645`) —
final frame shows Cleaned selected, green-over-grey waveform, stats
−34.1 → −92.3 dB, and `files/cleaned/<id>_cleaned.wav` rewritten.
Coordinates/syntax for all of this are in AI-REPRODUCE-GUIDE.md §6.

## 6. Screenshots round — from raw dumps to Play-style promos

Problem: README showed full-size 720×1280 debug captures (~100 KB each,
MangoHud FPS overlay baked into the top-left corner), unaligned and
oversized for the page.

Fix applied:

1. **Re-captured clean**: guest launch env
   `MANGOHUD_CONFIG=no_display` + `MANGOHUD_DISABLE=1` removes the HUD
   from every frame (home, editor-before, editor-cleaned).
2. **Compressed raws**: 540×960 JPEG q82 (51–63 KB) in
   `docs/screenshots/raw-*.jpg`; originals stay in `test-evidence/`.
3. **Generated promos** with `tools/make_promo.py` (Pillow): branded
   green gradient, kicker pill, benefit headline, subcopy, phone frame
   with soft shadow, footer pill — the layout top-listed Play apps use.
4. **README alignment**: centered triptych at 300 px wide with captions,
   instead of stacked full-height dumps.
5. **Pruned duplicates**: superseded v1.0 screenshots removed from
   `test-evidence/` (v1.1 evidence kept).

### Shot inventory (current, verified with `identify`)

| File | Size | Dimensions | Shows |
|---|---|---|---|
| `docs/promo/promo-1-home.jpg` | 154 KB | 1080×1920 | “Remove background noise in one tap” + home (hero, library row) |
| `docs/promo/promo-2-before-after.jpg` | 158 KB | 1080×1920 | “Tap Clean. Hear the difference.” + editor cleaned, A/B selected, footer −34→−92 dB |
| `docs/promo/promo-3-private-offline.jpg` | 156 KB | 1080×1920 | “No uploads. No account. Ever.” + editor before-clean |
| `docs/social-preview.jpg` | 85 KB | 1280×640 | GitHub social card: logo, headline, badges, editor phone |
| `docs/screenshots/raw-home.jpg` | 51 KB | 540×960 | Raw home capture (promo 1 source) |
| `docs/screenshots/raw-editor-cleaned.jpg` | 61 KB | 540×960 | Raw editor-after-clean capture (promo 2 source) |
| `docs/screenshots/raw-editor-before.jpg` | 61 KB | 540×960 | Raw editor-before-clean capture (promo 3 source) |
| `test-evidence/v11-home.png` | 99 KB | 720×1280 | Original home capture (proof) |
| `test-evidence/v11-editor-before-clean.png` | 105 KB | 720×1280 | Editor opened via tap, before clean |
| `test-evidence/v11-editor-cleaned-ab.png` | 106 KB | 720×1280 | Editor after tap-driven clean + A/B switch |
| `test-evidence/guest-cleaned-voices.wav` | 279 KB | audio | Guest-produced cleaned WAV (v1.0 run) |

Promos are also attached to the v1.1.0 GitHub release. Regenerate any
time: capture raws per AI-REPRODUCE-GUIDE §6 (with MangoHud disabled),
resize to 540px JPEG, run `python3 tools/make_promo.py`.

## 7. Publishing

- **This repo:** https://github.com/ampl0/cleanvoice — code, docs,
  screenshots, CI build workflow, 17 discoverability topics.
- **Releases:** v1.0.0 (first build) → **v1.1.0** (redesign; arm64
  9,689,562 B `9f232b22…38835`, x86_64 10,556,076 B `870536f4…6cfe6`,
  `SHA256SUMS.txt`, promo images). `releases/latest/download/…` links in
  the README resolve to v1.1.0.
- **Test kit repo:** https://github.com/ampl0/pengudroid-fast-test-kit —
  lite AppImage mirror release `pengudroid-lite-v0.3.0` + fallback code +
  `docs/TEST-EXPERIENCE.md` (the full AppImage search/fix story).

## 8. Hardening round (v1.2.0) — background, memory, speed, share

Review feedback on v1.1: no background execution or completion
notification, no live speed/ETA, whole-file in-memory processing
(OOM risk on long/many files), and an icon-placement bug (compound
drawables stranded at button edges — visible in the v1.1 promos).
All four fixed in v1.2.0:

- **Background + notify:** `CleanService` foreground service
  (`dataSync`) with throttled progress notifications and a completion
  notification posted from the background thread; POST_NOTIFICATIONS
  requested once in context (clean deferred until the answer, proceeds
  either way); work runs on a process-wide executor so leaving the
  editor mid-clean still completes and flips the library row to
  CLEANED. Guest testing caught a real bug here: binder-less
  environments NPE inside `getNotificationChannel` and killed service
  creation — every notification call is now guarded (cleaning never
  depends on the notification subsystem).
- **Memory/large files:** import guards (300 MB source / 30 min decoded,
  friendly errors instead of OOM); queued files drop decoded audio
  after writing the persistent original; files >60 s clean through
  `SegmentedCleaner` (30 s core + 1 s context, streamed file→file via
  `WavIO.WavReader`); >15 min editor views use streaming stats +
  stored peaks. Host-tested including a 75 s streamed DSP clean.
- **Speed/ETA visibility:** live progress reads
  `Cleaning <file>… 42% · 1.8× RT · ~12s left` (speed = audio-seconds
  done ÷ elapsed; ETA from the same ratio), mirrored into the
  notification; completion keeps the elapsed + ×RT summary. In-guest
  capture OCR-verified the format (slow guest: 1.1× RT).
- **Share/open support:** `ACTION_SEND(_MULTIPLE)` and `ACTION_VIEW`
  for `audio/*` and `video/*` — share a voice note, song or video
  *to* CleanVoice from any app; it imports (video via its audio
  track), appears in the library, and denoises like any picked file.
  Manifest filters verified with `aapt2 dump xmltree`; intent
  *delivery* can't be exercised headless (PenguDroid CLI has no intent
  injection) — the import pipeline it feeds is the tap-proven one.
- **Icon placement bug:** hero/editor buttons rebuilt as
  icon+label groups (centered `LinearLayout`), fixing the
  edge-stranded compound-drawable icons seen in v1.1 screenshots;
  promos regenerated from clean re-captures of the fixed UI.

## 9. Current state & honest limits

- App: v1.2.0 (versionCode 3), Android 8+, offline, debug-signed test
  builds (use your own upload key for stores).
- Engine: Fast-DPDFNet INT8 Java port (65 dB host parity) + DSP fallback.
- Not device-verified (headless cannot prove): mic recording audibility,
  playback sound, system picker, share-sheet completion. Playback *was*
  exercised by tap in-guest (started, completed, reset) — sound output
  itself is unverifiable headless.
- The lite PenguDroid mirror is **not** the official 467 MB all-in-one
  image (no bundled component store/bridge); it downloads the runtime on
  first use, like the kit's original flow.

## 10. Where to go next

- Reproduce everything: [`AI-REPRODUCE-GUIDE.md`](AI-REPRODUCE-GUIDE.md)
- Why the architecture looks like this: [`IDEA-AND-PROCESS.md`](IDEA-AND-PROCESS.md)
- Numbers + evidence: [`../TESTING.md`](../TESTING.md)
- Future ideas: live/streaming denoise path (the streamer already works
  in 100 ms chunks), 48 kHz model variant, store listing assets from
  `docs/promo/` + `docs/social-preview.jpg`, custom upload-key signing.
