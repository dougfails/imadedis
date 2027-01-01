# What ships in the APK, and where it came from

**Status 2026-12-07: release builds contain only IMadeDis's own art, open-licence files and the
images drawn by Fragile's GPL scripts.** Every original (Slot / Markus / Fragile / slot-es-de)
is in `app/src/debug/assets/legacy/` for debug builds only. Since 2026-12-31 every build draws with
IMadeDis's own art by default and the Art menu row is gone (settings.json `legacyArt`: true still
switches a debug build to the originals, for comparisons). If the
permissions come through, files can move back from `legacy/` into `main/`. The replacements are
made by scripts in `tools/art/imadedis/` (shells, boards, sounds). The public repository does not
contain `legacy/` or the debug-only console pictures at all (only the maintainer's working copy
has them), so every build from it is release-safe, debug builds included.

Audit of `app/src/main/assets/` and `app/src/main/res/` (2026-12-07). Origins were checked by
matching file hashes against the three reference projects in `reference/` (Slot for Android,
Fragile, slot-es-de), plus their README/CREDITS files. "Ours" means written for IMadeDis or for
the slot-es-de ES-DE theme (this project's predecessor), so it is GPL-3.0-or-later like the code.

Nothing of the user's own lives in the APK: wallpapers they add, console pictures they upload,
scraped art and settings are all in their storage (`IMadeDis/`, ES-DE's folders).

## Summary for the release build

| Group | Files | Status |
| --- | --- | --- |
| Ours | web page, translations, `fit_defaults.json`, generic cart shell, title scrim, heart/trophy badges, app icon, everything drawn in code | Ships |
| Open licences | label font (Open Sans, OFL), No Smear font (OFL), ES-DE's system tables (MIT) | Ships, with the licence text (already alongside) |
| Slot / Markus / Fragile art | cart and disc shells, leather slot, boards, sounds, wood-grain wallpaper, the cart tiles made from the shells | **Needs permission** before a public release (or replacements) |
| Console pictures | `theme/consoles/*.png` (34) | **Remove** from the release; the scraper fetches console pictures instead |

## File by file

### Ours (ships)
| File | Notes |
| --- | --- |
| `web/index.html` | IMadeDis Web page |
| `i18n/*.json` | Translations (six are drafts written by Claude) |
| `fit_defaults.json` | Label fitting defaults, from the slot-es-de theme's tools |
| `shells/generic_neutral.png` | Drawn by code in slot-es-de `tools/build_assets.py` (`generic_cart()`) |
| `theme/title_scrim.png` | Gradient drawn by slot-es-de `build_assets.py` (`title_scrim()`) |
| `theme/favorite.png`, `theme/completed.png` | Pixel heart and trophy, drawn in code during the slot-es-de theme work (confirmed 2026-12-07). The heart is no longer drawn (the heart sticker replaced it); the trophy marks completed games. |
| `res/mipmap-*/ic_launcher_foreground.png`, `mipmap-anydpi-v26/ic_launcher.xml`, `desktop/imadedis.png` | App icon: the IMadeDis wordmark (Open Sans Bold) on #120E0C, drawn by `tools/art/imadedis/make_icons.py` (2026-12-31) |
| `res/drawable/ic_slot.xml` | Cart shape (vector), written for this project: the notification icon only |
| Drawn in code | Console slot (the default for cart systems), car CD slot, jewel case, heart sticker, shrink wrap, dust and wear, price stickers (ported from Fragile's code, which is GPL) |

### Open licences (ships with licence text)
| File | Licence | Notes |
| --- | --- | --- |
| `theme/label.ttf` | SIL OFL 1.1 | Open Sans; `label.ttf.OFL.txt` alongside |
| `theme/NoSmear.ttf` | SIL OFL 1.1 | By Brandon T. Kowalski (Slot's author); `NoSmear.ttf.OFL.txt` alongside |
| `esde/es_systems.xml`, `esde/es_find_rules.xml` | MIT | ES-DE's Android tables; `esde/NOTICE.txt` alongside |
| `baseos/lib/libpdfium.so` (BaseOS build only) | BSD-3-Clause (PDFium) + bundled parts' licences | Prebuilt PDFium 160.0.8193 for linux-arm64 from bblanchon/pdfium-binaries (manual viewer); licences in `baseos/lib/pdfium-licenses/`, deployed beside it |
| `desktop/lib/libpdfium.so` (desktop / AppImage) | BSD-3-Clause (PDFium) + bundled parts' licences | Prebuilt PDFium 160.0.8193 for linux-x64 from bblanchon/pdfium-binaries; licences in `desktop/lib/pdfium-licenses/` |
| `desktop/lib/libturbojpeg.so.0` (desktop / AppImage) | IJG + BSD-3-Clause (libjpeg-turbo) | Ubuntu 22.04 amd64 libturbojpeg 2.1.2-0ubuntu1; copyright in `desktop/lib/libturbojpeg.copyright` (release docs need the IJG acknowledgement) |
| `desktop/lib/libav*.so.*`, `libsw*.so.*` (desktop / AppImage) | LGPL-2.1-or-later (FFmpeg) | FFmpeg 8.1.4 from ffmpeg.org, slim build by `desktop/ffmpeg/build-ffmpeg.sh` (decoders/demuxers for game videos only, no network, no external libraries); licence `desktop/lib/ffmpeg-LICENSE.txt`; headers in `baseos/native/ffmpeg/include`. LGPL: shared libraries, rebuildable from the script |
| AppImage runtime (`desktop/appimage/runtime-x86_64`, not in git) | MIT (AppImage/type2-runtime) | Pinned release 20251108, SHA-256 in `desktop/appimage/RUNTIME.txt` |
| `baseos/assets/fonts/NotoSansJP-Regular.otf`, `NotoSansSC-Regular.otf` (BaseOS build only) | SIL OFL 1.1 | Noto Sans CJK region subsets (Japanese, Simplified Chinese), static Regular, from notofonts/noto-cjk `Sans/SubsetOTF` (downloaded 2026-12-09); `OFL-NotoSansCJK.txt` alongside. Android uses the system fonts instead |

### Slot / Markus / Fragile art (needs permission)
The source projects are GPL-3.0-or-later and their READMEs credit Markus Maribu for "the
skeuomorphic cartridge, pak, and console artwork and bezels". GPL arguably covers files in a GPL
repository, but the art is credited to a person rather than licensed separately, so the agreed
rule stands: ask Brandon Kowalski (Slot), Markus, the Fragile author and Baggio94 before
redistributing.

| File | Came from | Credited to |
| --- | --- | --- |
| `shells/gb_neutral.png`, `gbc_neutral.png`, `gba_neutral.png` | Fragile `assets/` (also slot-es-de) | Markus (via Slot) |
| `shells/nes_neutral.png`, `snes_neutral.png` | Fragile `assets/` | Fragile's own, drawn by `tools/fragile/media/draw_carts.py` (Fragile CREDITS) |
| `shells/disc_neutral.png` | Fragile `assets/` | cloudwithax/unslot, per Fragile's CREDITS |
| `theme/slot_back_dark.png`, `slot_front_dark.png` | Fragile `assets/` (also slot-es-de) | Markus (the leather slot). Now in `app/src/debug/assets/` only: release builds use IMadeDis's own console slot (drawn in code) and offer no leather slot. |
| `boards/*.png` (6) | Fragile `assets/`; `board.png` also in Slot for Android | Fragile / upstream Slot |
| `sfx/insert.pcm`, `eject.pcm` | Fragile and Slot for Android | Upstream Slot |
| `sfx/wrap_tear.pcm` | Fragile | Fragile (Shelf Life is from nelynes/slotPlus) |
| `wallpapers/wood-grain.jpg` | slot-es-de, made from Slot's `background_default.png` | Slot (confirmed). Removed 2026-12-31 (no longer bundled, also not in debug builds) |
| `theme/systems/*.png` (33 cart tiles) | Made by slot-es-de `build_assets.py` (`tile()`) | Generated from the shells above plus Open Sans, so they follow the shells' status |

Made by scripts in Fragile's own repository (GPL code, copied unmodified to `tools/art/fragile/`
with Fragile's licence; outputs checked pixel-identical): `shells/nes_neutral.png`,
`shells/snes_neutral.png`, `shells/nds_neutral.png` (`draw_carts.py`; the DS shell replaced the
slot-es-de one, which had a "NINTENDO DS" logo) and `boards/nes_board.png`, `boards/snes_board.png`,
`boards/disc_board.png` (`tools/fragile/media/draw_pcbs.py`). Hand-made (permission or
replacement): the Game Boy, Game Boy Color and Game Boy Advance shells, the disc shell, `board.png`, `gb_board_empty.png`, `nds_board.png`, the three sounds and the wood grain.

Trademarks: the Game Boy, Game Boy Color and Game Boy Advance shells carry embossed console names
("Nintendo GAME BOY" etc.). Even with permission from the artists, a release should not ship
logos; replacements must leave them off (Fragile's own NES/SNES/DS shells have no maker's marks).

If permission isn't given, the fallback is to draw replacements in code, as was done for the car CD
slot and the generic cart. The shells are the big job, because their label rectangles and
outlines drive the compositing.

### Console pictures (remove from the release)
| File | Notes |
| --- | --- |
| `theme/consoles/*.png` (34) | From slot-es-de `systems/consoles/`; taken from Wikipedia. Some Wikimedia Commons console photos are public domain (Evan-Amos released many) and others are CC BY-SA, so each would need checking file by file. Simpler: leave them out and let users get pictures from the scraper (ScreenScraper "photo"/"illustration"), an ES-DE theme, or their own uploads. Without any of those a system shows its cart tile. |

## BaseOS: RetroArch and libretro cores (2026-12-09)
Built from source by `baseos/retroarch/build-retroarch.sh` and `build-cores.sh` (Ubuntu 22.04 container, AArch64 cross-compilers); not in git (`baseos/retroarch/out/`). Each core's repository and commit is written to `out/cores/SOURCES.txt` and shipped beside the cores (System/imadedis/cores/SOURCES.txt) for the source offer the GPL asks for. A release must also carry the licence texts.

| Program | Licence | Notes |
| --- | --- | --- |
| RetroArch 1.19.1 | GPL-3.0 | libretro/RetroArch |
| gambatte | GPL-2.0 | GB, GBC |
| gpsp | GPL-2.0 | GBA (first choice) |
| mgba | MPL-2.0 | GBA (second choice); built with CMake from libretro/mgba (upstream mGBA) |
| fceumm | GPL-2.0 | NES |
| mednafen_supafaust | GPL-2.0 | SNES (second choice) |
| pcsx_rearmed | GPL-2.0 | PS1, ari64 dynarec |
| snes9x | Snes9x licence: free, non-commercial, not GPL | SNES (first choice). Fine for a free IMadeDis; it must never be sold or bundled commercially. supafaust is the GPL fallback |
| genesis_plus_gx | Genesis Plus GX licence: free, non-commercial, not GPL | Genesis / Master System / Game Gear. Same caveat; PicoDrive (also non-commercial) is the usual alternative |

## Not in the APK (for completeness)
Wallpapers and console pictures users add, and the pictures of an installed ES-DE theme, stay on
their own devices. Scraped media is downloaded on the user's device at their
request (ScreenScraper data is CC BY-NC-SA; the images are member contributions) and is never
bundled.

## IMadeDis replacements (2026-12-07)
| File | Made by | Notes |
| --- | --- | --- |
| `shells/gb_neutral.png`, `gbc_neutral.png`, `gba_neutral.png`, `n64_neutral.png`, `disc_neutral.png`, `n3ds_neutral.png` (built on Fragile's DS card), `vita_neutral.png`, `switch_neutral.png` | `tools/art/imadedis/draw_shells.py` (with Fragile's GPL shell framework) | Same sizes and label boxes; no console names |
| `boards/board.png`, `gb_board_empty.png`, `nds_board.png`, `n64_board.png`, `n3ds_board.png`, `vita_board.png`, `switch_board.png` (drawn from reference photos of real carts, 2026-12-11) | `tools/art/imadedis/draw_boards.py` (with Fragile's GPL canvas helpers) | ROM chip where the title is printed, sticker spot clear; no "Slot." / "SlotPlus+" marks |
| `sfx/insert.pcm`, `eject.pcm`, `wrap_tear.pcm` | `tools/art/imadedis/make_sounds.py` (synthesised) | Same length and timing (insert click at 0.09 s); not yet listened to by a person |
| `wallpapers/default.jpg` (2026-12-31) | The maintainer's own picture, re-encoded at quality 90, 1344 x 756 | The default wallpaper on every build; replaced the walnut (`make_wood.py`, still in tools/, no longer bundled) because wood read as Slot's look. Still says "Placeholder" on the cross |
| Cart tiles | drawn at run time (`ArtCache.nameCart`) | the slot-es-de tiles are legacy only |
| Slot | `BezelArt.consoleSlot` | the leather is legacy only |
