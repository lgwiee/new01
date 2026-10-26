#!/usr/bin/env python3
"""T115 验收复跑脚本（无第三方依赖，只用标准库）。

用法：
    # 管理员 token（就是前端请求头 Authorization 的完整值，例如 "Bearer eyJhbGci..."）
    set T115_TOKEN=Bearer xxxxx
    python t115_accept.py c5        # 验收1：带JD count=5  期望 status=1, fetched=5, withJdCount>=1, 耗时<=150s
    python t115_accept.py c15       # 验收2：带JD count=15 期望 status=1, 3 批, 耗时 300-450s, 无 Read timed out
    python t115_accept.py plain     # 验收3：不带详情 count=15 期望与改造前一致
    python t115_accept.py bad_field # 验收4a：把 count 写成 targetCount，期望 body.code=400 且提示 count
    python t115_accept.py bad_count # 验收4b：count=0，期望 body.code=400

注意：
  * 本脚本会**真实请求 BOSS 详情**（每条间隔 15–25s，这是风控红线）。
    跑 c5 约 1.5 分钟、c15 约 5–7 分钟，请勿并发跑多个。
  * bad_field / bad_count 在入参校验阶段就返回 400，**不会触达采集端**，随便跑。
"""

import json
import os
import sys
import time
import urllib.error
import urllib.request

BASE = os.environ.get("T115_BASE", "http://127.0.0.1:8080")  # 经网关；直连 admin-service 用 8085
TOKEN = os.environ.get("T115_TOKEN", "")

CASES = {
    # name: (body, 期望断言)
    "c5": (
        {"query": "Java", "city": "广州", "platform": "zhipin", "count": 5, "withDetail": True},
        {"status": 1, "fetched": 5, "min_jd": 1, "max_elapsed": 150},
    ),
    "c15": (
        {"query": "Java", "city": "广州", "platform": "zhipin", "count": 15, "withDetail": True},
        {"status": 1, "fetched": 15, "min_jd": 1, "min_elapsed": 300, "max_elapsed": 450},
    ),
    "plain": (
        {"query": "Java", "city": "广州", "platform": "zhipin", "count": 15, "withDetail": False},
        {"status": 1, "fetched": 15, "max_elapsed": 60},
    ),
    "bad_field": (
        {"query": "Java", "city": "广州", "platform": "zhipin", "targetCount": 15, "withDetail": False},
        {"expect_http_code": 400, "expect_text": "count"},
    ),
    "bad_count": (
        {"query": "Java", "city": "广州", "platform": "zhipin", "count": 0, "withDetail": False},
        {"expect_http_code": 400, "expect_text": "正整数"},
    ),
}

STATUS_TEXT = {0: "运行中", 1: "成功", 2: "失败", 3: "已停止"}


def call(method, path, body=None):
    url = BASE + path
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    if TOKEN:
        req.add_header("Authorization", TOKEN)
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "replace")
        try:
            return e.code, json.loads(raw)
        except json.JSONDecodeError:
            return e.code, {"raw": raw}


def fetch_task(task_id):
    _, payload = call("GET", "/api/admin/tasks")
    for row in payload.get("data") or []:
        if row.get("id") == task_id:
            return row
    return None


def main():
    case = sys.argv[1] if len(sys.argv) > 1 else "c5"
    if case not in CASES:
        print("可用用例：", ", ".join(CASES))
        return 2
    if not TOKEN:
        print("ERROR: 先设置环境变量 T115_TOKEN（完整 Authorization 头，含 'Bearer '）")
        return 2

    body, expect = CASES[case]
    print(f"[{case}] POST /api/admin/spider/start  body={json.dumps(body, ensure_ascii=False)}")
    started = time.time()
    http_code, payload = call("POST", "/api/admin/spider/start", body)
    print(f"  HTTP {http_code}  body.code={payload.get('code')}  message={payload.get('message')}")

    # ── 验收4：入参校验，不该有任何任务被创建 ─────────────────────────
    if "expect_http_code" in expect:
        ok = payload.get("code") == expect["expect_http_code"]
        text = str(payload.get("message") or "")
        if expect.get("expect_text") and expect["expect_text"] not in text:
            ok = False
        print(f"  期望 body.code={expect['expect_http_code']} 且消息含「{expect.get('expect_text','')}」"
              f" -> {'PASS' if ok else 'FAIL'}")
        return 0 if ok else 1

    if payload.get("code") != 200:
        print("  创建任务失败，后面的断言没有意义")
        return 1

    task_id = (payload.get("data") or {}).get("id")
    print(f"  taskId={task_id}，开始轮询（Ctrl+C 可中断，任务会继续在后台跑）")

    row = None
    deadline = started + 900
    while time.time() < deadline:
        time.sleep(5)
        row = fetch_task(task_id)
        if row is None:
            continue
        elapsed = time.time() - started
        print(f"  t={elapsed:6.1f}s status={STATUS_TEXT.get(row.get('status'), row.get('status'))}"
              f" fetched={row.get('fetched')} inserted={row.get('inserted')} with_jd={row.get('withJdCount')}")
        if row.get("status") in (1, 2, 3):
            break

    elapsed = time.time() - started
    print("\n===== 结果 =====")
    print(json.dumps(row, ensure_ascii=False, indent=2))

    ok = True
    if row.get("status") != expect["status"]:
        print(f"FAIL: status={row.get('status')}，期望 {expect['status']}")
        ok = False
    if expect.get("fetched") is not None and row.get("fetched") != expect["fetched"]:
        print(f"FAIL: fetched={row.get('fetched')}，期望 {expect['fetched']}")
        ok = False
    if expect.get("min_jd") is not None and (row.get("withJdCount") or 0) < expect["min_jd"]:
        print(f"FAIL: withJdCount={row.get('withJdCount')}，期望 >= {expect['min_jd']}")
        ok = False
    if expect.get("min_elapsed") is not None and elapsed < expect["min_elapsed"]:
        print(f"FAIL: 总耗时 {elapsed:.0f}s < {expect['min_elapsed']}s（分批没生效？）")
        ok = False
    if expect.get("max_elapsed") is not None and elapsed > expect["max_elapsed"]:
        print(f"FAIL: 总耗时 {elapsed:.0f}s > {expect['max_elapsed']}s")
        ok = False
    err = str(row.get("error_message") or "")
    if "Read timed out" in err or "I/O error" in err:
        print(f"FAIL: error_message 里还有 Spring 原文：{err}")
        ok = False

    print(f"\n总耗时 {elapsed:.1f}s -> {'全部通过' if ok else '有断言未通过'}")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
