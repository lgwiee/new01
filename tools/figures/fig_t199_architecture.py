# -*- coding: utf-8 -*-
"""T199 项目架构图：五条彩色横向色带 + 左侧第三方竖列 + 底部三条通栏。

老师给的示例是彩色分层架构图，本图沿用其视觉语言（横向浅色带、带内圆角
小方块、层间向下箭头、左侧外部系统竖列、底部三条体系通栏），但每一块都
换成本系统真实存在的组件。端口 / 容器名 / 目录的出处见
E:/ds/交付/T199-架构说明.md 的对照表。

事实来源（只读核对；未改业务代码、未重启服务、未触发采集、未调用付费接口）：
* 六个 Java 服务端口：afterEnd/<service>/src/main/resources/application.yaml
  gateway 8080 / user 8081 / resume 8082 / job 8083 / match 8084 / admin 8085
* 采集端：E:/SHUJV/demo/boss-agent-cli/api_server.py:2771
  uvicorn.run(app, host="127.0.0.1", port=8000)；extension/background.js:8 DAEMON_PORT=19826
* 13 端口 / 12 项自检 / 容器名：docs/02-本地部署与运维.md §2、E:/ds/start-all.ps1
* 137 接口 / 26 控制器：docs/03-接口清单.md:6
* 密码策略 / CORS / 管理端过滤器：afterEnd/common/...、afterEnd/gateway/.../CorsConfig.java
* DeepSeek：resume-service/.../client/DeepSeekClient.java（/v1/chat/completions）

口径：六个 Java 进程 = 接入层网关 :8080 + 应用服务层五个业务服务 :8081-8085；
采集端 :8000 是第七个进程、唯一 Python 进程。图上方块角标 J1-J6 / P7 即按此编号。

排版：200dpi 下 1pt = 2.78px，中文一字宽约等于 fontsize(pt) * 2.78 px。
方块内三行按方块高度等距定位（上/中/下），字号统一在 FS 字典里；出图时用
matplotlib 的真实文字包围盒逐段检查「不超框、同方块内行不重叠」。

运行（本机 D:/python/python.exe 带 matplotlib 3.10；勿用默认 3.13 解释器）：
  D:/python/python.exe fig_t199_architecture.py
  D:/python/python.exe fig_t199_architecture.py --out E:/ds/.bak-t199/draft.png
  D:/python/python.exe fig_t199_architecture.py --list
  D:/python/python.exe fig_t199_architecture.py --validate-only

输出：2600 x 1700 px、白底、200dpi；最小字号 7.2pt = 20px。
"""
from __future__ import annotations

import argparse
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.font_manager import FontProperties
from matplotlib.lines import Line2D
from matplotlib.patches import FancyArrowPatch, FancyBboxPatch

# ---------------------------------------------------------------- 画布与字体
W, H, DPI = 2600, 1700, 200
PAPER = "#FFFFFF"
FP = FontProperties(fname="C:/Windows/Fonts/msyh.ttc")
FPB = FontProperties(fname="C:/Windows/Fonts/msyhbd.ttc")

INK = "#1F3864"          # 主文字
MUTED = "#5A6473"        # 次要文字
BLUE = "#2E5C8A"         # 主链 / Java 方块边
BLUE_D = "#1F4E79"
GREEN = "#4F7A28"
PURPLE = "#5B4B8A"
GRAY = "#595959"
ORANGE = "#C55A11"       # Python 进程 / 外部依赖 / 旁路
RED = "#B02418"
TEAL = "#1F7A6B"

# 字号（pt）。200dpi 下 1pt = 2.78px；MIN_FS 用于自检「字 >= 10px」。
FS = {
    "main": 22.0, "sub": 8.8,
    "layer": 8.0, "layer_no": 7.6,
    "box_title": 9.5, "box_meta": 8.2, "box_desc": 7.2, "tag": 7.2,
    "note": 8.2, "gap": 8.2, "merge": 8.0, "bypass": 8.0,
    "third_head": 10.0, "third_sub": 8.0,
    "third_title": 9.0, "third_meta": 7.5, "third_desc": 7.2,
    "foot_name": 9.5, "foot_mech": 8.8,
    "legend": 8.0,
}
MIN_FS = 7.2

