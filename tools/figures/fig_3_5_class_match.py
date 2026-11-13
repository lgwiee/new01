# -*- coding: utf-8 -*-
"""图3.5 智能匹配业务类图（T177 更新：类名与代码对齐，去掉已废弃的 CozeService）。

T177 只做两件事：把 9 月版里对不上的类名改成现在的真实类；补上打分引擎周边的
scoring / recall / cache 三个包里的关键类。打分规则本身没变（技能 40 + 城市 20 +
薪资 20 + 经验 10 + 学历 10），所以权重照旧。

事实来源：
* MatchController —— controller/MatchController.java（/calculate、/recommend、/explain）
* MatchService#recommend / calculateMatch / doRecommend —— service/MatchService.java:30-59
* MatchScoringEngine#score(resume, job, graph) —— scoring/MatchScoringEngine.java:120
* MatchScoreConstants：MAX_SKILL=40、MAX_CITY=20、MAX_SALARY=20、MAX_EXPERIENCE=10、
  MAX_EDUCATION=10、TOTAL_MAX=100 —— scoring/MatchScoreConstants.java:34-60
* SkillRelationGraph / ScoringDataLoader / SalaryGapAnalyzer / RecallCandidateSelector /
  RecommendCacheService —— 同名源文件
* ResumeFeignClient / JobFeignClient —— feign/ 下
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 16.0, 10.10
fig, ax = canvas(W, H, y0=0.12)

CW = 5.02
COLS = [0.30, 5.50, 10.70]
CX = [c + CW / 2 for c in COLS]
NAME_H, LH, PAD = 0.56, 0.32, 0.26
GAP = 0.52

BOX = {}


def ch(n):
    return NAME_H + n * LH + PAD


def place(c, top, name, methods, key, fc="#F7FAFE", ec=BLUE):
    h = ch(len(methods))
    uml_class(ax, COLS[c], top - h, CW, name, [], methods, fs_name=6.4, fs=5.3,
              fc=fc, ec=ec, h_name=NAME_H, lh=LH)
    BOX[key] = (COLS[c], top - h, top)
    return top - h


y = 9.55
r1 = y
for c, nm, ml, key, fc, ec in [
    (0, "MatchController", [
        "+ recommend(req): Result<List<RecommendItem>>",
        "+ calculateMatch(req): Result<MatchResponse>",
        "+ explain(req): Result<MatchExplainResponse>"], "ctl", "#F7FAFE", BLUE),
    (1, "«interface» MatchService", [
        "+ recommend(req, resume): List<RecommendItem>",
        "+ calculateMatch(req, resume): MatchResponse",
        "+ doRecommend(resume, jobs, n, cap)"], "svc", "#F7FAFE", BLUE),
    (2, "ResumeFeignClient", [
        "+ getResumeByUserId(uid): Result<ResumeDTO>",
        "- 走 /internal/**，带 X-SR-Feign-Call"], "rfeign", GRAY_F, GRAY),
]:
    place(c, r1, nm, ml, key, fc, ec)

y = min(BOX[k][1] for k in ("ctl", "svc", "rfeign")) - GAP
r2 = y
for c, nm, ml, key, fc, ec in [
    (0, "MatchServiceImpl", [
        "- 取简历 → 召回 → 打分 → 排序",
        "- 结果写 match_record 并缓存"], "impl", "#F7FAFE", BLUE),
    (1, "MatchScoringEngine", [
        "+ score(resume, job, graph): MatchScoreResult",
        "- 五维加权：40 / 20 / 20 / 10 / 10",
        "- 分档 A≥85 B≥70 C≥55 D≥40 E"], "engine", "#E8F3E0", GREEN),
    (2, "JobFeignClient", [
        "+ listActiveJobs(): Result<List<JobDetailDTO>>",
        "- 只取 status = 1 的岗位"], "jfeign", GRAY_F, GRAY),
]:
    place(c, r2, nm, ml, key, fc, ec)

y = min(BOX[k][1] for k in ("impl", "engine", "jfeign")) - GAP
r3 = y
for c, nm, ml, key, fc, ec in [
    (0, "RecallCandidateSelector", [
        "+ select(resume, jobs, limit)",
        "- 城市前缀为硬门，先筛后排"], "recall", "#F7FAFE", BLUE),
    (1, "ScoringDataLoader", [
        "+ loadResumeProfile(userId)",
        "+ loadJobProfiles(jobIds)"], "loader", "#F7FAFE", BLUE),
    (2, "SkillRelationGraph", [
        "+ weight(a, b): BigDecimal",
        "- 同义 ×1.00 父子 ×0.92 相关 ×0.82"], "graph", "#E8F3E0", GREEN),
]:
    place(c, r3, nm, ml, key, fc, ec)

y = min(BOX[k][1] for k in ("recall", "loader", "graph")) - GAP
r4 = y
for c, nm, ml, key, fc, ec in [
    (0, "RecommendCacheService", [
        "+ get(key) / set(key, v, ttl)",
        "- 缓存不可用时降级直算"], "cache", "#F7FAFE", BLUE),
    (1, "MatchRecordMapper", [
        "+ insert(rec): int",
        "+ selectByUser(uid) / updateFavorite"], "mapper", "#F7FAFE", BLUE),
    (2, "SalaryGapAnalyzer", [
        "+ analyze(resume, job): SalaryGapView",
        "- 期望与岗位区间差额"], "salary", "#F7FAFE", BLUE),
]:
    place(c, r4, nm, ml, key, fc, ec)


def mid(k):
    x0, b, t = BOX[k]
    return b + (t - b) / 2, t, b


# ------------------------------------------------------------------ 关系
yc, t_ctl, b_ctl = mid("ctl")
_, t_svc, b_svc = mid("svc")
arrow(ax, (COLS[0] + CW + 0.02, yc), (COLS[1] - 0.02, yc), color=BLUE, lw=0.9, ms=6)

_, t_impl, b_impl = mid("impl")
arrow(ax, (COLS[0] + CW - 1.10, t_impl), (COLS[1] - CW + 1.70, b_svc), color=BLUE,
      lw=0.9, ls=(0, (4, 2)), ms=6, rad=0.08)
ax.text(COLS[0] + CW + 0.06, t_impl + 0.06, "implements", ha="left", va="bottom",
        fontsize=4.8, color=GRAY)

_, t_eng, b_eng = mid("engine")
yc2, _, _ = mid("engine")
arrow(ax, (COLS[0] + CW + 0.02, yc2 + 0.30), (COLS[1] - 0.02, yc2 + 0.30), color=GREEN,
      lw=1.2, ms=6)
ax.text((COLS[0] + CW + COLS[1]) / 2, yc2 + 0.42, "score()", ha="center", va="bottom",
        fontsize=4.9, color=GREEN)

_, t_rec, b_rec = mid("recall")
arrow(ax, (CX[0] - 1.45, b_impl), (CX[0] - 1.45, t_rec), color=BLUE, lw=0.9, ms=6)
ax.text(CX[0] - 1.38, (b_impl + t_rec) / 2, "召回", ha="left", va="center", fontsize=4.9,
        color=BLUE)

_, t_ld, b_ld = mid("loader")
arrow(ax, (CX[1] - 1.10, b_eng), (CX[1] - 1.10, t_ld), color=BLUE, lw=0.9, ms=6)
ax.text(CX[1] - 1.02, b_eng - 0.10, "读取评分数据", ha="left", va="top",
        fontsize=4.9, color=BLUE)

_, t_g, b_g = mid("graph")
arrow(ax, (COLS[1] + CW - 0.85, b_eng), (COLS[2] + 0.85, t_g), color=GREEN, lw=1.0,
      ms=6, ls=(0, (4, 2)))
ax.text(COLS[1] + CW + 0.06, b_eng - 0.10, "技能关系加权", ha="left", va="top",
        fontsize=4.8, color=GREEN)

# ------------------------------------------------------------------ 说明
note(ax, 0.30, 0.18, 15.42, 1.18,
     "与 9 月版的差别：删掉 CozeService（扣子智能体已不再使用，模型改为 DeepSeek 且只在简历解析侧调用），"
     "MatchService 补出 doRecommend 与 explain。\n"
     "打分仍是五维加权 100 分制，权重取自 MatchScoreConstants（40/20/20/10/10）；"
     "技能命中按 SkillRelationGraph 的关系系数折算，同义技能不会被判成“完全不匹配”。\n"
     "缓存读写、match_record 落库与薪资差额分析分别由 MatchServiceImpl / MatchScoringEngine 直接调用，"
     "为避免长箭头穿框，图上未逐一连线。",
     fs=5.1)

save(fig, "fig3_5_class_match", "类名对齐代码；权重 40/20/20/10/10 取自 MatchScoreConstants")
