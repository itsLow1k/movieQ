# Launcher artwork v2

Archive of the previous R/play emblem. The current branding lives in
[`artwork/movieq`](../movieq/README.md).

Generated with the built-in `image_gen` tool. Exact prompts are preserved in
`prompts.json` and `red-edit-prompt.txt`. The R/play emblem combines video playback with a white/blue/red
RuTracker reference; it does not represent official RuTracker branding.

## Masters

- `icon-master.png`: opaque square launcher artwork.
- `banner-movieq-master.png`: current landscape TV artwork with the movieQ wordmark.
- `banner-master.png`: original RuTorrent TV banner, retained as the artwork source.
- `foreground-master.png`: transparent adaptive-icon foreground, with padding retained.

Run `python artwork/launcher-v2/export_android.py` from the project root (Pillow required)
to export the existing masters. This only resizes assets; it does not generate or redraw them.

The built-in `image_gen` tool created the movieQ banner by replacing the original two lines
with the exact white `movieQ` wordmark and centering it beside the existing R/play emblem
on the navy background.

## Android integration

- `@mipmap/rt_launcher_v2`: legacy square icons at 80/120/160/240/320 px,
  plus an API 26+ adaptive icon with a separate transparent foreground and navy background.
- `@mipmap/rt_tv_banner_v2`: opaque 16:9 banners at 160x90, 240x135, 320x180,
  480x270 and 640x360 px. Used by both the application and launcher activity.
- The manifest points to these versioned resources; previous artwork remains available.

Reference: https://developer.android.com/design/ui/tv/guides/system/tv-app-icon-guidelines

Verified: image dimensions, foreground alpha, banner readability at 320x180,
and Android debug APK assembly. Physical TV launcher appearance still requires a device check.