# ---------------------------------------------------------------- 区域坐标（单位 px）
L_X0, L_X1 = 40, 360            # 左侧第三方竖列
M_X0, M_X1 = 450, 2560         # 主分层区
LABEL_W = 150                  # 层名标签（主区左端）
C_X0, C_X1 = 620, 2470        # 带内方块可用区
BYPASS_X = 2505               # 右侧专用走线通道（本机直连旁路）

# 五条色带：key, 层名(可两行), y0, y1, 带底, 带边, 方块底, 方块边, 强调色
BANDS = [
    ("user",   "用户层",             1440, 1580, "#E9F2FC", "#A9C6E8", "#CFE2F7", BLUE,    BLUE_D),
    ("access", "接入层",             1118, 1378, "#E6F4F1", "#9CCFC5", "#C9E9E1", TEAL,    TEAL),
    ("app",    "应用服务层",          796, 1056, "#EBF4E1", "#B4D79A", "#D6ECC3", GREEN,   GREEN),
    ("base",   "基础服务与\n公共组件", 544,  734, "#F0ECF8", "#C3B6E0", "#DED5F1", PURPLE,  PURPLE),
    ("data",   "数据层",              300,  482, "#F1F3F6", "#C9D0D9", "#DEE4EC", GRAY,    GRAY),
]
BAND_BY_KEY = {b[0]: b for b in BANDS}

# 四条层间空白带（自上而下），在中间画向下主箭头
GAPS = [
    (1378, 1440, "HTTPS · 静态资源 / /api 请求"),
    (1056, 1118, "网关路由 /api/** · JWT 鉴权 · 统一错误码"),
    ( 734,  796, "调用基础组件：注册发现 / 缓存 / AI 解析 / 公共库"),
    ( 482,  544, "持久化：SQL · 键值读写 · 文件 IO"),
]

# ---------------------------------------------------------------- 唯一事实来源
# 每个方块的 ref 指向真实端口 / 容器名 / 目录，与 T199-架构说明.md 对照表逐条对应。
BLOCKS: list[dict] = []
ARROWS: list[tuple] = []       # (x1,y1,x2,y2,方向) 只登记主链向下箭头，供自检
FIT_CHECKS: list[tuple] = []   # (Text, 允许矩形, 文案, 说明) 出图时测真实包围盒
LINE_GROUPS: dict[str, list] = {}   # 同一方块内多行文字，检查行间不重叠


def add(layer, key, x, y, w, h, title, meta, desc, kind, ref, tag="",
        fc=None, ec=None, accent=None, lines=3):
    band = BAND_BY_KEY.get(layer)
    if fc is None and band:
        fc, ec, accent = band[6], band[7], band[8]
    BLOCKS.append(dict(layer=layer, key=key, x=x, y=y, w=w, h=h,
                       title=title, meta=meta, desc=desc, kind=kind,
                       ref=ref, tag=tag, fc=fc, ec=ec, accent=accent, lines=lines))


def cols(n, gap, x0=C_X0, x1=C_X1):
    """把内容区等分成 n 列，返回 [(x, w), ...]。"""
    w = (x1 - x0 - (n - 1) * gap) / n
    return [(x0 + i * (w + gap), w) for i in range(n)]


