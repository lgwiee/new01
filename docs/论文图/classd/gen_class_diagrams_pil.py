# -*- coding: utf-8 -*-
"""T247 类图（自绘，4 列分层）—— 4 张业务域类图，字号按 15.5cm 打印宽度放大。

成员（字段/方法）从真实 Java 源码抽取（缩进 <=4 视为类体成员）。
"""
import math
import os
import re

from PIL import Image, ImageDraw, ImageFont

ROOT = r"E:\TSG\final-project-training\afterEnd"
OUT = r"E:\TSG\final-project-training\docs\论文图\classd"
os.makedirs(OUT, exist_ok=True)

W, SS = 1600, 2
INK, DIM, LINE = (43, 52, 64), (94, 104, 117), (154, 167, 184)
FILL, HEAD, ARROW = (247, 249, 252), (226, 232, 240), (85, 103, 122)
F = r"C:\Windows\Fonts\msyh.ttc"
FB = r"C:\Windows\Fonts\msyhbd.ttc"


def font(px, bold=False):
    return ImageFont.truetype(FB if bold else F, int(px * SS))


MODULES = {
    "user-service": os.path.join(ROOT, "user-service", "src", "main", "java"),
    "resume-service": os.path.join(ROOT, "resume-service", "src", "main", "java"),
    "job-service": os.path.join(ROOT, "job-service", "src", "main", "java"),
    "match-service": os.path.join(ROOT, "match-service", "src", "main", "java"),
    "admin-service": os.path.join(ROOT, "admin-service", "src", "main", "java"),
    "common": os.path.join(ROOT, "common", "src", "main", "java"),
    "gateway": os.path.join(ROOT, "gateway", "src", "main", "java"),
}

