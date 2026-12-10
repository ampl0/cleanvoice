#!/usr/bin/env python3
"""Render the CleanVoice Persian promo video (1080x1920, ~45 s).

Storyboard-driven pipeline (adapted from the cinecode method:
screenplay -> shots -> contact-sheet check -> mix -> render):
scene stills are drawn with PIL (Vazirmatn + arabic-reshaper/bidi for
correct Persian shaping), then ffmpeg applies per-scene Ken-Burns
zoompan, xfade transitions, and a voice-ducked music mix with loudnorm.

Inputs:
  docs/screenshots/raw-{home,editor-before,editor-cleaned}.jpg
  docs/promo-video/audio/voiceover.wav|mp3   (tools/tts_fa.py)
  docs/promo-video/fonts/Vazirmatn.ttf
Outputs:
  docs/promo-video/cleanvoice-promo-fa.mp4
  docs/promo-video/audio/music.mp3           (synthesized bed, replaceable
                                              with a Suno/AI track of the
                                              same length — see PROMO-FA.md)
Deps: pillow, numpy, arabic-reshaper, python-bidi, segno, ffmpeg/ffprobe.
"""
import argparse
import io
import os
import shutil
import subprocess
import sys
import wave
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

try:
    import arabic_reshaper
    from bidi.algorithm import get_display
except ImportError:
    arabic_reshaper = None
    get_display = None

try:
    from PIL import features as _pil_features
    _HAS_RAQM = bool(_pil_features.check("raqm"))
except Exception:
    _HAS_RAQM = False

ROOT = Path(__file__).resolve().parent.parent
RAW = ROOT / "docs" / "screenshots"
PROMO_DIR = ROOT / "docs" / "promo-video"
AUDIO_DIR = PROMO_DIR / "audio"
FONT_PATH = PROMO_DIR / "fonts" / "Vazirmatn.ttf"
W, H = 1080, 1920
WHITE = (255, 255, 255)
SOFT = (217, 237, 227)
MINT = (123, 227, 176)


def fa(text):
    # Pillow builds with libraqm shape Arabic natively — pre-transforming
    # then double-reverses the text (verified on contact sheets). Only
    # reshape+bidi when RAQM is unavailable.
    if _HAS_RAQM:
        return text
    if arabic_reshaper is None:
        sys.exit("pip install arabic-reshaper python-bidi segno numpy pillow")
    return get_display(arabic_reshaper.reshape(text))


def font(size, weight=400):
    f = ImageFont.truetype(str(FONT_PATH), size)
    try:
        f.set_variation_by_axes([weight])
    except Exception:
        pass
    return f


def gradient(w, h, top, bottom):
    strip = Image.new("RGB", (1, 256))
    for y in range(256):
        t = y / 255
        strip.putpixel((0, y), tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
    return strip.resize((w, h)).convert("RGBA")


def decorations(img, bars=True):
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    w, h = img.size
    d.ellipse([w - 260, -180, w + 180, 260], fill=(255, 255, 255, 16))
    d.ellipse([-220, h - 320, 120, h + 20], outline=(255, 255, 255, 42), width=6)
    d.ellipse([w - 140, h - 180, w + 60, h + 20], fill=(255, 255, 255, 12))
    if bars:
        for i in range(5):
            x = 90 + i * 46
            bh = 26 + (i * 23) % 58
            d.rounded_rectangle([x, 96 - bh, x + 18, 96], radius=8, fill=(255, 255, 255, 70))
    return Image.alpha_composite(img.convert("RGBA"), ov)


def draw_fa(draw, text, fnt, fill, x, y, align="right"):
    t = fa(text)
    tw = draw.textlength(t, font=fnt)
    if align == "center":
        x = x - tw / 2
    elif align == "right":
        x = x - tw
    draw.text((x + 3, y + 3), t, font=fnt, fill=(0, 0, 0, 110))
    draw.text((x, y), t, font=fnt, fill=fill)
    return y + fnt.size


def wrap_fa(draw, text, fnt, max_w):
    lines, cur = [], ""
    for word in text.split():
        trial = f"{cur} {word}".strip()
        if draw.textlength(fa(trial), font=fnt) <= max_w or not cur:
            cur = trial
        else:
            lines.append(cur)
            cur = word
    if cur:
        lines.append(cur)
    return lines


def pill_fa(img, cx, y, text, fnt, fill=(255, 255, 255, 38)):
    d = ImageDraw.Draw(img)
    t = fa(text)
    tw = d.textlength(t, font=fnt)
    pad_x, pad_y = 30, 13
    box = [cx - tw / 2 - pad_x, y, cx + tw / 2 + pad_x, y + 2 * pad_y + fnt.size]
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(ov).rounded_rectangle(box, radius=30, fill=fill)
    img.alpha_composite(ov)
    d = ImageDraw.Draw(img)
    d.text((cx - tw / 2, y + pad_y - 2), t, font=fnt, fill=WHITE)
    return box[3]


def pill_latin(img, cx, y, text, fnt):
    return pill_fa(img, cx, y, text, fnt)


def phone(img, shot_path, cx, top, w=640, radius=52):
    shot = Image.open(shot_path).convert("RGB")
    h = int(w * shot.height / shot.width)
    shot = shot.resize((w, h), Image.LANCZOS)
    x = int(cx - w / 2)
    sh = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle(
        [x + 18, top + 28, x + w + 18, top + h + 28], radius=radius, fill=(0, 0, 0, 120))
    img.alpha_composite(sh.filter(ImageFilter.GaussianBlur(24)))
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w, h], radius=radius, fill=255)
    img.paste(shot, (x, top), mask)
    ImageDraw.Draw(img).rounded_rectangle(
        [x, top, x + w, top + h], radius=radius, outline=(255, 255, 255, 235), width=8)
    return top + h


