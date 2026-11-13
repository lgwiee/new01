# -*- coding: utf-8 -*-
"""T195 老师第二题：Navicat 风格数据库关系图（smart_resume）。

事实来源
--------
字段名、字段类型、主键、19 条物理外键全部来自 information_schema，
脚本 --refresh 会重新执行 SQL 生成 .bak-t195/schema_*.tsv 快照；
绘图时只认这份快照，图上的每个 (表, 字段, 类型) 都会与快照逐项校验。

用法
----
  set MYSQL_PWD=<本机 MySQL 密码>          (不写进脚本、不写进仓库)
  python fig_t195_er.py --refresh          # 从库里重新取字段/外键
  python fig_t195_er.py                    # 用快照出图
  python fig_t195_er.py --out <路径>       # 改产物路径

产物
----
  E:\\ds\\交付\\T195-数据库ER图.png        （默认，>=1800px 宽、白底）
  .bak-t195/field_manifest.tsv            （图上出现的全部字段+类型）
  .bak-t195/verify_report.txt             （19 条外键、碰撞、节选校验报告）

约束（改动前先想清楚会坏什么）
------------------------------
* 19 条连线一条不改：EXPECTED_FK_NAMES 与库里快照双向断言，缺/多都会直接退出。
* 每表节选 5~8 个字段，但 PK 与该表所有 FK 列必须在图上，脚本强制断言。
* 线段只走表框之外的通道（列内 lane 区 / 行间水平通道），并做碰撞检测。
"""
import argparse
import collections
import os
import subprocess
import sys

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.lines import Line2D
from matplotlib.patches import Circle, FancyArrowPatch, FancyBboxPatch, Rectangle

# ---------------------------------------------------------------- 路径与连接
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))          # tools/figures -> 项目根
BAK = os.path.join(ROOT, ".bak-t195")
DEFAULT_OUT = os.environ.get("T195_OUT", r"E:\ds\交付\T195-数据库ER图.png")

DB_HOST, DB_PORT, DB_USER, DB_NAME = "127.0.0.1", "3306", "root", "smart_resume"
MYSQL_CANDIDATES = [
    os.environ.get("MYSQL_EXE", ""),
    r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe",
    r"C:\Program Files\MySQL\MySQL Server 5.7\bin\mysql.exe",
    r"C:\xampp\mysql\bin\mysql.exe",
]

# ---------------------------------------------------------------- 16 张核心表
TABLES = [
    "sys_user", "resume", "resume_education", "resume_skill", "resume_work_experience",
    "skill_tag", "skill_relation", "job", "job_skill", "application", "match_record",
    "notification", "password_reset_token", "user_ai_config", "user_oauth", "interview_story",
]

# 工单里导出的 19 条真实外键名，一条不改；用作库快照的双向硬校验
EXPECTED_FK_NAMES = {
    "fk_app_user", "fk_app_job", "fk_story_user", "fk_js_job", "fk_js_skill",
    "fk_mr_job", "fk_mr_resume", "fk_mr_user", "fk_notify_user", "fk_rst_user",
    "fk_resume_user", "fk_edu_resume", "fk_rs_resume", "fk_rs_skill",
    "fk_work_resume", "fk_rel_child", "fk_rel_parent", "fk_ai_config_user",
    "fk_oauth_user",
}

