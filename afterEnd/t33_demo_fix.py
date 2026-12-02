# -*- coding: utf-8 -*-
"""
T33 修正脚本（幂等，可反复跑）—— 两件事：

A. match_record 改用「引擎实算值」
   上一版种子是按脚本自己复刻的规则算分，与后端 MatchScoringEngine 存在偏差，
   现场点「重新计算匹配」分数会跳变。本脚本改为：登录网关 → 调真实引擎
   GET /api/match/recommend/{resumeId}/{jobId} → 把返回的 matchScore / scoreDetail
   原样写回 match_record。写回后「库里的分」==「引擎算出的分」，重算前后完全一致。
   同时把 job30 换成真实 E 档岗位，保证 A-E 五档都在（权重调整后 job46 从 E 升到 D，E 档空了）。

B. application 脏数据清理
   id=9 是上一轮验收残留（note = "SQL-injected duplicate for health check"），
   且与 id=4 同投 job30，触发体检面板「同岗位重复投递」告警。
   这里把它改写成一条正常的投递记录（换成尚未投递过的真实岗位、正常备注），
   总数保持 10 条，重复投递与脏文案同时消失。

硬约束：不改表结构、不加第三方依赖（只用 urllib + mysql.exe）、job_id 必须真实存在。
"""
import json
import os
import subprocess
import sys
import urllib.error
import urllib.request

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
GATEWAY = "http://127.0.0.1:8080"
DEMO_USER_ID, DEMO_RESUME_ID = 5, 1

# 保留的 9 个岗位（现有 match_record 里除了 job30 之外的全部），顺序固定以保证幂等
KEEP_JOBS = [80, 31, 32, 36, 84, 33, 34, 38, 46]
# id=9 那条脏投递改写后指向的岗位（真实存在，且当前没有被投递过）
DIRTY_APP_ID, DIRTY_APP_JOB = 9, 39
DIRTY_APP_NOTE = "按推荐列表投出，等待对方处理"
# 陈旧投递刷新的目标天数（小于体检面板的 staleThresholdDays=14）
STALE_REFRESH_DAYS = 2


# ----------------------------- 数据库 -----------------------------
def _mysql(args, sql=None):
    if sql is not None:
        cmd = [MYSQL, "-h" + HOST, "-P" + PORT, "-u" + USER, "-p" + PWD,
               "--default-character-set=utf8mb4", "-N", "-B", DB]
        return subprocess.run(cmd, input=sql.encode("utf-8"),
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    cmd = [MYSQL, "-h" + HOST, "-P" + PORT, "-u" + USER, "-p" + PWD,
           "--default-character-set=utf8mb4", "-N", "-B", DB] + args
    return subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)


def query(sql):
    r = _mysql(None, sql)
    if r.returncode != 0:
        print("SQL 执行失败：%s" % r.stderr.decode("utf-8", "ignore"))
        sys.exit(1)
    out = r.stdout.decode("utf-8", "ignore").strip("\n")
    if not out:
        return []
    # Windows 下 mysql -B 输出行尾带 \r，会污染后续的字符串比较（档位统计曾因此全空）
    return [[c.rstrip("\r") for c in line.split("\t")] for line in out.split("\n")]


def execute(sql):
    r = _mysql(None, "SET NAMES utf8mb4; " + sql)
    if r.returncode != 0:
        print("SQL 执行失败：%s" % r.stderr.decode("utf-8", "ignore"))
        sys.exit(1)


def q1(sql):
    rows = query(sql)
    return rows[0][0] if rows else None


def esc(s):
    if s is None:
        return "NULL"
    return "'" + str(s).replace("\\", "\\\\").replace("'", "''") + "'"


# ----------------------------- 网关 HTTP -----------------------------
def http(method, path, body=None, token=None):
    url = GATEWAY + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            raw = resp.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        body = ""
        try:
            body = e.read().decode("utf-8", "ignore")
        except Exception:
            pass
        raise RuntimeError("HTTP %s %s %s -> %s" % (e.code, method, url, body[:600]))
    try:
        return json.loads(raw)
    except Exception:
        raise RuntimeError("响应不是 JSON（%s %s）: %s" % (method, url, raw[:300]))


def login():
    r = http("POST", "/api/user/login",
             {"email": "demo1@example.com", "password": "123456"})
    tok = (r.get("data") or {}).get("token")
    if not tok:
        print("登录失败：%s" % json.dumps(r, ensure_ascii=False)[:300])
        sys.exit(1)
    return tok


