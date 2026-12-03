# -*- coding: utf-8 -*-
"""T247：把 4 张新类图插进 02 成果文档 3.3 节，并重排后续图号。

- 先在 3.3.2 结束后插入 3.3.3–3.3.6（4 个三级标题 + 图 3.18–3.21）；
- 原「3.3.3 全系统后端代码包图」改为「3.3.7」，图 3.18 包图改为 3.22；
- 原图 3.19–3.31 全部 +4（3.23–3.35），正文里的「图 3.x」引用同步改号。
"""
import os
import re

import docx
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.shared import Cm, Pt

DOC = r"C:\Users\86135\Desktop\基于微服务架构的智能求职辅助系统的设计与实现（龙威屹-245102030724）\02毕业设计成果文档\基于微服务架构的智能求职辅助系统的设计与实现成果（245102030724龙威屹）.docx"
IMG = r"E:\TSG\final-project-training\docs\论文图\classd"

NEW_SECTIONS = [
    ("3.3.3 岗位数据业务类图", "岗位数据由采集端推送或管理端导入，入库前经签名校验、字段清洗与去重，"
     "检索与治理共用同一套持久化模型。控制层只做参数与权限校验，业务编排在服务层，"
     "SQL 全部落在 Mapper 接口，实体与数据表一一对应，如图 3.18 所示。",
     "fig3_18_job_domain.png", "图 3.18 岗位数据业务类图"),
    ("3.3.4 AI 投递与回执业务类图", "新建投递时先把本轮简历快照与检索条件写入缓存，再按平台调用采集端；"
     "候选评分复用求职队列的打分组件，确认清单与回执结果分别由队列服务与投递服务落库，"
     "采集端客户端只负责 HTTP 协议，如图 3.19 所示。",
     "fig3_19_apply_domain.png", "图 3.19 AI 投递与回执业务类图"),
    ("3.3.5 管理后台与审计业务类图", "后台控制器聚合岗位、用户与采集数据，发布管理用独立服务维护升级清单；"
     "所有写操作经审计切面记录到审计表，查询侧由审计 Mapper 统一读取，如图 3.20 所示。",
     "fig3_20_admin_domain.png", "图 3.20 管理后台与审计业务类图"),
    ("3.3.6 公共组件与网关类图", "统一返回与全局异常处理保证接口出参一致，JWT 与管理员过滤器在网关之后统一鉴权，"
     "审计切面与 Mapper 供各服务复用；网关只做路由与来源校验，如图 3.21 所示。",
     "fig3_21_common_gateway.png", "图 3.21 公共组件与网关类图"),
]

FIG_RE = re.compile(r'图\s*3\.(\d{1,2})(?!\d)')


def renumber(doc):
    """原 3.18→3.22、3.19–3.31→+4；单遍回调，避免二次映射。"""
    def new_num(n):
        return 22 if n == 18 else (n + 4 if 19 <= n <= 31 else None)

    def repl(m):
        nn = new_num(int(m.group(1)))
        return '图 3.%d' % nn if nn is not None else m.group(0)

    count = 0
    for p in doc.paragraphs:
        text = p.text
        if '图' not in text:
            continue
        new = FIG_RE.sub(repl, text)
        if new == text:
            continue
        runs = p.runs
        if not runs:
            continue
        runs[0].text = new
        for r in runs[1:]:
            r.text = ''
        count += 1
    print("  重编号：段落数", count)


def insert_sections(doc):
    ps = doc.paragraphs
    anchor = None
    for p in ps:
        if p.style.name == '毕设三级标题' and p.text.strip().startswith('3.3.3 全系统后端代码包图'):
            anchor = p
            break
    if anchor is None:
        raise RuntimeError('找不到「3.3.3 全系统后端代码包图」标题')
    anchor.text = '3.3.7 全系统后端代码包图'
    print("  包图小节改为 3.3.7")

    parent = anchor._p.getparent()
    for title, intro, img, cap in NEW_SECTIONS:
        h = doc.add_paragraph(style='毕设三级标题')
        h.add_run(title)
        b = doc.add_paragraph(style='毕设正文')
        b.add_run(intro)
        pic = doc.add_paragraph()
        pic.alignment = WD_ALIGN_PARAGRAPH.CENTER
        run = pic.add_run()
        run.add_picture(os.path.join(IMG, img), width=Cm(15.5))
        pf = pic.paragraph_format
        pf.line_spacing = 1.0
        pf.space_before = Pt(3)
        pf.space_after = Pt(3)
        pf.first_line_indent = Cm(0)
        c = doc.add_paragraph(style='毕设图表名称')
        c.add_run(cap)
        for el in (h._p, b._p, pic._p, c._p):
            parent.insert(list(parent).index(anchor._p), el)
        print("  插入", title, "→", cap)


if __name__ == "__main__":
    d = docx.Document(DOC)
    renumber(d)
    insert_sections(d)
    d.save(DOC)
    print("  已保存:", DOC)