def build_blocks():
    # ---- L1 用户层：3 个 ----
    for (x, w), (key, title, meta, desc, ref) in zip(
        cols(3, 32),
        [
            ("seeker_web", "求职者 Web", "frontEnd/ · Vue 3",
             "登录 / 简历 / 岗位 / 匹配", "frontEnd/src/views/seeker/、views/login/"),
            ("admin_web", "管理员 Web", "frontEnd/ · /admin/**",
             "岗位 / 核实 / 采集 / 看板", "frontEnd/src/views/admin/、AdminLayout.vue"),
            ("tool_client", "采集工具客户端", "TSG采集工具-Setup.exe",
             "本机安装 · 直连 :8000", "E:/ds/downloads/（latest.json 管版本）"),
        ],
    ):
        add("user", key, x, 1452, w, 116, title, meta, desc, "user", ref)

    # ---- L2 接入层：上排两个可选 Nginx 入口，下排一个网关 ----
    for (x, w), (key, title, meta, ref) in zip(
        cols(2, 60),
        [
            ("nginx_host", "宿主 Nginx  :8088", "静态 dist · /api 反代 · /downloads",
             "E:/ds/nginx/nginx-1.28.3；E:/ds/downloads/"),
            ("nginx_docker", "容器 Nginx  :80", "同一份 dist（可选入口）",
             "容器 smartrecruit-nginx；start-all.ps1:528"),
        ],
    ):
        add("access", key, x, 1276, w, 92, title, meta, "", "access", ref, lines=2)

    gx, gw = C_X0, C_X1 - C_X0     # 网关横贯整层，两个 Nginx 的汇流箭头都落在它上边界内
    add("access", "gateway", gx, 1136, gw, 100,
        "Spring Cloud Gateway  :8080",
        "路由转发 · JWT 鉴权 · CORS 白名单 · 统一错误码", "", "java",
        "afterEnd/gateway/application.yaml:2；CorsConfig.java", tag="J1", lines=2)

    # ---- L3 应用服务层：五个 Java 业务服务 + 一个 Python 采集端 ----
    app = [
        ("user_svc", "用户服务", ":8081", "注册登录 / 找回密码", "java", "J2",
         "afterEnd/user-service/ · application.yaml:2"),
        ("resume_svc", "简历服务", ":8082", "上传 / 结构门 / AI 解析", "java", "J3",
         "afterEnd/resume-service/ · application.yaml:2"),
        ("job_svc", "岗位服务", ":8083", "列表 / 筛选 / 标注", "java", "J4",
         "afterEnd/job-service/ · application.yaml:2"),
        ("match_svc", "匹配服务", ":8084", "五维打分 / 推荐 / 投递", "java", "J5",
         "afterEnd/match-service/ · application.yaml:2"),
        ("admin_svc", "管理服务", ":8085", "岗位管理 / 核实 / 看板", "java", "J6",
         "afterEnd/admin-service/ · application.yaml:2"),
        ("collector", "采集端", ":8000 · Python", "三平台采集 / JD 回填", "python", "P7",
         "E:/SHUJV/demo/boss-agent-cli/api_server.py:2771"),
    ]
    for (x, w), (key, title, meta, desc, kind, tag, ref) in zip(cols(6, 16), app):
        fc, ec, accent = ("#D6ECC3", GREEN, GREEN) if kind == "java" else ("#FBE5D6", ORANGE, ORANGE)
        add("app", key, x, 826, w, 180, title, meta, desc, kind, ref,
            tag=tag, fc=fc, ec=ec, accent=accent)

    # ---- L4 基础服务与公共组件：5 个 ----
    base = [
        ("nacos", "Nacos", ":8848 / :9848", "注册发现 + 配置中心",
         "容器 nacos；各服务 application.yaml server-addr: localhost:8848"),
        ("redis", "Redis 缓存", "my-redis :6379", "筛选 / 可信度 / 登录态",
         "容器 my-redis；job-service / match-service application.yaml"),
        ("deepseek_if", "DeepSeek 大模型接口", "/v1/chat/completions", "简历解析 / 企业核验",
         "afterEnd/resume-service/.../client/DeepSeekClient.java:26"),
        ("bridge", "浏览器扩展 + Bridge", ":19826 · CDP :19000-19999", "读取平台登录态",
         "extension/background.js:8；api_server.py:2231"),
        ("common", "common 公共模块", "afterEnd/common（无进程）", "返回体 / 异常 / 密码策略",
         "afterEnd/common/src/main/java/com/smartrecruit/common/"),
    ]
    for (x, w), (key, title, meta, desc, ref) in zip(cols(5, 20), base):
        add("base", key, x, 562, w, 148, title, meta, desc, "component", ref)

    # ---- L5 数据层：3 个 ----
    data = [
        ("mysql", "MySQL 8", ":3306 · smart_resume", "40 张表（业务 26 + 备份 14）",
         "本机 MySQL 8.0；afterEnd/sql/；docs/03 字段字典"),
        ("redis_keys", "Redis 键空间", "my-redis :6379",
         "job:filter-options / credibility-stats",
         "容器 my-redis；job-service / user-service 写入"),
        ("files", "本地文件存储", "简历原文件 / 采集结果 / 日志", "按服务分文件落盘",
         "E:/ds/logs/、上传目录、采集结果 JSON"),
    ]
    for (x, w), (key, title, meta, desc, ref) in zip(cols(3, 32), data):
        add("data", key, x, 320, w, 140, title, meta, desc, "data", ref)

    # 主链箭头登记到自检列表（render 与 --validate-only 共用同一份事实）
    chain_x = C_X0 + (C_X1 - C_X0) / 2
    for y0, y1, _ in GAPS:
        ARROWS.append((chain_x, y1 - 6, chain_x, y0 + 6, "down"))


