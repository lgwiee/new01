---
title: 简历诊断（JD 关键词覆盖 + 缺口建议）
version: 1.0.0
owner: resume-service
updated: 2026-11-23
model: 覆盖率部分纯计算（不调模型）；建议措辞可选用 deepseek-chat
where: 新接口 GET /api/resume/{resumeId}/diagnose?jobId={jobId}
---

# 03 · 简历诊断

## 概述

给定**一份简历 × 一个岗位**，回答三个问题：
① 岗位要求的技能里，简历命中了哪些？② 缺哪些？③ 缺的那几个值得补吗、大概怎么补？

**先算数，再说话**：覆盖率是纯集合运算（可直接核对），模型只负责把缺口说成人话。

## 使用场景

- 岗位详情弹窗 / 简历页上的「诊断这份简历」
- 投递前自查（"我投这个岗还差点什么"）

## 输入输出

| 项目 | 说明 |
|---|---|
| 输入 | `resumeId`（读 `resume_skill` + `skill_tag`）、`jobId`（读 `job_skill` + `job.title`/`jd_text`） |
| 输出 | `{coverage: 0.67, hit:[{skill,weight}], missing:[{skill,weight}], advice:[string], disclaimer}` |

## 计算规则（不调模型，可复现）

```
hit      = resume_skill ∩ job_skill
missing  = job_skill − resume_skill
coverage = Σweight(hit) / Σweight(job_skill)        # 若无权重，按技能条数
排序      = missing 按 weight 降序、再按 skill 出现频次降序
```

**注意**：`job_skill` 只覆盖有技能标签的岗位；若岗位无技能数据（缺 JD），
必须返回 `coverage=null` + `reason=no_job_skill`，**不许用标题猜技能**。

## 建议措辞（可选，调模型时用）

```text
你是简历诊断顾问。输入是：岗位名称、岗位要求的技能数组（按权重降序）、
简历已命中的技能、缺失的技能。输出 2~4 条建议，每条 ≤ 40 字。

# 规则
1. 只说"补什么"和"补在哪个部分"（项目/技能/经历），**不许替用户编造经历**。
2. 不许出现"一定/保证/稳过/录用率"这类词；不许给分数或概率。
3. 缺失技能里若有两个以上属于同一技术栈（如 Redis + 消息队列），合并成一条说。
4. 若缺失技能数量 ≥ 5，只讲最重要的 3 个，其余归纳为"其余 N 个可在项目里顺带体现"。
5. 不评论简历的排版、照片、格式。
```

## 失败兜底

| 情况 | 行为 |
|---|---|
| 岗位无技能数据 | `coverage=null, reason=no_job_skill`，前端显示"该岗位缺少技能信息，无法诊断" |
| 简历无技能数据 | `coverage=0`，`advice` 改为"先完善简历技能部分" |
| 模型失败 | 只返回计算结果（hit/missing/coverage），`advice=[]`，前端不显示建议区 |

## 边界（不许做）

- 不输出"录用概率""匹配分"这种伪量化指标（我们的匹配分另有口径，见 04）。
- 不改写简历、不覆盖用户内容；建议只读。
- 不把缺失技能说成"你必须会"——只能说"该岗位要求里有，你简历里没体现"。
