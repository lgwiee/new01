#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""对拍：前端「能力清单页」的数据 与 MCP Server 的 TOOLS 是否一致（防漂移）。

两类不一致都会报警：
  1. 名字集合不同（前端多/少一个工具）
  2. 权限级别不同（server 里是 read，页面上不能写成 write）

用法：
    python tools/mcp_server/verify_capabilities.py
"""
import importlib.util
import json
import os
import re
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.join(HERE, "tsg_mcp_server.py")
REPO = os.path.dirname(os.path.dirname(HERE))
CAPS = os.path.join(REPO, "frontEnd", "src", "utils", "capabilities.js")


def load_server_tools():
    spec = importlib.util.spec_from_file_location("tsg_mcp_server", SERVER)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return {t["name"]: t.get("permission", "read") for t in mod.TOOLS}


def load_front_tools():
    if not os.path.exists(CAPS):
        return None
    code = ("import('file:///%s').then(m => process.stdout.write(JSON.stringify(m.MCP_TOOLS || [])))"
            % CAPS.replace("\\", "/"))
    out = subprocess.run(["node", "-e", code], capture_output=True, timeout=30)
    out = subprocess.CompletedProcess(out.args, out.returncode,
                                       out.stdout.decode("utf-8", "replace"),
                                       out.stderr.decode("utf-8", "replace"))
    if out.returncode != 0:
        raise RuntimeError("node 读取 capabilities.js 失败：%s" % out.stderr.strip()[:200])
    return {t["name"]: t.get("permission", "?") for t in json.loads(out.stdout)}


def main():
    server = load_server_tools()
    front = load_front_tools()
    if front is None:
        print("FAIL: 找不到 %s（能力清单页还没做？）" % CAPS)
        return 1
    ok = True
    missing = sorted(set(server) - set(front))
    extra = sorted(set(front) - set(server))
    if missing:
        ok = False
        print("FAIL: 页面缺少工具 %s" % missing)
    if extra:
        ok = False
        print("FAIL: 页面多出服务端没有的工具 %s" % extra)
    for name in sorted(set(server) & set(front)):
        if server[name] != front[name]:
            ok = False
            print("FAIL: %s 权限不一致 server=%s page=%s" % (name, server[name], front[name]))
    if ok:
        print("OK: %d 个工具，名字与权限完全一致（%s）" % (len(server), ", ".join(sorted(server))))
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
