# -*- coding: utf-8 -*-
"""T247：从真实 Java 源码生成 6 张业务类图（PlantUML）。

每个业务域手工挑"主链类"（Controller → Service/Impl → Mapper/Client → Entity），
字段与方法由脚本从源码抽取（缩进 <=4 视为类体成员），保证图与代码一致。

输出：docs/论文图/classd/*.puml + *.png（PlantUML + Graphviz）
"""
import os
import re

ROOT = r"E:\TSG\final-project-training\afterEnd"
OUT = r"E:\TSG\final-project-training\docs\论文图\classd"
os.makedirs(OUT, exist_ok=True)

MODULE_DIRS = {
    "job-service": os.path.join(ROOT, "job-service", "src", "main", "java"),
    "match-service": os.path.join(ROOT, "match-service", "src", "main", "java"),
    "admin-service": os.path.join(ROOT, "admin-service", "src", "main", "java"),
    "common": os.path.join(ROOT, "common", "src", "main", "java"),
    "gateway": os.path.join(ROOT, "gateway", "src", "main", "java"),
}

DIAGRAMS = {
    "fig3_18_job_ingest": {
        "title": "岗位采集与入库业务类图",
        "classes": [
            ("job-service", "SearchJobIngestController", "controller"),
            ("job-service", "JobJdBackfillController", "controller"),
            ("job-service", "JobIngestServiceImpl", "service/impl"),
            ("job-service", "CrawlBudgetService", "service"),
            ("job-service", "SpiderLogMapper", "mapper"),
            ("job-service", "JobMapper", "mapper"),
            ("job-service", "Job", "entity"),
            ("job-service", "JobSkill", "entity"),
            ("job-service", "SpiderLog", "entity"),
            ("job-service", "SkillTag", "entity"),
        ],
    },
    "fig3_19_job_query": {
        "title": "岗位检索与治理业务类图",
        "classes": [
            ("job-service", "JobController", "controller"),
            ("job-service", "CrawlBudgetController", "controller"),
            ("job-service", "JobService", "service"),
            ("job-service", "JobServiceImpl", "service/impl"),
            ("job-service", "JobMapper", "mapper"),
            ("job-service", "JobSkillMapper", "mapper"),
            ("job-service", "SkillTagMapper", "mapper"),
            ("job-service", "Job", "entity"),
            ("job-service", "JobSkill", "entity"),
            ("job-service", "SkillTag", "entity"),
        ],
    },
    "fig3_20_apply_batch": {
        "title": "AI 投递检索与清单确认业务类图",
        "classes": [
            ("match-service", "ApplyBatchController", "controller"),
            ("match-service", "ApplyBatchService", "service"),
            ("match-service", "ApplyQueueMapper", "mapper"),
            ("match-service", "ApplyQueueScorer", "scoring"),
            ("match-service", "CollectorApplyClient", "client"),
            ("match-service", "ApplyQueue", "entity"),
            ("match-service", "MatchRecord", "entity"),
        ],
    },
    "fig3_21_apply_track": {
        "title": "投递跟踪与回执业务类图",
        "classes": [
            ("match-service", "ApplyQueueController", "controller"),
            ("match-service", "ApplicationController", "controller"),
            ("match-service", "ApplyQueueServiceImpl", "service/impl"),
            ("match-service", "ApplicationServiceImpl", "service/impl"),
            ("match-service", "AiApplicationLandingService", "service/impl"),
            ("match-service", "ApplicationMapper", "mapper"),
            ("match-service", "Application", "entity"),
        ],
    },
    "fig3_22_admin": {
        "title": "管理后台与审计业务类图",
        "classes": [
            ("admin-service", "AdminController", "controller"),
            ("admin-service", "AdminAuditLogController", "controller"),
            ("admin-service", "ReleaseController", "controller"),
            ("admin-service", "ApplicationFunnelController", "controller"),
            ("admin-service", "ReleaseService", "service"),
            ("admin-service", "ApplicationFunnelService", "service"),
            ("admin-service", "CrawlTaskServiceImpl", "service/impl"),
            ("common", "AdminAuditMapper", "mapper"),
            ("admin-service", "CrawlTaskMapper", "mapper"),
            ("common", "AdminAuditLog", "entity"),
            ("admin-service", "CrawlTask", "entity"),
            ("admin-service", "TitleFlagLog", "entity"),
        ],
    },
    "fig3_23_common": {
        "title": "公共组件与网关类图",
        "classes": [
            ("common", "Result", "common/result"),
            ("common", "ResultCode", "common/result"),
            ("common", "BusinessException", "common/exception"),
            ("common", "GlobalExceptionHandler", "common/exception"),
            ("common", "JwtUtils", "common/utils"),
            ("common", "LoginRequiredAuthFilter", "common/security"),
            ("common", "AdminOnlyAuthFilter", "common/security"),
            ("common", "AdminAuditAspect", "common/audit"),
            ("common", "AdminAuditMapper", "common/audit"),
            ("common", "AdminAuditLog", "common/audit"),
            ("gateway", "RouteConfig", "gateway/config"),
            ("gateway", "MalformedOriginFilter", "gateway/filter"),
        ],
    },
}

