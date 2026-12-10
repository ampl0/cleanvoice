# Testing — layered, cheapest first

Method follows `ampl0/pengudroid-fast-test-kit` (run static checks before any
boot; never boot an emulator to read a symbol table). All numbers below were
measured in the build container (x86_64 Linux, 1 CPU thread for ONNX where noted).

## Layer 2 (done first here): host engine — no Android involved

Pure-Java engine classes (`Fft320`, `WavIO`, `AudioStats`, `Resample`,
`DspDenoiser`) compiled with plain `javac` and run on the host JVM:

```
PASS fft-vs-dft            maxErr=4e-6 (vs naive DFT)
PASS irfft-roundtrip       maxErr=2.4e-7
PASS reflect-pad           identical indices to numpy.pad(mode="reflect")
PASS wav-read / roundtrip  16 kHz sample: 142400 frames, maxErr=3e-5
PASS stats                 reference-cleaned noise floor << noisy
PASS dsp-traffic           fallback: traffic noise floor -19.1 -> -32.1 dB
```

Java ONNX engine (`OnnxDenoiser`) run on the desktop JVM with the desktop
ONNX Runtime 1.20 jar and the exact bundled INT8 model:

```
voices:  3.6 s for 8.9 s audio (2.5x RT)  noise floor -34.1 -> -91.5 dB
         SNR vs Python streamer (same model): 65.0 dB, maxdiff 0.0025
traffic: 2.4 s for 8.9 s audio (3.6x RT)  noise floor -19.1 -> -73.8 dB
```

Exported-model parity (Python, fast-dpdfnet streamer): batched FP32/INT8
models match the same-checkpoint upstream T=1 reference at 65 dB / 53 dB SNR
after the known 320-sample delay alignment, and the repo's published
Fast-DPDFNet reference WAVs at 30–45 dB (lag-0; both are delay-compensated —
the upstream WAVs carry a 480-sample delay, SNR 100 dB at best lag).

## Layer 1: static checks (kit scripts, <1 s)

```
pd-jni-check.sh app-x86_64-debug.apk
  VERDICT: JNI symbols look consistent.
  (app code declares no native methods; libonnxruntime4j_jni.so exports
   148 Java_ai_onnxruntime_* symbols matching its Java API)

aapt2 dump badging:  native-code 'x86_64' (split APK), sdk 26, target 34,
                     only permission: RECORD_AUDIO
apksigner verify:    APK Signature Scheme v2, Android Debug cert (test builds)
```

## Layer 3: headless UI with PenguDroid (kit scripts)

Environment note: the published `PenguDroid-0.3.0-x86_64.AppImage` release asset
currently 404s (upstream `releases` is empty), so the PenguDroid CLI + daemon
were built from upstream source (`cargo build --release -p pengudroid-cli
-p pengudroid-daemon ...`) and wrapped at the path the kit expects (a shell
wrapper that strips `--cli` and puts the binaries on `PATH`, mirroring the
AppImage entrypoint). Two harness-only adaptations were needed with current
upstream HEAD, neither touches the app:

