"""Draws the Obsi ecosystem banner and the small icons for the README table.

    python tools/ecosystem/banner.py            writes docs/ecosystem/banner.png and icons/*.png
    python tools/ecosystem/banner.py --check    also writes a light and a dark GitHub mock-up to look at

The app icons are the real launcher icons, drawn by tools/icons/icon.html. The plugins get a smaller round
mark in the same glass. Everything is laid out in banner.html with the apps' own fonts, then Chrome takes a
picture at twice the size, so it is sharp on any screen. Needs Chrome and Pillow.
"""
import base64
import json
import os
import subprocess
import sys
import tempfile

from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
CORE = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(CORE, "docs", "ecosystem")
CHROME = r"C:\Program Files\Google\Chrome\Application\chrome.exe"
sys.path.insert(0, os.path.join(CORE, "tools", "icons"))
import render  # noqa: E402  the icon maker: render.shot(app, "tile", px, out)

W, H, SCALE = 880, 500, 2


def b64(path):
    with open(path, "rb") as f:
        return base64.b64encode(f.read()).decode()


def font_url(name):
    return "file:///" + os.path.join(CORE, "src", "main", "res", "font", name).replace("\\", "/")


def chrome_shot(html_path, out, width, height, scale):
    """Chrome's page is shorter than its window, so the window is taller and the picture is cropped."""
    subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars", f"--force-device-scale-factor={scale}",
                    "--default-background-color=00000000", f"--window-size={width + 64},{height + 200}",
                    "--virtual-time-budget=2000", f"--screenshot={out}", "file:///" + html_path.replace("\\", "/")],
                   check=True, capture_output=True)
    im = Image.open(out).convert("RGBA").crop((0, 0, width * scale, height * scale))
    if im.getchannel("A").getbbox() is None:
        raise SystemExit("Chrome drew nothing.")
    return im


def main():
    check = "--check" in sys.argv
    os.makedirs(os.path.join(OUT, "icons"), exist_ok=True)
    tmp = tempfile.mkdtemp()
    members = json.load(open(os.path.join(HERE, "members.json"), encoding="utf-8"))

    # The real app icons.
    icons = {}
    for m in members["apps"]:
        p = os.path.join(tmp, m["mark"] + ".png")
        tile = render.shot(m["mark"], "tile", 256, p)
        tile.save(p)
        icons[m["id"]] = b64(p)
        tile.resize((96, 96), Image.LANCZOS).save(os.path.join(OUT, "icons", m["id"] + ".png"), optimize=True)
        tile.save(os.path.join(OUT, "icons", m["id"] + "-large.png"), optimize=True)  # for the top of a README

    page = open(os.path.join(HERE, "banner.html"), encoding="utf-8").read()
    data = {"apps": members["apps"], "plugins": members["plugins"], "icons": icons}
    page = (page.replace("__DATA__", json.dumps(data))
                .replace("__BRICOLAGE__", font_url("bricolage.ttf"))
                .replace("__ATKINSON__", font_url("atkinson_regular.ttf"))
                .replace("__ATKINSON_BOLD__", font_url("atkinson_bold.ttf")))

    def draw(mode, w, h, scale, out):
        path = os.path.join(tmp, f"banner_{mode}.html")
        with open(path, "w", encoding="utf-8") as f:
            f.write(page.replace("__MODE__", mode))
        return chrome_shot(path, out, w, h, scale)

    banner = draw("banner", W, H, SCALE, os.path.join(tmp, "banner.png"))
    banner.save(os.path.join(OUT, "banner.png"), optimize=True)

    # The plugin marks, one at a time, for the table.
    for m in members["plugins"]:
        im = draw("mark:" + m["id"], 48, 48, 2, os.path.join(tmp, m["id"] + ".png"))
        im.save(os.path.join(OUT, "icons", m["id"] + ".png"), optimize=True)
        im = draw("mark:" + m["id"], 48, 48, 4, os.path.join(tmp, m["id"] + "-large.png"))
        im.save(os.path.join(OUT, "icons", m["id"] + "-large.png"), optimize=True)
    print("banner and icons written to", OUT)

    if check:
        for name, bg in (("light", (255, 255, 255, 255)), ("dark", (13, 17, 23, 255))):
            pad = 64
            mock = Image.new("RGBA", (banner.width + pad * 2, banner.height + pad * 2), bg)
            mock.alpha_composite(banner, (pad, pad))
            out = os.path.join(tmp, f"check_{name}.png")
            mock.save(out)
            print("look at", out)


if __name__ == "__main__":
    main()
