"""Export the movieQ mark, legacy launcher icons and TV banners for Android."""
import argparse
from pathlib import Path
from xml.etree import ElementTree

from PIL import Image, ImageDraw, ImageFilter, ImageFont

RES = Path(__file__).resolve().parents[2] / "app/src/main/res"
VIEWPORT = 108
CENTER = 51
RADIUS = 31.5
STROKE = 9.5
TAIL_START = (60, 61)
TAIL_END = (84, 85)
DENSITIES = (
    ("mdpi", 80, (160, 90)),
    ("hdpi", 120, (240, 135)),
    ("xhdpi", 160, (320, 180)),
    ("xxhdpi", 240, (480, 270)),
    ("xxxhdpi", 320, (640, 360)),
)


def export_vector():
    ring_top = CENTER - RADIUS
    ring_bottom = CENTER + RADIUS
    ring = (
        f"M{CENTER},{ring_top} A{RADIUS},{RADIUS} 0,1 1 {CENTER},{ring_bottom} "
        f"A{RADIUS},{RADIUS} 0,1 1 {CENTER},{ring_top}"
    )
    tail = f"M{TAIL_START[0]},{TAIL_START[1]} L{TAIL_END[0]},{TAIL_END[1]}"
    paths = f"""<resources>
    <string name="movieq_ring_path" translatable="false">{ring}</string>
    <string name="movieq_tail_path" translatable="false">{tail}</string>
</resources>
"""
    (RES / "values/movieq_paths.xml").write_text(paths, encoding="utf-8")
    xml = f"""<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{VIEWPORT}dp"
    android:height="{VIEWPORT}dp"
    android:viewportWidth="{VIEWPORT}"
    android:viewportHeight="{VIEWPORT}">
    <path
        android:pathData="@string/movieq_ring_path"
        android:strokeColor="@color/movieq_mark"
        android:strokeWidth="{STROKE}"
        android:strokeLineCap="round" />
    <path
        android:pathData="@string/movieq_tail_path"
        android:strokeColor="@color/movieq_mark_tail"
        android:strokeWidth="{STROKE}"
        android:strokeLineCap="round" />
</vector>
"""
    (RES / "drawable/movieq_mark.xml").write_text(xml, encoding="utf-8")


def draw_mark(layer, x, y, size, colors):
    draw = ImageDraw.Draw(layer)
    scale = size / VIEWPORT
    stroke = STROKE * scale

    def point(dx, dy):
        return x + dx * scale, y + dy * scale

    outer = RADIUS * scale + stroke / 2
    cx, cy = point(CENTER, CENTER)
    draw.ellipse(
        (cx - outer, cy - outer, cx + outer, cy + outer),
        outline=colors["movieq_mark"],
        width=round(stroke),
    )
    tail_color = colors["movieq_mark_tail"]
    start, end = point(*TAIL_START), point(*TAIL_END)
    draw.line((start, end), fill=tail_color, width=round(stroke))
    for px, py in (start, end):
        radius = stroke / 2
        draw.ellipse((px - radius, py - radius, px + radius, py + radius), fill=tail_color)


def compose_tile(canvas_size, mark_size, colors, font=None):
    width, height = canvas_size
    art = Image.new("RGBA", canvas_size, colors["movieq_icon_background"])
    mark = Image.new("RGBA", canvas_size)
    # The tail shifts the visible bounds slightly away from the ring center.
    left = CENTER - RADIUS - STROKE / 2
    right = TAIL_END[0] + STROKE / 2
    top = left
    bottom = TAIL_END[1] + STROKE / 2
    mark_width = (right - left) * mark_size / VIEWPORT
    wordmark = "movieQ"
    word_bounds = font.getbbox(wordmark) if font else (0, 0, 0, 0)
    space = 38 if font else 0
    left_edge = (width - mark_width - space - (word_bounds[2] - word_bounds[0])) / 2
    draw_mark(
        mark,
        left_edge - left * mark_size / VIEWPORT,
        height / 2 - (top + bottom) * mark_size / (2 * VIEWPORT),
        mark_size,
        colors,
    )

    glow = mark.getchannel("A").filter(ImageFilter.GaussianBlur(radius=mark_size / 10))
    glow_layer = Image.new("RGBA", canvas_size, "#50BCFF")
    glow_layer.putalpha(glow.point(lambda value: round(value * 0.36)))
    art.alpha_composite(glow_layer)
    art.alpha_composite(mark)
    if font:
        ImageDraw.Draw(art).text(
            (left_edge + mark_width + space - word_bounds[0],
             height / 2 - (word_bounds[1] + word_bounds[3]) / 2),
            wordmark, font=font, fill="#F2F6FF",
        )
    return art.convert("RGB")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--font", default="C:/Windows/Fonts/segoeuib.ttf",
                        help="wordmark font file (Segoe UI Bold by default)")
    args = parser.parse_args()
    font = ImageFont.truetype(args.font, 116)
    colors = {node.attrib["name"]: node.text for node in ElementTree.parse(RES / "values/colors.xml").getroot()}

    export_vector()
    icon = compose_tile((640, 640), 510, colors)
    banner = compose_tile((1280, 720), 254, colors, font)
    for density, icon_side, banner_size in DENSITIES:
        directory = RES / f"mipmap-{density}"
        icon.resize((icon_side, icon_side), Image.Resampling.LANCZOS).save(
            directory / "movieq_launcher.png", optimize=True,
        )
        banner.resize(banner_size, Image.Resampling.LANCZOS).save(
            directory / "movieq_tv_banner.png", optimize=True,
        )


if __name__ == "__main__":
    main()
