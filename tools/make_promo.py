#!/usr/bin/env python3
"""Generate Play-Store-style promo screenshots for CleanVoice.

Inputs : docs/screenshots/raw-{home,editor-cleaned,editor-before}.jpg
         (720px-wide captures; regenerate with the AI-REPRODUCE-GUIDE flow)
Outputs: docs/promo/promo-{1-home,2-before-after,3-private-offline}.jpg
         (1080x1920 JPEG, Play listing size) and docs/social-preview.jpg
         (1280x640, GitHub social preview size).

Design: deep-green gradient, headline + subcopy, app screenshot in a
rounded phone frame with soft shadow — the layout top-listed apps use,
so the first listing screenshot sells the benefit, not the UI chrome.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
RAW = ROOT / "docs" / "screenshots"
OUT = ROOT / "docs" / "promo"
OUT.mkdir(parents=True, exist_ok=True)

FONT_BOLD = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
FONT_REG = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
WHITE = (255, 255, 255)
SOFT = (217, 237, 227)


def font(size, bold=False):
    return ImageFont.truetype(FONT_BOLD if bold else FONT_REG, size)


def gradient(w, h, top, bottom):
    strip = Image.new("RGB", (1, 256))
    for y in range(256):
        t = y / 255
        strip.putpixel((0, y), tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3)))
    return strip.resize((w, h))


def wrap(draw, text, fnt, max_w):
    words, lines, cur = text.split(), [], ""
    for word in words:
        trial = f"{cur} {word}".strip()
        if draw.textlength(trial, font=fnt) <= max_w or not cur:
            cur = trial
        else:
            lines.append(cur)
            cur = word
    if cur:
        lines.append(cur)
    return lines


def centered(draw, y, text, fnt, fill, width, shadow=True):
    tw = draw.textlength(text, font=fnt)
    x = (width - tw) / 2
    if shadow:
        draw.text((x + 3, y + 3), text, font=fnt, fill=(0, 0, 0, 110))
    draw.text((x, y), text, font=fnt, fill=fill)
    return y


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


def pill(draw, cx, y, text, fnt, fill=(255, 255, 255, 38), txt=WHITE):
    tw = draw.textlength(text, font=fnt)
    pad_x, pad_y = 30, 13
    box = [cx - tw / 2 - pad_x, y, cx + tw / 2 + pad_x, y + 2 * pad_y + fnt.size]
    ov = Image.new("RGBA", draw._image.size, (0, 0, 0, 0))
    od = ImageDraw.Draw(ov)
    od.rounded_rectangle(box, radius=30, fill=fill)
    draw._image.alpha_composite(ov)
    draw.text((cx - tw / 2, y + pad_y - 2), text, font=fnt, fill=txt)
    return box[3]


def phone(img, shot_path, cx, top, w=640, radius=52):
    shot = Image.open(shot_path).convert("RGB")
    h = int(w * shot.height / shot.width)
    shot = shot.resize((w, h), Image.LANCZOS)
    x = int(cx - w / 2)
    # shadow
    sh = Image.new("RGBA", img.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(sh)
    sd.rounded_rectangle([x + 18, top + 28, x + w + 18, top + h + 28], radius=radius, fill=(0, 0, 0, 120))
    sh = sh.filter(ImageFilter.GaussianBlur(24))
    img.alpha_composite(sh)
    # screenshot with rounded corners
    mask = Image.new("L", (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, w, h], radius=radius, fill=255)
    img.paste(shot, (x, top), mask)
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([x, top, x + w, top + h], radius=radius, outline=(255, 255, 255, 235), width=8)
    return top + h


def promo(filename, raw_name, kicker, headline, sub, footer):
    img = gradient(1080, 1920, (4, 56, 40), (13, 122, 85)).convert("RGBA")
    img = decorations(img)
    d = ImageDraw.Draw(img)
    y = pill(d, 540, 104, kicker, font(30, bold=True))
    y += 42
    for line in headline:
        centered(d, y, line, font(78, bold=True), WHITE, 1080)
        y += 96
    y += 14
    for line in wrap(d, sub, font(37), 860):
        centered(d, y, line, font(37), SOFT, 1080)
        y += 52
    bottom = phone(img, RAW / raw_name, 540, 600)
    pill(d, 540, bottom + 44, footer, font(29, bold=True), fill=(255, 255, 255, 30))
    out = OUT / filename
    # Repo/web size budget: every promo <=60 KB (720x1280 JPEG q60 is still
    # comfortably above Play's 320px minimum and legible at README sizes).
    img.convert("RGB").resize((720, 1280), Image.LANCZOS).save(
        out, quality=60, optimize=True, progressive=True)
    print(out, out.stat().st_size // 1024, "KB")


def social_preview():
    w, h = 1280, 640
    img = gradient(w, h, (4, 56, 40), (13, 122, 85)).convert("RGBA")
    img = decorations(img, bars=False)
    d = ImageDraw.Draw(img)
    for i, bh in enumerate([26, 52, 38, 66, 44]):
        x = 70 + i * 34
        d.rounded_rectangle([x, 118 - bh, x + 16, 118], radius=7, fill=(255, 255, 255, 230))
    d.text((300, 72), "CleanVoice", font=font(54, bold=True), fill=WHITE)
    y = 168
    for line in ["Clean up any", "recording."]:
        d.text((70, y), line, font=font(72, bold=True), fill=WHITE)
        y += 88
    for line in wrap(d, "AI noise removal — offline, private, one tap.", font(33), 620):
        d.text((70, y), line, font=font(33), fill=SOFT)
        y += 46
    x = 70
    for label in ["Offline AI", "9.3 MB", "No uploads"]:
        f = font(28, bold=True)
        tw = d.textlength(label, font=f)
        ov = Image.new("RGBA", img.size, (0, 0, 0, 0))
        ImageDraw.Draw(ov).rounded_rectangle([x, y + 16, x + tw + 48, y + 16 + 56], radius=28, fill=(255, 255, 255, 42))
        img.alpha_composite(ov)
        d = ImageDraw.Draw(img)
        d.text((x + 24, y + 28), label, font=f, fill=WHITE)
        x += tw + 48 + 18
    phone(img, RAW / "raw-editor-cleaned.jpg", 1050, 36, w=330, radius=36)
    out = ROOT / "docs" / "social-preview.jpg"
    img.convert("RGB").resize((960, 480), Image.LANCZOS).save(
        out, quality=62, optimize=True, progressive=True)
    print(out, out.stat().st_size // 1024, "KB")


promo("promo-1-home.jpg", "raw-home.jpg",
      "OFFLINE AI DENOISER",
      ["Remove background", "noise in one tap"],
      "Background voices, traffic and horns — cleaned entirely on your phone.",
      "CleanVoice  ·  Android 8+  ·  9.3 MB")
promo("promo-2-before-after.jpg", "raw-editor-cleaned.jpg",
      "BEFORE  →  AFTER",
      ["Tap Clean.", "Hear the difference."],
      "Waveform compare, instant A/B switching and real noise measurements.",
      "Noise floor  −34 dB  →  −92 dB")
promo("promo-3-private-offline.jpg", "raw-editor-before.jpg",
      "100% PRIVATE",
      ["No uploads.", "No account. Ever."],
      "No cloud and no Internet permission. The AI runs only on your device.",
      "Your audio never leaves your phone")
social_preview()
