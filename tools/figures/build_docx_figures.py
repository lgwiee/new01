# -*- coding: utf-8 -*-
"""T177 把重画/新增的图写回 毕设成果-全文.docx（可复现）。

硬约束（对齐工单）
------------------
1. 旧图不覆盖：原 word/media/image*.png 一个字节都不动，全部先复制到
   <docx 同级>/.bak-t177/media-orig/；新图由 python-docx 追加为 image19.png 起的
   新部件，只增不改。
2. 图片不超版心（16.00cm）、不拉伸：宽度取 manifest 实测值，高度由图片自身像素
   比例推出，写入前断言与 manifest 偏差 < 0.03cm。
3. 图号连续、题注统一：全部图题注统一到样式 36「毕设图表名称」，
   「图 3.3」的多余空格一并清掉。
4. 顺带修掉三处结构缺陷：
   * 图2.4 段落里压着两张图（image5 + 旧版 image6 残骸），只留一张；
   * 图2.2/2.3 两张图原本都锚在题注下方的空段里，各自回到自己的容器段；
   * 图3.5 的图原本锚在「3.3.3 全系统后端代码包图」标题段里（题注在前、图在后），
     改为图在前、题注在后。
   全部图片由“浮动锚点（posOffset）”改为“内联”，从此按流排版，不会再叠图。
5. 除图片外只做：新增 3.4.4 / 3.4.5 两个小节（图3.10、图3.11）、把「共计 8 个
   核心用例」改成与 5 张顺序图一致的说法。不动封面/真实性承诺/致谢/参考文献。

用法：python build_docx_figures.py [--dry]
"""
import copy
import json
import os
import re
import sys
import zipfile

from PIL import Image
from docx import Document
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm

DOCX = r"C:\Users\86135\WorkBuddy\20260511151153\毕设成果文档\毕设成果-全文.docx"
BAK_DIR = r"C:\Users\86135\WorkBuddy\20260511151153\毕设成果文档\.bak-t177"
OUT = r"E:\TSG\final-project-training\tools\figures\out"
SHOTS = os.path.join(OUT, "shots_ready")
OUT_PATH = None   # 由 --out 覆盖；None 表示就地保存

XML_SPACE = "{http://www.w3.org/XML/1998/namespace}space"

# ---------------------------------------------------------------- 图清单
# (题注文本, 图片路径, 期望宽 cm, 期望高 cm)
FIGS = [
    ("图2.1 系统核心业务流程图", os.path.join(OUT, "fig2_1_flow.png"), 16.00, 10.05),
    ("图2.2 求职者用例图", os.path.join(OUT, "fig2_2_usecase_seeker.png"), 15.00, 9.55),
    ("图2.3 管理员用例图", os.path.join(OUT, "fig2_3_usecase_admin.png"), 15.00, 8.80),
    ("图2.4 系统总体架构图", os.path.join(OUT, "fig2_4_architecture.png"), 16.00, 9.00),
    ("图3.1 数据库模型图", os.path.join(OUT, "fig3_1_dbmodel.png"), 16.00, 11.85),
    ("图3.2 前台用户登录页面", os.path.join(SHOTS, "shot_login.png"), 15.00, 9.10),
    ("图3.3 前台用户注册页面", os.path.join(SHOTS, "shot_register.png"), 15.00, 9.14),
    ("图3.4 简历上传与解析业务类图", os.path.join(OUT, "fig3_4_class_resume.png"), 16.00, 10.35),
    ("图3.5 智能匹配业务类图", os.path.join(OUT, "fig3_5_class_match.png"), 16.00, 10.10),
    ("图3.6 全系统后端代码包图", os.path.join(OUT, "fig3_6_package.png"), 16.00, 8.60),
    ("图3.7 简历上传与 AI 解析顺序图", os.path.join(OUT, "fig3_7_seq_parse.png"), 16.00, 17.89),
    ("图3.8 智能匹配推荐顺序图", os.path.join(OUT, "fig3_8_seq_match.png"), 16.00, 15.51),
    ("图3.9 岗位搜索与检索顺序图", os.path.join(OUT, "fig3_9_seq_search.png"), 16.00, 13.45),
    ("图5.1 用户登录页", os.path.join(SHOTS, "shot_login.png"), 15.00, 9.10),
    ("图5.2 用户登录错误提示页面", os.path.join(SHOTS, "shot_login_error.png"), 15.00, 9.14),
    ("图5.3 登录成功后系统首页", os.path.join(SHOTS, "shot_home.png"), 15.00, 9.14),
]

