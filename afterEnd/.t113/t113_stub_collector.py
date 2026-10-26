"""T113 验收用桩采集端（零成本，不碰真 BOSS）。

只做三件事：
  1. 冒充 FastAPI 的 /openapi.json，并**声明** /api/jobs/detail 存在
     —— 这是 Java 侧"能力探测"的输入（探测走 openapi.json，不消耗任何采集额度）；
  2. /api/jobs/search：一次返回一页 15 条，其中含 3 个真实目标（id 30 / 33 / 36）；
     另外 2 个目标（id 31 / 35）故意不出现 ⇒ 用来验证 notFound 的计数口径；
  3. /api/jobs/detail：按 security_id 返回 JD 正文。

延迟按实测口径模拟（见 api_server.py 注释）：
  - 一次搜索约 1.2s（单页无翻页等待）；
  - 一次详情约 3s（2026-10-23 实测"换新会话后单条 3s 正常"）。
**详情之间的 15~25s 间隔不在这里 sleep** —— 那一段由 Java 侧的 DetailPacer 负责，
桩要是也 sleep 就变成双倍间隔，测出来的耗时就不是产品的耗时了。

用法：python t113_stub_collector.py    # 127.0.0.1:8001
"""
import json
import sys
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse

PORT = 8001
LOG = "t113_stub_requests.log"

# 三个真实目标（来自副本库 smart_resume_t113，source=boss 缺 JD 的前 5 条）
TARGETS = {
    "00514afaee09b5fc0nJ93dq_EFVZ": 30,
    "33357c76dabba1da0nVz2tm-E1NS": 33,
    "49d94c6f6e951c210nN53d--FFtX": 36,
}
# 故意漏掉的两条（31 / 35）—— 桩里完全不出现
MISSING = {
    "3dc16accf051334203N_39-5FVtW": 31,
    "584284f8248b63670nN53Ny9GFRQ": 35,
}

JD_TEXT = (
    "岗位职责：\n"
    "1、负责公司核心业务系统的后端设计与开发，参与需求评审与技术方案输出；\n"
    "2、负责接口性能优化与线上问题排查，保障系统稳定运行；\n"
    "3、参与数据采集链路的实现与清洗规则的维护，配合前端完成接口联调。\n"
    "任职要求：\n"
    "1、熟悉 Java 基础与 Spring Boot / Spring Cloud，了解 MyBatis 等持久层框架；\n"
    "2、熟悉 MySQL 索引与常见 SQL 优化手段，了解 Redis 缓存使用场景；\n"
    "3、有良好的编码习惯与文档意识，能独立定位并解决线上问题。"
)


def sid_for(job_id: str) -> str:
    """security_id 是约 200 字符的加密串，这里用可逆的假串代替（只要求非空且唯一）。"""
    return "SEC-" + job_id + "-" + "X" * 160


def job_id_from_sid(sid: str) -> str:
    return sid[len("SEC-"):-len("-" + "X" * 160)]


def make_item(job_id: str, title: str, company: str) -> dict:
    return {
        "job_id": job_id,
        "title": title,
        "company": company,
        "salary": "10-15K",
        "city": "长沙",
        "district": "",
        "experience": "1-3年",
        "education": "本科",
        "security_id": sid_for(job_id),
        "source": "boss",
        "source_url": "https://www.zhipin.com/job_detail/" + job_id + ".html",
        "raw_text": "{}",
    }


# 标题搜索的返回页：3 个目标分散在第 1 / 4 / 9 位，中间夹无关岗位
PAGE = [
    make_item("00514afaee09b5fc0nJ93dq_EFVZ", "Java/C/C++/Python/前端/测试（0经验可投）", "外企德科数字"),
    make_item("noise-aaaa0001", "Python 后端开发", "某电商"),
    make_item("noise-aaaa0002", "前端开发工程师", "某教育"),
    make_item("33357c76dabba1da0nVz2tm-E1NS", "Java开发（公积金全额/周末双休）", "博彦科技"),
    make_item("noise-aaaa0003", "测试工程师", "某银行外包"),
    make_item("noise-aaaa0004", "C++ 开发工程师", "某芯片公司"),
    make_item("noise-aaaa0005", "算法工程师", "某 AI 公司"),
    make_item("noise-aaaa0006", "运维开发", "某云厂商"),
    make_item("49d94c6f6e951c210nN53d--FFtX", "Java", "瑞龙公司"),
    make_item("noise-aaaa0007", "Go 后端开发", "某支付公司"),
    make_item("noise-aaaa0008", "Java 实习生", "某创业公司"),
    make_item("noise-aaaa0009", "数据开发", "某物流"),
    make_item("noise-aaaa0010", "安卓开发", "某手机厂"),
    make_item("noise-aaaa0011", "PHP 开发", "某建站公司"),
    make_item("noise-aaaa0012", "嵌入式开发", "某硬件公司"),
]

