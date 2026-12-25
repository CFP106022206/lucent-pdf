#!/usr/bin/env python3
"""Renders the launcher icon: a frosted-glass PDF page on a dark tile, with a liquid-glass lens that
really refracts what is behind it (pixels are resampled through a lens profile, not faked).

Usage: python3 tools/make_icon.py            → writes app/src/main/res/mipmap-*/ic_launcher_fg.png
       python3 tools/make_icon.py --preview  → also writes build/icon-preview.png (squircle-masked)
"""
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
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
top = np.array([0.105, 0.125, 0.170])
bottom = np.array([0.040, 0.047, 0.068])
img = top * (1 - yy[..., None]) + bottom * yy[..., None]
# cool halo behind the page, like the soft light around the object in the reference
halo = np.exp(-(((xx - 0.47) / 0.30) ** 2 + ((yy - 0.47) / 0.34) ** 2))
img = over(img, (0.55, 0.65, 0.85), halo * 0.10)
# faint frosted tile rim where launchers usually cut the icon (soft, so any mask shape is fine)
tile = sd_round_rect(0.5, 0.5, 0.335, 0.335, 0.11)
img = over(img, (1, 1, 1), np.exp(-np.maximum(-tile, 0) / 0.018) * (tile < 0) * 0.07)

# ---------------------------------------------------------------- glass PDF page
cx, cy, hx, hy, rr = 0.455, 0.465, 0.150, 0.195, 0.030
left, right, topy = cx - hx, cx + hx, cy - hy
ear = 0.070
page = sd_round_rect(cx, cy, hx, hy, rr)
# dog-ear: cut the triangle above the diagonal (right-ear, top) → (right, top+ear)
diag = ((xx - (right - ear)) - (yy - topy)) / np.sqrt(2)  # >0 above the diagonal
page = np.maximum(page, diag)
cover = aa(page)

# shadow under the page
shadow = blur(aa(page + 0.0) * 1.0, W * 0.025)
shadow = np.roll(shadow, int(W * 0.018), axis=0)
img = over(img, (0, 0, 0), shadow * 0.45)

# frosted body: brighter towards the rim (light scattering in the glass), a touch brighter on top
inside = np.maximum(-page, 0)
body = 0.10 + 0.08 * (1 - (yy - topy) / (2 * hy)).clip(0, 1) + 0.22 * np.exp(-inside / 0.014)
img = over(img, (0.86, 0.89, 0.95), cover * body)
# folded corner
# the flap: triangle below the diagonal inside the ear box, lit from above
fold = aa(np.maximum(np.maximum(diag, (right - ear) - xx), yy - (topy + ear)))
flap_light = 0.30 + 0.25 * ((xx - (right - ear)) / ear).clip(0, 1)
img = over(img, (0, 0, 0), blur(fold, W * 0.006) * 0.25 * (1 - fold))  # flap casts a little shadow
img = over(img, (0.94, 0.96, 1.0), fold * flap_light)
flap_edge = np.exp(-np.abs(np.maximum((right - ear) - xx, yy - (topy + ear))) * W / 2.0) * (diag < 0) \
    * (xx > right - ear - 0.003) * (yy < topy + ear + 0.003)
img = over(img, (1, 1, 1), flap_edge * 0.35)
# crisp rim + glow
rim = np.exp(-np.abs(page) * W / 2.2)
img = over(img, (1, 1, 1), rim * 0.55)
img = over(img, (0.80, 0.86, 1.0), blur(rim, W * 0.006) * 0.35)
crease = np.exp(-np.abs(diag) * W / 2.0) * (xx > right - ear - 0.004) * (yy < topy + ear + 0.004)
img = over(img, (1, 1, 1), crease * 0.45)

# text lines (frosted bars) — they run under the lens so the refraction shows
for i, (y, w) in enumerate([(0.515, 0.215), (0.555, 0.215), (0.595, 0.215), (0.635, 0.150)]):
    bar = sd_round_rect(left + 0.045 + w / 2, y, w / 2, 0.0085, 0.0085)
    img = over(img, (0.93, 0.95, 1.0), aa(bar) * 0.30)

# glowing "PDF" mark (the accent colour, like the green logo in the reference)
mark = Image.new("L", (W, W), 0)
font = None
for path in ["/System/Library/Fonts/SFNSRounded.ttf", "/System/Library/Fonts/SFNS.ttf",
             "/System/Library/Fonts/Helvetica.ttc", "/Library/Fonts/Arial Bold.ttf"]:
    if os.path.exists(path):
        try:
            font = ImageFont.truetype(path, int(W * 0.068))
            try:
                font.set_variation_by_name("Bold")
            except Exception:
                pass
            break
        except Exception:
            font = None
