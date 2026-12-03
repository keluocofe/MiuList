# -*- coding: utf-8 -*-
"""生成一张模拟个人课表截图，供真机 OCR 导入测试。"""
from PIL import Image, ImageDraw, ImageFont
import os

W, H = 1200, 1500
img = Image.new("RGB", (W, H), "white")
d = ImageDraw.Draw(img)

font_path = r"C:\Windows\Fonts\msyh.ttc"
f_day = ImageFont.truetype(font_path, 34)
f_cell = ImageFont.truetype(font_path, 26)
f_room = ImageFont.truetype(font_path, 24)

gutter = 130
col_w = (W - gutter) // 7
row_h = 560
header_h = 90
rows = [("第1-2节", header_h), ("第3-4节", header_h + row_h)]

days = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]
# day index 0..6, row index 0..1 -> lines
cells = {
    (0, 0): ["高等数学", "第1-16周", "王教授", "教二-301"],
    (1, 0): ["程序设计基础", "第1-12周", "张老师", "东1-203"],
    (2, 1): ["大学物理", "第1-8周(单)", "李教授", "西2-504"],
    (3, 1): ["线性代数", "第2-16周(双)", "赵副教授", "紫金港-305"],
}

# header
for i, day in enumerate(days):
    x = gutter + i * col_w + col_w // 2
    d.text((x - 40, 24), day, fill="black", font=f_day)

# row gutter labels + grid
for label, y in rows:
    d.text((20, y + row_h // 2 - 20), label, fill="black", font=f_cell)
    d.line([(gutter, y), (W, y)], fill="gray", width=2)
d.line([(gutter, header_h + row_h * 2), (W, header_h + row_h * 2)], fill="gray", width=2)

for c in range(8):
    x = gutter + c * col_w
    d.line([(x, header_h), (x, header_h + row_h * 2)], fill="gray", width=2)

for (day_i, row_i), lines in cells.items():
    x = gutter + day_i * col_w + 16
    y = rows[row_i][1] + 24
    for j, line in enumerate(lines):
        font = f_room if j == 3 else f_cell
        d.text((x, y + j * 48), line, fill="black", font=font)

out = os.path.join(os.path.dirname(__file__), "sample-timetable.png")
img.save(out)
print("saved", out)
