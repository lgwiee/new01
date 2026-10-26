# T116 判重键从 source_url 换成 (source + 平台岗位ID) —— 执行与验收报告

执行时间：2026-10-26 10:12 ~ 10:30
执行人：阿寻（AI） / 待复核：龙一
状态：**SQL 与 Java 全部落地；未 commit；生产实例未重启**（按工单要求留给龙一）

---

## 一、一句话结论

1. `job.source_job_id` 已加列并 **100% 回填**（1519/1519，三平台各 100%，0 条抽不出）。
2. 判重已改成「优先平台 ID，URL hash 兜底」，**T112/T113 用例一行未改仍全绿**（20/20）。
3. `uk_source_jobid` 唯一索引已加，当前同 (source, source_job_id) 重复组 **= 0**。
4. **但工单预期的"存量软去重"是空操作**：存量 59 组重复没有一个来自 URL 变体，全部是平台 ID 不同的独立岗位。详见第三节。
5. **验收第 4 条（重跑采集 count=15）未执行**：当前运行的是旧代码（未重启），且会消耗 BOSS 风控额度。已用零成本替代证据覆盖。详见第四节。

---

## 二、验收逐条对照

| # | 验收项 | 期望 | 实测 | 结论 |
|---|---|---|---|---|
| 1 | 同 (source,source_job_id) 重复组 | 0 | **0** | 通过 |
| 2 | 同 source+title+company 重复组 | ≤10 | **59 组 / 144 行**（未变） | **不通过（见三）** |
| 3 | application / match_record 行数不变，无指向下线行的 job_id | 不变 / 0 | 12 / 14（同基线）；指向下线或不存在行 = **0** | 通过 |
| 4 | 重跑采集 count=15，duplicated 上升 | — | **未执行** | **未验证（见四）** |
| 5 | uk_source_jobid 存在 | 1 行 | `NON_UNIQUE=0`，(source, source_job_id) | 通过 |
| 6 | `mvn -o -pl :job-service test` | 通过 | Tests run: 20, Failures: 0, Errors: 0 —— BUILD SUCCESS | 通过 |

### 行数基线对照（"没丢数据"的证据）

```
                迁移前(10:12)  迁移后(10:30)   差值
job                  1509          1519        +10  ← 生产实例 10:16/10:19 两轮采集，非脚本所致
job(status=1)        1504          1514        +10
application            12            12          0
match_record           14            14          0
job_skill            6119          6132        +13  ← 上述 10 条新岗位带的技能
job_offline_report     29            29          0
job_description_backup_t100  117     117          0
t19_expected_case      15            15          0
```

### 抽取成功率（第 1 步脚本原始输出，重跑后）

```
source   total   extracted   missing   rate_pct
liepin     624         624         0     100.00
zhilian    510         510         0     100.00
boss       385         385         0     100.00
```

> 首次执行时 boss 是 375/375（当时总行 1509）。10:16/10:19 生产实例新插 10 行
> `source_job_id` 为 NULL（跑的是**旧代码**），10:30 重跑一次幂等回填脚本后补齐，
> 现在全表 `source_job_id IS NULL` 的行数 = **0**。唯一索引因此覆盖全表。

### 抽取正则（三个平台，Java 侧与 SQL 侧必须一致）

| 平台 | 正则 | 样例 |
|---|---|---|
| boss | `zhipin\.com/job_detail/([0-9A-Za-z_~-]{8,64})\.html` | `.../job_detail/a39bd145e48367160nZ83N65F1VT.html?ka=search_list_1` → `a39bd145e48367160nZ83N65F1VT` |
| liepin | `liepin\.com/(?:job\|a)/([0-9]{4,20})\.shtml` | `/job/1985753371.shtml` → `1985753371`；`/a/80549909.shtml` → `80549909` |
| zhilian | `zhaopin\.com/(CC[0-9A-Za-z]*J[0-9A-Za-z]+)\.htm` | `/CC462765780J40883164313.htm` → `CC462765780J40883164313` |

