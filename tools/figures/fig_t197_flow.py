# -*- coding: utf-8 -*-
"""T197 项目核心业务流程图：三条竖泳道（求职者 / 系统 / 管理员）。

按 T197 工单的 9 步主线绘制，另加采集端虚线旁支。视觉语言照老师示例：
竖泳道 + 顶部灰色标题栏、蓝色胶囊（起止）、蓝色矩形（处理）、蓝色菱形（判断，
出线标是/否）、白色底、跨泳道箭头。

唯一的节点事实来源是本文件里的 NODES。每个节点都能在
`E:\\ds\\交付\\T197-核心业务流程说明.md` 的「节点 → 接口/服务 → 表」对照表里
找到同名条目与代码路径，改节点名时两边一起改。

布局约定（保证字不叠、箭头不穿文字）：
* 水平走线一律安排在上下两行节点之间的空白带，竖直段只走节点中心或专用通道；
* 采集旁支走 x=1005 的专用竖直通道，回退线走 x=90 的左侧通道。

运行（本机 D:\\python\\python.exe 带 matplotlib 3.10）：
  D:/python/python.exe fig_t197_flow.py
  D:/python/python.exe fig_t197_flow.py --out E:/ds/.bak-t197/draft.png
  D:/python/python.exe fig_t197_flow.py --list     # 打印节点清单与自检结果

输出：1500 x 2300 px、白底、200dpi。
"""
from __future__ import annotations

import argparse
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.font_manager import FontProperties
from matplotlib.lines import Line2D
from matplotlib.patches import FancyArrowPatch, FancyBboxPatch, Polygon, Rectangle

# ---------------------------------------------------------------- 画布与配色
W, H, DPI = 1500, 2300, 200
PAPER = "#FFFFFF"
BLUE = "#2E5C8A"        # 处理矩形 / 胶囊填充
BLUE_D = "#1F4E79"      # 边框
BLUE_J = "#24507F"      # 菱形填充（同色系略深，突出判断）
INK = "#1F3864"         # 主文字
GRAY = "#6B7280"
TITLE_BG = "#DCE1E8"    # 顶部灰色标题栏
TITLE_EDGE = "#B9C2CD"
LANE_BG = "#F9FBFE"
LANE_EDGE = "#D9E2EC"
WHITE = "#FFFFFF"
ORANGE = "#C55A11"      # 采集旁支虚线
RED = "#B02418"         # 结构门不通过回退虚线

FONT_REG = Path("C:/Windows/Fonts/msyh.ttc")
FONT_BOLD = Path("C:/Windows/Fonts/msyhbd.ttc")
FP = FontProperties(fname=str(FONT_REG)) if FONT_REG.exists() else FontProperties(family="Microsoft YaHei")
FPB = FontProperties(fname=str(FONT_BOLD)) if FONT_BOLD.exists() else FP

DEFAULT_OUT = Path("E:/ds/交付/T197-核心业务流程图.png")

# ---------------------------------------------------------------- 泳道边界
LANES = {
    "seeker": (50, 500, "求职者"),
    "system": (500, 1040, "系统（微服务 + AI + 采集）"),
    "admin": (1040, 1450, "管理员"),
}
LANE_BOTTOM, LANE_TOP = 25, 2160
HEADER_Y, HEADER_H = 2160, 75

