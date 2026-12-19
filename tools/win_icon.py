# Draws the MovieRoom icon: a red screen with a white play button above three white people on a blue couch.
#   python tools/make_icon.py            (needs: pip install cairocffi pillow)
# Writes MovieRoom/app.ico (16-256 px) and docs/icon-256.png. Sizes up to 24 px leave out the people so they stay sharp.
import os, io
import cairocffi as cairo
try:
    from PIL import Image
except ImportError:
    Image = None

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

def rgb(h):
    return tuple(int(h[i:i + 2], 16) / 255 for i in (1, 3, 5))

RED, WHITE = "#EF4444", "#FFFFFF"
BACK, HIGH, SEAT, ARMS = "#2563EB", "#60A5FA", "#1E40AF", "#1E3A8A"

def rrect(c, x, y, w, h, r):
    r = min(r, w / 2, h / 2)
    c.new_sub_path()
    c.arc(x + w - r, y + r, r, -1.5708, 0)
    c.arc(x + w - r, y + h - r, r, 0, 1.5708)
    c.arc(x + r, y + h - r, r, 1.5708, 3.14159)
    c.arc(x + r, y + r, r, 3.14159, 4.71239)
    c.close_path()

def fill(c, color, alpha=1.0):
    c.set_source_rgba(*rgb(color), alpha)
    c.fill()

def draw(c, small):
    # screen with a rounded play triangle
    if small:
        rrect(c, 18, 2, 64, 40, 9); fill(c, RED)
        c.move_to(42, 11); c.line_to(42, 33); c.line_to(61, 22); c.close_path()
    else:
        rrect(c, 26, 6, 48, 30, 8); fill(c, RED)
        c.move_to(44, 13); c.line_to(44, 29); c.line_to(58, 21); c.close_path()
    c.set_line_join(cairo.LINE_JOIN_ROUND); c.set_line_width(2.5 if small else 1.5)
    c.set_source_rgb(*rgb(WHITE)); c.fill_preserve(); c.stroke()

    if not small:
        # three people (white, thin dark outline so they show on light backgrounds too)
        for cx, cy, r in ((33, 50, 6.5), (50, 46, 7.5), (67, 50, 6.5)):
            c.arc(cx, cy, r, 0, 6.28319)
            c.set_source_rgb(*rgb(WHITE)); c.fill_preserve()
            c.set_line_width(1.5); c.set_source_rgb(*rgb(ARMS)); c.stroke()

    # couch
    top = 50 if small else 52
    rrect(c, 20, top, 60, 20, 8); fill(c, BACK)
    if not small:
        rrect(c, 26, 55, 48, 4, 2); fill(c, HIGH, 0.6)
    rrect(c, 18, 66, 64, 14, 6); fill(c, SEAT)
    rrect(c, 10, 58, 14, 26, 7); fill(c, ARMS)
    rrect(c, 76, 58, 14, 26, 7); fill(c, ARMS)
    rrect(c, 20, 84, 5, 6, 1); fill(c, ARMS)
    rrect(c, 75, 84, 5, 6, 1); fill(c, ARMS)

def render(size):
    surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, size, size)
    c = cairo.Context(surf)
    small = size <= 24
    # the drawing spans x 10..90, y 2..90 of a 100 unit box: centre it
    s = size / 100.0
    c.scale(s, s)
    c.translate(0, 4 if not small else 4)
    draw(c, small)
    buf = io.BytesIO(); surf.write_to_png(buf); buf.seek(0)
    return Image.open(buf).convert("RGBA")

def main():
    sizes = [16, 20, 24, 32, 40, 48, 64, 128, 256]
    imgs = [render(s) for s in sizes]
    out = os.path.join(ROOT, "MovieRoom", "app.ico")
    imgs[-1].save(out, format="ICO", sizes=[(s, s) for s in sizes], append_images=imgs[:-1])
    os.makedirs(os.path.join(ROOT, "docs"), exist_ok=True)
    imgs[-1].save(os.path.join(ROOT, "docs", "icon-256.png"))
    print("wrote", out)

if __name__ == "__main__":
    main()
