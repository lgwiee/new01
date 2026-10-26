# T112 实测证据包（A：JD 增量更新 / B：存量批量补 JD）

> 采集端 live 采集当前不可用（`Bridge evaluate 失败: Inspected target navigated or closed`），
> 且详情请求 15~25s/次、消耗 BOSS 风控额度。本证据包用**零消耗**方式产出：
> 副本库 `smart_resume_t112` + 桩采集端 + 临时实例 18083。生产库只做只读取证。

## 0. 基线（生产库 smart_resume，status=1）

```
boss 371 条：有 JD 16，缺 355
zhilian 490：有 JD 27
liepin 599：有 JD 241
job 总行数 1465 ｜ spider_log 1466 ｜ source+title+company 重复组 52
id=64 Java开发工程师 / 深圳市生行科技 / 广州黄埔区 / jd_len=0
```

## 1. A 验收（判重命中补 JD）

请求（临时实例 18083 → 桩采集端 8001）：

```
POST /api/job/ingest
{"query":"Java开发工程师","city":"广州","count":1,"pages":1,
 "withDetail":true,"platform":"boss","source":"boss","delayMin":1,"delayMax":1}
```

响应：

```json
{"code":200,"message":"操作成功",
 "data":{"fetched":1,"inserted":0,"duplicated":0,"backfilled":1,"failed":0,"count":0,"withJd":0}}
```

库前后对比（副本库）：

```
              A 之前          A 之后
JOB_TOTAL     1465     →      1465      （不变）
SPIDER_LOG    1466     →      1466      （不变）
ID64_JD_LEN   0        →      249       jd_source=detail
ID64_LAST_SEEN 2026-10-22 11:48:38 → 2026-10-24 18:51:52
```

幂等（同一条再跑一次）：

```json
{"fetched":1,"inserted":0,"duplicated":1,"backfilled":0,"failed":0,"count":0,"withJd":0}
```

## 2. B 验收（存量批量）

```
POST /api/job/admin/jobs/backfill-jd
{"source":"boss","limit":10,"onlyMissing":true}
```

响应（耗时 2m44s，10 条串行、条间 15~25s）：

```json
{"requested":10,"updated":10,"skipped":0,"failed":0,
 "details":[{"id":30,"ok":true,"jdLen":249},…,{"id":39,"ok":true,"jdLen":249}]}
```

库前后对比：

```
JOB_TOTAL      1465 → 1465      （不变）
SPIDER_LOG     1466 → 1466      （不变）
BOSS_WITH_JD   16   → 27        （A 的 1 条 + B 的 10 条）
DUP_GROUPS     52   → 52        （不变）
id=30 last_seen_at 仍为 2026-10-22 11:48:38（B 不刷 last_seen_at，符合设计）
```

幂等（对已补过的 30/31 再点名回填）：

```json
{"requested":2,"updated":0,"skipped":2,"failed":0,
 "details":[{"id":30,"ok":false,"jdLen":249,"error":"已有 JD（249 字符），不覆盖"}, …]}
```

鉴权/入参：

```
无 token        → HTTP 401
求职者 token    → HTTP 403
{}（两者都没给）→ {"code":400,"message":"jobIds 与 source 至少给一个"}
```

## 3. 生产库 SQL 语义取证（ROLLBACK，数据零改动）

```sql
START TRANSACTION;
-- 按 source_url 补 id=64
UPDATE … WHERE source_url='…/89e17adbf5f5281d0nF82tm_ElFS.html' AND (jd_text IS NULL OR CHAR_LENGTH(jd_text)<80);
-- 首次 1 行；再跑一次 0 行（幂等）；对已有 JD 的行 0 行（不覆盖）
ROLLBACK;
-- 回滚后：id=64 jd_len=0，job 1465，spider_log 1466
```

## 4. 构建与测试

```
mvn -o -pl :job-service test   → Tests run: 5, Failures: 0, Errors: 0  BUILD SUCCESS
mvn -o -pl :job-service,:admin-service -am -DskipTests compile → OK
```

