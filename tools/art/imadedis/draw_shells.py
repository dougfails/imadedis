#!/usr/bin/env python3
"""IMadeDis's own neutral cart and disc shells: Game Boy, Game Boy Color, Game Boy Advance and a
disc. GPL-3.0-or-later. Drawn with the shell framework of Fragile's draw_carts.py (copied in
../fragile/, GPL-3.0-or-later, by fragilesilver): each shell is a height field lit from the top
left, with moulded-plastic speckle, so these sit with Fragile's NES, SNES and DS shells.

Same canvas sizes and label boxes as the shells they replace (art/Shells.kt), so nothing else
changes. No maker's marks or console names anywhere.

    python3 tools/art/imadedis/draw_shells.py OUT_DIR
"""
import math
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "fragile"))
from draw_carts import LABEL, Shell  # noqa: E402  (GPL, Fragile)
from draw_carts import nds as fragile_nds  # noqa: E402  (GPL, Fragile)


def arrow(s, mid, y0, y1, half, depth):
    """A pressed-in arrow pointing down, at mid-width."""
    tri = [(mid - half, y0), (mid + half, y0), (mid, y1)]

    def inside(x, y):
        (ax, ay), (bx, by), (cx, cy) = tri
        d1 = (x - bx) * (ay - by) - (ax - bx) * (y - by)
        d2 = (x - cx) * (by - cy) - (bx - cx) * (y - cy)
        d3 = (x - ax) * (cy - ay) - (cx - ax) * (y - ay)
        return not ((d1 < 0 or d2 < 0 or d3 < 0) and (d1 > 0 or d2 > 0 or d3 > 0))

    s.height_where(inside, (mid - half - 2, y0 - 1, mid + half + 2, y1 + 1), depth)


def label_well(s, x, y, w, h, r=5, depth=-2.0):
    """The recess the label sits in, and the flat grey label box in it."""
    s.height(x - 3, y - 3, x + w + 3, y + h + 3, depth, r=r + 2)
    s.paint(x, y, x + w, y + h, LABEL, r=r)


def gb():
    """An original Game Boy style cart, face on (312x337): a plain rectangle with a small step
    out of the top right corner, grip ribs at both ends of the top edge, a blank raised plate
    across the top where the maker's name would be, the label well, and an arrow below it."""
    W, H = 312, 337
    s = Shell(W, H, seed=21, face=0.0)
    s.outline(0, 0, W, H, radii=(4, 4, 5, 5))
    s.cut(W - 22, 0, W, 9)                       # the step in the top right corner
    s.outline(W - 24, 9, W, 40, radii=(0, 3, 0, 0))
    for x0, x1 in ((6, 42), (W - 46, W - 8)):     # grip ribs either side of the plate
        for k in range(7):
            y = 18 + k * 6.2
            s.height(x0, y, x1, y + 2.2, -1.6)
    # the blank plate: raised, rounded ends, a soft groove round it
    px0, py0, px1, py1 = 52, 14, W - 56, 74
    s.height(px0 - 3, py0 - 3, px1 + 3, py1 + 3, -1.4, r=30)
    s.height(px0, py0, px1, py1, 1.2, r=28)
    label_well(s, 44, 95, 223, 199)
    arrow(s, W / 2, 304, 326, 17, -2.4)
    return s, (44, 95, 223, 199)


def gbc():
    """A Game Boy Color style cart (312x337): like the Game Boy one but with a raised band
    along the top with a curved front, short vertical grip lines at the top corners, and a
    smaller arrow."""
    W, H = 312, 337
    s = Shell(W, H, seed=22, face=0.0)
    s.outline(0, 6, W, H, radii=(6, 6, 5, 5))
    s.outline(8, 0, W - 8, 12, radii=(6, 6, 0, 0))  # the top lip, a little narrower
    # the raised band, its lower edge bowed down at the middle
    def band(x, y):
        bow = 6.0 * math.sin(math.pi * min(1.0, max(0.0, (x - 30) / (W - 60))))
        return 30 <= x < W - 30 and 22 <= y < 84 + bow
    s.height_where(band, (28, 20, W - 28, 92), 2.0)
    def band_edge(x, y):
        bow = 6.0 * math.sin(math.pi * min(1.0, max(0.0, (x - 30) / (W - 60))))
        return 30 <= x < W - 30 and 84 + bow - 2 <= y < 84 + bow + 1.5
    s.height_where(band_edge, (28, 80, W - 28, 94), 0.6)
    for x0 in (8, W - 18):                          # grip lines at the top corners
        for k in range(3):
            x = x0 + k * 4
            s.height(x, 34, x + 1.6, 66, -1.4)
    label_well(s, 45, 110, 223, 199)
    arrow(s, W / 2, 316, 328, 9, -2.0)
    return s, (45, 110, 223, 199)


