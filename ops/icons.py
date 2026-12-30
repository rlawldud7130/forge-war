"""Draws the app and web icons from one list of paths, all original shapes on a 48 unit canvas.

    python ops/icons.py

Writes android/.../drawable/g_*.xml and web/icons.svg. Edit the paths here, not in the outputs."""

from math import cos, pi, sin
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
INK = "#0B0F14"


def poly(points):
    return "M" + "L".join(f"{x:.1f} {y:.1f}" for x, y in points) + "Z"


def star(cx, cy, r, inner=0.48, n=5):
    return poly(
        [
            (
                cx + (r if i % 2 == 0 else r * inner) * sin(i * pi / n),
                cy - (r if i % 2 == 0 else r * inner) * cos(i * pi / n),
            )
            for i in range(n * 2)
        ]
    )


def circle(cx, cy, r):
    return f"M{cx - r} {cy}A{r} {r} 0 1 0 {cx + r} {cy}A{r} {r} 0 1 0 {cx - r} {cy}Z"


def ellipse(cx, cy, a, b):
    return f"M{cx - a} {cy}A{a} {b} 0 1 0 {cx + a} {cy}A{a} {b} 0 1 0 {cx - a} {cy}Z"


def gear():
    pts = []
    for i in range(8):
        a = i * pi / 4
        for d, r in ((-0.27, 14), (-0.17, 19.5), (0.17, 19.5), (0.27, 14)):
            pts.append((24 + r * sin(a + d), 24 - r * cos(a + d)))
    return poly(pts)


# name: [(path, fill, stroke width)]
ICONS = {
    "ticket": [
        ("M5 14H43V20A4.5 4.5 0 0 0 43 29V35H5V29A4.5 4.5 0 0 0 5 20Z", "#2FD14A", 3),
        ("M12 17V20M12 23V26M12 29V32", None, 2),
        (star(27, 24.5, 8), "#FFF3C4", 2),
    ],
    "mount": [
        ("M20 20H28V39A4 4 0 0 1 20 39Z", "#F2A33C", 3),
        ("M28 31H35V37H28Z", "#F2A33C", 3),
        (circle(14.5, 14, 9), "#FFB74A", 3),
        (circle(33.5, 14, 9), "#FFB74A", 3),
        (circle(14.5, 14, 3.5), "#FFFFFF", 2.5),
        (circle(33.5, 14, 3.5), "#FFFFFF", 2.5),
    ],
    "pet": [
        (ellipse(9.5, 22, 4.5, 6), "#FFC98A", 2.6),
        (ellipse(18.5, 11.5, 4.8, 6.5), "#FFC98A", 2.6),
        (ellipse(29.5, 11.5, 4.8, 6.5), "#FFC98A", 2.6),
        (ellipse(38.5, 22, 4.5, 6), "#FFC98A", 2.6),
        ("M24 21C31 21 38 30 37 36C36 42 30 41 24 39C18 41 12 42 11 36C10 30 17 21 24 21Z", "#F39A4A", 3),
    ],
    "shoe": [
        ("M9 8H18C14 20 16 32 24 32S34 20 30 8H39C46 26 38 43 24 43S2 26 9 8Z", "#B469FF", 3),
        (circle(11.5, 19, 1.3), "#FFFFFF", 1),
        (circle(36.5, 19, 1.3), "#FFFFFF", 1),
        (circle(14, 31, 1.3), "#FFFFFF", 1),
        (circle(34, 31, 1.3), "#FFFFFF", 1),
    ],
    "egg": [
        ("M8 22L14 16L20 22L25 13L31 21L36 16L40 22C41 35 35 43 24 43S7 35 8 22Z", "#F4F1E6", 3),
        (ellipse(17, 31, 3, 4), "#C9C3AE", 0),
        (ellipse(30, 35, 4, 3), "#C9C3AE", 0),
    ],
    "potion": [
        ("M18 5H30V11H28V18L39 36C41.500 40.500 39 44 34.500 44H13.500C9 44 6.500 40.500 9 36L20 18V11H18Z", "#D9F6FF", 3),
        ("M15.500 29H32.500L36 35.500C38 39 36.500 41 34 41H14C11.500 41 10 39 12 35.500Z", "#34C94E", 0),
        (circle(20, 35, 1.8), "#C9FFD0", 0),
        (circle(27, 32.5, 1.3), "#C9FFD0", 0),
    ],
    "star": [(star(24, 25.5, 21), "#FFC21A", 3)],
    "swords": [
        ("M40 5L41 13L18 36L12 30L35 7Z", "#DCEBF7", 2.8),
        ("M8 5L7 13L30 36L36 30L13 7Z", "#FFFFFF", 2.8),
        ("M9 28L20 39L17 42L6 31Z", "#FFC21A", 2.8),
        ("M39 28L28 39L31 42L42 31Z", "#FFC21A", 2.8),
        ("M10 37L5 42M38 37L43 42", None, 5),
    ],
    "scan": [
        ("M6 15V6H15M33 6H42V15M42 33V42H33M15 42H6V33", None, 4.5),
        ("M11 17H37V21A3.500 3.500 0 0 0 37 28V32H11V28A3.500 3.500 0 0 0 11 21Z", "#2FD14A", 2.8),
        (star(24, 24.8, 5.5), "#FFF3C4", 1.8),
    ],
    "table": [
        ("M9 5H39A3 3 0 0 1 42 8V40A3 3 0 0 1 39 43H9A3 3 0 0 1 6 40V8A3 3 0 0 1 9 5Z", "#FFFFFF", 3),
        ("M9 5H39A3 3 0 0 1 42 8V16H6V8A3 3 0 0 1 9 5Z", "#FFC21A", 3),
        ("M6 25H42M6 34H42M19 16V43", None, 2.4),
    ],
    "gear": [(gear(), "#B9C6D8", 3), (circle(24, 24, 6), "#3D4C63", 3)],
    "clear": [("M14 14L34 34M34 14L14 34", None, 6)],
}


def number(value):
    return f"{value:g}"


def android(paths):
    out = [
        '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="48dp"'
        ' android:height="48dp" android:viewportWidth="48" android:viewportHeight="48">'
    ]
    for path, fill, width in paths:
        extra = f' android:fillColor="{fill}"' if fill else ""
        if width:
            extra += (
                f' android:strokeColor="{INK}" android:strokeWidth="{number(width)}"'
                ' android:strokeLineJoin="round" android:strokeLineCap="round"'
            )
        out.append(f'    <path android:pathData="{path}"{extra}/>')
    return "\n".join([*out, "</vector>", ""])


def web():
    out = ['<svg xmlns="http://www.w3.org/2000/svg">']
    for name, paths in ICONS.items():
        body = "".join(
            f'<path d="{p}" fill="{f or "none"}"'
            + (
                f' stroke="{INK}" stroke-width="{number(w)}" stroke-linejoin="round" stroke-linecap="round"'
                if w
                else ""
            )
            + "/>"
            for p, f, w in paths
        )
        out.append(f'<symbol id="{name}" viewBox="0 0 48 48">{body}</symbol>')
    return "\n".join([*out, "</svg>", ""])


if __name__ == "__main__":
    folder = ROOT / "android/app/src/main/res/drawable"
    for name, paths in ICONS.items():
        (folder / f"g_{name}.xml").write_text(android(paths), encoding="utf8", newline="\n")
    (ROOT / "web/icons.svg").write_text(web(), encoding="utf8", newline="\n")
