# T113 实测证据包（backfill 太慢：按批次搜索 + 异步化）

> 采集端 live 采集当前不可用（T112 已知：`Bridge evaluate 失败`，且 2026-10-24 起账号吃过 code 36）。
> 本证据包全部走**零消耗**路径：副本库 `smart_resume_t113` + 桩采集端 `:8001` + 临时实例 `:18084`。
> 生产库只做只读取证，**零改动**（见 §6）。真实采集一条都没发。

## 1. 改动清单

| 文件 | 类型 | 作用 |
|---|---|---|
| `job-service/.../service/impl/JobIngestServiceImpl.java` | 重写 T112/B 段 | 批量定位（每批 ≤2 次搜索）+ 只给目标打详情 + 异步编排 |
| `job-service/.../service/impl/JdLocateIndex.java` | 新增 | 整页索引：`job_id → (position, item)`，URL 归一化兜底 |
| `job-service/.../service/impl/JdBackfillTaskRegistry.java` | 新增 | 内存任务登记处（最多 20 个，淘汰最老） |
| `job-service/.../service/impl/DetailPacer.java` | 新增 | 详情间隔 15~25s，可被单测 mock 后断言"间隔了几次" |
| `job-service/.../dto/JdBackfillSubmitResponse.java` | 新增 | 202 回执 `{taskId,total,status,pollUrl}` |
| `job-service/.../dto/JdBackfillTaskStatus.java` | 新增 | 进度快照 `{status,done,updated,skipped,notFound,failed,items[]}` |
| `job-service/.../dto/BossDetailResponse.java` | 新增 | 采集端 `/api/jobs/detail` 的信封 |
| `job-service/.../dto/JdBackfillResponse.java` | 改 | 加 `notFound`、`detailMode`、`searchCalls`、`detailCalls`、`note`；Detail 加 `result` 四态 |
| `job-service/.../client/BossApiClient.java` | 改 | 加 `supportsPerIdDetail()`（探测 openapi.json）与 `detailBySecurityId()` |
| `job-service/.../controller/JobJdBackfillController.java` | 改 | POST 回 **202**；新增 `GET /{taskId}`；`"async":false` 走同步 |
| `job-service/.../config/SecurityConfig.java` | 改 | 新增 `GET /api/job/admin/jobs/backfill-jd/*` 的 admin-only 规则 |
| `admin-service/.../client/JobJdBackfillClient.java` | 改 | 加 GET；POST 改 `ResponseEntity` 以透传 202 |
| `admin-service/.../controller/AdminJobBackfillController.java` | 改 | 加 `GET /api/admin/jobs/backfill-jd/{taskId}` |
| `frontEnd/src/api/admin.js` | 改 | 加 `submitJdBackfill` / `getJdBackfillTask` |
| `frontEnd/src/views/admin/SpiderControl.vue` | 改 | 新增「存量 JD 回填」卡 + 2 秒轮询 + 进度条 + 逐条明细 |
| `E:\SHUJV\demo\boss-agent-cli\api_server.py` | 改（另一仓） | 新增 `GET /api/jobs/detail?security_id=`，复用 `_fetch_boss_jd` |

改前备份：所有改动文件同级 `.bak-t113`（9 个）+ 采集端 `api_server.py.bak-t113`。**未 commit。**

## 2. 异步验收（`POST {source:boss,limit:5,onlyMissing:true}`）

```
HTTP 202  提交耗时 72ms
{"code":200,"data":{"taskId":"8530ecb5bc5447c69e0dbc133888df9e","total":5,"status":"running",
                    "pollUrl":"/api/job/admin/jobs/backfill-jd/8530ecb..."}}
```

轮询时间线（每 2 秒，节选，完整见 `poll_async.log`）：

```
[  0.1s] status=running done=3/5 updated=1 notFound=2 failed=0 search=2 detail=1 mode=per_id
[ 20.2s] status=running done=3/5 updated=1 notFound=2 failed=0 search=2 detail=2 mode=per_id
[ 24.2s] status=running done=4/5 updated=2 notFound=2 failed=0 search=2 detail=2 mode=per_id
[ 46.3s] status=running done=4/5 updated=2 notFound=2 failed=0 search=2 detail=3 mode=per_id
[ 50.4s] status=done    done=5/5 updated=3 notFound=2 failed=0 search=2 detail=3 mode=per_id
```