# ---------------------------------------------------------------- 左侧第三方竖列
THIRD = [
    ("DeepSeek API", "/v1/chat/completions", "简历解析 · 企业核验", 1180, 1340),
    ("BOSS · 猎聘 · 智联", "岗位数据源", "经采集端采集入库", 830, 990),
    ("企业工商核验", "公示系统 / 天眼核验", "用户主动触发", 480, 640),
]

# ---------------------------------------------------------------- 底部三条通栏
FOOTERS = [
    ("安全保障体系",
     "JWT 鉴权 · 管理端独立过滤器 · 密码策略 6~64 位 · 标注每日限额 · 采集额度与失败退回 · CORS 白名单",
     167, 217, "#FBEAE7", "#D9A9A2", RED),
    ("运维管理体系",
     "一键启动 12 项自检 / 13 端口 · 服务健康探针 · 日志按服务分文件 · Docker 容器化（nacos / my-redis / smartrecruit-nginx）",
     109, 159, "#E9F0F8", "#A9C0DC", BLUE_D),
    ("数据标准体系",
     "接口契约 137 个接口 / 26 控制器 · GT 评测集与五维匹配口径 · 40 张表字段字典",
     51, 101, "#EAF3E6", "#B4D0A9", GREEN),
]

LEGEND = [
    (BLUE, "-", "主调用链（实线向下）"),
    (BLUE, "-", "J1–J6 = 六个 Java 进程"),
    (ORANGE, "-", "P7 = 唯一 Python 进程"),
    (ORANGE, "--", "虚线 = 外部依赖 / 本机旁路"),
]

TITLE_MAIN = "智能招聘系统 · 项目架构图"
TITLE_SUB = "六个 Java 服务 + 一个 Python 采集端 · 五条横向色带 · 左侧第三方系统与数据源 · 底部三条体系通栏"
APP_NOTE = ("六个 Java 进程 = 接入层网关 :8080 + 本层五个业务服务；"
            "采集端 :8000 为独立 Python 进程")

# 禁用词用码点构造，保证脚本源码本身也不含被检查的词
BANNED = [chr(0x8BBA) + chr(0x6587), chr(0x8BFE) + chr(0x9898)]


# ---------------------------------------------------------------- 绘制原语
def rbox(ax, x, y, w, h, fc, ec, lw=1.6, r=14, ls="-", zorder=2, alpha=1.0):
    p = FancyBboxPatch((x, y), w, h,
                       boxstyle="round,pad=0,rounding_size=%s" % r,
                       linewidth=lw, edgecolor=ec, facecolor=fc,
                       linestyle=ls, zorder=zorder, alpha=alpha)
    ax.add_patch(p)
    return p


def txt(ax, x, y, s, size=10, color=INK, bold=False, ha="center", va="center",
        zorder=6, rotation=0, linespacing=1.25, fit=None, fit_name="", group=None):
    t = ax.text(x, y, s, ha=ha, va=va, fontsize=size, color=color,
                fontproperties=FPB if bold else FP, zorder=zorder,
                rotation=rotation, linespacing=linespacing)
    if fit is not None:
        FIT_CHECKS.append((t, fit, s, fit_name))
    if group is not None:
        LINE_GROUPS.setdefault(group, []).append(t)
    return t


def down_arrow(ax, x, y_top, y_bottom, color=BLUE, lw=2.4, ms=20, ls="-", zorder=5):
    a = FancyArrowPatch((x, y_top), (x, y_bottom), arrowstyle="-|>",
                        mutation_scale=ms, color=color, linewidth=lw,
                        linestyle=ls, zorder=zorder, shrinkA=0, shrinkB=0)
    ax.add_patch(a)
    return a


