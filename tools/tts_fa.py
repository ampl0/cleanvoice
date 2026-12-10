#!/usr/bin/env python3
"""Generate the Persian voiceover for the CleanVoice promo video.

Primary engine: Cilla-Lite (mehdi-hf/cilla-lite, PocketTTS fork) via the
model repo's own speak_fa.py — gated repo, needs $HF_TOKEN with access
granted, plus the fork installed:
    pip install "pocket-tts @ git+https://github.com/mallahyari/pocket-tts@main"
    # model code/prompts next to this repo (see docs/PROMO-FA.md), then:
    CILLA_DIR=/path/to/cilla-lite HF_TOKEN=... python3 tools/tts_fa.py

Fallback engine: Microsoft Edge TTS (fa-IR-DilaraNeural) via `edge-tts`
pip package — no token needed, slightly different voice.

Outputs (docs/promo-video/audio/):
  voiceover.wav / voiceover.mp3  full narration
  promo-fa.srt                   sentence subtitles (timings proportional
                                 to sentence length; exact for edge-tts)
License note: Cilla-Lite weights are CC BY-NC 4.0 (non-commercial use;
commercial plans via oncillaai.com). Keep that attribution if you ship
promo audio made with it, or switch to the Edge fallback.
"""
import os
import shutil
import subprocess
import sys
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
AUDIO = ROOT / "docs" / "promo-video" / "audio"
AUDIO.mkdir(parents=True, exist_ok=True)

# One sentence per scene of docs/promo-video (see PROMO-FA.md for timing).
# Fully vocalized (harakat incl. sukun) per director notes — helps human
# readers, the SRT, and fallback engines. Note: Cilla's normalize_fa.py
# strips diacritics before synthesis, so for Cilla the *letters* carry
# the pronunciation: the brand is spelled کلین وویس (کِلِینْ وُوِیْسْ).
SENTENCES = [
    "سَرَ وَ صِدایِ مُحیطْ کَلافِه‌اَتْ کَردهْ؟",
    "مُشتَری‌هایِ کافِهْ، بوقِ ماشینْ‌ها، هَمکارایِ پُرحَرفْ… صِداتْ تویِ هَر فایلی گُمْ می‌شِهْ.",
    "مُعَرِّفی می‌کُنَم: کِلِینْ وُوِیْسْ. یِهْ دُکْمِهْ می‌زَنی، هوشِ مَصنوعی فَقَطْ صِدایِ تو رُ نِگِه می‌دارهْ و بَقیِه‌یِ دُنیا رُ حَذفْ می‌کُنهْ.",
    "فایلِ صَوتْی یا ویدیوتْ رُ اِنتِخابْ کُنْ، یا هَمین‌جا ضَبطْ کُنْ. بَقیه‌شْ با کِلِینْ وُوِیْسْ!",
    "اینْ صِدایِ شُماستْ؛ غَرقْ دَر سَرُ صِدایِ مُحیطْ.",
    "دَر حالِ تَمیزکاری… سُرعَتْ و زَمانِ باقی‌موندهْ رُ هَم زِندِه می‌بینیْ.",
    "بَعدَشْ؟ فَقَطْ صِدایِ تو. نُوِیزِ زَمینِهْ اَز مَنفیِ سی‌وپَنجْ بِه مَنفیِ نَوَدْ و دُوْ دِسی‌بِلْ!",
    "کامِلاً آف‌لاینْ و خُصوصی؛ بِدونْ آپلودْ و بِدونْ حِسابِ کاربری. فایل‌هایِ طَولانی هَمْ بِدونْ هَنگْ تَمیزْ می‌شَنْ.",
    "هَمینْ حالا دانلودِشْ کُنْ؛ لینکشْ تویِ بیوئِهْ. کِلِینْ وُوِیْسْ: صِدایِ تو، واضحْ‌تَر اَز هَمیشِهْ.",
]


def wav_duration(path: Path) -> float:
    with wave.open(str(path), "rb") as w:
        return w.getnframes() / w.getframerate()


