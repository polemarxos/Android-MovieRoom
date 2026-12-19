# Writes the MovieRoom launcher icon as Android vector drawables (same drawing as the Windows app's icon:
# a red screen with a white play button above three white people on a blue couch), plus docs/icon.png (512 px).
#   python3 tools/make_icon.py        (docs/icon.png needs: pip install cairocffi)
import os
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
RES = os.path.join(ROOT, "app", "src", "main", "res", "drawable")

RED, WHITE = "#EF4444", "#FFFFFF"
BACK, HIGH, SEAT, ARMS = "#2563EB", "#60A5FA", "#1E40AF", "#1E3A8A"
BG = "#111827"

def f(v): return ("%.2f" % v).rstrip("0").rstrip(".")

def rrect(x, y, w, h, r):
    r = min(r, w / 2, h / 2)
    return (f"M{f(x + r)},{f(y)} H{f(x + w - r)} A{f(r)},{f(r)} 0 0 1 {f(x + w)},{f(y + r)} V{f(y + h - r)} "
            f"A{f(r)},{f(r)} 0 0 1 {f(x + w - r)},{f(y + h)} H{f(x + r)} A{f(r)},{f(r)} 0 0 1 {f(x)},{f(y + h - r)} "
            f"V{f(y + r)} A{f(r)},{f(r)} 0 0 1 {f(x + r)},{f(y)} Z")

def circle(cx, cy, r):
    return f"M{f(cx - r)},{f(cy)} A{f(r)},{f(r)} 0 1 1 {f(cx + r)},{f(cy)} A{f(r)},{f(r)} 0 1 1 {f(cx - r)},{f(cy)} Z"

def shapes():
    s = []   # (path, fill, alpha, stroke, strokeWidth)
    s.append((rrect(26, 6, 48, 30, 8), RED, 1, None, 0))
    s.append(("M44,13 L44,29 L58,21 Z", WHITE, 1, WHITE, 1.5))
    for cx, cy, r in ((33, 50, 6.5), (50, 46, 7.5), (67, 50, 6.5)):
        s.append((circle(cx, cy, r), WHITE, 1, ARMS, 1.5))
    s.append((rrect(20, 52, 60, 20, 8), BACK, 1, None, 0))
    s.append((rrect(26, 55, 48, 4, 2), HIGH, 0.6, None, 0))
    s.append((rrect(18, 66, 64, 14, 6), SEAT, 1, None, 0))
    s.append((rrect(10, 58, 14, 26, 7), ARMS, 1, None, 0))
    s.append((rrect(76, 58, 14, 26, 7), ARMS, 1, None, 0))
    s.append((rrect(20, 84, 5, 6, 1), ARMS, 1, None, 0))
    s.append((rrect(75, 84, 5, 6, 1), ARMS, 1, None, 0))
    return s

def vector(name, scale, tx, ty, mono=False):
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="108dp" android:height="108dp"',
           '    android:viewportWidth="108" android:viewportHeight="108">',
           f'    <group android:scaleX="{f(scale)}" android:scaleY="{f(scale)}" android:translateX="{f(tx)}" android:translateY="{f(ty)}">']
    for p, fill, alpha, stroke, sw in shapes():
        if mono:
            fill, alpha, stroke = "#FFFFFF", 1, None
        attrs = f'android:pathData="{p}" android:fillColor="{fill}"'
        if alpha != 1: attrs += f' android:fillAlpha="{alpha}"'
        if stroke: attrs += f' android:strokeColor="{stroke}" android:strokeWidth="{sw}" android:strokeLineJoin="round"'
        out.append(f'        <path {attrs} />')
    out.append('    </group>')
    out.append('</vector>')
    open(os.path.join(RES, name), "w").write("\n".join(out) + "\n")

def main():
    os.makedirs(RES, exist_ok=True)
    # the drawing spans x 10..90, y 6..94 (after the Windows icon's +4 shift); fit it into the 66 dp safe zone
    scale = 0.72
    cx, cy = 50, 52
    vector("ic_launcher_foreground.xml", scale, 54 - cx * scale, 54 - cy * scale)
    vector("ic_launcher_monochrome.xml", scale, 54 - cx * scale, 54 - cy * scale, mono=True)
    open(os.path.join(RES, "ic_launcher_background.xml"), "w").write(
        '<?xml version="1.0" encoding="utf-8"?>\n<shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">\n'
        f'    <solid android:color="{BG}" />\n</shape>\n')
    try:
        import cairocffi as cairo
        size = 512
        surf = cairo.ImageSurface(cairo.FORMAT_ARGB32, size, size)
        c = cairo.Context(surf)
        k = size / 108.0
        c.scale(k, k)
        c.arc(54, 54, 54, 0, 6.28319); c.set_source_rgb(0x11 / 255, 0x18 / 255, 0x27 / 255); c.fill()
        c.translate(54 - cx * scale * 1.18, 54 - cy * scale * 1.18); c.scale(scale * 1.18, scale * 1.18)
        import importlib.util, sys
        spec = importlib.util.spec_from_file_location("win", os.path.join(HERE, "win_icon.py"))
        if os.path.exists(spec.origin):
            m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m)
            c.translate(0, 4); m.draw(c, False)
        os.makedirs(os.path.join(ROOT, "docs"), exist_ok=True)
        surf.write_to_png(os.path.join(ROOT, "docs", "icon.png"))
    except ImportError:
        pass
    print("icon written")

if __name__ == "__main__":
    main()
