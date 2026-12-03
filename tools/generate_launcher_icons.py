#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把设计稿生成 Android 启动器图标资源（两套，可切换）。

用法（在工程根目录执行）：
    python tools/generate_launcher_icons.py
    python tools/generate_launcher_icons.py --v <icon2.png> --umbrella <icon1.png>

输入
  design/launcher/icon-v.png        极简 V / 勾形（原名 icon2.png）
  design/launcher/icon-umbrella.png 雨伞四叶草（原名 icon1.png）

输出（每张设计稿 × 5 个密度）
  mipmap-*/ic_launcher_<name>.png            传统方形图标 48dp
  mipmap-*/ic_launcher_<name>_round.png      圆形图标 48dp（圆外透明）
  mipmap-*/ic_launcher_<name>_background.png 自适应图标背景层 108dp（满幅图案）
  mipmap-anydpi-v26/ic_launcher_<name>[_round].xml 自适应图标定义
  drawable-nodpi/app_icon_preview_<name>.png 设置弹层里的预览图 192px

弹层为什么另要一份预览 PNG：API 26+ 上 `R.mipmap.ic_launcher_<name>` 会被
mipmap-anydpi-v26 的 adaptive-icon XML 覆盖，Compose 的 painterResource 只吃
PNG / VectorDrawable，喂 XML 会直接抛 IllegalArgumentException。

为什么自适应图标的「图案」放在 background 而不是 foreground
  这两张稿都是满幅构成（V 形斜带 / 雨伞 + 四叶草铺到边），不是「底色 + 中间一个
  小 logo」。Android 8+ 的 adaptive-icon 会把两层按 108dp 画布绘制、再用启动器
  遮罩裁到中间 66dp 的圆里：
    · 若把图案当 foreground 并按常规缩到 64%，四周会露出一圈纯色底，
      原来的斜带被切断，两张稿都不成立；
    · 放进 background 则图案完整铺满，遮罩只切掉四个角，中心主体（V 尖 / 伞面）
      完整保留，和传统方形图标看起来是同一张图。
  foreground 因此用一张全透明 shape。不设 monochrome：这套绿/黑构成做不出
  可读的单色剪影，让 Android 13+ 主题图标回退到彩色版本更诚实。

依赖：Pillow、numpy（仅裁白边时用于找边界）。
"""
from __future__ import annotations

import argparse
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app" / "src" / "main" / "res"

DENSITY = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}
LEGACY_DP = 48
ADAPTIVE_DP = 108

ICONS = {
    "v": ("极简 V", "icon-v.png"),
    "umbrella": ("雨伞四叶草", "icon-umbrella.png"),
}

ADAPTIVE_XML = """<?xml version="1.0" encoding="utf-8"?>
<!--
  {label}：自适应启动器图标。
  图案铺满 108dp 的 background，foreground 全透明 —— 原因见
  tools/generate_launcher_icons.py 的文件头。不设 monochrome。
-->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_{name}_background" />
    <foreground android:drawable="@drawable/ic_launcher_transparent" />
</adaptive-icon>
"""


def trim_white_border(src: Path) -> Image.Image:
    """裁掉设计稿四周的白边，返回 RGBA 正方形。"""
    image = Image.open(src).convert("RGBA")
    pixels = np.asarray(image)
    rgb = pixels[:, :, :3]
    mask = rgb.min(axis=2) < 245  # 近白（含纯白）都算边框
    ys, xs = np.nonzero(mask)
    if len(xs) == 0:
        raise ValueError(f"{src}: 整张图都是白的？")
    left, right = int(xs.min()), int(xs.max()) + 1
    top, bottom = int(ys.min()), int(ys.max()) + 1
    width, height = right - left, bottom - top
    side = max(width, height)
    cx, cy = (left + right) / 2, (top + bottom) / 2
    box = (
        int(round(cx - side / 2)),
        int(round(cy - side / 2)),
        int(round(cx + side / 2)),
        int(round(cy + side / 2)),
    )
    # 越界时用白底补齐，避免 Pillow 的 crop 直接填黑
    canvas = Image.new("RGBA", (side, side), (255, 255, 255, 255))
    cropped = image.crop((max(0, box[0]), max(0, box[1]), box[2], box[3]))
    canvas.paste(cropped, (max(0, -box[0]), max(0, -box[1])))
    print(f"  {src.name}: {image.size} -> 裁边后 {side}x{side} (bbox {left},{top},{right},{bottom})")
    return canvas


def square(source: Image.Image, px: int) -> Image.Image:
    return source.resize((px, px), Image.LANCZOS)


def round_icon(source: Image.Image, px: int) -> Image.Image:
    """圆形图标：4 倍超采样画 alpha 蒙版，边缘才不会锯齿。"""
    scale = 4
    big = source.resize((px * scale, px * scale), Image.LANCZOS).convert("RGBA")
    mask = Image.new("L", (px * scale, px * scale), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, px * scale - 1, px * scale - 1), fill=255)
    mask = mask.resize((px, px), Image.LANCZOS)
    big = big.resize((px, px), Image.LANCZOS)
    big.putalpha(mask)
    return big


def main() -> None:
    parser = argparse.ArgumentParser()
    for name, (_, default_file) in ICONS.items():
        parser.add_argument(f"--{name}", type=Path, default=ROOT / "design" / "launcher" / default_file)
    args = parser.parse_args()

    sources = {"v": args.v, "umbrella": args.umbrella}

    for name, (label, _) in ICONS.items():
        src = sources[name]
        if not src.exists():
            raise SystemExit(f"缺少设计稿：{src}\n可先用 --{name} 指定路径。")
        print(f"[{label}]")
        image = trim_white_border(src)

        for density, scale in DENSITY.items():
            folder = RES / f"mipmap-{density}"
            folder.mkdir(parents=True, exist_ok=True)
            legacy_px = int(LEGACY_DP * scale)
            adaptive_px = int(ADAPTIVE_DP * scale)
            square(image, legacy_px).save(folder / f"ic_launcher_{name}.png", optimize=True)
            round_icon(image, legacy_px).save(folder / f"ic_launcher_{name}_round.png", optimize=True)
            square(image, adaptive_px).save(
                folder / f"ic_launcher_{name}_background.png", optimize=True
            )

        nodpi = RES / "drawable-nodpi"
        nodpi.mkdir(parents=True, exist_ok=True)
        square(image, 192).save(nodpi / f"app_icon_preview_{name}.png", optimize=True)

        anydpi = RES / "mipmap-anydpi-v26"
        anydpi.mkdir(parents=True, exist_ok=True)
        xml = ADAPTIVE_XML.format(label=label, name=name)
        (anydpi / f"ic_launcher_{name}.xml").write_text(xml, encoding="utf-8")
        (anydpi / f"ic_launcher_{name}_round.xml").write_text(xml, encoding="utf-8")

    transparent = RES / "drawable" / "ic_launcher_transparent.xml"
    transparent.parent.mkdir(parents=True, exist_ok=True)
    transparent.write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<!-- 自适应图标的空前景：图案整张放在 background，见生成脚本文件头。 -->\n"
        '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '    android:shape="rectangle">\n'
        '    <solid android:color="@android:color/transparent" />\n'
        "</shape>\n",
        encoding="utf-8",
    )
    print("完成：两套图标 × 5 密度，以及 4 个自适应图标定义。")


if __name__ == "__main__":
    main()
