"""生成 Windows 客户端所需的图标资源（应用图标 + 界面小图标）。

运行：
    python tools/generate_icons.py

输出：
    windows-client/assets/icon.png      256x256 应用图标
    windows-client/assets/icon.ico      多尺寸 Windows 图标（打包 exe 用）
    windows-client/assets/icons/*.png   24x24 界面图标
    docs/assets/app-icon.png            GitHub Pages 站点图标
"""

from pathlib import Path

from PIL import Image, ImageDraw

BASE_DIR = Path(__file__).resolve().parent.parent
ASSETS_DIR = BASE_DIR / "assets"
ICON_DIR = ASSETS_DIR / "icons"
DOCS_ASSETS_DIR = BASE_DIR.parent / "docs" / "assets"

SUPERSAMPLE = 4
BRAND = (37, 99, 235, 255)
BRAND_LIGHT = (147, 197, 253, 255)


def _gradient_background(size: int) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)
    start = (37, 99, 235)
    end = (99, 102, 241)
    for y in range(size):
        ratio = y / max(size - 1, 1)
        color = tuple(int(start[i] + (end[i] - start[i]) * ratio) for i in range(3))
        draw.line([(0, y), (size, y)], fill=color + (255,))
    return canvas


def build_app_icon(px: int) -> Image.Image:
    size = px * SUPERSAMPLE
    canvas = _gradient_background(size)

    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, size - 1, size - 1), radius=int(size * 0.23), fill=255
    )
    canvas.putalpha(mask)

    glyph = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(glyph)
    stroke = max(int(size * 0.062), 3)
    head = int(size * 0.085)
    white = (255, 255, 255, 255)
    soft = (219, 234, 254, 255)

    top_y = int(size * 0.385)
    bottom_y = int(size * 0.615)
    left_x = int(size * 0.215)
    right_x = int(size * 0.785)

    # 上行箭头（向右）
    draw.line([(left_x, top_y), (right_x - stroke // 2, top_y)], fill=white, width=stroke)
    draw.polygon(
        [
            (right_x, top_y),
            (right_x - head, top_y - head * 0.78),
            (right_x - head, top_y + head * 0.78),
        ],
        fill=white,
    )

    # 下行箭头（向左）
    draw.line([(right_x, bottom_y), (left_x + stroke // 2, bottom_y)], fill=soft, width=stroke)
    draw.polygon(
        [
            (left_x, bottom_y),
            (left_x + head, bottom_y - head * 0.78),
            (left_x + head, bottom_y + head * 0.78),
        ],
        fill=soft,
    )

    canvas.alpha_composite(glyph)
    return canvas.resize((px, px), Image.LANCZOS)


def _draw_glyph(name: str, size: int = 96) -> Image.Image:
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    draw = ImageDraw.Draw(canvas)
    width = 9

    if name == "file":
        draw.rounded_rectangle((22, 10, 74, 86), radius=10, outline=BRAND, width=width)
        for y in (36, 50, 64):
            draw.line([(34, y), (62, y)], fill=BRAND, width=width - 2)
    elif name == "clipboard":
        draw.rounded_rectangle((22, 18, 74, 86), radius=10, outline=BRAND, width=width)
        draw.rounded_rectangle((38, 8, 58, 26), radius=6, fill=BRAND)
        draw.line([(34, 46), (62, 46)], fill=BRAND, width=width - 3)
        draw.line([(34, 62), (54, 62)], fill=BRAND, width=width - 3)
    elif name == "message":
        draw.rounded_rectangle((12, 16, 84, 62), radius=14, outline=BRAND, width=width)
        draw.polygon([(32, 60), (30, 84), (54, 62)], fill=BRAND)
        draw.line([(28, 34), (68, 34)], fill=BRAND, width=width - 3)
        draw.line([(28, 48), (54, 48)], fill=BRAND, width=width - 3)
    elif name == "link":
        draw.line([(18, 48), (58, 48)], fill=BRAND, width=width)
        draw.polygon([(80, 48), (56, 32), (56, 64)], fill=BRAND)
        draw.ellipse((10, 36, 26, 60), fill=BRAND)
    elif name == "unlink":
        draw.line([(26, 26), (70, 70)], fill=BRAND, width=width + 1)
        draw.line([(70, 26), (26, 70)], fill=BRAND, width=width + 1)
    elif name == "search":
        draw.ellipse((12, 12, 62, 62), outline=BRAND, width=width)
        draw.line([(58, 58), (84, 84)], fill=BRAND, width=width + 1)
    elif name == "qr":
        for box in ((12, 12, 40, 40), (56, 12, 84, 40), (12, 56, 40, 84)):
            draw.rounded_rectangle(box, radius=5, outline=BRAND, width=width - 2)
        draw.rounded_rectangle((56, 56, 84, 84), radius=5, fill=BRAND)
    elif name == "play":
        draw.polygon([(28, 14), (82, 48), (28, 82)], fill=BRAND)
    elif name == "stop":
        draw.rounded_rectangle((26, 26, 70, 70), radius=8, fill=BRAND)
    elif name == "folder":
        draw.rounded_rectangle((10, 30, 86, 82), radius=10, outline=BRAND, width=width)
        draw.line([(10, 34), (10, 22), (42, 22), (52, 32)], fill=BRAND, width=width, joint="curve")
    elif name == "open":
        draw.rounded_rectangle((10, 34, 86, 82), radius=10, outline=BRAND, width=width)
        draw.line([(10, 38), (10, 24), (40, 24), (50, 34)], fill=BRAND, width=width, joint="curve")
        draw.polygon([(48, 74), (48, 52), (74, 60), (62, 64), (70, 74)], fill=BRAND)
    elif name == "broom":
        draw.rounded_rectangle((26, 10, 70, 22), radius=6, fill=BRAND)
        draw.rounded_rectangle((32, 24, 64, 86), radius=8, outline=BRAND, width=width)
        draw.line([(34, 44), (62, 44)], fill=BRAND, width=width - 3)
        draw.line([(34, 58), (62, 58)], fill=BRAND, width=width - 3)
    else:
        raise ValueError(f"unknown glyph: {name}")

    return canvas.resize((24, 24), Image.LANCZOS)


def main() -> None:
    ICON_DIR.mkdir(parents=True, exist_ok=True)
    DOCS_ASSETS_DIR.mkdir(parents=True, exist_ok=True)

    app_icon = build_app_icon(256)
    app_icon.save(ASSETS_DIR / "icon.png")
    app_icon.save(
        ASSETS_DIR / "icon.ico",
        sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)],
    )
    build_app_icon(44).save(ICON_DIR / "app.png")
    app_icon.save(DOCS_ASSETS_DIR / "app-icon.png")

    for glyph in (
        "file",
        "clipboard",
        "message",
        "link",
        "unlink",
        "search",
        "qr",
        "play",
        "stop",
        "folder",
        "open",
        "broom",
    ):
        _draw_glyph(glyph).save(ICON_DIR / f"{glyph}.png")

    print("icons generated:", ASSETS_DIR)


if __name__ == "__main__":
    main()
