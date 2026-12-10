# AI-agent reproduction guide — rebuild CleanVoice from scratch

Audience: an AI coding agent (or human) with a fresh Linux x86_64 container,
≥10 GB disk, internet, and **no phone/emulator**. Goal: reproduce the app,
the model asset, and the test evidence in `../TESTING.md`. Follow in order;
stop and fix at the first failing step. Never print or commit tokens
(`$GH_TOKEN` is referenced by name only).

## 0. Ground rules learned the hard way

- Cheapest test first: host JVM → static APK checks → headless PenguDroid →
  real device (only for mic/playback/picker). Never boot an emulator to
  answer a question a symbol table or a JVM run can answer.
- Prove runtime behavior **downstream** of the risky code (an OCR string
  only reachable after native success, a written file), never by exit code.
- Test-harness workarounds (autopilot hooks, wrapper scripts) are
  temporary: remove before shipping, then re-verify the shipped artifact.

## 1. Get the two upstream repos + the checkpoint

```bash
git clone --depth 1 https://github.com/suyash-singh101/fast-dpdfnet
git clone --depth 1 https://github.com/ampl0/pengudroid-fast-test-kit
# NOTE: fast-dpdfnet's hub.py URL (onnx/dpdfnet_baseline.onnx) 404s.
# The checkpoint really lives at:
curl -L -o dpdfnet_baseline.onnx \
  https://huggingface.co/Ceva-IP/DPDFNet/resolve/main/onnx/baseline.onnx
python3 -c "import onnx; m=onnx.load('dpdfnet_baseline.onnx'); \
  print({p.key:p.value for p in m.metadata_props if p.key in ('profile','state_size')})"
# expect profile=dpdfnet_16khz, state_size=38256
```

## 2. Regenerate the model asset (tools/make_assets.py)

```bash
python3 -m pip install --target=/tmp/pylibs numpy onnx onnxruntime
python3 -m pip install --target=/tmp/pylibs torch \
  --index-url https://download.pytorch.org/whl/cpu \
  --extra-index-url https://pypi.org/simple
PYTHONPATH=/tmp/pylibs FAST_DPDFNET_DIR=$PWD/fast-dpdfnet \
  python3 tools/make_assets.py
# produces app/src/main/assets/{model_int8.onnx, dpdfnet_meta.bin,
#                                sample_voices.wav, sample_traffic.wav}
```

What the script patches in a *copy* of upstream's exporter (both verified
necessary): initializer names `onnx::Conv_N` shift by **−421**, and grouped
linears in current checkpoints are single `[G,Cin,Cout]` stacks with a
concatenated bias (split into per-group weights for `GroupedLinearBMM`).
Sanity-check the export before building any APK:

```bash
PYTHONPATH=/tmp/pylibs:fast-dpdfnet/src python3 - <<'PY'
import numpy as np, wave
from fast_dpdfnet import FastDPDFNet
def read(p):
    with wave.open(p) as f:
        return np.frombuffer(f.readframes(f.getnframes()),dtype=np.int16).astype(np.float32)/32768
x = read('fast-dpdfnet/docs/audio/scenario1_voices_1_noisy.wav')
ref = read('fast-dpdfnet/docs/audio/scenario1_voices_4_fast_int8.wav')
y = FastDPDFNet('app/src/main/assets/model_int8.onnx', 1).enhance(x, 16000)
snr = 10*np.log10(np.sum(ref**2)/np.sum((y-ref)**2))
print('SNR vs repo INT8 ref (dB):', round(float(snr),1))  # expect ~40, len>=142400
PY
```

(Lag-0 SNR vs the *upstream* WAVs is meaningless — they carry a 480-sample
delay; aligned SNR vs a same-checkpoint T=1 run was 65 dB FP32 / 53 dB INT8.)

## 3. Android SDK (no Android Studio needed)

