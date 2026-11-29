"""Pixel icons for Android's media controls (notification, lock screen, Now Bar), cut from the
skin's own buttons: the light glyph of each button becomes a white mask, scaled up with no
smoothing. Android tints these itself. Run from the repo root after changing the buttons.

Every icon sits on the same 16 x 16 grid at the same scale, so one skin pixel is the same size
on every button of the phone's player (they used to differ: thick arrows next to a thin heart)."""
import os
from PIL import Image

FRAME = {(31, 33, 35), (52, 54, 59), (88, 91, 99)}
OUT = "android/app/src/main/res/drawable-nodpi/"
GRID = 16  # skin pixels across (the widest glyphs, shuffle and repeat, are 16)
K = 6      # screen pixels per skin pixel in the PNG (Android scales the whole icon the same way)


def glyph(name):
    im = Image.open(f"skin/{name}.png").convert("RGBA")
    w, h = im.size
    # skip the bevel round the edge; keep the glyph inside
    pts = [(x, y) for x in range(2, w - 2) for y in range(2, h - 2) if im.getpixel((x, y))[3] and im.getpixel((x, y))[:3] not in FRAME]
    xs = [p[0] for p in pts]; ys = [p[1] for p in pts]
    x0, y0 = min(xs), min(ys)
    return {(x - x0, y - y0) for x, y in pts}, max(xs) - x0 + 1, max(ys) - y0 + 1


def outline(pts):
    """Only the edge of a filled shape (the heart that isn't on yet)."""
    return {(x, y) for x, y in pts if not all(n in pts for n in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)))}


def save(name, pts, gw, gh, bar=False):
    extra = 3 if bar else 0
    im = Image.new("RGBA", (GRID, GRID), (0, 0, 0, 0))
    ox, oy = (GRID - gw) // 2, (GRID - gh - extra) // 2
    for x, y in pts:
        im.putpixel((ox + x, oy + y), (255, 255, 255, 255))
    if bar:  # "on": a small bar under the glyph
        for x in range(GRID // 2 - 2, GRID // 2 + 2):
            im.putpixel((x, oy + gh + 2), (255, 255, 255, 255))
    im.resize((GRID * K, GRID * K), Image.NEAREST).save(OUT + name + ".png")


os.makedirs(OUT, exist_ok=True)
for b in ["play", "pause", "next", "prev", "shuffle", "repeat"]:
    p, w, h = glyph("btn_" + b)
    save("ic_px_" + b, p, w, h)
    if b in ("shuffle", "repeat"):
        save("ic_px_" + b + "_on", p, w, h, bar=True)
# heart: an outline until the song is liked, then filled
p, w, h = glyph("btn_like")
save("ic_px_heart", outline(p), w, h)
save("ic_px_heart_on", p, w, h)
# + / -: add to the playlist, take out of it
p, w, h = glyph("btn_add")
save("ic_px_plus", p, w, h)
p, w, h = glyph("btn_remove")
save("ic_px_minus", p, w, h)
print("done")
