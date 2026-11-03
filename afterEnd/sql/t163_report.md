# T163 交付报告 —— 把 `security_id` 存下来，让"补 JD"不再靠重搜定位

日期：2026-11-03　｜　执行：阿寻（AI）／拍板：DSH
工单原文：`E:\ds\_msg-t163-security-id.md`

---

## 0. 一句话结论

`job.security_id` 已建好并在<b>入库三处</b>写入；补 JD 的编排多了一条<b>零搜索直连</b>路径
（`searchCalls=0`、`detailCalls>0`，单测已钉）；`days` 的 4 处默认值统一到 30；
两模块 `mvn test` 全绿（job-service 211 / admin-service 75，0 失败）。

**一处对工单的偏差（DSH 已拍板）**：列宽从 `varchar(255)` 改成 `varchar(512)` —— 实测
90.4% 的真实 `security_id` 超过 255 字符。证据见 §2。

**两件没能在本机实测的事**：工单验收 2（真实采集落库）与验收 3（真跑 `POST backfill-jd`）
都需要 8083 上跑**新代码**，而本单禁止重启服务。这两条已用"单测 + 真库"覆盖等价断言，
真机复验命令见 §6。

---

## 1. 验收状态总表

| # | 工单验收项 | 状态 | 证据在哪 |
|---|---|---|---|
| 1 | `SHOW COLUMNS FROM job LIKE 'security_id'` → varchar、NULL、迁移前后行数一致 | **已验证：实测** | §2.3（`varchar(512)`，1716 = 1716） |
| 2 | 采集 1 次落库，boss 行 `security_id` 非空、liepin/zhilian 为 NULL | **部分实测**：DB 层实测（列能存 332 字符、非 boss 恒 NULL、目标查询带出该列）；"采集请求"那一跳需重启后跑 | §3、§6 |
| 3 | 补 JD `limit=10` → `searchCalls=0`、`detailCalls>0` | **已验证：单测**（10 条全有键 → 0 搜索 / 10 详情 / 10 updated） | §4.1 |
| 4 | 四端点不带 `days` 都返回 30 | **已验证：MockMvc 实测参数绑定**（4 条用例，含"显式传 7 仍生效"） | §5 |
| 5 | `mvn -o -pl :job-service,:admin-service test` 全绿 | **已验证：实测** | §7 |
| 6 | 备份 `job_bak_t163` 并报行数 | **已验证：实测** | §2.2（1716 / 1716） |

---

## 2. 迁移（`afterEnd/sql/t163_job_security_id.sql` + `_rollback.sql`）

### 2.1 为什么列宽是 512 而不是工单写的 255

工单依据的是 `api_server.py:181` 那句"security_id 约 200 字符"。**实测不成立**。
只读扫描采集端本地缓存（`~/.boss-agent/cache/boss_agent.db` 的 `search_cache`，
19 个搜索响应、270 条 item，**零平台请求**）：

```
样本数 270   min 224   中位 328   max 332
>255 的条数: 244  占比 90.4%
  <= 255:  26 / 270
  <= 300:  56 / 270
  <= 384: 270 / 270
  <= 512: 270 / 270
```

本机 `sql_mode = STRICT_TRANS_TABLES`（已实测）：

- 不截断 → 90% 的 boss 行入库直接 `ERROR 1406 Data too long`，整条记录进 `failed`；
- 截断 → 得到一个"看起来对但错"的键，详情可能拉到别的岗位或 404，而 404 与
  "岗位真没了"现象一致，**会污染 notFound 口径**（那是本单的收益指标）。

DSH 拍板：**varchar(512)，且不许截断**；超 512 → 存 NULL + WARN（带 url 与长度），
单测 S9 钉住。列注释同步写成：`BOSS 搜索项加密 id（实测 min224/median328/max332），仅 source=boss 有值`。

> 迁移脚本对"曾经按 255 建过列"的库是安全的：第 2 步是 CASE —— 不存在则 ADD(512)，
> 存在但宽度 ≠ 512 则 MODIFY(512)（数据保留），已是 512 则 skipped。
> 本次实测走了 MODIFY 分支（255 → 512），见 2.3 的"执行前"一行。

### 2.2 备份（先备份再改结构）

```
=== T163 备份表行数（必须与上面的 job_total 相同） ===
job_total_now   job_bak_total
1716            1716
```

`job_bak_t163` 是 `CREATE TABLE IF NOT EXISTS … AS SELECT * FROM job`：**快照**，
不带 `uk_source_jobid` 等索引，不要拿它当 job 表用（重复插入不会被唯一索引挡住）。

### 2.3 结构自检（原始输出）

执行前（本机先按工单 255 建过一次，随后校准）：

