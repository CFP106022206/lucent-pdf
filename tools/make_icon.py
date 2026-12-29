#!/usr/bin/env python3
"""Renders the launcher icon: a see-through glass PDF page on a near-black tile (both as in Lucent
Browser's icon), with a liquid-glass capsule that really refracts what is behind it (pixels are
resampled through a lens profile, not faked).

Needs NumPy and Pillow. The "PDF" mark uses macOS's SF Rounded (Heavy); other systems fall back to
another bold font, so the result there differs a little from the committed icons.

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
# The same tile as Lucent Browser's icon (its tools/gen_icon.py): near-black like iOS 26's dark glass
# icons, #242426 at the upper left to #0D0D0F at the lower right across the visible 72dp (18..90 of
# 108), with a faint light at the upper left. No lit rim: the launcher draws its own.
c0 = np.array([0x24, 0x24, 0x26]) / 255
c1 = np.array([0x0D, 0x0D, 0x0F]) / 255
t = np.clip(((xx - 18 / 108) + (yy - 18 / 108)) / (2 * 72 / 108), 0, 1)
img = c0 * (1 - t[..., None]) + c1 * t[..., None]
glow = np.clip(1 - np.hypot(xx - 36 / 108, yy - 34 / 108) / (48 / 108), 0, 1)
img = over(img, (1, 1, 1), glow * (0x14 / 255))

# ---------------------------------------------------------------- glass PDF page
# Drawn as Lucent Browser's compass disc: flat, one even see-through tint (the tile shows through
# the middle), a thin lit edge (bright at the upper left, fainter at the lower right, dim along the
# other diagonal). No shadow under it.
cx, cy, hx, hy, rr = 0.500, 0.500, 0.175, 0.230, 0.036
left, right, topy = cx - hx, cx + hx, cy - hy
ear = 0.100
page = sd_round_rect(cx, cy, hx, hy, rr)
# dog-ear: cut the triangle above the diagonal (right-ear, top) → (right, top+ear)
diag = ((xx - (right - ear)) - (yy - topy)) / np.sqrt(2)  # >0 above the diagonal
page = smax(page, diag, 0.034)  # the paper rolls over here: round where the fold meets the edges
cover = aa(page)
# the flap: the corner folded over along the diagonal, its tip rounded down-left; the page body
# left over around it has filleted joins, so the outline is one continuous curve
quad = smax((right - ear) - xx, yy - (topy + ear), 0.050)          # flap quadrant, round tip
box = sd_round_rect(cx, cy, hx, hy, rr)
body_sd = smax(box, -quad, 0.040)                                   # page body, filleted joins
flap_sd = smax(page, -body_sd, 0.004)
fold = aa(flap_sd)


def lit(t):
    """The browser disc's edge light along the diagonal from the upper left (0) to the lower right (1)."""
    return np.interp(t, [0, 0.35, 0.65, 1], [0xF2, 0x40, 0x33, 0xB3]) / 255


img = over(img, (1, 1, 1), cover * (0x47 / 255))                   # the tint, as the disc's #47FFFFFF
# the flap is a second layer of the same glass: a little brighter, shaded where it rolls over
roll = smooth(0.0, 0.040, -diag)                                    # 0 at the fold → 1 towards the tip
fshadow = np.roll(np.roll(blur(fold, W * 0.007), int(W * 0.007), 0), -int(W * 0.006), 1)
img = over(img, (0, 0, 0), fshadow * 0.30 * (1 - fold) * cover)
img = over(img, (1, 1, 1), fold * (0.10 + 0.10 * roll))
img = over(img, (0, 0, 0), fold * (1 - roll) * 0.12)
# thin lit edges: the outline, and the fold's curve inside it (fainter)
t = np.clip(((xx - left) + (yy - topy)) / (2 * hx + 2 * hy), 0, 1)
img = over(img, (1, 1, 1), aa(np.abs(page) - 0.0048) * lit(t))
img = over(img, (1, 1, 1), aa(np.abs(body_sd) - 0.0036) * aa(page + 0.006) * lit(t) * 0.55)

