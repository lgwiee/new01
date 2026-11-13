# -*- coding: utf-8 -*-
"""T177 毕业设计配图绘制库。

约定
----
* 所有坐标单位是 **厘米**，画布尺寸即最终打印尺寸：figure 尺寸 = (W/2.54, H/2.54) 英寸。
  这样 Word 里按 1cm = 360000 EMU 直接换算，图片既不会被拉伸也不会变形。
* 版心宽 16.0cm（A4 21cm - 左右各 2.5cm），所有图宽必须 <= 16cm。
* 输出 300dpi PNG，每次保存把 (文件名 -> 宽cm, 高cm) 写进 manifest.json，
  供 build_docx_figures.py 精确设置 docx 里的 extent，避免手动填错尺寸。
"""
import json
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch, FancyArrowPatch, Ellipse, Circle, Polygon, Rectangle
from matplotlib.lines import Line2D

# ---------------------------------------------------------------- 配色（打印友好）
INK      = "#1F3864"   # 主文字/深蓝
BLUE     = "#2E5C8A"   # 主蓝
BLUE_D   = "#1F4E79"
BLUE_F   = "#DCE9F7"   # 浅蓝填充
BLUE_F2  = "#EAF1F9"
ORANGE   = "#C55A11"
ORANGE_F = "#FBE5D6"
GREEN    = "#4F7A28"
GREEN_F  = "#E2EFDA"
GRAY     = "#595959"
GRAY_F   = "#F2F2F2"
GRAY_L   = "#BFBFBF"
RED      = "#B02418"
RED_F    = "#FBE2DE"
PURPLE   = "#5B4B8A"
PURPLE_F = "#EAE6F4"
WHITE    = "#FFFFFF"

FONT = "Microsoft YaHei"

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
OUT_DIR = os.path.join(BASE_DIR, "out")
MANIFEST = os.path.join(OUT_DIR, "manifest.json")

plt.rcParams["font.family"] = FONT
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["pdf.fonttype"] = 42
plt.rcParams["savefig.dpi"] = 300


def canvas(w_cm, h_cm, bg=WHITE, y0=0.0):
    """新建厘米坐标画布。y0 可把可视窗口整体上移（省去逐点改坐标）。"""
    fig = plt.figure(figsize=(w_cm / 2.54, h_cm / 2.54), facecolor=bg)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, w_cm)
    ax.set_ylim(y0, y0 + h_cm)
    ax.set_aspect("equal")
    ax.axis("off")
    ax._size_cm = (w_cm, h_cm)
    fig._size_cm = (w_cm, h_cm)
    return fig, ax


def title(ax, text, y=None, fs=9.5):
    w, h = ax._size_cm
    ax.text(w / 2, (h - 0.32) if y is None else y, text, ha="center", va="center",
            fontsize=fs, fontweight="bold", color=INK)


def box(ax, x, y, w, h, text="", fc=BLUE_F, ec=BLUE, fs=7.2, bold=False,
        color=INK, lw=0.9, r=0.10, va="center", ha="center", ls="-", zorder=2,
        pad=0.12):
    """圆角矩形。x,y 为左下角，单位 cm。"""
    p = FancyBboxPatch((x, y), w, h, boxstyle="round,pad=0,rounding_size=%s" % r,
                       linewidth=lw, edgecolor=ec, facecolor=fc, linestyle=ls,
                       zorder=zorder, mutation_aspect=1)
    ax.add_patch(p)
    if text:
        tx = x + w / 2 if ha == "center" else x + pad
        ty = y + h / 2 if va == "center" else y + h - pad
        ax.text(tx, ty, text, ha=ha, va=va, fontsize=fs, color=color,
                fontweight="bold" if bold else "normal", zorder=zorder + 1,
                linespacing=1.45)
    return p


def rect(ax, x, y, w, h, fc=WHITE, ec=BLUE, lw=0.9, ls="-", zorder=1, alpha=1.0):
    p = Rectangle((x, y), w, h, facecolor=fc, edgecolor=ec, linewidth=lw,
                  linestyle=ls, zorder=zorder, alpha=alpha)
    ax.add_patch(p)
    return p


def arrow(ax, p1, p2, color=BLUE, lw=0.9, style="-|>", ls="-", rad=0.0, zorder=3,
          ms=6, shrinkA=1, shrinkB=1):
    a = FancyArrowPatch(p1, p2, arrowstyle=style, mutation_scale=ms, color=color,
                        linewidth=lw, linestyle=ls, zorder=zorder,
                        connectionstyle="arc3,rad=%s" % rad,
                        shrinkA=shrinkA, shrinkB=shrinkB)
    ax.add_patch(a)
    return a