# 图上展示的字段（列名只是筛选器，名字/类型/顺序一律取自库快照）。
# 规则：PK + 该表全部 FK 必选，其余挑主要业务字段，每表 <= 8 个。
SELECTION = {
    "sys_user": ["id", "username", "password", "role", "email", "status", "created_at"],
    "user_oauth": ["id", "user_id", "provider", "open_id", "access_token",
                   "refresh_token", "expires_at", "created_at"],
    "user_ai_config": ["id", "user_id", "provider", "model", "api_key_cipher",
                       "daily_quota", "used_today", "free_used"],
    "password_reset_token": ["id", "user_id", "token", "expires_at", "used", "created_at"],
    "resume": ["id", "user_id", "version", "parse_status", "full_name",
               "expected_city", "created_at"],
    "resume_education": ["id", "resume_id", "school_name", "degree", "major",
                         "duration", "description"],
    "resume_skill": ["id", "resume_id", "skill_id"],
    "resume_work_experience": ["id", "resume_id", "company_name", "position",
                               "duration", "description"],
    "skill_tag": ["id", "tag_name", "category"],
    "skill_relation": ["id", "parent_skill_id", "child_skill_id", "relation_type", "weight"],
    "job": ["id", "source", "title", "company_name", "city", "salary_min_k",
            "status", "offline_at"],
    "job_skill": ["id", "job_id", "skill_id", "weight"],
    "match_record": ["id", "user_id", "resume_id", "job_id", "match_score",
                     "score_detail", "is_favorite", "created_at"],
    "application": ["id", "user_id", "job_id", "match_id", "status", "source",
                    "applied_at", "created_at"],
    "notification": ["id", "user_id", "type", "biz_type", "biz_id", "link_url",
                     "is_read", "created_at"],
    "interview_story": ["id", "user_id", "title", "question_type", "origin",
                        "source_resume_id", "confirmed_at", "created_at"],
}

# 4 列 x 4 行；列 = 业务域聚合（后两列各含两个域，与设计说明的分组一致）
GRID = [
    ["sys_user", "user_oauth", "user_ai_config", "password_reset_token"],
    ["resume", "resume_education", "resume_skill", "resume_work_experience"],
    ["skill_tag", "skill_relation", "job", "job_skill"],
    ["match_record", "application", "notification", "interview_story"],
]
DOMAIN_LABELS = ["账号与安全域", "简历域", "岗位域 · 技能字典", "匹配与投递域 · 辅助域"]

# ---------------------------------------------------------------- 画布（单位 pt）
W, H = 1520, 1000
DPI = 200                                   # 输出 4222 x 2778 px
COL_X = [40, 400, 760, 1120]
LANE_W, BOX_W = 112, 230
ROW_GAP = 52
ROW_H = 15.5
HEAD_H, PAD = 25, 7
TOP0 = 906                                  # 第 0 行顶部
FOOT_TOP = 76

# 配色：按父表分组着色，方便一眼看清"谁被引用"
PARENT_COLOR = {
    "sys_user": "#2E6DA4",
    "resume": "#3E7C45",
    "job": "#C2681C",
    "skill_tag": "#7350A6",
}
BLUE_BAR = "#2E62A6"
BLUE_BAR_D = "#1E4B85"
BORDER = "#8CA3BF"
INK = "#20303F"
GRAY = "#5B6B7B"
ROW_BG_PK = "#FFF9E8"
ROW_BG_FK = "#F3FAF1"
ROW_BG = "#FFFFFF"
LINE_BG = "#FFFFFF"

plt.rcParams["font.sans-serif"] = ["Microsoft YaHei"]
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["pdf.fonttype"] = 42

# ---------------------------------------------------------------- 快照（真读库）
SQL_COLUMNS = """SELECT TABLE_NAME, ORDINAL_POSITION, COLUMN_NAME, COLUMN_TYPE,
COLUMN_KEY, IS_NULLABLE, IFNULL(COLUMN_COMMENT,'') FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA='smart_resume' AND TABLE_NAME IN ({})
ORDER BY TABLE_NAME, ORDINAL_POSITION;"""
SQL_FKS = """SELECT CONSTRAINT_NAME, TABLE_NAME, COLUMN_NAME,
REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME
FROM information_schema.KEY_COLUMN_USAGE
WHERE TABLE_SCHEMA='smart_resume' AND REFERENCED_TABLE_NAME IS NOT NULL
ORDER BY TABLE_NAME, COLUMN_NAME;"""
SQL_INDEXES = """SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, SEQ_IN_INDEX, COLUMN_NAME
FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='smart_resume'
AND TABLE_NAME IN ('notification','match_record','skill_relation','job_skill','resume_skill')
ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX;"""
SQL_FACTS = """SELECT 'tables_total', COUNT(*) FROM information_schema.TABLES
WHERE TABLE_SCHEMA='smart_resume'
UNION ALL SELECT 'fk_count', COUNT(*) FROM information_schema.KEY_COLUMN_USAGE
WHERE TABLE_SCHEMA='smart_resume' AND REFERENCED_TABLE_NAME IS NOT NULL
UNION ALL SELECT 'sys_user_total', COUNT(*) FROM sys_user
UNION ALL SELECT 'job_status_1', COUNT(*) FROM job WHERE status=1;"""