## 5. 复跑方式

```bash
# 1) 桩采集端（不碰外网）
python afterEnd/.t112/t112_stub_collector.py          # 127.0.0.1:8001

# 2) 临时实例（副本库，不注册 Nacos，Redis 指到空端口）
cd afterEnd && java -cp "job-service/target/classes;common/target/classes;$(cat job-service/target/cp.txt)" \
  com.smartrecruit.job.JobApplication --server.port=18083 \
  --spring.datasource.url="jdbc:mysql://localhost:3306/smart_resume_t112?...&characterEncoding=utf8" \
  --boss.api.base-url=http://127.0.0.1:8001 --spring.data.redis.port=6399 \
  --spring.cloud.nacos.discovery.enabled=false --spring.devtools.restart.enabled=false

# 3) token（项目自带脚本）
cd afterEnd/test-resume && python gen_token.py 54 admin 1

# 4) 跑 A / B（命令见上文）
```

真采集复验（等你恢复采集端后）：把临时实例的 `--boss.api.base-url` 指回
`http://127.0.0.1:8000`，或直接重启 8083/8085 用正式服务跑同样的两条请求。

---

# 附录：真实采集补充验收（2026-10-24 19:00–19:06，全部为真外网采集）

> 这一节替代「桩采集端」的证据形态：全部 jd_text 都来自真实平台响应，无任何合成文本。

## R1. 真实 BOSS 采集（with_detail=true，1 次详情）

```
POST /api/job/ingest  {"query":"Java开发工程师","city":"广州","count":1,"pages":1,
                       "withDetail":true,"platform":"boss","source":"boss"}
→ {"fetched":1,"inserted":1,"duplicated":0,"backfilled":0,"failed":0,"count":1,"withJd":1}
耗时 27.9s
```

说明：这次返回的第一条是「java开发工程师 / 陆丰市碣石镇碣码…」（不是 id=64），
所以走的是 **insert** 分支而非 A 分支；它证明了「真实 with_detail → 真 JD 落库」这段链路是通的
（新增 id=1529，jd_text=267 字符，jd_source=detail）。
**A 分支要求该 URL 已在 spider_log 里，这一跑不满足前提。**

## R2. BOSS 风控拦截（code 36）——本轮就此停止，未重试

```
POST /api/job/ingest  {"query":"Java开发工程师","city":"广州","count":2,...,"withDetail":true}
→ HTTP 409  {"detail":{"error":"ACCOUNT_RISK",
   "message":"BOSS 直聘风控拦截 (code 36): 您的账户存在异常行为.。
              当前浏览器模式: headless patchright。",
   "recovery_action":"立即停止所有采集，不要重试。用浏览器打开 zhipin.com 手动完成安全验证，
                      通常需等待数小时至一天；恢复后可用 boss login --cookie-source <浏览器> 免扫码重登"}}
```

- 拦截发生在**搜索**这一步（详情请求还没发出）。
- 拦截后**没有再发任何 BOSS 请求**（job 总数、id=64 的 jd_text/last_seen_at 均未变化：
  仍 0 字符 / `2026-10-22 11:48:38`）。
- 因此 **id=64 的真实验收未完成**，原因如实记录，不用假数据顶替。

## R3. A 分支的真实采集验收（改用智联：检索响应自带真 JD，零详情请求）

判重落点（真实搜索结果 ∩ 库内缺 JD 行）：id = 909 / 910 / 912 / 914 / 933 / 953，入库前均 `jd_text=0`。

```
POST /api/job/ingest  {"query":"Java开发工程师","city":"广州","count":15,"pages":1,
                       "withDetail":false,"platform":"zhilian","source":"zhilian"}
→ {"fetched":15,"inserted":9,"duplicated":0,"backfilled":6,"failed":0,"count":9,"withJd":9}
耗时 4.5s（智联无需逐条取详情）
```

库内结果（真 JD，非合成）：