# text lines (light bars, as the disc's ticks) — they run under the lens so the refraction shows
for i, (y, w) in enumerate([(cy + 0.056, 0.250), (cy + 0.106, 0.250), (cy + 0.156, 0.250), (cy + 0.206, 0.215)]):
    bar = sd_round_rect(left + 0.055 + w / 2, y, w / 2, 0.0100, 0.0100)
    img = over(img, (1, 1, 1), aa(bar) * 0.30)

# "PDF" in lavender, lit like the browser's needle: a thin sharp shadow down and right, and its
# colour spilling onto the glass under it, mostly on the shadow side, fading out within the page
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
        f.set_variation_by_name("Heavy")
    except Exception:
        pass
    return f


d = ImageDraw.Draw(mark)
text = "PDF"
font = pdf_font(W * 0.125)
tb = d.textbbox((0, 0), text, font=font)
if font is not None and tb[2] - tb[0] > W * 0.262:                 # keep a margin inside the page
    font = pdf_font(W * 0.125 * W * 0.262 / (tb[2] - tb[0]))
    tb = d.textbbox((0, 0), text, font=font)
d.text((cx * W - (tb[2] - tb[0]) / 2 - tb[0], (cy - 0.090) * W - (tb[3] - tb[1]) / 2 - tb[1]), text, fill=255, font=font)
m = np.asarray(mark, np.float32) / 255
accent = np.array([0.66, 0.56, 1.0])  # bright lavender
shift = lambda a, sx, sy: np.roll(np.roll(a, int(W * sy), 0), int(W * sx), 1)
glow = shift(blur(m, W * 0.036), 0.016, 0.023)
glow = glow / max(glow.max(), 1e-6)
img = over(img, accent, np.clip(glow * 0.55, 0, 1) * cover)
img = over(img, (0, 0, 0), shift(m, 0.0069, 0.0100) * 0.30)         # needle shadow: (0.75, 1.08) of 108
img = over(img, accent, m * 0.97)

# ---------------------------------------------------------------- liquid-glass lens
# A clear capsule over the lower right of the page, sticking out past its edge. Pixels are bent
# radially from the capsule's middle line, so the ends act like the old round lens and the long
# sides like a cylinder: nearly flat in the middle, a strong bend in a narrow band at the rim.
lx, ly, LW, LH = 0.573, 0.660, 0.190, 0.113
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
img = over(img, (0, 0, 0), lshadow * 0.40 * (1 - disc))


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
out = out * 1.02 + 0.008     # clear glass: no frost, barely any lift
img = img * (1 - disc[..., None]) + out * disc[..., None]
img = over(img, (1, 1, 1), disc * 0.012)

# rim highlights on the top and bottom edges (light from above), sides stay dim
edge = np.exp(-np.abs(dist - LH) * W / 2.6)
ny = np.where(dist > 1e-6, dy / np.maximum(dist, 1e-6), 0)
nx = np.where(dist > 1e-6, dx / np.maximum(dist, 1e-6), 0)
img = over(img, (1, 1, 1), edge * (0.18 + 0.62 * np.abs(ny) ** 2.2))
inner = np.exp(-np.maximum(LH - dist, 0) * W / 18) * disc
img = over(img, (1, 1, 1), inner * 0.16 * np.abs(ny) ** 1.5)       # glow along top/bottom rims
img = over(img, (0, 0, 0), inner * 0.10 * np.abs(nx) ** 2)         # thickness: ends a bit darker
spec = np.exp(-(((xx - (lx - 0.06)) / 0.070) ** 2 + ((yy - (ly - LH * 0.72)) / 0.012) ** 2)) * disc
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
    bg = Image.new("RGB", (640, 640), (0x80, 0x80, 0x88))
    bg.paste(vis, (32, 32), mask)
    bg.save(os.path.join(ROOT, "build", "icon-preview.png"))
print("ok")
