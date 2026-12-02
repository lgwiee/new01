#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""TSG 智能招聘系统 · MCP Server（零依赖，stdio JSON-RPC 2.0）

为什么手写而不装 mcp SDK：
  - 本机离线环境装不了 PyPI 包；MCP 的 stdio 传输就是「一行一条 JSON-RPC」，协议面很小；
  - 手写能让"它到底做了什么"完全可读，答辩时打开源码就能讲。

暴露 3 个只读工具（对应我们已有的 REST 能力）：
  job_search        岗位检索（关键词/城市/省/发布时间窗）
  resume_diagnose   简历诊断（JD 技能覆盖率）
  question_pick     面试题库抽题（按标签/方向）

配置（环境变量）：
  TSG_API_BASE     默认 http://127.0.0.1:8080
  TSG_MCP_EMAIL / TSG_MCP_PASSWORD   用于换 JWT（默认用演示账号）
  TSG_MCP_READONLY 设为 0 时未来才允许挂写工具（当前所有工具都是只读）

启动（宿主里注册 stdio MCP）：
  python E:/TSG/final-project-training/tools/mcp_server/tsg_mcp_server.py

协议实现范围：initialize / notifications/initialized / tools/list / tools/call / ping
"""
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("TSG_API_BASE", "http://127.0.0.1:8080").rstrip("/")
EMAIL = os.environ.get("TSG_MCP_EMAIL", "admin_demo@example.com")
PASSWORD = os.environ.get("TSG_MCP_PASSWORD", "Demo12345")
PROTOCOL_VERSION = "2025-06-18"
SERVER_INFO = {"name": "tsg-job-mcp", "version": "1.0.0"}

# 只读工具清单：名字 → (描述, 入参 schema, 权限级别)
TOOLS = [
    {
        "name": "job_search",
        "description": "在智能招聘系统里检索在招岗位（只读）。支持关键词、城市、省份、发布时间窗口；"
                       "返回岗位标题/公司/城市/薪资/来源/发布时间与总数。",
        "permission": "read",
        "inputSchema": {
            "type": "object",
            "properties": {
                "keyword": {"type": "string", "description": "岗位关键词，如 Java、前端"},
                "city": {"type": "string", "description": "城市名（前缀匹配），如 广州"},
                "province": {"type": "string", "description": "省级行政区全称，如 广东省"},
                "publishedWithinDays": {"type": "integer", "enum": [7, 14, 30],
                                        "description": "只看最近 N 天发布的岗位"},
                "limit": {"type": "integer", "minimum": 1, "maximum": 50, "default": 10},
            },
            "additionalProperties": False,
        },
    },
    {
        "name": "resume_diagnose",
        "description": "诊断某份简历与某个岗位的技能覆盖率（只读）。返回 coverage(0~1 或 null)、"
                       "已命中技能、缺失技能；岗位无技能数据时 coverage=null 且 reason=no_job_skill。",
        "permission": "read",
        "inputSchema": {
            "type": "object",
            "properties": {
                "resumeId": {"type": "integer", "description": "简历 ID"},
                "jobId": {"type": "integer", "description": "岗位 ID"},
            },
            "required": ["resumeId", "jobId"],
            "additionalProperties": False,
        },
    },
    {
        "name": "question_pick",
        "description": "从面试题库里抽题（只读）。可按标签关键词或方向过滤，返回题干/方向/难度/标签。",
        "permission": "read",
        "inputSchema": {
            "type": "object",
            "properties": {
                "tag": {"type": "string", "description": "标签关键词，如 索引、Redis"},
                "direction": {"type": "string", "description": "方向，如 DATABASE、JAVA"},
                "count": {"type": "integer", "minimum": 1, "maximum": 20, "default": 5},
            },
            "additionalProperties": False,
        },
    },
]

_token = {"value": None}


def _request(method, path, body=None, token=None):
    url = BASE + path
    data = None
    headers = {"Accept": "application/json"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))  # 本机调用，绕过系统代理
    try:
        with opener.open(req, timeout=30) as r:
            return json.loads(r.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode("utf-8"))
        except Exception:
            raise RuntimeError("HTTP %s: %s" % (e.code, e.reason))


def _login():
    r = _request("POST", "/api/user/login", {"email": EMAIL, "password": PASSWORD})
    if r.get("code") != 200 or not (r.get("data") or {}).get("token"):
        raise RuntimeError("登录失败：%s" % r.get("message"))
    _token["value"] = r["data"]["token"]
    return _token["value"]


def _get(path, params=None):
    if params:
        clean = {k: v for k, v in params.items() if v is not None and v != ""}
        if clean:
            path = path + "?" + urllib.parse.urlencode(clean)
    tok = _token["value"] or _login()
    r = _request("GET", path, token=tok)
    if r.get("code") in (401, 403):  # token 过期 → 重登一次
        tok = _login()
        r = _request("GET", path, token=tok)
    return r


# ---------------- 工具实现 ----------------

def tool_job_search(args):
    limit = int(args.get("limit") or 10)
    page = _get("/api/job/list", {
        "keyword": args.get("keyword"),
        "city": args.get("city"),
        "province": args.get("province"),
        "publishedWithinDays": args.get("publishedWithinDays"),
        "page": 1,
        "size": max(1, min(limit, 50)),
    })
    if page.get("code") != 200:
        raise RuntimeError("检索失败：%s" % page.get("message"))
    d = page.get("data") or {}
    items = [{
        "id": j.get("id"),
        "title": j.get("title"),
        "company": j.get("companyName"),
        "city": j.get("city"),
        "salary": j.get("salaryRange"),
        "source": j.get("source"),
        "publishedAt": j.get("publishedAt"),
        "credibilityLevel": j.get("credibilityLevel"),
    } for j in (d.get("records") or [])]
    text = "共 %s 条（本页 %d 条）%s" % (
        d.get("total"), len(items),
        "；其中标题命中 %s 条、仅内容命中 %s 条" % (d.get("titleHitCount"), d.get("contentOnlyCount"))
        if d.get("titleHitCount") is not None else "")
    return {"items": items, "total": d.get("total"), "summary": text}


def tool_resume_diagnose(args):
    r = _get("/api/match/diagnose", {"resumeId": args["resumeId"], "jobId": args["jobId"]})
    if r.get("code") != 200:
        msg = r.get("message") or ""
        if "权限" in msg:
            raise RuntimeError("诊断失败：该简历不属于当前 MCP 账号（%s）。"
                               "换账号可设环境变量 TSG_MCP_EMAIL / TSG_MCP_PASSWORD。" % EMAIL)
        raise RuntimeError("诊断失败：%s" % msg)
    d = r.get("data") or {}
    hit = [s.get("name") for s in (d.get("hitSkills") or [])]
    miss = [s.get("name") for s in (d.get("missingSkills") or [])]
    if d.get("coverage") is None:
        summary = "覆盖率未知（reason=%s）：该岗位没有技能标签，无法诊断" % d.get("reason")
    else:
        summary = "覆盖率 %.0f%%：命中 %d 项 %s；缺失 %d 项 %s" % (
            d["coverage"] * 100, len(hit), "、".join(hit[:5]) or "-",
            len(miss), "、".join(miss[:5]) or "-")
    return {"coverage": d.get("coverage"), "reason": d.get("reason"),
            "hitSkills": hit, "missingSkills": miss,
            "advice": d.get("advice") or [], "summary": summary}


def tool_question_pick(args):
    count = int(args.get("count") or 5)
    r = _get("/api/question", {"page": 1, "size": 50})
    if r.get("code") != 200:
        raise RuntimeError("取题失败：%s" % r.get("message"))
    recs = (r.get("data") or {}).get("records") or []
    tag = (args.get("tag") or "").strip().lower()
    direction = (args.get("direction") or "").strip().upper()
    out = []
    for q in recs:
        tags = (q.get("tags") or "").lower()
        if tag and tag not in tags and tag not in (q.get("question") or "").lower():
            continue
        if direction and (q.get("direction") or "").upper() != direction:
            continue
        out.append({"id": q.get("id"), "question": q.get("question"),
                    "direction": q.get("directionLabel") or q.get("direction"),
                    "difficulty": q.get("difficultyLabel") or q.get("difficulty"),
                    "tags": q.get("tags"), "hasOptions": q.get("hasOptions")})
        if len(out) >= count:
            break
    return {"items": out, "matched": len(out),
            "summary": "匹配 %d 题（题库共 %s 题）" % (len(out), (r.get("data") or {}).get("total"))}


HANDLERS = {
    "job_search": tool_job_search,
    "resume_diagnose": tool_resume_diagnose,
    "question_pick": tool_question_pick,
}


# ---------------- JSON-RPC ----------------

def reply(msg_id, result):
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": msg_id, "result": result}, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def reply_error(msg_id, code, message):
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": msg_id,
                                 "error": {"code": code, "message": message}}, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def handle(req):
    method = req.get("method")
    msg_id = req.get("id")
    params = req.get("params") or {}

    if method == "initialize":
        return reply(msg_id, {
            "protocolVersion": PROTOCOL_VERSION,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": SERVER_INFO,
            "instructions": "TSG 智能招聘系统的只读能力：岗位检索 / 简历诊断 / 题库抽题。"
                            "所有工具都是只读，不会写入任何数据。",
        })
    if method in ("notifications/initialized", "notifications/cancelled"):
        return  # 通知无响应
    if method == "ping":
        return reply(msg_id, {})
    if method == "tools/list":
        return reply(msg_id, {"tools": [
            {"name": t["name"], "description": t["description"], "inputSchema": t["inputSchema"]}
            for t in TOOLS
        ]})
    if method == "tools/call":
        name = params.get("name")
        args = params.get("arguments") or {}
        fn = HANDLERS.get(name)
        if not fn:
            return reply_error(msg_id, -32602, "未知工具：%s" % name)
        try:
            data = fn(args)
            return reply(msg_id, {
                "content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False)}],
                "isError": False,
            })
        except Exception as e:
            return reply(msg_id, {
                "content": [{"type": "text", "text": "工具执行失败：%s" % e}],
                "isError": True,
            })
    return reply_error(msg_id, -32601, "不支持的方法：%s" % method)


def main():
    sys.stderr.write("[tsg-mcp] ready, base=%s, tools=%s\n" %
                     (BASE, ",".join(t["name"] for t in TOOLS)))
    sys.stderr.flush()
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except json.JSONDecodeError as e:
            reply_error(None, -32700, "JSON 解析失败: %s" % e)
            continue
        if isinstance(req, list):  # 批量
            for one in req:
                handle(one)
        else:
            handle(req)


if __name__ == "__main__":
    main()
