"""生成一张示例校历图（test-assets/sample-calendar.png）。

输出固定落在**本脚本同目录**：早先这里写死过一个绝对路径，
换台机器就会往一个不存在的位置写，或者干脆报错。
"""
import os

from PIL import Image, ImageDraw, ImageFont

W, H = 1200, 1500
img = Image.new("RGB", (W, H), "white")
d = ImageDraw.Draw(img)

# 字体按平台探测：找不到中文字体就退回 PIL 默认位图字体，
# 至少能出图，不会因为换系统直接崩。
_FONT_CANDIDATES = [
    r"C:\Windows\Fonts\simhei.ttf",
    "/System/Library/Fonts/PingFang.ttc",
    "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
]
font = None
for _path in _FONT_CANDIDATES:
    if os.path.exists(_path):
        font = ImageFont.truetype(_path, 48)
        break
if font is None:
    font = ImageFont.load_default()

lines = [
    "2026-2027学年 秋冬学期校历",
    "开学日期 2026-09-14",
    "第1周 2026-09-14",
    "教学周数 共16周",
    "结束日期 2027-01-03",
]
y = 160
for line in lines:
    d.text((120, y), line, fill="black", font=font)
    y += 180

out_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "sample-calendar.png")
img.save(out_path)
print("saved", out_path)