ZH = {
    "controller": "控制器层", "service": "服务接口层", "service/impl": "服务实现层",
    "mapper": "数据访问层", "entity": "实体层", "client": "采集端客户端", "scoring": "打分组件",
    "common/result": "统一返回", "common/exception": "异常处理", "common/utils": "工具类",
    "common/security": "鉴权过滤器", "common/audit": "审计组件",
    "common/idempotency": "幂等组件", "gateway/config": "网关配置", "gateway/filter": "网关过滤器",
}

CLASS_RE = re.compile(r'\b(?:public\s+)?(?:abstract\s+|final\s+)?(class|interface|enum)\s+(\w+)')
EXT_RE = re.compile(r'\b(?:class|interface)\s+\w+(?:<[^>]*>)?\s+extends\s+([\w.]+)')
IMP_RE = re.compile(r'\bimplements\s+([\w.,\s<>]+)')
FIELD_RE = re.compile(r'^\s*(?:private|protected|public)?\s*(?:static\s+)?(?:final\s+)?([A-Za-z_$][\w$<>, ?\[\].]*)\s+(\w+)\s*(?:=[^;]*)?;')
METHOD_RE = re.compile(r'^\s*(?:@\w+\s*)*(?:public|protected)\s+(?:static\s+)?(?:final\s+)?([A-Za-z_$][\w$<>, ?\[\].]*)\s+(\w+)\s*\(([^)]*)\)')


def find_class(module, simple):
    for dirpath, _, files in os.walk(MODULE_DIRS[module]):
        if simple + ".java" in files:
            return os.path.join(dirpath, simple + ".java")
    return None


def parse(path):
    text = open(path, encoding="utf-8", errors="ignore").read()
    m = CLASS_RE.search(text)
    kind = m.group(1) if m else "class"
    name = m.group(2) if m else os.path.splitext(os.path.basename(path))[0]
    ext = EXT_RE.search(text)
    impl = IMP_RE.search(text)
    fields, methods = [], []
    for line in text.splitlines():
        s = line.strip()
        if s.startswith(("//", "*", "@", "import", "package")) or not s:
            continue
        indent = len(line) - len(line.lstrip())
        fm = FIELD_RE.match(line)
        if fm and indent <= 4 and len(fields) < 4:
            t, n = fm.group(1).strip(), fm.group(2)
            if t not in ("return", "new", "throw"):
                fields.append((n, t if len(t) <= 30 else t[:27] + "..."))
        mm = METHOD_RE.match(line)
        if mm and indent <= 4 and len(methods) < 5 and mm.group(2) not in ("if", "for", "while", "switch", "catch"):
            params = mm.group(3).strip()
            params = "" if not params else (params.split(",")[0].strip().split()[-1] + ("…" if "," in params else ""))
            methods.append((mm.group(2), params, mm.group(1).strip()))
    inherits = []
    if ext:
        inherits.append(("extends", ext.group(1).split(".")[-1]))
    if impl:
        for part in impl.group(1).split(","):
            part = part.strip().split("<")[0].split(".")[-1]
            if part and re.match(r"^\w+$", part):
                inherits.append(("implements", part))
    return kind, name, fields, methods, inherits


def build(key, spec):
    lines = ["@startuml", "skinparam dpi 150", "skinparam shadowing false",
             "skinparam classAttributeIconSize 0",
             "skinparam class {",
             "  BackgroundColor #F7F9FC", "  BorderColor #9AA7B8",
             "  ArrowColor #55677A", "  HeaderBackgroundColor #E2E8F0",
             "  FontName Microsoft YaHei", "  FontSize 11", "}",
             "skinparam packageStyle rectangle", "skinparam nodesep 26", "skinparam ranksep 48",
             "hide empty members", ""]
    selected, groups = {}, {}
    for module, cls, layer in spec["classes"]:
        path = find_class(module, cls)
        if not path:
            print("  !! 缺类", module, cls)
            continue
        kind, name, fields, methods, inherits = parse(path)
        selected[name] = (kind, fields, methods, inherits)
        groups.setdefault(layer, []).append(name)
    for layer in sorted(groups):
        lines.append('package "%s %s" {' % (ZH.get(layer, layer), layer))
        for name in groups[layer]:
            kind, fields, methods, _ = selected[name]
            head = "interface" if kind == "interface" else ("enum" if kind == "enum" else "class")
            lines.append("  %s %s {" % (head, name))
            for n, t in fields:
                lines.append("    - %s : %s" % (n, t))
            for n, p, r in methods:
                lines.append("    + %s(%s) : %s" % (n, p, r))
            lines.append("  }")
        lines.append("}")
        lines.append("")
    for name, (kind, fields, methods, inherits) in selected.items():
        for rel, parent in inherits:
            if parent in selected:
                lines.append("%s %s %s" % (parent, "<|.." if rel == "implements" else "<|--", name))
    for name, (kind, fields, methods, inherits) in selected.items():
        for fname, ftype in fields:
            base = re.split(r"[<\[]", ftype)[0].strip()
            if base in selected and base != name:
                lines.append("%s --> %s : %s" % (name, base, fname))
    lines.append("@enduml")
    p = os.path.join(OUT, key + ".puml")
    open(p, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
    print("  ", key, "类数", len(selected))


if __name__ == "__main__":
    for k, v in DIAGRAMS.items():
        build(k, v)
