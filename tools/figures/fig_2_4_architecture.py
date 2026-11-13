# -*- coding: utf-8 -*-
"""图2.4 系统总体架构图（T177 重画）。

事实来源
--------
* 六个 Java 进程端口 + 服务名：afterEnd/*/src/main/resources/application.yaml
  gateway 8080 / user 8081 / resume 8082 / job 8083 / match 8084 / admin 8085；
  common 无独立进程，是被六个服务依赖的 jar 模块（afterEnd/common，六个服务的 pom 都依赖它）。
* 采集链：docs/01-系统架构与设计.md §2.2（BOSS 走 bridge(19826)→Chrome(9444)，猎聘/智联 httpx）
  + 采集端 api_server.py:87 `uvicorn.run(app, host="0.0.0.0", port=8000)`
  + extension/background.js:8 `const DAEMON_PORT = 19826`
* 三平台规范名：job-service/.../platform/Platforms.java（boss / liepin / zhilian）
* 部署形态：宿主 nginx:8088（gateway 允许来源含 8088）→ 容器 nginx:80
  gateway/src/main/resources/application.yaml `allowed-origins` + docs/02-本地部署与运维.md
* 表数量：§3.1 正文（39 张 = 业务 26 + 备份 8 + 回滚 5）
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 16.0, 9.00
fig, ax = canvas(W, H, y0=2.46)

LX, LW = 0.30, 11.02          # 左侧分层区
RX, RW = 11.66, 4.04          # 右侧采集/外部区
CH1, CH2 = 11.36, 11.52       # 两条竖直走线通道

# ------------------------------------------------------------------ 分层背景
LAYERS = [
    ("表现层", 10.20, 1.00),
    ("接入层", 9.02, 0.98),
    ("业务层", 7.02, 1.80),
    ("数据层", 5.42, 1.42),
    ("部署层", 3.86, 1.38),
]
for label, y, h in LAYERS:
    rect(ax, LX, y, LW, h, fc="#FDFEFF", ec="#D6E1EF", lw=0.8, zorder=1)
    rect(ax, LX, y, 0.74, h, fc="#E8EEF7", ec="#D6E1EF", lw=0.8, zorder=2)
    ax.text(LX + 0.37, y + h / 2, label, rotation=90, ha="center", va="center",
            fontsize=6.8, color=INK, fontweight="bold", zorder=3)

# ------------------------------------------------------------------ 表现层
box(ax, 1.18, 10.34, 4.72, 0.72, "求职者 Web 端\nVue 3 + Element Plus + Vite", fs=6.5)
box(ax, 6.14, 10.34, 4.72, 0.72, "管理与运营 Web 端\nVue 3 + Element Plus + Vite", fs=6.5)

# ------------------------------------------------------------------ 接入层
box(ax, 1.18, 9.14, 6.85, 0.74,
    "Spring Cloud Gateway  :8080\n路由 /api/** · CORS · Authorization 头透传", fs=6.4)
box(ax, 8.20, 9.14, 2.86, 0.74, "common 公共模块\nResult · 异常 · JWT · 密码策略", fs=6.0,
    fc=GRAY_F, ec=GRAY)

# ------------------------------------------------------------------ 业务层
SERVICES = [
    ("user-service", ":8081", "账号 / 验证码", "AI Key 加密"),
    ("resume-service", ":8082", "上传 · 提取正文", "结构门 · 解析"),
    ("job-service", ":8083", "岗位 · 采集任务", "额度 · JD 回填"),
    ("match-service", ":8084", "五维打分 · 推荐", "题库 · 素材 · 通知"),
    ("admin-service", ":8085", "管理端聚合", "下架扫描 · 发布"),
]
sw = (LW - 0.74 - 0.16 - 4 * 0.12) / 5
for i, (nm, port, d1, d2) in enumerate(SERVICES):
    x = 1.18 + i * (sw + 0.12)
    box(ax, x, 7.20, sw, 1.44, "", fc="#DCE9F7", ec=BLUE)
    ax.text(x + sw / 2, 8.34, nm, ha="center", va="center", fontsize=6.1,
            fontweight="bold", color=BLUE_D, zorder=4)
    ax.text(x + sw / 2, 8.08, port, ha="center", va="center", fontsize=5.9,
            color=ORANGE, zorder=4)
    ax.text(x + sw / 2, 7.72, d1, ha="center", va="center", fontsize=5.6,
            color=INK, zorder=4)
    ax.text(x + sw / 2, 7.44, d2, ha="center", va="center", fontsize=5.6,
            color=INK, zorder=4)

# ------------------------------------------------------------------ 数据层
box(ax, 1.18, 5.58, 3.42, 1.10, "MySQL 8  :3306\nsmart_resume · 39 张表\n（业务 26）", fs=6.1)
box(ax, 4.74, 5.58, 3.42, 1.10, "Redis 7  :6379\n验证码 / 一次性票据\n岗位列表缓存", fs=6.1)
box(ax, 8.30, 5.58, 2.62, 1.10, "Nacos  :8848\n服务注册与发现", fs=6.1)

# ------------------------------------------------------------------ 部署层
box(ax, 1.18, 4.00, 3.30, 1.10, "宿主 nginx  :8088\ndist 静态托管 + /api 反代", fs=6.0,
    fc=GREEN_F, ec=GREEN)
arrow(ax, (4.52, 4.55), (4.92, 4.55), color=GREEN, lw=1.0, ms=6)
box(ax, 5.02, 4.00, 2.72, 1.10, "容器 nginx  :80\n统一对外入口", fs=6.0, fc=GREEN_F, ec=GREEN)
arrow(ax, (7.78, 4.55), (8.18, 4.55), color=GREEN, lw=1.0, ms=6)
box(ax, 8.28, 4.00, 2.64, 1.10, "gateway  :8080\n单一入口", fs=6.0, fc=GREEN_F, ec=GREEN)

# ------------------------------------------------------------------ 技术底座
ax.text(LX + 0.06, 3.56,
        "技术底座：Java 17 · Spring Boot 3.2.11 · Spring Cloud Alibaba 2023.0.3.2 · "
        "MyBatis-Plus 3.5.10.1 · Vue 3 · Python 3 + FastAPI · Maven 多模块",
        ha="left", va="center", fontsize=5.9, color=GRAY)

# ------------------------------------------------------------------ 右侧：采集与外部系统
rect(ax, RX, 3.86, RW, 7.34, fc="#FEF8F2", ec="#E7C9AC", lw=0.8, zorder=1)
ax.text(RX + RW / 2, 10.86, "采集端与外部系统", ha="center", va="center", fontsize=7.0,
        fontweight="bold", color=ORANGE)

box(ax, RX + 0.14, 9.42, RW - 0.28, 1.06,
    "采集端（Python）FastAPI  :8000\n检索 / 详情 / JD 回填 · 独立进程", fs=6.0,
    fc=ORANGE_F, ec=ORANGE)

CW_R = RW - 0.28 - 0.34          # 右侧留 0.34cm 竖直走线通道
X_R = RX + 0.14
CX_R = X_R + CW_R / 2
SPINE = RX + RW - 0.30

box(ax, X_R, 7.80, CW_R, 1.34, "", fc="#FFF4EE", ec=ORANGE)
ax.text(CX_R, 8.88, "浏览器通道（仅 BOSS）", ha="center", va="center",
        fontsize=6.0, fontweight="bold", color=ORANGE, zorder=4)
ax.text(CX_R, 8.48, "Chrome CDP  :9444", ha="center", va="center", fontsize=6.0,
        color=INK, zorder=4)
ax.text(CX_R, 8.16, "浏览器扩展  :19826", ha="center", va="center", fontsize=6.0,
        color=INK, zorder=4)
ax.text(CX_R, 7.92, "页面内执行 JS 取数后回传", ha="center", va="center",
        fontsize=5.4, color=GRAY, zorder=4)

plat = [("BOSS 直聘", "boss"), ("猎聘", "liepin"), ("智联招聘", "zhilian")]
for i, (nm, code) in enumerate(plat):
    y = 6.86 - i * 0.68
    box(ax, X_R, y, CW_R, 0.56, "%s（%s）" % (nm, code), fs=6.0,
        fc=WHITE, ec="#D9A268")

box(ax, RX + 0.14, 4.34, RW - 0.28, 0.98,
    "DeepSeek API\n/v1/chat/completions", fs=5.9, fc=PURPLE_F, ec=PURPLE)
ax.text(RX + RW / 2, 4.12, "由 resume-service 直连 · temperature = 0", ha="center",
        va="center", fontsize=5.2, color=PURPLE)

# ------------------------------------------------------------------ 连线
# 表现层 -> 网关
arrow(ax, (3.54, 10.32), (3.54, 9.90), color=BLUE, lw=1.0, ms=6)
arrow(ax, (8.50, 10.32), (6.90, 9.90), color=BLUE, lw=1.0, rad=-0.10, ms=6)

# 网关 -> 五服务（总线 + 支线）
bus_y = 8.92
ax.add_line(Line2D([4.60, 4.60], [9.12, bus_y], color=BLUE, lw=1.0, zorder=3))
x_first = 1.18 + sw / 2
x_last = 1.18 + 4 * (sw + 0.12) + sw / 2
ax.add_line(Line2D([x_first, x_last], [bus_y, bus_y], color=BLUE, lw=1.0, zorder=3))
for i in range(5):
    cx = 1.18 + i * (sw + 0.12) + sw / 2
    arrow(ax, (cx, bus_y), (cx, 8.66), color=BLUE, lw=0.9, ms=5)

# 服务 -> 数据（虚线）
for cx in (2.89, 5.20, 8.61):
    ax.add_line(Line2D([cx, cx], [7.18, 6.70], color=GRAY, lw=0.8,
                       linestyle=(0, (3, 2)), zorder=2))


# 采集链路：admin-service -> 采集端（沿右侧通道上行）
admin_right = 1.18 + 4 * (sw + 0.12) + sw
elbow(ax, [(admin_right, 7.86), (CH1, 7.86), (CH1, 10.28), (RX + 0.14, 10.28)],
      color=ORANGE, lw=1.1, ms=6)
ax.text(CH1 + 0.09, 9.34, "HTTP", ha="center", va="center", fontsize=5.2, color=ORANGE,
        rotation=90)

# 采集端 -> 浏览器通道 -> BOSS
arrow(ax, (CX_R, 9.40), (CX_R, 9.16), color=ORANGE, lw=0.9, ms=5)
arrow(ax, (CX_R, 7.78), (CX_R, 7.44), color=ORANGE, lw=0.9, ms=5)

# 采集端 -> 三平台：右侧竖直主干，分别向 BOSS / 猎聘 / 智联 引一条支线
plat_mid = [6.86 + 0.28 - i * 0.68 for i in range(3)]
ax.add_line(Line2D([SPINE, SPINE], [9.42, plat_mid[-1]], color=ORANGE, lw=0.9,
                   zorder=3))
for ym in plat_mid:
    arrow(ax, (SPINE, ym), (X_R + CW_R - 0.02, ym), color=ORANGE, lw=0.9, ms=5)

# resume-service -> DeepSeek：走业务层与数据层之间的缝隙，不穿过任何方框
resume_cx = 1.18 + 1 * (sw + 0.12) + sw / 2
elbow(ax, [(resume_cx, 7.20), (resume_cx, 6.93), (CH2, 6.93), (CH2, 4.84),
           (RX + 0.14, 4.84)],
      color=PURPLE, lw=1.0, ls=(0, (4, 2)), ms=6)
ax.text(CH2 + 0.07, 5.60, "HTTPS", ha="center", va="center",
        fontsize=5.0, color=PURPLE, rotation=90)

# ------------------------------------------------------------------ 图例与说明
ly = 3.16
items = [
    (BLUE, "-", "HTTP 调用"),
    (GRAY, (0, (3, 2)), "数据/注册访问"),
    (ORANGE, "-", "采集链路"),
    (PURPLE, (0, (4, 2)), "外部 AI 服务"),
]
x = LX + 0.06
for color, ls, label in items:
    ax.add_line(Line2D([x, x + 0.60], [ly, ly], color=color, lw=1.1, linestyle=ls))
    ax.text(x + 0.68, ly, label, ha="left", va="center", fontsize=5.9, color=INK)
    x += 2.24

ax.text(LX + 0.06, 2.74,
        "七个 Java 模块 = gateway + common + 五个业务微服务；采集端是独立 Python 进程，"
        "与 Java 侧只通过 HTTP 交互，不注册到 Nacos。",
        ha="left", va="center", fontsize=5.9, color=GRAY)

save(fig, "fig2_4_architecture",
     "七模块+采集端；端口取自 application.yaml；采集链取自 docs/01 §2.2")