最终：`elapsedMs=54466`（**54.5s**，对比 T112 的 344s，−84%）

| 指标 | 工单要求 | 实测 |
|---|---|---|
| 总耗时 | ≤120s | **54.5s** ✅ |
| updated | ≥2 | **3** ✅ |
| notFound / failed 分开 | 是 | **2 / 0** ✅ |
| 定位搜索次数 | 每批 ≤2 | **2**（原 2×5=10）✅ |
| 详情请求数 | 只给目标 | **3**（目标 3 条）✅ |
| 提交拿到 taskId | ≤1s | **72ms** ✅ |
| done 递增到 total | 是 | 3→4→5 ✅ |

详情间隔实证（`DetailPacer` 日志，**均 ≥15s**）：

```
09:07:09 [T113] 详情限流：detail:job=33 前等待 20s
09:07:32 [T113] 详情限流：detail:job=36 前等待 23s
```

## 3. 同步 vs 异步对账（工单验收第 3 条）

把副本库中本次补上的 3 行回滚成 NULL，用同一参数跑同步（`"async": false`）：

```
HTTP 200  同步耗时 44.5s
{"requested":5,"updated":3,"skipped":0,"notFound":2,"failed":0,
 "detailMode":"per_id","searchCalls":2,"detailCalls":3,
 "searchedQueries":["Java/C/C++/Python/前端/测试（0经验可投）","长沙奇亚籽科技"],
 "details":[{"id":31,"result":"notFound"},{"id":35,"result":"notFound"},
            {"id":30,"result":"updated","jdLen":242},{"id":33,"result":"updated","jdLen":242},
            {"id":36,"result":"updated","jdLen":242}]}
```

与异步逐项对比：`updated/notFound/failed/skipped/searchCalls/detailCalls/detailMode` **完全一致**，
逐条 id 与 jdLen 也一致。两条入口共用同一份编排（`toResponse(state)`），不是两套代码算出来的两个数。

## 4. 幂等（工单验收第 4 条）

点名回填已补过的 32 / 34：

```
HTTP 200  耗时 0.1s
{"requested":2,"updated":0,"skipped":2,"notFound":0,"failed":0,
 "detailMode":"none","searchCalls":0,"detailCalls":0,
 "details":[{"id":32,"jdLen":417,"error":"已有 JD（417 字符），不覆盖"},
            {"id":34,"jdLen":619,"error":"已有 JD（619 字符），不覆盖"}]}
```

- `searchCalls=0`、`detailCalls=0` ⇒ **连采集端都没碰**（幂等第一道闸在编排层，早于任何网络请求）。
- 内容指纹未变：`id=32 md5=13d295be…`、`id=34 md5=1660ade3…`（同步前后相同）。

## 5. DB 前后对比（副本库 smart_resume_t113）

```
job 总行数        1475 → 1475    （不变：补 JD 不产生新行）
spider_log 行数   1476 → 1476    （不变）
id=30  jd_len     0 → 242   jd_source=detail
id=33  jd_len     0 → 242   jd_source=detail
id=36  jd_len     0 → 242   jd_source=detail
id=31 / 35        0 → 0      （未找到，未写）
id=32 / 34        417 / 619  指纹不变（不被覆盖）
```

## 6. 生产库零改动（只读核对）

```
job 1475 · spider_log 1476
id=32 417 md5=13d295be… · id=34 619 md5=1660ade3…
id=30/31/33/35/36 jd_len 全为 0
```

## 7. 鉴权与入参口径

| 请求 | 结果 |
|---|---|
| `GET /backfill-jd/{taskId}` 无 token | **HTTP 401**（`LoginRequiredAuthFilter`）|
| `GET /backfill-jd/{taskId}` 求职者 token（role=0）| **HTTP 403**（`AdminOnlyAuthFilter`，新规则生效）|
| `POST /backfill-jd` 无 token | **HTTP 401** |
| `POST /backfill-jd` 求职者 token | **HTTP 403** |
| `POST {}`（jobIds 与 source 都没给）| HTTP 200 + `code=400`「jobIds 与 source 至少给一个」|
| `GET /backfill-jd/nope` | HTTP 200 + `code=404`「任务不存在或已过期…」|

