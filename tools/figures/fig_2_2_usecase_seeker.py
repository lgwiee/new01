# -*- coding: utf-8 -*-
"""图2.2 求职者用例图（T177 更新）。

T177 新增用例：面试题库（选择题自测）、经历素材库、站内通知、找回密码。
事实来源：
* 面试题库 QuestionController / InterviewQuestion（match-service）
* 经历素材 InterviewStoryService / InterviewStory（match-service）
* 站内通知 NotificationController / notification 表
* 找回密码 PasswordResetCodeService（验证码通道）+ PasswordResetService（邮件链接通道）
* 邮箱验证码注册/登录：user-service EmailService / 验证码接口
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 15.0, 9.55
fig, ax = canvas(W, H, y0=0.15)

CASES = [
    "注册 / 登录（账号密码 · 邮箱验证码）",
    "找回密码（验证码 / 邮件链接）",
    "上传简历文件（PDF / Word / 图片）",
    "查看解析进度与结构化结果",
    "编辑完善个人简历",
    "搜索职位 / 多条件筛选",
    "查看职位详情 / 收藏职位",
    "查看推荐岗位（按匹配度排序）",
    "获取简历优化建议",
    "面试题库（A/B/C/D 选择题自测）",
    "经历素材库（按 STAR 结构沉淀）",
    "查看站内通知（投递与系统消息）",
]

# 系统边界
BX, BY, BW, BH = 3.55, 0.62, 11.15, 8.55
rect(ax, BX, BY, BW, BH, fc="#FBFCFE", ec=BLUE, lw=1.0, zorder=1)
ax.text(BX + 0.14, BY + BH - 0.26, "智能简历解析与岗位匹配推荐系统", ha="left", va="center",
        fontsize=6.8, fontweight="bold", color=INK, zorder=2)

# 参与者
AX = 1.55
actor(ax, AX, 2.55, "求职者")
hand = (AX + 0.42, 4.28)

n = len(CASES)
EW, EH = 8.35, 0.62
gap = (BH - 0.75 - n * EH) / (n - 1)
y = BY + BH - 0.62
for i, text in enumerate(CASES):
    ellipsis_uml(ax, BX + 1.35, y - EH, EW, EH, text, fs=6.5)
    ax.add_line(Line2D([hand[0], BX + 1.35], [hand[1], y - EH / 2], color=GRAY, lw=0.6,
                       linestyle=(0, (3, 2)), zorder=1))
    y -= EH + gap

ax.text(W / 2, 0.30, "说明：题库、素材库与站内通知由 match-service 提供；找回密码含验证码与邮件链接两条通道。",
        ha="center", va="center", fontsize=5.8, color=GRAY)

save(fig, "fig2_2_usecase_seeker", "12 个用例；新增题库/素材库/通知/找回密码")