NEW_FIGS = [
    ("图3.10 采集任务与额度预占顺序图", os.path.join(OUT, "fig3_10_seq_budget.png"), 16.00, 21.07),
    ("图3.11 找回密码与验证码校验顺序图", os.path.join(OUT, "fig3_11_seq_reset.png"), 16.00, 23.05),
]

STYLE_CAPTION = "36"     # 毕设图表名称
STYLE_BODY = "35"        # 毕设正文
STYLE_H3 = "42"          # 毕设三级标题

NEW_SEC_1 = "3.4.4 采集任务与额度预占顺序图"
NEW_TXT_1 = (
    "采集任务由管理端发起、由 job-service 编排、由采集端执行。一次任务要同时写两张账："
    "crawl_daily_budget 记录当日各平台已用额度，crawl_page_reservation 记录每一笔预占单作为审计证据。"
    "为避免并发任务把额度透支，job-service 在派发前先预占，任务结束后按实际用量结算，未用完的部分退回。"
    "整个过程如图 3.10 所示。"
)
NEW_SEC_2 = "3.4.5 找回密码与验证码校验顺序图"
NEW_TXT_2 = (
    "找回密码采用邮箱验证码通道。user-service 生成 6 位数字验证码后，只把验证码与邮箱拼接后的 "
    "SHA-256 摘要写入 Redis 并设置有效期，明文由邮件送达，因此即便直接读取 Redis 也无法还原验证码；"
    "校验通过后签发一次性票据用于重置密码，票据在读取时即被删除，保证只能使用一次。"
    "整个过程如图 3.11 所示。"
)

OLD_CASE_TEXT = ("本系统涉及的业务共计 8 个核心用例，每个业务版块的各功能均由不同的类动态协作完成，"
                 "以下就各功能的顺序图设计如下。")
NEW_CASE_TEXT = ("本系统涉及的业务可归并为若干典型场景，每个业务版块的各功能均由不同的类动态协作完成，"
                 "以下就其中 5 个核心场景的顺序图设计如下。")


# ---------------------------------------------------------------- 工具
def norm(t):
    return re.sub(r"\s+", "", t or "")


def p_text(el):
    return "".join(t.text or "" for t in el.iter(qn("w:t")))


def is_p(el):
    return el.tag == qn("w:p")


def has_drawing(el):
    return el.find(".//" + qn("w:drawing")) is not None


PPR_ORDER = [
    "w:pStyle", "w:keepNext", "w:keepLines", "w:pageBreakBefore", "w:framePr",
    "w:widowControl", "w:numPr", "w:suppressLineNumbers", "w:pBdr", "w:shd",
    "w:tabs", "w:suppressAutoHyphens", "w:kinsoku", "w:wordWrap",
    "w:overflowPunct", "w:topLinePunct", "w:autoSpaceDE", "w:autoSpaceDN",
    "w:bidi", "w:adjustRightInd", "w:snapToGrid", "w:spacing", "w:ind",
    "w:contextualSpacing", "w:mirrorIndents", "w:suppressOverlap", "w:jc",
    "w:textDirection", "w:textAlignment", "w:textboxTightWrap", "w:outlineLvl",
    "w:divId", "w:cnfStyle", "w:rPr", "w:sectPr", "w:pPrChange",
]