```bash
mkdir -p sdk/cmdline-tools
curl -sL -o cmdtools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
unzip -qo cmdtools.zip -d sdk/cmdline-tools
mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest
yes | sdk/cmdline-tools/latest/bin/sdkmanager --licenses >/dev/null
sdk/cmdline-tools/latest/bin/sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"
printf 'sdk.dir=%s/sdk\n' "$PWD" > local.properties
curl -sL -o gradle.zip https://services.gradle.org/distributions/gradle-8.7-bin.zip
unzip -qo gradle.zip -d /tmp/gradle-dist
/tmp/gradle-dist/gradle-8.7/bin/gradle wrapper --gradle-version 8.7 --distribution-type bin
```

## 4. Build the APKs

```bash
./gradlew assembleRelease assembleDebug --console=plain
# expect app/build/outputs/apk/release/app-{arm64-v8a,x86_64}-release.apk
# (~9.3 MB / ~11 MB), R8-minified, debug-signed for testing
```

Project shape to reproduce: `namespace app.cleanvoice`, minSdk 26,
target/compile 34, Java 17, **no AndroidX**, only dependency
`com.microsoft.onnxruntime:onnxruntime-android:1.20.0`, ABI `splits`
(arm64-v8a + x86_64, no universal), `extractNativeLibs=true` +
`useLegacyPackaging true`, R8 keeps for `ai.onnxruntime.**`, custom
`View` constructors and the manifest-instantiated provider. The engine
(`OnnxDenoiser`, `DspDenoiser`, `Fft320`, `WavIO`, `AudioStats`,
`Resample`) is pure Java — keep it Android-free.

## 5. Host engine tests (before any Android boot)

```bash
SRC=app/src/main/java/app/cleanvoice
mkdir -p /tmp/hostcheck/classes
javac -d /tmp/hostcheck/classes $SRC/Fft320.java $SRC/WavIO.java \
  $SRC/AudioStats.java $SRC/Resample.java $SRC/Denoiser.java \
  $SRC/DspDenoiser.java tools/host-test/TestMain.java
java -Dsamples=$PWD/fast-dpdfnet/docs/audio/ \
  -cp /tmp/hostcheck/classes app.cleanvoice.TestMain
# expect ALL PASS (FFT vs naive DFT ~4e-6; WAV roundtrip; DSP traffic -13 dB)

curl -sL -o ort-desktop.jar https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime/1.20.0/onnxruntime-1.20.0.jar
javac -cp ort-desktop.jar -d /tmp/hostcheck/classes \
  $SRC/Fft320.java $SRC/WavIO.java $SRC/AudioStats.java $SRC/Resample.java \
  $SRC/Denoiser.java $SRC/DspDenoiser.java $SRC/OnnxDenoiser.java \
  tools/host-test/OnnxTestMain.java
java -Dassets=$PWD/app/src/main/assets/ -Dsamples=$PWD/fast-dpdfnet/docs/audio/ \
  -cp /tmp/hostcheck/classes:ort-desktop.jar app.cleanvoice.OnnxTestMain
# expect: voices noise floor -34.1 -> ~-91.5 dB, PASS onnx-java-voices
#         (vs Python same-model SNR ~65 dB if you supply -Dpyref=<python wav>)
```

## 6. Headless Android test (PenguDroid fast-test-kit method)

The upstream 0.3.0 AppImage was deleted from GitHub (see the kit's
`docs/TEST-EXPERIENCE.md`). Use the kit repo's lite mirror release — the
kit scripts fall back to it automatically:

```bash
apt-get install -y sway grim wlr-randr mesa-utils libegl1 libgles2 \
  imagemagick tesseract-ocr curl unzip python3 erofs-utils
git clone https://github.com/ampl0/pengudroid-fast-test-kit
cd pengudroid-fast-test-kit
export APPIMAGE=${APPIMAGE:-/opt/pengudroid/PenguDroid-0.3.0-x86_64.AppImage}
# first run downloads the lite mirror (68 MB, SHA-pinned) when upstream 404s,
# then prepares the Android runtime (~0.95 GB GSI -> ~2.6 GB cache)
scripts/pd-jni-check.sh <project>/app/build/outputs/apk/release/app-x86_64-release.apk
scripts/pd-doctor.sh    <project>/app/build/outputs/apk/release/app-x86_64-release.apk
# expect: JNI VERDICT consistent · doctor verdict "runs on ART", loadable 2/2
scripts/pd-fast.sh <project>/app/build/outputs/apk/release/app-x86_64-release.apk --tabs 0 --out /tmp/shots
# expect tab0.txt to contain: AI model ready: Fast-DPDFNet INT8 (2.9 MB), offline
grep -iE 'UnsatisfiedLink|No implementation|ClassCast|FATAL' /tmp/shots/launch-*.log  # expect: clean
```

Real interaction (all in-guest, no emulator; `pengudroid tap`/uinput is a
dead end headless — use synth events and *prove* each tap downstream):

```bash
# one tap by label (self-timing for View apps):
PENGUDROID_CLICK_TEXT='Traffic and horns' PENGUDROID_TRACE_INPUT=1 \
  pengudroid-launch-with-dump-env app.apk
#   -> log: click-text "Traffic and horns" … -> 1 root(s); screen: Selected: Traffic…
# NOTE: shipped pd-click.sh single-quotes its $(basename) call — use pd-fast's quoting form.

# multi-tap sequence in one launch (delays are per-tap waits, cumulative):
# v1.1 layout, 720x1280 frame space — Voices demo button centre is
# (211,1185) per the apphost's own click-text rect log; re-derive yours
# with PENGUDROID_PROBE_VIEWS=1 or a frame dump before hardcoding.
PENGUDROID_SYNTH_CLICK='211,1185@15000;360,795@6000;540,645@30000;105,645@4000'
PENGUDROID_PROBE_DELAY=6000
#   -> tap demo -> tap Clean -> tap "Cleaned" segment -> tap Play, one session
#   -> editor shows CLEANED stats (noise floor ~-92 dB), Cleaned segment
#      selected, and files/cleaned/*_cleaned.wav (re)written — delete the
#      guest's files/ + shared_prefs before the run to prove provenance.
#      Allow the A/B tap a long gap after Clean: the slow guest may still
#      be cleaning (button disabled) when a too-early tap lands.

# v1.0 layout alternative for reaching a below-fold Clean button: tap the
# sample, then focus-keys (Tab x5, Enter) — a text-tap there reports
# "found no match" because the button is not shown in a ScrollView:
PENGUDROID_SYNTH_CLICK='195,615@15000'
PENGUDROID_SYNTH_KEYS='20000:15,+800,15,+800,15,+800,15,+800,15,+800,28'  # Tab x5, Enter
```

Coordinates above are for this app's 720×1280 frame dump; re-derive yours
with `PENGUDROID_PROBE_VIEWS=1` or by locating the button rect in a frame.

## 7. Failure → fix quick map

| Symptom | Fix |
|---|---|
| `hub.py` download 404 | fetch `onnx/baseline.onnx` directly (step 1) |
| exporter `KeyError: onnx::Conv_1436` / `.layers.N.weight` | apply the −421 renumber + stacked-grouped-linear handling (`tools/make_assets.py` does) |
| `process-identity: root` | run PenguDroid as the non-root `pengu` user |
| `pengudroid-daemon: not found` | put the daemon binary on `PATH` beside the CLI (wrapper/AppRun does) |
| `missing fsck.erofs` | `apt-get install erofs-utils` |
| `unsupported component runtime schema/target` | lite/legacy sysroot path: use HEAD PenguDroid (upstream `from_root_if_component` fallback) + compat-scan tolerance; the 0.3.0 *commit* lite build hard-fails here — it only worked packaged with its bundled component store |
| `Writable dex file …` | `chmod 444` the staged APK |
| click injected but screen unchanged | wrong element/timing — prove downstream (screen change, log line, written file); use text-click, `@delayMs` sequences, focus keys, or a debug autopilot (remove it + re-verify final APK afterwards) |
| next boot fails mysteriously | reap `/tmp/pengudroid-art-*` (~393 MB/launch leak); kill guests by PID, never `pkill -f <app>` |
| empty OCR proof | install `tesseract-ocr`; the kit warns loudly now |
| R8 breaks custom views/provider | keep rules in `app/proguard-rules.pro` (View `(Context, AttributeSet)` ctor, provider ctor, `ai.onnxruntime.**`) |