补充说明：
- 统一先 `SUBSTRING_INDEX(source_url,'?',1)` 砍掉查询串，`?ka=search_list_1` / `?from=search` 这类渠道参数不再影响判重。
- boss 的 ID 允许 `_` `-` `~`（实测有 `3dc16accf051334203N_39-5FVtW`、
  `8c64f66ff35537861XR529S7FFU~.html` 这种形态），长度下限 8 是为了滤掉
  `/job_detail/t112unit.html` 这类只有测试才会出现的短假 ID。
- liepin 的 `/job/N.shtml` 与 `/a/N.shtml` **共用同一数字 id 空间**（已抽样校验），
  所以两条路径抽出来的 ID 可以直接互判。
- Java 侧 `SourceJobIdExtractor` 用 `CASE_INSENSITIVE`，SQL 侧每条正则带 `(?i)`，两边对齐。

---

## 三、与工单预期的三处偏差（必须看）

### 偏差 1：工单的"54 组 / 133 行"与实测对不上

工单写：`同 source+title+company 的重复：54 组 / 133 行（liepin 36/90、zhilian 21/50、boss 2/4）`
实测（迁移前）：**59 组 / 144 行**（liepin 36/90、zhilian 21/50、boss 2/4）。

按平台拆的数字完全一致，只有合计不同（59 vs 54、144 vs 133）。
大概率是工单写作时的库和现在不是同一个时点（这期间库一直在被采集写入）。
**不影响任何判断**，但验收口径以实测 59 组为准。

### 偏差 2：§3 存量软去重是**空操作**（0 行被下线）

软去重脚本跑完的原始输出：

```
=== 8.1 迁移计数 ===
metric                          cnt
被下线的行                        0
application 已重指向              0
match_record 已重指向             0
job_skill 合并进保留行            0
```

原因不是脚本写错，是**存量里根本没有"同平台 ID"的重复**：

```
=== 重复统计：source+source_job_id（判重键口径，必须为 0 组）===
groups_cnt   rows_cnt
         0          0
```

已用另一种方式交叉验证：不依赖新列，直接用正则从 1519 行的 `source_url`
现场抽 ID 再分组，结果同样是 **0 组**。

**结论：那 59 组重复里，没有一组是 URL 变体造成的，全部是平台认为的"不同岗位"。**

### 偏差 3：验收第 2 条（59 组 → ≤10 组）**做不到，且我建议不做**

59 组的性质拆分：

```
k             groups_cnt   rows_cnt
B 跨城同名            38        100
A 同城同名            21         44
```

- **B 跨城同名（38 组 / 100 行）**：同一岗位标题在公司多个城市分别发布，
  平台给的是**不同的 jobId**。例如「Java开发工程师」在北京/上海/深圳三地各挂一条。
  这些是真实存在的独立岗位，合并等于删掉两个城市的招聘需求。
- **A 同城同名（21 组 / 44 行）**：猎头/中介在 liepin 重复挂同一岗位（不同 jobId），
  或同企业名不同（「某大型通信设备公司」vs 全称）。同城组样例：

```
liepin  Java开发工程师（24届/…  某大型通信设备公司        南京       4 行  ids 734,740,742,743
liepin  JAVA开发工程师          中科云谷科技有限公司      长沙岳麓区  3 行  ids 1408,1411,1465
liepin  Java开发                某世界500强通信设备公司   长沙       2 行  ids 900,901
zhilian …（略，完整清单见附录 SQL）
```

要把 59 组压到 ≤10，唯一办法是按 `title + company(+city)` 硬合并，代价：

1. 会下线真实的独立岗位（跨城那 38 组首当其冲）；
2. `application` / `match_record` 重指向后，用户投递记录会指向另一个城市的岗位 ——
   这是**用户数据语义被改**，不是去重；
3. 一旦 `title` 有细微差异（「Java开发」vs「Java开发工程师」）就漏，压不到 10 组。

**我的建议：数据层不合并，展示层聚合。** 即保留 1519 行不动，在列表/推荐接口
按 `(source, title, company_name, city)` 聚合成一张卡片、展开显示多个来源。
这样既解决"用户看到 4 条一样的岗位"，又不用删任何真实数据、不动用户投递记录。
要不要做单独开工单（会动 job-service 的查询层 + 前端列表），由龙一拍板。

---

## 四、验收第 4 条（重跑采集）为什么没跑

三个原因，按重要性排：

