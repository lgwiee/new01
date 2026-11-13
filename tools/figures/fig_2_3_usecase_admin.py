# -*- coding: utf-8 -*-
"""图2.3 管理员用例图（T177 更新）。

T177 新增用例：采集额度（按平台）、下架扫描（含比例护栏）、发布管理、采集错误字典。
事实来源：
* 采集额度 CrawlBudgetService / CrawlBudgetProperties（按 platform 分行：boss / liepin / zhilian）
* 下架扫描 admin-service JobOfflineSweeper（每天 03:30，预览端点 + 候选/在招 > 30% 返回 409 的护栏）
* 发布管理 admin-service 发布相关接口 + frontEnd/src/views/admin
* 采集错误字典 PlatformFailures / 采集错误码
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 15.0, 8.80
fig, ax = canvas(W, H, y0=0.15)

CASES = [
    "登录（账号密码 · 管理员角色）",
    "查看数据仪表盘（岗位 / 用户 / 采集统计）",
    "岗位管理（筛选 / 上下架 / 删除）",
    "用户管理（查看 / 启用禁用）",
    "发起岗位数据采集任务",
    "查看采集任务监控与进度",
    "采集额度管理（按平台预占 / 结算）",
    "僵尸岗下架扫描（预览 + 比例护栏）",
    "发布管理（版本与公告）",
    "采集错误字典（错误码与处理建议）",
]

BX, BY, BW, BH = 3.55, 0.58, 11.15, 7.82
rect(ax, BX, BY, BW, BH, fc="#FBFCFE", ec=BLUE, lw=1.0, zorder=1)
ax.text(BX + 0.14, BY + BH - 0.25, "智能简历解析与岗位匹配推荐系统 · 管理端", ha="left",
        va="center", fontsize=6.8, fontweight="bold", color=INK, zorder=2)

AX = 1.55
actor(ax, AX, 2.30, "管理员")
hand = (AX + 0.42, 3.98)

n = len(CASES)
EW, EH = 8.35, 0.60
gap = (BH - 0.72 - n * EH) / (n - 1)
y = BY + BH - 0.58
for text in CASES:
    ellipsis_uml(ax, BX + 1.35, y - EH, EW, EH, text, fs=6.5)
    ax.add_line(Line2D([hand[0], BX + 1.35], [hand[1], y - EH / 2], color=GRAY, lw=0.6,
                       linestyle=(0, (3, 2)), zorder=1))
    y -= EH + gap

ax.text(W / 2, 0.28,
        "说明：额度按平台（boss / liepin / zhilian）独立记账；下架扫描默认只预览，"
        "候选超过在招岗位 30% 时接口返回 409，需显式确认才执行。",
        ha="center", va="center", fontsize=5.8, color=GRAY)

save(fig, "fig2_3_usecase_admin", "10 个用例；新增额度/下架扫描/发布/错误字典")