## 7b. v1.2 additions (background, memory, share intents)

- **Background cleaning:** `CleanService` (foreground, `dataSync`)
  owns the notification; the Activity's static single-thread executor
  does the work. Start it in `cleanTargets`, update it from the
  progress callback (throttled, fully try/catch-guarded — binder-less
  guests NPE inside `getNotificationChannel`), and post the completion
  notification from the *background thread* when the loop ends, so it
  fires even if the user has navigated away. POST_NOTIFICATIONS
  (API 33+) is requested once, in context, with the clean deferred
  until the result; denial still cleans. Force-stop/recents-swipe can
  still kill the process — that is a platform rule, document it.
- **Memory:** imports reject >300 MB sources and >30 min decoded audio;
  queued items drop their decoded `float[]` after writing the
  persistent original (reload on demand); >60 s files clean through
  `SegmentedCleaner` (30 s core + 1 s context, file→file via
  `WavIO.WavReader`/`writeHeader`+`writeSamples`), >15 min editor
  views use `AudioStats.computeStreaming` + stored peaks. Host-test
  both paths (`tools/host-test/TestMain.java`).
- **Live RTF/ETA:** progress text = `Cleaning <label>… <pct>% · <x.x>× RT
  · ~<eta> left`, derived from elapsed wall time and known total audio
  seconds (sum of target durations, computed before the loop).
- **Share/open intents:** `SEND`/`SEND_MULTIPLE` (stream extra) and
  `VIEW` (content/file schemes) for `audio/*` and `video/*`,
  `launchMode=singleTop` + `onNewIntent`; filter by resolved MIME
  prefix, then feed the normal import pipeline. Video cleans via its
  audio track (`AudioDecoder`/MediaExtractor); output stays WAV.
  Headless PenguDroid cannot deliver intents (CLI has no intent
  injection) — verify manifest with `aapt2 dump xmltree --file
  AndroidManifest.xml app.apk` and say so honestly.
- **Icon+label buttons:** never use compound drawables on centered
  Buttons (icons strand at the padding edge — visible in v1.1 shots).
  Use a horizontal `LinearLayout` icon+label group with
  `gravity=center`; change the *label* TextView's text from code.

## 7c. HQ edition (FP32 flavor) and the 48 kHz model

**HQ flavor (shipped in v1.3.0):** the FP32 sibling of the INT8 model
(`dpdfnet_baseline_bt_fp32.onnx`, 8.3 MB, dynamic-T) dropped into
`app/src/hq/assets/model_int8.onnx` (same asset name ⇒ zero Java
changes; ERB/meta verified identical to INT8). Gradle:
`productFlavors { int8; hq { applicationIdSuffix ".hq";
versionNameSuffix "-HQ" } }` under dimension `quality`.
Build: `./gradlew assembleRelease` (all flavors × ABIs), or
`assembleInt8Release` / `assembleHqRelease`. Verify on host by pointing
`OnnxTestMain -Dassets=` at a dir containing the FP32 file as
`model_int8.onnx` + the shared `dpdfnet_meta.bin`, with a Python FP32
reference WAV as `-Dpyref=` (expect ≈78 dB SNR — measured).
Honest quality delta: published PESQ 2.87 (FP32) vs 2.85 (INT8);
same-checkpoint aligned SNR vs T=1 reference 65 dB vs 53 dB. HQ costs
+5.4 MB download and roughly half the speed — a fidelity choice,
not a different league.