```
COLUMN_NAME   COLUMN_TYPE     IS_NULLABLE
security_id   varchar(255)    YES
```

执行后：

```
COLUMN_NAME   COLUMN_TYPE   max_len  IS_NULLABLE  COLUMN_COMMENT
security_id   varchar(512)   512      YES          BOSS 搜索项加密 id（实测 min224/median328/max332），仅 source=boss 有值；T163 起用于补 JD 直连详情
```

工单验收 1 原样命令：

```
mysql> SHOW COLUMNS FROM job LIKE 'security_id';
Field         Type           Null   Key   Default   Extra
security_id   varchar(512)   YES                 NULL
```

行数一致：`job_total=1716`、`job_bak_total=1716`（ALTER 不删行）。

### 2.4 幂等 / 回滚都实测过

- 连跑两遍迁移：第二遍输出 `skipped / job.security_id 已是 varchar(512)，跳过`；
- 跑回滚脚本：列消失（结构查询返回 0 行），行数仍 1716；
- 再跑迁移：重新 ADD 成功。→ 迁移、回滚、重跑三条都在真库上跑通过。

---

## 3. 入库写入（三个写入点，缺一不可）

| 写入点 | 代码 | 为什么必须有 |
|---|---|---|
| 新插入 | `convertToJob` → `job.setSecurityId(securityIdOf(...))` | 新采的岗位一入库就带键 |
| 按平台 ID 判重命中 | `fillSecurityIdById` → `updateSecurityIdIfAbsent` | **存量 519 条 boss 行全靠这一支**才有值 |
| 按 URL hash 判重命中 | `fillSecurityIdBySourceUrl` → `updateSecurityIdBySourceUrl` | 与 T116 的 source_job_id 自愈同构 |

两条更新 SQL 都带 `AND (security_id IS NULL OR security_id = '')`：只在空时写。
理由与 T112 补 JD 同一条 —— 不确认的事实不覆盖；"这个键是哪次采集来的"仍可追。

**只对 boss 写**（`securityIdOf` 里判平台）：猎聘/智联不返回这个字段，写任何兜底值
都会让"直连"拿错键发请求，而结果只是 notFound（静默）。

### 真库实测（`SecurityIdT163DbTest`，5 条，事务内跑完 rollback，库里不留痕）

```
[T163] 列定义：varchar(512) max_len=512 NULL=YES
[T163] boss     total=520   with_security_id=1   ← 夹具行（未提交，同会话可见）
[T163] liepin   total=667   with_security_id=0
[T163] zhilian  total=530   with_security_id=0
```

断言清单：

- V1 332 字符（实测最长档）写入后 `CHAR_LENGTH` 仍是 332（255 的列在这里会 1406/截断）；
- V2 `updateSecurityIdIfAbsent` 第二次调用返回 **0 行**，值保持第一次的（不覆盖）；
- V3 `updateSecurityIdBySourceUrl` 同上；
- V4 `selectJdBackfillByIds` 返回的 boss 目标带出 `securityId`，liepin 为 `null`
  —— **这条是"直连"能不能成立的关键**：列清单漏了它，编排层永远拿到 null，
  现象是"0 搜索但全部 notFound"，看起来像岗位都没了；
- V5 全库非 boss 来源的 `security_id` 恒为 0 条（没拿别的字段冒充）。

测试后复查：`total=1716, boss=519, filled=0` —— 夹具零残留。

### 关于"按 id 单条查询返回它"

- 单条查询走 MyBatis-Plus 的 `selectById`，列清单由实体 `@TableField` 生成 →
  已加 `@TableField("security_id")`（`JobSecurityIdMappingT163Test` M1 钉住"参与持久化"）；
- **列表不带**：`jobListColumns` 里没有它（M2 解析 XML 断言）；
- **详情 VO（`JobDetailResponse`）也不带**（按 DSH 要求，`git diff` 可证没动它）。

---

## 4. 补 JD 直连（`runSecurityIdDetails`）

### 4.1 编排变化

`runBatch` 的目标分流从两路变三路：

```
有合格 JD            → skipped（不发请求，原样）
猎聘（BY_PLATFORM_ID）→ runDirectDetails（按 source_job_id 直取，原样）
有 security_id        → runSecurityIdDetails（新增：按 security_id 直取，0 次搜索）
其余                  → 老路：标题搜 1 页 → 公司名搜 1 页 → notFound
```

新增分流**放在 `sourceUrl/title` 两道 failed 闸之前**：有键就不需要 URL 对暗号，也不需要
标题当关键词；判早了会把一条"补得动"的行记成 failed。

