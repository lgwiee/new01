# -*- coding: utf-8 -*-
"""T236 v2：论文图 2.1 跨职能泳道图（按当前项目重画）。

v1 的问题：跨泳道箭头直接斜穿别的泳道，压住了方框、标签也打架。
v2 的规则：
  · 泳道内只走**竖直**连线；
  · 跨泳道一律走**正交折线**，并在泳道之间的"通道"里竖着走
    （x=500 左侧通道、x=980 中右通道、x=1120 系统泳道内侧通道）；
  · 标签放在水平段上，白底小字，避免压线。
输出 1600×1150 PNG + SVG。
"""
import os

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyArrowPatch, FancyBboxPatch, Polygon, Rectangle

plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei"]
plt.rcParams["axes.unicode_minus"] = False

OUT = r"E:\ds\p236"
os.makedirs(OUT, exist_ok=True)

NAVY = "#1F3864"
NAVY_DARK = "#16305A"
LANE_HEAD = "#DCE6F1"
LANE_BG = "#FCFDFF"
GRID = "#8EA9C1"
ARROW = "#3B4A5A"

W, H = 1600, 1150
fig, ax = plt.subplots(figsize=(W / 100, H / 100), dpi=100)
ax.set_xlim(0, W)
ax.set_ylim(0, H)
ax.invert_yaxis()
ax.axis("off")

LANES = [("求职者", 40, 500), ("管理员", 500, 960), ("系统（采集与匹配）", 960, 1560)]
HEAD_TOP, HEAD_BOT = 36, 112
for name, x0, x1 in LANES:
    ax.add_patch(Rectangle((x0, HEAD_BOT), x1 - x0, H - HEAD_BOT - 36,
                           facecolor=LANE_BG, edgecolor="none", zorder=0))
    ax.add_patch(Rectangle((x0, HEAD_TOP), x1 - x0, HEAD_BOT - HEAD_TOP,
                           facecolor=LANE_HEAD, edgecolor="none", zorder=1))
    ax.text((x0 + x1) / 2, (HEAD_TOP + HEAD_BOT) / 2 + 3, name, ha="center", va="center",
            fontsize=16.5, fontweight="bold", color=NAVY, zorder=3)
for x in (40, 500, 960, 1560):
    ax.plot([x, x], [HEAD_TOP, H - 36], color=GRID, linewidth=0.9, zorder=1)
ax.plot([40, 1560], [HEAD_BOT, HEAD_BOT], color=GRID, linewidth=1.0, zorder=2)

BW, BH = 230, 74


def box(cx, cy, title, sub=None, w=BW, h=BH):
    ax.add_patch(FancyBboxPatch((cx - w / 2, cy - h / 2), w, h,
                                boxstyle="round,pad=0,rounding_size=13",
                                facecolor=NAVY, edgecolor=NAVY_DARK, linewidth=1.1, zorder=4))
    if sub:
        ax.text(cx, cy - 10, title, ha="center", va="center", fontsize=14,
                fontweight="bold", color="white", zorder=5)
        ax.text(cx, cy + 19, sub, ha="center", va="center", fontsize=10,
                color="#D7E3F4", zorder=5)
    else:
        ax.text(cx, cy, title, ha="center", va="center", fontsize=14,
                fontweight="bold", color="white", zorder=5)


def diamond(cx, cy, text, w=240, h=100):
    ax.add_patch(Polygon([[cx, cy - h / 2], [cx + w / 2, cy], [cx, cy + h / 2], [cx - w / 2, cy]],
                         closed=True, facecolor="#2E4E7E", edgecolor=NAVY_DARK,
                         linewidth=1.1, zorder=4))
    ax.text(cx, cy, text, ha="center", va="center", fontsize=11.5, fontweight="bold",
            color="white", zorder=5, linespacing=1.3)


def path(points, label=None, label_at=None, dashed=False):
    for i in range(len(points) - 1):
        (x1, y1), (x2, y2) = points[i], points[i + 1]
        ax.add_patch(FancyArrowPatch((x1, y1), (x2, y2),
                                     arrowstyle="-|>" if i == len(points) - 2 else "-",
                                     mutation_scale=13, color=ARROW, linewidth=1.35,
                                     linestyle="--" if dashed else "-",
                                     shrinkA=0, shrinkB=0, zorder=3))
    if label:
        lx, ly = label_at
        ax.text(lx, ly, label, ha="center", va="center", fontsize=10, color=ARROW,
                bbox=dict(boxstyle="round,pad=0.22", facecolor="white", edgecolor="none"),
                zorder=6)


# ── 坐标常量 ────────────────────────────────────────────────────────────────
Q = 270        # 求职者泳道中心
A = 730        # 管理员泳道中心
S = 1260       # 系统泳道中心
G1, G2, G3 = 512, 980, 1120   # 通道：左、中右、系统内侧

# 行高
Y = dict(reg=190, upload=300, parse=430, find=560, plan=720, track=890,
         maintain=190, collect=300, offline=430, verify=560,
         lib=190, score=320, queue=470, receipt=620, tri=780, record=920)

# ── 求职者 ──────────────────────────────────────────────────────────────────
box(Q, Y["reg"], "注册或登录", "建立账号与访问权限")
box(Q, Y["upload"], "上传简历", "PDF/Word 异步解析")
diamond(Q, Y["parse"], "解析是否成功？")
box(Q, Y["find"], "查找岗位", "关键词 / 城市 / 薪资筛选")
box(Q, Y["plan"], "整理求职计划", "匹配评估与候选确认")
box(Q, Y["track"], "跟踪投递", "平台提交与回执核对")