DIAGRAMS = {
    "fig3_14_user": {
        "title": "用户注册与登录业务类图",
        "columns": {
            "控制器层": [("user-service", "UserController")],
            "服务接口与实现": [("user-service", "UserService"), ("user-service", "UserServiceImpl")],
            "数据访问层": [("user-service", "UserMapper")],
            "实体与公共组件": [("user-service", "User"), ("common", "JwtUtils"),
                        ("common", "LoginRequiredAuthFilter"), ("common", "PasswordUtils")],
        },
    },
    "fig3_15_resume": {
        "title": "简历上传与解析业务类图",
        "columns": {
            "控制器层": [("resume-service", "ResumeController")],
            "服务接口与实现": [("resume-service", "ResumeService"), ("resume-service", "ResumeServiceImpl")],
            "异步解析服务": [("resume-service", "ResumeParseService"), ("resume-service", "ResumeParseServiceImpl")],
            "数据访问与实体": [("resume-service", "ResumeMapper"), ("resume-service", "Resume")],
        },
    },
    "fig3_16_match": {
        "title": "智能匹配业务类图",
        "columns": {
            "控制器层": [("match-service", "MatchController")],
            "服务接口与实现": [("match-service", "MatchService"), ("match-service", "MatchServiceImpl")],
            "打分与缓存": [("match-service", "MatchScoringEngine"), ("match-service", "SkillRelationGraph"),
                      ("match-service", "ScoringDataLoader"), ("match-service", "RecommendCacheService")],
            "数据访问与实体": [("match-service", "MatchRecordMapper"), ("match-service", "MatchRecord")],
        },
    },
    "fig3_17_ingest": {
        "title": "多平台检索与自动入库业务类图",
        "columns": {
            "控制器层": [("match-service", "ApplyBatchController")],
            "检索与匹配": [("match-service", "ApplyBatchService"), ("match-service", "ApplyKeywordMatcher")],
            "采集端客户端": [("match-service", "SearchJobIngestClient")],
            "入库与数据访问": [("job-service", "JobIngestService"), ("job-service", "JobIngestServiceImpl"),
                        ("match-service", "ApplyQueueMapper")],
        },
    },
    "fig3_18_job": {
        "title": "岗位数据业务类图",
        "columns": {
            "控制器层": [("job-service", "JobController"), ("job-service", "SearchJobIngestController"),
                     ("job-service", "CrawlBudgetController"), ("job-service", "JobJdBackfillController")],
            "服务接口与实现": [("job-service", "JobService"), ("job-service", "JobServiceImpl"),
                       ("job-service", "JobIngestService"), ("job-service", "JobIngestServiceImpl")],
            "数据访问层": [("job-service", "JobMapper"), ("job-service", "JobSkillMapper"),
                     ("job-service", "SkillTagMapper"), ("job-service", "SpiderLogMapper")],
            "实体层": [("job-service", "Job"), ("job-service", "JobSkill"),
                    ("job-service", "SkillTag"), ("job-service", "SpiderLog")],
        },
    },
    "fig3_19_apply": {
        "title": "AI 投递与回执业务类图",
        "columns": {
            "控制器层": [("match-service", "ApplyBatchController"), ("match-service", "ApplyQueueController"),
                     ("match-service", "ApplicationController")],
            "服务接口与实现": [("match-service", "ApplyBatchService"), ("match-service", "ApplyQueueServiceImpl"),
                       ("match-service", "ApplicationServiceImpl"), ("match-service", "AiApplicationLandingService")],
            "协作与数据访问": [("match-service", "ApplyQueueScorer"), ("match-service", "CollectorApplyClient"),
                        ("match-service", "ApplyQueueMapper"), ("match-service", "ApplicationMapper")],
            "实体层": [("match-service", "ApplyQueue"), ("match-service", "Application"),
                    ("match-service", "MatchRecord")],
        },
    },
    "fig3_20_admin": {
        "title": "管理后台与审计业务类图",
        "columns": {
            "控制器层": [("admin-service", "AdminController"), ("admin-service", "AdminAuditLogController"),
                     ("admin-service", "ReleaseController"), ("admin-service", "ApplicationFunnelController")],
            "服务层": [("admin-service", "ReleaseService"), ("admin-service", "ApplicationFunnelService"),
                    ("admin-service", "CrawlTaskServiceImpl")],
            "数据访问层": [("admin-service", "CrawlTaskMapper"), ("common", "AdminAuditMapper"),
                     ("admin-service", "ApplicationStatMapper"), ("admin-service", "TitleFlagLogMapper")],
            "实体层": [("admin-service", "CrawlTask"), ("common", "AdminAuditLog"),
                    ("admin-service", "TitleFlagLog")],
        },
    },
    "fig3_21_common_gateway": {
        "title": "公共组件与网关类图",
        "columns": {
            "统一返回与异常": [("common", "Result"), ("common", "ResultCode"),
                        ("common", "BusinessException"), ("common", "GlobalExceptionHandler")],
            "鉴权与审计": [("common", "JwtUtils"), ("common", "LoginRequiredAuthFilter"),
                      ("common", "AdminOnlyAuthFilter"), ("common", "AdminAuditAspect")],
            "审计持久化": [("common", "AdminAuditMapper"), ("common", "AdminAuditLog")],
            "网关": [("gateway", "RouteConfig"), ("gateway", "MalformedOriginFilter"),
                   ("gateway", "CorsConfig")],
        },
    },
}

CLASS_RE = re.compile(r'\b(?:public\s+)?(?:abstract\s+|final\s+)?(class|interface|enum)\s+(\w+)')
EXT_RE = re.compile(r'\b(?:class|interface)\s+\w+(?:<[^>]*>)?\s+extends\s+([\w.]+)')
IMP_RE = re.compile(r'\bimplements\s+([\w.,\s<>]+)')
FIELD_RE = re.compile(r'^\s*(?:private|protected|public)?\s*(?:static\s+)?(?:final\s+)?([A-Za-z_$][\w$<>, ?\[\].]*)\s+(\w+)\s*(?:=[^;]*)?;')
METHOD_RE = re.compile(r'^\s*(?:@\w+\s*)*(?:public|protected)\s+(?:static\s+)?(?:final\s+)?([A-Za-z_$][\w$<>, ?\[\].]*)\s+(\w+)\s*\(([^)]*)\)')


def find_class(module, simple):
    for dirpath, _, files in os.walk(MODULES[module]):
        if simple + ".java" in files:
            return os.path.join(dirpath, simple + ".java")
    return None