**48 kHz HR model (investigated, not shipped):**
`onnx/dpdfnet2_48khz_hr.onnx` on Hugging Face (11 MB) is a different
beast: `dpdfnet2_48khz_hr`, 48 kHz, n_fft 960, hop 480, 481 freq bins,
erb 32 / spec 96, **state_size 56436**, T=1 interface
(`spec [1,1,481,2]` + `state_in` → `spec_e` + `state_out`). The
batched exporter refuses it (baseline-16k only) and fast-dpdfnet's
streamer hardcodes 16 kHz. A port means: generalized FFT (960 =
2⁶·3·5 needs a radix‑3 step), Vorbis window 960, T=1 streaming with
state-vector carry (100 ORT calls/sec of audio — expect ≪ real-time
on CPU), plus a Python T=1 reference derived from the metadata
(`_run_reference_t1_16k` generalized) to prove parity before touching
Java. Do not ship it on analogy alone.

## 8. Publishing (maintainer steps)

```bash
./gradlew assembleRelease
cp app/build/outputs/apk/release/app-arm64-v8a-release.apk dist/CleanVoice-android-arm64.apk
cp app/build/outputs/apk/release/app-x86_64-release.apk  dist/CleanVoice-android-x86_64.apk
(cd dist && sha256sum *.apk > SHA256SUMS.txt)
GH_TOKEN=$GH_TOKEN gh release create v1.0.0 --repo ampl0/cleanvoice \
  --title "CleanVoice v1.0.0" --notes-file RELEASE-NOTES.md \
  dist/CleanVoice-android-arm64.apk dist/CleanVoice-android-x86_64.apk dist/SHA256SUMS.txt
GH_TOKEN=$GH_TOKEN gh repo edit ampl0/cleanvoice --add-topic android \
  --add-topic audio-processing --add-topic speech-enhancement \
  --add-topic noise-suppression --add-topic onnx --add-topic onnxruntime \
  --add-topic dpdfnet --add-topic offline-first --add-topic privacy --add-topic java
GH_TOKEN=$GH_TOKEN gh api repos/ampl0/cleanvoice/releases/tags/v1.0.0 \
  --jq '{tag:.tag_name, assets:[.assets[]|{name,size,state}]}'
```

## 9. Verification checklist (all must be true before claiming done)

- [ ] Host: `TestMain` ALL PASS; `OnnxTestMain` PASS (noise floor drops >30 dB)
- [ ] Static: `pd-jni-check` VERDICT consistent; `pd-doctor` “runs on ART”, 2/2 loadable; `aapt2 dump badging` shows only `RECORD_AUDIO`; `apksigner verify` OK
- [ ] Headless: `pd-fast` tab0 OCR contains the AI-ready string; launch logs free of `FATAL|UnsatisfiedLink|ClassCast`
- [ ] Interaction: at least one synth tap with downstream screen change; ideally tap→clean flow with guest-written WAV + stats on screen
- [ ] Final artifact: checks above run on the **shipped** APK (no autopilot/test hooks in source — grep for them)
- [ ] Honesty: mic/playback/picker/share NOT claimed (headless can't); lite-vs-full AppImage distinction stated wherever the mirror is mentioned

## 10. Key references

- App + idea/process: `README.md`, `docs/IDEA-AND-PROCESS.md`, `TESTING.md`
- Upstream model/optimizer: https://github.com/suyash-singh101/fast-dpdfnet ·
  checkpoint: https://huggingface.co/Ceva-IP/DPDFNet (`onnx/baseline.onnx`)
- Test kit + lite AppImage mirror: https://github.com/ampl0/pengudroid-fast-test-kit
  (release `pengudroid-lite-v0.3.0`; experience doc `docs/TEST-EXPERIENCE.md` there)
- PenguDroid upstream (source): https://github.com/denizomer10/PenguDroid
  (0.3.0 release commit `5fb0f6e5e756ae94c936d820718da669c5c6398d`; HEAD fixes legacy detection)