def mysql_exe():
    for p in MYSQL_CANDIDATES:
        if p and os.path.isfile(p):
            return p
    raise RuntimeError("找不到 mysql.exe，请设置环境变量 MYSQL_EXE 指向客户端")


def run_sql(sql):
    exe = mysql_exe()
    env = dict(os.environ)
    if not env.get("MYSQL_PWD"):
        raise RuntimeError("请先设置环境变量 MYSQL_PWD（密码不写进脚本）")
    cmd = [exe, "-h", DB_HOST, "-P", DB_PORT, "-u", DB_USER,
           "--database", DB_NAME, "-N", "-B",
           "--default-character-set=utf8mb4", "-e", sql]
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", env=env)
    if r.returncode != 0:
        raise RuntimeError("SQL 执行失败: " + (r.stderr or "").strip())
    return r.stdout


def refresh():
    os.makedirs(BAK, exist_ok=True)
    in_list = ",".join("'%s'" % t for t in TABLES)
    jobs = [
        ("schema_columns.tsv", SQL_COLUMNS.format(in_list)),
        ("schema_fks.tsv", SQL_FKS),
        ("schema_indexes.tsv", SQL_INDEXES),
        ("schema_facts.tsv", SQL_FACTS),
    ]
    for name, sql in jobs:
        with open(os.path.join(BAK, name), "w", encoding="utf-8", newline="") as f:
            f.write(run_sql(sql))
        print("[refresh] %s" % name)


def read_tsv(name, ncol):
    path = os.path.join(BAK, name)
    if not os.path.isfile(path):
        raise RuntimeError("缺少快照 %s，请先运行 --refresh" % path)
    rows = []
    with open(path, "r", encoding="utf-8") as f:
        for ln in f:
            ln = ln.rstrip("\r\n")
            if not ln:
                continue
            parts = ln.split("\t")
            if len(parts) < ncol:
                raise RuntimeError("快照列数异常: %s / %r" % (name, parts))
            rows.append(parts[:ncol])
    return rows


def load():
    cols = read_tsv("schema_columns.tsv", 6)     # 第 7 列注释含乱码，绘图不需要
    fks = read_tsv("schema_fks.tsv", 5)
    schema = collections.OrderedDict((t, []) for t in TABLES)
    for t, pos, name, ctype, ckey, nullable in cols:
        if t not in schema:
            raise RuntimeError("快照里出现清单外的表: %s" % t)
        schema[t].append({"pos": int(pos), "name": name, "type": ctype,
                          "key": ckey, "nullable": nullable})
    edges = []
    for cname, ct, ccol, pt, pcol in fks:
        edges.append({"name": cname, "child": ct, "col": ccol,
                      "parent": pt, "pcol": pcol})
    # ---- 硬校验：19 条、集合一致、父表/父列合法
    got_names = {e["name"] for e in edges}
    assert len(edges) == 19, "外键数不是 19，实际 %d" % len(edges)
    assert got_names == EXPECTED_FK_NAMES, (
        "外键清单与工单不一致，缺 %s / 多 %s" %
        (sorted(EXPECTED_FK_NAMES - got_names), sorted(got_names - EXPECTED_FK_NAMES)))
    for e in edges:
        assert e["child"] in TABLES and e["parent"] in TABLES, "外键涉及清单外表: %s" % e
        pks = [c["name"] for c in schema[e["parent"]] if c["key"] == "PRI"]
        assert e["pcol"] in pks, "外键 %s 的父列不是主键: %s" % (e["name"], e["pcol"])
    fk_by_table = collections.defaultdict(list)
    for e in edges:
        fk_by_table[e["child"]].append(e["col"])
    return schema, edges, fk_by_table