def parse(path):
    text = open(path, encoding="utf-8", errors="ignore").read()
    m = CLASS_RE.search(text)
    kind = m.group(1) if m else "class"
    name = m.group(2) if m else os.path.splitext(os.path.basename(path))[0]
    ext, impl = EXT_RE.search(text), IMP_RE.search(text)
    fields, methods = [], []
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith(("//", "*", "@", "import", "package")):
            continue
        ind = len(line) - len(line.lstrip())
        fm = FIELD_RE.match(line)
        if fm and ind <= 4 and len(fields) < 3:
            t, n = fm.group(1).strip(), fm.group(2)
            if t not in ("return", "new", "throw"):
                fields.append((n, t if len(t) <= 22 else t[:19] + "..."))
        mm = METHOD_RE.match(line)
        ps = ""
        mname = None
        if mm and ind <= 4 and mm.group(2) not in ("if", "for", "while", "switch", "catch"):
            ps = mm.group(3).strip()
            mname = mm.group(2)
        elif kind == "interface":
            im = re.match(r'^\s*([A-Za-z_$][\w$<>, ?\[\].]*)\s+(\w+)\s*\(([^)]*)\)\s*;', line)
            if im and ind <= 4:
                ps, mname = im.group(3).strip(), im.group(2)
        if mname and len(methods) < 4:
            ps = "" if not ps else (ps.split(",")[0].strip().split()[-1] + ("…" if "," in ps else ""))
            methods.append((mname, ps))
    parents = []
    if ext:
        parents.append(ext.group(1).split(".")[-1])
    if impl:
        for part in impl.group(1).split(","):
            part = part.strip().split("<")[0].split(".")[-1]
            if re.match(r"^\w+$", part or ""):
                parents.append(part)
    return kind, name, fields, methods, parents


def arrow(d, x1, y1, x2, y2):
    d.line([x1 * SS, y1 * SS, x2 * SS, y2 * SS], fill=ARROW, width=2 * SS)
    ang = math.atan2(y2 - y1, x2 - x1)
    for sgn in (1, -1):
        d.line([x2 * SS, y2 * SS,
                (x2 - 10 * math.cos(ang - sgn * 0.45)) * SS,
                (y2 - 10 * math.sin(ang - sgn * 0.45)) * SS], fill=ARROW, width=2 * SS)


def elbow(d, x1, y1, x2, y2, mid=None):
    """右出 → 竖直 → 右进 的正交折线 + 箭头。"""
    if x2 <= x1 + 8:
        return
    mx = mid if mid is not None else (x1 + x2) / 2
    d.line([x1 * SS, y1 * SS, mx * SS, y1 * SS], fill=ARROW, width=2 * SS)
    d.line([mx * SS, y1 * SS, mx * SS, y2 * SS], fill=ARROW, width=2 * SS)
    d.line([mx * SS, y2 * SS, x2 * SS, y2 * SS], fill=ARROW, width=2 * SS)
    ang = math.atan2(0, 1)
    for sgn in (1, -1):
        d.line([x2 * SS, y2 * SS,
                (x2 - 10 * math.cos(ang - sgn * 0.45)) * SS,
                (y2 - 10 * math.sin(ang - sgn * 0.45)) * SS], fill=ARROW, width=2 * SS)