def elbow(ax, pts, color=BLUE, lw=0.9, arrow_head=True, ls="-", zorder=3, ms=6):
    """折线（用于梯形泳道/绕行连线），pts 为点列，最后一段带箭头。"""
    for i in range(len(pts) - 1):
        x1, y1 = pts[i]
        x2, y2 = pts[i + 1]
        if i == len(pts) - 2 and arrow_head:
            ax.add_patch(FancyArrowPatch((x1, y1), (x2, y2), arrowstyle="-|>",
                                         mutation_scale=ms, color=color,
                                         linewidth=lw, linestyle=ls, zorder=zorder,
                                         shrinkA=0, shrinkB=0))
        else:
            ax.add_line(Line2D([x1, x2], [y1, y2], color=color, linewidth=lw,
                               linestyle=ls, zorder=zorder,
                               solid_capstyle="round"))


def tag(ax, x, y, text, fs=6.4, fc=ORANGE_F, ec=ORANGE, color=ORANGE, pad=0.06):
    """小标签（序号/平台名等）。"""
    ax.text(x, y, text, ha="center", va="center", fontsize=fs, color=color,
            zorder=6, bbox=dict(boxstyle="round,pad=%s" % pad, facecolor=fc,
                                edgecolor=ec, linewidth=0.6))


def note(ax, x, y, w, h, text, fs=6.3, fc="#FFF8E7", ec="#E0A93B", color="#7F5A10"):
    p = FancyBboxPatch((x, y), w, h, boxstyle="round,pad=0,rounding_size=0.12",
                       linewidth=0.7, edgecolor=ec, facecolor=fc, zorder=4)
    ax.add_patch(p)
    ax.text(x + 0.16, y + h - 0.16, text, ha="left", va="top", fontsize=fs,
            color=color, zorder=5, linespacing=1.5)


def ellipsis_uml(ax, x, y, w, h, text, fc=WHITE, ec=BLUE, fs=6.9, lw=0.9):
    e = Ellipse((x + w / 2, y + h / 2), w, h, facecolor=fc, edgecolor=ec,
                linewidth=lw, zorder=2)
    ax.add_patch(e)
    ax.text(x + w / 2, y + h / 2, text, ha="center", va="center", fontsize=fs,
            color=INK, zorder=3, linespacing=1.35)


def actor(ax, x, y, label, fs=7.4, color=BLUE, scale=1.0):
    """UML 用例图参与者（火柴人），(x,y) 为脚底中点。"""
    s = scale
    head_r = 0.28 * s
    ax.add_patch(Circle((x, y + 2.02 * s), head_r, facecolor=WHITE, edgecolor=color,
                        linewidth=1.0, zorder=3))
    ax.add_line(Line2D([x, x], [y + 1.74 * s, y + 0.86 * s], color=color, linewidth=1.0, zorder=3))
    ax.add_line(Line2D([x - 0.52 * s, x + 0.52 * s], [y + 1.48 * s, y + 1.48 * s],
                       color=color, linewidth=1.0, zorder=3))
    ax.add_line(Line2D([x, x - 0.44 * s], [y + 0.86 * s, y + 0.10 * s], color=color,
                       linewidth=1.0, zorder=3))
    ax.add_line(Line2D([x, x + 0.44 * s], [y + 0.86 * s, y + 0.10 * s], color=color,
                       linewidth=1.0, zorder=3))
    ax.text(x, y - 0.42, label, ha="center", va="top", fontsize=fs, color=INK,
            fontweight="bold")


def uml_class(ax, x, y, w, name, attrs=None, methods=None, fs_name=7.4, fs=6.2,
              fc="#F7FAFE", ec=BLUE, h_name=0.62, lh=0.34):
    """UML 类框：类名在上，属性中段，方法下段。返回总高度。"""
    attrs = attrs or []
    methods = methods or []
    h_attr = (len(attrs) * lh + 0.22) if attrs else 0.30
    h_meth = (len(methods) * lh + 0.26) if methods else 0.30
    h = h_name + h_attr + h_meth
    rect(ax, x, y, w, h, fc=fc, ec=ec, lw=1.0, zorder=2)
    rect(ax, x, y + h - h_name, w, h_name, fc="#DCE9F7", ec=ec, lw=1.0, zorder=3)
    ax.text(x + w / 2, y + h - h_name / 2, name, ha="center", va="center",
            fontsize=fs_name, fontweight="bold", color=INK, zorder=4)
    ax.add_line(Line2D([x, x + w], [y + h_meth, y + h_meth], color=ec, lw=0.8, zorder=3))
    if attrs:
        ty = y + h - h_name - 0.18
        for a in attrs:
            ax.text(x + 0.14, ty, a, ha="left", va="top", fontsize=fs, color=INK, zorder=4)
            ty -= lh
    if methods:
        ty = y + h_meth - 0.20
        for m in methods:
            ax.text(x + 0.14, ty, m, ha="left", va="top", fontsize=fs, color="#333333", zorder=4)
            ty -= lh
    return h


