"""Generate launcher icons for the Glass Chat WebView shell."""
from PIL import Image, ImageDraw
import os

SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
SS = 4  # supersample factor


def lerp(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(4))


def draw_icon(size):
    s = size * SS
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    # rounded background
    r = int(s * 0.23)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=r, fill=(8, 8, 14, 255))

    # soft purple glow, top-left
    glow = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    gd = ImageDraw.Draw(glow)
    cx, cy, rad = int(s * 0.15), int(s * 0.05), int(s * 0.85)
    steps = 60
    for i in range(steps, 0, -1):
        t = i / steps
        rr = int(rad * t)
        alpha = int(70 * (1 - t) ** 2)
        gd.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=(110, 80, 255, alpha))
    mask = Image.new("L", (s, s), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, s - 1, s - 1], radius=r, fill=255)
    img = Image.composite(Image.alpha_composite(img, glow), img, mask)
    d = ImageDraw.Draw(img)

    # glass bubble with horizontal gradient
    bx0, by0, bx1, by1 = int(s * 0.17), int(s * 0.27), int(s * 0.83), int(s * 0.67)
    br = int(s * 0.16)
    grad = Image.new("RGBA", (bx1 - bx0, by1 - by0))
    gp = grad.load()
    c0, c1 = (124, 92, 255, 255), (200, 107, 255, 255)
    for x in range(bx1 - bx0):
        col = lerp(c0, c1, x / max(1, bx1 - bx0 - 1))
        for y in range(by1 - by0):
            # slight vertical lightening near the top
            k = 0.22 * max(0.0, 1 - y / max(1, by1 - by0 - 1))
            gp[x, y] = lerp(col, (255, 255, 255, 255), k)
    bmask = Image.new("L", grad.size, 0)
    ImageDraw.Draw(bmask).rounded_rectangle([0, 0, grad.size[0] - 1, grad.size[1] - 1], radius=br, fill=255)
    img.paste(grad, (bx0, by0), bmask)

    # tail
    tail = [
        (int(s * 0.42), by1 - int(s * 0.02)),
        (int(s * 0.58), by1 - int(s * 0.02)),
        (int(s * 0.50), by1 + int(s * 0.09)),
    ]
    d.polygon(tail, fill=(156, 96, 255, 255))
    d.rounded_rectangle([bx0, by0, bx1, by1], radius=br, outline=(255, 255, 255, 46), width=max(1, int(s * 0.008)))

    # three dots
    dot_r = int(s * 0.032)
    cy = (by0 + by1) // 2
    for fx in (0.36, 0.50, 0.64):
        x = int(s * fx)
        d.ellipse([x - dot_r, cy - dot_r, x + dot_r, cy + dot_r], fill=(10, 10, 18, 190))

    return img.resize((size, size), Image.LANCZOS)


def main():
    base = os.path.dirname(os.path.abspath(__file__))
    for bucket, size in SIZES.items():
        out_dir = os.path.join(base, "res", f"mipmap-{bucket}")
        os.makedirs(out_dir, exist_ok=True)
        draw_icon(size).save(os.path.join(out_dir, "ic_launcher.png"))
        print(f"mipmap-{bucket}/ic_launcher.png ({size}px)")
    draw_icon(512).save(os.path.join(base, "icon-512.png"))


if __name__ == "__main__":
    main()
