# -*- coding: utf-8 -*-
"""T198 用例图共用绘图库（两张图风格一致：黑白细线 / 白底 / 同一套字号线宽）。

事实来源：E:\\ds\\交付\\T198-用例图说明.md 的「用例 → 接口 / 前端文件」对照表。
本库只负责「怎么画」，用例清单由 fig_t198_usecase_seeker.py / fig_t198_usecase_admin.py 提供。

坐标是 160 x 116 的抽象单位；figsize = (16, 11.6) inch、dpi = 150
⇒ 输出 2400 x 1740 px（≥1400 x 1000）。1 单位 = 15 px，10.5pt 字 ≈ 22 px。

UML 方向铁律（验收②）：
* include：箭头指向**被包含**的必需用例（基用例 → 子用例）
* extend ：箭头指向**基用例**（可选扩展 → 基用例）

运行（本机 D:\\python\\python.exe 带 matplotlib 3.10，勿用默认 3.13 解释器）：
  D:/python/python.exe fig_t198_usecase_seeker.py --out E:/ds/.bak-t198/draft-seeker.png
  D:/python/python.exe fig_t198_usecase_seeker.py --list
"""
from __future__ import annotations

import math
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.lines import Line2D
from matplotlib.patches import Ellipse, Circle, Rectangle, FancyArrowPatch

# ---------------------------------------------------------------- 统一风格
FONT = "Microsoft YaHei"
INK = "#111111"          # 黑白细线：近黑
WHITE = "#FFFFFF"
LW = 0.85                # 所有线宽（pt）
DOT = (0, (4, 3))        # include / extend 的虚线

FS_CASE = 10.5           # 用例名（≈22px）
FS_REL = 9.0             # include / extend 标签（≈19px）
FS_TITLE = 12.5          # 图题（≈26px）
FS_BOUND = 11.0          # 系统边界标题
FS_ACTOR = 11.0          # 角色名
FS_NOTE = 9.0            # 图例

W, H = 160.0, 116.0
DPI = 150
FIGSIZE = (16.0, 11.6)

# 三列椭圆（左=基用例，中被包含/扩展用例，右=二级被包含用例）
BX0, BY0, BX1, BY1 = 20.0, 8.0, 159.0, 108.0
COL = {
    1: {"cx": 44.0, "w": 34.0},
    2: {"cx": 100.0, "w": 36.0},
    3: {"cx": 143.0, "w": 26.0},
}
EH = 4.2                 # 椭圆高
ROW = 5.0                # 同一 band 内多行椭圆的行距
BAND_PAD = 2.0           # band 上下留白
ACTOR_X = 11.0

plt.rcParams["font.family"] = FONT
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["savefig.dpi"] = DPI


# ---------------------------------------------------------------- 画布元素
def new_canvas():
    fig = plt.figure(figsize=FIGSIZE, facecolor=WHITE)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal")
    ax.axis("off")
    return fig, ax


def ellipse(ax, cx, cy, text, col, fs=FS_CASE):
    w = COL[col]["w"]
    ax.add_patch(Ellipse((cx, cy), w, EH, facecolor=WHITE, edgecolor=INK,
                         linewidth=LW, zorder=3))
    ax.text(cx, cy, text, ha="center", va="center", fontsize=fs, color=INK,
            fontfamily=FONT, zorder=4)
    return (cx, cy, w, EH)


def boundary(ax, title):
    ax.add_patch(Rectangle((BX0, BY0), BX1 - BX0, BY1 - BY0, facecolor=WHITE,
                           edgecolor=INK, linewidth=LW + 0.15, zorder=1))
    ax.text((BX0 + BX1) / 2, BY1 - 3.0, title, ha="center", va="center",
            fontsize=FS_BOUND, fontweight="bold", color=INK, fontfamily=FONT,
            zorder=2)


