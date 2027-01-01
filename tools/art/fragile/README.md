# Fragile's art scripts (GPL-3.0-or-later)

Unmodified copies of `tools/fragile/media/draw_carts.py` and `draw_pcbs.py` from Fragile
(https://github.com/fragilesilver/slot-fragile, by fragilesilver), licensed GPL-3.0-or-later
(`LICENSE` here is Fragile's). They draw images IMadeDis ships, so those images have a
documented, rebuildable origin in GPL code:

| Script | Makes | In IMadeDis |
| --- | --- | --- |
| `draw_carts.py` | `nes_neutral.png`, `snes_neutral.png`, `nds_neutral.png` | `app/src/main/assets/shells/` |
| `draw_pcbs.py` | `nes_board.png`, `snes_board.png`, `disc_board.png` (and interiors IMadeDis does not use) | `app/src/main/assets/boards/` |

Pure Python 3, no dependencies:

    python3 tools/art/fragile/draw_carts.py OUT_DIR
    python3 tools/art/fragile/draw_pcbs.py OUT_DIR

Checked 2026-12-07: the outputs are pixel-identical to the shipped NES/SNES shells and the three
boards (only PNG compression differs). The DS shell IMadeDis used before came from the
slot-es-de theme and carried a "NINTENDO DS" logo; it was replaced by this script's plain one
(label rectangle 30, 20, 244, 261 in `art/Shells.kt`).