def measure(renderer) -> list[str]:
    """用真实文字包围盒检查：不超所属框、同方块内行不重叠。"""
    problems: list[str] = []
    tol = 3.0
    for t, fit, s, name in FIT_CHECKS:
        e = t.get_window_extent(renderer=renderer)
        bx0, by0, bx1, by1 = fit
        if (e.x0 < bx0 - tol or e.x1 > bx1 + tol
                or e.y0 < by0 - tol or e.y1 > by1 + tol):
            problems.append("文字超框 [%s] %r  box=(%.0f,%.0f)-(%.0f,%.0f) "
                            "fit=(%.0f,%.0f)-(%.0f,%.0f)"
                            % (name, s[:22], e.x0, e.y0, e.x1, e.y1,
                               bx0, by0, bx1, by1))
    for group, ts in LINE_GROUPS.items():
        ext = [t.get_window_extent(renderer=renderer) for t in ts]
        for i in range(len(ext)):
            for j in range(i + 1, len(ext)):
                a, b = ext[i], ext[j]
                if (a.x0 < b.x1 - tol and b.x0 < a.x1 - tol
                        and a.y0 < b.y1 - tol and b.y0 < a.y1 - tol):
                    problems.append("方块内文字行重叠 [%s] 行%d / 行%d"
                                    % (group, i + 1, j + 1))
    return problems