def actor(ax, label, y):
    """左侧火柴人：头 / 躯干 / 双臂 / 双腿，角色名写在脚下。"""
    x = ACTOR_X
    head_y, r = y + 6.2, 2.1
    ax.add_patch(Circle((x, head_y), r, facecolor=WHITE, edgecolor=INK,
                        linewidth=LW, zorder=3))
    seg = [(x, head_y - r, x, y - 3.4),                    # 躯干
           (x, y + 2.0, x - 5.2, y - 0.4),                 # 左臂
           (x, y + 2.0, x + 5.2, y - 0.4),                 # 右臂
           (x, y - 3.4, x - 4.6, y - 8.2),                 # 左腿
           (x, y - 3.4, x + 4.6, y - 8.2)]                 # 右腿
    for x1, y1, x2, y2 in seg:
        ax.add_line(Line2D([x1, x2], [y1, y2], color=INK, linewidth=LW,
                           solid_capstyle="round", zorder=3))
    ax.text(x, y - 10.6, label, ha="center", va="center", fontsize=FS_ACTOR,
            fontweight="bold", color=INK, fontfamily=FONT, zorder=3)
    return (x + 5.2, y - 0.4)      # 右手：所有关联线的共同起点


def association(ax, hand, node):
    """参与者 → 基用例：实线，无箭头（UML 关联）。"""
    x_left = node[0] - node[2] / 2.0
    ax.add_line(Line2D([hand[0], x_left], [hand[1], node[1]], color=INK,
                       linewidth=LW, zorder=2))


def _edge_x(node, dy, side):
    """椭圆边界上与中心竖距 dy 处的 x（保证箭头尖落在椭圆线上，不压文字）。"""
    cx, cy, w, h = node
    ratio = min(1.0, abs(dy) / (h / 2.0))
    half = (w / 2.0) * math.sqrt(max(0.0, 1.0 - ratio ** 2))
    return cx + (half if side == "right" else -half)


def relation(ax, src, dst, kind, dy_src=0.0, dy_dst=0.0, src_side="right",
             dst_side="left"):
    """虚线箭头 + 线上的 «include» / «extend» 标签。

    kind 只决定「谁指向谁」的语义标注，实际方向由调用方传入的 src/dst 决定：
      include → src=基用例, dst=被包含用例
      extend  → src=扩展用例, dst=基用例
    """
    p0 = (_edge_x(src, dy_src, src_side), src[1] + dy_src)
    p1 = (_edge_x(dst, dy_dst, dst_side), dst[1] + dy_dst)
    ax.add_patch(FancyArrowPatch(p0, p1, arrowstyle="-|>", mutation_scale=9,
                                 linewidth=LW, linestyle=DOT, color=INK,
                                 shrinkA=0, shrinkB=0, zorder=2))
    mx, my = (p0[0] + p1[0]) / 2.0, (p0[1] + p1[1]) / 2.0
    ax.text(mx, my, kind, ha="center", va="center", fontsize=FS_REL,
            fontfamily=FONT, color=INK, zorder=5,
            bbox=dict(facecolor=WHITE, edgecolor="none", pad=0.7))


def legend(ax):
    """图例：实线关联 / include 方向 / extend 方向。"""
    y = 4.2
    ax.add_line(Line2D([20, 27], [y, y], color=INK, linewidth=LW))
    ax.text(28, y, "实线：参与者 — 用例关联", ha="left", va="center",
            fontsize=FS_NOTE, color=INK, fontfamily=FONT)

    ax.add_patch(FancyArrowPatch((62, y), (69, y), arrowstyle="-|>",
                                 mutation_scale=9, linewidth=LW, linestyle=DOT,
                                 color=INK, shrinkA=0, shrinkB=0))
    ax.text(70, y, "虚线 include → 被包含的必需用例", ha="left", va="center",
            fontsize=FS_NOTE, color=INK, fontfamily=FONT)

    # extend 的示例箭头朝左：与图中「扩展用例 → 基用例」的方向一致
    ax.add_patch(FancyArrowPatch((119, y), (112, y), arrowstyle="-|>",
                                 mutation_scale=9, linewidth=LW, linestyle=DOT,
                                 color=INK, shrinkA=0, shrinkB=0))
    ax.text(120, y, "虚线 extend → 基用例", ha="left", va="center",
            fontsize=FS_NOTE, color=INK, fontfamily=FONT)

    ax.text(89.5, 1.5,
            "include = 主用例必定执行的子行为；extend = 用户可选触发的分支。"
            "采集端是系统组件，不是参与者。",
            ha="center", va="center", fontsize=FS_NOTE, color=INK, fontfamily=FONT)


