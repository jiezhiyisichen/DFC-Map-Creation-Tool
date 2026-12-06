# -*- coding: utf-8 -*-
"""
生成警报灯开关控制器 / 颜色控制器的方块贴图（v5.8.1）。

【为什么用 16x16 手绘而不是照搬旧控制台】
旧的 alarm_console 贴图中央画的是"色轮 + 旋钮"，一眼看不出它到底管开关还是管颜色。
玩家要的是"看外观就知道这是哪台"，所以这里画两套一眼能分的图：
  * alarm_switch.png —— 深金属底 + 一枚红色翘板开关 + 顶部红色指示灯
  * alarm_color.png  —— 深金属底 + 中央 RGB 三色扇环（红/绿/蓝各 120°）

两台共用同一套外壳（边框、四角螺丝），摆在一起才像同一系列的产品。
图片很小（16x16），代码里就是逐像素画，不用外面找素材。

用法：python tools/gen_alarm_control_textures.py
（本机 Pillow 在 C:\\Users\\Administrator\\AppData\\Local\\Python\\bin\\python.exe）
"""
import os
import random

from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
BLOCKS = os.path.join(HERE, os.pardir, "src", "main", "resources", "assets",
                      "jiezhimod", "textures", "blocks")

S = 16


def metal_plate():
    """深色金属底 + 细噪点 + 一圈亮边框 + 四角螺丝，两台共用。"""
    img = Image.new("RGBA", (S, S), (0, 0, 0, 255))
    d = ImageDraw.Draw(img)
    random.seed(11)
    for y in range(S):
        for x in range(S):
            v = 0x2E + random.randint(-5, 5)
            d.point((x, y), fill=(v, v, v + 3, 255))

    # 外框：上/左受光、下/右背光，做出一点厚度
    d.rectangle([0, 0, S - 1, S - 1], outline=(0x55, 0x5F, 0x6A, 255))
    d.line([1, 1, S - 2, 1], fill=(0x7C, 0x88, 0x95, 255))
    d.line([1, 1, 1, S - 2], fill=(0x6A, 0x75, 0x80, 255))
    d.line([1, S - 2, S - 2, S - 2], fill=(0x22, 0x28, 0x2E, 255))
    d.line([S - 2, 1, S - 2, S - 2], fill=(0x24, 0x2A, 0x30, 255))

    # 四角螺丝
    for cx, cy in ((2, 2), (S - 3, 2), (2, S - 3), (S - 3, S - 3)):
        d.point((cx, cy), fill=(0xA8, 0xB2, 0xBC, 255))
        d.point((cx + 1, cy), fill=(0x74, 0x7E, 0x88, 255))
        d.point((cx, cy + 1), fill=(0x74, 0x7E, 0x88, 255))
    return img, d


def make_switch():
    """翘板开关：中间一枚斜着的红色拨片，上面一颗小的红色指示灯。"""
    img, d = metal_plate()
    # 底板凹槽
    d.rectangle([4, 5, 11, 12], fill=(0x1C, 0x21, 0x26, 255),
                outline=(0x4A, 0x54, 0x5E, 255))
    # 指示灯（左上角一点点红）
    d.rectangle([5, 3, 6, 4], fill=(0xFF, 0x4A, 0x3A, 255))
    d.point((5, 3), fill=(0xFF, 0xC0, 0xB0, 255))
    # 红色拨片：左低右高，一眼看出"开关"
    d.polygon([(5, 10), (5, 7), (10, 6), (10, 9)], fill=(0xD8, 0x35, 0x2E, 255))
    d.polygon([(5, 8), (5, 7), (10, 6), (10, 7)], fill=(0xF2, 0x60, 0x50, 255))
    # 拨片下面的黑色行程缝
    d.line([5, 11, 10, 10], fill=(0x12, 0x15, 0x18, 255))
    return img


def make_color():
    """RGB 三色扇环：红 / 绿 / 蓝各 120°，中间留黑底当旋钮轴。"""
    img, d = metal_plate()
    cx, cy, r = 8, 8, 5
    for y in range(S):
        for x in range(S):
            dx, dy = x + 0.5 - cx, y + 0.5 - cy
            dist = (dx * dx + dy * dy) ** 0.5
            if dist < 2.0 or dist > r:
                continue
            ang = (__import__("math").degrees(__import__("math").atan2(dy, dx)) + 360.0) % 360.0
            if ang < 120:
                col = (0xE0, 0x38, 0x38)
            elif ang < 240:
                col = (0x3C, 0xD0, 0x58)
            else:
                col = (0x3A, 0x8B, 0xFF)
            # 环外侧稍微提亮，做圆润感
            k = 1.0 if dist < r - 1 else 0.78
            d.point((x, y), fill=(int(col[0] * k), int(col[1] * k), int(col[2] * k), 255))
    # 中心的轴
    d.rectangle([7, 7, 8, 8], fill=(0x9A, 0xA6, 0xB2, 255))
    return img


