"""T112 验收用的采集端桩（stub）：只在本机 8001 端口模拟 /api/jobs/search。

为什么要桩：
  真采集端当前报 "Bridge evaluate 失败: Inspected target navigated or closed"
  （浏览器 bridge 目标被关掉），且每次详情请求要 15~25s 并消耗 BOSS 账号风控额度。
  本桩不碰任何外部网络，只复现采集端的**响应结构**与 with_detail 语义：
    - with_detail=false：列表形态，description 为空（BOSS 列表本来就不带 JD）；
    - with_detail=true ：前 detail_limit（或 count）条带上 description（模拟逐条详情）。
  这样 Java 侧"定位 → 详情 → 写库"整条链路都能被测到，而不消耗任何额度。

用法：
  python t112_stub_collector.py            # 监听 127.0.0.1:8001
fixture 由 smart_resume_t112 里的 job 行生成（真 URL、真标题、真城市），
这样 Java 侧按 source_url 对暗号的逻辑是真的在工作，不是靠巧合。
"""
import json
import os
import random
import subprocess
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

MYSQL = r"C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe"
DB = "smart_resume_t112"
PORT = 8001
LOG_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "t112_stub_requests.log")

JD_TEMPLATE = (
    "岗位职责：\n"
    "1、负责公司核心业务系统的后端设计与开发，参与需求评审与技术方案输出；\n"
    "2、负责接口性能优化与线上问题排查，保障服务稳定性；\n"
    "3、参与数据采集链路的清洗规则与入库流程建设；\n"
    "4、与前端、测试协作完成版本迭代。\n"
    "任职要求：\n"
    "1、熟悉 Java 基础与 Spring Boot / Spring Cloud 体系，理解 JVM 内存模型；\n"
    "2、熟悉 MySQL 索引与 SQL 调优，了解 Redis 常见使用场景；\n"
    "3、有微服务、消息队列实践经验者优先；\n"
    "4、具备良好的沟通能力与责任心。"
)


def fetch_rows(limit=12):
    """从副本库取若干条「没有 JD 的 boss 岗位」，id=64 排第一（验收点名的样本）。"""
    sql = (
        "SELECT id, title, company_name, city, source_url FROM job "
        "WHERE source='boss' AND (jd_text IS NULL OR CHAR_LENGTH(jd_text) < 80) "
        f"ORDER BY (id=64) DESC, id LIMIT {limit}"
    )
    out = subprocess.run(
        [MYSQL, "--default-character-set=utf8mb4", "-uroot", "-p123456", "-N", "-B", DB, "-e", sql],
        capture_output=True,
    )
    rows = []
    for line in out.stdout.decode("utf-8", "replace").splitlines():
        parts = line.split("\t")
        if len(parts) < 5:
            continue
        rows.append({
            "job_id": parts[0],
            "title": parts[1],
            "company": parts[2],
            "city": parts[3],
            "source_url": parts[4],
        })
    return rows


FIXTURE = fetch_rows()


def log(line):
    with open(LOG_PATH, "a", encoding="utf-8") as fh:
        fh.write(line + "\n")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):  # noqa: N802
        parsed = urlparse(self.path)
        if parsed.path == "/health":
            self._json({"status": "ok", "service": "t112-stub"})
            return
        if parsed.path != "/api/jobs/search":
            self._json({"detail": "not found"}, status=404)
            return

        qs = parse_qs(parsed.query)
        query = (qs.get("query") or [""])[0]
        city = (qs.get("city") or [""])[0]
        count = int((qs.get("count") or ["15"])[0])
        with_detail = (qs.get("with_detail") or ["false"])[0].lower() == "true"
        detail_limit = int((qs.get("detail_limit") or ["0"])[0])

        rows = FIXTURE[:count]
        # 采集端口径：detail_limit<=0 时等于本页条数
        limit = detail_limit if detail_limit > 0 else len(rows)
        items = []
        for idx, row in enumerate(rows):
            item = dict(row)
            item.update({
                "salary": "10-20K",
                "experience": "1-3年",
                "education": "本科",
                "skills": ["Java", "Spring Boot", "MySQL"],
                "welfare": ["五险一金", "双休"],
                "industry": "互联网",
                "scale": "100-499人",
                "stage": "A轮",
                "boss_name": "李女士",
                "source": "boss",
                "raw_text": json.dumps({"jobName": row["title"]}, ensure_ascii=False),
            })
            if with_detail and idx < limit:
                item["description"] = JD_TEMPLATE
            items.append(item)

        log(time.strftime("%H:%M:%S")
            + f" query={query} city={city} count={count} with_detail={with_detail}"
            + f" detail_limit={detail_limit} -> {len(items)} 条, 带正文 "
            + str(sum(1 for i in items if i.get("description"))))

        self._json({"ok": True, "data": items})

    def _json(self, payload, status=200):
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):  # 静音默认访问日志
        return


if __name__ == "__main__":
    if len(FIXTURE) == 0:
        print("fixture 为空：副本库 smart_resume_t112 里没有缺 JD 的 boss 岗位", file=sys.stderr)
        sys.exit(1)
    open(LOG_PATH, "w", encoding="utf-8").close()
    print(f"stub 就绪：{len(FIXTURE)} 条 fixture，首条 id={FIXTURE[0]['job_id']} "
          f"{FIXTURE[0]['title']} / {FIXTURE[0]['city']}")
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
