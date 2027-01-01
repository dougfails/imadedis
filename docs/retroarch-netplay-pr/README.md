# RetroArch pull request: start netplay from an Android launch

This folder holds a proposed change to RetroArch (`netplay-intent-extras.patch`) and what to
write when you open the pull request.

## Why

On Linux, Windows and macOS a frontend can start RetroArch straight into netplay with the
existing command-line options `--host`, `--connect <address>` and `--port <port>`. On Android
there is no command line: RetroArch's Android activity always starts with `argv = { "retroarch" }`
and only reads a fixed set of intent extras (`ROM`, `LIBRETRO`, `CONFIGFILE`, `IME`, `DATADIR`
and a few paths). No extra, setting or network command connects to a host, so an Android
frontend cannot offer netplay at all. (`NETPLAY_HOST_TOGGLE` over the network command interface
can start hosting on running content, but nothing can join.)

## What the change does

It adds three optional intent extras and passes them on as the same command-line options the
desktop builds already have, so all netplay behaviour stays in the existing code:

| Intent extra      | Value                       | Same as             |
|-------------------|-----------------------------|---------------------|
| `NETPLAY_HOST`    | `"1"` (`"0"`/`"false"` = off) | `--host`            |
| `NETPLAY_CONNECT` | host address or name        | `--connect <host>`  |
| `NETPLAY_PORT`    | port number                 | `--port <port>`     |

Example launch from another app (Kotlin):

```kotlin
Intent(Intent.ACTION_MAIN).setClassName("com.retroarch", "com.retroarch.browser.retroactivity.RetroActivityFuture")
    .putExtra("ROM", romPath)
    .putExtra("LIBRETRO", corePath)
    .putExtra("CONFIGFILE", configPath)
    .putExtra("NETPLAY_CONNECT", "192.168.0.20")   // or .putExtra("NETPLAY_HOST", "1")
```

Three files change (88 lines added, all inside `#ifdef HAVE_NETWORKING` where it matters):

- `retroarch_types.h`: `struct rarch_main_wrap` gets `netplay_connect` and `netplay_port`, and
  the flags get `RARCH_MAIN_WRAP_FLAG_NETPLAY_HOST`.
- `tasks/task_content.c`: the two places that set up a `rarch_main_wrap` clear the new fields,
  and `content_load_init_wrap()` (which turns the wrap into argv) appends `--host`, or
  `--connect <host>`, and `--port <port>` when they are set.
- `frontend/drivers/platform_unix.c`: `frontend_unix_get_env()` reads the three extras right
  after `ROM`, in the same style as the extras around it, and fills in the wrap.

Loads started later from RetroArch's own menu go through `menu_content_environment_get()`,
which never sets these fields, so only the launch that asked for netplay gets it.

## How it was checked

- Made against RetroArch `master` at commit `f7fb91ea10cbcb8b9f593d0125513dcbaf710d35`
  (2026-12-11); `git apply --check` is clean there.
- A Linux build of that commit with the patch compiles and links with no new warnings
  (`./configure` with networking on, `make`).
- **Not compiled for Android and not run on a device**: the Android block mirrors the `ROM` /
  `LIBRETRO` blocks next to it line for line, but it has only been read, not built. RetroArch's
  CI builds Android for every pull request; please check its result, and try it on a device if
  you can (a frontend launch with `NETPLAY_HOST` on one device and `NETPLAY_CONNECT` on another,
  same game and core).

## Submitting it

1. Fork https://github.com/libretro/RetroArch on GitHub and clone your fork.
2. Create a branch, apply the patch and commit:
   ```sh
   git checkout -b android-netplay-intent-extras
   git apply netplay-intent-extras.patch
   git commit -am "Android: NETPLAY_HOST / NETPLAY_CONNECT / NETPLAY_PORT intent extras"
   git push origin android-netplay-intent-extras
   ```
3. Open a pull request against `libretro/RetroArch` `master`.

Suggested title: **Android: start netplay from intent extras (NETPLAY_HOST, NETPLAY_CONNECT, NETPLAY_PORT)**

Suggested description:

> Frontends that launch RetroArch on Android (ES-DE, Daijisho and others) can pass the content,
> core and config through intent extras, but there is no way to start netplay, because the
> Android activity has no command line. This adds three optional extras that map onto the
> existing `--host`, `--connect` and `--port` options via `content_load_init_wrap()`, so the
> netplay code itself is untouched. Without the extras nothing changes.
>
> Builds and links on Linux; the Android part follows the neighbouring extras and needs the CI /
> a device to confirm.

If they suggest a different approach (for example a single `ARGS` extra), that would work just
as well for IMadeDis; the only need is a way to host or connect from the launch.

## What it would mean for IMadeDis

Netplay is shelved until Android can both host and join (the project's rule: every build or none). If a
RetroArch release ships these extras, IMadeDis could offer a lobby on every build: Android passes
the extras (on RetroArch versions that have them, checked before offering it), desktop Linux adds
`--host` / `--connect` to RetroArch launch commands, and BaseOS starts its own RetroArch with
them. Both sides still need matching RetroArch and core versions; the lobby would check that.