- `apt install erofs-utils` (HEAD's `prepare-android17.py` needs `fsck.erofs`);
  runtime then prepared from Google's GSI (~0.95 GB download, 2.6 GB cache).
- In the locally built harness, `compat.rs` was made to fall through to the
  legacy sysroot scan when the descriptor is the legacy provenance format
  (HEAD's component loader rejects it; the kit's 0.3.0 binary predates that).
- `pd-click.sh` as shipped passes a literal `$(basename …)` to `setsid`
  (single-quoted), so it was run from a copy with pd-fast's quoting form.

Results (x86_64 debug APK, screenshots in `test-evidence/`):

```
pd-doctor.sh app-x86_64-debug.apk
  verdict: runs on ART (pengudroid launch) · ABIs x86_64 · loadable 2/2

pd-fast.sh app-x86_64-debug.apk --tabs 0,1 --tab-key tab \
  --tab-file .../app.cleanvoice/shared_prefs/cleanvoice_prefs.xml
  tab0: boots to the real UI; OCR: "AI model ready: Fast-DPDFNet INT8 (2.9 MB),
        offline." — a string only reachable after the ONNX session loads
        natively in the guest.
  tab1: a temporary debug autopilot (prefs tab=1, removed from final source)
        loaded the voices sample and ran Clean end-to-end in the guest.
        Downstream proof: cache/cleaned/cleanvoice_…wav written by the guest;
        its noise floor is -91.9 dB (noisy: -33 dB) and it matches the host
        JVM run at 65.05 dB SI-SNR (the only difference is auto-level gain).
  launch logs: no UnsatisfiedLink / FATAL / ClassCast lines.

pd-click.sh (quoting-fixed copy) --text "Traffic and horns"
  apphost: click-text "Traffic and horns" injected at 525,615 -> 1 root(s)
  before: "Nothing selected yet…"  after: "Selected: Traffic and horns
        (sample) · 8.9 s · 16000 Hz"   (real tap, proven downstream)
```

Final release APK (autopilot removed; the hook's absence was also confirmed
in the built dex) re-verified on the shipped artifact:

```
pd-jni-check.sh app-x86_64-release.apk   VERDICT: JNI symbols look consistent.
pd-doctor.sh    app-x86_64-release.apk   verdict: runs on ART · loadable 2/2
                                         (89 DEX classes after R8)
pd-fast.sh      app-x86_64-release.apk --tabs 0
  boots to UI in the guest; OCR again shows "AI model ready: Fast-DPDFNet
  INT8 (2.9 MB), offline." — R8 shrinking did not break model loading or
  view inflation. No FATAL/UnsatisfiedLink lines in the launch log.
  Evidence: test-evidence/final-tab0.{png,txt}
```

## Finding the PenguDroid 0.3.0 AppImage today (searched 2026-12-10)

The kit pins `PenguDroid-0.3.0-x86_64.AppImage` (446 MB, SHA-256
`dc3fa8c1…bef064`) at the upstream GitHub release. That asset is currently
**unavailable at every checked location**:

| Source checked | Result |
|---|---|
| `github.com/denizomer10/PenguDroid/releases/download/v0.3.0/…AppImage` (+ `latest/download/…`, `expanded_assets/v0.3.0`, tag page) | 404 — upstream has no releases and no tags (`git ls-remote --tags` is empty) |
| Wayback Machine (CDX API, availability API, timetravel/memento) | no snapshots of the asset URL or the releases page |
| Common Crawl index | no capture of the asset URL |
| archive.org advanced search | 0 items for “PenguDroid” |
| Hugging Face (models + datasets search) | no results |
| GitHub repo search + forks | only upstream, `ampl0/pengudroid-colab-guide`, `ampl0/pengudroid-fast-test-kit`; the sole fork (`TimoshN/PenguDroid`) has no releases/tags |
| `ampl0/*` releases (guide, kit, goftar) | no AppImage assets hosted |
| Web search (exact filename, pinned SHA-256) | no results |
| GitLab (`gitlab.com/api/v4/projects?search=PenguDroid`) | `[]` (HTTP 200, zero projects) |
| Codeberg (API + web UI) | API rate-limited (429); web UI search: no matches |
| Gitea (`gitea.com/api/v1/repos/search`) | `{"ok":true,"data":[]}` |
| Gitee, GitCode (CN GitHub mirrors) | no matching repos |
| Software Heritage (origin lookup) | origin not archived (404) |
| Sourcegraph (global, incl. `fork:yes archived:yes`, `file:AppImage`) | 0 matches for the asset; code references only in the known repos |
| grep.app | blocked by bot checkpoint (inconclusive, but no indexed hits surfaced elsewhere) |
| AUR RPC search | `resultcount: 0` |
| Flathub / Snapcraft / F-Droid / Homebrew / pkgs.org | no PenguDroid package |
| ivan-hc/AM AppImage catalog | no `pengudroid` entry (only `penguin-*` apps; an earlier search snippet was a false hit) |
| Author's other repos + ampl0's repos (trees/releases) | no `.AppImage` anywhere; sole fork `TimoshN/PenguDroid` and `TimoshN/AndroidCompatibilityLayer` carry no releases/binaries |
| archive.today | no snapshot (request returned no redirect) |

Upstream's own docs (`docs/COMPONENT_APPIMAGE_TESTS.md`) show the 0.3.0 file
was a *locally built* artifact — `tools/build-appimage.sh --portable
--with-bridge --with-modules .toolchain/runtime-components-store` (467,552,704
bytes, SHA-256 as pinned) — i.e. reproducing the exact all-in-one image needs
the prepared component store + ARM64 bridge toolchain, which are not in the
repo. The practical fix used here is the lite equivalent: build the CLI,
daemon and shims from source and wrap them (details in the Layer-3 note
above); the Android runtime is fetched by `runtime --download` exactly as
the kit's original flow did.

What works instead (used for the results above): **build the harness from
source** — `cargo build --release -p pengudroid-cli -p pengudroid-daemon
-p pengudroid-gleshim -p pengudroid-shim`, wrap the CLI in a script that
strips `--cli` and adds the binaries to `PATH` at the kit's default AppImage
path, install `erofs-utils`, then let the kit do `runtime --download` (the
Android 17 GSI still downloads fine from Google). If anyone mirrors the
original AppImage, verify it against the pinned SHA-256 above before use;
otherwise the only other routes are asking upstream/ampl0 for a machine's
`pd-warm.sh` snapshot, or waiting for the next upstream release.

### Why is 0.3.0 missing, and which version should you build instead?

Verified 2026-12-10: the 0.3.0 *release commit* `5fb0f6e5` (“Release 0.3.0:
load Android runtime from independent components”, 2026-11-16) is still in
`main`’s history, and `docs/RELEASE-0.3.0.md` still says “Download
`PenguDroid-0.3.0-x86_64.AppImage` and `SHA256SUMS` from this release”. But
GitHub now has **zero tags and zero releases** for the repo
(`git ls-remote --tags` empty, `releases/latest` 404) — releases/tags are
GitHub-side objects, so the release+tag were deleted after the kit was
written (no commit in the repo announces it; the README's
`releases/latest` link is stale). Intent can't be proven from the repo;
the surrounding evidence (Dec 8 push activity, docs now describing
*locally built* component AppImages via `tools/build-appimage.sh`) fits a
deliberate takedown/restructure better than a code revert — the release
commit itself was never reverted.

Building the exact 0.3.0 commit as a lite CLI is **not** the better
alternative — tested here: its `Layout::detect` treats the legacy
prepare-script descriptor as a component descriptor and aborts
(`unsupported component runtime schema/target`, no frame). The packaged
0.3.0 avoided that only via its bundled component store (maintainer-local
`.toolchain/runtime-components-store` + bridge, not in the repo).
Current HEAD fixed detection upstream (`Runtime::from_root_if_component`
falls back to the legacy extracted-tree layout) while adding the
experimental DexVM backend; with the one-line compat tolerance patch
noted above, the HEAD lite build passes the full kit suite (this file's
evidence). Recommendation: **HEAD + compat patch for kit/Colab testing**;
exact 0.3.0 only if you also reconstruct the component store; HEAD's
`--backend pengu` (DexVM) is explicitly incomplete upstream — the ART
path remains the default.

### Real interaction in one session (synth taps + keys, final APK, no autopilot)

The guest apphost accepts a *sequence* of real MotionEvent taps
(`PENGUDROID_SYNTH_CLICK="x,y@delayMs;…"`), synth keys
(`PENGUDROID_SYNTH_KEYS="delayMs:linuxkeycode,…"`), and a delayed
`PENGUDROID_CLICK_TEXT`. Two runs on the final release APK (evidence:
`test-evidence/multi-tap-final.*`, `multi-tap-clean-final.*`):

1. **Two coordinate taps, 6 s apart, one launch:** tap “Traffic and horns”
   (`525,615`) → tap “Voices in a café” (`195,615`); both delivered
   (`synthetic action=0/1 … -> 1 root(s)`), final screen shows
   *“Selected: Voices in a café (sample)”* — the second tap overwrote the
   first, in order. A follow-up `CLICK_TEXT="Clean noise now"` correctly
   reported *found no match* (button is below the fold in the ScrollView).
2. **Tap → focus-keys → Enter → cleaned, one launch:** tap “Voices in a
   café”, then `Tab`×5 + `Enter` (Linux keycodes `15`/`28`) to focus and
   activate the off-screen “Clean noise now” button. Final frame is
   scrolled to the result: *“Cleaning Voices in a café (sample)… 100%”*,
   ORIGINAL noise floor −34.1 dB → CLEANED **−92.3 dB**, Silence 66%.
   The pre-deleted guest output `cache/cleaned/cleanvoice_…wav` was
   rewritten during the run (279 KB).

## v1.1 redesign verification (2026-12-10)

The v1.1 UI restructures the app into Home (persistent file library with
waveform thumbs + status chips, hero pick/record card, demo clips demoted
to a small DEMO card shown only when the library is empty), Editor
(seekable waveform with playhead, play/pause transport, Original/Cleaned
segmented A/B switch, stats card, save/share/delete), and Settings.
History persists in `files/` (originals + cleaned WAVs) with metadata in
SharedPreferences; cleaning is cancelable. Verified on the final
v1.1.0 release APK:

```
pd-jni-check.sh  VERDICT: JNI symbols look consistent.
pd-doctor.sh     verdict: runs on ART · loadable 2/2 · 96 DEX classes
pd-fast.sh tab0  home renders (hero card, DEMO card, AI-ready pill in OCR);
                 evidence: test-evidence/v11-home.jpg
pd-click "Voices in a café"  -> editor opens (title/meta, 0:00/0:08,
                 LISTENING TO Original|Cleaned, ORIGINAL stats);
                 evidence: test-evidence/v11-editor-before-clean.jpg
one-session synth-click sequence (no autopilot):
  tap demo (211,1185) -> tap Clean (360,795) -> tap Cleaned segment
  (540,645) -> tap Play (105,645); every tap delivered (1 root(s)).
  Final frame: CLEANED segment selected, waveform shows green cleaned
  over grey original, stats ORIGINAL -34.1 dB -> CLEANED -92.3 dB,
  button "Cleaned · tap to clean again"; guest wrote
  files/cleaned/<id>_cleaned.wav (279 KB, deleted before the run).
  evidence: test-evidence/v11-editor-cleaned-ab.jpg
  Note: with only a 12 s gap after the Clean tap, the A/B tap landed
  while the slow guest was still cleaning (button disabled) and did not
  switch — allow ~30 s in-guest cleaning time before switching.
```

Promo captures: the README/Play-style images in `docs/promo/` are
generated by `tools/make_promo.py` from compressed raw captures
(`docs/screenshots/raw-*.jpg`, 540px JPEG). Capture them with the
guest's MangoHud overlay disabled (`MANGOHUD_CONFIG=no_display` +
`MANGOHUD_DISABLE=1` in the launch env), otherwise the FPS overlay is
baked into every frame. `test-evidence/` keeps the original PNG
captures (clean-overlay versions for v1.1).