def figure_title(ax, text):
    ax.text(W / 2, 112.5, text, ha="center", va="center", fontsize=FS_TITLE,
            fontweight="bold", color=INK, fontfamily=FONT)


# ---------------------------------------------------------------- 布局 + 自检
def layout(bands, available_top, available_bottom):
    """把 band 清单排进系统边界：返回 nodes（name -> 椭圆元组）与 rels。

    band 结构：
      {"base": "用例名",
       "sats": [("卫星用例名", "include"|"extend"), ...],   # col2，自上而下
       "nested": [("二级用例名", "父卫星名", "include"), ...]}  # col3
    """
    heights = []
    for b in bands:
        n = max(1, len(b.get("sats", [])), len(b.get("nested", [])))
        heights.append(n * ROW + BAND_PAD)
    total = sum(heights)
    room = available_top - available_bottom
    if total > room:
        raise ValueError(f"band 总高 {total:.1f} 超过可用高度 {room:.1f}")
    # 垂直居中，余量平分
    cursor = available_top - (room - total) / 2.0
    nodes, rels, base_names = {}, [], []
    for b, h in zip(bands, heights):
        cy = cursor - h / 2.0
        cursor -= h
        base = b["base"]
        nodes[base] = ellipse_node(1, cy)
        base_names.append(base)

        sats = b.get("sats", [])
        n2 = len(sats)
        sat_y = {}
        for i, (name, kind) in enumerate(sats):
            y = cy + (n2 - 1) * ROW / 2.0 - i * ROW
            nodes[name] = ellipse_node(2, y)
            sat_y[name] = y
            if kind == "include":        # 基用例(1) → 被包含用例(2)
                rels.append((base, name, kind, 1, 2, i, n2))
            else:                         # 扩展用例(2) → 基用例(1)
                rels.append((name, base, kind, 2, 1, i, n2))
        for name, parent, kind in b.get("nested", []):
            if parent not in sat_y:
                raise ValueError(f"二级用例 {name} 的父用例 {parent} 不在同一 band")
            y = sat_y[parent]
            nodes[name] = ellipse_node(3, y)
            if kind == "include":        # 父用例(2) → 二级被包含用例(3)
                rels.append((parent, name, kind, 2, 3, 0, 1))
            else:
                rels.append((name, parent, kind, 3, 2, 0, 1))
    return nodes, rels, base_names


def ellipse_node(col, cy):
    return (COL[col]["cx"], cy, COL[col]["w"], EH)


