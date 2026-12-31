#!/usr/bin/env python3
"""Renders the launcher icon: a see-through glass PDF page on a near-black tile (the tile as in
Lumili Browser's icon), with a violet liquid-glass capsule that really refracts what is behind it (pixels are
resampled through a lens profile, not faked).

Needs NumPy and Pillow. The "PDF" mark uses macOS's SF Rounded (Heavy); other systems fall back to
another bold font, so the result there differs a little from the committed icons.

Usage: python3 tools/make_icon.py            → writes app/src/main/res/mipmap-*/ic_launcher_fg.png
       python3 tools/make_icon.py --variant=light → the light icon (ic_launcher_light_fg.png): a
           lavender tile under frosted white glass, picked in Settings
       python3 tools/make_icon.py --preview  → also writes build/icon-preview-<variant>.png
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VAR = next((a.split("=")[1] for a in sys.argv if a.startswith("--variant=")), "dark")
# the glass paper: its tint and how much, the glow and the bright line round it, the folded flap, the text bars
PAPERS = {
    # cool silver-white frosted glass (it was a warm cream, which went khaki on the black tile)
    "dark": dict(tint=(0.94, 0.95, 0.99), a=0.46, glow=(0.92, 0.94, 1.0), core=(0.96, 0.97, 1.0), flap=(0.90, 0.91, 0.96), bars=(0.78, 0.79, 0.86)),
    "light": dict(tint=(1.0, 1.0, 1.0), a=0.62, glow=(0.55, 0.52, 0.62), core=(1.0, 1.0, 1.0), flap=(0.93, 0.90, 0.99), bars=(0.62, 0.60, 0.70)),
}
P = PAPERS[VAR]
W = 1728  # render size (4× xxxhdpi), downsampled at the end
DENSITIES = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

yy, xx = np.mgrid[0:W, 0:W].astype(np.float32) / W  # normalised coords, 0..1


def smooth(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def aa(d, px=1.2):
    """Coverage from a signed distance (negative inside)."""
    return np.clip(0.5 - d * W / px, 0, 1)


def sd_round_rect(cx, cy, hx, hy, r):
    qx = np.abs(xx - cx) - (hx - r)
    qy = np.abs(yy - cy) - (hy - r)
    outside = np.hypot(np.maximum(qx, 0), np.maximum(qy, 0))
    inside = np.minimum(np.maximum(qx, qy), 0)
    return outside + inside - r


def smax(a, b, k):
    """Smooth maximum (rounded intersection of two distance fields)."""
    h = np.clip(0.5 + 0.5 * (b - a) / k, 0, 1)
    return a * (1 - h) + b * h + k * h * (1 - h)


def over(dst, rgb, alpha):
    """Alpha-composite a colour (or image) with per-pixel alpha onto dst (H,W,3)."""
    a = alpha[..., None]
    return dst * (1 - a) + np.asarray(rgb, np.float32) * a


_FY = np.fft.fftfreq(W)[:, None]
_FX = np.fft.fftfreq(W)[None, :]


def blur(arr, sigma):
    """Gaussian blur (sigma in px) of an (H,W) or (H,W,3) array, via FFT."""
    if arr.ndim == 3:
        return np.stack([blur(arr[..., c], sigma) for c in range(arr.shape[2])], -1)
    g = np.exp(-2 * (np.pi ** 2) * (sigma ** 2) * (_FX ** 2 + _FY ** 2))
    return np.real(np.fft.ifft2(np.fft.fft2(arr) * g)).astype(np.float32)


# ---------------------------------------------------------------- background
# The same tile as Lumili Browser's icon (its tools/gen_icon.py): near-black like iOS 26's dark glass
# icons, #242426 at the upper left to #0D0D0F at the lower right across the visible 72dp (18..90 of
# 108), with a faint light at the upper left. No lit rim: the launcher draws its own.
if VAR == "light":
    # a soft grey lavender round #BBB5DF (the user's #AFA4F0 at 55% saturation), a little lighter
    # at the upper left
    c0 = np.array([0xC7, 0xC2, 0xE4]) / 255
    c1 = np.array([0xB3, 0xAC, 0xDB]) / 255
else:
    c0 = np.array([0x24, 0x24, 0x26]) / 255
    c1 = np.array([0x0D, 0x0D, 0x0F]) / 255
t = np.clip(((xx - 18 / 108) + (yy - 18 / 108)) / (2 * 72 / 108), 0, 1)
img = c0 * (1 - t[..., None]) + c1 * t[..., None]
glow = np.clip(1 - np.hypot(xx - 36 / 108, yy - 34 / 108) / (48 / 108), 0, 1)
img = over(img, (1, 1, 1), glow * (0x14 / 255))
# ---------------------------------------------------------------- glass PDF page
# See-through glass paper: a faint tint in the middle (the tile shows through), a crisp bright
# edge with a soft glow round it; the folded corner is a brighter, nearly solid flap, and the page
# body's edge runs round it (the curve from the top edge, round the flap, into the right edge).
# PS: how big the page is (the "PDF" mark keeps its size)
PS = float(next((a.split("=")[1] for a in sys.argv if a.startswith("--page=")), "1.10"))
cx, cy, hx, hy, rr = 0.500, 0.500, 0.175 * PS, 0.230 * PS, 0.036 * PS
left, right, topy = cx - hx, cx + hx, cy - hy
ear = 0.100 * PS
page = sd_round_rect(cx, cy, hx, hy, rr)
# dog-ear: cut the triangle above the diagonal (right-ear, top) → (right, top+ear)
diag = ((xx - (right - ear)) - (yy - topy)) / np.sqrt(2)  # >0 above the diagonal
page = smax(page, diag, 0.034 * PS)  # the paper rolls over here: round where the fold meets the edges
cover = aa(page)
# the flap: the corner folded over along the diagonal, its tip rounded down-left; the page body
# left over around it has filleted joins, so its outline is one continuous curve
quad = smax((right - ear) - xx, yy - (topy + ear), 0.050 * PS)          # flap quadrant, round tip
box = sd_round_rect(cx, cy, hx, hy, rr)
body_sd = smax(box, -quad, 0.040 * PS)                                   # page body, filleted joins
body = aa(body_sd) * cover
flap_sd = smax(page, -body_sd, 0.004)
fold = aa(flap_sd)

if VAR == "light":
    # frosted white glass on a light tile: a soft shadow below, a milky middle, a grey-lit edge
    psh = np.roll(blur(cover, W * 0.020), int(W * 0.014), 0)
    img = over(img, (0.20, 0.18, 0.30), psh * 0.22 * (1 - cover))
    img = over(img, (1, 1, 1), body * 0.62)
else:
    img = over(img, P["tint"], body * P["a"])                                  # the see-through middle, a little milky
# crisp edge + glow, all the way round the body (including its curve round the flap)
rim = aa(np.abs(body_sd) - 0.0068) * aa(page + 0.004)
if VAR == "light":
    img = over(img, (0.55, 0.52, 0.62), blur(rim, W * 0.006) * 0.25)
    img = over(img, (1, 1, 1), rim * 0.95)
else:
    img = over(img, P["glow"], blur(rim, W * 0.008) * 0.70)
    img = over(img, P["core"], rim * 0.90)

# the flap: light cream paper, shaded darker where it rolls over at the fold
fshadow = np.roll(np.roll(blur(fold, W * 0.007), int(W * 0.007), 0), -int(W * 0.006), 1)
img = over(img, (0, 0, 0), fshadow * 0.35 * (1 - fold) * cover)
roll = smooth(0.0, 0.040, -diag)                                    # 0 at the fold → 1 towards the tip
img = over(img, np.array(P["flap"]) * (0.72 + 0.28 * roll[..., None]), fold * 0.92)
img = over(img, (1, 1, 1), np.exp(-np.abs(diag + 0.004) * W / 3.0) * fold * 0.18)  # soft sheen on the roll
img = over(img, (1, 1, 1), aa(np.abs(flap_sd) - 0.0025) * cover * 0.35)            # its own thin edge

# text lines (grey bars) — they run under the lens so the refraction shows
for i, (y, w) in enumerate([(cy + 0.056 * PS, 0.250 * PS), (cy + 0.106 * PS, 0.250 * PS), (cy + 0.156 * PS, 0.250 * PS), (cy + 0.206 * PS, 0.215 * PS)]):
    bar = sd_round_rect(left + 0.055 * PS + w / 2, y, w / 2, 0.0100, 0.0100)
    img = over(img, P["bars"], aa(bar) * 0.55)

# "PDF" in bright lavender (Bold, a little over half the page wide), lit like Lumili Browser's needle: a thin
# sharp shadow down and right, and its colour spilling onto the glass round it, mostly on the
# shadow side, fading out within the page
mark = Image.new("L", (W, W), 0)
font_path = None
for path in ["/System/Library/Fonts/SFNSRounded.ttf", "/System/Library/Fonts/SFNS.ttf",
             "/System/Library/Fonts/Helvetica.ttc", "/Library/Fonts/Arial Bold.ttf",
             # elsewhere: the committed icons were made on macOS with SF Rounded, so these differ a little
             "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "C:/Windows/Fonts/arialbd.ttf"]:
    if os.path.exists(path):
        font_path = path
        break


def pdf_font(size):
    if font_path is None:
        return None
    f = ImageFont.truetype(font_path, int(size))
    try:
        f.set_variation_by_name("Bold")
    except Exception:
        pass
    return f


d = ImageDraw.Draw(mark)
text = "PDF"
TEXT_W = 0.190                                                      # ≈ 0.54 of the page's width
font = pdf_font(W * 0.090)
tb = d.textbbox((0, 0), text, font=font)
if font is not None:
    font = pdf_font(W * 0.090 * W * TEXT_W / (tb[2] - tb[0]))
    tb = d.textbbox((0, 0), text, font=font)
d.text((cx * W - (tb[2] - tb[0]) / 2 - tb[0], (cy - 0.060 * PS) * W - (tb[3] - tb[1]) / 2 - tb[1]), text, fill=255, font=font)
m = np.asarray(mark, np.float32) / 255
accent = np.array({"dark": [0.78, 0.70, 1.0], "light": [0.45, 0.30, 0.98]}[VAR])
spill = np.array({"dark": [0.56, 0.40, 1.0], "light": [0.62, 0.50, 1.0]}[VAR])   # the colour it casts: deeper, so the letters stay the brightest
shift = lambda a, sx, sy: np.roll(np.roll(a, int(W * sy), 0), int(W * sx), 1)
halo = blur(m, W * 0.012)
halo = halo / max(halo.max(), 1e-6)
glow = shift(blur(m, W * 0.048), 0.014, 0.022)
glow = glow / max(glow.max(), 1e-6)
# (on the light icon much less: there it read as a stain on the white glass)
img = over(img, spill, np.clip(glow * 0.85 + halo * 0.15, 0, 1) * cover * (0.35 if VAR == "light" else 1.0))
img = over(img, (0, 0, 0), shift(m, 0.0050, 0.0072) * (0.18 if VAR == "light" else 0.30))         # needle shadow, scaled to the strokes
img = over(img, accent, m * 0.97)

# ---------------------------------------------------------------- liquid-glass lens
# A violet-tinted glass capsule over the lower right of the page, sticking out past its edge.
# Pixels are bent radially from the capsule's middle line, so the ends act like a round lens and the
# long sides like a cylinder: nearly flat in the middle, a strong bend in a narrow band at the rim.
# (LW = LH gives a round lens.)
LY = float(next((a.split("=")[1] for a in sys.argv if a.startswith("--lens-y=")), "0.140"))  # lens middle below the centre, × PS
lx, ly, LW, LH = 0.5 + 0.073 * PS, 0.5 + LY * PS, 0.190, 0.113
qx = np.clip(xx, lx - (LW - LH), lx + (LW - LH))
qy = np.full_like(yy, ly)
dx, dy = xx - qx, yy - qy
dist = np.hypot(dx, dy)
r = dist / LH
inside_lens = r < 1.0
src = img.copy()

# soft shadow first (on the scene, outside the capsule too)
disc = aa(dist - LH)
lshadow = np.roll(blur(disc, W * 0.022), int(W * 0.016), axis=0)
img = over(img, (0.10, 0.05, 0.25) if VAR == "light" else (0, 0, 0), lshadow * (0.28 if VAR == "light" else 0.40) * (1 - disc))


def profile(rn, k):
    rim_band = smooth(0.68, 1.0, rn)
    return rn * (0.92 + 0.08 * rn ** 2) * (1 - 0.40 * k * rim_band ** 1.5)


out = np.empty_like(img)
H = W
for c, k in enumerate([1.025, 1.0, 0.975]):  # tiny dispersion: channels bend differently
    sr = np.where(inside_lens, profile(r, k), r)
    scale = np.where(r > 1e-6, sr / np.maximum(r, 1e-6), 1.0)
    sx = np.clip((qx + dx * scale) * W, 0, W - 1)
    sy = np.clip((qy + dy * scale) * H, 0, H - 1)
    ch = src[..., c]
    x0 = np.floor(sx).astype(int); y0 = np.floor(sy).astype(int)
    x1 = np.minimum(x0 + 1, W - 1); y1 = np.minimum(y0 + 1, H - 1)
    fx = sx - x0; fy = sy - y0
    out[..., c] = (ch[y0, x0] * (1 - fx) * (1 - fy) + ch[y0, x1] * fx * (1 - fy)
                   + ch[y1, x0] * (1 - fx) * fy + ch[y1, x1] * fx * fy)
# violet glass: what is behind takes the glass's colour (filtered, not covered), plus a faint lift
tint = np.array({"dark": [0.50, 0.36, 0.98], "light": [0.58, 0.42, 1.0]}[VAR])
if VAR == "light":
    out = out * (0.50 + 0.50 * tint) + tint * 0.06
else:
    out = out * (0.52 + 0.48 * tint) + tint * 0.10
img = img * (1 - disc[..., None]) + out * disc[..., None]

# rim highlights on the top and bottom edges (light from above), sides stay dim
edge = np.exp(-np.abs(dist - LH) * W / 2.6)
ny = np.where(dist > 1e-6, dy / np.maximum(dist, 1e-6), 0)
nx = np.where(dist > 1e-6, dx / np.maximum(dist, 1e-6), 0)
rim_c = 0.55 + 0.45 * tint                                        # the lit rim is pale violet
img = over(img, rim_c, edge * (0.18 + 0.62 * np.abs(ny) ** 2.2))
inner = np.exp(-np.maximum(LH - dist, 0) * W / 18) * disc
img = over(img, rim_c, inner * 0.16 * np.abs(ny) ** 1.5)          # glow along top/bottom rims
img = over(img, (0, 0, 0), inner * 0.10 * np.abs(nx) ** 2)         # thickness: ends a bit darker
spec = np.exp(-(((xx - (lx - 0.06)) / 0.070) ** 2 + ((yy - (ly - LH * 0.72)) / 0.012) ** 2)) * disc
img = over(img, (1, 1, 1), spec * 0.22)                            # soft specular near the top

# ---------------------------------------------------------------- write
NAME = {"dark": "ic_launcher_fg.png", "light": "ic_launcher_light_fg.png"}[VAR]
final = Image.fromarray((np.clip(img, 0, 1) * 255 + 0.5).astype(np.uint8), "RGB")
for name, size in DENSITIES.items():
    d = os.path.join(ROOT, "app/src/main/res", f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    final.resize((size, size), Image.LANCZOS).save(os.path.join(d, NAME), optimize=True)

if "--preview" in sys.argv:
    os.makedirs(os.path.join(ROOT, "build"), exist_ok=True)
    pv = final.resize((432, 432), Image.LANCZOS)
    # crop to the visible 72dp and apply a squircle-ish mask like HyperOS
    vis = pv.crop((72, 72, 360, 360)).resize((576, 576), Image.LANCZOS)
    mask = Image.new("L", (576, 576), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 575, 575), radius=150, fill=255)
    bg = Image.new("RGB", (640, 640), (0x80, 0x80, 0x88))
    bg.paste(vis, (32, 32), mask)
    bg.save(os.path.join(ROOT, "build", f"icon-preview-{VAR}.png"))
print("ok")