# ---------------------------------------------------------------- 主绘制
def render(out_path: Path) -> None:
    FIT_CHECKS.clear()
    LINE_GROUPS.clear()
    fig = plt.figure(figsize=(W / DPI, H / DPI), dpi=DPI, facecolor=PAPER)
    ax = fig.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal")
    ax.axis("off")

    # 标题
    txt(ax, W / 2, 1642, TITLE_MAIN, size=FS["main"], color=INK, bold=True,
        fit=(0, 1600, W, 1690), fit_name="标题")
    txt(ax, W / 2, 1602, TITLE_SUB, size=FS["sub"], color=MUTED,
        fit=(0, 1584, W, 1624), fit_name="副标题")

    # ---------------- 五条横向色带 + 层名标签
    for i, (key, name, y0, y1, band_fc, band_ec, box_fc, box_ec, accent) in enumerate(BANDS, 1):
        rbox(ax, M_X0, y0, M_X1 - M_X0, y1 - y0, band_fc, band_ec,
             lw=1.4, r=12, zorder=1)
        lx, ly, lw, lh = M_X0 + 6, y0 + 8, LABEL_W - 12, y1 - y0 - 16
        rbox(ax, lx, ly, lw, lh, "#FFFFFF", band_ec,
             lw=1.1, r=8, zorder=2, alpha=0.92)
        cx, cy = lx + lw / 2, (y0 + y1) / 2
        txt(ax, cx, cy + 30, "L%d" % i, size=FS["layer_no"], color=accent,
            bold=True, fit=(lx, ly, lx + lw, ly + lh), fit_name="层号 L%d" % i)
        txt(ax, cx, cy - 10, name, size=FS["layer"], color=INK, bold=True,
            linespacing=1.35, fit=(lx, ly, lx + lw, ly + lh),
            fit_name="层名 %s" % name.replace("\n", ""))

    # ---------------- 带内方块
    for b in BLOCKS:
        rbox(ax, b["x"], b["y"], b["w"], b["h"], b["fc"], b["ec"],
             lw=1.8 if b["kind"] in ("java", "python") else 1.4, r=14, zorder=3)
        x, y, w, h = b["x"], b["y"], b["w"], b["h"]
        fitbox = (x + 4, y + 4, x + w - 4, y + h - 4)
        if b["lines"] == 2:
            txt(ax, x + w / 2, y + h - 26, b["title"], size=FS["box_title"],
                color=b["accent"], bold=True, fit=fitbox,
                fit_name=b["key"] + ":标题", group=b["key"])
            txt(ax, x + w / 2, y + 26, b["meta"], size=FS["box_meta"],
                color=INK, fit=fitbox, fit_name=b["key"] + ":端口",
                group=b["key"])
        else:
            txt(ax, x + w / 2, y + h - 26, b["title"], size=FS["box_title"],
                color=b["accent"], bold=True, fit=fitbox,
                fit_name=b["key"] + ":标题", group=b["key"])
            txt(ax, x + w / 2, y + h / 2, b["meta"], size=FS["box_meta"],
                color=INK, fit=fitbox, fit_name=b["key"] + ":端口",
                group=b["key"])
            txt(ax, x + w / 2, y + 26, b["desc"], size=FS["box_desc"],
                color=MUTED, fit=fitbox, fit_name=b["key"] + ":职责",
                group=b["key"])
        # 进程角标（左上角，不与居中的标题相碰）
        if b["tag"]:
            is_py = b["tag"].startswith("P")
            tc = ORANGE if is_py else b["accent"]
            rbox(ax, x + 10, y + h - 30, 46, 23, "#FFFFFF", tc,
                 lw=1.2, r=6, zorder=4)
            txt(ax, x + 33, y + h - 18.5, b["tag"], size=FS["tag"],
                color=tc, bold=True, fit=(x + 10, y + h - 30, x + 56, y + h - 7),
                fit_name=b["key"] + ":角标", group=b["key"])

    # ---------------- 接入层内部：两个 Nginx 汇入网关（向下，不倒挂）
    for b in BLOCKS:
        if b["key"] in ("nginx_host", "nginx_docker"):
            cx = b["x"] + b["w"] / 2
            down_arrow(ax, cx, 1272, 1240, color=TEAL, lw=1.8, ms=14, zorder=5)
    txt(ax, C_X0 + (C_X1 - C_X0) / 2, 1256,
        "/api 反代 · 静态 dist 与 /downloads 由 Nginx 直出",
        size=FS["merge"], color=TEAL, fit=(C_X0, 1238, C_X1, 1274),
        fit_name="接入层汇流注记")

    # ---------------- 应用服务层顶部口径注记
    txt(ax, C_X0, 1030, APP_NOTE, size=FS["note"], color=GREEN, ha="left",
        fit=(C_X0, 1014, C_X1, 1048), fit_name="应用服务层注记")

    # ---------------- 四条层间主链箭头（全部向下）
    chain_x = C_X0 + (C_X1 - C_X0) / 2
    for (y0, y1, label) in GAPS:
        y_top, y_bottom = y1 - 6, y0 + 6
        down_arrow(ax, chain_x, y_top, y_bottom, color=BLUE, lw=2.6, ms=20)
        txt(ax, chain_x + 26, (y0 + y1) / 2, label, size=FS["gap"],
            color=BLUE_D, ha="left",
            fit=(chain_x + 26, y0 + 2, M_X1 - 20, y1 - 2),
            fit_name="层间注记")

    # ---------------- 左侧第三方竖列
    rbox(ax, L_X0, 300, L_X1 - L_X0, 1280, "#FDF4EC", "#E7C9AC",
         lw=1.5, r=14, zorder=1)
    txt(ax, (L_X0 + L_X1) / 2, 1520, "第三方系统\n与数据源",
        size=FS["third_head"], color=ORANGE, bold=True, linespacing=1.45,
        fit=(L_X0, 1470, L_X1, 1570), fit_name="竖列标题")
    txt(ax, (L_X0 + L_X1) / 2, 1450, "外部依赖 · 不入主链",
        size=FS["third_sub"], color=MUTED,
        fit=(L_X0, 1430, L_X1, 1470), fit_name="竖列副标题")
    for title, meta, desc, y0, y1 in THIRD:
        bx, by, bw, bh = L_X0 + 10, y0, L_X1 - L_X0 - 20, y1 - y0
        rbox(ax, bx, by, bw, bh, "#FBE9D9", "#D9A268",
             lw=1.4, r=12, zorder=2)
        fitbox = (bx + 4, by + 4, bx + bw - 4, by + bh - 4)
        cy = (y0 + y1) / 2
        txt(ax, (L_X0 + L_X1) / 2, cy + 36, title, size=FS["third_title"],
            color="#8A4B12", bold=True, fit=fitbox,
            fit_name="第三方:" + title, group="third:" + title)
        txt(ax, (L_X0 + L_X1) / 2, cy, meta, size=FS["third_meta"],
            color=INK, fit=fitbox, fit_name="第三方端口:" + title,
            group="third:" + title)
        txt(ax, (L_X0 + L_X1) / 2, cy - 36, desc, size=FS["third_desc"],
            color=MUTED, fit=fitbox, fit_name="第三方职责:" + title,
            group="third:" + title)
        # 短虚线箭头指入主区（不进入色带、不压任何方块）
        a = FancyArrowPatch((L_X1 - 8, cy), (M_X0 - 8, cy), arrowstyle="-|>",
                            mutation_scale=13, color=ORANGE, linewidth=1.5,
                            linestyle=(0, (4, 3)), zorder=4, shrinkA=0, shrinkB=0)
        ax.add_patch(a)

    # ---------------- 右侧旁路：采集工具客户端 → 采集端 :8000（本机直连，不经网关）
    tool = next(b for b in BLOCKS if b["key"] == "tool_client")
    coll = next(b for b in BLOCKS if b["key"] == "collector")
    tx = tool["x"] + tool["w"] / 2
    cy = coll["y"] + coll["h"] / 2
    dash = (0, (5, 4))
    ax.add_line(Line2D([tx, tx], [1450, 1426], color=ORANGE, lw=1.9,
                       linestyle=dash, zorder=4))
    ax.add_line(Line2D([tx, BYPASS_X], [1426, 1426], color=ORANGE, lw=1.9,
                       linestyle=dash, zorder=4))
    ax.add_line(Line2D([BYPASS_X, BYPASS_X], [1426, cy], color=ORANGE, lw=1.9,
                       linestyle=dash, zorder=4))
    down = FancyArrowPatch((BYPASS_X, cy), (coll["x"] + coll["w"] + 3, cy),
                           arrowstyle="-|>", mutation_scale=15, color=ORANGE,
                           linewidth=1.9, linestyle=dash, zorder=5,
                           shrinkA=0, shrinkB=0)
    ax.add_patch(down)
    txt(ax, BYPASS_X + 22, 1250, "本机直连 · 不经网关", size=FS["bypass"],
        color=ORANGE, rotation=90)

    # ---------------- 底部三条通栏
    for name, mech, y0, y1, fc, ec, accent in FOOTERS:
        rbox(ax, L_X0, y0, M_X1 - L_X0, y1 - y0, fc, ec,
             lw=1.5, r=12, zorder=2)
        rbox(ax, L_X0 + 8, y0 + 6, 236, y1 - y0 - 12, "#FFFFFF", ec,
             lw=1.1, r=8, zorder=3, alpha=0.9)
        txt(ax, L_X0 + 8 + 118, (y0 + y1) / 2, name, size=FS["foot_name"],
            color=accent, bold=True,
            fit=(L_X0 + 8, y0 + 6, L_X0 + 244, y1 - 6),
            fit_name="通栏名:" + name)
        txt(ax, L_X0 + 270, (y0 + y1) / 2, mech, size=FS["foot_mech"],
            color=INK, ha="left",
            fit=(L_X0 + 270, y0 + 4, M_X1 - 12, y1 - 4),
            fit_name="通栏机制:" + name)

    # ---------------- 图例
    lx = C_X0
    for color, ls, label in LEGEND:
        ax.add_line(Line2D([lx, lx + 44], [262, 262], color=color, lw=2.2,
                           linestyle=ls, zorder=4))
        txt(ax, lx + 54, 262, label, size=FS["legend"], color=MUTED, ha="left",
            fit=(lx + 54, 246, lx + 460, 278), fit_name="图例:" + label)
        lx += 460

    # ---------------- 真实文字包围盒检查（保存前）
    fig.canvas.draw()
    problems = measure(fig.canvas.get_renderer())
    if problems:
        for p in problems:
            print("  [排版失败] " + p)
        plt.close(fig)
        raise SystemExit(2)
    print("  [排版自检通过] %d 段文字均在所属框内，方块内无行间重叠"
          % len(FIT_CHECKS))

    out_path.parent.mkdir(parents=True, exist_ok=True)
    fig.savefig(str(out_path), dpi=DPI, facecolor=PAPER, edgecolor=PAPER)
    plt.close(fig)
    print("  saved %s  (%d x %d px, %d dpi)" % (out_path, W, H, DPI))


