# T115 证据包 —— 带 JD 采集 180s 超时

> 改动范围：**admin-service 独占**（+ 新增 `.t115/` 证据目录）。`frontEnd/` 一个字节没写。
> 未重启生产实例、未 commit。

---

## 一、结论先说

| 项 | 结果 |
|---|---|
| 根因定位 | ✅ 确认为读超时常数 180s 与详情间隔 15–25s 不匹配 |
| 工单第 1 条（超时按条数放大） | ✅ 已实现 `60 + count×(delayMax+5)`，上限 900 |
| 工单第 2 条（每批 5 条分批） | ⚠️ **机制与工单写法不同**，但"3 批 / 失败只丢一批 / 不撞超时"全部达成，原因见第二节 |
| 工单第 3 条（超时说人话） | ✅ `Read timed out` 不再出现在 `error_message` |
| 工单第 4 条（未知字段 / count≤0 → 400） | ✅ 已实现 |
| `mvn -o -pl :admin-service test` | ✅ **23/23**（新增 23 个用例） |
| `mvn -o -pl :job-service test` | ✅ **10/10** 无回归 |
| 验收 1/2/3 的真实 BOSS 复跑 | ⏸ 未执行 —— 见第六节（会消耗你的风控额度，留给你跑） |

---

## 二、必须先看的一条：工单里的"每批 5 条"没法用 `count` 切

工单写的是"带 JD 时把一次采集拆成每批 5 条，串行调用采集端"。
如果按字面用 `count=5` 连调三次，**拿到的是同一批 5 条三遍**，不是 5/5/5。

证据（采集端 API 自己给的 schema，`GET :8000/openapi.json`）：

```text
query city salary experience education scale industry stage
page(起始页码) pages(连续页数,≤5) count(最多返回条数,在已抓结果上截断)
delay_min delay_max check_filters platform with_detail detail_limit
detail_delay_min(=15) detail_delay_max(=25)
```

`page / pages / count / delay_min / delay_max / check_filters / platform /
with_detail / detail_limit / detail_delay_min / detail_delay_max`
—— **没有任何 offset / skip 参数**。

采集端源码 `E:/SHUJV/demo/boss-agent-cli/api_server.py`：

```python
523:  truncated = collected[:count]            # 永远从头截断
532:  limit = detail_limit if detail_limit > 0 else len(truncated)
537:  for idx, it in enumerate(truncated[:limit]):   # 详情永远从第 1 条开始
```

所以：`count=5` → 第 1–5 条；再调一次 `count=5` → 还是第 1–5 条。
把它当分批用，后果是**数据错（后 10 条永远没 JD）+ 详情请求 ×3（正撞风控红线）**。

### 采用的替代机制

采集端有 `GET /api/jobs/detail?security_id=xxx`（T113 就给 job-service 用，单条、不 sleep、调用方自己限流）。于是：

```text
① 列表只拿一次（with_detail=false，快，2–6s）
② 按 5 条一批切
③ 批内逐条打 /api/jobs/detail，间隔 15–25s（与采集端 with_detail 同一个区间）
④ 每批单独入库、单独累计
```

**与改造前相比，详情请求次数完全一样（每条一次）、间隔完全一样（15–25s）→ 风控风险不增。**
换来的是：单次 HTTP 都很短（不会撞超时）+ 失败只丢一批 + 可以点名第 6–10 条。
工单要求的三条效果（3 批、失败丢一批、不撞超时）全部成立，验收数字也仍然是
`count=15 → 3 批 → 300–450s`。

---

## 三、改了什么

| 文件 | 改动 |
|---|---|
| `config/CrawlTimingProperties.java` **新增** | 超时公式 + 批大小 + 详情间隔的唯一来源；纯函数，可单测 |
| `client/CollectorClient.java` | ① RestClient 按超时值缓存（不再全局一个 180s）；② 新增 `fetchDetail(securityId)`；③ 超时抛 `CollectorTimeoutException` 并带人话；④ 详情 HTTP 错误按 409/401/429 区分"整体停"与"这条跳过" |
| `service/impl/CrawlTaskServiceImpl.java` | ① 带 JD 走"列表 + 分批补 JD"；② 新增 `partition()` / `enrichAndIngest()` / `BatchOutcome`；③ `count<=0` 与未知字段在入口就拒 |
| `dto/CrawlStartRequest.java` | `@JsonAnySetter` 捕获未知字段 + `rejectUnknownFields()` |
| `resources/application.yaml`（**未纳入 git**） | 新增 `detail-delay-min/max-seconds`、`detail-batch-size` |
| `resources/application.example.yaml` | 同上（这份才有版本控制） |
| `src/test/java/**`（5 个新文件，23 个用例） | 见第五节 |

超时公式（`CrawlTimingProperties#readTimeoutSeconds`）：

| 场景 | 超时 | 说明 |
|---|---|---|
| 不带详情，任意条数 | **180s** | 与改造前一致（验收 3） |
| 带详情 count=5 | 210s | 单批最坏 5×25+60=185s，有余量 |
| 带详情 count=15 | **510s** | 改造前 180s < 最坏 375s → 必然超时，这就是 id=73 |
| 带详情 count≥30 | 900s（封顶） | |

---

## 四、错误信息对照

改造前（id=73 实际存进库里的）：
```
I/O error on GET "http://127.0.0.1:8000/api/jobs/search": Read timed out
```

