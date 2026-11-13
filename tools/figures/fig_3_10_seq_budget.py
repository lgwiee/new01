# -*- coding: utf-8 -*-
"""图3.10 采集任务与额度预占顺序图（T177 新增）。

事实来源：
* 任务创建 → admin-service 调 job-service —— admin 采集控制页 + job-service CrawlTaskService
* 预占 —— CrawlBudgetService.reserve(ReserveRequest{platform, listPages, detailPages,
  purpose, taskRef, userId})，见 budget/CrawlBudgetService.java:49 与 impl:79
  ReserveRequest 注释写明换算口径：BOSS 15 页/页、智联 20 页/页、猎聘 40 页/页
* 结算 —— CrawlBudgetService.finish(reservationId, listPagesUsed, detailPagesUsed)，impl:165
  未报用的预占单由 markUnreported 兜底（impl:317）
* 双账本 —— crawl_daily_budget（按日期 + 平台记账）+ crawl_page_reservation（预占单，审计证据）
* 采集通道 —— docs/01 §2.2：BOSS 走 bridge(19826) → Chrome(9444)；猎聘 / 智联 httpx 直连
* 入库去重 —— source_id（T116）+ spider_log 记录每次执行
* 平台规范名 —— Platforms.BOSS / LIEPIN / ZHILIAN
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

s = Seq(16.0, [
    ("管理员", ""),
    ("admin\n:8085", ""),
    ("job-service\n:8083", ""),
    ("CrawlBudget\nService", ""),
    ("crawl_daily\n_budget", ""),
    ("crawl_page\n_reservation", ""),
    ("采集端\n:8000", ""),
    ("BOSS /\n猎聘 / 智联", ""),
])
s.name = "fig3_10_seq_budget"

s.call(0, 1, "POST /api/admin/crawl/start")
s.call(1, 2, "Feign 创建采集任务（/internal/**）")
s.call(2, 3, "reserve(platform, listPages, detailPages)")
s.call(3, 4, "SELECT 当日已用（按 platform 行）")
s.ret(4, 3, "used / limit（三平台各自独立）", dy=0.86)
s.note(3, "额度按平台分开：BOSS 60 列表页 / 150 详情页是风控红线，\n"
          "三平台合用一个池子时曾出现“猎聘花到 150/150，BOSS 一条跑不了”。", w=6.6)
s.call(3, 5, "INSERT 预占单（status = RESERVED）")
s.ret(5, 3, "reservationId")
s.ret(3, 2, "ReserveResponse（reservationId + 剩余额度）", dy=0.80)

s.call(2, 6, "POST /api/job/search（带 JD 时再调 /detail）", dy=0.78)
s.call(6, 7, "BOSS：bridge :19826 → Chrome :9444\n猎聘 / 智联：httpx 直连", dy=1.04)
s.ret(7, 6, "原始页面数据（raw JSON）", dy=0.78)
s.ret(6, 2, "采集结果 JSON（含失败条目与错误码）", dy=0.80)

s.self_call(2, "去重入库（source_id）+ 写 spider_log", dw=0.72)
s.call(2, 3, "finish(reservationId, 实际列表页, 实际详情页)", dy=0.80)
s.call(3, 4, "UPDATE 当日账本：记实际用量")
s.call(3, 5, "UPDATE 预占单：SETTLED / 余额退回")
s.ret(5, 3, "退回明细", dy=0.66)
s.ret(3, 2, "SettleResponse（退回页数）", dy=0.74)
s.note(3, "失败或超时未报用：预占单由 markUnreported 兜底，全额退回，\n"
          "避免“扣了额度但一条都没采到”。", w=6.2)
s.ret(2, 1, "任务结果（入库条数 / 失败条数）", dy=0.76)
s.ret(1, 0, "展示任务进度", dy=0.70)
s.render()