## v1.2 hardening verification (2026-12-10)

Changes: foreground `CleanService` with progress + completion
notifications (POST_NOTIFICATIONS requested once, deferred clean start);
live speed/ETA in the progress line
(`Cleaning <file>… 79% · 1.1× RT · ~2s left`); memory-safe cleaning
(import guards: 300 MB / 30 min; queued files drop decoded audio after
writing the persistent original; >60 s files clean via
`SegmentedCleaner` file-to-file streaming, >15 min editor views use
streaming stats + peaks); share/open intents (SEND/SEND_MULTIPLE/VIEW,
audio+video — video cleans via its audio track); icon+label button
groups (compound-drawable edge placement eliminated).

```
Host: TestMain ALL PASS incl. new WavReader slice test and
  SegmentedCleaner on a 75 s looped file (streamed output, noise floor
  -19.2 -> -33.3 dB with the DSP fallback); OnnxTestMain unchanged PASS.
      (Guest-discovered bug fixed pre-release: NotificationManager
       getNotificationChannel NPEs in binder-less guests and killed
       service creation — all notification calls now guarded.)
Static: JNI consistent · doctor runs on ART 2/2 · manifest shows
  POST_NOTIFICATIONS/FOREGROUND_SERVICE(_DATA_SYNC), SEND/
  SEND_MULTIPLE/VIEW filters for audio/* and video/*, CleanService
  foregroundServiceType=dataSync (aapt2 xmltree verified).
Headless (final v1.2.0 APK):
  - home icons centered with labels (v11-home capture superseded by
    test-evidence/v11-home.jpg re-capture in the promo round).
  - background flow: tap demo -> tap Clean -> tap Back (leaves editor
    mid-clean) -> service created cleanly, clean completes in
    background, files/cleaned/<id>_cleaned.wav written, library row
    flips to CLEANED on completion (test-evidence/v12-progress-rtf.jpg
    shows the live "100% · 1.1x RT · ~0s left" progress in-guest;
    host RTF is 2.5-3.8x).
  - share-intent delivery itself cannot be exercised headless
    (PenguDroid CLI has no intent injection); the import pipeline it
    feeds (decode -> persistent original -> history -> editor/clean)
    is the same one proven via picker-path taps, and manifest
    filters are verified above. Real-device share-sheet test pending.
```