# ---------------------------------------------------------------- 节点事实表
# kind: capsule / process / diamond；lines 为框内文字（多行自动换行居中）
NODES = {
    "start":  dict(kind="capsule", lane="seeker", cx=275,  cy=2070, w=200, h=64,  lines=["开始"], fs=12),
    "upload": dict(kind="process", lane="seeker", cx=275,  cy=1940, w=300, h=88,  lines=["上传简历文件"], fs=11),
    "gate1":  dict(kind="diamond", lane="system", cx=790,  cy=1740, w=240, h=160, lines=["① 结构门", "四项通过？"], fs=10),
    "reject": dict(kind="process", lane="system", cx=590,  cy=1560, w=170, h=88,  lines=["标记未识别", "记录原因"], fs=10),
    "parse":  dict(kind="process", lane="system", cx=840,  cy=1560, w=260, h=88,  lines=["结构化解析落库"], fs=11),
    "view":   dict(kind="process", lane="seeker", cx=275,  cy=1410, w=300, h=88,  lines=["查看结构化结果"], fs=11),
    "search": dict(kind="process", lane="seeker", cx=275,  cy=1260, w=300, h=88,  lines=["搜索或智能匹配"], fs=11),
    "score":  dict(kind="process", lane="system", cx=830,  cy=1110, w=280, h=88,  lines=["五维打分排序"], fs=11),
    "recommend": dict(kind="process", lane="seeker", cx=275, cy=960, w=300, h=88, lines=["查看推荐列表"], fs=11),
    "apply":  dict(kind="process", lane="seeker", cx=165,  cy=810,  w=200, h=88,  lines=["投递意向岗位"], fs=10),
    "report": dict(kind="process", lane="seeker", cx=385,  cy=810,  w=200, h=88,  lines=["标注岗位下架"], fs=10),
    "record": dict(kind="process", lane="system", cx=830,  cy=660,  w=280, h=88,  lines=["记录标注待核实"], fs=11),
    "gate2":  dict(kind="diamond", lane="admin",  cx=1245, cy=470,  w=240, h=160, lines=["② 核实标注", "是否成立？"], fs=10),
    "confirm": dict(kind="process", lane="admin", cx=1142, cy=270, w=185, h=88, lines=["确认下架", "并发通知"], fs=10),
    "dismiss": dict(kind="process", lane="admin", cx=1347, cy=270, w=185, h=88, lines=["驳回标注", "通知未成立"], fs=10),
    "end":    dict(kind="capsule", lane="seeker", cx=275,  cy=110,  w=200, h=64,  lines=["结束"], fs=12),
    # 采集旁支（虚线）
    "collect": dict(kind="process", lane="system", cx=580, cy=2000, w=150, h=92, lines=["定时/手动", "采集三平台"], fs=9),
    "clean":   dict(kind="process", lane="system", cx=770, cy=2000, w=150, h=92, lines=["清洗去重", "并入库"], fs=9),
    "pool":    dict(kind="process", lane="system", cx=960, cy=2000, w=150, h=92, lines=["形成在招", "岗位池"], fs=9),
}

EDGES: list[tuple[str | None, str | None]] = []


def rect_of(n: dict) -> tuple[float, float, float, float]:
    return n["cx"] - n["w"] / 2, n["cy"] - n["h"] / 2, n["w"], n["h"]


def top(n: dict) -> float:
    return n["cy"] + n["h"] / 2


def bottom(n: dict) -> float:
    return n["cy"] - n["h"] / 2


def left(n: dict) -> float:
    return n["cx"] - n["w"] / 2


def right(n: dict) -> float:
    return n["cx"] + n["w"] / 2