def insert_ordered(pPr, el):
    """按 CT_PPr 的 schema 顺序插入子元素。"""
    tag = el.tag.split("}")[-1]
    want = PPR_ORDER.index("w:" + tag)
    for i, ch in enumerate(pPr):
        cur = "w:" + ch.tag.split("}")[-1]
        if cur in PPR_ORDER and PPR_ORDER.index(cur) > want:
            pPr.insert(i, el)
            return
    pPr.append(el)


def zero_indent(p):
    """题注去掉样式自带的首行缩进（420 twip），让居中真正居中。"""
    pPr = p.find(qn("w:pPr"))
    if pPr is None:
        pPr = OxmlElement("w:pPr")
        p.insert(0, pPr)
    e = pPr.find(qn("w:ind"))
    if e is not None:
        pPr.remove(e)
    ind = OxmlElement("w:ind")
    ind.set(qn("w:firstLine"), "0")
    ind.set(qn("w:firstLineChars"), "0")
    insert_ordered(pPr, ind)


def set_style(p, sid):
    pPr = p.find(qn("w:pPr"))
    if pPr is None:
        pPr = OxmlElement("w:pPr")
        p.insert(0, pPr)
    ps = pPr.find(qn("w:pStyle"))
    if ps is None:
        ps = OxmlElement("w:pStyle")
        pPr.insert(0, ps)
    ps.set(qn("w:val"), sid)


def fmt_img_para(p):
    """图片容器段：居中、无首行缩进、行距自动（原来是 460 固定行距，会裁切内联图）。"""
    pPr = p.find(qn("w:pPr"))
    if pPr is None:
        pPr = OxmlElement("w:pPr")
        p.insert(0, pPr)
    rpr = pPr.find(qn("w:rPr"))
    if rpr is not None:
        pPr.remove(rpr)
    for tag in ("w:keepNext", "w:spacing", "w:ind", "w:jc"):
        e = pPr.find(qn(tag))
        if e is not None:
            pPr.remove(e)
    kn = OxmlElement("w:keepNext")   # 图和它的题注不许分页
    sp = OxmlElement("w:spacing")
    sp.set(qn("w:before"), "60")
    sp.set(qn("w:after"), "60")
    sp.set(qn("w:line"), "240")
    sp.set(qn("w:lineRule"), "auto")
    ind = OxmlElement("w:ind")
    ind.set(qn("w:firstLine"), "0")
    ind.set(qn("w:firstLineChars"), "0")
    jc = OxmlElement("w:jc")
    jc.set(qn("w:val"), "center")
    ps = pPr.find(qn("w:pStyle"))
    if ps is not None:
        ps.addnext(kn)
    else:
        pPr.insert(0, kn)
    insert_ordered(pPr, sp)
    insert_ordered(pPr, ind)
    insert_ordered(pPr, jc)
    if rpr is not None:
        pPr.append(rpr)


def clone_with_text(ref_p, text):
    """复制参考段的 pPr 与首个 run 的 rPr，只换文字。"""
    p = copy.deepcopy(ref_p)
    rpr = None
    first_run = p.find(qn("w:r"))
    if first_run is not None:
        r = first_run.find(qn("w:rPr"))
        if r is not None:
            rpr = copy.deepcopy(r)
    for c in list(p):
        if c.tag != qn("w:pPr"):
            p.remove(c)
    run = OxmlElement("w:r")
    if rpr is not None:
        run.append(rpr)
    t = OxmlElement("w:t")
    t.set(XML_SPACE, "preserve")
    t.text = text
    run.append(t)
    p.append(run)
    return p


def clone_empty(ref_p):
    p = copy.deepcopy(ref_p)
    for c in list(p):
        if c.tag != qn("w:pPr"):
            p.remove(c)
    return p


def add_picture_run(doc, container, path, width_cm):
    """把图片作为内联图塞进 container，返回 (cx, cy) EMU。"""
    tmp = doc.add_paragraph()
    run = tmp.add_run()
    run.add_picture(path, width=Cm(width_cm))
    r_el = run._r
    container.append(r_el)          # lxml 会把 r_el 从临时段落里移走
    tmp._p.getparent().remove(tmp._p)
    ext = r_el.find(".//" + qn("wp:extent"))
    return int(ext.get("cx")), int(ext.get("cy"))


