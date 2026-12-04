# -*- coding: utf-8 -*-
"""T249：用代码生成的 8 张类图，原位替换论文 3.14–3.21 的图片（图号/题注不动）。"""
import os
import re

import docx
from docx.shared import Cm, Emu

DOC = r"C:\Users\86135\Desktop\基于微服务架构的智能求职辅助系统的设计与实现（龙威屹-245102030724）\02毕业设计成果文档\基于微服务架构的智能求职辅助系统的设计与实现成果（245102030724龙威屹）.docx"
IMG = r"E:\TSG\final-project-training\docs\论文图\classd"

MAP = {
    14: "fig3_14_user.png",
    15: "fig3_15_resume.png",
    16: "fig3_16_match.png",
    17: "fig3_17_ingest.png",
    18: "fig3_18_job.png",
    19: "fig3_19_apply.png",
    20: "fig3_20_admin.png",
    21: "fig3_21_common_gateway.png",
}

W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
WP_NS = "http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"

CAP = re.compile(r"^图\s*3\.(\d+)\s")

d = docx.Document(DOC)
paras = d.paragraphs
done = 0
for idx, p in enumerate(paras):
    m = CAP.match(p.text.strip())
    if not m:
        continue
    n = int(m.group(1))
    if n not in MAP:
        continue
    # 找到题注前面的图片段（通常紧邻上一个段）
    pic = None
    for back in range(1, 4):
        if idx - back < 0:
            break
        cand = paras[idx - back]
        if cand._p.findall(".//" + "{%s}drawing" % W_NS):
            pic = cand
            break
    if pic is None:
        print("  !! 图 3.%d 找不到图片段" % n)
        continue

    ishapes = pic._p.findall(".//" + "{%s}inline" % WP_NS)
    blip = pic._p.find(".//" + "{%s}blip" % A_NS)
    if blip is None:
        print("  !! 图 3.%d 无 blip" % n)
        continue
    rid = blip.get("{http://schemas.openxmlformats.org/officeDocument/2006/relationships}embed")
    blob = open(os.path.join(IMG, MAP[n]), "rb").read()

    # 用新图替换 related part 的 blob
    part = d.part.related_parts[rid]
    part._blob = blob

    # 尺寸：宽 15.5cm，高度按原图比例
    from PIL import Image
    with Image.open(os.path.join(IMG, MAP[n])) as im:
        w, h = im.size
    width = Cm(15.5)
    height = int(width * h / w)
    for inline in ishapes:
        inline.set("distT", "0")
        inline.set("distB", "0")
    for ext in pic._p.findall(".//" + "{%s}extent" % WP_NS):
        ext.set("cx", str(int(width)))
        ext.set("cy", str(int(height)))
    for ext in pic._p.findall(".//" + "{%s}ext" % A_NS):
        ext.set("cx", str(int(width)))
        ext.set("cy", str(int(height)))
    done += 1
    print("  替换图 3.%d ← %s (%dx%d)" % (n, MAP[n], w, h))

d.save(DOC)
print("  完成，替换", done, "张")
