# -*- coding: utf-8 -*-
"""图3.8 智能匹配推荐顺序图（T177：内容按代码复核，未改链路，只统一画法）。

事实来源：
* POST /api/match/recommend —— MatchController#recommend
* MatchService#recommend → doRecommend —— service/MatchService.java:44/59
* 直查 MySQL 取打分数据，不经 Redis 缓存 —— MatchServiceImpl（T117 后只读 scoring 数据）
* 五维加权 40/20/20/10/10 —— MatchScoreConstants
* 技能关系系数：同义 ×1.00、父子 ×0.92、相关 ×0.82 —— SkillRelationGraph#weight
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

s = Seq(16.0, [
    ("求职者", ""),
    ("Gateway", ":8080"),
    ("Match\nController", ""),
    ("Match\nService", ""),
    ("Resume\nFeignClient", ""),
    ("Job\nFeignClient", ""),
    ("Scoring\nData", ""),
    ("Match\nEngine", ""),
])
s.name = "fig3_8_seq_match"

s.call(0, 1, "POST /api/match/recommend {resumeId, limit}")
s.call(1, 2, "路由（带 X-User-Id）")
s.call(2, 3, "recommend(req, resume)")
s.call(3, 4, "getResumeByUserId(uid)")
s.ret(4, 3, "ResumeDTO（画像：技能 / 学历 / 年限 / 城市 / 薪资）", dy=0.76)
s.call(3, 5, "listActiveJobs()")
s.ret(5, 3, "List<JobDetailDTO>（status = 1）", dy=0.72)
s.call(3, 6, "loadJobSkillsByJob / loadRelationGraph", dy=0.78)
s.ret(6, 3, "岗位技能表 + 技能关系图", dy=0.72)
s.self_call(3, "RecallCandidateSelector.select（城市前缀硬门）", dw=0.72)
s.note(6, "打分数据直查 MySQL：match-service 不缓存打分输入；\n"
          "五维加权 技能 40 / 城市 20 / 薪资 20 / 经验 10 / 学历 10。", w=6.2)
s.call(3, 7, "逐岗位 score(简历画像, 岗位画像, 关系图)", dy=0.72)
s.ret(7, 3, "五维得分 + 档位（A≥85 / B≥70 / C≥55 / D≥40）+ 缺口", dy=0.86)
s.note(7, "技能命中按关系系数折算：同义 ×1.00、父子 ×0.92、相关 ×0.82，\n"
          "所以“Java”与“JavaSE”不会被判成完全不匹配。", w=6.4)
s.ret(3, 0, "Result<List<RecommendItem>>（Top-N，按分排序）", dy=0.72)
s.render()