def check_size(key, path, w_cm, h_cm, cx, cy):
    got_w, got_h = cx / 360000.0, cy / 360000.0
    if abs(got_w - w_cm) > 0.03 or abs(got_h - h_cm) > 0.03:
        raise SystemExit("%s 尺寸偏差 %.3f x %.3f，期望 %.2f x %.2f" % (key, got_w, got_h, w_cm, h_cm))
    pw, ph = Image.open(path).size
    return got_w, got_h, pw, ph


# ---------------------------------------------------------------- 主流程
def main(dry=False):
    doc = Document(DOCX)
    body = doc.element.body

    # 1) 备份旧 media -------------------------------------------------
    os.makedirs(os.path.join(BAK_DIR, "media-orig"), exist_ok=True)
    z = zipfile.ZipFile(DOCX)
    media = [n for n in z.namelist() if n.startswith("word/media/")]
    for n in media:
        with open(os.path.join(BAK_DIR, "media-orig", os.path.basename(n)), "wb") as f:
            f.write(z.read(n))
    z.close()
    print("[1] media 备份 -> .bak-t177/media-orig/  (%d 个文件)" % len(media))

    # 2) 定位题注与图片容器 -------------------------------------------
    caps, order = {}, []
    for el in list(body):
        if not is_p(el):
            continue
        t = norm(p_text(el))
        for key, _p, _w, _h in FIGS:
            k = norm(key)
            if t.startswith(k) and not (len(t) > len(k) and t[len(k)].isdigit()):
                caps[key] = el
                order.append(key)
                break
    missing = [k for k, _p, _w, _h in FIGS if k not in caps]
    if missing:
        raise SystemExit("找不到题注：%s" % missing)

    containers = {}
    for key in order:
        prev = caps[key].getprevious()
        while prev is not None and not is_p(prev):
            prev = prev.getprevious()
        if prev is None:
            raise SystemExit("题注 %s 前面没有段落" % key)
        containers[key] = prev
    assert len(containers) == len(FIGS), (len(containers), len(FIGS))
    print("[2] 题注 %d 条、容器 %d 个" % (len(caps), len(containers)))

    # 3) 造样板（新增图要用） ----------------------------------------
    ref_empty = clone_empty(containers["图3.1 数据库模型图"])
    ref_caption = copy.deepcopy(caps["图3.1 数据库模型图"])
    ref_h3 = ref_body = None
    for el in body:
        if not is_p(el):
            continue
        t = p_text(el).strip()
        if t == "3.4.3 岗位搜索与检索顺序图":
            ref_h3 = el
        elif ref_body is None and t.startswith("求职者在职位搜索页输入条件"):
            ref_body = el
    if ref_h3 is None or ref_body is None:
        raise SystemExit("找不到 3.4.3 标题或顺序图引言段样板")

    # 4) 清掉所有旧 drawing ------------------------------------------
    all_draw = [el for el in body if is_p(el) and has_drawing(el)]
    n_dg = 0
    for p in all_draw:
        for dg in p.findall(".//" + qn("w:drawing")):
            run = dg.getparent()
            run.remove(dg)
            n_dg += 1
            if run.tag == qn("w:r") and run.find(qn("w:t")) is None \
                    and run.find(qn("w:drawing")) is None and run.find(qn("w:pict")) is None:
                run.getparent().remove(run)
    print("[4] 移除旧 drawing %d 个（涉及 %d 段）" % (n_dg, len(all_draw)))

    keep = set(containers.values())
    for p in all_draw:
        if p in keep:
            continue
        if norm(p_text(p)) == "" and p.getparent() is not None:
            p.getparent().remove(p)
            print("    删除错位空壳段（原含 %d 张图）" % len(p.findall(".//" + qn("w:drawing"))))

    # 5) 逐图写入 ----------------------------------------------------
    report = []
    for key, path, w_cm, h_cm in FIGS:
        assert w_cm <= 16.0001, "%s 宽 %.2f 超版心" % (key, w_cm)
        if not os.path.exists(path):
            raise SystemExit("缺图：%s" % path)
        box = containers[key]
        fmt_img_para(box)
        cx, cy = add_picture_run(doc, box, path, w_cm)
        gw, gh, pw, ph = check_size(key, path, w_cm, h_cm, cx, cy)
        report.append((key, os.path.basename(path), pw, ph, gw, gh))
        print("[5] %-34s %-28s %6.2f x %5.2f cm  (%dx%d)" % (key, os.path.basename(path), gw, gh, pw, ph))

    # 6) 题注统一样式 + 清掉「图 3.3」多余空格 -------------------------
    for key, el in caps.items():
        set_style(el, STYLE_CAPTION)
        zero_indent(el)
        for t in el.iter(qn("w:t")):
            if t.text:
                t.text = re.sub(r"图\s*(\d+\.\d+)", r"图\1", t.text)
    print("[6] 题注统一为样式 36 + 首行缩进归零，共 %d 条" % len(caps))

    # 7) 正文口径：8 个核心用例 -> 5 个核心场景 -----------------------
    hit = 0
    for el in body:
        if not is_p(el):
            continue
        if norm(p_text(el)) != norm(OLD_CASE_TEXT):
            continue
        runs = el.findall(qn("w:r"))
        for r in runs[1:]:
            el.remove(r)
        ts = runs[0].findall(qn("w:t"))
        for t in ts[1:]:
            runs[0].remove(t)
        if not ts:
            tn = OxmlElement("w:t")
            tn.set(XML_SPACE, "preserve")
            runs[0].append(tn)
            ts = [tn]
        ts[0].text = NEW_CASE_TEXT
        ts[0].set(XML_SPACE, "preserve")
        hit += 1
    print("[7] 「8 个核心用例」改写：%d 处" % hit)

    # 8) 新增 3.4.4 / 3.4.5 ------------------------------------------
    anchor = None
    for el in body:
        if is_p(el) and norm(p_text(el)) == norm("3.5 API接口设计"):
            anchor = el
            break
    if anchor is None:
        raise SystemExit("找不到 3.5 API接口设计 标题段")

    for sec, txt, (key, path, w_cm, h_cm) in ((NEW_SEC_1, NEW_TXT_1, NEW_FIGS[0]),
                                              (NEW_SEC_2, NEW_TXT_2, NEW_FIGS[1])):
        assert w_cm <= 16.0001
        h = clone_with_text(ref_h3, sec)
        intro = clone_with_text(ref_body, txt)
        imgp = clone_empty(ref_empty)
        fmt_img_para(imgp)
        cap = clone_with_text(ref_caption, key)
        set_style(cap, STYLE_CAPTION)
        zero_indent(cap)
        for el in (h, intro, imgp, cap):
            anchor.addprevious(el)
        cx, cy = add_picture_run(doc, imgp, path, w_cm)
        gw, gh, pw, ph = check_size(key, path, w_cm, h_cm, cx, cy)
        report.append((key, os.path.basename(path), pw, ph, gw, gh))
        print("[8] 新增 %-32s %-26s %6.2f x %5.2f cm  (%dx%d)" % (key, os.path.basename(path), gw, gh, pw, ph))

    if dry:
        print("\n--dry：不落盘")
        return report

    dst = OUT_PATH or DOCX
    doc.save(dst)
    with open(os.path.join(BAK_DIR, "figure_report.json"), "w", encoding="utf-8") as f:
        json.dump([{"fig": a, "file": b, "px": [c, d], "cm": [e, g]}
                   for a, b, c, d, e, g in report], f, ensure_ascii=False, indent=2)
    print("\n保存完成：%s" % dst)
    return report


if __name__ == "__main__":
    if "--out" in sys.argv:
        OUT_PATH = sys.argv[sys.argv.index("--out") + 1]
    main("--dry" in sys.argv)