1. **跑了也验不到新逻辑**：8083 上跑的还是旧代码，新判重分支要重启才生效。
2. **会消耗稀缺额度**：BOSS 采集打的是真实接口，按 T16 铁律不能拿风控额度做验收，
   更不该在已封禁/降权状态下反复试。
3. **会污染线上数据**：重跑会插 15 条真数据进来，干扰龙一复核时的基线。

**零成本替代证据（已做）**：

- 单测 `JobIngestT116Test` 10 个用例，覆盖：
  `I1` 同 ID 换 URL → 不插行 / 不写 spider_log / 按 id 刷 last_seen_at；
  `I2` 同 ID 命中且带 JD → 按 id 补 JD，不按 url 补；
  `I3` 抽不出 ID → 退回 URL hash（老逻辑没丢）；
  `I4` URL 命中但库里 ID 为空 → 自愈补 ID；
  `I5` 新岗位 → 插入时带 source_job_id，且判重与写库用同一个 source 值；
  `I6` 查重返回 0 → 不当作命中（详见第六节）。
- 全表模拟：把现抽 ID 的判重键套到 **1519 行全量**上，重复组 = **0**。

**重启后请这样验（真实采集，1 次）**：
```sql
-- 采前
SELECT COUNT(*) FROM job;
-- 调 POST /job/ingest  {query:"Java", source:"boss", count:15, withDetail:false}
-- 采后看返回体：inserted 应该显著小于 15（多数命中已有岗位），duplicated 明显上升
-- 再看新插入的行有没有 ID
SELECT id, source, source_job_id FROM job ORDER BY id DESC LIMIT 10;
-- 期望：新行的 source_job_id 不再是 NULL
```

---

## 五、代码改动清单（3 改 2 增，未 commit）

```
 M afterEnd/job-service/.../job/entity/Job.java                        +20
 M afterEnd/job-service/.../job/mapper/JobMapper.java                  +59
 M afterEnd/job-service/.../job/service/impl/JobIngestServiceImpl.java +151/-10
?? afterEnd/job-service/.../job/util/SourceJobIdExtractor.java         153 行（新）
?? afterEnd/job-service/src/test/.../JobIngestT116Test.java            280 行（新，10 用例）
?? afterEnd/sql/t116_job_source_id.sql                                 181 行（加列+回填+成功率）
?? afterEnd/sql/t116_job_dedup_soft.sql                                306 行（软去重，本次空跑）
?? afterEnd/sql/t116_job_source_id_rollback.sql                        167 行（回滚）
```

`JobMapper` 新增 4 个方法：`selectIdBySourceJobId`（判重）、
`updateSourceJobIdBySourceUrl`（URL 命中时自愈补 ID）、
`touchSeenByIds`（按 id 刷 last_seen_at）、`backfillJdById`（T112 已有，复用）。

### 判重流程（改后）

```
取 sourceUrl → SourceJobIdExtractor.extract()
  ├─ 抽出 ID 且 selectIdBySourceJobId(source, id) 命中 (id>0)
  │    → T112 规则补 JD（**按 id**，因为 URL 可能不同）/ 否则 duplicated
  │    → 该 id 加入 seenHitIds，批末按 id 刷 last_seen_at
  └─ 否则 → 退回 spider_log 的 url hash 判重（兼容老数据/抽不出的源）
            命中且能抽出 ID → 顺手把 ID 写回那一行（自愈，下次走 ID 判重）
            未命中 → 插入新行，同时写入 source_job_id
```

`seenHitIds` 这一步是**必须**的：命中行的 `source_url` 与本批给的 URL 不同，
`touchSeenBySourceUrls` 匹配不到它，7 天后会被 `not_in_list_7d` 误判下架 ——
而且是静默的（扫描照跑，只是把在招岗位下线了）。

---

## 六、执行中修掉的一个真 bug（值得记一笔）

第一次跑测试时 T112 的 A1 用例红了：`expected backfilled=1, was 0`。

根因不在测试，在**我写的判重代码**：

```java
Long hitId = mapper.selectIdBySourceJobId(...);
if (hitId != null) { /* 当成命中 */ }
```