def build_figure(out_path: Path, verbose: bool = True) -> None:
    fig = plt.figure(figsize=(W / DPI, H / DPI), dpi=DPI, facecolor=PAPER)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal", adjustable="box")
    ax.axis("off")

    # ------------------------------------------------------------ 泳道与标题栏
    for key, (x0, x1, name) in LANES.items():
        ax.add_patch(Rectangle((x0, LANE_BOTTOM), x1 - x0, LANE_TOP - LANE_BOTTOM,
                               facecolor=LANE_BG, edgecolor=LANE_EDGE,
                               linewidth=1.4, zorder=1))
        ax.add_patch(Rectangle((x0, HEADER_Y), x1 - x0, HEADER_H,
                               facecolor=TITLE_BG, edgecolor=TITLE_EDGE,
                               linewidth=1.4, zorder=2))
        fs = 13 if key != "system" else 11
        ax.text((x0 + x1) / 2, HEADER_Y + HEADER_H / 2, name,
                ha="center", va="center", fontsize=fs, fontproperties=FPB,
                color=INK, zorder=3)

    ax.text(W / 2, 2278, "智能招聘系统 · 核心业务流程图（跨角色泳道）",
            ha="center", va="center", fontsize=16, fontproperties=FPB,
            color=INK, zorder=3)
    ax.text(W / 2, 2128,
            "实线箭头＝主流程　｜　橙色虚线＝采集旁支与岗位池供给　｜　红色虚线＝结构门不通过回退　｜　菱形＝判断（是 / 否）",
            ha="center", va="center", fontsize=7.6, fontproperties=FP,
            color=GRAY, zorder=3)

    # ------------------------------------------------------------ 绘图原语
    def text_at(x, y, s, size, color=INK, bold=False, ha="center", va="center", zorder=6):
        ax.text(x, y, s, ha=ha, va=va, fontsize=size, color=color,
                fontproperties=FPB if bold else FP, zorder=zorder)

    def path(points, src=None, dst=None, color=BLUE, lw=2.2, dash="-",
             arrow=True, ms=15, zorder=3):
        """正交折线；最后一段带实心箭头。src/dst 记入 EDGES 供自检。"""
        if src and dst:
            EDGES.append((src, dst))
        for i in range(len(points) - 1):
            p1, p2 = points[i], points[i + 1]
            if i == len(points) - 2 and arrow:
                ax.add_patch(FancyArrowPatch(p1, p2, arrowstyle="-|>",
                                             mutation_scale=ms, color=color,
                                             linewidth=lw, linestyle=dash,
                                             shrinkA=0, shrinkB=0, zorder=zorder))
            else:
                ax.add_line(Line2D([p1[0], p2[0]], [p1[1], p2[1]],
                                   color=color, linewidth=lw, linestyle=dash,
                                   solid_capstyle="round", zorder=zorder))

    def tag(x, y, s, color=BLUE):
        ax.text(x, y, s, ha="center", va="center", fontsize=9,
                fontproperties=FP, color=color, zorder=7,
                bbox=dict(boxstyle="round,pad=0.22", facecolor=WHITE,
                          edgecolor=color, linewidth=0.8))

    def draw_node(key: str, n: dict) -> None:
        x, y, w, h = rect_of(n)
        if n["kind"] == "capsule":
            ax.add_patch(FancyBboxPatch((x, y), w, h,
                                        boxstyle="round,pad=0,rounding_size=%s" % (h / 2),
                                        facecolor=BLUE, edgecolor=BLUE_D,
                                        linewidth=1.8, zorder=4))
        elif n["kind"] == "diamond":
            cx, cy = n["cx"], n["cy"]
            ax.add_patch(Polygon([(cx, cy + h / 2), (cx + w / 2, cy),
                                 (cx, cy - h / 2), (cx - w / 2, cy)],
                                closed=True, facecolor=BLUE_J, edgecolor=BLUE_D,
                                linewidth=2.0, zorder=4))
        else:
            ax.add_patch(Rectangle((x, y), w, h, facecolor=BLUE,
                                   edgecolor=BLUE_D, linewidth=1.8, zorder=4))
        text_at(n["cx"], n["cy"], "\n".join(n["lines"]), n["fs"],
                color=WHITE, ha="center", va="center", zorder=5)
        # 多行文字用 linespacing 收紧，避免两行贴边
        ax.texts[-1].set_linespacing(1.30)

    # ------------------------------------------------------------ 主流程连线
    N = NODES
    # 开始 → 上传
    path([(N["start"]["cx"], bottom(N["start"])), (N["start"]["cx"], top(N["upload"]))],
         "start", "upload")
    # 上传 → 菱形①（走线带 y=1858）
    path([(N["upload"]["cx"], bottom(N["upload"])), (275, 1858), (790, 1858),
          (790, top(N["gate1"]))], "upload", "gate1")
    # 菱形① 是 → 结构化解析落库
    path([(790, bottom(N["gate1"])), (790, 1632), (840, 1632),
          (840, top(N["parse"]))], "gate1", "parse")
    tag(710, 1635, "是")
    # 菱形① 否 → 标记未识别
    path([(left(N["gate1"]), N["gate1"]["cy"]), (590, 1740),
          (590, top(N["reject"]))], "gate1", "reject", color=RED, dash=(0, (6, 4)))
    tag(545, 1690, "否", color=RED)
    # 标记未识别 → 回到上传（红色虚线，左侧专用通道 x=90）
    path([(left(N["reject"]), N["reject"]["cy"]), (90, 1560), (90, 1940),
          (left(N["upload"]), 1940)], "reject", "upload",
         color=RED, dash=(0, (6, 4)), lw=2.0)
    text_at(300, 1578, "重新上传（修正后重试）", 7.6, color=RED)
    # 解析落库 → 查看结构化结果（走线带 y=1485）
    path([(N["parse"]["cx"], bottom(N["parse"])), (840, 1485), (275, 1485),
          (275, top(N["view"]))], "parse", "view")
    # 查看 → 搜索或智能匹配
    path([(N["view"]["cx"], bottom(N["view"])), (275, top(N["search"]))],
         "view", "search")
    # 搜索 → 五维打分排序（走线带 y=1185）
    path([(N["search"]["cx"], bottom(N["search"])), (275, 1185), (830, 1185),
          (830, top(N["score"]))], "search", "score")
    text_at(550, 1202, "智能匹配", 7.6, color=GRAY)
    # 五维打分 → 查看推荐列表（走线带 y=1035）
    path([(N["score"]["cx"], bottom(N["score"])), (830, 1035), (275, 1035),
          (275, top(N["recommend"]))], "score", "recommend")
    # 推荐列表 → 投递 / 标注（走线带 y=885，两条分叉）
    path([(275, bottom(N["recommend"])), (275, 885), (165, 885),
          (165, top(N["apply"]))], "recommend", "apply")
    path([(275, 885), (385, 885), (385, top(N["report"]))], "recommend", "report")
    text_at(120, 900, "投递", 7.6, color=GRAY)
    text_at(430, 900, "标注", 7.6, color=GRAY)
    # 投递 → 结束（左侧专用通道 x=90）
    path([(165, bottom(N["apply"])), (90, 766), (90, 110),
          (left(N["end"]), 110)], "apply", "end")
    text_at(105, 440, "投递完成", 7.6, color=GRAY, ha="left")
    # 标注 → 系统记录标注（走线带 y=735）
    path([(385, bottom(N["report"])), (385, 735), (830, 735),
          (830, top(N["record"]))], "report", "record")
    # 记录标注 → 管理员核实菱形②（走线带 y=583）
    path([(830, bottom(N["record"])), (830, 583), (1245, 583),
          (1245, top(N["gate2"]))], "record", "gate2")
    # 菱形② 是（成立）→ 确认下架并通知
    path([(1245, bottom(N["gate2"])), (1245, 352), (1142, 352),
          (1142, top(N["confirm"]))], "gate2", "confirm")
    tag(1160, 378, "是")
    # 菱形② 否（未成立）→ 驳回并通知
    path([(right(N["gate2"]), N["gate2"]["cy"]), (1410, 470), (1410, 352),
          (1347, 352), (1347, top(N["dismiss"]))], "gate2", "dismiss")
    tag(1380, 495, "否")
    # 两个结果 → 结束（底部空白带 y=55 汇流）
    path([(1142, bottom(N["confirm"])), (1142, 55), (1245, 55)],
         "confirm", None, arrow=False)
    path([(1347, bottom(N["dismiss"])), (1347, 55), (1245, 55)],
         "dismiss", None, arrow=False)
    path([(1245, 55), (275, 55), (275, bottom(N["end"]))], None, "end")

    # ------------------------------------------------------------ 采集旁支（虚线）
    text_at(770, 2075, "旁支｜采集端（定时 / 手动，BOSS · 猎聘 · 智联）", 8.4,
            color=ORANGE, bold=True)
    path([(right(N["collect"]), 2000), (left(N["clean"]), 2000)],
         "collect", "clean", color=ORANGE, dash=(0, (6, 4)), lw=2.0, ms=12)
    path([(right(N["clean"]), 2000), (left(N["pool"]), 2000)],
         "clean", "pool", color=ORANGE, dash=(0, (6, 4)), lw=2.0, ms=12)
    # 岗位池专用竖直通道 x=1005
    ax.add_line(Line2D([1005, 1005], [bottom(N["pool"]), 1185],
                       color=ORANGE, linewidth=2.0,
                       linestyle=(0, (6, 4)), zorder=3))
    # 岗位池 → 搜索（供给岗位检索）
    path([(1005, 1335), (400, 1335), (400, top(N["search"]))],
         "pool", "search", color=ORANGE, dash=(0, (6, 4)), lw=2.0, ms=12)
    text_at(700, 1352, "岗位池供给检索", 7.6, color=ORANGE)
    # 岗位池 → 五维打分（供给匹配）
    path([(1005, 1185), (930, 1185), (930, top(N["score"]))],
         "pool", "score", color=ORANGE, dash=(0, (6, 4)), lw=2.0, ms=12)
    text_at(770, 1925, "岗位池：在招 1957 条 · 有 JD 正文 1124 条", 7.6, color=GRAY)
    text_at(770, 1895, "口径：status=1 且 jd_text ≥ 80 字", 7.0, color=GRAY)

    # ------------------------------------------------------------ 节点（压在连线上方）
    for key, n in NODES.items():
        draw_node(key, n)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=DPI, facecolor=PAPER, edgecolor=PAPER)
    plt.close(fig)
    if verbose:
        print(f"[OK] {out_path}  {W}x{H}px  节点={len(NODES)}  连线={len(EDGES)}")


