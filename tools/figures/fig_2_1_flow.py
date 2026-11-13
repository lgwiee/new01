# -*- coding: utf-8 -*-
"""图2.1 系统核心业务流程图（T177 更新）。

T177 新增两条支路：① 找回密码（验证码 / 邮件链接）② 岗位详情补 JD（正文回填）。
同时修正 9 月版里已经不成立的事实：阿里云 OSS → 本地磁盘；扣子智能体 → DeepSeek API；
Redis 队列 + Worker → @Async 异步；Gitee 第三方登录 → 邮箱验证码。

事实来源：
* 简历解析链：docs/01 §2.4（上传 → 正文提取 → 结构门 → 模型 → 落库）
  ResumeStructureGate 四项判定；失败置 parse_status=2 并记原因
* 补 JD：docs/01 §2.3（有 security_id 直连详情 1 次；否则按标题重搜，命中率 13%）
* 找回密码：PasswordResetCodeService（验证码，60s 频控，5 分钟有效）/
  PasswordResetService（邮件链接一次性 token）
* 采集与额度：docs/01 §2.2 + CrawlBudgetService.reserve / finish
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 16.0, 10.05
fig, ax = canvas(W, H, y0=0.25)

CW, GAP = 1.94, 0.20
X0 = 0.98
COLS = [X0 + i * (CW + GAP) for i in range(7)]
CX = [c + CW / 2 for c in COLS]

# ------------------------------------------------------------------ 泳道
LANES = [
    ("求职者端", 8.30, 1.34),
    ("支路", 6.98, 1.10),
    ("系统（业务微服务）", 4.18, 2.62),
    ("采集与智能", 2.28, 1.72),
]
LX, LW = 0.22, 15.56
for name, y, h in LANES:
    rect(ax, LX, y, LW, h, fc="#FDFEFF", ec="#D6E1EF", lw=0.8, zorder=1)
    rect(ax, LX, y, 0.66, h, fc="#E8EEF7", ec="#D6E1EF", lw=0.8, zorder=2)
    ax.text(LX + 0.33, y + h / 2, name, rotation=90, ha="center", va="center",
            fontsize=6.4, fontweight="bold", color=INK, zorder=3)


def node(c, y, text, h=0.78, fc=BLUE_F, ec=BLUE, fs=5.5, w=None, bold=False,
         color=INK, ls="-"):
    ww = w or CW
    box(ax, COLS[c], y, ww, h, text, fc=fc, ec=ec, fs=fs, bold=bold, color=color, ls=ls)
    return CX[c]


def harrow(c, y, w=None, color=BLUE):
    """第 c 列到第 c+1 列的水平箭头。"""
    ww = w or CW
    arrow(ax, (COLS[c] + ww + 0.01, y), (COLS[c + 1] - 0.02, y), color=color, lw=0.9,
          ms=5)


# ================================================================== 求职者端
Y1 = 8.52
node(0, Y1 + 0.06, "开始", h=0.62, fc=GRAY_F, ec=GRAY, w=1.20)
node(1, Y1, "注册 / 登录\n账号密码 / 验证码")
node(2, Y1, "上传简历\nPDF/Word/图片")
node(3, Y1, "等待解析\n（轮询进度）")
node(4, Y1, "查看结构化结果\n技能·教育·经历")
node(5, Y1, "搜索 / 筛选岗位")
node(6, Y1, "查看推荐并投递\n结束", fc=GRAY_F, ec=GRAY)

harrow(0, Y1 + 0.37, w=1.20)
for i in range(1, 6):
    harrow(i, Y1 + 0.37)

# ================================================================== 支路
Y2 = 7.10
box(ax, COLS[1] - 0.04, Y2, CW * 1.5, 0.72,
    "找回密码\n验证码（5 分钟有效）/ 邮件链接", fc=ORANGE_F, ec=ORANGE, fs=5.4)
arrow(ax, (CX[1], Y1 - 0.01), (CX[1], Y2 + 0.73), color=ORANGE, lw=0.9, ms=5,
      ls=(0, (3, 2)))
ax.text(CX[1] + 0.06, 8.14, "忘记密码", ha="left", va="center", fontsize=5.2, color=ORANGE)

box(ax, COLS[5] - 0.04, Y2, CW * 1.92, 0.72,
    "补 JD（正文回填）\n有 security_id 直连；否则重搜定位", fc=ORANGE_F, ec=ORANGE, fs=5.4)
arrow(ax, (CX[5], Y1 - 0.01), (CX[5], Y2 + 0.73), color=ORANGE, lw=0.9, ms=5,
      ls=(0, (3, 2)))
ax.text(CX[5] + 0.06, 8.14, "点“补 JD”", ha="left", va="center", fontsize=5.2, color=ORANGE)

# ================================================================== 系统泳道
YA = 5.95   # 上排
YB = 4.42   # 下排
node(1, YA, "接收并校验\n20MB·频控")
node(2, YA, "正文提取\nPDF / Word / OCR")
node(3, YA, "结构门四项判定\n本地·零成本", fc="#E8F3E0", ec=GREEN)
node(4, YA, "调 DeepSeek\n结构化解析", fc=PURPLE_F, ec=PURPLE)
node(5, YA, "岗位检索\n缓存 + 多条件")
node(6, YA, "五维打分→排序\n取 Top-N", fc="#E8F3E0", ec=GREEN)

node(1, YB, "user-service\n校验账号/发码")
node(3, YB, "否：置状态 2\n记未识别原因", fc=RED_F, ec=RED)
node(4, YB, "落库置状态 1\nresume+3 子表")
node(6, YB, "写 match_record\n与投递流水")

for i in (1, 2, 3, 4, 5):
    harrow(i, YA + 0.39)

# 列 1：登录 -> 校验；校验 -> 上排链条起点
arrow(ax, (CX[1], Y1 - 0.04), (CX[1], YB + 0.79), color=GRAY, lw=0.7, ls=(0, (2, 3)))
arrow(ax, (CX[1], YB + 0.79), (CX[1], YA - 0.01), color=BLUE, lw=0.9, ms=5)

# 上传 -> 接收校验
arrow(ax, (CX[2], Y1 - 0.01), (CX[2], YA + 0.79), color=BLUE, lw=0.9, ms=5)
# 等待 -> 正文提取
arrow(ax, (CX[3], Y1 - 0.01), (CX[3], YA + 0.79), color=BLUE, lw=0.9, ms=5)

# 结构门 通过 -> 调模型
ax.text(COLS[3] + CW + 0.03, YA + 0.50, "通过", ha="left", va="center", fontsize=5.0,
        color=GREEN)
# 结构门 不通过 -> 状态 2
arrow(ax, (CX[3] - 0.34, YA - 0.01), (CX[3] - 0.34, YB + 0.79), color=RED, lw=0.9, ms=5)
ax.text(CX[3] - 0.42, 5.52, "不通过", ha="right", va="center", fontsize=5.0, color=RED)
# 调模型 -> 落库
arrow(ax, (CX[4], YA - 0.01), (CX[4], YB + 0.79), color=BLUE, lw=0.9, ms=5)
# 落库 -> 查看结果（上箭头）
arrow(ax, (CX[4] + 0.46, YB + 0.79), (CX[4] + 0.46, Y1 - 0.02), color=BLUE, lw=0.9,
      ms=5)
ax.text(CX[4] + 0.52, 7.86, "状态 1", ha="left", va="center", fontsize=5.2, color=BLUE)

# 搜索 -> 岗位检索
arrow(ax, (CX[5], Y1 - 0.01), (CX[5], YA + 0.79), color=BLUE, lw=0.9, ms=5)
# 匹配 -> 五维打分
arrow(ax, (CX[6], Y1 - 0.01), (CX[6], YA + 0.79), color=BLUE, lw=0.9, ms=5)
# 五维打分 -> 写 match_record
arrow(ax, (CX[6], YA - 0.01), (CX[6], YB + 0.79), color=BLUE, lw=0.9, ms=5)

# ================================================================== 采集泳道
Y4 = 2.50
node(1, Y4, "定时/手动\n触发采集任务", fc=ORANGE_F, ec=ORANGE)
node(2, Y4, "按平台预占额度\nboss/liepin/智联", fc=ORANGE_F, ec=ORANGE)
node(3, Y4, "采集端 :8000\nBOSS 走 bridge\n猎聘/智联 httpx",
     fc=ORANGE_F, ec=ORANGE, h=0.94, fs=5.2)
node(4, Y4, "清洗 + 入库去重\nsource_id", fc=ORANGE_F, ec=ORANGE)
node(5, Y4, "按实际用量结算\n失败全额退回", fc=ORANGE_F, ec=ORANGE)
node(6, Y4, "写 spider_log\n与统计", fc=ORANGE_F, ec=ORANGE)

for i in (1, 2, 3, 4, 5):
    y = Y4 + (0.47 if i == 3 else 0.39)
    arrow(ax, (COLS[i] + CW + 0.01, y), (COLS[i + 1] - 0.02, y), color=ORANGE, lw=0.9,
          ms=5)

# 入库后供检索
ax.add_line(Line2D([CX[4], CX[4] + 0.62], [Y4 + 0.95, Y4 + 0.95], color=ORANGE, lw=0.8,
                   linestyle=(0, (3, 2)), zorder=1))
arrow(ax, (CX[4] + 0.62, Y4 + 0.95), (CX[4] + 0.62, YB - 0.02), color=ORANGE, lw=0.9,
      ms=5)
ax.text(CX[4] + 0.69, 3.66, "岗位落库，供检索与匹配", ha="left", va="center",
        fontsize=5.2, color=ORANGE)

# ------------------------------------------------------------------ 图例
ly = 1.72
items = [
    (BLUE, "-", "请求 / 数据流"),
    (ORANGE, "-", "采集链路与支路"),
    (GREEN, "-", "本地判定（不产生费用）"),
    (RED, "-", "失败分支"),
]
x = 0.30
for color, ls, label in items:
    ax.add_line(Line2D([x, x + 0.50], [ly, ly], color=color, lw=1.1, linestyle=ls))
    ax.text(x + 0.58, ly, label, ha="left", va="center", fontsize=5.5, color=INK)
    x += 3.55

ax.text(0.30, 1.24,
        "结构门排在付费调用之前：身份线索、经历线索、段落词≥3 类、正文≥200 字四项判定全部本地完成，"
        "不通过即判 RESUME_NOT_RECOGNIZED，不产生模型费用。",
        ha="left", va="center", fontsize=5.5, color=GRAY)
ax.text(0.30, 0.90,
        "简历文件落在本地磁盘（按用户与 UUID 命名），不再使用对象存储；解析由 @Async 异步执行，"
        "前端轮询解析状态。",
        ha="left", va="center", fontsize=5.5, color=GRAY)

save(fig, "fig2_1_flow", "三泳道 + 找回密码/补JD 支路；结构门在模型调用之前")