path([(Q, Y["reg"] + BH / 2), (Q, Y["upload"] - BH / 2)])
path([(Q, Y["upload"] + BH / 2), (Q, Y["parse"] - 50)], "解析完成", (Q + 76, 400))
path([(Q, Y["parse"] + 50), (Q, Y["find"] - BH / 2)], "是", (Q + 22, 520))
path([(Q - 120, Y["parse"]), (150, Y["parse"]), (150, Y["upload"]), (Q - BW / 2, Y["upload"])],
     "否：重新上传", (Q - 150, Y["parse"] - 22))
path([(Q, Y["find"] + BH / 2), (Q, Y["plan"] - BH / 2)])
path([(Q, Y["plan"] + BH / 2), (Q, Y["track"] - BH / 2)])

# ── 管理员 ──────────────────────────────────────────────────────────────────
box(A, Y["maintain"], "维护岗位数据", "岗位库与下架治理")
box(A, Y["collect"], "采集或导入岗位", "按时采集 / 手工导入")
box(A, Y["offline"], "下架与标注核实", "确认下架 / 重复忽略")
diamond(A, Y["verify"], "核实是否通过？")

path([(A, Y["maintain"] + BH / 2), (A, Y["collect"] - BH / 2)])
path([(A, Y["collect"] + BH / 2), (A, Y["offline"] - BH / 2)])
path([(A, Y["offline"] + BH / 2), (A, Y["verify"] - 50)], "提交结论", (A + 84, 492))
path([(A - 120, Y["verify"]), (A - 170, Y["verify"]), (A - 170, Y["offline"] - BH / 2 + 4)],
     "否：重复忽略", (A - 150, 534))
path([(A + 120, Y["verify"]), (A + 170, Y["verify"])], "是：下架生效", (A + 150, 534))

# ── 系统 ────────────────────────────────────────────────────────────────────
box(S, Y["lib"], "职位库", "清洗、核验原链接与去重")
box(S, Y["score"], "匹配打分", "技能 / 薪资 / 城市 / 标题")
box(S, Y["queue"], "投递队列", "待审阅 → 已通过")
diamond(S, Y["receipt"], "回执是否确认？")
box(S, Y["tri"], "回执三态", "200 / 409 / 423 分类")
box(S, Y["record"], "写投递记录", "已投递 · AI 投递")

path([(S, Y["lib"] + BH / 2), (S, Y["score"] - BH / 2)])
path([(S, Y["score"] + BH / 2), (S, Y["queue"] - BH / 2)])
path([(S, Y["queue"] + BH / 2), (S, Y["receipt"] - 50)], "提交结果", (S + 76, 545))
path([(S, Y["receipt"] + 50), (S, Y["tri"] - BH / 2)], "是", (S + 22, 730))
path([(S - 120, Y["receipt"]), (G3, Y["receipt"]), (G3, Y["queue"] + 40),
      (S - BW / 2, Y["queue"] + 40)], "否：待核实拦截重发", (1150, 566))
path([(S, Y["tri"] + BH / 2), (S, Y["record"] - BH / 2)])

# ── 跨泳道 ──────────────────────────────────────────────────────────────────
# 采集 → 职位库（中右通道 G2）
path([(A + BW / 2, Y["collect"]), (G2, Y["collect"]), (G2, Y["lib"]),
      (S - BW / 2, Y["lib"])], "采集入库", (912, 282))
# 核实通过 → 职位库（下架生效）：走 G2 的另一侧
path([(A + 170, Y["verify"]), (952, Y["verify"]), (952, Y["lib"] + 20), (S - BW / 2, Y["lib"] + 20)],
     "下架/恢复", (1040, 196))
# 职位库 → 查找岗位（G2 下行 + 管理员泳道空白行 y=650）
path([(S - BW / 2, Y["lib"] + 30), (G2 - 16, Y["lib"] + 30), (G2 - 16, 650),
      (Q + 60, 650), (Q + 60, Y["find"] + BH / 2)], "检索 / 浏览职位库", (640, 668))
# 上传简历 → 匹配打分（顶部水平通道 y=252）
path([(Q + BW / 2, Y["upload"]), (430, Y["upload"]), (430, 252), (S - BW / 2 - 10, 252),
      (S - BW / 2 - 10, Y["score"] - 20)], "简历技能", (505, 232))
# 整理计划 → 投递队列（y=500 水平通道）
path([(Q + BW / 2, Y["plan"]), (470, Y["plan"]), (470, 500), (S - BW / 2, 500)], "逐条确认", (700, 500))
# 跟踪投递 → 回执三态（y=845 水平通道）
path([(Q + BW / 2, Y["track"]), (452, Y["track"]), (452, 845), (G2, 845), (G2, Y["tri"]),
      (S - BW / 2, Y["tri"])], "平台提交与对账", (700, 861))

fig.subplots_adjust(left=0.004, right=0.996, top=0.996, bottom=0.004)
png, svg = os.path.join(OUT, "fig2_1_swimlane.png"), os.path.join(OUT, "fig2_1_swimlane.svg")
fig.savefig(png, facecolor="white")
fig.savefig(svg, facecolor="white")
plt.close(fig)
print("生成:", png)