def validate(bands, nodes, rels, base_names):
    """出图前自检：方向 / 重叠 / 文字宽度 / 字号 / 尺寸。"""
    problems = []
    # 1) 名字唯一、关系端点存在
    if len(nodes) != len(set(nodes)):
        problems.append("用例名重复")
    for src, dst, kind, c_src, c_dst, i, n in rels:
        if src not in nodes or dst not in nodes:
            problems.append(f"关系端点不存在：{src} -> {dst}")
        if kind not in ("include", "extend"):
            problems.append(f"未知关系类型：{kind}")
        # include：箭头指向被包含用例（列号递增，1→2 或 2→3）
        if kind == "include" and not (c_src < c_dst):
            problems.append(f"include 方向错：{src} -> {dst}")
        # extend：箭头指向基用例（列号递减，2→1）
        if kind == "extend" and not (c_src > c_dst):
            problems.append(f"extend 方向错：{src} -> {dst}")
    # 2) 椭圆不重叠（包围盒）
    items = list(nodes.items())
    for i in range(len(items)):
        for j in range(i + 1, len(items)):
            a, b = items[i][1], items[j][1]
            if abs(a[0] - b[0]) < (a[2] + b[2]) / 2.0 - 0.01 and \
               abs(a[1] - b[1]) < EH - 0.01:
                problems.append(f"椭圆重叠：{items[i][0]} / {items[j][0]}")
    # 3) 文字不超出椭圆（按 CJK 字宽 1.46 单位、ASCII 0.72 单位粗估）
    for name, nd in nodes.items():
        width = sum(1.46 if ord(ch) > 127 else 0.72 for ch in name)
        if width > nd[2] - 2.0:
            problems.append(f"文字可能超出椭圆：{name}（估宽 {width:.1f}）")
    # 4) 字号（pt -> px @ dpi）与画布尺寸
    px = lambda pt: pt / 72.0 * DPI
    if min(px(FS_CASE), px(FS_REL), px(FS_NOTE), px(FS_TITLE)) < 10:
        problems.append("存在 <10px 的字号")
    if FIGSIZE[0] * DPI < 1400 or FIGSIZE[1] * DPI < 1000:
        problems.append("画布尺寸不足 1400x1000")
    return problems


def render(bands, actor_label, boundary_title, title, out_path, list_only=False):
    """画一张用例图；返回 (节点数, 关系数, 自检问题列表)。"""
    nodes, rels, base_names = layout(bands, available_top=104.0, available_bottom=9.0)
    problems = validate(bands, nodes, rels, base_names)
    if list_only:
        return nodes, rels, problems
    if problems:
        raise ValueError("自检未通过：\n  - " + "\n  - ".join(problems))

    fig, ax = new_canvas()
    figure_title(ax, title)
    boundary(ax, boundary_title)
    hand = actor(ax, actor_label, y=58.0)

    for name in base_names:
        association(ax, hand, nodes[name])
    for name, nd in nodes.items():
        ellipse(ax, nd[0], nd[1], name, col_of(nd))

    # 同一基用例的多条关系：在椭圆右缘按行序错开落点，避免箭头/线交叉
    per_base = {}
    for r in rels:
        if r[0] in base_names or r[1] in base_names:
            key = r[0] if r[0] in base_names else r[1]
            per_base.setdefault(key, []).append(r)
    drawn = set()
    for r in rels:
        src, dst, kind, c_src, c_dst, i, n = r
        if (src, dst) in drawn:
            continue
        drawn.add((src, dst))
        group = per_base.get(src if src in base_names else dst, [r])
        n_all = len(group)
        idx = group.index(r)
        dy_base = (n_all - 1) * 0.55 - idx * 1.1
        if c_src == 1:
            relation(ax, nodes[src], nodes[dst], kind,
                     dy_src=dy_base, dy_dst=0.0,
                     src_side="right", dst_side="left")
        elif c_dst == 1:
            relation(ax, nodes[src], nodes[dst], kind,
                     dy_src=0.0, dy_dst=dy_base,
                     src_side="left", dst_side="right")
        else:  # col2 -> col3 的二级 include
            relation(ax, nodes[src], nodes[dst], kind,
                     dy_src=0.0, dy_dst=0.0,
                     src_side="right", dst_side="left")
    legend(ax)

    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    fig.savefig(out_path, dpi=DPI, facecolor=WHITE)
    plt.close(fig)
    return nodes, rels, problems


def col_of(node):
    for col, cfg in COL.items():
        if abs(node[0] - cfg["cx"]) < 0.01:
            return col
    raise ValueError(f"未知列：{node[0]}")