def gba():
    """A Game Boy Advance style cart (360x212): wide, rounded, a curved raised ridge across the
    top, a small notch in each side near the top, the label well and a small arrow in the chin."""
    W, H = 360, 212
    s = Shell(W, H, seed=23, face=0.0)
    s.outline(0, 0, W, H, radii=(10, 10, 8, 8))
    for x0, x1 in ((0, 7), (W - 7, W)):             # side notches near the top
        s.cut(x0, 14, x1, 30)
    # the ridge: a raised arc across the top, highest in the middle
    def ridge(x, y):
        t = (x - 24) / (W - 48)
        if not 0 <= t <= 1:
            return False
        top = 8 + 10 * (1 - math.sin(math.pi * t))
        return top <= y < 40
    s.height_where(ridge, (22, 6, W - 22, 42), 1.6)
    s.height(24, 40, W - 24, 43, -0.8)              # a crease under it
    label_well(s, 48, 50, 264, 136, r=6)
    arrow(s, W / 2, 194, 205, 11, -1.8)
    return s, (48, 50, 264, 136)


def n64():
    """A Nintendo 64 style cart, face on (360x232, the real cart's 116 x 75 mm): angled
    shoulders into a slightly narrower top, a big label well, a blank raised band below it where
    the console's name would be, and grip ribs across the bottom. Also short grip grooves on
    each side. No marks."""
    W, H = 360, 232
    s = Shell(W, H, seed=25, face=0.0)

    def body(x, y):
        if not (0 <= y < H):
            return False
        sh = 22.0                                           # the shoulders: a 45-degree cut
        inset = max(0.0, sh - y) if y < sh else 0.0
        if not (inset <= x < W - inset):
            return False
        for cx, cy, r, left in ((sh + 6, 6, 6, True), (W - sh - 6, 6, 6, False)):
            if y < cy and (x < cx if left else x > cx) and (x - cx) ** 2 + (y - cy) ** 2 > r * r and abs(x - cx) < r:
                return False
        for cx in (10.0, W - 10.0):                         # rounded bottom corners
            if y > H - 10 and abs(x - cx) < 10 and (x < cx if cx < W / 2 else x > cx) and (x - cx) ** 2 + (y - (H - 10)) ** 2 > 100:
                return False
        return True

    for i, cov in s.cover(body, (0, 0, W, H)):
        s.mask[i] = max(s.mask[i], cov)
    s.height(0, 0, W, 6, 0.8)                              # a lip along the top edge
    label_well(s, 48, 18, 264, 140, r=6)
    s.height(84, 168, W - 84, 186, 1.0, r=9)               # the blank band
    for k in range(6):                                      # grip ribs across the bottom
        y = 196 + k * 5.4
        s.height(26, y, W - 26, y + 2.2, -1.5)
    for x0 in (10, W - 22):                                 # side grip grooves
        for k in range(3):
            x = x0 + k * 4.5
            s.height(x, 60, x + 1.8, 120, -1.4)
    return s, (48, 18, 264, 140)


def n3ds():
    """A 3DS-style game card (312x318): Fragile's DS card (draw_carts.nds, same label well and
    arrow) with the small tab on the right edge near the top that keeps a 3DS card out of a DS.
    No marks."""
    ds, label, _ = fragile_nds()
    W, H = 312, ds.h
    s = Shell(W, H, seed=26, face=ds.face, deepest=ds.deepest)
    for y in range(H):                                       # the DS card at the left
        for x in range(ds.w):
            i, j = y * W + x, y * ds.w + x
            s.z[i], s.mask[i], s.flat[i] = ds.z[j], ds.mask[j], ds.flat[j]
    tab = Shell.rrect_inside(ds.w - 6, 28, W, 70, (0, 5, 5, 0))  # the tab, joined into the card's edge
    for i, cov in s.cover(tab, (ds.w - 6, 28, W, 70)):
        if s.mask[i] < cov:
            s.mask[i] = max(s.mask[i], cov)
            s.z[i] = ds.face
    s.height(ds.w + 1, 32, W - 2, 66, ds.face - 0.6, r=3)     # a slight step down onto the tab
    return s, label