def render(key, spec):
    data, cols = {}, []
    for cname, items in spec["columns"].items():
        names = []
        for module, simple in items:
            p = find_class(module, simple)
            if not p:
                print("  !! 缺类", module, simple)
                continue
            info = parse(p)
            data[info[1]] = info
            names.append(info[1])
        cols.append((cname, names))

    col_w, pad, gx, gy = 378, 18, 8, 10
    title_h, head_h = 56, 38
    def box_h(nf, nm):
        return 42 + 22 * (nf + nm) + 12

    heights = []
    for _, names in cols:
        h = 0
        for n in names:
            _, _, f, m, _ = data[n]
            h += box_h(len(f), len(m)) + gy
        heights.append(h)
    body_h = max(heights)
    H = title_h + 2 + head_h + 12 + body_h + 40
    img = Image.new("RGB", (W * SS, H * SS), "white")
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([12 * SS, 10 * SS, (W - 12) * SS, (H - 12) * SS], radius=10 * SS, outline=LINE, width=2 * SS)
    d.text((30 * SS, 20 * SS), spec["title"], font=font(24, True), fill=INK)

    xs, x = [], pad
    for cname, names in cols:
        xs.append(x)
        d.rounded_rectangle([x * SS, (title_h + 2) * SS, (x + col_w) * SS, (H - 12) * SS],
                            radius=8 * SS, outline=LINE, width=1 * SS, fill=(252, 253, 255))
        d.rectangle([x * SS, (title_h + 2) * SS, (x + col_w) * SS, (title_h + 2 + head_h) * SS], fill=HEAD, outline=LINE)
        d.text(((x + col_w / 2) * SS, (title_h + 2 + head_h / 2) * SS), cname, font=font(18, True), fill=INK, anchor="mm")
        x += col_w + gx

    boxes, colidx = {}, {}
    for ci, (cname, names) in enumerate(cols):
        y = title_h + 2 + head_h + 12
        for n in names:
            kind, name, f, m, parents = data[n]
            bh = box_h(len(f), len(m))
            bx = xs[ci]
            d.rounded_rectangle([(bx + 8) * SS, y * SS, (bx + col_w - 8) * SS, (y + bh) * SS],
                                radius=7 * SS, fill=FILL, outline=LINE, width=2 * SS)
            d.rectangle([(bx + 8) * SS, y * SS, (bx + col_w - 8) * SS, (y + 34) * SS], fill=HEAD, outline=LINE)
            label = ("«接口»" if kind == "interface" else "") + name
            d.text(((bx + col_w / 2) * SS, (y + 17) * SS), label, font=font(17, True), fill=INK, anchor="mm")
            ty = y + 44
            for fn, ft in f:
                d.text(((bx + 18) * SS, ty * SS), "- %s : %s" % (fn, ft), font=font(15), fill=DIM)
                ty += 21
            for mn, mp in m:
                d.text(((bx + 18) * SS, ty * SS), "+ %s(%s)" % (mn, mp), font=font(15), fill=INK)
                ty += 21
            boxes[name] = (bx + 8, y, bx + col_w - 8, y + bh)
            colidx[name] = ci
            y += bh + gy

    for name, (kind, _, f, m, parents) in data.items():
        x1, y1, x2, y2 = boxes[name]
        for parent in parents:
            if parent in boxes:
                px1, py1, px2, py2 = boxes[parent]
                if colidx[parent] == colidx[name]:
                    d.line([((x1 + x2) / 2) * SS, y1 * SS, ((px1 + px2) / 2) * SS, py2 * SS], fill=ARROW, width=2 * SS)
                else:
                    arrow(d, x1, (y1 + y2) / 2, px2, (py1 + py2) / 2)

    # 字段依赖：右侧列为目标（Controller→Service、Impl→Mapper 等）
    for name, (kind, _, f, m, parents) in data.items():
        x1, y1, x2, y2 = boxes[name]
        for fn, ft in f:
            base = re.split(r"[<\[ ]", ft)[0]
            if base in boxes and base != name and colidx[base] > colidx[name]:
                px1, py1, px2, py2 = boxes[base]
                arrow(d, x2, (y1 + y2) / 2, px1, (py1 + py2) / 2)
    # Mapper → 实体：按命名配对（JobMapper→Job、ApplyQueueMapper→ApplyQueue）
    for name in list(boxes):
        if name.endswith("Mapper") and name != "Mapper":
            ent = name[:-6]
            if ent in boxes:
                x1, y1, x2, y2 = boxes[name]
                px1, py1, px2, py2 = boxes[ent]
                if colidx[ent] > colidx[name]:
                    arrow(d, x2, (y1 + y2) / 2, px1, (py1 + py2) / 2)

    out = os.path.join(OUT, key + ".png")
    img.resize((W, H), Image.LANCZOS).save(out, "PNG")
    print("  %-24s %dx%d 比例 %.2f" % (key, W, H, W / H))


if __name__ == "__main__":
    for k, v in DIAGRAMS.items():
        render(k, v)