# ---------------------------------------------------------------- 结构自检
def validate() -> list[str]:
    problems: list[str] = []
    if W < 1600 or H < 1200:
        problems.append("画布尺寸不足 1600x1200")

    java = [b for b in BLOCKS if b["tag"].startswith("J")]
    py = [b for b in BLOCKS if b["tag"].startswith("P")]
    if len(java) != 6:
        problems.append("Java 进程方块 %d 个（应为 6）" % len(java))
    if len(py) != 1:
        problems.append("Python 进程方块 %d 个（应为 1）" % len(py))
    tags = [b["tag"] for b in BLOCKS if b["tag"]]
    if sorted(tags) != sorted(["J1", "J2", "J3", "J4", "J5", "J6", "P7"]):
        problems.append("进程角标不齐或重复：%s" % tags)

    centers = [(b[0], (b[2] + b[3]) / 2) for b in BANDS]
    for (k1, c1), (k2, c2) in zip(centers, centers[1:]):
        if not c1 > c2:
            problems.append("分层顺序倒挂：%s 在 %s 之下" % (k1, k2))

    for x1, y1, x2, y2, d in ARROWS:
        if not (y1 > y2 and abs(x1 - x2) < 1e-6):
            problems.append("主链箭头方向不向下：%s" % ((x1, y1, x2, y2),))

    for i, a in enumerate(BLOCKS):
        for b in BLOCKS[i + 1:]:
            if (a["x"] < b["x"] + b["w"] and b["x"] < a["x"] + a["w"]
                    and a["y"] < b["y"] + b["h"] and b["y"] < a["y"] + a["h"]):
                problems.append("方块重叠：%s / %s" % (a["key"], b["key"]))
        band = BAND_BY_KEY.get(a["layer"])
        if band and not (band[2] <= a["y"] and a["y"] + a["h"] <= band[3]):
            problems.append("方块越出色带：%s" % a["key"])

    px = MIN_FS * DPI / 72.0
    if px < 10:
        problems.append("最小字号 %.1f px < 10 px" % px)

    all_text = " ".join(
        [TITLE_MAIN, TITLE_SUB, APP_NOTE]
        + [b["title"] + b["meta"] + b["desc"] for b in BLOCKS]
        + [n + m + d for n, m, d, _, _ in THIRD]
        + [n + m for n, m, *_ in FOOTERS]
        + [lab for _, _, lab in LEGEND]
        + [lab for _, _, lab in GAPS]
        + [b[1] for b in BANDS]
    )
    for w in BANNED:
        if w in all_text:
            problems.append("图内出现禁用词")

    return problems


