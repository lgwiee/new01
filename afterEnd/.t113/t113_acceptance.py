"""T113 异步回填的验收驱动程序（零依赖，只用标准库）。

做三件事：
  1. POST 提交 → 记录"提交耗时"（必须远小于 1 秒）与 taskId；
  2. 每 2 秒 GET 一次进度 → 打印时间线，直到 status != running；
  3. 打印最终四态计数与耗时，供与同步结果逐项对比。

用法：
    python t113_acceptance.py submit  <token文件> '<json body>'
    python t113_acceptance.py poll    <token文件> <taskId>
    python t113_acceptance.py sync    <token文件> '<json body>'   # body 里带 "async": false
"""
import json
import sys
import time
import urllib.request

BASE = "http://127.0.0.1:18084"


def call(method, path, token, body=None, timeout=60):
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(BASE + path, data=data, method=method)
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Content-Type", "application/json")
    started = time.time()
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        payload = json.loads(resp.read().decode("utf-8"))
        return resp.status, payload, time.time() - started


def read_token(path):
    with open(path, encoding="utf-8") as f:
        return f.read().strip()


def main():
    action = sys.argv[1]
    token = read_token(sys.argv[2])

    if action == "submit":
        body = json.loads(sys.argv[3])
        status, payload, cost = call("POST", "/api/job/admin/jobs/backfill-jd", token, body)
        print(f"HTTP {status}  提交耗时 {cost * 1000:.0f}ms")
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return

    if action == "sync":
        body = json.loads(sys.argv[3])
        body["async"] = False
        status, payload, cost = call("POST", "/api/job/admin/jobs/backfill-jd", token, body, timeout=600)
        print(f"HTTP {status}  同步耗时 {cost:.1f}s")
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return

    if action == "poll":
        task_id = sys.argv[3]
        started = time.time()
        while True:
            status, payload, _ = call("GET", f"/api/job/admin/jobs/backfill-jd/{task_id}", token)
            data = payload.get("data") or {}
            elapsed = time.time() - started
            print(f"[{elapsed:5.1f}s] code={payload.get('code')} status={data.get('status')} "
                  f"done={data.get('done')}/{data.get('total')} updated={data.get('updated')} "
                  f"skipped={data.get('skipped')} notFound={data.get('notFound')} failed={data.get('failed')} "
                  f"search={data.get('searchCalls')} detail={data.get('detailCalls')} "
                  f"mode={data.get('detailMode')}", flush=True)
            if data.get("status") != "running":
                print("\n最终态：")
                print(json.dumps(data, ensure_ascii=False, indent=2))
                return
            time.sleep(2)
            if elapsed > 300:
                print("超过 300s 仍未结束，停止轮询")
                return


if __name__ == "__main__":
    main()
