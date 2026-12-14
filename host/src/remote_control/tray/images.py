"""Tray icons, drawn at runtime so no image files are needed."""

from functools import cache

from PIL import Image, ImageDraw

SIZE = 64
SCALE = 4  # draw large, then scale down for smooth edges
CONNECTED = (37, 99, 235)
WAITING = (128, 128, 128)


@cache
def status_icon(connected: bool) -> Image.Image:
    """Round badge with a phone shape: blue if a phone is connected, grey otherwise."""
    s = SIZE * SCALE
    image = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    draw = ImageDraw.Draw(image)
    color = CONNECTED if connected else WAITING
    draw.ellipse((0, 0, s - 1, s - 1), fill=(*color, 255))
    # Phone: white outline with a screen and a home dot
    w, h = s * 0.36, s * 0.58
    left, top = (s - w) / 2, (s - h) / 2
    draw.rounded_rectangle(
        (left, top, left + w, top + h), radius=s * 0.07, fill=(255, 255, 255, 255)
    )
    pad = s * 0.045
    draw.rectangle(
        (left + pad, top + pad * 1.6, left + w - pad, top + h - pad * 3.2), fill=(*color, 255)
    )
    dot = s * 0.028
    cx, cy = s / 2, top + h - pad * 1.6
    draw.ellipse((cx - dot, cy - dot, cx + dot, cy + dot), fill=(*color, 255))
    return image.resize((SIZE, SIZE), Image.Resampling.LANCZOS)