def main() -> None:
    build_blocks()
    ap = argparse.ArgumentParser(description="T199 项目架构图（彩色分层架构）")
    ap.add_argument("--out", default="E:/ds/交付/T199-项目架构图.png",
                    help="输出 PNG 路径")
    ap.add_argument("--list", action="store_true", help="打印全部方块与出处")
    ap.add_argument("--validate-only", action="store_true", help="只跑结构自检不出图")
    args = ap.parse_args()

    problems = validate()
    if args.list:
        print("方块共 %d 个；进程角标：%s" % (
            len(BLOCKS), ", ".join(b["tag"] for b in BLOCKS if b["tag"])))
        cur = None
        for b in BLOCKS:
            if b["layer"] != cur:
                cur = b["layer"]
                print("\n[%s]" % BAND_BY_KEY[cur][1].replace("\n", ""))
            print("  %-14s %-24s | %s" % (b["key"], b["title"], b["ref"]))
    if problems:
        print("[结构自检未通过]")
        for p in problems:
            print("  - " + p)
        raise SystemExit(1)
    print("[结构自检通过] 6 Java + 1 Python、分层不倒挂、主链箭头全向下、"
          "方块无重叠无越界、最小字号 %.1f px、禁用词 0 命中" % (MIN_FS * DPI / 72.0))
    if not args.validate_only:
        render(Path(args.out))


if __name__ == "__main__":
    main()