def select_columns(schema, fk_by_table):
    """返回每表要画的列（按库里的 ORDINAL_POSITION 排序），并强制校验。"""
    out, omitted = {}, {}
    by_name = {t: {c["name"]: c for c in schema[t]} for t in TABLES}
    for t in TABLES:
        want = set(SELECTION[t])
        pks = {c["name"] for c in schema[t] if c["key"] == "PRI"}
        need_fks = set(fk_by_table[t])
        assert want <= set(by_name[t]), "%s 有快照里不存在的字段: %s" % (t, sorted(want - set(by_name[t])))
        assert pks <= want, "%s 漏了主键 %s" % (t, sorted(pks - want))
        assert need_fks <= want, "%s 漏了外键列 %s" % (t, sorted(need_fks - want))
        assert len(want) <= 8, "%s 展示字段超过 8 个" % t
        out[t] = [by_name[t][c["name"]] for c in schema[t] if c["name"] in want]
        omitted[t] = len(schema[t]) - len(out[t])
    return out, omitted


# ---------------------------------------------------------------- 布局
COL_OF = {GRID[c][r]: c for c in range(4) for r in range(4)}
ROW_OF = {GRID[c][r]: r for c in range(4) for r in range(4)}


def box_height(n):
    return HEAD_H + PAD * 2 + n * ROW_H


def layout(display):
    row_max = [max(box_height(len(display[GRID[c][r]])) for c in range(4)) for r in range(4)]
    row_top = [TOP0 - sum(row_max[:r]) - r * ROW_GAP for r in range(4)]
    boxes = {}
    for c in range(4):
        for r in range(4):
            t = GRID[c][r]
            h = box_height(len(display[t]))
            center = row_top[r] - row_max[r] / 2.0
            top = center + h / 2.0
            left = COL_X[c] + LANE_W
            boxes[t] = {"c": c, "r": r, "left": left, "right": left + BOX_W,
                        "top": top, "bottom": top - h, "h": h}
            rows = {}
            y = top - HEAD_H - PAD - ROW_H / 2.0
            for col in display[t]:
                rows[col["name"]] = y
                y -= ROW_H
            boxes[t]["row_y"] = rows
    gaps = []                                     # 行间水平通道（无表框）
    for r in range(3):
        hi, lo = row_top[r] - row_max[r], row_top[r + 1]
        gaps.append((lo, hi))
    return boxes, row_top, row_max, gaps


def build_channels(row_top, row_max):
    """水平通道上的可用 y（每条跨列连线独占一条，保证线不穿表框）。"""
    ys = [914, 926]                              # 域标签条与第 0 行之间
    for r in range(3):
        hi, lo = row_top[r] - row_max[r], row_top[r + 1]
        ys += [lo + 10, lo + 26, lo + 42]
    ys.append(87)                                # 最后一行与脚注之间
    return ys


# ---------------------------------------------------------------- 绘图元件
def draw_key(ax, x, y):
    """金色钥匙图标（PK）。"""
    ax.add_patch(Circle((x, y + 2.2), 3.0, facecolor="#FFE7A6",
                        edgecolor="#B8860B", linewidth=0.8, zorder=8))
    ax.add_patch(Circle((x, y + 2.2), 1.1, facecolor=LINE_BG,
                        edgecolor="none", zorder=9))
    ax.add_line(Line2D([x + 3, x + 9], [y + 2.2, y + 2.2], color="#B8860B",
                       linewidth=1.1, zorder=8))
    ax.add_line(Line2D([x + 8, x + 8], [y + 2.2, y - 0.2], color="#B8860B",
                       linewidth=1.1, zorder=8))
    ax.add_line(Line2D([x + 6, x + 6], [y + 2.2, y + 0.4], color="#B8860B",
                       linewidth=1.1, zorder=8))