def vita():
    """A handheld game card in the PS Vita's shape (240x320, about 22 x 30 mm): a small dark card
    with the top right corner cut at 45 degrees, a raised band along the top, a label covering most
    of the face, and grip lines at the bottom. No marks."""
    W, H = 240, 320
    s = Shell(W, H, seed=27, face=0.0)
    cut = 30.0

    def body(x, y):
        if not (0 <= x < W and 0 <= y < H):
            return False
        if x > W - cut and y < cut and (x - (W - cut)) + (cut - y) > cut:   # the cut corner
            return False
        for cx, cy, r in ((7, 7, 7), (7, H - 7, 7), (W - 7, H - 7, 7)):      # rounded corners
            if abs(x - cx) < r and abs(y - cy) < r and (x < cx if cx < W / 2 else x > cx) and (y < cy if cy < H / 2 else y > cy) and (x - cx) ** 2 + (y - cy) ** 2 > r * r:
                return False
        return True

    for i, cov in s.cover(body, (0, 0, W, H)):
        s.mask[i] = max(s.mask[i], cov)
    s.height(10, 8, W - 40, 26, 1.0, r=6)                       # the raised band along the top
    label_well(s, 16, 38, 208, 236, r=5)
    for k in range(5):                                           # grip lines at the bottom
        y = 288 + k * 5.0
        s.height(44, y, W - 44, y + 2.0, -1.4)
    return s, (16, 38, 208, 236)


def switch():
    """A small game card in the Switch's shape (240x320, about 21 x 31 mm): dark, well-rounded
    corners, the small notch in the left edge near the top, a label over most of the face and a
    plain strip below it. No marks."""
    W, H = 240, 320
    s = Shell(W, H, seed=28, face=0.0)
    s.outline(0, 0, W, H, radii=(14, 14, 14, 14))
    s.cut(0, 42, 7, 66)                                         # the notch in the left edge
    s.height(0, 0, W, 5, 0.6)                                   # a lip along the top
    label_well(s, 18, 18, 204, 236, r=8)
    s.height(60, 278, W - 60, 300, 0.8, r=8)                     # the blank strip below the label
    return s, (18, 18, 204, 236)


def disc():
    """A plain disc (337x337): the printed face (where the label goes), the clear stacking ring
    and hub with fine moulded rings, and the centre hole."""
    S = 337
    c = S / 2.0
    R = c - 1.0
    s = Shell(S, S, seed=24, face=0.0)
    s.rng = _Smooth(s.rng, 0.22)  # pressed polycarbonate: far less speckle than moulded plastic

    def circle(r):
        return lambda x, y: (x - c) ** 2 + (y - c) ** 2 <= r * r

    def ring(r0, r1):
        return lambda x, y: r0 * r0 <= (x - c) ** 2 + (y - c) ** 2 < r1 * r1

    box = (0, 0, S, S)
    for i, cov in s.cover(circle(R), box):
        s.mask[i] = max(s.mask[i], cov)
    hub = R * 22.5 / 60                              # where the printed face begins
    s.height_where(ring(R - 2.0, R + 1), box, -0.8)  # a rolled outer edge
    s.height_where(ring(hub - 3.0, hub), box, -1.0)  # step down to the clear ring
    s.height_where(ring(R * 0.16, hub - 3.0), box, -0.6)
    for k, rr in enumerate((0.20, 0.235, 0.27, 0.30, 0.33)):  # moulded rings on the hub
        s.height_where(ring(R * rr, R * rr + 1.4), box, -1.2 if k % 2 else 0.2)
    s.paint_where(ring(R * 0.16, hub - 3.0), (c - hub, c - hub, c + hub, c + hub), (150, 154, 160))
    s.cut_where(circle(R * 0.125), (c - R * 0.13, c - R * 0.13, c + R * 0.13, c + R * 0.13))
    return s, None


class _Smooth:
    """Wraps a Random so the framework's plastic speckle comes out fainter."""
    def __init__(self, rng, k):
        self.rng, self.k = rng, k

    def gauss(self, mu, sigma):
        return self.rng.gauss(mu, sigma) * self.k


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    for name, draw in (("gb", gb), ("gbc", gbc), ("gba", gba), ("n64", n64), ("disc", disc), ("n3ds", n3ds), ("vita", vita), ("switch", switch)):
        s, label = draw()
        s.png(os.path.join(out, f"{name}_neutral.png"))
        print(f"{name}: {s.w}x{s.h} label {label}")


if __name__ == "__main__":
    main()