def logo_bars(draw, cx, baseline, unit=1.0, colors=None):
    heights = [62, 118, 86, 150, 108]
    colors = colors or [WHITE, WHITE, MINT, WHITE, MINT]
    total_w = sum(int(30 * unit) + int(22 * unit) for _ in heights) - int(22 * unit)
    x = cx - total_w / 2
    for bh, col in zip(heights, colors):
        bh = int(bh * unit)
        bw = int(30 * unit)
        draw.rounded_rectangle([x, baseline - bh, x + bw, baseline], radius=int(12 * unit), fill=col)
        x += bw + int(22 * unit)


def base(top=(4, 56, 40), bottom=(13, 122, 85), bars=True):
    return decorations(gradient(W, H, top, bottom), bars=bars)


def headline_block(img, kicker, lines, sub):
    y = pill_fa(img, W // 2, 104, kicker, font(31, 700))
    y += 42
    d = ImageDraw.Draw(img)
    for line in lines:
        draw_fa(d, line, font(80, 800), WHITE, W // 2, y, align="center")
        y += 98
    y += 12
    for line in wrap_fa(d, sub, font(38, 400), 860):
        draw_fa(d, line, font(38, 400), SOFT, W // 2, y, align="center")
        y += 54
    return y


# ---------------------------------------------------------------- scenes

def scene_hook():
    img = base(top=(30, 16, 14), bottom=(74, 30, 24), bars=False)
    d = ImageDraw.Draw(img)
    rng = np.random.default_rng(7)
    # chaotic noise bars
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    x = 56
    while x < W - 60:
        bh = int(rng.integers(90, 430))
        col = (232, 87, 46, 190) if rng.random() < 0.22 else (190, 205, 198, 115)
        od.rounded_rectangle([x, 1080 - bh, x + 24, 1080], radius=10, fill=col)
        x += 44
    img.alpha_composite(ov)
    d = ImageDraw.Draw(img)
    pill_fa(img, W // 2, 150, "صدای محیط!", font(32, 700), fill=(232, 87, 46, 210))
    d = ImageDraw.Draw(img)
    y = 300
    for line in ["سر و صدای محیط", "کلافه‌ات کرده؟"]:
        draw_fa(d, line, font(88, 800), WHITE, W // 2, y, align="center")
        y += 112
    draw_fa(d, "صدای اطرافت، کارت رو خراب می‌کنه", font(42, 400), SOFT, W // 2, y + 16, align="center")
    draw_fa(d, "مشتری‌های کافه… بوق ماشین‌ها… همهمه‌ی دفتر…", font(36, 400), SOFT, W // 2, 1690, align="center")
    return img


def _row_card(img, y, text):
    d = ImageDraw.Draw(img)
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    od.rounded_rectangle([90, y, 990, y + 190], radius=36, fill=(255, 255, 255, 18),
                         outline=(255, 255, 255, 60), width=3)
    img.alpha_composite(ov)
    d = ImageDraw.Draw(img)
    cx, cy, r = 905, y + 95, 36
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(220, 64, 46, 255))
    d.line([cx - 15, cy - 15, cx + 15, cy + 15], fill=WHITE, width=9)
    d.line([cx - 15, cy + 15, cx + 15, cy - 15], fill=WHITE, width=9)
    draw_fa(d, text, font(47, 700), WHITE, 845, y + 62, align="right")


def scene_pain():
    img = base()
    d = ImageDraw.Draw(img)
    y = pill_fa(img, W // 2, 130, "هر روز، همه جا", font(32, 700))
    y += 50
    draw_fa(d, "این صدا آشناست؟", font(84, 800), WHITE, W // 2, y, align="center")
    _row_card(img, 560, "همهمه‌ی مشتری‌های کافه")
    _row_card(img, 800, "بوق و ترافیک خیابان")
    _row_card(img, 1040, "همکارای پرحرف و تلفن‌های پشت سر")
    draw_fa(d, "و تو، وسط همه‌ی این‌ها، باید واضح شنیده بشی.", font(40, 400), SOFT, W // 2, 1400, align="center")
    return img


def scene_reveal():
    img = base(bars=False)
    d = ImageDraw.Draw(img)
    logo_bars(d, W // 2, 760, unit=1.5)
    d = ImageDraw.Draw(img)
    tw = d.textlength("CleanVoice", font=font(92, 800))
    d.text(((W - tw) / 2 + 3, 833), "CleanVoice", font=font(92, 800), fill=(0, 0, 0, 110))
    d.text(((W - tw) / 2, 830), "CleanVoice", font=font(92, 800), fill=WHITE)
    draw_fa(d, "با یک لمس، صدای تمیز", font(64, 800), WHITE, W // 2, 1000, align="center")
    draw_fa(d, "هوش مصنوعی — روی خود گوشی تو", font(42, 400), SOFT, W // 2, 1120, align="center")
    return img


def phone_scene(raw, kicker, headline, sub, footer, footer_latin=False):
    img = base()
    headline_block(img, kicker, headline, sub)
    bottom = phone(img, RAW / raw, W // 2, 600)
    if footer_latin:
        pill_latin(img, W // 2, bottom + 44, footer, font(30, 700))
    else:
        pill_fa(img, W // 2, bottom + 44, footer, font(30, 700), fill=(255, 255, 255, 30))
    return img


def scene_features():
    img = base()
    d = ImageDraw.Draw(img)
    y = pill_fa(img, W // 2, 130, "چرا کلین‌ویس؟", font(32, 700))
    y += 60
    draw_fa(d, "همه‌چیز، توی جیبت", font(80, 800), WHITE, W // 2, y, align="center")
    rows = [
        "کاملاً آفلاین و خصوصی — بدون آپلود",
        "اشتراک از هر اپی: صدا و ویدیو",
        "تمیزکاری پس‌زمینه + اعلان پایان کار",
        "فایل‌های طولانی، بدون هنگ و کرش",
    ]
    top = 560
    for i, text in enumerate(rows):
        _row_card(img, top + i * 250, text)
        # swap red X for a green check: overpaint circle
        d = ImageDraw.Draw(img)
        cx, cy = 905, top + i * 250 + 95
        d.ellipse([cx - 36, cy - 36, cx + 36, cy + 36], fill=(15, 157, 110, 255))
        d.line([cx - 17, cy, cx - 5, cy + 13, cx + 18, cy - 14], fill=WHITE, width=9, joint="curve")
    return img


def scene_cta():
    import segno
    img = base(bars=False)
    d = ImageDraw.Draw(img)
    logo_bars(d, W // 2, 430, unit=1.3)
    d = ImageDraw.Draw(img)
    tw = d.textlength("CleanVoice", font=font(80, 800))
    d.text(((W - tw) / 2, 470), "CleanVoice", font=font(80, 800), fill=WHITE)
    draw_fa(d, "همین حالا دانلودش کن", font(72, 800), WHITE, W // 2, 620, align="center")
    pill_fa(img, W // 2, 760, "رایگان · متن‌باز · فقط ۹.۳ مگابایت", font(34, 700), fill=(255, 255, 255, 30))
    # QR card
    buf = io.BytesIO()
    segno.make("https://github.com/ampl0/cleanvoice/releases/latest", error="m").save(
        buf, kind="png", scale=12, border=1, dark="#065F46")
    qr = Image.open(buf).convert("RGB")
    card_w, card_h, card_y = 420, 500, 980
    x0 = (W - card_w) // 2
    ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(ov).rounded_rectangle([x0, card_y, x0 + card_w, card_y + card_h], radius=36, fill=(255, 255, 255, 255))
    img.alpha_composite(ov)
    qw = 300
    qr = qr.resize((qw, qw), Image.NEAREST)
    img.paste(qr, ((W - qw) // 2, card_y + 34))
    d = ImageDraw.Draw(img)
    draw_fa(d, "اسکن کن", font(38, 700), (6, 95, 70), W // 2, card_y + 356, align="center")
    draw_fa(d, "github.com/ampl0/cleanvoice", font(30, 400), SOFT, W // 2, card_y + card_h + 36, align="center")
    return img


SCENES = [
    ("scene1-hook", scene_hook, 4.0),
    ("scene2-pain", scene_pain, 5.0),
    ("scene3-reveal", scene_reveal, 4.0),
    ("scene4-home", lambda: phone_scene("raw-home.jpg", "فقط چند ثانیه",
                                       ["فایل رو انتخاب کن.", "تمیزکاری شروع می‌شه."],
                                       "یا همین‌جا ضبط کن — صدا، ویدیو، هرچی.", "بدون حساب کاربری"), 6.0),
    ("scene5-before", lambda: phone_scene("raw-editor-before.jpg", "قبل از تمیزکاری",
                                          ["این صدای شماست؟"], "غرق در سر و صدای محیط.",
                                          "Noise floor  -34 dB", footer_latin=True), 5.0),
    ("scene6-cleaning", lambda: phone_scene("raw-editor-before.jpg", "در حال انجام",
                                            ["در حال تمیزکاری…"], "سرعت و زمان باقی‌مونده رو زنده می‌بینی",
                                            "79%  ·  1.1x RT  ·  ~12s left", footer_latin=True), 6.0),
    ("scene7-after", lambda: phone_scene("raw-editor-cleaned.jpg", "بعد از تمیزکاری",
                                         ["بعد؟ فقط صدای تو."], "با یه سوییچ، قبل و بعد رو مقایسه کن.",
                                         "Noise floor  -34 -> -92 dB", footer_latin=True), 6.0),
    ("scene8-features", scene_features, 5.0),
    ("scene9-cta", scene_cta, 4.5),
]


# ---------------------------------------------------------------- music

def synth_music(duration, out_path):
    """Deterministic uplifting bed: Am–F–C–G pads, soft kick/hats/bass,
    gentle pluck melody. Placeholder until a Suno/AI track replaces it
    (see docs/PROMO-FA.md)."""
    sr = 44100
    n = int(duration * sr)
    t = np.arange(n) / sr
    out = np.zeros((n, 2))
    chords = [  # (root, [freqs])
        (110.00, [220.00, 261.63, 329.63]),   # Am
        (87.31, [174.61, 220.00, 261.63]),    # F
        (98.00, [196.00, 261.63, 329.63]),    # C/G feel
        (110.00, [220.00, 329.63, 392.00]),   # Am color
    ]
    bar = 60 / 105 * 4  # 105 BPM, 4/4
    rng = np.random.default_rng(11)
    for start in np.arange(0, duration, bar * 2):
        ci = int(start // (bar * 2)) % len(chords)
        root, freqs = chords[ci]
        seg_len = int(min(bar * 2, duration - start) * sr)
        if seg_len <= 0:
            break
        tt = np.arange(seg_len) / sr
        env = np.minimum(1, tt / 0.6) * np.minimum(1, (seg_len / sr - tt) / 0.8 + 0.15)
        pad = sum(np.sin(2 * np.pi * f * tt + rng.random() * 0.02) for f in freqs) / len(freqs)
        pad += 0.5 * np.sin(2 * np.pi * root * tt)
        out[int(start * sr):int(start * sr) + seg_len] += (pad * env * 0.20)[:, None]
        # pluck melody on beats
        for beat in range(8):
            bt = start + beat * (bar / 4)
            if bt >= duration:
                break
            if rng.random() < 0.3:
                continue
            f = float(rng.choice(freqs)) * (2 if rng.random() < 0.35 else 1)
            idx = int(bt * sr)
            ln = int(0.5 * sr)
            if idx + ln > n:
                ln = n - idx
            tt2 = np.arange(ln) / sr
            note = (np.sin(2 * np.pi * f * tt2) + 0.35 * np.sin(4 * np.pi * f * tt2)) * np.exp(-tt2 * 6) * 0.13
            out[idx:idx + ln] += note[:, None]
    # kick on beats, hats offbeat, bass roots
    for bt in np.arange(0, duration, bar / 4):
        idx = int(bt * sr)
        ln = int(0.14 * sr)
        if idx + ln <= n:
            tt = np.arange(ln) / sr
            freq = 48 + 110 * np.exp(-tt * 30)
            kick = np.sin(2 * np.pi * np.cumsum(freq) / sr) * np.exp(-tt * 22) * 0.30
            out[idx:idx + ln] += kick[:, None]
        root = chords[int(bt // (bar * 2)) % len(chords)][0]
        ln2 = int(0.5 * sr)
        if idx + ln2 <= n:
            tt = np.arange(ln2) / sr
            bass = np.sin(2 * np.pi * root * tt) * np.exp(-tt * 3) * 0.16
            out[idx:idx + ln2] += bass[:, None]
        hat_idx = int((bt + bar / 8) * sr)
        ln3 = int(0.05 * sr)
        if hat_idx + ln3 <= n:
            noise = rng.standard_normal(ln3)
            hat = np.diff(np.concatenate([[0], noise])) * np.exp(-np.arange(ln3) / sr * 90) * 0.05
            out[hat_idx:hat_idx + ln3] += hat[:, None]
    fade_in = int(1.0 * sr)
    fade_out = int(2.0 * sr)
    out[:fade_in] *= np.linspace(0, 1, fade_in)[:, None]
    out[-fade_out:] *= np.linspace(1, 0, fade_out)[:, None]
    peak = np.max(np.abs(out)) or 1
    out *= 0.55 / peak
    pcm = (np.clip(out, -1, 1) * 32767).astype(np.int16)
    with wave.open(str(out_path), "wb") as wf:
        wf.setnchannels(2)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        wf.writeframes(pcm.tobytes())
    return out_path


# ---------------------------------------------------------------- render

def probe_duration(path):
    if str(path).endswith(".wav"):
        with wave.open(str(path), "rb") as w:
            return w.getnframes() / w.getframerate()
    out = subprocess.check_output(
        ["ffprobe", "-v", "error", "-show_entries", "format=duration",
         "-of", "csv=p=0", str(path)], text=True)
    return float(out.strip())


def run(cmd):
    print("+", " ".join(cmd[:8]), "…")
    subprocess.run(cmd, check=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--voice", default=str(AUDIO_DIR / "voiceover.wav"))
    ap.add_argument("--out", default=str(PROMO_DIR / "cleanvoice-promo-fa.mp4"))
    ap.add_argument("--keep-stills", action="store_true")
    args = ap.parse_args()

    voice = Path(args.voice)
    if not voice.is_file():
        voice_mp3 = AUDIO_DIR / "voiceover.mp3"
        if voice_mp3.is_file():
            voice = voice_mp3
        else:
            sys.exit(f"voiceover not found ({args.voice}); run tools/tts_fa.py first")
    voice_dur = probe_duration(voice)
    total = voice_dur + 2.5
    fade = 0.6
    n = len(SCENES)
    weights = [w for _, _, w in SCENES]
    seg_total = total + fade * (n - 1)
    durs = [w / sum(weights) * seg_total for w in weights]
    print(f"voice {voice_dur:.1f}s, target total {total:.1f}s, segments:", [round(d, 1) for d in durs])

    work = Path("/tmp") / "cleanvoice-promo-work"
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    stills = work / "stills"
    stills.mkdir()

    seg_files = []
    for i, ((name, render, _), dur) in enumerate(zip(SCENES, durs)):
        still = stills / f"{name}.png"
        render().convert("RGB").save(still)
        frames = max(1, int(round(dur * 30)))
        zoom_in = (i % 2 == 0)
        zexpr = (f"1+0.10*on/{frames}" if zoom_in
                 else f"max(1.10-0.10*on/{frames},1.0)")
        seg = work / f"seg{i:02d}.mp4"
        vf = (f"scale=2160:3840:flags=lanczos,"
              f"zoompan=z='{zexpr}':x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':d={frames}:s=1080x1920:fps=30")
        if i == 0:
            vf += ",fade=t=in:st=0:d=0.4"
        if i == n - 1:
            vf += f",fade=t=out:st={dur - 0.6:.2f}:d=0.6"
        vf += ",format=yuv420p"
        run(["ffmpeg", "-y", "-v", "error", "-loop", "1", "-i", str(still),
             "-vf", vf, "-t", f"{dur:.3f}", "-c:v", "libx264",
             "-preset", "veryfast", "-crf", "20", str(seg)])
        seg_files.append(seg)

    # xfade chain
    inputs = []
    for seg in seg_files:
        inputs += ["-i", str(seg)]
    fc = []
    offset = 0.0
    cur = "0"
    for i in range(n - 1):
        offset += durs[i] - fade if i == 0 else durs[i] - fade
        # offset of transition i (between seg i and i+1) on the accumulated timeline:
        offset = sum(durs[:i + 1]) - fade * (i + 1)
        nxt = f"v{i + 1}" if i < n - 2 else "vout"
        fc.append(f"[{cur}][{i + 1}]xfade=transition=fade:duration={fade}:offset={offset:.3f}[{nxt}]")
        cur = nxt
    filter_complex = ";".join(fc)

    # music bed (synthesized; replace audio/music.mp3 with a Suno track of
    # the same length to re-render with real music — see PROMO-FA.md)
    supplied_music = AUDIO_DIR / "music.mp3"
    if supplied_music.is_file() and os.environ.get("PROMO_USE_SUPPLIED_MUSIC") == "1":
        music_path = supplied_music
    else:
        music_path = synth_music(total, work / "music-bed.wav")
        run(["ffmpeg", "-y", "-v", "error", "-i", str(music_path),
             "-codec:a", "libmp3lame", "-q:a", "3", str(AUDIO_DIR / "music.mp3")])

    v_in = n
    a_voice = n + 1
    audio_fc = (
        f"[{v_in}:a]aresample=44100,apad,atrim=0:{total:.3f},asplit=2[voiceMix][voiceSC];"
        f"[{a_voice}:a]aresample=44100,atrim=0:{total:.3f}[music];"
        f"[music][voiceSC]sidechaincompress=threshold=0.02:ratio=8:attack=80:release=300:makeup=1[duck];"
        f"[voiceMix][duck]amix=inputs=2:duration=first:weights=1 0.9:normalize=0,"
        f"loudnorm=I=-16:TP=-1.5:LRA=11,afade=t=out:st={total - 1.5:.3f}:d=1.5[aout]"
    )
    full_fc = filter_complex + ";" + audio_fc
    out_path = Path(args.out)
    run(["ffmpeg", "-y", "-v", "error"] + inputs +
        ["-i", str(voice), "-stream_loop", "-1", "-i", str(music_path),
         "-filter_complex", full_fc,
         "-map", "[vout]", "-map", "[aout]",
         "-c:v", "libx264", "-preset", "veryfast", "-crf", "22",
         "-pix_fmt", "yuv420p", "-r", "30",
         "-c:a", "aac", "-b:a", "160k",
         "-t", f"{total:.3f}", "-movflags", "+faststart", str(out_path)])
    print("wrote", out_path, f"({out_path.stat().st_size // 1024} KB)")
    if args.keep_stills:
        dest = PROMO_DIR / "stills"
        shutil.copytree(stills, dest, dirs_exist_ok=True)
        print("stills copied to", dest)


if __name__ == "__main__":
    main()