def draw_table(ax, t, b, display, fk_by_table):
    left, right, top, bottom = b["left"], b["right"], b["top"], b["bottom"]
    ax.add_patch(Rectangle((left, bottom), BOX_W, b["h"], facecolor=LINE_BG,
                           edgecolor=BORDER, linewidth=0.9, zorder=3))
    ax.add_patch(Rectangle((left, top - HEAD_H), BOX_W, HEAD_H, facecolor=BLUE_BAR,
                           edgecolor=BLUE_BAR_D, linewidth=0.9, zorder=4))
    # 标题栏左上角的小表格图标
    ix, iy = left + 10, top - HEAD_H / 2.0
    ax.add_patch(Rectangle((ix, iy - 5), 12, 10, facecolor="none",
                           edgecolor="white", linewidth=0.8, zorder=5))
    ax.add_line(Line2D([ix, ix + 12], [iy - 1.6, iy - 1.6], color="white",
                       linewidth=0.7, zorder=5))
    ax.add_line(Line2D([ix + 5, ix + 5], [iy - 5, iy + 5], color="white",
                       linewidth=0.7, zorder=5))
    ax.text(left + 30, top - HEAD_H / 2.0, t, ha="left", va="center",
            fontsize=10.5, fontweight="bold", color="white", zorder=6,
            fontfamily="Consolas")
    fkcols = set(fk_by_table[t])
    for col in display:
        y = b["row_y"][col["name"]]
        is_pk = col["key"] == "PRI"
        is_fk = col["name"] in fkcols
        bg = ROW_BG_PK if is_pk else (ROW_BG_FK if is_fk else ROW_BG)
        ax.add_patch(Rectangle((left + 0.7, y - ROW_H / 2.0 + 0.4), BOX_W - 1.4,
                               ROW_H - 0.8, facecolor=bg, edgecolor="none", zorder=4))
        if is_pk:
            draw_key(ax, left + 13, y)
        elif is_fk:
            ax.text(left + 9, y, "FK", ha="left", va="center", fontsize=7.2,
                    color="#2F7A38", fontweight="bold", zorder=7,
                    fontfamily="Consolas")
        ax.text(left + 30, y, col["name"], ha="left", va="center", fontsize=9.0,
                color=INK, fontweight="bold" if is_pk else "normal", zorder=7,
                fontfamily="Consolas")
        ax.text(right - 8, y, col["type"], ha="right", va="center", fontsize=8.3,
                color=GRAY, zorder=7, fontfamily="Consolas")
    # 字段区与标题栏的分隔线
    ax.add_line(Line2D([left, right], [top - HEAD_H, top - HEAD_H],
                       color=BLUE_BAR_D, linewidth=0.8, zorder=6))


def polyline(ax, pts, color):
    """正交折线，最后一段带箭头（子表 FK -> 父表 PK）。"""
    for i in range(len(pts) - 1):
        (x1, y1), (x2, y2) = pts[i], pts[i + 1]
        if i == len(pts) - 2:
            ax.add_patch(FancyArrowPatch((x1, y1), (x2, y2), arrowstyle="-|>",
                                         mutation_scale=10, color=color,
                                         linewidth=1.15, shrinkA=0, shrinkB=0,
                                         zorder=2))
        else:
            ax.add_line(Line2D([x1, x2], [y1, y2], color=color, linewidth=1.15,
                               solid_capstyle="round", zorder=2))


def seg_hits_box(p1, p2, box, eps=1.2):
    """线段是否穿过表框内部（贴边不算）。"""
    x1, y1 = p1
    x2, y2 = p2
    bx0, by0, bx1, by1 = box["left"] + eps, box["bottom"] + eps, box["right"] - eps, box["top"] - eps
    if abs(y1 - y2) < 1e-6:                      # 水平
        return by0 < y1 < by1 and max(x1, x2) > bx0 and min(x1, x2) < bx1
    if abs(x1 - x2) < 1e-6:                      # 垂直
        return bx0 < x1 < bx1 and max(y1, y2) > by0 and min(y1, y2) < by1
    return False                                  # 布线只生成正交线段


