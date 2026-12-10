# CleanVoice — fast AI noise removal for Android recordings

**Denoise voice recordings on-device, in one tap. No account, no uploads, no internet.**

CleanVoice removes background voices, café chatter, traffic and horns from
your recordings using the optimized **Fast-DPDFNet INT8** speech-enhancement
model (2.9 MB, Ceva‑IP DPDFNet) running locally via ONNX Runtime — in roughly
real-time on a phone CPU. Also known (search terms): audio denoiser, noise
removal, noise cancellation, voice cleaner, speech enhancement, background
noise remover, call recorder cleaner.

<p align="center">
  <img src="docs/promo/promo-1-home.jpg" width="300" alt="Remove background noise in one tap — CleanVoice home screen">
  <img src="docs/promo/promo-2-before-after.jpg" width="300" alt="Tap Clean, hear the difference — before/after waveform with instant A/B switching">
  <img src="docs/promo/promo-3-private-offline.jpg" width="300" alt="No uploads, no account — 100% private, on-device AI">
</p>

<p align="center"><em>Remove background noise · Tap Clean, hear the difference · 100% private, offline</em></p>

<p align="center">
  <a href="https://github.com/ampl0/cleanvoice/releases/download/v1.2.0/cleanvoice-promo-fa.mp4">
    <strong>▶ Watch the 52-second Persian promo video (MP4, 8.4 MB)</strong>
  </a><br>
  <sub>Vertical Reel format, Persian voiceover, real app captures — script, Suno music prompt and regeneration in <a href="docs/PROMO-FA.md">docs/PROMO-FA.md</a></sub>
</p>

## Download