d = ImageDraw.Draw(mark)
text = "PDF"
tb = d.textbbox((0, 0), text, font=font)
d.text((cx * W - (tb[2] - tb[0]) / 2 - tb[0], (cy - 0.105) * W - (tb[3] - tb[1]) / 2 - tb[1]), text, fill=255, font=font)
m = np.asarray(mark, np.float32) / 255
accent = np.array([1.0, 0.36, 0.33])
img = over(img, accent, blur(m, W * 0.012) * 0.55)
img = over(img, accent * 0.6 + 0.4, m * 0.95)

# ---------------------------------------------------------------- liquid-glass lens
lx, ly, R = 0.610, 0.628, 0.120
dx, dy = xx - lx, yy - ly
r = np.hypot(dx, dy) / R
inside_lens = r < 1.0
src = img.copy()

# soft shadow first (on the scene, outside the disc too)
disc = aa(np.hypot(dx, dy) - R)
lshadow = np.roll(blur(disc, W * 0.022), int(W * 0.016), axis=0)
img = over(img, (0, 0, 0), lshadow * 0.40 * (1 - disc))

# lens profile: flat-ish magnifier in the middle, strong bend in a narrow rim band (iOS-like)
def profile(rn, k):
    rim_band = smooth(0.68, 1.0, rn)
    return rn * (0.82 + 0.18 * rn ** 2) * (1 - 0.40 * k * rim_band ** 1.5)

out = np.empty_like(img)
H = W
for c, k in enumerate([1.025, 1.0, 0.975]):  # tiny dispersion: channels bend differently
    s = np.where(inside_lens, profile(r, k), r)
    scale = np.where(r > 1e-6, s / np.maximum(r, 1e-6), 1.0)
    sx = np.clip((lx + dx * scale) * W, 0, W - 1)
    sy = np.clip((ly + dy * scale) * H, 0, H - 1)
    ch = src[..., c]
    x0 = np.floor(sx).astype(int); y0 = np.floor(sy).astype(int)
    x1 = np.minimum(x0 + 1, W - 1); y1 = np.minimum(y0 + 1, H - 1)
    fx = sx - x0; fy = sy - y0
    out[..., c] = (ch[y0, x0] * (1 - fx) * (1 - fy) + ch[y0, x1] * fx * (1 - fy)
                   + ch[y1, x0] * (1 - fx) * fy + ch[y1, x1] * fx * fy)
out = blur(out, W * 0.0018)  # very light frost
out = out * 1.06 + 0.035     # glass lifts the light a little (vibrancy)
img = img * (1 - disc[..., None]) + out * disc[..., None]
img = over(img, (1, 1, 1), disc * 0.05)

# rim highlights on the top and bottom edges (light from above), sides stay dim
edge = np.exp(-np.abs(np.hypot(dx, dy) - R) * W / 2.6)
ny = np.where(r > 1e-6, dy / np.maximum(np.hypot(dx, dy), 1e-6), 0)
img = over(img, (1, 1, 1), edge * (0.18 + 0.62 * np.abs(ny) ** 2.2))
inner = np.exp(-np.maximum(R - np.hypot(dx, dy), 0) * W / 18) * disc
nx = np.where(r > 1e-6, dx / np.maximum(np.hypot(dx, dy), 1e-6), 0)
img = over(img, (1, 1, 1), inner * 0.16 * np.abs(ny) ** 1.5)       # glow along top/bottom rims
img = over(img, (0, 0, 0), inner * 0.14 * np.abs(nx) ** 2)         # thickness: sides a bit darker
spec = np.exp(-(((xx - (lx - 0.035)) / 0.030) ** 2 + ((yy - (ly - 0.080)) / 0.012) ** 2)) * disc
img = over(img, (1, 1, 1), spec * 0.22)                            # soft specular near the top

# ---------------------------------------------------------------- write
final = Image.fromarray((np.clip(img, 0, 1) * 255 + 0.5).astype(np.uint8), "RGB")
for name, size in DENSITIES.items():
    d = os.path.join(ROOT, "app/src/main/res", f"mipmap-{name}")
    os.makedirs(d, exist_ok=True)
    final.resize((size, size), Image.LANCZOS).save(os.path.join(d, "ic_launcher_fg.png"), optimize=True)

if "--preview" in sys.argv:
    os.makedirs(os.path.join(ROOT, "build"), exist_ok=True)
    pv = final.resize((432, 432), Image.LANCZOS)
    # crop to the visible 72dp and apply a squircle-ish mask like HyperOS
    vis = pv.crop((72, 72, 360, 360)).resize((576, 576), Image.LANCZOS)
    mask = Image.new("L", (576, 576), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 575, 575), radius=150, fill=255)
    bg = Image.new("RGB", (640, 640), (28, 28, 30))
    bg.paste(vis, (32, 32), mask)
    bg.save(os.path.join(ROOT, "build", "icon-preview.png"))
print("ok")
