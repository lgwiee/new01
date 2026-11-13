# -*- coding: utf-8 -*-
"""图3.7 简历上传与 AI 解析顺序图（T177 更新：加入结构门，位置在付费调用之前）。

事实来源：
* 上传入口 POST /api/resume/upload —— ResumeController#upload
* 落盘 + 写库（parse_status=0）后 @Async 触发 —— ResumeServiceImpl
* 正文提取 —— ResumeTextExtractor#extract（PDF/Word 直取，图片 OCR）
* 结构门 —— ResumeStructureGate#evaluate(text, minChars=200, minSectionHits=3)
* 通过才调模型 —— ResumeParseServiceImpl → DeepSeekClient（/v1/chat/completions）
* 不通过 —— parse_status=2 + failReason，错误码 RESUME_NOT_RECOGNIZED（ResumeErrorCodes）
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

s = Seq(16.0, [
    ("求职者", ""),
    ("Gateway", ":8080"),
    ("Resume\nController", ""),
    ("Resume\nService", ""),
    ("ResumeParse\nService", ""),
    ("Resume\nStructureGate", ""),
    ("DeepSeek\nAPI", ""),
    ("MySQL", ""),
])
s.name = "fig3_7_seq_parse"

s.call(0, 1, "POST /api/resume/upload (file)")
s.call(1, 2, "路由（带 X-User-Id）")
s.call(2, 3, "upload(userId, file)")
s.call(3, 7, "insert resume（parse_status = 0）")
s.ret(3, 0, "Result<resumeId>（立即返回，不阻塞）", dy=0.88)

s.call(3, 4, "@Async parseAsync(resumeId)")
s.self_call(4, "ResumeTextExtractor.extract(file)", dw=0.72)
s.note(4, "① 正文提取：PDF / Word 直取，图片走 OCR，得到纯文本", w=5.4)

s.call(4, 5, "evaluate(text, 200, 3)")
s.note(5, "② 结构门（本地、零成本、不联网）\n"
          "   身份线索 且 经历线索 且 段落词 ≥ 3 类\n   且 正文 ≥ 200 字", w=6.0)
s.ret(5, 4, "Result(通过 / 不通过 + reasonText)")

s.call(4, 7, "update parse_status = 2, fail_reason")
s.ret(7, 4, "RESUME_NOT_RECOGNIZED（不调用模型）", dy=0.92)

s.call(4, 6, "POST /v1/chat/completions（通过才调用）", dy=0.82)
s.ret(6, 4, "结构化 JSON：技能 / 教育 / 工作", dy=0.86)
s.call(4, 7, "写 resume + 三张子表，parse_status = 1")
s.ret(7, 4, "rows affected")

s.call(1, 0, "GET /api/resume/status（前端轮询）", dy=0.68)
s.render()
