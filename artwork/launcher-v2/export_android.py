"""Export generated artwork to Android density variants, without changing the design."""
from pathlib import Path
from PIL import Image

ART = Path(__file__).resolve().parent
RES = ART.parents[1] / "app/src/main/res"
icon = Image.open(ART / "icon-master.png").convert("RGB")
banner = Image.open(ART / "banner-movieq-master.png").convert("RGB")
foreground = Image.open(ART / "foreground-master.png").convert("RGBA")
assert icon.width == icon.height
assert abs(banner.width / banner.height - 16 / 9) < 0.01
assert foreground.getchannel("A").getextrema() == (0, 255), "Foreground needs true transparency"

for density, icon_size, banner_size in [
    ("mdpi", 80, (160, 90)),
    ("hdpi", 120, (240, 135)),
    ("xhdpi", 160, (320, 180)),
    ("xxhdpi", 240, (480, 270)),
    ("xxxhdpi", 320, (640, 360)),
]:
    folder = RES / f"mipmap-{density}"
    folder.mkdir(parents=True, exist_ok=True)
    icon.resize((icon_size, icon_size), Image.Resampling.LANCZOS).save(folder / "rt_launcher_v2.png", optimize=True)
    banner.resize(banner_size, Image.Resampling.LANCZOS).save(folder / "rt_tv_banner_v2.png", optimize=True)

folder = RES / "drawable-nodpi"
folder.mkdir(parents=True, exist_ok=True)
foreground.resize((432, 432), Image.Resampling.LANCZOS).save(folder / "rt_launcher_foreground_v2.png", optimize=True)
print("Exported 5 icon sizes, 5 banner sizes and the transparent adaptive foreground.")
