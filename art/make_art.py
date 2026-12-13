"""Erzeugt App-Icon, TV-Banner und Logo-Teile für MyTube aus art/logo_data.py.

Aufruf: python3 art/make_art.py [schrift]   (das Argument wird nur aus Kompatibilität angenommen)
"""
import base64
import io
import os
import sys

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import logo_data  # noqa: E402

ROOT = os.path.join(HERE, "..", "app", "src", "main", "res")
BG = (15, 15, 15, 255)


def load():
    import hashlib
    check = hashlib.sha256((logo_data.BUTTON + logo_data.WORD_MASK).encode()).hexdigest()[:16]
    if check != logo_data.CHECK:
        raise SystemExit("art/logo_data.py ist beschädigt (Prüfsumme stimmt nicht)")
    button = Image.open(io.BytesIO(base64.b64decode(logo_data.BUTTON))).convert("RGBA")
    mask = Image.open(io.BytesIO(base64.b64decode(logo_data.WORD_MASK))).convert("L")
    word = Image.new("RGBA", mask.size, (255, 255, 255, 0))
    word.putalpha(mask)
    return button, word


def fit(img, h):
    return img.resize((max(1, round(img.width * h / img.height)), h), Image.LANCZOS)


def icon(button, path, size):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    m = Image.new("L", (size * 4, size * 4), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, size * 4 - 1, size * 4 - 1], radius=size * 4 * 0.22, fill=255)
    img.paste(Image.new("RGBA", (size, size), BG), (0, 0), m.resize((size, size), Image.LANCZOS))
    b = button.resize((int(size * 0.72), int(size * 0.72 * button.height / button.width)), Image.LANCZOS)
    img.alpha_composite(b, ((size - b.width) // 2, (size - b.height) // 2))
    img.save(path)


def logo(button, word, h, gap_ratio=0.12):
    b = fit(button, h)
    w = fit(word, h)
    gap = int(h * gap_ratio)
    out = Image.new("RGBA", (b.width + gap + w.width, h), (0, 0, 0, 0))
    out.alpha_composite(b, (0, 0))
    out.alpha_composite(w, (b.width + gap, 0))
    return out


def banner(button, word, path):
    img = Image.new("RGBA", (320, 180), BG)
    lg = logo(button, word, 52)
    if lg.width > 280:
        lg = fit(lg, int(52 * 280 / lg.width))
    img.alpha_composite(lg, ((320 - lg.width) // 2, (180 - lg.height) // 2))
    img.save(path)


if __name__ == "__main__":
    for d in ("mipmap-xhdpi", "drawable-xhdpi"):
        os.makedirs(os.path.join(ROOT, d), exist_ok=True)
    button, word = load()
    icon(button, os.path.join(ROOT, "mipmap-xhdpi", "ic_launcher.png"), 96)
    banner(button, word, os.path.join(ROOT, "drawable-xhdpi", "banner.png"))
    button.save(os.path.join(ROOT, "drawable-xhdpi", "logo_button.png"))
    word.save(os.path.join(ROOT, "drawable-xhdpi", "logo_word.png"))
    print("Bilder erstellt")