def save(fig, name, note_text=None):
    """保存到 out/<name>.png 并登记尺寸。"""
    os.makedirs(OUT_DIR, exist_ok=True)
    path = os.path.join(OUT_DIR, name + ".png")
    fig.savefig(path, dpi=300, facecolor=fig.get_facecolor())
    plt.close(fig)
    w, h = fig._size_cm if hasattr(fig, "_size_cm") else (0, 0)
    mf = {}
    if os.path.exists(MANIFEST):
        try:
            mf = json.load(open(MANIFEST, encoding="utf-8"))
        except Exception:
            mf = {}
    mf[name] = {"w_cm": round(w, 2), "h_cm": round(h, 2),
                "px": (int(round(w / 2.54 * 300)), int(round(h / 2.54 * 300))),
                "note": note_text or ""}
    json.dump(mf, open(MANIFEST, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("  saved %-26s %5.2f x %5.2f cm  (%d x %d px)"
          % (name + ".png", w, h, mf[name]["px"][0], mf[name]["px"][1]))
    return w, h


# ---------------------------------------------------------------- 顺序图渲染器
class Seq:
    """UML 顺序图渲染器（先记录、后布局）。

    用法：
        s = Seq(16.0, [("求职者",""), ("Gateway",":8080")])
        s.call(0, 1, "POST /api/xxx")
        s.note(2, "说明文字")
        fig = s.render("标题")      # 画布高度按内容自动算，不会溢出/留白

    op 类型：call / ret / self / note
    """

    def __init__(self, w_cm, actors, top=0.42, bottom=0.55, head_h=0.84,
                 fs_actor=6.7, fs_msg=6.1, fs_note=5.8, min_box=1.35,
                 dy_call=0.74, dy_ret=0.64):
        self.w = w_cm
        self.actors = actors
        self.top = top
        self.bottom = bottom
        self.head_h = head_h
        self.fs_actor = fs_actor
        self.fs_msg = fs_msg
        self.fs_note = fs_note
        self.min_box = min_box
        self.dy_call = dy_call
        self.dy_ret = dy_ret
        self.ops = []
        self._layout()

    # ------------------------------------------------------------ 横向布局
    def _layout(self):
        weights = [(a[2] if len(a) > 2 else 1.0) for a in self.actors]
        total = self.w - 0.55
        s = sum(weights)
        self.span = [total * wt / s for wt in weights]
        self.cx = []
        x = 0.275
        for sp in self.span:
            self.cx.append(x + sp / 2)
            x += sp
        self.gap = total / s

    # ------------------------------------------------------------ 记录
    def call(self, i, j, text, dy=None, fs=None, color=INK, ls="-", above=True):
        dy = self.dy_call if dy is None else dy
        self.ops.append(("call", i, j, text, dy, fs, color, ls, above))
        return self

    def ret(self, i, j, text, dy=None, fs=None):
        dy = self.dy_ret if dy is None else dy
        self.ops.append(("ret", i, j, text, dy, fs, None, None, None))
        return self

    def self_call(self, i, text, dh=0.80, dw=0.62, fs=None):
        self.ops.append(("self", i, None, text, dh + 0.36, fs, dw, None, None))
        return self

    def note(self, i, text, w=None, fs=None):
        lines = text.count("\n") + 1
        h = 0.34 * lines + 0.40
        self.ops.append(("note", i, None, text, h + 0.44, fs, w, h, None))
        return self

    def space(self, h):
        self.ops.append(("space", 0, None, "", h, None, None, None, None))
        return self

    # ------------------------------------------------------------ 渲染
    def _box_w(self, i):
        bw = self.span[i] * 0.90
        return max(min(bw, self.w - 0.2), self.min_box)

    def render(self, title_text=None):
        total = sum(op[4] for op in self.ops)
        H = self.top + self.head_h + 0.52 + total + self.bottom
        fig, ax = canvas(self.w, H)
        self.fig, self.ax, self.h = fig, ax, H

        # 表头
        hy = H - self.top - self.head_h
        for i, a in enumerate(self.actors):
            name, sub = a[0], (a[1] if len(a) > 1 else "")
            bw = self._box_w(i)
            x0 = self.cx[i] - bw / 2
            box(ax, x0, hy, bw, self.head_h, "", fc="#DCE9F7", ec=BLUE, lw=1.0, r=0.08)
            if sub:
                ax.text(self.cx[i], hy + self.head_h - 0.26, name, ha="center",
                        va="center", fontsize=self.fs_actor, fontweight="bold",
                        color=INK, zorder=5)
                ax.text(self.cx[i], hy + self.head_h - 0.58, sub, ha="center",
                        va="center", fontsize=self.fs_actor - 1.0, color=GRAY, zorder=5)
            else:
                fs = self.fs_actor if "\n" not in name else self.fs_actor - 0.9
                ax.text(self.cx[i], hy + self.head_h / 2, name, ha="center",
                        va="center", fontsize=fs, fontweight="bold",
                        color=INK, zorder=5, linespacing=1.15)
            ax.add_line(Line2D([self.cx[i], self.cx[i]], [hy, self.bottom],
                               color=BLUE, lw=0.7, linestyle=(0, (4, 3)), zorder=1))

        y = hy - 0.52
        for op in self.ops:
            kind = op[0]
            if kind == "call":
                _, i, j, text, dy, fs, color, ls, above = op
                ax.add_patch(FancyArrowPatch((self.cx[i], y), (self.cx[j], y),
                                             arrowstyle="-|>", mutation_scale=6,
                                             color=BLUE, linewidth=0.9, linestyle=ls,
                                             zorder=3, shrinkA=2, shrinkB=2))
                ax.text((self.cx[i] + self.cx[j]) / 2, y + (0.09 if above else -0.09),
                        text, ha="center", va="bottom" if above else "top",
                        fontsize=fs or self.fs_msg, color=color or INK, zorder=4)
                y -= dy
            elif kind == "ret":
                _, i, j, text, dy, fs, _, _, _ = op
                ax.add_patch(FancyArrowPatch((self.cx[i], y), (self.cx[j], y),
                                             arrowstyle="-|>", mutation_scale=6,
                                             color=GRAY, linewidth=0.9,
                                             linestyle=(0, (4, 2)), zorder=3,
                                             shrinkA=2, shrinkB=2))
                ax.text((self.cx[i] + self.cx[j]) / 2, y + 0.08, text, ha="center",
                        va="bottom", fontsize=fs or self.fs_msg, color=GRAY, zorder=4,
                        style="italic")
                y -= dy
            elif kind == "self":
                _, i, _, text, drop, fs, dw, _, _ = op
                x = self.cx[i]
                dh = drop - 0.36
                pts = [(x, y), (x + dw, y), (x + dw, y - dh), (x + 0.10, y - dh)]
                for k in range(len(pts) - 1):
                    if k == len(pts) - 2:
                        ax.add_patch(FancyArrowPatch(pts[k], pts[k + 1],
                                                     arrowstyle="-|>", mutation_scale=6,
                                                     color=BLUE, linewidth=0.9, zorder=3,
                                                     shrinkA=0, shrinkB=0))
                    else:
                        ax.add_line(Line2D([pts[k][0], pts[k + 1][0]],
                                           [pts[k][1], pts[k + 1][1]], color=BLUE,
                                           linewidth=0.9, zorder=3))
                ax.text(x + dw + 0.12, y - dh / 2, text, ha="left", va="center",
                        fontsize=fs or self.fs_msg, color=INK, zorder=4)
                y -= drop
            elif kind == "note":
                _, i, _, text, drop, fs, ww, h, _ = op
                nh = h
                nw = ww or 5.0
                x = max(0.16, min(self.cx[i] - nw / 2, self.w - nw - 0.16))
                note(ax, x, y - nh - 0.08, nw, nh, text, fs=fs or self.fs_note)
                corner = (x if self.cx[i] > x + nw / 2 else x + nw, y - 0.16)
                ax.add_line(Line2D([self.cx[i], corner[0]], [y - 0.02, corner[1]],
                                   color="#E0A93B", lw=0.5, linestyle=(0, (2, 2)),
                                   zorder=4))
                y -= drop
            elif kind == "space":
                y -= op[4]

        if title_text:
            ax.text(self.w / 2, H - 0.18, title_text, ha="center", va="center",
                    fontsize=9.0, fontweight="bold", color=INK)
        save(fig, self.name if hasattr(self, "name") else "seq", None)
        return fig