def rects_overlap(a, b, eps=0.5):
    return (min(a[2], b[2]) - max(a[0], b[0]) > eps and
            min(a[3], b[3]) - max(a[1], b[1]) > eps)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--refresh", action="store_true", help="重新从 information_schema 取快照")
    ap.add_argument("--out", default=DEFAULT_OUT)
    args = ap.parse_args()
    if args.refresh:
        refresh()
    schema, edges, fk_by_table = load()
    display, omitted = select_columns(schema, fk_by_table)
    boxes, row_top, row_max, gaps = layout(display)
    channels = build_channels(row_top, row_max)

    fig = plt.figure(figsize=(W / 72.0, H / 72.0), facecolor="white")
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal")
    ax.axis("off")

    # ---- 标题 / 域标签
    ax.text(W / 2, 984, "smart_resume 数据库关系图", ha="center", va="center",
            fontsize=17, fontweight="bold", color=INK)
    ax.text(W / 2, 963, "16 张核心表 · 19 条物理外键 · 字段名与类型取自 information_schema（字段为节选，PK 与 FK 全列）",
            ha="center", va="center", fontsize=9.2, color=GRAY)
    for c, label in enumerate(DOMAIN_LABELS):
        x = COL_X[c] + LANE_W
        ax.add_patch(FancyBboxPatch((x, 936), BOX_W, 20,
                                    boxstyle="round,pad=0,rounding_size=3",
                                    facecolor="#E8F0FA", edgecolor="#C4D6EA",
                                    linewidth=0.8, zorder=3))
        ax.text(x + BOX_W / 2, 946, label, ha="center", va="center", fontsize=9.4,
                fontweight="bold", color=BLUE_BAR_D, zorder=4)

    # ---- 连线（先画线，后画表，保证表框与文字在线之上）
    lane_counter = collections.defaultdict(int)
    def lane_x(c):
        k = lane_counter[c]
        lane_counter[c] += 1
        return COL_X[c] + 8 + k * 9

    used_channel = set()
    paths, tag_rects = [], []
    for e in sorted(edges, key=lambda d: (d["child"], d["col"])):
        cb, pb = boxes[e["child"]], boxes[e["parent"]]
        y_fk = cb["row_y"][e["col"]]
        y_pk = pb["row_y"][e["pcol"]]
        color = PARENT_COLOR[e["parent"]]
        same_col = cb["c"] == pb["c"]
        if same_col:
            lx = lane_x(cb["c"])
            pts = [(cb["left"], y_fk), (lx, y_fk), (lx, y_pk), (pb["left"], y_pk)]
        else:
            la, lb = lane_x(cb["c"]), lane_x(pb["c"])
            free = [y for y in channels if y not in used_channel]
            assert free, "水平通道不够用"
            mid = (y_fk + y_pk) / 2.0
            ly = min(free, key=lambda y: abs(y - mid))
            used_channel.add(ly)
            pts = [(cb["left"], y_fk), (la, y_fk), (la, ly), (lb, ly),
                   (lb, y_pk), (pb["left"], y_pk)]
        polyline(ax, pts, color)
        paths.append((e["name"], pts))
        # 标签：子表所在列的 lane 区中央，压在起点水平段上（白底断开线）
        cx = COL_X[cb["c"]] + 56
        tw, th = 88, 12
        tag_rects.append((e["name"], (cx - tw / 2, y_fk - th / 2, cx + tw / 2, y_fk + th / 2), color))

    # ---- 表框
    for t in TABLES:
        draw_table(ax, t, boxes[t], display[t], fk_by_table)

    # ---- 外键名标签（压线显示，白底）
    for name, (x0, y0, x1, y1), color in tag_rects:
        ax.add_patch(FancyBboxPatch((x0, y0), x1 - x0, y1 - y0,
                                    boxstyle="round,pad=0,rounding_size=2",
                                    facecolor="white", edgecolor=color,
                                    linewidth=0.7, zorder=10))
        ax.text((x0 + x1) / 2, (y0 + y1) / 2, name, ha="center", va="center",
                fontsize=7.4, color=INK, zorder=11, fontfamily="Consolas")

    # ---- 底部图例
    ax.add_line(Line2D([40, 1480], [72, 72], color="#D6E0EC", linewidth=0.8, zorder=1))
    draw_key(ax, 54, 52)
    ax.text(68, 52, "金色钥匙 = 主键 PK", ha="left", va="center", fontsize=9, color=INK)
    ax.text(288, 52, "FK = 外键列", ha="left", va="center", fontsize=9,
            color="#2F7A38", fontweight="bold")
    ax.text(430, 52, "箭头 = 子表 FK -> 父表 PK，线旁为外键约束名", ha="left",
            va="center", fontsize=9, color=INK)
    lx = 990
    for pname, color in PARENT_COLOR.items():
        ax.add_line(Line2D([lx, lx + 22], [52, 52], color=color, linewidth=1.6, zorder=3))
        ax.text(lx + 27, 52, pname, ha="left", va="center", fontsize=8.6,
                color=color, fontfamily="Consolas")
        lx += 122
    ax.text(40, 30, "说明：只绘制 19 条真实物理外键；application.match_id、interview_story.source_resume_id "
            "为业务软引用，未建物理外键，故不画连线。", ha="left", va="center",
            fontsize=8.6, color=GRAY)
    ax.text(40, 12, "数据来源：information_schema.COLUMNS / KEY_COLUMN_USAGE（smart_resume）；"
            "部分表字段较多，图上按主要字段节选，全部 PK 与 FK 列均已列出。", ha="left",
            va="center", fontsize=8.6, color=GRAY)

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    fig.savefig(args.out, dpi=DPI, facecolor="white")
    plt.close(fig)

    # ---- 机器校验
    rects = [(b["left"], b["bottom"], b["right"], b["top"]) for b in boxes.values()]
    line_collisions = []
    for name, pts in paths:
        for i in range(len(pts) - 1):
            for t, b in boxes.items():
                if seg_hits_box(pts[i], pts[i + 1], b):
                    line_collisions.append((name, i, t))
    tag_collisions = []
    for name, r, _ in tag_rects:
        for rect in rects:
            if rects_overlap(r, rect):
                tag_collisions.append((name, "box"))
        for other, r2, _ in tag_rects:
            if other > name and rects_overlap(r, r2):
                tag_collisions.append((name, other))

    manifest = os.path.join(BAK, "field_manifest.tsv")
    with open(manifest, "w", encoding="utf-8", newline="") as f:
        for t in TABLES:
            for c in display[t]:
                f.write("%s\t%s\t%s\t%s\n" % (t, c["name"], c["type"], c["key"]))

    report = [
        "T195 ER 图校验报告",
        "表数: %d (要求 >=10)" % len(TABLES),
        "外键连线: %d (要求 19，一条不缺)" % len(paths),
        "外键名集合与工单清单一致: %s" % ({e["name"] for e in edges} == EXPECTED_FK_NAMES),
        "字段行数: %d" % sum(len(display[t]) for t in TABLES),
        "线段穿过表框次数: %d %s" % (len(line_collisions), line_collisions[:5]),
        "标签压框/标签互压次数: %d %s" % (len(tag_collisions), tag_collisions[:5]),
        "PNG 宽(px): %d (要求 >=1800)" % round(W / 72.0 * DPI),
        "PNG 高(px): %d" % round(H / 72.0 * DPI),
        "",
        "节选情况（表 / 图上字段 / 库内字段 / 省略数）:",
    ]
    for t in TABLES:
        report.append("%s\t%d\t%d\t%d" % (t, len(display[t]), len(schema[t]), omitted[t]))
    report += ["", "抽查建议（10 个字段，覆盖 8 张表 / 多种类型）:"]
    sample = [
        ("sys_user", "role"), ("resume", "parse_status"), ("resume_skill", "skill_id"),
        ("skill_tag", "tag_name"), ("job", "salary_min_k"), ("job_skill", "weight"),
        ("match_record", "match_score"), ("notification", "biz_id"),
        ("user_ai_config", "api_key_cipher"), ("interview_story", "confirmed_at"),
    ]
    for t, c in sample:
        match = [x for x in display[t] if x["name"] == c]
        assert match, "抽查字段不在图上: %s.%s" % (t, c)
        report.append("%s.%s\t%s" % (t, c, match[0]["type"]))
    with open(os.path.join(BAK, "verify_report.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(report) + "\n")

    print("\n".join(report[:9]))
    print("[ok] PNG -> %s" % args.out)
    print("[ok] manifest -> %s" % manifest)
    if line_collisions or tag_collisions:
        print("[FAIL] 存在碰撞，见 verify_report.txt")
        sys.exit(2)


if __name__ == "__main__":
    main()
