#!/usr/bin/env python3
"""IMadeDis app icons: the wordmark (Open Sans Bold, as the boot logo and the loading screen) in
#F6F4EF on #120E0C.

  python3 tools/art/imadedis/make_icons.py      (from the project folder; needs Pillow)

Writes the Android adaptive icon's foreground and monochrome layers (mipmap-*dpi, 108 dp canvas,
wordmark inside the 66 dp safe zone; the background is the colour @color/loading_background) and
the desktop icon desktop/imadedis.png (256 px, rounded square)."""
from PIL import Image, ImageDraw, ImageFont

FONT = "app/src/main/assets/theme/label.ttf"
INK = (0xF6, 0xF4, 0xEF, 255)
BG = (0x12, 0x0E, 0x0C, 255)
WORD = "IMadeDis"


def wordmark(size, width_share):
    """A transparent square with the wordmark centred, width_share of the side wide (4x supersampled)."""
    s = size * 4
    im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    px = 100
    f = ImageFont.truetype(FONT, px)
    w = d.textlength(WORD, font=f)
    f = ImageFont.truetype(FONT, int(px * s * width_share / w))
    l, t, r, b = d.textbbox((0, 0), WORD, font=f)
    d.text(((s - (r - l)) / 2 - l, (s - (b - t)) / 2 - t), WORD, font=f, fill=INK)
    return im.resize((size, size), Image.LANCZOS)


# Android: 108 dp layers; the launcher masks them to a circle / squircle of about 72 dp, 66 dp always shows.
for name, scale in [("mdpi", 1), ("hdpi", 1.5), ("xhdpi", 2), ("xxhdpi", 3), ("xxxhdpi", 4)]:
    side = int(108 * scale)
    fg = wordmark(side, 58 / 108)
    import os
    os.makedirs(f"app/src/main/res/mipmap-{name}", exist_ok=True)
    fg.save(f"app/src/main/res/mipmap-{name}/ic_launcher_foreground.png", optimize=True)

# Desktop: rounded dark square with the wordmark
s = 256 * 4
im = Image.new("RGBA", (s, s), (0, 0, 0, 0))
ImageDraw.Draw(im).rounded_rectangle((0, 0, s - 1, s - 1), radius=int(s * 0.18), fill=BG)
im = im.resize((256, 256), Image.LANCZOS)
im.alpha_composite(wordmark(256, 0.82))
im.save("desktop/imadedis.png", optimize=True)
print("icons written")