## HQ edition (FP32 model, v1.3.0)

Same app, full-precision model: a Gradle flavor (`hq`, applicationId
`app.cleanvoice.hq`) whose bundled `model_int8.onnx` asset is actually
the FP32 batched export (8.3 MB, dynamic-T `seq_bt_v1`, identical
ERB/meta to INT8 — verified byte-equal meta). The Java streamer is
unchanged (T=10 chunks are valid for the dynamic-T model).

```
Host (desktop JVM, desktop ORT jar, FP32 model):
  voices:  noise floor -34.1 -> -96.8 dB (INT8: -91.5)
           vs Python FP32 streamer: SNR 78.17 dB, maxdiff 0.00003
  traffic: noise floor -19.1 -> -83.7 dB (INT8: -73.8), 3.2x RT
  (INT8 host was 2.5-3.6x RT; FP32 published quality: PESQ 2.87 vs 2.85)
Guest (x86_64 HQ APK, PenguDroid):
  pd-doctor: app.cleanvoice.hq, runs on ART, 2/2 loadable
  pd-fast tab0: OCR "AI model ready · Fast-DPDFNet HQ (FP32) (8.3 MB)"
  tap sequence demo -> Clean -> Cleaned segment -> Play completes;
  evidence: test-evidence/v12-editor-cleaned-ab.png is INT8; HQ run
  frames in /tmp/shots-hq-multi (stats show the FP32 noise floors).
```

The other upstream family — **`dpdfnet2_48khz_hr`** (48 kHz,
n_fft 960, hop 480, 481 bins, erb 32 / spec 96, state 56,436, T=1
`spec+state` interface, 11 MB) — was downloaded and inspected: it is
*not* covered by fast-dpdfnet's batched exporter (baseline-16k only)
or its streamer (8/16 kHz only). A 48 kHz edition needs a generalized
T=1 streamer (960-pt FFT, state-vector carry, per-frame ORT calls at
100/s — likely well under real-time per frame overhead) and its own
parity harness against a T=1 reference derived from the model
metadata. Scoped as future work in AI-REPRODUCE-GUIDE §7c; not
shipped half-verified.

## What headless testing cannot prove here

Per the kit: microphone recording, audio playback, the system file picker and
share sheet need a real device/interactive Wayland session. Those paths share
the same tested engine (host + in-guest clean), but are **not** claimed as
device-verified.