改造后（`error_message` 只放这句，原始异常带堆栈进日志）：
```
采集端响应超时（BOSS 详情较慢：本批 15 条、等了 510s 仍未返回），本条任务已停止；建议把条数降到 5 或稍后重试
```

入参校验的两条：
```
请求包含本接口不认识的字段：targetCount。条数的字段名是 count，不是 targetCount。
可用字段：query、city、count、pages、platform、delayMin、delayMax、withDetail

count 必须是正整数（当前传的是 0）。想要 5 条就传 {"count": 5}；
不想指定就别传这个字段，服务端会按默认 30 条处理
```
两者都经 `GlobalExceptionHandler#handleIllegalArgumentException` → `body.code=400`。

---

## 五、单测证据（本地实跑）

```
mvn -o -pl :admin-service test
 Tests run: 1,  ... CollectorClientMessageTest          （超时文案不许含 Spring 原文）
 Tests run: 7,  ... CrawlTimingPropertiesTest           （180/210/510/900 四个边界）
 Tests run: 3,  ... CrawlStartRequestValidationTest     （targetCount 被拒；前端真实请求体通过）
 Tests run: 5,  ... CrawlBatchPartitionTest             （15→5/5/5，13→5/5/3，边界）
 Tests run: 4,  ... CrawlStartValidationTest            （count=0/-3 被拒；未知字段优先报）
 Tests run: 3,  ... CrawlTaskBatchingTest               （3 批 / 单批失败继续 / 风控整体停）
 Tests run: 23, Failures: 0, Errors: 0
 BUILD SUCCESS

mvn -o -pl :job-service test
 Tests run: 10, Failures: 0, Errors: 0
 BUILD SUCCESS
```

`CrawlTaskBatchingTest` 是本单最关键的一条——它用假的采集端验证编排：
- `count=15 带 JD`：列表只调 **1** 次且 `with_detail=false`；`fetchDetail` 调 **15** 次；`ingest` 调 **3** 次（= 3 批）
- 第 2 批入库抛异常：第 3 批**仍然**跑（`ingest` 仍 3 次、详情仍 15 次）→ 不再是一崩全崩
- 第 2 条详情返回 409：`fetchDetail` 只调 **2** 次就停，且已拿到的列表仍然入库 1 次

> 为什么不用真采集端跑单测：详情间隔 15–25s，15 条一轮 4–7 分钟，且每打一次详情消耗一次
> BOSS 账号的风控额度（后果是临时封禁）。这种资源不能拿来跑测试 —— 改成"假采集端验编排 +
> 真机你自己跑一次"。

---

## 六、你要跑的复跑（我没跑，原因见上）

```bash
cd E:/TSG/final-project-training/afterEnd/.t115

# 1) 重编译 + 重启 admin-service（按你的规矩，进程你自己动）
# 2) 取管理员 token（前端请求头 Authorization 的完整值，含 "Bearer "）
export T115_TOKEN='Bearer eyJhbGci...'

python t115_accept.py bad_field   # 验收4a：不会触达采集端，随便跑
python t115_accept.py bad_count   # 验收4b：同上
python t115_accept.py c5          # 验收1：约 1.5 分钟
python t115_accept.py c15         # 验收2：约 5–7 分钟（会真实打 15 次详情，别并发跑）
python t115_accept.py plain       # 验收3：不带详情
```

脚本自己断言：status / fetched / withJdCount / 总耗时区间 / `error_message` 里不许再有
`Read timed out`。默认走网关 `:8080`，直连就 `set T115_BASE=http://127.0.0.1:8085`。

跑 c15 时日志里应有（每条一批一行）：

```
带 JD 分批：taskId=xx, page=1, batch 1/3, 本批 5 条, 补到 JD 5 条, ... 本批耗时 9xs
带 JD 分批：taskId=xx, page=1, batch 2/3, ...
带 JD 分批：taskId=xx, page=1, batch 3/3, ...
```

---

## 七、需要你拍板 / 需要知道的

1. **T114 的联动风险（最需要注意）**：未知字段现在会 400。当前 `SpiderControl.vue` 提交的是
   `query / city / count / pages / platform / withDetail`（已核对，正好在白名单里）。
   但 T114 正在改同一个文件，**如果他往请求体里加字段，这个接口会直接 400**。
   到时候要么在 `CrawlStartRequest` 补字段，要么去掉严格校验 —— 别让两边各自以为对方没问题。
2. **`application.yaml` 不在版本控制里**（`git status` 看不到它）。我加的 3 个配置项是本地生效的；
   默认值（15/25/5）已经写进 `CrawlTimingProperties`，所以**即使某台机器没有这几行也照常工作**。
   另外 `application.example.yaml` 已同步，且有 `.t115/application.yaml.bak-t115` 备份。
   注意：这个备份**刻意没放在 `src/main/resources`** —— 放那儿会被打进 jar（里面是库密码）。
3. **`count > 100` 仍然是 clamp 到 100**（不是 400）。工单只要求 `<=0` 报错，超上限截断是可解释的；
   如果你也想让它报错，说一声，一行的事。
4. **`pages` 传 0/负数仍然按老规则 clamp 到 1**（工单没提，没动）。
5. **停止任务的最长延迟变成 ~25s**：分批之后 detail 之间在 sleep，`stop()` 的标记要到
   下一条详情前才检查到。改造前是"当前页处理完才停"（更久），所以不是变差，但别期待秒停。
6. `.bak-t115` 三份留在 `src/main/java` 下（与既有 `.bak-t112/.bak-t113` 惯例一致）。
