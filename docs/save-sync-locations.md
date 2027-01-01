# Save sync: where saves live (survey, 2026-12-11)

**Tabled (2026-12-11).** A prototype was built and rolled back (commit 8a82a16, reverted): on
Android most emulators keep saves where no app can reach them, so in-game save sync is tabled.
This survey is kept for when it is looked at again.

What IMadeDis would sync: **in-game saves** (battery saves, memory cards, save folders), not save
states. Surveyed on the maintainer's devices; "reachable" means IMadeDis itself can read and write the
files (on Android, apps can't open another app's private `Android/data/...` folder since Android
11, even with All files access).

## Steam Deck (EmuDeck: every emulator's saves under `~/Emulation/saves/`)

| Emulator | Systems | Where | Files | Reachable |
|---|---|---|---|---|
| RetroArch (flatpak) | GB, GBC, GBA, NES, SNES, Genesis, N64, PS1... | `~/Emulation/saves/retroarch/saves/` (one flat folder; `savefile_directory` in its config) | `<rom>.srm` (15 now) | yes |
| melonDS | DS | `~/Emulation/saves/melonds/saves/` | `<rom>.sav` | yes |
| DuckStation | PS1 | `~/Emulation/saves/duckstation/` (memcards: empty now) | `.mcd` per game | yes |
| Dolphin | GameCube, Wii | `~/Emulation/saves/dolphin/GC/<region>/Card A/` (GCI folders), `.../Wii/` | one `.gci` per game save | yes |
| PCSX2 | PS2 | `~/Emulation/saves/pcsx2/saves/` | `Mcd001.ps2` shared cards | yes |
| PPSSPP | PSP | `~/Emulation/saves/ppsspp/saves/` | `SAVEDATA/<game id>/` folders | yes |
| Azahar, Vita3K, Ryujinx, Eden | 3DS, Vita, Switch | under `~/Emulation/saves/` | emulator-specific | yes (same emulator only) |

## Retroid Pocket 6 (Android 13)

| Emulator | Systems | Where | Files | Reachable |
|---|---|---|---|---|
| RetroArch 1.22.2 | cartridge systems, N64, PS1... | `/storage/emulated/0/RetroArch/saves/<core name>/` ("sort saves by core" is on: Gambatte/, Snes9x/, Mupen64Plus-Next/...) | `<rom>.srm` | **yes** |
| PPSSPP | PSP | `/storage/emulated/0/ROMs/psp/PSP/SAVEDATA/` (memory stick chosen in shared storage) | `<game id>/` folders | **yes** |
| DuckStation | PS1 | `Android/data/com.github.stenzek.duckstation/files/memcards/` | `.mcd` | **no** (private folder) |
| Dolphin | GameCube, Wii | `Android/data/org.dolphinemu.dolphinemu/files/GC/...` | `.gci` / cards | **no** |
| ARMSX2 | PS2 | `Android/data/com.armsx2/files/memcards/` | `.ps2` cards | **no** |
| Eden, Vita3K | Switch, Vita | `Android/data/...` | emulator-specific | **no** |

On Android, an emulator whose saves are in its private folder can only be synced if its data
folder is moved to shared storage in that emulator's settings (where the emulator offers it).
IMadeDis would show per emulator whether it can reach the saves.

## RG SP (BaseOS: IMadeDis runs RetroArch itself)

| Emulator | Systems | Where | Files | Reachable |
|---|---|---|---|---|
| RetroArch 1.19.1 + own cores | GB, GBC, GBA, NES, SNES, Genesis, PS1 | `/mnt/sdcard/Saves/<system folder>/` (Fragile's layout) | `<rom>.sav` (Fragile's name) and `<rom>.srm` (RetroArch's copy); PS1 also `pcsx-card2.mcd` | yes |

Note: `Saves/Xenogears (USA) (Disc 1)/` is left over from before the save-folder fix (games in a
folder of their own used to save there); it moves to `Saves/PS/` the next time Xenogears starts.

## Which saves can move between emulators

| Systems | Save | Between different emulators |
|---|---|---|
| GB, GBC, GBA, NES, SNES, Genesis, Master System, Game Gear | battery RAM, the same raw bytes everywhere | **yes**: `.srm` (RetroArch) = `.sav` (mGBA, gpSP, Fragile, standalone) by renaming |
| DS | battery RAM | **yes**: melonDS `.sav` = RetroArch melonDS `.sav` / `.srm` |
| PS1 | per-game memory card, 128 KB raw | **yes** between RetroArch (`.srm` from pcsx_rearmed / Beetle PSX) and DuckStation per-game `.mcd` |
| N64 | EEPROM / SRAM / Flash / controller pak | **no** in general: RetroArch's Mupen64Plus-Next keeps one combined `.srm`; standalone emulators split them. Same emulator only |
| GameCube | memory card | same emulator (Dolphin GCI folders) only |
| PS2 | memory card | PCSX2 = ARMSX2 (same card format; ARMSX2 is a PCSX2 fork), shared cards hold many games |
| PSP | `SAVEDATA/<id>/` folders | PPSSPP everywhere (same format) |
| 3DS, Vita, Switch | emulator save trees | same emulator only, title-id based |

## Proposed first step

Cartridge systems (GB, GBC, GBA, NES, SNES, Genesis, SMS, GG), DS and PS1 per-game cards, across
RetroArch and the standalone emulators above, on all builds: a save is one sync item per game
("save:<system>|<rom name>"), checked before a game starts (a newer copy from another device is
put in place) and sent after it ends; if both changed since the last sync, IMadeDis asks which to
keep and keeps the other aside. Later: PSP (PPSSPP), PS2 (PCSX2 / ARMSX2), GameCube (Dolphin),
same emulator only.