def brighten(img, k):
    """整体朝白色提亮 k（0~1）。用来做"通电"版本：同一套面板，只是亮了一档。"""
    px = img.load()
    for y in range(S):
        for x in range(S):
            r, g, b, a = px[x, y]
            px[x, y] = (min(255, int(r + (255 - r) * k)),
                        min(255, int(g + (255 - g) * k)),
                        min(255, int(b + (255 - b) * k)), a)
    return img


def glow(d, cx, cy, radius, color, alpha=90):
    """在 (cx,cy) 周围点一圈半透明光晕（16x16 手绘，用两次同心圈就够）。"""
    import math
    for y in range(S):
        for x in range(S):
            dist = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            if dist <= radius:
                k = 1.0 - dist / radius
                a = int(alpha * k)
                if a > 0:
                    d.point((x, y), fill=(color[0], color[1], color[2], 255 if a > 40 else a))


def make_switch_on():
    """通电版开关：面板提亮 + 指示灯变成"亮着的暖白灯" + 拨片边缘打高光。"""
    img, d = metal_plate()
    # 先铺一层暖色光晕（在画开关之前，避免盖住拨片）
    glow(d, 5.5, 3.5, 3.2, (0xFF, 0xB0, 0x50), 46)
    d.rectangle([4, 5, 11, 12], fill=(0x22, 0x28, 0x2E, 255),
                outline=(0x5A, 0x66, 0x72, 255))
    # 亮着的指示灯：白芯 + 暖黄边
    d.rectangle([4, 2, 7, 5], fill=(0xFF, 0xE6, 0x9A, 255))
    d.rectangle([5, 3, 6, 4], fill=(0xFF, 0xFF, 0xFF, 255))
    # 拨片（和断电版同形状，边缘提亮表示"带电"）
    d.polygon([(5, 10), (5, 7), (10, 6), (10, 9)], fill=(0xF2, 0x4A, 0x3E, 255))
    d.polygon([(5, 8), (5, 7), (10, 6), (10, 7)], fill=(0xFF, 0x8A, 0x76, 255))
    d.line([5, 11, 10, 10], fill=(0x1A, 0x0F, 0x0E, 255))
    d.line([4, 4, 4, 9], fill=(0xFF, 0xD0, 0x80, 255))
    return brighten(img, 0.10)


def make_color_on():
    """通电版颜色环：三色环整体提亮 + 外圈加一层同色光晕（像真的在发光）。"""
    img, d = metal_plate()
    import math
    cx, cy, r = 8, 8, 5
    for y in range(S):
        for x in range(S):
            dx, dy = x + 0.5 - cx, y + 0.5 - cy
            dist = math.hypot(dx, dy)
            if dist < 2.0 or dist > r:
                continue
            ang = (math.degrees(math.atan2(dy, dx)) + 360.0) % 360.0
            if ang < 120:
                col = (0xFF, 0x5A, 0x4A)
            elif ang < 240:
                col = (0x5A, 0xFF, 0x74)
            else:
                col = (0x5A, 0xA8, 0xFF)
            k = 1.0 if dist < r - 1 else 0.85
            d.point((x, y), fill=(int(col[0] * k), int(col[1] * k), int(col[2] * k), 255))
    # 环外一圈淡光晕（只点最外两圈，别糊到边框上）
    for y in range(S):
        for x in range(S):
            dist = math.hypot(x + 0.5 - cx, y + 0.5 - cy)
            if r < dist <= r + 1.0:
                # 只提亮一格，且很低透明度：糊太大整块就成"白板"，外壳的工业感就没了
                d.point((x, y), fill=(0xA8, 0xC0, 0xFF, 46))
    d.rectangle([7, 7, 8, 8], fill=(0xE8, 0xF0, 0xFA, 255))
    return brighten(img, 0.04)


def main():
    for name, maker in (("alarm_switch", make_switch), ("alarm_color", make_color),
                        ("alarm_switch_on", make_switch_on), ("alarm_color_on", make_color_on)):
        out = os.path.join(BLOCKS, name + ".png")
        maker().save(out)
        print("wrote", out)


if __name__ == "__main__":
    main()
