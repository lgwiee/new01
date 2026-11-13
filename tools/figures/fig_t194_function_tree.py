# -*- coding: utf-8 -*-
"""T194 功能结构图：智能招聘系统 → 一级模块 → 二级功能。

老师给的示例是「黑马书屋」那种图：系统总框 → 3~4 个一级模块 → 每个模块 2~3 个功能，
方块 + 箭头 + 竖排文字 + 黑白线框。本图按 T194 工单里那份**真实功能清单**画，
三个一级模块、16 个二级功能，不新增、不删减、不改名。

唯一事实来源就是本文件里的 TREE。文字答案（E:\\ds\\交付\\T194-文字答案.md）
用的功能名必须与 TREE 完全一致，改功能时两边一起改。

代码依据（功能名 → 页面 / 路由）：
  求职端账号      frontEnd/src/views/login/*、views/seeker/Profile.vue、/api/user/**
  求职端简历      views/seeker/ResumeUpload.vue、/api/resume/**
  求职端岗位      views/seeker/JobList.vue、MyApplications.vue、/api/job/list、/api/application
  智能匹配        views/seeker/MatchRecommend.vue、MatchDetail.vue、/api/match/**
  求职辅助        views/seeker/QuestionBank.vue、StoryLibrary.vue、Notifications.vue
  管理端六项      views/admin/JobManage.vue、OfflineReportQueue.vue、SpiderControl.vue、
                  ReleaseManager.vue、UserManage.vue、Dashboard.vue（/admin/**）
  采集端五项目    E:\\SHUJV\\demo\\boss-agent-cli\\api_server.py、console/、auth/，
                  job-service 的 JobIngestServiceImpl、CrawlBudgetController、JobJdBackfillController

运行（本机 D:\\python\\python.exe 带 matplotlib 3.10，勿用默认 3.13 解释器）：
  D:/python/python.exe fig_t194_function_tree.py
  D:/python/python.exe fig_t194_function_tree.py --out E:/ds/.bak-t194/draft.png
  D:/python/python.exe fig_t194_function_tree.py --list     # 只打印 16 个功能名，供图文一致性核对

输出：2600 x 1500 px、白底、纯黑白线框；所有框内文字竖排（ASCII 连写如 JD 保持一行）。
"""
from __future__ import annotations

import argparse
import re
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.font_manager import FontProperties
from matplotlib.patches import FancyArrowPatch, Rectangle

# ---------------------------------------------------------------- 唯一事实来源
TREE = {
    "智能招聘系统": {
        "求职端": ["账号", "简历", "岗位", "智能匹配", "求职辅助"],
        "管理端": ["岗位管理", "标注核实", "采集控制", "发布管理", "用户管理", "数据看板"],
        "采集端": ["采集任务", "JD 正文回填", "去重入库", "登录态管理", "额度与失败退回"],
    }
}

DEFAULT_OUT = Path("E:/ds/交付/T194-功能结构图.png")

# ---------------------------------------------------------------- 画布（单位 px，200dpi）
W, H = 2600, 1500
DPI = 200
INK = "#000000"
PAPER = "#FFFFFF"
FONT_PATH = Path("C:/Windows/Fonts/simhei.ttf")   # 黑体，线框图里比雅黑更利落
FP = FontProperties(fname=str(FONT_PATH)) if FONT_PATH.exists() else FontProperties(family="SimHei")

# 版面参数
LEAF_W, LEAF_GAP = 112, 28
LEAF_H, LEAF_Y = 500, 100
MOD_W, MOD_H, MOD_Y = 220, 230, 700
ROOT_W, ROOT_H, ROOT_Y = 340, 380, 1080
BUS_1, BUS_2 = 1010, 650           # 系统→模块、模块→功能 的横向汇流线高度
GROUP_GAP = 130
LINE_W, ARROW_W = 2.2, 1.8
LEAD_ROOT, LEAD_MODULE, LEAD_LEAF = 1.05, 1.12, 1.20


def vtokens(label: str) -> list[str]:
    """竖排分词：汉字一字一行，连续的 ASCII（如 JD）合成一行，空白丢弃。"""
    text = label.replace(" ", "")
    out: list[str] = []
    for ch in text:
        if re.match(r"[0-9A-Za-z]", ch) and out and re.match(r"^[0-9A-Za-z]+$", out[-1]):
            out[-1] += ch
        else:
            out.append(ch)
    return out