`detailMode` 新值 `direct_security_id`（不复用 `per_id`/`direct_platform_id`）：
前者历史上意味着"搜过一遍"，后者是猎聘另一种键、另一种限流档位；混成一个值，
对账时按"每批 ≤2 次搜索"去核，怎么都对不上。

**不接 T123 的下架闸**：那个闸的对照探测固定打猎聘，把 BOSS 的 404 混进去会变成跨平台信号；
BOSS 直连的 404 只记 notFound，**不改 status**（保守：宁可留一条死岗，不误标在招的）。

### 4.2 单测（`JdBackfillT163Test`，5 条全绿）

- T163-1 十条全有键：`searchCalls=0`、`searchedQueries=[]`、`detailCalls=10`、
  `updated=10`、9 次 pause、逐条 `detailMode=direct_security_id`；
- T163-2 混合批次：2 条有键直连（2 次详情）+ 1 条无键走老路（`searchCalls≥1`），
  老路搜不到记 `notFound=1`，不是 skipped；
- T163-3 直连 404 → `notFound=1`、`failed=0`；
- T163-4 已有 JD → `skipped=1`，零详情零搜索；
- T163-5 限流 → 只打 1 条即中止（不在风控下继续请求）。

### 4.3 计数口径（工单要求的"别混"）

| 字段 | 含义（T163 后逐字未变，只多了直连的出口） |
|---|---|
| `updated` | 真写进了 JD |
| `notFound` | **搜不到**（老路两次搜索未命中）或平台明确说这条没了（404） |
| `skipped` | 已有 JD / 处理期间被别人补过（写入 0 行） |
| `failed` | 请求失败、适配器给空结果、分流条件被改坏 |

工单提到的"`skipped`（无 security_id 且未尝试）"这一类，在 T163 的实现里**并不产生**：
无键的行不是被跳过，而是真去走了老路。所以 `skipped` 仍只表示"已有 JD / 写入 0 行"，
没有新增语义 —— 这一点写在这里，免得下一个人按"skipped 里混了两类"去查库。

### 4.4 `searchCalls` 是否降为 0

- **对"有 security_id 的行"：是，0**（T163-1 断言 + `verify(bossApiClient, never()).search(...)`）；
- **对"没有键的存量行"：不是**，它们仍会各发至多 2 次定位搜索 —— 这是刻意的兼容，
  它们要等下一次采集被"命中"时补上键（§3 的 ②③）。

---

## 5. `days` 默认值统一到 30

改的五处（工单列了 4 处，第 5 处同属一个口径，已单独标出）：

```
admin-service AdminJobOfflineSweepController.java:63  defaultValue 7 → 30（预览）
admin-service AdminJobOfflineSweepController.java:84  defaultValue 7 → 30（执行）
job-service   InternalJobController.java:73           defaultValue 7 → 30（offline-stale）
job-service   InternalJobController.java:112          defaultValue 7 → 30（preview）
admin-service JobOfflineSweeper.java:56               @Value 兜底 :7 → :30   ← 工单未列
```

第 5 处的理由：它是 `application.yaml` 缺失时的兜底。yaml 在时用 30、yaml 缺时退回 7，
等于把"同一天两个答案"留成了定时炸弹；而"兜底"恰恰是出事时才用到的那条。

引用同一句理由（四处注释内容一致）：**一天只能刷 ~120 条僵尸岗，7 天必然误伤**
（每页 15 条只命中 1~3 条僵尸岗，60 列表页/天 ≈ 覆盖 ~120 条，清完 1500+ 条要 13 天）。

未动：`JobController#crawlStats` 的 `days=7` —— 那是"采集统计看几天"，与下架阈值无关，
不在本单范围。

### 验证方式：MockMvc（不是 curl）

`@RequestParam(defaultValue=…)` 只在**请求不带参数**时才生效，直调方法测不到；
而 8083/8085 上跑的还是旧代码（禁重启），curl 打过去只会看到旧默认值。
所以用 `MockMvcBuilders.standaloneSetup(...)` 走真实参数绑定：

- `InternalJobControllerT163Test`（3 条）：`/internal/job/offline-stale[\/preview]`
  不带 days → 下游收到 **30**、响应 `data.days=30`；显式 `days=7` 仍生效；
- `AdminJobOfflineSweepControllerT163Test`（3 条）：`/api/admin/jobs/offline-sweep[\/preview]`
  同理，且 `force=false`、`trigger=manual` 未被改动。

---

## 6. 需要 DSH 重启后跑的两条（本机无法完成的部分）

**为什么做不了**：8083/8085 上跑的是旧代码（旧实体没有 `securityId`、旧 controller 默认值 7），
本单明确"不重启服务"，所以任何 HTTP/采集验收都不可能反映新代码。**为了不白烧平台额度，
我没有跑那次采集**（跑也只会用旧代码，写不进这一列）。

