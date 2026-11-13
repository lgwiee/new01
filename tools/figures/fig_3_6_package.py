# -*- coding: utf-8 -*-
"""图3.6 全系统后端代码包图（T177 更新）。

T177 补入：job-service 的 budget/、cache/、platform/ 三个新包，
common 的 utils.PasswordPolicy，user-service 的 PasswordResetCodeService。
同时把 9 月版写错的包名 com.recruit.* 改成真实的 com.smartrecruit.<服务>.*。

事实来源：直接读 afterEnd/ 下的目录树（find afterEnd -name "*.java"），
不按记忆写。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 16.0, 8.60
fig, ax = canvas(W, H, y0=1.74)

PW = 7.55
COLS = [0.28, 8.16]


def pkg(c, y, name, lines, fc="#F7FAFE", ec=BLUE, hh=0.44, note_text=None):
    h = hh + 0.16 + len(lines) * 0.30 + (0.26 if note_text else 0)
    x = COLS[c]
    rect(ax, x, y - h, PW, h, fc=fc, ec=ec, lw=0.9, zorder=2)
    rect(ax, x, y - hh, PW, hh, fc="#DCE9F7", ec=ec, lw=0.9, zorder=3)
    ax.text(x + 0.14, y - hh / 2, name, ha="left", va="center", fontsize=6.4,
            fontweight="bold", color=BLUE_D, zorder=4)
    ty = y - hh - 0.20
    for ln in lines:
        ax.text(x + 0.22, ty, ln, ha="left", va="top", fontsize=5.3, color=INK, zorder=4)
        ty -= 0.30
    if note_text:
        ax.text(x + 0.22, ty - 0.02, note_text, ha="left", va="top", fontsize=5.0,
                color=GRAY, zorder=4)
    return y - h


# ------------------------------------------------------------------ 左列
y = 9.90
y = pkg(0, y, "com.smartrecruit.common  ·  公共模块（被六个服务依赖）", [
    "result        Result / ResultCode / ResultStatusAdvice",
    "exception     BusinessException / GlobalExceptionHandler",
    "utils         JwtUtil / PasswordPolicy / PasswordUtils",
    "config        LoginRequiredAuthFilter（各服务白名单）",
])
y = pkg(0, y - 0.16, "com.smartrecruit.gateway  ·  网关（:8080）", [
    "filter        鉴权头透传 / CORS",
    "config        RouteConfig（discovery.locator）",
])
y = pkg(0, y - 0.16, "com.smartrecruit.user  ·  用户服务（:8081）", [
    "controller    UserController / PasswordResetController",
    "service.impl  PasswordResetService（链接）",
    "              PasswordResetCodeService（验证码，T174）",
    "config        SecurityConfig / RedisConfig",
    "entity        User / PasswordResetToken",
])
y = pkg(0, y - 0.16, "com.smartrecruit.resume  ·  简历服务（:8082）", [
    "util          ResumeStructureGate / ResumeTextExtractor",
    "config        ResumeParseProperties / AiConfigGuard",
    "client        DeepSeekClient",
    "service.impl  ResumeServiceImpl / ResumeParseServiceImpl",
])

# ------------------------------------------------------------------ 右列
y = 9.90
y = pkg(1, y, "com.smartrecruit.job  ·  岗位服务（:8083）", [
    "budget        CrawlBudgetService / CrawlDailyBudget",
    "              CrawlPageReservation（T147 / T168）",
    "cache         JobCacheService（Redis 读穿，降级可用）",
    "platform      PlatformScraper / Platforms / collector",
    "              DetailCapability / PlatformFailures",
    "ingest        JD 回填与去重入库",
    "task          CrawlTaskService（采集任务编排）",
    "salary        SalaryParser（薪资结构化）",
], fc="#FBF8F2", ec=ORANGE)
y = pkg(1, y - 0.16, "com.smartrecruit.match  ·  匹配服务（:8084）", [
    "scoring       MatchScoringEngine / MatchScoreConstants",
    "              SkillRelationGraph / ScoringDataLoader",
    "              SalaryGapAnalyzer",
    "recall        RecallCandidateSelector（城市硬门）",
    "cache         RecommendCacheService",
    "controller    Match / Question / Story / Notification",
    "feign         Resume / Job / User / UserAi FeignClient",
], fc="#F4F8EF", ec=GREEN)
y = pkg(1, y - 0.16, "com.smartrecruit.admin  ·  管理服务（:8085）", [
    "controller    管理端聚合接口（岗位 / 用户 / 采集 / 发布）",
    "task          JobOfflineSweeper（03:30，含 30% 比例护栏）",
], fc="#FCF3F1", ec=RED)

# ------------------------------------------------------------------ 说明
ax.text(0.28, 1.98,
        "包名一律为 com.smartrecruit.<服务名>.*（9 月版图里写的 com.recruit.* 与实际不符，本图已更正）；"
        "六个服务都依赖 common，服务之间只通过 Feign 调 /internal/**。",
        ha="left", va="center", fontsize=5.4, color=GRAY)
ax.text(0.28, 2.30,
        "T177 新增：job-service 的 budget / cache / platform 三个包，common.utils.PasswordPolicy，"
        "user-service.service.impl.PasswordResetCodeService。",
        ha="left", va="center", fontsize=5.4, color=ORANGE)

save(fig, "fig3_6_package", "包名改回 com.smartrecruit.*；补 budget/cache/platform/PasswordPolicy")
