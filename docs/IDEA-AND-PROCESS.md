# Idea & process — how CleanVoice came to be

> **v1.1 update:** this document describes the v1.0 architecture and
> build process. The later enhancement round (library/editor/settings
> redesign), screenshot/promo round, and publishing history are covered
> chronologically in [`PROJECT-JOURNEY.md`](PROJECT-JOURNEY.md); the
> current UI is described there and in the README.

## The problem

Voice recordings made anywhere except a studio — phone calls in cafés,
voice notes in traffic, recordings near a fan or a crowd — come out buried
in noise. Cloud denoisers fix that but cost privacy (audio leaves the
phone), latency, accounts and money. Classic on-device filters (stationary
noise subtraction, RNNoise-style) handle steady hum but **not competing
background voices**, because speech-like noise looks like speech.

## The research finding that made it possible

[Ceva-IP/DPDFNet](https://github.com/ceva-ip/DPDFNet) is an open,
causal, real-time speech-enhancement model (dual-path RNN over
DeepFilterNet2) that *does* remove competing voices. Its official ONNX
checkpoint is exported for embedded DSPs with a hardcoded `batch=1`,
10 ms single-frame interface: on a CPU that reloads 8.4 MB of weights 100×/s
through hundreds of tiny ops. The companion project
[`suyash-singh101/fast-dpdfnet`](https://github.com/suyash-singh101/fast-dpdfnet)
optimizes that graph offline (batched `[B,T]` streaming, 8-lane SIMD padding,
per-channel INT8 quantization; published results up to 5.6–6.4× faster,
8.4 MB → 2.8 MB, identical quality: WB-PESQ 2.87, SI-SNR 13.84 dB). Its
audio-sample page (café voices, traffic+horns, before/after) became both
our demo content and our ground-truth test fixtures.

Idea: **take the optimized INT8 streaming model, port its Python runtime to
pure Java, and wrap it in the smallest possible Android app** — no account,
no backend, no heavy UI toolkit — so denoise+analyze+record+compare+share
runs entirely on-device in a ~9 MB APK.

## Architecture decisions (and why)

```
Pick/record sample ─► decode to mono float ─► resample to 16 kHz
        │                                            │
        │                              ┌─────────────▼──────────────┐
        │                              │  OnnxDenoiser (Java port)  │
        │                              │  STFT 320pt FFT (own       │
        │                              │  radix-2/5 impl) → ERB     │
        │                              │  features → 1 ONNX pass /  │
        │                              │  100ms chunk (T=10 INT8)   │
        │                              │  → ISTFT overlap-add       │
        │                              └─────────────┬──────────────┘
        │                                     fallback: DspDenoiser
        │                                     (spectral gating)
        ▼                                            ▼
   WaveformView (original grey / cleaned green)   AudioStats (noise floor,
                                                    level, SNR estimate…)
        └────────── Play A/B · Save to Music · Share ──────────┘
```

- **Pure Java + Android Views, zero AndroidX/Compose.** Smaller APK,
  faster build, and — decisive for testing — the engine classes have no
  Android imports, so they unit-test on a desktop JVM.
- **Fixed T=10 (100 ms) INT8 model** (`model_int8.onnx`, 2.9 MB): the
  smallest/fastest variant; one ONNX session per app run, weights stay hot.
- **Exact Python parity**: the Java streamer mirrors `streamer.py`
  constants/layouts (Vorbis window, 0.003125 scaling, ERB running norm
  `a=0.98`, reflect-pad enhance framing, OLA tails). Verified: **65 dB SNR**
  vs the Python streamer on the same model.
- **Own 320-pt FFT** (320 = 2⁶·5, recursive Cooley–Tukey + shared twiddle
  table) — Android has no FFT API; verified against a naive DFT (4e-6).
- **A DSP fallback** (`DspDenoiser`, spectral gating with smoothed gains):
  if the ONNX runtime can't load on some device/ABI, the app still does
  something useful (traffic/hum −13 dB floor in tests) and says so on
  screen. It cannot remove competing voices — that's the AI model's job.
- **Per-ABI split APKs** (arm64-v8a for phones, x86_64 for emulators):
  one native slice each instead of a fat universal.
- **Framework-only share provider** (a ~100-line `ContentProvider`
  instead of AndroidX FileProvider) and **no INTERNET permission at all**.

## Process — what actually happened, hurdle by hurdle

1. **Cloned both upstream repos** (`fast-dpdfnet`, `pengudroid-fast-test-kit`)
   and read the streamer/exporter code before writing any app code.
2. **Model export broke twice**: the hub helper points at
   `onnx/dpdfnet_baseline.onnx`, which 404s (the file is now
   `onnx/baseline.onnx`); and the exporter hardcodes initializer names
   (`onnx::Conv_1436…`) from an older export — current checkpoint numbering
   is offset by **−421**, and grouped linears are now stored as single
   `[G, Cin, Cout]` stacks instead of per-group `.layers.{g}` weights.
   `tools/make_assets.py` applies both adaptations to a *copy* of the
   exporter and produces the batched FP32 + fixed-T=10 INT8 models.
   Validated: aligned SNR vs the same-checkpoint upstream T=1 reference
   65 dB (FP32) / 53 dB (INT8); vs the repo's published reference WAVs
   30–45 dB at lag 0 (the upstream WAVs carry a known 480-sample delay).
3. **Ported the streamer to Java** (`OnnxDenoiser`) and proved it on the
   desktop JVM with the desktop ONNX Runtime jar before touching Android:
   identical output to Python (65 dB SNR, noise floor −34 → −92 dB on the
   café sample, ~2.5–3.8× real-time in this container).
4. **Built the app** (single Activity, five numbered on-screen steps:
   sample → pick/record → clean → listen A/B → save/share), plus WAV/MP3/M4A
   decode via MediaCodec, 16 kHz recording, analysis stats, waveform view,
   MediaStore save, framework share provider.
5. **Tested the hard way, cheapest first** (details in `../TESTING.md`):
   host unit tests → kit's `pd-jni-check`/`pd-doctor` → headless PenguDroid
   launches with OCR proof strings reachable only after native model load →
   a tap-driven autopilot run that produced a cleaned WAV inside the guest
   (65.05 dB SI-SNR vs host) → synthetic-tap sequences (coordinate taps,
   then Tab×5+Enter focus navigation) completing a full
   tap→clean flow on the final APK.
6. **Hit the missing-AppImage problem**: upstream's 0.3.0 release asset was
   deleted from GitHub (no tags/releases left; no Wayback/CommonCrawl/SWH/
   mirror copy exists — full search in the kit repo's
   `docs/TEST-EXPERIENCE.md`). Built PenguDroid from source, wrapped it for
   the kit, and published a lite AppImage mirror release on the kit repo
   (`pengudroid-lite-v0.3.0`) with automatic fallback in the kit scripts —
   so this testing path keeps working for anyone.
7. **Removed the temporary test autopilot**, rebuilt, and re-verified the
   shipped release APK headlessly (doctor verdict + AI-ready OCR).

## Results

- APKs: 9.3 MB (arm64), 11 MB (x86_64) — model 2.9 MB of that.
- Speed (this container, host JVM): 8.9 s audio cleaned in ~2.4–3.6 s
  (≈2.5–3.8× real-time); phones with NEON will typically be faster.
- Quality on published samples: café voices noise floor −34.1 → −91.5 dB;
  traffic/horns −19.1 → −73.8 dB; matches upstream Fast-DPDFNet references.
- Privacy: fully offline; the manifest has no INTERNET permission.

## Limitations & future work

- Output is 16 kHz mono WAV (ideal for voice/call/transcription; not
  hi-fi music). A 48 kHz model variant exists upstream (`dpdfnet2_48khz_hr`)
  if that ever matters more than size.
- Mic recording, playback, picker and share sheet need a real device to
  verify — headless testing cannot prove them (see kit rung 4).
- Live/streaming denoising (real-time call path) is the natural next step:
  the Java streamer already works in 100 ms chunks.
- Release builds here are signed with the debug key for testing; use an
  upload key for store distribution.

## Credits

Model & architecture: Ceva, Inc. — [Ceva-IP/DPDFNet](https://github.com/ceva-ip/DPDFNet)
(paper: Rika et al. 2025, building on DeepFilterNet2). Chunked/batched
optimization: [`suyash-singh101/fast-dpdfnet`](https://github.com/suyash-singh101/fast-dpdfnet)
(Apache-2.0). Sample audio: Fast-DPDFNet project examples. ONNX Runtime:
Microsoft (MIT). Headless test method: [`ampl0/pengudroid-fast-test-kit`](https://github.com/ampl0/pengudroid-fast-test-kit).
Everything else in this repo: Apache-2.0 (see `LICENSE`).