Mockito 对 `Long` 这类**包装类型**的默认返回值是 `0L`，不是 `null`
（`ReturnsEmptyValues` 对 `Primitives.isPrimitiveOrWrapper()` 一律返回零值）。
于是"查不到"被当成"命中 id=0 的行"：既不插入、也不写 spider_log，
按 id=0 补 JD 又更新 0 行 —— 整条数据被**静默吞掉，不报错**。

修法：`if (hitId != null && hitId > 0)`。id=0 本来就不是合法主键；
"用 0 表示没查到"的写法（IFNULL 包装、部分 ORM）现实里确实存在。

已加 `I6` 用例把这个坑钉住。**T112/T113 的用例一行没改** ——
修的要是代码，不是测试。

---

## 七、回滚方式（两套，都可逆）

### 7.1 数据回滚
```bash
mysql smart_resume < afterEnd/sql/t116_job_source_id_rollback.sql
```
它按顺序做：`application` / `match_record` 的 job_id 复原 → 删回合并进保留行的
`job_skill` → `job` 的 status/offline_reason 复原 → 删 `uk_source_jobid`
→ 删 `idx_source_job` → 删 `source_job_id` 列 → 清 5 张 t116_* 记账表。
每步都先查 `information_schema` 再决定做不做，**可以重复执行**。

### 7.2 代码回滚
```bash
cd afterEnd/job-service/src/main/java/com/smartrecruit/job
cp entity/Job.java.bak-t116 entity/Job.java
cp mapper/JobMapper.java.bak-t116 mapper/JobMapper.java
cp service/impl/JobIngestServiceImpl.java.bak-t116 service/impl/JobIngestServiceImpl.java
rm util/SourceJobIdExtractor.java
```
（`.bak-t116` 已被 `.gitignore` 的 `*.bak-*` 忽略，不会误提交）

### 7.3 数据快照
`afterEnd/sql/t116_before.bak-t116.sql`（13.3 MB，10:15 导出，含
job / application / match_record / job_skill / job_offline_report /
job_description_backup_t100 / t19_expected_case 七张表的全量 INSERT）。

---

## 八、重启前请知道的两个风险

1. **唯一索引与旧实例并存是安全的，但也意味着"重启前不设防"**
   旧代码插入 `source_job_id` 为 NULL，MySQL 唯一索引对 NULL 天然放行，
   所以不会报错；代价是这期间产生的重复行不受新键保护。
   实测 10:16/10:19 两轮已产生 10 行 NULL，已由幂等回填补齐。

2. **重启后并发采集可能撞唯一键**
   判重是"先查后插"，单线程每日 5 轮不会撞（同批同一 ID 第二次查得到）。
   但两个采集请求并发时，`insert` 可能抛 `DuplicateKeyException`，
   当前会被外层 catch 记成 `failed=1`（数据没坏，只是计数不好看）。
   要彻底兜住需在 insert 处 catch 该异常降级为 `duplicated` ——
   **本次没做**（超出工单范围），需要的话单独提。

---

## 附录：可复跑的验证 SQL

```sql
-- A1 判重键口径必须为 0
SELECT COUNT(*) AS dup_groups FROM (
  SELECT source, source_job_id FROM job
   WHERE source_job_id IS NOT NULL GROUP BY 1,2 HAVING COUNT(*)>1) t;

-- A2 工单口径（现状 59 组 / 144 行，见第三节）
SELECT COUNT(*) groups_cnt, SUM(c) rows_cnt FROM (
  SELECT source,title,company_name,COUNT(*) c FROM job
   GROUP BY 1,2,3 HAVING COUNT(*)>1) t;

-- A3 用户数据完整性
SELECT 'application→dead' k, COUNT(*) c FROM application a
  LEFT JOIN job j ON j.id=a.job_id WHERE j.id IS NULL OR j.status=0
UNION ALL
SELECT 'match_record→dead', COUNT(*) FROM match_record r
  LEFT JOIN job j ON j.id=r.job_id WHERE j.id IS NULL OR j.status=0;

-- A4 回填覆盖（期望 null_cnt=0）
SELECT COUNT(*) total, SUM(source_job_id IS NULL) null_cnt FROM job;

-- A5 索引
SHOW INDEX FROM job WHERE Key_name='uk_source_jobid';
```
