# -*- coding: utf-8 -*-
"""图3.1 数据库模型图（T177 重画，只画 26 张业务表）。

事实来源（全部实测，不凭记忆）
------------------------------
* 表清单与 26/8/5 分类：information_schema.tables where table_schema='smart_resume'
  （39 = 业务 26 + _bak_/backup 8 + t116_dedup_ 5），与 §3.1、§附录 正文逐条对应。
* 主键：information_schema.columns.column_key='PRI'
  注意 craw_page_reservation 的主键是 reservation_id，t19_expected_case / user_report_stat
  的主键不是 id —— 这几个和直觉不一样，所以按查询结果画。
* 外键：information_schema.key_column_usage（referenced_table_name 非空），共 19 条真实约束，
  不是"MUL 索引"推测出来的。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

# (表名, 主键, 外键列表)
GROUPS = [
    ("账号与安全 · 5 张", [
        ("sys_user", "id", []),
        ("user_oauth", "id", ["user_id"]),
        ("password_reset_token", "id", ["user_id"]),
        ("user_ai_config", "id", ["user_id"]),
        ("user_ai_provider", "id", []),
    ]),
    ("简历与技能明细 · 4 张", [
        ("resume", "id", ["user_id"]),
        ("resume_education", "id", ["resume_id"]),
        ("resume_work_experience", "id", ["resume_id"]),
        ("resume_skill", "id", ["resume_id", "skill_id"]),
    ]),
    ("技能字典 · 2 张", [
        ("skill_tag", "id", []),
        ("skill_relation", "id", ["parent_skill_id", "child_skill_id"]),
    ]),
    ("岗位与采集 · 7 张", [
        ("job", "id", []),
        ("job_skill", "id", ["job_id", "skill_id"]),
        ("crawl_task", "id", []),
        ("crawl_daily_budget", "id", []),
        ("crawl_page_reservation", "reservation_id", []),
        ("spider_log", "id", []),
        ("job_offline_report", "id", []),
    ]),
    ("匹配与投递 · 2 张", [
        ("match_record", "id", ["user_id", "resume_id", "job_id"]),
        ("application", "id", ["user_id", "job_id"]),
    ]),
    ("题库 / 素材 / 通知 · 3 张", [
        ("interview_question", "id", []),
        ("interview_story", "id", ["user_id"]),
        ("notification", "id", ["user_id"]),
    ]),
    ("可信度与统计 · 3 张", [
        ("company_verify_cache", "id", []),
        ("user_report_stat", "user_id", []),
        ("t19_expected_case", "job_id", []),
    ]),
]

W, H = 16.0, 11.85
fig, ax = canvas(W, H, y0=0.20)

CARD_H, CARD_GAP = 0.80, 0.05
COLS = [0.32, 5.56, 10.80]
COL_W = 4.86
CARD_W = 4.54
PK_F, PK_E = "#FFE699", "#BF8F00"
FK_F, FK_E = "#C6E0B4", "#38761D"


def chip(x, y, text, fc, ec, fs=4.9):
    ax.text(x, y, text, ha="left", va="center", fontsize=fs, color="#222222", zorder=6,
            bbox=dict(boxstyle="round,pad=0.16", facecolor=fc, edgecolor=ec,
                      linewidth=0.5))
    return x + 0.30


def draw_group(x, y_top, name, tables, accent=BLUE):
    """画一组，返回底部 y。"""
    h = 0.40 + len(tables) * (CARD_H + CARD_GAP) + 0.10
    rect(ax, x, y_top - h, COL_W, h, fc="#FCFDFF", ec="#C9D6E8", lw=0.8, zorder=1)
    rect(ax, x, y_top - 0.40, COL_W, 0.40, fc="#E8EEF7", ec="#C9D6E8", lw=0.8, zorder=2)
    ax.text(x + 0.14, y_top - 0.20, name, ha="left", va="center", fontsize=6.2,
            fontweight="bold", color=INK, zorder=3)
    cy = y_top - 0.46
    for tname, pk, fks in tables:
        box(ax, x + 0.14, cy - CARD_H, CARD_W, CARD_H, "", fc=WHITE, ec="#B7C7DB",
            lw=0.7, r=0.06, zorder=3)
        ax.text(x + 0.24, cy - 0.26, tname, ha="left", va="center", fontsize=6.0,
                fontweight="bold", color=BLUE_D, zorder=4)
        yy = cy - 0.64
        cx = chip(x + 0.24, yy, "PK", PK_F, PK_E)
        ax.text(cx, yy, pk, ha="left", va="center", fontsize=5.2, color="#222222", zorder=5)
        if fks:
            fx = cx + len(pk) * 0.086 + 0.26
            for k, fk in enumerate(fks[:3]):
                fx = chip(fx, yy, "FK", FK_F, FK_E)
                ax.text(fx, yy, fk, ha="left", va="center", fontsize=5.2,
                        color="#222222", zorder=5)
                fx += len(fk) * 0.082 + 0.26
        cy -= CARD_H + CARD_GAP
    return y_top - h


TOP = 11.62
y1 = draw_group(COLS[0], TOP, GROUPS[0][0], GROUPS[0][1])
y1 = draw_group(COLS[0], y1 - 0.16, GROUPS[1][0], GROUPS[1][1])
y2 = draw_group(COLS[1], TOP, GROUPS[2][0], GROUPS[2][1])
y2 = draw_group(COLS[1], y2 - 0.16, GROUPS[3][0], GROUPS[3][1])
y3 = draw_group(COLS[2], TOP, GROUPS[4][0], GROUPS[4][1])
y3 = draw_group(COLS[2], y3 - 0.16, GROUPS[5][0], GROUPS[5][1])
y3 = draw_group(COLS[2], y3 - 0.16, GROUPS[6][0], GROUPS[6][1])

# ------------------------------------------------------------------ 底部：图例 + 说明
base = min(y1, y2, y3) - 0.18
BH = 1.66
rect(ax, 0.32, base - BH, 15.40, BH, fc="#FAFBFD", ec="#C9D6E8", lw=0.8, zorder=1)

cx = chip(0.52, base - 0.30, "PK", PK_F, PK_E)
ax.text(cx, base - 0.30, "主键字段", ha="left", va="center", fontsize=5.6, color=INK)
cx = chip(2.55, base - 0.30, "FK", FK_F, FK_E)
ax.text(cx, base - 0.30, "外键字段（全库共 19 条真实外键约束）", ha="left", va="center",
        fontsize=5.6, color=INK)
ax.text(9.55, base - 0.30, "业务表合计 26 张", ha="left", va="center", fontsize=5.6,
        color=INK, fontweight="bold")

LINES = [
    "另有迁移备份表 8 张：job_bak_t160 / job_bak_t163 / job_bak_t166 / job_bak_t171 / "
    "job_description_backup_t100 /",
    "crawl_daily_budget_bak_t168 / crawl_page_reservation_bak_t168 / interview_question_bak_t169；"
    "数据去重回滚表 5 张：t116_dedup_map 系列。",
    "两类合计 13 张，全库 39 张。它们只作迁移快照与回滚依据，不参与业务读写，故不画入本图。",
]
y = base - 0.62
for ln in LINES:
    ax.text(0.52, y, ln, ha="left", va="center", fontsize=5.3, color=GRAY)
    y -= 0.26

ax.text(0.52, base - 1.46,
        "主外键主线：sys_user → resume → resume_education / resume_work_experience / resume_skill → skill_tag；"
        "job → job_skill → skill_tag；→ match_record → application",
        ha="left", va="center", fontsize=5.3, color=INK)

save(fig, "fig3_1_dbmodel",
     "26 张业务表；PK/FK 取自 information_schema，非推测")
