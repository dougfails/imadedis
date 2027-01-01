#!/usr/bin/env python3
"""IMadeDis's own cart boards (the opened backs) for the Game Boy Advance, Game Boy / Color and
DS carts, and the N64 cart, 3DS card and Vita-style card (drawn from reference photos of real carts,
2026-12-11). GPL-3.0-or-later. Drawn with the canvas helpers of Fragile's draw_pcbs.py (copied in
../fragile/, GPL-3.0-or-later, by fragilesilver), in its palette, so they sit with Fragile's NES,
SNES and disc boards.

Same sizes as the boards they replace, with the ROM chip where the launcher prints the game's
title (ArtCache.board) and the play-time sticker's spot (ShelfLook.stickerSpot, 76 x 26) left
clear. No text, logos or project names.

    python3 tools/art/imadedis/draw_boards.py OUT_DIR
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "fragile"))
from draw_pcbs import (CAP_BLUE, CAP_TAN, GOLD, PCB_BASE, SILK, SOLDER,  # noqa: E402  (GPL, Fragile)
                       Canvas)


def silk_box(c, x0, y0, x1, y1, a=0.55):
    """A silkscreen outline round a part."""
    for (ax, ay, bx, by) in ((x0, y0, x1, y0), (x1, y0, x1, y1), (x1, y1, x0, y1), (x0, y1, x0, y0)):
        c.line(ax, ay, bx, by, 1.0, SILK, a)


def smd(c, x, y, w=8, h=4, colour=CAP_TAN):
    """A small surface-mount part with its two solder ends."""
    c.fill_rrect(x, y, x + w, y + h, 0.8, colour)
    c.fill_rrect(x - 1.2, y, x + 1.2, y + h, 0.4, SOLDER)
    c.fill_rrect(x + w - 1.2, y, x + w + 1.2, y + h, 0.4, SOLDER)


def gba():
    """board.png, 360 x 212: the board inside a Game Boy Advance cart. ROM chip at
    (61, 48, 71, 90) for the title; sticker spot (224, 56) clear."""
    W, H = 360, 212
    c = Canvas(W, H, seed=301)
    bx0, by0, bx1, by1 = 22, 10, 338, 192
    c.fill_rrect(bx0, by0, bx1, by1, 6, PCB_BASE)
    c.pcb_grain_traces(bx0, by0, bx1, by1, n_traces=30)
    # the notch at the top middle and the two screw slots
    for cx, cy, r in ((180, by0 - 4, 15), (bx0 + 12, by0 + 40, 6), (bx1 - 12, by0 + 40, 6)):
        _erase_circle(c, cx, cy, r)
    silk_box(c, 56, 43, 137, 143)
    c.chip_dip(61, 48, 132, 138, pins_h=True, pin_pitch=6.0)  # ROM: the title goes here
    silk_box(c, 152, 52, 206, 98, 0.4)
    c.chip_qfp(158, 58, 200, 92)                              # save chip
    for k, (x, y) in enumerate(((160, 112), (176, 112), (192, 112), (232, 108), (250, 108), (268, 108))):
        smd(c, x, y, colour=CAP_TAN if k % 2 else (40, 40, 44))
    c.fill_circle(300, 120, 6.5, CAP_BLUE)
    c.fill_circle(300, 120, 4.0, (70, 118, 198))
    c.edge_fingers(48, 312, 158, by1 - 1, 32)
    return c


def gb():
    """gb_board_empty.png, 312 x 337: the board of a Game Boy / Color cart. The launcher cuts it
    to the shell's outline, so it covers the whole canvas. No ROM marking; sticker spot (28, 14)
    clear."""
    W, H = 312, 337
    c = Canvas(W, H, seed=302)
    c.fill_rrect(4, 4, W - 4, H - 2, 6, PCB_BASE)
    c.pcb_grain_traces(4, 4, W - 4, H - 2, n_traces=40)
    _erase_circle(c, W / 2, 168, 9)                           # the screw hole
    silk_box(c, 38, 196, 136, 290, 0.5)
    c.chip_dip(44, 202, 130, 284, pins_h=True, pin_pitch=6.5)  # ROM
    silk_box(c, 176, 196, 274, 290, 0.5)
    c.chip_dip(182, 202, 268, 284, pins_h=True, pin_pitch=6.5)  # save RAM
    silk_box(c, 118, 80, 176, 138, 0.45)
    c.chip_qfp(124, 86, 170, 132)                              # mapper
    c.battery_cr2032(236, 92, r=24.0)                          # save battery
    for x, y in ((40, 96), (40, 112), (40, 128), (80, 150), (200, 150), (216, 150)):
        smd(c, x, y)
    c.edge_fingers(20, W - 20, 300, H - 3, 32)
    return c


def nds():
    """nds_board.png, 288 x 304: the board of a DS card. ROM chip at (52, 92, 126, 78) for the
    title; sticker spot (40, 174) clear."""
    W, H = 288, 304
    c = Canvas(W, H, seed=303)
    c.fill_rrect(2, 2, W - 2, H - 2, 5, PCB_BASE)
    c.pcb_grain_traces(2, 2, W - 2, 236, n_traces=26)
    for cx in (62, 226):                                       # the two notches at the top
        _erase_circle(c, cx, -2, 11)
    silk_box(c, 47, 87, 183, 175)
    c.chip_qfp(52, 92, 178, 170, pitch=4.0)                    # ROM: the title goes here
    silk_box(c, 198, 96, 252, 150, 0.45)
    c.chip_qfp(204, 102, 246, 144)                             # save chip
    for x, y in ((206, 166), (226, 166), (150, 190), (170, 190), (206, 196)):
        smd(c, x, y)
    # the DS card's wide flat contacts along the bottom
    c.fill_rrect(10, 244, W - 10, H - 4, 2, (12, 68, 40), 0.7)
    pitch = (W - 30) / 17
    for k in range(17):
        x = 15 + k * pitch
        c.fill_rrect(x, 248, x + pitch * 0.72, H - 8, 1.0, GOLD)
    return c


SHELL_IN = (150, 152, 158)      # the inside of a grey cart's back half
SHELL_IN_DK = (118, 120, 128)
CARD_BACK = (40, 42, 48)        # a dark card's back


def n64():
    """n64_board.png, 360 x 232 (the N64 shell's canvas; the launcher cuts it to the shell's
    outline): the cart opened - the grey back half with its two screw posts, and the board sitting
    in it with the security chip, the ROM (title at (196, 112, 104, 62)), a capacitor and the edge
    contacts. Sticker spot (142, 50) clear."""
    W, H = 360, 232
    c = Canvas(W, H, seed=304)
    c.fill_rrect(0, 0, W, H, 8, SHELL_IN_DK)
    c.fill_rrect(8, 6, W - 8, H - 4, 8, SHELL_IN)            # the moulded inside, a rim round it
    for cx in (112, 248):                                     # screw posts
        c.fill_circle(cx, 26, 11, SHELL_IN_DK)
        c.fill_circle(cx, 26, 7, (96, 98, 104))
        c.fill_circle(cx, 26, 3, (60, 62, 66))
    bx0, by0, bx1, by1 = 34, 92, 326, 226
    c.fill_rrect(bx0, by0, bx1, by1, 4, PCB_BASE)
    c.pcb_grain_traces(bx0, by0, bx1, 192, n_traces=30)
    silk_box(c, 54, 112, 122, 152, 0.5)
    c.chip_dip(58, 116, 118, 148, pins_h=True, pin_pitch=5.0)   # the security chip
    silk_box(c, 190, 106, 306, 180, 0.5)
    c.chip_dip(196, 112, 300, 174, pins_h=True, pin_pitch=5.5)  # ROM: the title goes here
    c.fill_circle(150, 136, 8.5, (24, 30, 60))                # capacitor
    c.fill_circle(150, 136, 6.0, (52, 70, 140))
    for k, (x, y) in enumerate(((60, 166), (80, 166), (140, 160), (160, 168), (310 - 2, 100))):
        smd(c, x, y, colour=CAP_TAN if k % 2 else (40, 40, 44))
    c.edge_fingers(62, 298, 196, 224, 25)
    return c


def n3ds():
    """n3ds_board.png, 312 x 318 (the 3DS card's canvas, cut to its outline by the launcher): a
    board like the DS card's - one large flat memory chip (title at (56, 104, 200, 104)), a small
    chip at the top, a few parts, the wide flat contacts. Sticker spot (32, 214) clear."""
    W, H = 312, 318
    c = Canvas(W, H, seed=305)
    c.fill_rrect(2, 2, W - 2, H - 2, 5, PCB_BASE)
    c.pcb_grain_traces(2, 2, W - 2, 244, n_traces=28)
    for cx, cy in ((58, 34), (228, 34)):                      # the two holes near the top
        _erase_circle(c, cx, cy, 9)
    silk_box(c, 118, 18, 182, 56, 0.45)
    c.chip_qfp(124, 24, 176, 50, pitch=3.2)                   # the small chip at the top
    silk_box(c, 50, 98, 262, 214)
    c.chip_qfp(56, 104, 256, 208, pitch=4.0)                  # memory: the title goes here
    for x, y in ((92, 66), (212, 66), (272, 120), (272, 150), (150, 226), (172, 226)):
        smd(c, x, y)
    c.fill_rrect(10, 252, 302, H - 4, 2, (12, 68, 40), 0.7)
    pitch = (302 - 15) / 17
    for k in range(17):
        x = 15 + k * pitch
        c.fill_rrect(x, 256, x + pitch * 0.72, H - 8, 1.0, GOLD)
    return c


def vita():
    """vita_board.png, 240 x 320 (the Vita-style card's canvas, cut to its outline by the launcher):
    the card's back - dark plastic with the small board set into it, a column of contact dots and
    the gold contact strips. No chip to print on. Sticker spot (28, 270) clear."""
    W, H = 240, 320
    c = Canvas(W, H, seed=306)
    c.fill_rrect(0, 0, W, H, 8, (30, 32, 36))
    c.fill_rrect(4, 4, W - 4, H - 4, 7, CARD_BACK)
    c.fill_rrect(10, 8, W - 40, 26, 6, (48, 50, 56))           # the band along the top, from behind
    px0, py0, px1, py1 = 72, 96, 176, 248
    c.fill_rrect(px0 - 4, py0 - 4, px1 + 4, py1 + 4, 4, (22, 24, 28))   # the recess round the board
    c.fill_rrect(px0, py0, px1, py1, 3, (16, 40, 30))
    for k in range(10):                                        # gold contact strips
        y = py0 + 8 + k * 14
        c.fill_rrect(px0 + 46, y, px1 - 8, y + 9, 1.2, GOLD)
    for k in range(18):                                        # contact dots in a staggered column
        col = k % 3; row = k // 3
        c.fill_circle(px0 + 12 + col * 9, py0 + 14 + row * 22 + (col % 2) * 8, 2.6, GOLD)
    c.fill_rrect(px0 + 6, py0 + 4, px0 + 12, py0 + 10, 1, SILK, 0.7)   # the pin-1 mark
    return c


def switch():
    """switch_board.png, 240 x 320 (the Switch-style card's canvas, cut to its outline by the
    launcher): the card's back - a dark frame round the green board, traces and vias in the upper
    part, two oval slots, the pin-1 triangle and the long gold contacts across the bottom. No chip
    to print on. Sticker spot (30, 34) clear."""
    W, H = 240, 320
    c = Canvas(W, H, seed=307)
    c.fill_rrect(0, 0, W, H, 14, (26, 28, 32))                  # the frame
    bx0, by0, bx1, by1 = 12, 12, W - 12, H - 10
    c.fill_rrect(bx0, by0, bx1, by1, 6, PCB_BASE)
    c.pcb_grain_traces(bx0, by0, bx1, 186, n_traces=22)
    for k in range(9):                                           # trace fan from the contacts
        x = 40 + k * 20
        c.line(x, 186, x + (k - 4) * 2, 120, 2.0, (40, 138, 84), 0.9)
        c.fill_circle(x + (k - 4) * 2, 118, 3.2, GOLD)
        c.fill_circle(x + (k - 4) * 2, 118, 1.4, (14, 60, 36))
    for cx in (78, 162):                                         # the two oval slots
        c.fill_rrect(cx - 7, 128, cx + 7, 160, 7, (10, 12, 14))
    for x, y in ((24, 80), (24, 100), (216, 80), (216, 100), (120, 74), (190, 50)):   # vias
        c.fill_circle(x, y, 3.0, GOLD)
        c.fill_circle(x, y, 1.3, (14, 60, 36))
    c.fill_circle(30, 150, 7, (10, 12, 14))                       # the round hole at the left
    tri = [(22, 182), (32, 182), (27, 190)]                       # pin-1 triangle (silk)
    c.line(tri[0][0], tri[0][1], tri[1][0], tri[1][1], 1.4, SILK, 0.7)
    c.line(tri[1][0], tri[1][1], tri[2][0], tri[2][1], 1.4, SILK, 0.7)
    c.line(tri[2][0], tri[2][1], tri[0][0], tri[0][1], 1.4, SILK, 0.7)
    pitch = (bx1 - bx0 - 16) / 9
    for k in range(9):                                           # long contacts, a few with a jog
        x = bx0 + 8 + k * pitch
        c.fill_rrect(x, 196, x + pitch * 0.62, by1 - 6, 1.0, GOLD)
        if k % 2:
            c.fill_rrect(x + pitch * 0.62 - 2, 236, x + pitch * 0.62 + pitch * 0.25, 248, 1.0, GOLD)
    return c


def _erase_circle(c, cx, cy, r):
    """Cuts a round hole (transparent) out of the board."""
    import math
    for py in range(max(0, int(cy - r - 1)), min(c.h, int(math.ceil(cy + r + 1)))):
        for px in range(max(0, int(cx - r - 1)), min(c.w, int(math.ceil(cx + r + 1)))):
            d = math.hypot(px + 0.5 - cx, py + 0.5 - cy)
            if d <= r:
                c.px[py * c.w + px][3] = 0.0
            elif d < r + 1:
                c.px[py * c.w + px][3] *= d - r


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    for name, draw in (("board", gba), ("gb_board_empty", gb), ("nds_board", nds),
                       ("n64_board", n64), ("n3ds_board", n3ds), ("vita_board", vita), ("switch_board", switch)):
        draw().write_png(os.path.join(out, f"{name}.png"))
        print(name)


if __name__ == "__main__":
    main()