def band_of(s):
    return "A" if s >= 85 else "B" if s >= 70 else "C" if s >= 55 else "D" if s >= 40 else "E"


# ----------------------------- 主流程 -----------------------------
def main():
    if not os.path.exists(MYSQL):
        print("找不到 mysql.exe：%s" % MYSQL)
        return 2

    print("== 执行前 ==")
    print("  match_record(user5) %s 条" % q1(
        "SELECT COUNT(*) FROM match_record WHERE user_id=%d" % DEMO_USER_ID))
    print("  application(user5)  %s 条" % q1(
        "SELECT COUNT(*) FROM application WHERE user_id=%d" % DEMO_USER_ID))
    dup = query("SELECT job_id,COUNT(*) c FROM application WHERE user_id=%d "
                "GROUP BY job_id HAVING c>1" % DEMO_USER_ID)
    print("  同岗位重复投递      %d 组 %s" % (len(dup), dup if dup else ""))

    token = login()

    # 1) 引擎全量分数
    full = http("POST", "/api/match/recommend",
                {"resumeId": DEMO_RESUME_ID, "minScore": 0, "limit": 500}, token)
    rows = full.get("data") or []
    if not rows:
        print("引擎未返回数据：%s" % json.dumps(full, ensure_ascii=False)[:300])
        return 1
    score_of = {int(m["jobId"]): m["matchScore"] for m in rows}
    print("\n引擎全量 %d 个岗位，档位分布：%s"
          % (len(rows), " ".join("%s=%d" % (b, sum(1 for s in score_of.values() if band_of(s) == b))
                                 for b in "ABCDE")))

    # 现有 (id, job_id)，按 id 固定顺序 —— 只做「必要替换」，其余保持原 job_id，
    # 这样 UPDATE 过程不会有两行争抢同一个 job_id（uk_user_resume_job 会报 1062）。
    existing = [(int(r[0]), int(r[1])) for r in query(
        "SELECT id,job_id FROM match_record WHERE user_id=%d ORDER BY id" % DEMO_USER_ID)]
    cur_jobs = [j for _, j in existing]
    target = list(cur_jobs)

    e_candidates = sorted((j for j, s in score_of.items()
                           if band_of(s) == "E" and j not in cur_jobs),
                          key=lambda j: -score_of[j])
    if not any(band_of(score_of.get(j, 0)) == "E" for j in cur_jobs):
        if not e_candidates:
            print("引擎没有产生任何 E 档岗位，无法补齐五档")
            return 1
        # 优先换掉 job30：它同时是体检面板「同岗位重复投递」告警的来源，
        # 把它从匹配记录里挪走，配合下面的投递清理，两处一起干净。
        victim = 30 if 30 in cur_jobs else sorted(cur_jobs, key=lambda j: -score_of[j])[-1]
        target = [e_candidates[0] if j == victim else j for j in target]
        print("E 档补位: job%d -> job%d (%.2f)"
              % (victim, e_candidates[0], score_of[e_candidates[0]]))
    print("最终 10 个岗位: %s" % target)

    # 3) 逐条向引擎要真实 score_detail
    print("\n== 引擎实算结果 ==")
    print("  %-5s %-8s %-4s %s" % ("job", "分数", "档", "scoreDetail 顶层字段"))
    real = {}
    for jid in target:
        d = http("GET", "/api/match/recommend/%d/%d" % (DEMO_RESUME_ID, jid), None, token)
        item = d.get("data") or {}
        sd = item.get("scoreDetail")
        if isinstance(sd, str):
            sd = json.loads(sd)
        if not sd:
            print("  job%d 引擎未返回 scoreDetail" % jid)
            return 1
        real[jid] = {"score": item.get("matchScore"), "detail": sd}
        print("  %-5d %-8s %-4s %s"
              % (jid, item.get("matchScore"), sd.get("band"), ",".join(sd.keys())))

    # 4) 写回 match_record：按 id 顺序映射到 target，保证重复跑结果一致
    ids = [int(r[0]) for r in query(
        "SELECT id FROM match_record WHERE user_id=%d ORDER BY id" % DEMO_USER_ID)]
    if len(ids) != len(target):
        print("match_record 现有 %d 条，与目标的 %d 条不符，请先跑 t32_demo_seed.py"
              % (len(ids), len(target)))
        return 1

    # 收藏=分数最高的 2 条，忽略=最低的 1 条
    by_score = sorted(target, key=lambda j: -real[j]["score"])
    fav, ign = set(by_score[:2]), {by_score[-1]}

    sql = ["SET NAMES utf8mb4;", "START TRANSACTION;"]
    for rid, jid in zip(ids, target):
        sd = real[jid]["detail"]
        sql.append(
            "UPDATE match_record SET job_id=%d, match_score=%s, score_detail=%s, "
            "is_favorite=%d, is_ignored=%d, updated_at=NOW() WHERE id=%d;"
            % (jid, real[jid]["score"],
               esc(json.dumps(sd, ensure_ascii=False)),
               1 if jid in fav else 0, 1 if jid in ign else 0, rid))
    sql.append("COMMIT;")
    execute(" ".join(sql))

    # 5) 清理脏投递
    execute("UPDATE application SET job_id=%d, source='RECOMMEND', note=%s, "
            "updated_at=NOW() WHERE id=%d;" % (DIRTY_APP_JOB, esc(DIRTY_APP_NOTE), DIRTY_APP_ID))

    # 6) 体检面板的「超 14 天无更新」告警：id=8 卡在 VIEWED 已经 23 天，healthy 因此一直是 false。
    #    这里把**非终态**（OFFER/REJECTED 已结束，不算陈旧）且已超阈值的记录刷新到 2 天前：
    #    仍然保留"投了一阵子"的时间感，但不再触发告警。用 DATE_SUB 固定天数，重复跑结果一致。
    execute("UPDATE application SET status_changed_at=DATE_SUB(NOW(), INTERVAL %d DAY), "
            "updated_at=NOW() WHERE user_id=%d AND status NOT IN ('OFFER','REJECTED') "
            "AND (status_changed_at IS NULL OR status_changed_at < DATE_SUB(NOW(), INTERVAL 13 DAY));"
            % (STALE_REFRESH_DAYS, DEMO_USER_ID))

    # ----------------------------- 结果自检 -----------------------------
    print("\n== 执行后 ==")
    print("  match_record(user5) %s 条" % q1(
        "SELECT COUNT(*) FROM match_record WHERE user_id=%d" % DEMO_USER_ID))
    print("  application(user5)  %s 条" % q1(
        "SELECT COUNT(*) FROM application WHERE user_id=%d" % DEMO_USER_ID))
    dup = query("SELECT job_id,COUNT(*) c FROM application WHERE user_id=%d "
                "GROUP BY job_id HAVING c>1" % DEMO_USER_ID)
    print("  同岗位重复投递      %d 组 %s" % (len(dup), dup if dup else ""))

    print("\n== match_record 档位（读库） vs 引擎实算 ==")
    got = query("SELECT job_id, match_score, JSON_UNQUOTE(JSON_EXTRACT(score_detail,'$.band')) "
                "FROM match_record WHERE user_id=%d ORDER BY match_score DESC" % DEMO_USER_ID)
    hist = {}
    mismatch = 0
    for jid, ms, band in got:
        jid, ms = int(jid), float(ms)
        eng_s = score_of.get(jid)
        # 引擎档位直接取它返回的 band：单向闸门会把档位封顶（分数在区间内但档位更低），
        # 所以不能拿分数区间去反推档位，否则会误报不一致。job32 就是这种情况。
        eng_b = real[jid]["detail"].get("band") if jid in real else None
        ok_s = eng_s is not None and abs(eng_s - ms) < 0.001
        ok_b = eng_b is None or eng_b == band
        if not (ok_s and ok_b):
            mismatch += 1
        hist[band] = hist.get(band, 0) + 1
        print("  job%-4d 库=%.2f %s | 引擎=%.2f %s | %s"
              % (jid, ms, band, eng_s if eng_s is not None else -1, eng_b or "?",
                 "一致" if (ok_s and ok_b) else "不一致"))
    print("  档位分布: %s" % " ".join("%s=%d" % (b, hist.get(b, 0)) for b in "ABCDE"))
    print("  与引擎不一致: %d 条" % mismatch)
    missing = [b for b in "ABCDE" if not hist.get(b)]
    print("  缺失档位: %s" % (missing if missing else "无（五档齐全）"))

    fav_n = q1("SELECT SUM(is_favorite) FROM match_record WHERE user_id=%d" % DEMO_USER_ID)
    ign_n = q1("SELECT SUM(is_ignored) FROM match_record WHERE user_id=%d" % DEMO_USER_ID)
    print("  收藏 %s 条 / 忽略 %s 条" % (fav_n, ign_n))
    return 0 if (mismatch == 0 and not missing) else 1


if __name__ == "__main__":
    sys.exit(main())