## 8. 构建与测试

```
mvn -o -pl :job-service test
  → Tests run: 10, Failures: 0, Errors: 0   BUILD SUCCESS
     （T112 5 个 + T113 5 个；T112 的 B3 断言按新口径从 failed=1 改为 notFound=1）
mvn -o -q -pl :job-service,:admin-service -am -DskipTests compile  → OK
前端：@vue/compiler-sfc 编译 SFC 通过（script + template），api/admin.js 导出核对通过
```

T113 单测覆盖的关键断言：
`searchCalls==2`、`detailCalls==3`、`verify(detailPacer, times(2)).pause()`、
URL 带 `?ka=` 也能靠 job_id 命中、`notFound=2 && failed=0`、
采集端无详情端点时退回 `batch_prefix`、提交在采集被闩住时仍 <500ms 返回、未知 taskId 返回 null。

## 9. openapi / 端点可见性

- **采集端**：`/api/jobs/detail` 已进 FastAPI 的 openapi（用其 venv import 后 dump，未启动服务）：
  ```
  /api/jobs/detail
  /api/jobs/search
  /health
  ```
- **Java 侧：本仓没有 springdoc/springfox（全仓 pom 无该依赖）**，所以不存在 `/v3/api-docs`。
  要"在 openapi 里看到两条新路径"必须先引 `springdoc-openapi-starter-webmvc-ui`，
  而本单约束是**不引新依赖** ⇒ 该子项**未按字面完成**。替代证据是端点清单本身：
  ```
  job-service   : @PostMapping("/backfill-jd")            → POST /api/job/admin/jobs/backfill-jd
                  @GetMapping("/backfill-jd/{taskId}")    → GET  /api/job/admin/jobs/backfill-jd/{taskId}
  admin-service : @PostMapping("/backfill-jd")            → POST /api/admin/jobs/backfill-jd
                  @GetMapping("/backfill-jd/{taskId}")    → GET  /api/admin/jobs/backfill-jd/{taskId}
  ```
  运行态已验证这四条都真实可路由（§2/§3 走的是 admin-service 那两条，§7 走的是 job-service 那两条直连）。

## 10. 复跑方式

```bash
# 1) 桩采集端（不碰外网）
python afterEnd/.t113/t113_stub_collector.py            # 127.0.0.1:8001

# 2) 临时实例（副本库，不注册 Nacos，Redis 指到空端口）
cd afterEnd && java -cp "job-service/target/classes;common/target/classes;$(cat job-service/target/cp.txt)" \
  com.smartrecruit.job.JobApplication --server.port=18084 \
  --spring.datasource.url="jdbc:mysql://localhost:3306/smart_resume_t113?..." \
  --boss.api.base-url=http://127.0.0.1:8001 --spring.data.redis.port=6399 \
  --spring.cloud.nacos.discovery.enabled=false --spring.devtools.restart.enabled=false

# 3) token
cd afterEnd/test-resume && python gen_token.py 54 admin 1 > ../.t113/token.txt

# 4) 提交 + 轮询
cd afterEnd/.t113
python t113_acceptance.py submit token.txt '{"source":"boss","limit":5,"onlyMissing":true}'
python t113_acceptance.py poll   token.txt <taskId>
```

## 11. 真机复验（需要你重启采集端后做）

当前 `:8000` 仍是**旧代码**（PID 92884，只暴露 2 个路径），所以今晚的 Java 侧会走
`batch_prefix` 降级路径。要拿到 54s 这个量级，需要：

```bash
# 采集端改的是 E:\SHUJV\demo\boss-agent-cli\api_server.py（已改，未重启）
# 按你平时的启动方式重启它，然后确认：
curl -s http://127.0.0.1:8000/openapi.json | grep -o "/api/jobs/detail"
```

重启后无需改任何 Java 配置：能力探测每批现探（读 `/openapi.json`，不消耗采集额度），
探到就走 `per_id`。**降级路径也不会坏** —— 只是会把目标之前的无关岗位一起打详情（慢）。
