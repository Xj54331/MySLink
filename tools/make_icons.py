#!/usr/bin/env python3
"""从 docs/icon-source.png 生成 Android 自适应图标与旧版图标。

为什么要脚本而不是手工导出：图标有 5 个密度 × 2 种圆形，还有 store 用的 512。
手改一次就再也对不上了，改设计稿时重跑一遍即可。

自适应图标的几何：
  - 画布 108×108dp，系统可裁成圆形 / 方圆 / 圆角方
  - 圆形蒙版的直径是 72dp（半径 36dp），蒙版外的内容会被裁掉
  - 官方安全区是直径 66dp 的圆（半径 33dp）
  本图标的「最外侧信号弧」在右上 45°，是内容的最远点，所以按**最大半径**
  缩放，保证任何蒙版下都不被切掉。

用法：
    python tools/make_icons.py
"""

from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "docs" / "icon-source.png"
RES = ROOT / "app" / "src" / "main" / "res"

BACKGROUND = (0x20, 0x21, 0x24, 255)

# 自适应前景：内容最大半径占画布半径的比例（36dp 为可见半径，留 1dp 余量）
FOREGROUND_RADIUS_DP = 35.0
CANVAS_DP = 108.0

# 旧版图标（48~192px）：系统不再裁切，可以铺得满一些
LEGACY_INSET = 0.16  # 每侧留白占边长的比例

DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}

LEGACY_SIZES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def load_art() -> Image.Image:
    """裁掉透明边距。

    用 alpha > 16 而不是 > 0：导出图里有极淡的压缩噪点，
    按 > 0 裁会把内容框撑大一圈，图标就会显得小。
    """
    art = Image.open(SRC).convert("RGBA")
    solid = art.getchannel("A").point(lambda v: 255 if v > 16 else 0)
    box = solid.getbbox()
    if box is None:
        raise SystemExit("icon-source.png 是空图")
    return art.crop(box)


def max_radius(art: Image.Image) -> float:
    """内容上离中心最远的像素到中心的距离（用来定安全区）。"""
    w, h = art.size
    cx, cy = w / 2.0, h / 2.0
    alpha = art.getchannel("A")
    return max(
        ((x - cx) ** 2 + (y - cy) ** 2) ** 0.5
        for y in range(h)
        for x in range(w)
        if alpha.getpixel((x, y)) > 16
    )


def scaled(art: Image.Image, target_radius_px: float, radius_px: float) -> Image.Image:
    k = target_radius_px / radius_px
    size = (max(1, round(art.width * k)), max(1, round(art.height * k)))
    return art.resize(size, Image.LANCZOS)


def paste_center(canvas: Image.Image, art: Image.Image) -> None:
    x = (canvas.width - art.width) // 2
    y = (canvas.height - art.height) // 2
    canvas.alpha_composite(art, (x, y))


def make_foreground(art: Image.Image, radius_px: float, canvas_px: int) -> Image.Image:
    canvas = Image.new("RGBA", (canvas_px, canvas_px), (0, 0, 0, 0))
    target = canvas_px * (FOREGROUND_RADIUS_DP / CANVAS_DP)
    paste_center(canvas, scaled(art, target, radius_px))
    return canvas


def make_legacy(art: Image.Image, radius_px: float, size_px: int, round_mask: bool) -> Image.Image:
    canvas = Image.new("RGBA", (size_px, size_px), BACKGROUND)
    inner = size_px * (1 - 2 * LEGACY_INSET) / 2
    paste_center(canvas, scaled(art, inner, radius_px))

    mask = Image.new("L", (size_px, size_px), 0)
    draw = ImageDraw.Draw(mask)
    if round_mask:
        draw.ellipse((0, 0, size_px - 1, size_px - 1), fill=255)
    else:
        r = size_px * 0.2
        draw.rounded_rectangle((0, 0, size_px - 1, size_px - 1), radius=r, fill=255)

    out = Image.new("RGBA", (size_px, size_px), (0, 0, 0, 0))
    out.paste(canvas, (0, 0), mask)
    return out


def main() -> None:
    art = load_art()
    radius = max_radius(art)
    print(f"art {art.width}x{art.height}, max radius {radius:.1f}")

    for name, scale in DENSITIES.items():
        d = RES / f"mipmap-{name}"
        d.mkdir(parents=True, exist_ok=True)
        canvas_px = round(CANVAS_DP * scale)
        make_foreground(art, radius, canvas_px).save(d / "ic_launcher_foreground.png")
        print(f"  foreground {name}: {canvas_px}px")

        legacy_px = LEGACY_SIZES[name]
        make_legacy(art, radius, legacy_px, round_mask=False).save(
            d / "ic_launcher.webp", lossless=True
        )
        make_legacy(art, radius, legacy_px, round_mask=True).save(
            d / "ic_launcher_round.webp", lossless=True
        )
        print(f"  legacy {name}: {legacy_px}px")

    # 商店 / 文档用：无圆角，铺得满一点
    store = Image.new("RGBA", (512, 512), BACKGROUND)
    paste_center(store, scaled(art, 512 * 0.40, radius))
    store.convert("RGB").save(ROOT / "docs" / "icon-512.png")

    # 蒙版预览：确认圆形 / 方圆 / 圆角方都不会切到信号弧
    preview = Image.new("RGBA", (3 * 160 + 40, 160 + 20), (245, 247, 246, 255))
    shapes = ["circle", "squircle", "rounded"]
    for i, shape in enumerate(shapes):
        canvas_px = 432
        fg = make_foreground(art, radius, canvas_px)
        bg = Image.new("RGBA", (canvas_px, canvas_px), BACKGROUND)
        bg.alpha_composite(fg)
        # 系统实际只显示中间 72/108
        visible = round(canvas_px * 72 / 108)
        off = (canvas_px - visible) // 2
        core = bg.crop((off, off, off + visible, off + visible)).resize((140, 140), Image.LANCZOS)
        mask = Image.new("L", (140, 140), 0)
        md = ImageDraw.Draw(mask)
        if shape == "circle":
            md.ellipse((0, 0, 139, 139), fill=255)
        elif shape == "squircle":
            md.rounded_rectangle((0, 0, 139, 139), radius=42, fill=255)
        else:
            md.rounded_rectangle((0, 0, 139, 139), radius=24, fill=255)
        cell = Image.new("RGBA", (140, 140), (0, 0, 0, 0))
        cell.paste(core, (0, 0), mask)
        preview.alpha_composite(cell, (20 + i * 160, 10))
    preview.convert("RGB").save(ROOT / "docs" / "icon-masks.png")

    print("done")


if __name__ == "__main__":
    main()
