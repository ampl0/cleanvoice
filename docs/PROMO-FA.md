# Promo video (Persian) — script, music prompts, and regeneration

Vertical (1080×1920) ~52 s advertisement cut from **real captures of the
shipping app**, with a Persian voiceover generated with Cilla-Lite
(`mehdi-hf/cilla-lite`, PocketTTS; see licensing note below) and a
synthesized music bed. Built with the storyboard method of
[`zakariaf/cinecode`](https://github.com/zakariaf/cinecode)
(screenplay → shots → contact-sheet check → mix → render): cinecode's
own cel-shaded rigs/sets and Gemini voices don't fit a real-screenshot
product ad with Persian text, so this follows its pipeline with PIL
stills + ffmpeg instead (see `tools/make_promo_video.py`).

**Watch/download:** `docs/promo-video/cleanvoice-promo-fa.mp4` in the
repo, or the `v1.2.0` GitHub release asset of the same name.

## Script (voiceover, scene by scene)

| # | Shot | On-screen (Persian) | Spoken line |
|---|---|---|---|
| 1 | Noise bars chaos, red hook pill | «سر و صدای محیط کلافه‌ات کرده؟» | سَرَ وَ صِدایِ مُحیطْ کَلافِه‌اَتْ کَردهْ؟ |
| 2 | Pain rows with ✕ marks | «این صدا آشناست؟» | مُشتَری‌هایِ کافِهْ، بوقِ ماشینْ‌ها، هَمکارایِ پُرحَرفْ… صِداتْ تویِ هَر فایلی گُمْ می‌شِهْ. |
| 3 | Reveal: logo + CleanVoice | «با یک لمس، صدای تمیز» | مُعَرِّفی می‌کُنَم: کِلِینْ وُوِیْسْ. یِهْ دُکْمِهْ می‌زَنی، هوشِ مَصنوعی فَقَطْ صِدایِ تو رُ نِگِه می‌دارهْ و بَقیِه‌یِ دُنیا رُ حَذفْ می‌کُنهْ. |
| 4 | Real home screen in phone frame | «فایل رو انتخاب کن. تمیزکاری شروع می‌شه.» | فایلِ صَوتْی یا ویدیوتْ رُ اِنتِخابْ کُنْ، یا هَمین‌جا ضَبطْ کُنْ. بَقیه‌شْ با کِلِینْ وُوِیْسْ! |
| 5 | Real editor, original waveform | «این صدای شماست؟» + `Noise floor -34 dB` | اینْ صِدایِ شُماستْ؛ غَرقْ دَر سَرُ صِدایِ مُحیطْ. |
| 6 | Editor while cleaning | «در حال تمیزکاری…» + `79% · 1.1x RT · ~12s left` | دَر حالِ تَمیزکاری… سُرعَتْ و زَمانِ باقی‌موندهْ رُ هَم زِندِه می‌بینیْ. |
| 7 | Real editor, cleaned (A/B on Cleaned) | «بعد؟ فقط صدای تو.» + `Noise floor -34 -> -92 dB` | بَعدَشْ؟ فَقَطْ صِدایِ تو. نُوِیزِ زَمینِهْ اَز مَنفیِ سی‌وپَنجْ بِه مَنفیِ نَوَدْ و دُوْ دِسی‌بِلْ! |
| 8 | Feature checklist | «چرا کلین‌ویس؟» + ۴ ردیف تیک‌دار | کامِلاً آف‌لاینْ و خُصوصی؛ بِدونْ آپلودْ و بِدونْ حِسابِ کاربری. فایل‌هایِ طَولانی هَمْ بِدونْ هَنگْ تَمیزْ می‌شَنْ. |
| 9 | CTA + QR to the latest release | «همین حالا دانلودش کن» + «رایگان · متن‌باز · فقط ۹.۳ مگابایت» | هَمینْ حالا دانلودِشْ کُنْ؛ لینکشْ تویِ بیوئِهْ. کِلِینْ وُوِیْسْ: صِدایِ تو، واضحْ‌تَر اَز هَمیشِهْ. |

Subtitles: `docs/promo-video/audio/promo-fa.srt` (upload alongside the
video on Instagram/YouTube for accessibility).

### Pronunciation revision (v1.2 promo)

The brand was first voiced from the undiacritized spelling
«کلین‌ویس», which Cilla reads poorly. The script now carries full
vocalization on every sentence (harakat incl. sukun, e.g.
«کِلِینْ وُوِیْسْ») — with one honest caveat, verified in Cilla's
`normalize_fa.py`: its normalizer **strips all diacritics** before
synthesis, so for Cilla the pronunciation is carried by the letter
spelling («کلین وویس», two words), while the diacritics do the work
for human readers, the SRT, and any fallback engine. The spaced
phonetic spelling replaced the ZWNJ one-word form in
`tools/tts_fa.py` (`SENTENCES`, the source of truth for the table
above). A Whisper-based A/B check was considered and dropped at
director request — the director's own vocalized spelling is used.

### Compressed deliverable

The release MP4 is transcoded to **720×1280, ≤2 MB** (2-pass H.264
200 kbps + AAC 80 kbps, voice re-mixed over the same music bed with
sidechain ducking) so it uploads/downloads fast on mobile data;
the 1080×1920 master is reproducible anytime with
`tools/make_promo_video.py` (its `CRF`/bitrate knobs live in the
ffmpeg calls there). All repo images are likewise capped at
≤60 KB (`tools/make_promo.py` outputs 720×1280 q60; raw captures
540px JPEG; evidence originals converted to 540px JPEG).

## Music — Suno prompt (replace the synthesized bed)

The shipped render uses a deterministic synthesized loop (soft pads,
pluck melody, kick/hats at 105 BPM — `synth_music()` in
`tools/make_promo_video.py`) so the video is complete out of the box.
For a polished commercial track, generate on Suno (or Udio/Sky), export,
save as `docs/promo-video/audio/music.mp3`, set
`PROMO_USE_SUPPLIED_MUSIC=1`, and re-render:

**Main prompt (paste into Suno “Style”):**

```
uplifting modern corporate tech-pop instrumental, advertisement background music, warm piano chords, soft electronic drums, gentle synth pads, light melodic pluck, positive energetic feel, clean polished mix, 105 BPM, starts soft and tense, uplifts at the reveal, no vocals, no lyrics, loopable outro
```

**Negative/avoid:** `vocals, lyrics, singing, rap, heavy bass drop, horror, dark ambient, lo-fi noise`

**Structure tip:** generate ~1 min, trim to the video length
(voiceover is 49.3 s; total ≈ 52 s). The render sidechain-ducks the
music under the voice and loudnorms to −16 LUFS, so a hot master is fine.

Alternatives if the main style feels off:

- *Warm/lo-fi:* `cozy lo-fi hip-hop instrumental, soft piano, vinyl warmth, chill coffee-shop vibe, advertisement background, no vocals` (fits the café hook)
- *Cinematic-tech:* `minimal cinematic tech groove, pulse bass, airy pads, premium app launch film, builds to a confident finish, instrumental only`

Licensing: Suno outputs are cleared for commercial use on paid plans
(check your plan's terms); the synthesized bed in-repo is original code
(safe to ship as-is). The Cilla-Lite voice is **CC BY-NC 4.0** —
non-commercial use with attribution; for a commercial campaign either
license it (oncillaai.com) or re-render the voice with the Edge-TTS
fallback (`tools/tts_fa.py` without `CILLA_DIR`).

**Custom phonemes:** not on Cilla-Lite — verified empirically: its
sentencepiece tokenizer maps every Latin word to `<unk>`
(`sp.encode("salaam")` → `[▁, <unk>]`), `speak()` on Latin input
returns 0.00 s (the normalizer drops non-Persian letters), and the
CLI refuses it. The romanised-phoneme passthrough in
`normalize_fa.py` belongs to the v2 sibling (`mehdi-hf/cilla`).
For Lite, pronunciation control = Persian-letter phonetic respelling
(as done for «کِلِینْ وُوِیْسْ» above). **Voice cloning is supported**:
any quiet 3–10 s clip ending at a pause via `--voice` /
`get_state_for_audio_prompt` (bundled voice1/voice2 prompts;
see the bundle's AI-GUIDE.md).

**Tiny-Ava alternative (same author, `mehdi-hf/tiny-ava`):** if you
need exact brand pronunciation, tiny-ava v2 (8.2M params, 34.4 MB
ONNX, CC BY 4.0) takes **native IPA phoneme tokens** — verified here
by feeding hand-built IPA `[k l iː n v ɔɪ s …]` to the Maya (EN)
voice: intelligible speech at ~18–22× RT on this container (upstream
34×/81×). Persian goes through its bundled G2P (`persian-g2p-tiny`),
where diacritics *do* steer vowels. Trade-off: **no voice cloning**
— fixed voices only (Parisa/Mana FA, Maya EN). For future promos:
tiny-ava (Mana) + IPA brand override is the recommended voice path;
samples from the verification run are in
`docs/promo-video/audio/tinyava-*.wav` (EN-IPA brand, FA-via-G2P,
FA-with-IPA-brand). Whisper-tiny ASR of the Persian samples is
garbled (tiny Persian ASR is weak) — judge those by ear.

**Offline bundle:** `cilla-lite-bundle.zip` (attached to the v1.3.0
release) packages the exact model weights, tokenizer, upstream code,
voice prompts and samples used here, plus install/usage/AI guides —
unzip it in any other project and it runs with no Hugging Face access
or downloads (`HF_HUB_OFFLINE=1` verified). See the bundle's own
`README.md` + `AI-GUIDE.md`.

## Instagram caption (ready to paste)

```
سر و صدای محیط کلافه‌ات کرده؟ 😤
مشتری‌های کافه، بوق ماشین‌ها، همهمه‌ی دفتر…
صدات بین این همه نویز گم نمی‌شه — حذفش می‌کنیم! 🎙️✨

📱 CleanVoice
با یک لمس، فقط صدای تو می‌مونه و بقیه‌ی دنیا حذف می‌شه.
🤖 هوش مصنوعی، روی خود گوشی تو
🔒 کاملاً آفلاین و خصوصی — بدون آپلود، بدون حساب
⚡ فایل‌های صوتی و ویدیویی رو به اشتراک بذار، تمیز تحویل بگیر
📉 نویز زمینه: از ‎−34‎ به ‎−92‎ دسی‌بل

دانلود رایگان از لینک بیو 👆
فقط ۹.۳ مگابایت | متن‌باز | اندروید ۸ به بالا

#هوش_مصنوعی #حذف_نویز #نویزگیری_صدا #صدای_تمیز #اپ_اندروید #اپلیکیشن #ضبط_صدا #پادکست #محتوا_ساز #تولید_محتوا #CleanVoice #NoiseRemoval #AIEnhance #AndroidApp #OfflineAI #VoiceCleaner
```

Posting tips: use the video as-is for Reels (9:16, captions burned into
the frames + sidecar SRT), set the cover frame to a mid-clean/editor
frame (scene 7 reads best as a thumbnail), first comment with the
direct download link, pin it. For Play Store, upload
`docs/promo/promo-*.jpg` as screenshots and this MP4's poster matrix
scenes as the promo video (YouTube unlisted link in the listing).

## Regenerate

```bash
# 1) Persian voiceover (Cilla-Lite primary; Edge-TTS fallback)
pip install "pocket-tts @ git+https://github.com/mallahyari/pocket-tts@main"
hf auth login   # gated model: request access on the model page first
CILLA_DIR=/path/to/cilla-lite-download HF_TOKEN=... python3 tools/tts_fa.py
# (without CILLA_DIR it uses edge-tts: pip install edge-tts)

# 2) Optional: replace docs/promo-video/audio/music.mp3 with your Suno
#    export and set PROMO_USE_SUPPLIED_MUSIC=1 in step 3.

# 3) Render stills + music mix + MP4 (needs ffmpeg, pillow, numpy,
#    arabic-reshaper, python-bidi, segno)
python3 tools/make_promo_video.py --keep-stills

# 4) Verify: contact sheets
ffmpeg -ss 2  -i docs/promo-video/cleanvoice-promo-fa.mp4 -frames:v 1 /tmp/f1.png
ffmpeg -ss 25 -i docs/promo-video/cleanvoice-promo-fa.mp4 -frames:v 1 /tmp/f2.png
ffmpeg -ss 45 -i docs/promo-video/cleanvoice-promo-fa.mp4 -frames:v 1 /tmp/f3.png
ffprobe -v error -show_entries format=duration -of csv=p=0 \
  docs/promo-video/cleanvoice-promo-fa.mp4
```

Raw captures behind the phone frames live in `docs/screenshots/raw-*.jpg`
(540px JPEGs; originals in `test-evidence/`). Capture recipe (with the
MangoHud overlay off) is in `docs/AI-REPRODUCE-GUIDE.md` §6.
