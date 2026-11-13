# -*- coding: utf-8 -*-
"""图3.4 简历上传与解析业务类图（T177 更新）。

T177 补入 ResumeStructureGate（结构门）、ResumeParseProperties，并画出"非简历判定"分支。
事实来源（类名与方法均取自源码）：
* ResumeController / ResumeService / ResumeServiceImpl / ResumeParseService /
  ResumeParseServiceImpl —— resume-service/src/main/java/com/smartrecruit/resume/
* ResumeTextExtractor#extract —— util/ResumeTextExtractor.java（PDF/Word 直取，图片 OCR）
* ResumeStructureGate#evaluate(text, minChars, minSectionHits)
  —— util/ResumeStructureGate.java:189，四项判定 + Result(resume, missingText, reasonText)
* ResumeParseProperties：minChars=200、minSectionHits=3、structureGate.enabled
  —— config/ResumeParseProperties.java:33/46/49
* DeepSeekClient —— client/DeepSeekClient.java
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

W, H = 16.0, 10.35
fig, ax = canvas(W, H, y0=0.14)

CW = 5.02
COLS = [0.30, 5.50, 10.70]
CX = [c + CW / 2 for c in COLS]


def cls(c, y, name, methods, fc="#F7FAFE", ec=BLUE, fs_name=6.6):
    h = uml_class(ax, COLS[c], y, CW, name, [], methods, fs_name=fs_name, fs=5.4,
                  fc=fc, ec=ec, h_name=0.56, lh=0.32)
    return y + h


# ------------------------------------------------------------------ 第 1 排
cls(0, 8.42, "ResumeController", [
    "+ upload(userId, file): Result<Long>",
    "+ getStatus(resumeId): Result<Status>",
    "+ getDetail(resumeId): Result<Resume>",
])
cls(1, 8.42, "«interface» ResumeService", [
    "+ upload(userId, file): Long",
    "+ getStatus(resumeId): Integer",
    "+ getDetail(resumeId): Resume",
])
cls(2, 8.42, "«interface» ResumeParseService", [
    "+ parseAsync(resumeId): void",
    "+ parse(fileUrl): ParseResult",
])

# ------------------------------------------------------------------ 第 2 排
cls(0, 6.20, "ResumeServiceImpl", [
    "- 文件落盘（用户目录 + UUID）",
    "- 写 resume 后 @Async 解析",
])
cls(1, 6.20, "ResumeParseServiceImpl", [
    "- 提取正文 → 结构门 → 模型",
    "- 通过才写库；否则置状态 2",
])
cls(2, 6.20, "ResumeTextExtractor", [
    "+ extract(file): String",
    "- PDF / Word 直取，图片走 OCR",
])

# ------------------------------------------------------------------ 第 3 排
cls(0, 4.10, "DeepSeekClient", [
    "+ chat(messages): String",
    "- temperature = 0",
], fc=PURPLE_F, ec=PURPLE)
cls(1, 4.10, "ResumeMapper", [
    "+ insert(resume): int",
    "+ updateStatus(id, status): int",
])
cls(2, 4.10, "ResumeStructureGate", [
    "+ evaluate(text, minChars,",
    "      minSectionHits): Result",
    "+ Result.reasonText(): String",
], fc="#E8F3E0", ec=GREEN)

# ------------------------------------------------------------------ 第 4 排
cls(1, 1.98, "Resume（实体）", [
    "- parseStatus / failReason",
    "- 关联 education / work / skill 三张子表",
])
cls(2, 1.98, "ResumeParseProperties", [
    "- minChars = 200",
    "- minSectionHits = 3",
    "- structureGate.enabled = true",
], fc=GRAY_F, ec=GRAY)

# ------------------------------------------------------------------ 关系
arrow(ax, (COLS[0] + CW + 0.02, 8.95), (COLS[1] - 0.02, 8.95), color=BLUE, lw=0.9,
      ls=(0, (4, 2)), ms=6)
ax.text((COLS[0] + CW + COLS[1]) / 2, 9.06, "调用", ha="center", va="bottom",
        fontsize=4.9, color=GRAY)

arrow(ax, (COLS[0] + CW - 1.30, 7.44), (COLS[1] - CW + 2.05, 8.60), color=BLUE, lw=0.9,
      ls=(0, (4, 2)), ms=6, rad=0.10)
ax.text(COLS[0] + CW + 0.04, 8.16, "implements", ha="left", va="center", fontsize=4.8,
        color=GRAY)

arrow(ax, (COLS[0] + CW + 0.02, 6.80), (COLS[1] - 0.02, 6.80), color=BLUE, lw=0.9, ms=6)
ax.text((COLS[0] + CW + COLS[1]) / 2, 6.90, "parseAsync", ha="center", va="bottom",
        fontsize=4.9, color=GRAY)

arrow(ax, (COLS[1] + CW - 1.40, 7.44), (COLS[2] - CW + 1.80, 8.60), color=BLUE, lw=0.9,
      ls=(0, (4, 2)), ms=6, rad=-0.10)
ax.text(COLS[1] + CW + 0.05, 8.16, "implements", ha="left", va="center", fontsize=4.8,
        color=GRAY)

arrow(ax, (COLS[1] + CW + 0.02, 6.80), (COLS[2] - 0.02, 6.80), color=BLUE, lw=0.9, ms=6)
ax.text((COLS[1] + CW + COLS[2]) / 2, 6.90, "extract", ha="center", va="bottom",
        fontsize=4.9, color=GRAY)

# 先过门（本地、零成本）
arrow(ax, (CX[2], 6.18), (CX[2], 5.66), color=GREEN, lw=1.4, ms=7)
ax.text(CX[2] - 0.10, 6.06, "先过门 · 本地零成本", ha="right", va="center",
        fontsize=5.0, color=GREEN)

# 通过后落库
arrow(ax, (CX[1], 6.18), (CX[1], 5.66), color=BLUE, lw=0.9, ms=6)
ax.text(CX[1] - 0.10, 6.06, "通过后落库", ha="right", va="center", fontsize=5.0,
        color=BLUE)

# 通过才调用模型
arrow(ax, (COLS[1] - 0.10, 6.20), (COLS[0] + CW - 0.60, 5.66), color=PURPLE, lw=1.1,
      ms=6, rad=0.12)
ax.text(COLS[0] + CW - 1.25, 6.02, "通过才调用", ha="left", va="center", fontsize=5.1,
        color=PURPLE)

# 配置注入
arrow(ax, (CX[2], 3.62), (CX[2], 4.08), color=GRAY, lw=0.8, ls=(0, (3, 2)), ms=5)
ax.text(CX[2] - 0.10, 3.86, "参数由此注入", ha="right", va="center", fontsize=4.9,
        color=GRAY)

# Mapper -> Resume
arrow(ax, (CX[1], 4.08), (CX[1], 3.62), color=BLUE, lw=0.9, ms=6)

# ------------------------------------------------------------------ 说明
note(ax, 0.30, 2.10, 5.02, 1.52,
     "非简历判定（结构门四项，全在本地）\n"
     "① 身份线索（手机/邮箱/姓名标签）\n"
     "② 经历线索（教育/工作/项目段落）\n"
     "③ 段落词 ≥ 3 类   ④ 正文 ≥ 200 字\n"
     "不通过 → RESUME_NOT_RECOGNIZED，\n"
     "parse_status = 2，并写入 failReason。",
     fs=5.0)

note(ax, 0.30, 0.32, 15.42, 1.16,
     "为什么把结构门放在付费调用之前：旧版只判“任意一个简历要素非空”，合同、报价单里出现一个手机号就能通过，"
     "于是每次误判都要实付一次模型调用；\n"
     "结构门把这笔钱挡在本地判定之后 —— 四项条件由 ResumeStructureGate.evaluate 静态完成，"
     "参数来自 ResumeParseProperties，不读库、不发请求。",
     fs=5.2, fc="#F4F8EF", ec=GREEN, color="#2F4F1C")

save(fig, "fig3_4_class_resume", "补 ResumeStructureGate / ResumeParseProperties / 非简历判定")
