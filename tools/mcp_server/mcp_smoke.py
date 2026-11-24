#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""MCP 冒烟测试：用真实 stdio 子进程跑 initialize → tools/list → tools/call ×3。

这是"能当 MCP 用"的最小证据：走的是和宿主（Claude Code / DSH）完全一样的 stdio 协议，
不是直接 import 函数调一遍。
"""
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.join(HERE, "tsg_mcp_server.py")


def send(p, obj):
    p.stdin.write((json.dumps(obj, ensure_ascii=False) + "\n").encode("utf-8"))
    p.stdin.flush()


def recv(p):
    line = p.stdout.readline()
    if not line:
        raise RuntimeError("server 关闭了 stdout")
    return json.loads(line.decode("utf-8"))


def main():
    p = subprocess.Popen([sys.executable, "-u", SERVER],
                         stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                         stderr=subprocess.PIPE, env=dict(os.environ, PYTHONIOENCODING="utf-8"))
    ok = 0

    send(p, {"jsonrpc": "2.0", "id": 1, "method": "initialize",
             "params": {"protocolVersion": "2025-06-18", "capabilities": {},
                        "clientInfo": {"name": "smoke", "version": "1"}}})
    r = recv(p)
    info = r["result"]
    print("[1] initialize → protocol=%s server=%s" % (info["protocolVersion"], info["serverInfo"]["name"]))
    ok += 1

    send(p, {"jsonrpc": "2.0", "method": "notifications/initialized"})

    send(p, {"jsonrpc": "2.0", "id": 2, "method": "tools/list"})
    r = recv(p)
    tools = r["result"]["tools"]
    print("[2] tools/list → %d 个：%s" % (len(tools), ", ".join(t["name"] for t in tools)))
    ok += 1

    calls = [
        ("job_search", {"keyword": "Java", "city": "广州", "limit": 3}),
        ("resume_diagnose", {"resumeId": 1, "jobId": 81}),
        ("question_pick", {"tag": "索引", "count": 3}),
    ]
    for i, (name, args) in enumerate(calls, start=3):
        send(p, {"jsonrpc": "2.0", "id": i, "method": "tools/call",
                 "params": {"name": name, "arguments": args}})
        r = recv(p)
        res = r["result"]
        text = res["content"][0]["text"]
        bad = res.get("isError")
        print("[%d] tools/call %-16s isError=%-5s → %s" % (i, name, bad, text[:180].replace("\n", " ")))
        if not bad:
            ok += 1

    p.stdin.close()
    p.wait(timeout=10)
    err = p.stderr.read().decode("utf-8", "ignore").strip()
    if err:
        print("[stderr]", err.splitlines()[0][:160])
    print("\n结果：%d/5 通过" % ok)
    return 0 if ok == 5 else 1


if __name__ == "__main__":
    sys.exit(main())
