# IMadeDis

A game launcher that puts your library on a shelf: every game is a cartridge or disc you pick up
and push into a slot. Carts gather dust when they sit unplayed, wear with play time, and unplayed
games come shrink-wrapped with a price sticker. It launches the emulators you already have; it is
not an emulator itself.

**Status: pre-release.** Download the latest from [Releases](https://github.com/dougfails/imadedis/releases).

![A shelf of shrink-wrapped NES carts with price stickers and favourite hearts](docs/screenshots/shelf.jpg)

| | |
|---|---|
| ![Unplayed GameCube discs in jewel cases, going into a car CD slot](docs/screenshots/discs.jpg) | ![A cart turned over to its board, beside the game's details](docs/screenshots/game-info.jpg) |
| Unplayed discs come in jewel cases; disc systems get a car CD slot. | Turn a cart over: its board, box art, details and manual. |
| ![Favourites from several systems in the grid layout](docs/screenshots/grid.jpg) | ![The systems shelf, with dust on systems that haven't been played](docs/screenshots/systems.jpg) |
| Shelf, grid or list layouts. | Systems gather dust too. |

<sub>Screenshots from an Android handheld with the default wallpaper. Box art comes from the scraper.</sub>

## Runs on
- **Android 12 and later** (developed on a Retroid Pocket 6). Can be set as the Home app.
- **Linux desktop** as a portable AppImage, including the **Steam Deck** (Game Mode as a non-Steam
  game, or Desktop Mode).
- **BaseOS** on the **Anbernic RG SP** (720 x 480, 1 GB RAM), with RetroArch and its cores.

## What it does
- Reads an existing **ES-DE** setup: its ROM folders, gamelists and downloaded media. By default it
  never writes to ES-DE's files; its own changes go in an `IMadeDis` folder beside them.
  No ES-DE? It can make a games folder laid out the same way.
- Launches games the way ES-DE does (the same system tables and find rules), so emulators
  configured for ES-DE work here too.
- **Shelf Life**: dust, wear, shrink wrap with a tear-off animation, jewel cases for unplayed discs,
  price stickers, a heart sticker on favourites, a hand-written play-time sticker on the back.
- Turn a cart over to see its board, game details and manual (PDF).
- Scraper: libretro thumbnails (no account) or ScreenScraper (box art, screenshots, cart photos,
  details, manuals, videos). Builds cart labels from scraped art.
- **IMadeDis Web**: manage it from a browser on your phone or computer (cart labels, wallpapers,
  slots, console pictures, the loading screen, game details, scraping, the menu layout).
- Shelf, grid or list layouts; video screensaver (Android, desktop); seven languages.
- Sync between your devices (optional, off by default): your settings, favourites, edited game
  details and per-game emulator choices, cart colours, Shelf Life (play time, wipes, opened carts),
  and your own wallpapers, slots, console pictures, cart labels, box art and manuals. Not synced:
  games, save files, scraped art, and settings that belong to one device (its games folder, the
  menu layout). Directly over the local network once two devices are paired, or through a folder
  that a sync app (Syncthing, a cloud drive) carries between them.

## Updates

IMadeDis can check GitHub for a new version once a day (it asks on first start; Start Menu >
About IMadeDis changes it) or when you choose **Check for updates**. Choose **Stable** for
finished releases only, or **Pre-release / Experimental** for test versions too.

- **Android:** the new APK goes to Android's installer, which asks you to confirm. It only
  installs over your copy when it's signed with the same key.
- **AppImage:** the new AppImage replaces the running one under the same file name, then starts.
  A copy that isn't run as an AppImage (a folder build) shows where to download instead.
- **RG SP:** the new System folder is unpacked onto the card, then IMadeDis starts again.

Each release carries `SHA256SUMS.txt` and its Ed25519 signature `SHA256SUMS.txt.sig`; the
AppImage and RG SP builds install a download only when its checksum is in a list signed with the
update key built into them (`imadedis.updateKey` in `gradle.properties`).

## Building
You need JDK 21 and the Android SDK (`sdk.dir` in `local.properties`, or `ANDROID_HOME`).

```
./gradlew assembleDebug                                # Android (app/build/outputs/apk/debug)
desktop/stage.sh && desktop/appimage.sh                # Linux desktop folder, then the AppImage
./gradlew :baseos:linkReleaseExecutableLinuxArm64      # BaseOS (baseos/deploy.sh copies it to a handheld)
```

The first native build downloads Kotlin/Native's toolchain (about 1 GB). The desktop build uses the
system's SDL2, FreeType, ALSA, OpenSSL and zlib; FFmpeg, PDFium and libjpeg-turbo are in
`desktop/lib`. RetroArch and the cores for BaseOS are built by the scripts in `baseos/retroarch/`.

**ScreenScraper**: its API needs developer credentials, which are not in this repository. Builds
without them offer the libretro scraper only. To use your own, put them in `local.properties`:

```
screenscraper.devid=...
screenscraper.devpassword=...
screenscraper.softname=YourBuildName
```

Each user's own ScreenScraper account is entered in the app and stays on their device.

## Reporting a bug

In IMadeDis open **Start Menu > About > Make a bug report** (or IMadeDis Web's **Advanced** tab > Download bug report), read the file, then attach it to a [new issue](https://github.com/dougfails/imadedis/issues/new?template=bug_report.yml). The file is plain text: version, device, settings and IMadeDis's recent log, with home folders, network addresses and e-mail addresses taken out. IMadeDis never sends anything by itself.

## Licence
GPL-3.0-or-later (see `LICENSE`). Bundled third-party files keep their own licences: ES-DE's
system tables (MIT), Open Sans and No Smear fonts (SIL OFL), FFmpeg (LGPL), PDFium (BSD),
libjpeg-turbo (IJG / BSD), Noto Sans CJK (SIL OFL). The BaseOS bundle's snes9x and Genesis Plus GX
cores are free for non-commercial use only. `docs/ASSETS.md` lists every bundled file and where it
came from.

## Credits
- Slot by Brandon T. Kowalski, whose look IMadeDis is built around, and
  [Slot for Android](https://github.com/Baggio94/slot-for-android) by Baggio94.
- [Fragile](https://github.com/fragilesilver/slot-fragile), whose Shelf Life (dust, wear, shrink
  wrap, boards, stickers) was ported from its code.
- [ES-DE](https://es-de.org), whose gamelists, media layout and launch rules IMadeDis follows.
- Markus Maribu, for the original Slot cartridge art that inspired the look.
- [ScreenScraper](https://www.screenscraper.fr) and [libretro-thumbnails](https://github.com/libretro-thumbnails)
  for game media.

The translations other than English are drafts; corrections from native speakers are welcome.