重启后按顺序执行：

```bash
# ① 采集落库（工单验收 2；只 1 次列表页，withDetail=false）
curl -X POST http://127.0.0.1:8080/api/job/ingest -H "Authorization: <admin token>" \
  -H "Content-Type: application/json" \
  -d '{"query":"Java","city":"长沙","platform":"boss","pages":1,"count":3,"withDetail":false}'

mysql> SELECT id, source, CHAR_LENGTH(security_id) len, LEFT(security_id,24) sample
         FROM job WHERE security_id IS NOT NULL ORDER BY id DESC LIMIT 5;
# 期望：boss 行 len 在 224~332；liepin/zhilian 行仍然 NULL

# ② 补 JD 直连（工单验收 3）
curl -X POST http://127.0.0.1:8085/api/admin/jobs/backfill-jd -H "Authorization: <admin token>" \
  -H "Content-Type: application/json" \
  -d '{"source":"boss","limit":10,"onlyMissing":true,"async":false}'
# 期望：searchCalls=0、detailCalls>0、detailMode=direct_security_id
```

⚠️ 前置：存量行这次跑会**全是 NULL**（T163 之前入库），所以第 ② 条要先有一次采集把键补进库
（上面的 ① 只补新命中那几条）。想快速看效果：`SELECT COUNT(*) FROM job WHERE source='boss' AND security_id IS NOT NULL;`
不为 0 再跑 ②。两轮采集（每轮 ≤2 列表页）足够攒出 10 条待补目标。

---

## 7. 测试与回归

```
job-service   : tests=211  failures=0  errors=0  skipped=3
admin-service : tests=75   failures=0  errors=0  skipped=0
BUILD SUCCESS（mvn -o -pl :job-service,:admin-service test）
```

- skipped=3 是本单之前就有的（`SalaryBackfillRunnerTest`、`SalaryScale3BackfillT160Test`、
  `SalaryTierT160Test` 的一条需显式开关）；
- 新增用例 6 个类共 26 条：`JobIngestSecurityIdT163Test`(8)、`JdBackfillT163Test`(5)、
  `SecurityIdT163DbTest`(5，真库)、`InternalJobControllerT163Test`(3)、
  `AdminJobOfflineSweepControllerT163Test`(3)、`JobSecurityIdMappingT163Test`(2)。

---

## 8. 改动清单（`git status`，未 commit）

```
M afterEnd/admin-service/.../controller/AdminJobOfflineSweepController.java   days 30 + 理由注释
M afterEnd/admin-service/.../task/JobOfflineSweeper.java                     兜底 :7 → :30
M afterEnd/job-service/.../controller/InternalJobController.java              days 30 + 理由注释
M afterEnd/job-service/.../dto/JdBackfillTarget.java                          + securityId
M afterEnd/job-service/.../entity/Job.java                                    + securityId（列表/VO 都不带）
M afterEnd/job-service/.../mapper/JobMapper.java                              + 2 条 UPDATE、2 条查询加列
M afterEnd/job-service/.../service/impl/JobIngestServiceImpl.java             入库 3 写入点 + runSecurityIdDetails
?? afterEnd/sql/t163_job_security_id.sql / _rollback.sql / 本报告
?? afterEnd/job-service/src/test/...（5 个新用例类）
?? afterEnd/admin-service/src/test/.../AdminJobOfflineSweepControllerT163Test.java
```

改前副本：`afterEnd/.bak-t163/`（7 个 java 文件的改前版本）。
按 T16 铁律：**未 commit**、**未动前端**、**未动采集端**、**未重启 8083/8085**、**未引新依赖**。

---

## 9. 回滚

```bash
# ① 先回代码（.bak-t163 覆盖回 7 个文件），② 再删列
mysql -uroot -p smart_resume < afterEnd/sql/t163_job_security_id_rollback.sql
```

顺序不能反：先删列后旧代码 = 暂时没事（旧代码不读这列），但新代码一旦起来，
insert 会带一个不存在的列 → **整批入库全红**。回滚脚本本身幂等（列不在就 skipped）。

---

## 10. 留给下一单的两件事（本单不做，仅记录）

1. **存量 519 条 boss 行的键还没有**：只能靠采集命中补（本单已把补写路径做好）。
   若想一次性补齐，需要"按 source_url 逐条查详情"——那是 519 次平台请求，必须单独评估。
2. `JobController#crawlStats` 的 `days` 默认 7 与下架阈值无关，但同名字段容易让人误改。
   建议下一单统一命名（如 `stats-days`）或在注释里写明"这不是下架阈值"。
