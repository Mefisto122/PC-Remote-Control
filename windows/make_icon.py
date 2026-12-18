#!/usr/bin/env python3
"""Generate the PC Remote Control application icon (app.ico) and logo (logo.png).

Requires Pillow. Usage: python make_icon.py
"""
from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw


def lerp(a: int, b: int, t: float) -> int:
    return int(round(a + (b - a) * t))


def make_logo(size: int = 512) -> Image.Image:
    scale = 4
    s = size * scale
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    # Diagonal gradient background
    grad = Image.new("RGBA", (s, s))
    px = grad.load()
    start, end = (79, 140, 255), (123, 92, 255)
    for y in range(s):
        for x in range(0, s, 1):
            t = (x + y) / float(2 * s - 2)
            px[x, y] = (lerp(start[0], end[0], t), lerp(start[1], end[1], t), lerp(start[2], end[2], t), 255)
    mask = Image.new("L", (s, s), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, s - 1, s - 1], radius=int(s * 0.22), fill=255)
    img.paste(grad, (0, 0), mask)

    d = ImageDraw.Draw(img)
    u = s / 108.0  # drawing units based on the 108-unit adaptive icon grid

    def box(x0, y0, x1, y1, r, fill):
        d.rounded_rectangle([x0 * u, y0 * u, x1 * u, y1 * u], radius=r * u, fill=fill)

    # Monitor body, screen, stand
    box(24, 28, 84, 70, 6, (255, 255, 255, 255))
    box(29, 33, 79, 65, 3, (14, 23, 51, 255))
    box(49, 70, 59, 77, 0, (255, 255, 255, 255))
    box(37, 77, 71, 82, 2.5, (255, 255, 255, 255))
    # Cursor arrow
    cursor = [(44, 41), (44, 58), (49, 53.6), (52.4, 60.2), (56.2, 58.4), (52.8, 51.8), (59, 51.8)]
    d.polygon([(x * u, y * u) for x, y in cursor], fill=(255, 255, 255, 255))
    # Signal dots
    for cx, cy, r in ((64, 42, 2.6), (70.5, 42, 1.9), (75.5, 42, 1.2)):
        d.ellipse([(cx - r) * u, (cy - r) * u, (cx + r) * u, (cy + r) * u], fill=(124, 224, 255, 255))

    return img.resize((size, size), Image.LANCZOS)


def main() -> None:
    here = Path(__file__).resolve().parent
    logo = make_logo(512)
    logo.save(here / "app.ico", format="ICO", sizes=[(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (16, 16)])
    docs = here.parent / "docs"
    docs.mkdir(exist_ok=True)
    logo.resize((256, 256), Image.LANCZOS).save(docs / "logo.png")
    logo.resize((108, 108), Image.LANCZOS).save(here / "logo-small.png")
    print("Generated:", here / "app.ico", docs / "logo.png")


if __name__ == "__main__":
    main()