def write_srt(durations, total):
    weights = [len(s) for s in SENTENCES]
    scale = total / max(1e-9, sum(weights))
    lines = []
    t = 0.0
    for i, (sent, w) in enumerate(zip(SENTENCES, weights), 1):
        dur = durations[i - 1] if durations else w * scale
        def ts(x):
            ms = int(round(x * 1000))
            return f"{ms // 3600000:02d}:{(ms % 3600000) // 60000:02d}:{(ms % 60000) // 1000:02d},{ms % 1000:03d}"
        lines.append(f"{i}\n{ts(t)} --> {ts(t + dur)}\n{sent}\n")
        t += dur
    (AUDIO / "promo-fa.srt").write_text("\n".join(lines), encoding="utf-8")
    print("wrote", AUDIO / "promo-fa.srt")


def to_mp3(wav_path: Path, mp3_path: Path):
    if shutil.which("ffmpeg"):
        subprocess.run(["ffmpeg", "-y", "-v", "error", "-i", str(wav_path),
                        "-codec:a", "libmp3lame", "-q:a", "3", str(mp3_path)], check=True)
        print("wrote", mp3_path)


def via_cilla(out_wav: Path) -> bool:
    cilla = os.environ.get("CILLA_DIR")
    candidates = [Path(cilla)] if cilla else []
    candidates += [ROOT.parent / "cilla-lite", Path("/tmp/opencode/cilla-lite")]
    speak = next((c / "speak_fa.py" for c in candidates if (c / "speak_fa.py").is_file()), None)
    if speak is None or not os.environ.get("HF_TOKEN"):
        print("cilla-lite not available (set CILLA_DIR + HF_TOKEN); trying edge-tts…")
        return False
    text = " ".join(SENTENCES)
    env = dict(os.environ)
    print(f"generating voiceover with Cilla-Lite via {speak} …")
    result = subprocess.run(
        [sys.executable, str(speak), "--voice", "prompts/voice1.wav",
         "--text", text, "--out", str(out_wav)],
        cwd=str(speak.parent), env=env)
    if result.returncode != 0 or not out_wav.is_file():
        print("cilla-lite generation failed; falling back to edge-tts…")
        return False
    return True


def via_edge(out_wav: Path):
    try:
        import edge_tts  # noqa: F401
    except ImportError:
        print("edge-tts not installed either. Install one of:\n"
              "  pip install edge-tts\n"
              "  pip install \"pocket-tts @ git+https://github.com/mallahyari/pocket-tts@main\"  (+ gated access)\n"
              "then re-run.")
        raise SystemExit(1)
    import asyncio
    import edge_tts

    async def one(text, dest):
        communicate = edge_tts.Communicate(text, "fa-IR-DilaraNeural")
        await communicate.save(str(dest))

    parts = []
    durations = []
    for i, sent in enumerate(SENTENCES):
        part = AUDIO / f"voice-part-{i:02d}.mp3"
        asyncio.run(one(sent, part))
        parts.append(part)
        dur = float(subprocess.check_output(
            ["ffprobe", "-v", "error", "-show_entries", "format=duration",
             "-of", "csv=p=0", str(part)], text=True).strip())
        durations.append(dur)
    concat_list = AUDIO / "concat.txt"
    concat_list.write_text("".join(f"file '{p.resolve()}'\n" for p in parts), encoding="utf-8")
    subprocess.run(["ffmpeg", "-y", "-v", "error", "-f", "concat", "-safe", "0",
                    "-i", str(concat_list), "-ar", "24000", "-ac", "1", str(out_wav)], check=True)
    for p in parts:
        p.unlink(missing_ok=True)
    concat_list.unlink(missing_ok=True)
    return durations


def main():
    out_wav = AUDIO / "voiceover.wav"
    durations = None
    if not via_cilla(out_wav):
        durations = via_edge(out_wav)
    total = wav_duration(out_wav)
    print(f"voiceover: {total:.1f}s -> {out_wav}")
    to_mp3(out_wav, AUDIO / "voiceover.mp3")
    write_srt(durations, total)


if __name__ == "__main__":
    main()
