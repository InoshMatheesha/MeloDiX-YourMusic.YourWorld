"""site-images.py - Build the website's images in site/img from the README art in github/readme.

Run from the repo root:  python scripts/site-images.py   (needs Pillow)
Writes WebP at 640 / 1080 / 1800 px for each screenshot, the logo mark,
the favicon, the apple-touch icon and the 1200x630 social card (og.jpg).
"""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "github" / "readme"
OUT = ROOT / "site" / "img"
OUT.mkdir(parents=True, exist_ok=True)

SHOTS = {  # output name: source file
    "home": "HomePage.png",
    "now-playing": "MusicCover.png",
    "wrapped": "WrappedSection.png",
    "about": "About.png",
}
WIDTHS = (640, 1080, 1800)
RATIO = 1854 / 1192  # every screenshot is fitted to the same frame


def fit(im: Image.Image) -> Image.Image:
    """Crop to the shared aspect ratio, centred."""
    w, h = im.size
    if w / h > RATIO:
        nw = round(h * RATIO)
        x = (w - nw) // 2
        return im.crop((x, 0, x + nw, h))
    nh = round(w / RATIO)
    y = (h - nh) // 2
    return im.crop((0, y, w, y + nh))


def save(im: Image.Image, stem: str):
    # WebP only: for these flat UI screenshots it comes out smaller than AVIF.
    im.save(OUT / f"{stem}.webp", "WEBP", quality=80, method=6)


for name, file in SHOTS.items():
    im = fit(Image.open(SRC / file).convert("RGB"))
    for w in WIDTHS:
        r = im.resize((w, round(w / RATIO)), Image.LANCZOS)
        save(r, f"{name}-{w}")
    print("shot", name)

logo = Image.open(SRC / "logo.png").convert("RGBA")
for s in (96, 192):
    logo.resize((s, s), Image.LANCZOS).save(OUT / f"mark-{s}.webp", "WEBP", quality=90, method=6)
logo.resize((64, 64), Image.LANCZOS).save(OUT / "favicon.png", optimize=True)
apple = Image.new("RGB", (180, 180), (7, 9, 15))
apple.paste(logo.resize((180, 180), Image.LANCZOS), (0, 0), logo.resize((180, 180), Image.LANCZOS))
apple.save(OUT / "apple-touch-icon.png", optimize=True)

# Social card: the home screenshot, darkened and blurred, with the logo glowing on top.
W, H = 1200, 630
bg = fit(Image.open(SRC / "HomePage.png").convert("RGB"))
bg = bg.resize((W, round(W / RATIO)), Image.LANCZOS).crop((0, 60, W, 60 + H)).filter(ImageFilter.GaussianBlur(3))
shade = Image.new("RGB", (W, H), (7, 9, 15))
card = Image.blend(bg, shade, 0.62)
glow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
ImageDraw.Draw(glow).ellipse((W / 2 - 260, H / 2 - 260, W / 2 + 260, H / 2 + 260), fill=(47, 155, 255, 120))
card.paste(glow.filter(ImageFilter.GaussianBlur(90)), (0, 0), glow.filter(ImageFilter.GaussianBlur(90)))
m = logo.resize((300, 300), Image.LANCZOS)
card.paste(m, ((W - 300) // 2, (H - 300) // 2), m)
card.save(OUT / "og.jpg", "JPEG", quality=86, optimize=True)
print("done ->", OUT)