# 公司名搜索的返回页：只给噪音，不含剩下的两条目标 ⇒ 它们会被判 notFound
PAGE_BY_COMPANY = [
    make_item("noise-bbbb0001", "Java 开发", "另一家公司"),
    make_item("noise-bbbb0002", "后端开发", "另一家公司2"),
]


def log(line: str) -> None:
    stamp = time.strftime("%H:%M:%S")
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(f"{stamp} {line}\n")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _send(self, obj, status=200):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        parsed = urlparse(self.path)
        qs = parse_qs(parsed.query)

        if parsed.path == "/health":
            return self._send({"status": "ok", "service": "t113-stub"})

        # 能力探测走这里：Java 只看 paths 里有没有 /api/jobs/detail
        if parsed.path == "/openapi.json":
            return self._send({
                "openapi": "3.1.0",
                "info": {"title": "T113 Stub", "version": "1.0.0"},
                "paths": {
                    "/api/jobs/search": {"get": {}},
                    "/api/jobs/detail": {"get": {}},
                    "/health": {"get": {}},
                },
            })

        if parsed.path == "/api/jobs/detail":
            sid = (qs.get("security_id") or [""])[0]
            try:
                job_id = job_id_from_sid(sid)
            except Exception:
                return self._send({"ok": False, "command": "detail", "data": None,
                                   "error": {"code": "BAD_SID", "message": "security_id 不合法"}}, 400)
            # 实测单条详情约 3s，这里如实模拟（不含 15~25s 间隔 —— 那由 Java 侧负责）
            time.sleep(3.0)
            log(f"detail security_id={sid[:18]}… job_id={job_id}")
            return self._send({
                "ok": True,
                "command": "detail",
                "data": {"security_id": sid, "description": JD_TEXT,
                         "jd_source": "detail", "length": len(JD_TEXT)},
                "error": None,
            })

        if parsed.path == "/api/jobs/search":
            query = (qs.get("query") or [""])[0]
            count = int((qs.get("count") or ["15"])[0])
            with_detail = (qs.get("with_detail") or ["false"])[0]
            city = (qs.get("city") or [""])[0]
            time.sleep(1.2)  # 实测单页约 1.2s
            # 注意：不能用 "Java/C/C++" 做精确子串判断 —— 标题里的 '+' 经过
            # URL query 解码后会变成空格（第一次实测就踩到了：拿到的是
            # 'Java/C/C  /Python/…'）。用 "Java" 这个短标记判断更稳。
            is_title_query = "Java" in query
            data = [dict(x) for x in (PAGE if is_title_query else PAGE_BY_COMPANY)[:count]]
            if with_detail == "true":
                # 只有降级路径（采集端不支持 per_id）才会用到；T113 的正路径不该走到这里。
                # 这里如实模拟采集端的语义：给**前 count 条**都补上正文。
                for item in data:
                    item["description"] = JD_TEXT
                    item["jd_source"] = "detail"
            log(f"search query={query!r} city={city!r} count={count} with_detail={with_detail} -> {len(data)} 条")
            return self._send({
                "ok": True,
                "command": "search",
                "data": data,
                "pagination": {"page": 1, "pages": 1, "count": len(data),
                               "fetched": len(data), "has_more": False},
                "error": None,
            })

        return self._send({"ok": False, "error": "not found"}, 404)

    def log_message(self, fmt, *args):
        pass  # 关掉默认的 stderr 日志，我们只记 LOG 文件


if __name__ == "__main__":
    open(LOG, "a", encoding="utf-8").close()
    print(f"T113 stub collector on http://127.0.0.1:{PORT}  (log: {LOG})", flush=True)
    try:
        HTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
    except KeyboardInterrupt:
        sys.exit(0)