From the [latest release](https://github.com/ampl0/cleanvoice/releases/latest):

| File | Size | For |
|---|---|---|
| [`CleanVoice-android-arm64.apk`](https://github.com/ampl0/cleanvoice/releases/latest/download/CleanVoice-android-arm64.apk) | 9.3 MB | Real Android phones (most devices today) |
| [`CleanVoice-android-x86_64.apk`](https://github.com/ampl0/cleanvoice/releases/latest/download/CleanVoice-android-x86_64.apk) | 11 MB | Emulators and headless test rigs |
| [`CleanVoice-HQ-android-arm64.apk`](https://github.com/ampl0/cleanvoice/releases/latest/download/CleanVoice-HQ-android-arm64.apk) | 15 MB | **HQ edition** (FP32 model, `app.cleanvoice.hq`) — max fidelity |
| [`CleanVoice-HQ-android-x86_64.apk`](https://github.com/ampl0/cleanvoice/releases/latest/download/CleanVoice-HQ-android-x86_64.apk) | 16 MB | HQ edition for emulators / headless rigs |

**HQ edition:** same app with the full-precision FP32 Fast-DPDFNet
model (all the bundled demo/test clips and features identical).
Measured delta vs INT8 is small but real (published PESQ 2.87 vs
2.85; deeper noise floors on the sample clips: traffic −83.7 dB vs
−73.8 dB) at roughly half the processing speed and +5 MB size.
Default INT8 unless you want every last bit of fidelity. Both
editions install side by side (`app.cleanvoice` / `app.cleanvoice.hq`).

Checksums are in the release's `SHA256SUMS.txt`. Install the APK, open
**CleanVoice**, and follow the five numbered steps on screen:

1. **Try a sample** — two noisy clips from the Fast-DPDFNet project
   (“Voices in a café”, “Traffic and horns”). Tap one, then tap **Clean**.
2. **Your audio** — pick one file or several (WAV, MP3, M4A/AAC…), or
   record your voice in-app.
3. **Clean the noise** — one big button, with progress.
4. **Listen: before and after** — waveform (grey = original, green =
   cleaned), plain-English analysis (noise floor, level, estimated SNR,
   silence), and A/B playback.
5. **Save or share** — cleaned files go to `Music/CleanVoice` as 16 kHz
   WAV, or share them to any app.

### Good to know

- Works **fully offline** — the app has no INTERNET permission at all.
- **Share to CleanVoice** from any app: send it an audio or video file
  (or open one with it) and it imports, appears in your library, and
  denoises — for video, the audio track is extracted and cleaned.
- **Background cleaning:** long jobs keep running with live progress
  and a completion notification (`Cleaning… 42% · 1.8× RT · ~12s left`),
  even if you leave the editor; very long files stream segment-by-segment
  instead of loading fully into memory.
- Cleaned audio is **16 kHz mono WAV** (ideal for voice notes, calls and
  transcription). Files longer than 30 minutes should be trimmed first.
- If the AI model ever can't load on a device, CleanVoice falls back to a
  built-in simple noise reducer and tells you on screen.
- Requires Android 8.0+ (API 26). Recording asks for the microphone
  permission only when you tap **Record voice**.
- Test APKs are signed with the Android debug key so they install anywhere;
  use your own upload key before publishing to a store.

## Build from source

Requirements: JDK 17, Android SDK 34 (`platforms;android-34`,
`build-tools;34.0.0`).

```bash
./gradlew assembleRelease   # per-ABI APKs in app/build/outputs/apk/release/
```

Pure Java + Android Views — no AndroidX, no Compose, one dependency
(ONNX Runtime Android). Release builds are R8-minified with resources
shrunk and ship as per-ABI splits (arm64-v8a / x86_64) to stay tiny.

### Regenerate the model asset

`app/src/main/assets/model_int8.onnx` + `dpdfnet_meta.bin` are produced
from the upstream Ceva‑IP checkpoint by Fast-DPDFNet's exporter.
[`tools/make_assets.py`](tools/make_assets.py) does it end-to-end,
including two adaptations for upstream drift (the checkpoint now lives at
`onnx/baseline.onnx` on Hugging Face, and the exporter needed a −421
initializer renumbering plus the newer stacked grouped-linear layout).
The bundled samples are the Fast-DPDFNet project's published noisy examples.

## How it works

- **`OnnxDenoiser`** — a Java port of Fast-DPDFNet's streaming runtime:
  own 320-point FFT (radix‑2/5), ERB features with running normalisation,
  one ONNX pass per 100 ms chunk (fixed T=10 INT8 model), overlap-add
  ISTFT. Verified on the host JVM against the Python streamer (65 dB SNR).
- **`DspDenoiser`** — spectral-gating fallback (steady hum/traffic; it
  cannot separate competing voices — that's the AI model's job).
- Pure-Java helpers (`WavIO`, `AudioStats`, `Resample`) have no Android
  dependencies and are tested with plain `javac`/`java`
  (see [`tools/host-test/`](tools/host-test/)).
- Processing happens in the background with progress; multiple picked files
  are cleaned as a queue; optional auto-level normalises the result.

Measured on the published samples (host JVM, this project's test runs):
café-voices noise floor −34.1 → −91.5 dB; traffic/horns −19.1 → −73.8 dB;
8.9 s of audio cleaned in ~2.5–3.6 s.

## Testing

Layered, cheapest first — full details, numbers and evidence in
[`TESTING.md`](TESTING.md) and [`test-evidence/`](test-evidence/):

1. **Host engine** — FFT/WAV/stats unit tests; Java-vs-Python parity (65 dB).
2. **Static** — `pd-jni-check.sh` (“JNI symbols look consistent”) and
   `pd-doctor.sh` (“runs on ART”, 2/2 libs loadable) from
   [`ampl0/pengudroid-fast-test-kit`](https://github.com/ampl0/pengudroid-fast-test-kit).
3. **Headless UI (PenguDroid)** — real launches with screenshot+OCR proof
   strings, a tap-driven sample→clean flow (synthetic taps + focus keys)
   with on-screen cleaned stats, and the guest-written WAV verified
   numerically (65.05 dB SI-SNR vs host).
4. **Real device** — microphone, playback, picker and share sheet:
   *not* claimed (headless testing fundamentally can't prove these).

Because the upstream PenguDroid 0.3.0 AppImage was deleted from GitHub,
the test kit now falls back to a lite mirror release on
[`ampl0/pengudroid-fast-test-kit`](https://github.com/ampl0/pengudroid-fast-test-kit/releases/tag/pengudroid-lite-v0.3.0);
see that repo's `docs/TEST-EXPERIENCE.md` for the search trail and fixes.

## Documentation

- [`docs/PROJECT-JOURNEY.md`](docs/PROJECT-JOURNEY.md) — the whole story
  in one file: original ask → research → v1.0 build → layered testing →
  the missing-AppImage detour and lite mirror → v1.1 enhancement round →
  Play-style screenshot/promo round → publishing, with a shot inventory.
- [`docs/IDEA-AND-PROCESS.md`](docs/IDEA-AND-PROCESS.md) — the idea, the
  research findings, architecture decisions, and every hurdle hit while
  getting from upstream repos to a shipped APK.
- [`docs/AI-REPRODUCE-GUIDE.md`](docs/AI-REPRODUCE-GUIDE.md) — a complete,
  agent-proof reproduction guide: exact commands for the model export,
  SDK setup, builds, host tests and headless PenguDroid tests (including
  multi-tap interaction sequences), plus a failure→fix map and a
  verification checklist.
- [`TESTING.md`](TESTING.md) — measured test results and evidence index.

## License & attribution

Apache-2.0 (see [`LICENSE`](LICENSE)). Model weights and architecture:
Ceva, Inc. ([Ceva‑IP/DPDFNet](https://github.com/ceva-ip/DPDFNet), on
Hugging Face); chunked-streaming optimisation:
[`suyash-singh101/fast-dpdfnet`](https://github.com/suyash-singh101/fast-dpdfnet);
sample audio: Fast-DPDFNet project examples; headless test method:
[`ampl0/pengudroid-fast-test-kit`](https://github.com/ampl0/pengudroid-fast-test-kit);
ONNX Runtime: Microsoft (MIT).

**Keywords:** android app, audio denoising, noise removal, noise
cancellation, background noise remover, voice cleaner, speech enhancement,
DPDFNet, DeepFilterNet, ONNX Runtime, offline AI, privacy, voice recorder,
call recording cleanup, Java Android, tiny APK, PenguDroid testing.