def vertical_text(ax, cx: float, cy: float, label: str, size: float, leading: float) -> None:
    """框内竖排文字，居中。leading 是行距倍数：黑体字形偏高，1.0 会上下贴字甚至叠笔画。"""
    ax.text(
        cx, cy, "\n".join(vtokens(label)),
        ha="center", va="center", multialignment="center",
        fontsize=size, fontproperties=FP, linespacing=leading,
        color=INK, zorder=3,
    )


def box(ax, x: float, y: float, w: float, h: float, label: str,
        size: float, leading: float) -> tuple[float, float]:
    ax.add_patch(Rectangle((x, y), w, h, fill=True, facecolor=PAPER,
                           edgecolor=INK, linewidth=LINE_W, zorder=2))
    vertical_text(ax, x + w / 2, y + h / 2, label, size, leading)
    return x + w / 2, y + h / 2


def arrow(ax, points: list[tuple[float, float]]) -> None:
    """正交折线，最后一段带实心箭头。"""
    xs = [p[0] for p in points]
    ys = [p[1] for p in points]
    ax.plot(xs[:-1], ys[:-1], color=INK, lw=ARROW_W, solid_capstyle="round", zorder=1)
    ax.add_patch(FancyArrowPatch(points[-2], points[-1], arrowstyle="-|>",
                                 mutation_scale=20, lw=ARROW_W, color=INK,
                                 shrinkA=0, shrinkB=0, zorder=1))


def build(out_path: Path) -> None:
    leaves = [name for mods in TREE.values() for names in mods.values() for name in names]
    assert len(TREE) == 1 and sum(len(v) for v in TREE.values()) == 3, "一级模块必须是 3 个"
    assert len(leaves) == 16 and len(set(leaves)) == 16, "二级功能必须恰好 16 个且互不重复"
    # 最长竖排标签的高度校验：字号(pt) * 行距 * dpi/72 * 行数 + 上下各 20px 余量
    longest = max(len(vtokens(n)) for n in leaves)
    need = longest * 19 * LEAD_LEAF * DPI / 72 + 40
    assert need <= LEAF_H, f"最长标签需要 {need:.0f}px，功能框只有 {LEAF_H}px，会裁字"

    fig = plt.figure(figsize=(W / DPI, H / DPI), dpi=DPI, facecolor=PAPER)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal", adjustable="box")
    ax.axis("off")

    root_label = next(iter(TREE))
    mods = TREE[root_label]
    widths = [len(names) * LEAF_W + (len(names) - 1) * LEAF_GAP for names in mods.values()]
    total = sum(widths) + GROUP_GAP * (len(widths) - 1)
    gx = (W - total) / 2

    root_cx, _ = box(ax, (W - ROOT_W) / 2, ROOT_Y, ROOT_W, ROOT_H,
                     root_label, 20, LEAD_ROOT)

    for (mod_name, names), gw in zip(mods.items(), widths):
        mod_cx = gx + gw / 2
        box(ax, mod_cx - MOD_W / 2, MOD_Y, MOD_W, MOD_H,
            mod_name, 20, LEAD_MODULE)
        arrow(ax, [(root_cx, ROOT_Y), (root_cx, BUS_1), (mod_cx, BUS_1), (mod_cx, MOD_Y + MOD_H)])

        for i, name in enumerate(names):
            lx = gx + i * (LEAF_W + LEAF_GAP)
            leaf_cx = lx + LEAF_W / 2
            box(ax, lx, LEAF_Y, LEAF_W, LEAF_H, name, 19, LEAD_LEAF)
            arrow(ax, [(mod_cx, MOD_Y), (mod_cx, BUS_2),
                       (leaf_cx, BUS_2), (leaf_cx, LEAF_Y + LEAF_H)])
        gx += gw + GROUP_GAP

    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(out_path, dpi=DPI, facecolor=PAPER, edgecolor=PAPER)
    plt.close(fig)
    print(f"[OK] {out_path}  {W}x{H}px  模块=3  功能={len(leaves)}")


def main() -> None:
    ap = argparse.ArgumentParser(description="T194 功能结构图（竖排 / 黑白线框）")
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT)
    ap.add_argument("--list", action="store_true", help="只打印功能名清单，供图文一致性核对")
    args = ap.parse_args()

    if args.list:
        for mod, names in next(iter(TREE.values())).items():
            print(f"{mod}: " + "、".join(names))
        return
    print("一级模块 / 二级功能：")
    for mod, names in next(iter(TREE.values())).items():
        print(f"  {mod}: " + "、".join(names))
    build(args.out)


if __name__ == "__main__":
    main()
