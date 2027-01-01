#!/usr/bin/env python3
"""IMadeDis's built-in wallpaper: a dark walnut desk top, generated. GPL-3.0-or-later.
1920 x 1080 JPEG (the launcher crops to any screen). Horizontal grain from warped bands of
noise, slow colour drift along the boards, fine pores, a soft vignette. No stickers or marks.

Needs numpy and Pillow:  python3 tools/art/imadedis/make_wood.py OUT_FILE
"""
import sys

import numpy as np
from PIL import Image

W, H = 1920, 1080
rng = np.random.default_rng(7)


def smooth_noise(shape, scale_y, scale_x):
    """Value noise: a coarse random grid, bicubically enlarged."""
    gy, gx = max(2, int(shape[0] / scale_y) + 2), max(2, int(shape[1] / scale_x) + 2)
    g = rng.random((gy, gx)).astype(np.float32)
    img = Image.fromarray((g * 255).astype(np.uint8)).resize((int(gx * scale_x), int(gy * scale_y)), Image.BICUBIC)
    return np.asarray(img, np.float32)[:shape[0], :shape[1]] / 255.0


def fbm(scale_y, scale_x, octaves=4):
    out = np.zeros((H, W), np.float32); amp = 1.0; total = 0.0
    for _ in range(octaves):
        out += smooth_noise((H, W), scale_y, scale_x) * amp
        total += amp; amp *= 0.5; scale_y /= 2; scale_x /= 2
    return out / total


y = np.arange(H, dtype=np.float32)[:, None]
warp = fbm(220, 900) * 60 + fbm(40, 300, 3) * 8              # long, gently wandering grain
bands = np.sin((y + warp) * 0.11) * 0.5 + 0.5                # the growth lines
fine = np.sin((y + warp * 1.3) * 0.47 + fbm(10, 180, 2) * 6) * 0.5 + 0.5
streak = fbm(6, 400, 3)                                       # long thin streaks
tone = 0.45 * bands ** 3 + 0.25 * fine ** 2 + 0.35 * streak
drift = fbm(500, 1400, 2)                                     # slow colour change along the boards
pores = (rng.random((H, W)) < 0.012).astype(np.float32) * rng.random((H, W)).astype(np.float32)
pores = np.asarray(Image.fromarray((pores * 255).astype(np.uint8)).resize((W // 3, H)).resize((W, H)), np.float32) / 255

dark = np.array([34, 17, 11], np.float32); light = np.array([104, 56, 36], np.float32)
t = np.clip(0.18 + 0.62 * tone + 0.25 * (drift - 0.5) - 0.35 * pores, 0, 1)[..., None]
rgb = dark + (light - dark) * t
# faint gaps between boards, a soft sheen across the middle, and a vignette
for gy in (rng.uniform(0.18, 0.3) * H, rng.uniform(0.55, 0.7) * H):
    d = np.abs(np.arange(H) - gy)[:, None]
    rgb *= (1 - 0.35 * np.exp(-(d / 1.6) ** 2))[..., None]
yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
sheen = np.exp(-((yy - H * 0.42) / (H * 0.35)) ** 2) * 0.10
vig = 1 - 0.38 * (((xx - W / 2) / (W * 0.62)) ** 2 + ((yy - H / 2) / (H * 0.7)) ** 2)
rgb = rgb * (1 + sheen[..., None]) * np.clip(vig, 0.45, 1)[..., None]
Image.fromarray(np.clip(rgb, 0, 255).astype(np.uint8)).save(sys.argv[1] if len(sys.argv) > 1 else "wood-grain.jpg", quality=88)
print("wood-grain")