| job.id | jd_text 长度 | jd_source | 正文开头（真实岗位描述） |
|---|---|---|---|
| 909  | 149 | detail | 岗位职责: 1. 负责金蝶苍穹平台的系统开发与功能实现 2. 参与软件模块的设计、编码及调试工作 |
| 910  | 479 | detail | 1、有身份认证系统相关项目经验优先。2、JAVA/J2EE专业基础扎实…掌握Spring、Spring |
| 912  | 660 | detail | 【岗位职责】1、使用AI编程工具，快速开发并交付业务项目；2、熟练使用MySQL、 |
| 914  | 508 | detail | 岗位概述 1. 关键应用系统PCS系统等2nd Level Support；2. 本地开发系统如Reportin |
| 933  | 503 | detail | 工作职责 1. 协助后端开发团队完成HR SaaS相关业务模块的代码开发、接口联调与功能测试 |
| 953  | 420 | detail | 岗位职责：1、负责系统开发编码、单元测试、开发集成测试及代码检查；2、参与系统数据访问模型 |

## R4. 幂等重跑（同参数，证明 A 不插行、不覆盖）

```
POST /api/job/ingest（参数完全相同）
→ {"fetched":15,"inserted":0,"duplicated":15,"backfilled":0,"failed":0,"count":0,"withJd":0}
```

| 指标 | 重跑前 | 重跑后 |
|---|---|---|
| job 总行数 | 1475 | **1475** |
| spider_log 行数 | 1476 | **1476** |
| 智联有 JD(≥80) | 42 | **42** |
| 上述 6 行 jd_text 长度 | 149/479/660/508/503/420 | **不变** |

## R5. 真实采集带来的数据增量（如实记账）

| 指标 | 起始 | 现在 | 变化来源 |
|---|---|---|---|
| job 总行数 | 1465 | 1475 | +1 = R1 的新增 BOSS 岗位（id=1529）；+9 = R3 的智联新岗位（id=1530–1538） |
| spider_log | 1466 | 1476 | 同上（每插一行加一条） |
| boss 有 JD | 16 | 17 | 只有 id=1529 新增 |
| zhilian 有 JD | 27 | 42 | 6 条 A 回填 + 9 条新增自带 JD |
| 重复组(同 source+title+company) | 52 | 54 | 两条 智联 同岗不同 URL：`Java开发工程师/广州月几科技`(911,1532)、`Java 后端开发工程师/广州月几科技`(959,1538) |

重复组 +2 来自**判重键只看 source_url** 这个既有缺陷（工单背景里你自己测出的 52 组同源），
不是 T112 引入的：A 分支在 R4 已证明 0 新增。
如需回到 1465/52 的干净基线，可按 id 列表删除（幂等、可先 SELECT 核对）：
`id IN (1529,1530..1538)` 及其 spider_log 同 url 行 —— 但这些都是真实在招岗位，
明天日常采集还会再采回来，建议保留。

## R6. BOSS 恢复后复验 id=64 的最小命令

```bash
# ① 先不带详情定位 id=64 在结果里排第几位（1 次检索，0 次详情）
curl -s "http://127.0.0.1:8000/api/jobs/search?query=Java%E5%BC%80%E5%8F%91%E5%B7%A5%E7%A8%8B%E5%B8%88&city=%E5%B9%BF%E5%B7%9E&count=15&pages=1&with_detail=false&platform=zhipin"
#   找到 source_url 含 89e17adbf5f5281d0nF82tm_ElFS 的下标 N

# ② 用 count=N+1 打详情（只会为前 N+1 条各打 1 次详情）
curl -X POST http://127.0.0.1:8083/api/job/ingest -H "Authorization: Bearer <admin>" \
  -H "Content-Type: application/json" \
  -d '{"query":"Java开发工程师","city":"广州","count":<N+1>,"pages":1,"withDetail":true,"platform":"boss","source":"boss"}'
#   预期 backfilled=1，job 总行数不变，spider_log 行数不变
```
