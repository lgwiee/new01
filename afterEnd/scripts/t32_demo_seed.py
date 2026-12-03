# -*- coding: utf-8 -*-
"""
T32 演示数据种子脚本（幂等，可反复执行）

目标（9-19 招聘会演示数据）：
  1. match_record        0  -> 10 条，match_score 覆盖 A/B/C/D/E 五档
  2. interview_story     2  ->  6 条，3 条 STAR 完整 + 3 条故意不完整
  3. application         6  -> 10 条，漏斗各档都有

设计约束（务必遵守，改脚本前先读）：
  * 不改表结构、不给项目加任何依赖 —— 只调用本机 mysql.exe，标准库搞定。
  * job_id / resume_id / user_id 全部取自库里真实存在的行，外键不会挂。
  * 幂等：
      - match_record    有唯一键 uk_user_resume_job(user_id,resume_id,job_id)，
                        用 INSERT ... ON DUPLICATE KEY UPDATE，天然幂等。
      - interview_story 没有唯一键，按 (user_id, title) 先查后插。
      - application     没有唯一键（idx_app_user_job 是普通索引，
                        建表脚本明说"故意不是唯一键"），按 (user_id, job_id, status) 先查后插。
  * score_detail 是 json 列，字段名必须照抄后端 MatchScoreResult，
    见 frontEnd/src/utils/matchScore.js 的 parseScoreDetail —— 前端只认这些键。

运行：
    python t32_demo_seed.py              # 真正写入
    python t32_demo_seed.py --plan       # 只算不写，打印全库档位分布
    python t32_demo_seed.py --check      # 只打印三表当前行数
    python t32_demo_seed.py --dry-run    # 只打印完整 SQL，并在内存中自检时间线
"""

import argparse
import decimal
import json
import os
import re
import subprocess
import sys
import time
from decimal import Decimal

# ============================== 配置 ==============================

MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
# 数据库连接：不写死口令，从环境变量读（MYSQL_PASSWORD 或 MYSQL_PWD）
import os as _os
HOST = _os.environ.get("MYSQL_HOST", "127.0.0.1")
PORT = _os.environ.get("MYSQL_PORT", "3306")
USER = _os.environ.get("MYSQL_USER", "root")
DB = _os.environ.get("MYSQL_DATABASE", "smart_resume")
PWD = _os.environ.get("MYSQL_PASSWORD") or _os.environ.get("MYSQL_PWD") or ""
if not PWD:
    raise SystemExit("缺少数据库口令：请先设置 MYSQL_PASSWORD 环境变量（本脚本不再内置口令）")

DEMO_USER_ID = 5        # demo1@example.com
DEMO_RESUME_ID = 1      # resume.id=1 属于 user_id=5

TARGET_MATCH_ROWS = 10

# ---- 与后端常量逐条对齐（改动前先对一遍 Java） ----
# match-service .../scoring/MatchScoreConstants.java
MAX_SKILL, MAX_CITY, MAX_SALARY, MAX_EXPERIENCE, MAX_EDUCATION = 40, 20, 20, 10, 10
MODEL_VERSION = "T16-P1-five-dim-v1"
MODEL_NOTE = (
    "本分数为算术加权结果（技能40/城市20/薪资20/经验10/学历10），用于排序与追溯，不代表真实精度；"
    "档位（A/B/C/D/E）按固定边界由总分推出。请以档位与逐条要求说明为准，不要把小数点后的差异当作结论。"
)
# 边界见 MatchScoreConstants：A>=85 B>=70 C>=55 D>=40 其余 E
BAND_RULES = [(Decimal("85"), "A", "强烈推荐"),
              (Decimal("70"), "B", "推荐"),
              (Decimal("55"), "C", "一般"),
              (Decimal("40"), "D", "谨慎"),
              (Decimal("0"), "E", "不推荐")]

# job_skill 里混进来的非技能标签（福利 / 办公形式 / 招聘对象），不算进技能覆盖率
NON_SKILL_TAGS = {
    "不接受居家办公", "接受居家办公", "线上面试",
    "接受24,25届0经验", "计算机/软件工程相关专业",
}