# ---------------------------------------------------------------- 自检
def validate() -> list[str]:
    """返回问题清单；空列表表示通过。"""
    problems: list[str] = []
    # 用码点构造，避免源码文件本身出现被检查的词；运行时仍逐字检查节点文字
    banned = ("\u8bba\u6587", "\u8bfe\u9898")
    for key, n in NODES.items():
        x0, x1, _ = LANES[n["lane"]]
        if left(n) < x0 or right(n) > x1:
            problems.append(f"节点 {key} 越出 {n['lane']} 泳道："
                            f"[{left(n):.0f}, {right(n):.0f}] 不在 [{x0}, {x1}]")
        for line in n["lines"]:
            for w in banned:
                if w in line:
                    problems.append(f"节点 {key} 出现禁用词「{w}」")
        if bottom(n) < LANE_BOTTOM or top(n) > LANE_TOP:
            problems.append(f"节点 {key} 越出泳道上下边界")

    indeg = {k: 0 for k in NODES}
    outdeg = {k: 0 for k in NODES}
    for src, dst in EDGES:
        if src:
            outdeg[src] += 1
        if dst:
            indeg[dst] += 1
    for key in NODES:
        if key in ("start", "collect"):
            if indeg[key] != 0:
                problems.append(f"起点 {key} 不应有入线")
        elif indeg[key] == 0:
            problems.append(f"节点 {key} 没有入线（断头）")
    if outdeg["gate1"] != 2 or outdeg["gate2"] != 2:
        problems.append(f"菱形出线数不对：①={outdeg['gate1']} ②={outdeg['gate2']}（应各为 2）")
    if indeg["end"] < 1:
        problems.append("结束节点没有入线")
    return problems


def main() -> None:
    ap = argparse.ArgumentParser(description="T197 核心业务流程图（三泳道）")
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--list", action="store_true", help="打印节点清单与自检结果，不出图")
    args = ap.parse_args()

    if args.list:
        for key, n in NODES.items():
            print(f"{key:10s} | {n['lane']:6s} | {n['kind']:8s} | " + " / ".join(n["lines"]))
        print(f"\n节点 {len(NODES)} 个；泳道分组：")
        for lane in LANES:
            print(f"  {lane}: " + "、".join(k for k, v in NODES.items() if v["lane"] == lane))
        build_figure(Path("E:/ds/.bak-t197/_selfcheck.png"), verbose=False)
        problems = validate()
        print(f"\n连线 {len(EDGES)} 条；自检：" + ("通过" if not problems else "未通过"))
        for p in problems:
            print("  - " + p)
        return

    build_figure(args.out)
    problems = validate()
    if problems:
        print("[自检未通过]")
        for p in problems:
            print("  - " + p)
        raise SystemExit(1)
    print("[自检通过] 节点均在所属泳道内、两个菱形各 2 条出线、除起点外无断头线、无禁用词")


if __name__ == "__main__":
    main()