# 经验要求 -> 得分（满 10），简历侧是"大专在校生，无正式工作经验"
EXP_SCORE = {"在校/应届": 10, "经验不限": 8, "1年以内": 7, "1-3年": 5, "3-5年": 2, "5-10年": 1, "10年以上": 0}
# 学历要求 -> 得分（满 10），简历侧学历为大专（在读）
EDU_SCORE = {"学历不限": 10, "初中及以下": 10, "中专/中技": 10, "高中": 10, "大专": 10, "本科": 5, "硕士": 1, "博士": 0}


# ============================== mysql 调用 ==============================

def _mysql(args, sql=None):
    """调用 mysql.exe；统一使用长参数，避免短参数被外层 shell 改写。"""
    base = [MYSQL, "--host=" + HOST, "--port=" + PORT, "--user=" + USER,
            "--password=" + PWD, "--default-character-set=utf8mb4"]
    if sql is not None:
        # 写操作：整段 SQL 走 stdin，避免命令行长度与编码问题
        return subprocess.run(base + [DB], input=sql.encode("utf-8"),
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    return subprocess.run(base + ["--skip-column-names", "--batch"] + args,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def query(sql):
    """无表头、制表符分隔。返回 list[list[str]]。"""
    r = _mysql([DB, "--execute", sql])
    if r.returncode != 0:
        raise RuntimeError("SQL 执行失败：\n" + r.stderr.decode("utf-8", "replace"))
    out = r.stdout.decode("utf-8", "replace")
    rows = []
    for line in out.splitlines():
        if line.strip() == "":
            continue
        rows.append([c.strip() for c in line.split("\t")])
    return rows


def execute(sql):
    """执行写操作，返回 (ok, 消息)。"""
    r = _mysql(None, sql)
    if r.returncode != 0:
        return False, r.stderr.decode("utf-8", "replace")
    return True, r.stdout.decode("utf-8", "replace")


def q1(sql):
    rows = query(sql)
    return rows[0][0] if rows and rows[0] else None


def esc(s):
    """SQL 字符串字面量转义：只用'' 双写，不用反斜杠。

    理由：MySQL 默认开启 NO_BACKSLASH_ESCAPES=OFF，反斜杠是转义符；
    而双写单引号在两种模式下都对，最稳。代价是内容里不能出现反斜杠 —— 下面断言掉。
    """
    if s is None:
        return "NULL"
    if "\\" in s:
        raise ValueError("内容含反斜杠，会让 SQL 转义出问题：%r" % s[:60])
    return "'" + str(s).replace("'", "''") + "'"


def jlit(obj):
    """对象 -> json 列可用的 SQL 字面量。"""
    s = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    return esc(s)


# ============================== 打分（真实数据推导） ==============================

def parse_salary_k(text):
    """'15-30K·14薪' / '8-12K·13薪' / '7000-10000元/月' / '150-200元/天' -> (lo, hi) 单位 K/月。"""
    if not text:
        return None
    nums = [int(x) for x in re.findall(r"\d+", text)]
    if not nums:
        return None
    if "元/天" in text:
        f = 21.0 / 1000.0
    elif "元/月" in text:
        f = 1.0 / 1000.0
    else:
        f = 1.0
    lo = nums[0] * f
    hi = (nums[1] if len(nums) > 1 else nums[0]) * f
    if hi < lo:
        lo, hi = hi, lo
    return lo, hi


def money(d):
    """12.6666 -> Decimal('12.67')，统一 2 位，保证五维相加 == total。"""
    return Decimal(str(d)).quantize(Decimal("0.01"), rounding=decimal.ROUND_HALF_UP)


def band_of(total):
    for floor, code, label in BAND_RULES:
        if total >= floor:
            return code, label
    return "E", "不推荐"


def score_job(job, resume_skills):
    """按真实数据给一个岗位打分，返回 (total, dims, gaps, hit, req)。

    维度规则（都写在 dims[].reason 里，页面上能直接看到依据）：
      技能 40 = 40 * 命中数 / 要求数（要求数已剔除福利类非技能标签）
      城市 20 = 期望城市是岗位城市的前缀 -> 20，否则 0
      薪资 20 = 20 * min(岗位薪资上限 / 期望薪资上限, 1)
      经验 10 = 按 experience_required 查表（在校生口径）
      学历 10 = 按 education_required 查表（大专在读口径）
    """
    req_all = [s for s in job["skills"] if s not in NON_SKILL_TAGS]
    req = len(req_all)
    hit = len([s for s in req_all if s in resume_skills])
    gaps = [s for s in req_all if s not in resume_skills]

    s_skill = money(MAX_SKILL * hit / req) if req else Decimal("0.00")

    city_hit = job["city"].startswith(job["expected_city"]) if job["city"] else False
    s_city = money(MAX_CITY if city_hit else 0)

    jsal = parse_salary_k(job["salary_range"])
    esal = parse_salary_k(job["expected_salary"])
    if jsal and esal and esal[1] > 0:
        s_salary = money(min(MAX_SALARY, MAX_SALARY * jsal[1] / esal[1]))
    else:
        s_salary = Decimal("0.00")

    s_exp = money(EXP_SCORE.get(job["experience_required"], 4))
    s_edu = money(EDU_SCORE.get(job["education_required"], 5))

    if gaps:
        g_preview = "、".join(gaps[:3]) + ("…" if len(gaps) > 3 else "")
        skill_reason = "岗位要求 %d 项技能，命中 %d 项（缺：%s）" % (req, hit, g_preview)
    else:
        skill_reason = "岗位要求 %d 项技能，全部命中" % req

    city_reason = ("期望%s，岗位在%s（前缀命中）" % (job["expected_city"], job["city"])) if city_hit \
        else ("期望%s，岗位在%s（不在期望城市）" % (job["expected_city"], job["city"] or "未知"))

    if jsal and esal:
        salary_reason = "期望%s，岗位%s（按薪资上限达成度给分）" % (job["expected_salary"], job["salary_range"])
    else:
        salary_reason = "薪资信息缺失，按 0 分处理"

    exp_reason = "岗位要求「%s」，简历为大专在读（无正式工作经验）" % (job["experience_required"] or "未标注")
    edu_reason = "岗位要求「%s」，简历学历为大专（在读）" % (job["education_required"] or "未标注")

    dims = [
        {"key": "skill", "label": "技能匹配", "score": float(s_skill), "max": MAX_SKILL, "reason": skill_reason},
        {"key": "city", "label": "城市匹配", "score": float(s_city), "max": MAX_CITY, "reason": city_reason},
        {"key": "salary", "label": "薪资匹配", "score": float(s_salary), "max": MAX_SALARY, "reason": salary_reason},
        {"key": "experience", "label": "经验匹配", "score": float(s_exp), "max": MAX_EXPERIENCE, "reason": exp_reason},
        {"key": "education", "label": "学历匹配", "score": float(s_edu), "max": MAX_EDUCATION, "reason": edu_reason},
    ]
    total = s_skill + s_city + s_salary + s_exp + s_edu
    return total, dims, gaps, hit, req


def build_score_detail(job, total, dims, gaps, hit, req, resume_name):
    """拼出与后端 MatchScoreResult 完全同构的 dict。字段一个都不能少/多。"""
    band, band_label = band_of(total)

    # 先在 JD 原文里找"确实写了这个技能"的片段，凑出 evidence=stated 的逐条要求。
    req_all = [s for s in job["skills"] if s not in NON_SKILL_TAGS]
    # jdQuote 必须是 description 的真实子串（后端验收会断言），所以这里切完立刻回查一遍，
    # 对不上就退化成 evidence=structural（jdQuote 为 null，fastjson 会省略该字段）。
    stated_pick, quoted = {}, {}
    desc = job.get("description") or ""
    for sk in req_all:
        if sk in desc and len(stated_pick) < 3:
            seg = next((p for p in desc.split("；") if sk in p and len(p) <= 60), None)
            if seg and seg in desc and "\\" not in seg:
                stated_pick[sk] = seg
                quoted[sk] = True

    requirements = []
    for sk in req_all[:8]:
        stated = sk in stated_pick
        requirements.append({
            "name": sk,
            "importance": "critical" if sk in ("Java", "Spring", "MySQL") else "meaningful",
            "evidence": "stated" if stated else "structural",
            "jdQuote": stated_pick.get(sk),   # 只有 stated 才非空，且是 JD 原文子串
            "match": "strong" if sk in job["resume_skills"] else "missing",
            "blocking": False,          # 种子数据不触发单向闸门，band == bandByScore
            "note": ("引自 job.description 原文片段" if stated
                     else "来自 job_skill 关联表（岗位技能要求）"),
        })
    requirements.append({
        "name": "学历要求：%s" % (job["education_required"] or "未标注"),
        "importance": "high", "evidence": "structural", "jdQuote": None,
        "match": "strong" if EDU_SCORE.get(job["education_required"], 5) >= 10 else "partial",
        "blocking": False, "note": "来自 job.education_required 字段",
    })
    requirements.append({
        "name": "经验要求：%s" % (job["experience_required"] or "未标注"),
        "importance": "high", "evidence": "structural", "jdQuote": None,
        "match": "strong" if EXP_SCORE.get(job["experience_required"], 4) >= 8 else "partial",
        "blocking": False, "note": "来自 job.experience_required 字段",
    })

    highlights = []
    if req:
        if hit == req:
            highlights.append("技能全覆盖：命中 %d/%d 项岗位要求" % (hit, req))
        elif hit and hit >= req * 0.6:
            highlights.append("技能匹配度高：命中 %d/%d 项岗位要求" % (hit, req))
    if job["city"] and job["city"].startswith(job["expected_city"]):
        highlights.append("城市符合期望：%s" % job["city"])
    if not highlights:
        highlights.append("暂无明显亮点，建议优先补齐下方缺口")

    gap_notes = []
    if gaps:
        gap_notes.append("技能缺口：%s" % "、".join(gaps[:6]))
    if EDU_SCORE.get(job["education_required"], 5) < 10:
        gap_notes.append("学历未达岗位要求（%s），简历为大专在读，属硬性缺口" % job["education_required"])
    if EXP_SCORE.get(job["experience_required"], 4) < 5:
        gap_notes.append("经验不足：岗位要求 %s，简历无正式工作经验" % job["experience_required"])

    # 后端用 fastjson 的 JSON.toJSONString 序列化 MatchScoreResult，默认**省略 null 字段**，
    # Date 也序列化成毫秒时间戳。这两点必须对齐，否则字段集跟引擎实算对不上。
    return strip_null({
        "total": float(total),
        "band": band,
        "bandLabel": band_label,
        "bandByScore": band,
        "bandByScoreLabel": band_label,
        "gateApplied": False,
        "gateReason": None,
        "dimensions": dims,
        "requirements": requirements,
        "gaps": gaps,
        "gapNotes": gap_notes,
        "highlights": highlights,
        "promptInjectionDetected": False,
        "injectionQuote": None,
        "modelVersion": MODEL_VERSION,
        "modelNote": MODEL_NOTE,
        # --- P0 旧格式兼容字段 ---
        "resumeName": resume_name,
        "jobTitle": job["title"],
        "companyName": job["company_name"],
        "cityMatch": bool(job["city"] and job["city"].startswith(job["expected_city"])),
        "calculatedAt": int(time.time() * 1000),   # fastjson 把 Date 序列化成毫秒时间戳
    })


def strip_null(o):
    """递归去掉 None，对齐 fastjson「默认省略 null 字段」的行为。"""
    if isinstance(o, dict):
        return {k: strip_null(v) for k, v in o.items() if v is not None}
    if isinstance(o, list):
        return [strip_null(x) for x in o]
    return o


# ============================== 读库 ==============================

def load_jobs():
    """取全部在招岗位 + 其技能标签。264 条一次拉完。"""
    rows = query("SELECT id,title,company_name,city,salary_range,experience_required,"
                 "education_required,description FROM job WHERE status=1 ORDER BY id")
    jobs = {}
    for r in rows:
        jobs[int(r[0])] = {
            "id": int(r[0]), "title": r[1], "company_name": r[2], "city": r[3] or "",
            "salary_range": r[4], "experience_required": r[5], "education_required": r[6],
            "description": r[7] if len(r) > 7 else "",
            "skills": [],
        }
    rows = query("SELECT js.job_id, s.tag_name FROM job_skill js "
                 "JOIN skill_tag s ON s.id=js.skill_id ORDER BY js.job_id, js.id")
    for r in rows:
        jid = int(r[0])
        if jid in jobs:
            jobs[jid]["skills"].append(r[1])
    return jobs


def load_resume():
    rows = query("SELECT full_name, expected_city, expected_salary FROM resume WHERE id=%d" % DEMO_RESUME_ID)
    if not rows:
        raise RuntimeError("resume.id=%d 不存在" % DEMO_RESUME_ID)
    name, city, salary = rows[0][0], rows[0][1] or "", rows[0][2]
    skills = [r[0] for r in query(
        "SELECT s.tag_name FROM resume_skill rs JOIN skill_tag s ON s.id=rs.skill_id "
        "WHERE rs.resume_id=%d" % DEMO_RESUME_ID)]
    return {"id": DEMO_RESUME_ID, "full_name": name, "expected_city": city,
            "expected_salary": salary, "skills": set(skills)}


def pick_jobs(scored, fixed_ids):
    """挑 10 个真实 job_id：先放固定几个，再按缺哪档补哪档，保证 A-E 全覆盖。"""
    chosen = [j for j in fixed_ids if j in scored]
    have = {scored[j]["band"] for j in chosen}
    for floor, code, _ in BAND_RULES:
        if code in have:
            continue
        for jid in sorted(scored):
            if jid in chosen:
                continue
            if scored[jid]["band"] == code:
                chosen.append(jid)
                have.add(code)
                break
    # 还不到 10 条就按分数从高到低补齐
    if len(chosen) < TARGET_MATCH_ROWS:
        rest = sorted((j for j in scored if j not in chosen),
                      key=lambda j: (-scored[j]["total"], j))
        chosen += rest[:TARGET_MATCH_ROWS - len(chosen)]
    return chosen[:TARGET_MATCH_ROWS]


def application_timeline(status, day_off):
    """为一条演示投递生成单调不减的 SQL 时间线与可机械校验的顺序值。"""
    days_ago = abs(day_off)
    created_at = "DATE_SUB(NOW(), INTERVAL %d DAY)" % days_ago
    if status == "PENDING":
        # 待投递还没有 applied_at；初始状态与记录创建发生在同一时刻。
        applied_at = "NULL"
        applied_order = None
        status_changed_at = created_at
        changed_order = 0
    else:
        applied_at = "DATE_ADD(%s, INTERVAL 1 HOUR)" % created_at
        applied_order = 1
        status_changed_at = "DATE_ADD(%s, INTERVAL 2 HOUR)" % created_at
        changed_order = 2
    return {
        "created_at": created_at,
        "applied_at": applied_at,
        "status_changed_at": status_changed_at,
        "updated_at": status_changed_at,
        "created_order": 0,
        "applied_order": applied_order,
        "changed_order": changed_order,
    }


def planned_timeline_violations(seed_rows):
    """检查 dry-run 计划；两个口径分开计数，任一非 0 都必须阻止执行。"""
    changed_before_created = sum(
        1 for row in seed_rows if row["timeline"]["changed_order"] < row["timeline"]["created_order"])
    applied_before_created = sum(
        1 for row in seed_rows
        if row["timeline"]["applied_order"] is not None
        and row["timeline"]["applied_order"] < row["timeline"]["created_order"])
    return changed_before_created, applied_before_created


def persisted_timeline_violations(seed_rows):
    """只检查本轮种子脚本负责的 application 键，不把历史脏行混进本轮结论。"""
    if not seed_rows:
        return 0, 0
    scope = " OR ".join(
        "(job_id=%d AND status=%s)" % (row["job_id"], esc(row["status"]))
        for row in seed_rows)
    where = "user_id=%d AND (%s)" % (DEMO_USER_ID, scope)
    changed = int(q1(
        "SELECT COUNT(*) FROM application WHERE %s AND status_changed_at < created_at" % where))
    applied = int(q1(
        "SELECT COUNT(*) FROM application WHERE %s AND applied_at IS NOT NULL AND applied_at < created_at" % where))
    return changed, applied


# ============================== 主流程 ==============================

def main():
    ap = argparse.ArgumentParser()
    modes = ap.add_mutually_exclusive_group()
    modes.add_argument("--plan", action="store_true", help="只算不写，打印全库档位分布")
    modes.add_argument("--check", action="store_true", help="只打印三表行数")
    modes.add_argument("--dry-run", action="store_true", help="只打印完整 SQL，并在内存中自检时间线")
    args = ap.parse_args()

    if not os.path.exists(MYSQL):
        print("找不到 mysql.exe：%s" % MYSQL)
        return 2

    def counts():
        out = {}
        for t in ("match_record", "interview_story", "application"):
            out[t] = int(q1("SELECT COUNT(*) FROM %s" % t))
        out["job"] = int(q1("SELECT COUNT(*) FROM job"))
        return out

    before = counts()
    print("== 执行前行数 ==")
    for k, v in before.items():
        print("  %-16s %d" % (k, v))

    if args.check:
        return 0

    resume = load_resume()
    jobs = load_jobs()
    print("\n简历 #%d %s｜期望城市 %s｜期望薪资 %s｜技能 %d 项"
          % (resume["id"], resume["full_name"], resume["expected_city"],
             resume["expected_salary"], len(resume["skills"])))

    scored = {}
    for jid, job in jobs.items():
        job = dict(job)
        job["expected_city"] = resume["expected_city"]
        job["expected_salary"] = resume["expected_salary"]
        job["resume_skills"] = resume["skills"]
        if not [s for s in job["skills"] if s not in NON_SKILL_TAGS]:
            continue
        total, dims, gaps, hit, req = score_job(job, resume["skills"])
        band, band_label = band_of(total)
        scored[jid] = {"job": job, "total": total, "dims": dims, "gaps": gaps,
                       "hit": hit, "req": req, "band": band, "band_label": band_label}

    hist = {}
    for v in scored.values():
        hist[v["band"]] = hist.get(v["band"], 0) + 1
    print("全库 %d 个在招岗位按本脚本规则的档位分布：%s"
          % (len(scored), " ".join("%s档=%d" % (b, hist.get(b, 0)) for b in "ABCDE")))

    fixed = [30, 31, 32, 33, 34]     # 已有投递挂在这 5 个岗位上，优先保留
    chosen = pick_jobs(scored, fixed)

    print("\n== 选中的 %d 个岗位 ==" % len(chosen))
    print("  %-5s %-7s %-8s %-34s %s" % ("job", "总分", "档位", "标题", "命中"))
    for jid in chosen:
        v = scored[jid]
        print("  %-5d %-7s %-8s %-34s %d/%d"
              % (jid, v["total"], "%s %s" % (v["band"], v["band_label"]),
                 v["job"]["title"][:32], v["hit"], v["req"]))

    if args.plan:
        print("\n(--plan 模式，未写入任何数据)")
        return 0

    # ---------- 1. match_record ----------
    ordered = sorted(chosen, key=lambda j: -scored[j]["total"])
    fav_ids = set(ordered[:2])          # 分数最高的 2 条设为收藏
    ign_ids = {ordered[-1]}             # 最低的 1 条设为忽略

    sql = ["SET NAMES utf8mb4;", "START TRANSACTION;"]
    for jid in chosen:
        v = scored[jid]
        detail = build_score_detail(v["job"], v["total"], v["dims"], v["gaps"],
                                    v["hit"], v["req"], resume["full_name"])
        fav = 1 if jid in fav_ids else 0
        ign = 1 if jid in ign_ids else 0
        sql.append(
            "INSERT INTO match_record (user_id,resume_id,job_id,match_score,score_detail,"
            "is_favorite,is_ignored,created_at,updated_at) VALUES "
            "(%d,%d,%d,%s,%s,%d,%d,NOW(),NOW()) "
            "ON DUPLICATE KEY UPDATE match_score=VALUES(match_score),"
            "score_detail=VALUES(score_detail),is_favorite=VALUES(is_favorite),"
            "is_ignored=VALUES(is_ignored),updated_at=NOW();"
            % (DEMO_USER_ID, DEMO_RESUME_ID, jid, v["total"], jlit(detail), fav, ign))

    # ---------- 2. interview_story ----------
    exist_titles = {r[0] for r in query(
        "SELECT title FROM interview_story WHERE user_id=%d" % DEMO_USER_ID)}
    # 已有 2 条都是完整 STAR，所以这里补 1 条完整 + 3 条不完整 -> 最终 3 完整 / 3 不完整
    stories = [
        {"title": "毕业设计：基于数据采集的岗位筛选与推荐系统", "qt": "PROJECT", "origin": "MANUAL",
         "s": "毕业设计选题要求独立做一个完整系统，我选了「基于数据采集的岗位筛选与推荐系统」："
              "要自己采集岗位数据、存库、做匹配，还要有前后端可演示的界面。",
         "t": "目标是把「爬下来的杂乱岗位」变成「能给求职者排出优先级的推荐列表」，"
              "并且每一条推荐都要说清为什么推荐。",
         "a": "后端按 Spring Cloud 拆成网关、用户、简历、岗位、匹配、管理六个服务，注册到 Nacos；"
              "采集端用 FastAPI 单独跑，按固定频率落库；匹配模块按技能 40、城市 20、薪资 20、"
              "经验 10、学历 10 五维加权，逐条要求都带上重要性和证据来源，最后按 85/70/55/40 切成 A-E 五档。",
         "r": "六个服务全部跑通，岗位数据 264 条，匹配结果可复现（同一对简历-岗位多次计算分数一致），"
              "推荐详情页能展开每一维的得分与理由。",
         "f": "一开始把档位只写在 score_detail 的 JSON 里，前端解析很别扭；后来把 band 提到顶层字段，"
              "读旧数据也兼容。下次做类似设计，我会先把「对外契约」定下来再写内部逻辑。",
         "tags": "Java,Spring Cloud,毕业设计,数据采集"},
        # ---- 以下 3 条故意不完整，演示素材库「完整度 N/5」的待完善提示 ----
        {"title": "课程设计：多线程爬虫与数据清洗（待完善）", "qt": "PROBLEM_SOLVING", "origin": "MANUAL",
         "s": "课程设计要求实现一个能并发抓取网页并清洗入库的小工具。",
         "t": "要在有限时间内抓完指定站点，并把脏数据（重复、缺字段、编码错乱）处理掉再入库。",
         "a": "用线程池控制并发，抓到的原始数据先落一张临时表，再去重、补默认值、统一编码，"
              "最后批量写进正式表。",
         "r": None, "f": None, "tags": "Python,爬虫,数据清洗"},
        {"title": "竞赛：创新创业大赛校级选拔（待完善）", "qt": "COMPETITION", "origin": "MANUAL",
         "s": "和班上同学组队参加创新创业大赛的校级选拔，做了一个面向在校生的实习信息聚合小程序。",
         "t": "我负责后端接口和数据库设计，要在答辩前把能跑的版本做出来。",
         "a": "设计了岗位、公司、投递三张核心表，写了列表、详情、投递三个接口，用 Swagger 调通后交给前端同学联调。",
         "r": "<待补充>", "f": None, "tags": "团队协作,接口设计"},
        {"title": "实训：企业考勤小程序（小组作业，待完善）", "qt": "TEAMWORK", "origin": "MANUAL",
         "s": "实训课四人一组做企业考勤小程序，我负责后端。",
         "t": None,
         "a": "搭了签到、请假、统计三个接口，和前端约定好字段后联调。",
         "r": None, "f": None, "tags": "团队协作,小程序"},
    ]
    for st in stories:
        if st["title"] in exist_titles:
            continue
        sql.append(
            "INSERT INTO interview_story (user_id,title,question_type,situation,task,action,"
            "result,reflection,tags,origin,source_resume_id,confirmed_at,created_at,updated_at) "
            "VALUES (%d,%s,%s,%s,%s,%s,%s,%s,%s,%s,NULL,NOW(),NOW(),NOW());"
            % (DEMO_USER_ID, esc(st["title"]), esc(st["qt"]), esc(st["s"]), esc(st["t"]),
               esc(st["a"]), esc(st["r"]), esc(st["f"]), esc(st["tags"]), esc(st["origin"])))

    # ---------- 3. application ----------
    exist_apps = {(int(r[0]), r[1]) for r in query(
        "SELECT job_id,status FROM application WHERE user_id=%d" % DEMO_USER_ID)}
    # 已有 6 条覆盖 APPLIED/VIEWED/INTERVIEWING/OFFER/REJECTED；
    # 补 PENDING 与 IGNORED 让 7 个状态齐活，另加 2 条加厚漏斗中段。
    # 按分数倒序配对状态，保证叙述自洽：高分档已投出，低分档搁置/忽略。
    new_jobs = sorted((j for j in chosen if j not in (30, 31, 32, 33, 34)),
                      key=lambda j: -scored[j]["total"])[:4]
    plan = [("APPLIED", "RECOMMEND", -6, "按推荐列表投出，等待对方处理"),
            ("VIEWED", "RECOMMEND", -4, "HR 已查看简历，还没给结论"),
            ("PENDING", "MANUAL", -2, "档位偏低，先放进待投递观察"),
            ("IGNORED", "MANUAL", -1, "技能与城市都不太匹配，不跟进了")]
    seed_app_rows = []
    for jid, (status, source, day_off, note) in zip(new_jobs, plan):
        if (jid, status) in exist_apps:
            continue
        timeline = application_timeline(status, day_off)
        seed_app_rows.append({"job_id": jid, "status": status, "timeline": timeline})
        sql.append(
            "INSERT INTO application (user_id,job_id,match_id,status,source,applied_at,"
            "status_changed_at,note,created_at,updated_at) VALUES (%d,%d,"
            "(SELECT id FROM match_record WHERE user_id=%d AND job_id=%d LIMIT 1),"
            "%s,%s,%s,%s,%s,%s,%s);"
            % (DEMO_USER_ID, jid, DEMO_USER_ID, jid, esc(status), esc(source),
               timeline["applied_at"], timeline["status_changed_at"], esc(note),
               timeline["created_at"], timeline["updated_at"]))

    planned_changed, planned_applied = planned_timeline_violations(seed_app_rows)
    if planned_changed or planned_applied:
        print("\n时间线自检失败（执行前）：status_changed_at < created_at 为 %d 行，"
              "applied_at < created_at 为 %d 行" % (planned_changed, planned_applied))
        return 1

    # COMMIT 必须在三类种子数据与执行前自检之后，不能像旧版那样夹在 match_record 后面。
    sql.append("COMMIT;")

    if args.dry_run:
        print("\n== --dry-run：以下 SQL 仅打印，不会发送给数据库 ==")
        print("\n".join(sql))
        print("\n== 时间线自检（dry-run 计划） ==")
        print("  status_changed_at < created_at : %d 行" % planned_changed)
        print("  applied_at < created_at        : %d 行" % planned_applied)
        print("  结果：PASS（未写入任何数据）")
        return 0

    ok, msg = execute("\n".join(sql))
    if not ok:
        print("\n写入失败：\n" + msg)
        return 1

    persisted_changed, persisted_applied = persisted_timeline_violations(seed_app_rows)
    print("\n== 时间线自检（写入后，仅本脚本负责的 application 键） ==")
    print("  status_changed_at < created_at : %d 行" % persisted_changed)
    print("  applied_at < created_at        : %d 行" % persisted_applied)
    if persisted_changed or persisted_applied:
        print("  结果：FAIL；检测到时间线倒置，脚本以非 0 退出码结束")
        return 1
    print("  结果：PASS")

    after = counts()
    print("\n== 执行后行数 ==")
    for k in ("match_record", "interview_story", "application", "job"):
        print("  %-16s %d -> %d" % (k, before[k], after[k]))

    print("\n== match_record 档位分布 ==")
    for r in query("SELECT CASE WHEN match_score>=85 THEN 'A' WHEN match_score>=70 THEN 'B' "
                   "WHEN match_score>=55 THEN 'C' WHEN match_score>=40 THEN 'D' ELSE 'E' END b,"
                   "COUNT(*) FROM match_record WHERE user_id=%d GROUP BY b ORDER BY b" % DEMO_USER_ID):
        print("  %s 档 %s 条" % (r[0], r[1]))
    print("\n== application 状态分布 ==")
    for r in query("SELECT status,COUNT(*) FROM application WHERE user_id=%d GROUP BY status ORDER BY status"
                   % DEMO_USER_ID):
        print("  %-14s %s 条" % (r[0], r[1]))
    print("\n== interview_story 完整度 ==")
    for r in query("SELECT id,title,(situation IS NOT NULL AND situation<>'')+"
                   "(task IS NOT NULL AND task<>'')+(action IS NOT NULL AND action<>'')+"
                   "(result IS NOT NULL AND result<>'' AND result NOT LIKE '%%<待补充>%%')+"
                   "(reflection IS NOT NULL AND reflection<>'') FROM interview_story "
                   "WHERE user_id=%d ORDER BY id" % DEMO_USER_ID):
        print("  #%s 完整度 %s/5  %s" % (r[0], r[2], r[1]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
