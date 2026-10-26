# T117 列表「同城同名」展示层聚合 —— 执行与验收报告

执行时间：2026-10-26 10:32 ~ 11:00
执行人：阿寻（AI） / 待复核：龙一
状态：**代码全部落地并实测通过；未 commit；生产实例未重启**

---

## 一、一句话结论

按工单在**展示层**收敛重复卡：同 `(source, title, company_name, city)` 的岗位合成一张卡，
代表行取 `last_seen_at` 最新那条。**一行数据都没动**，`dedupe=false` 可退回改前行为。

实测（`size=20`）：**1558 张卡 / 1583 行，合并掉 25 条**，`p50 = 81ms`。

---

## 二、验收逐条对照

| # | 验收项 | 期望 | 实测 | 结论 |
|---|---|---|---|---|
| 1a | 本页 20 张卡无同城同名重复 | 0 组 | **0 组** | 通过 |
| 1b | `total + 被合并条数 = rawTotal` | 对得上 | **1558 + 25 = 1583** | 通过 |
| 1c | 翻完所有页也不出现重复卡 | 无 | 翻 78 页取 1558 张，**跨页重复 0 组** | 通过 |
| 2 | `dedupe=false` 时 total == rawTotal | 相等 | **1583 == 1583**，records=20 | 通过 |
| 3 | 前端卡片能看到小字、能展开/跳转 | 可见可用 | 见 §五 截图 + DOM 断言 | 通过 |
| 4 | `size=20, dedupe=true` p50 < 300ms | <300ms | **p50=81ms**（n=12，min 64 / max 125） | 通过 |
| 5 | `mvn test` 通过 / `npm run build` 通过 | 通过 | 32/32 通过；构建 20.36s 成功（见 §六 说明） | 通过 |
| 6 | `job` 行数不变 | 不变 | **我的操作窗口内 0 写入**，但库被采集进程写入 65 行（见 §四） | 见说明 |

### 接口原始输出

```
dedupe=true : total=1558 rawTotal=1583 records=20 pages=78 dedupe=True
dedupe=false: total=1583 rawTotal=1583 records=20 pages=80 dedupe=False

验收1 算式： 1558 + 25 = 1583  -> OK
翻完 78 页共取到 1558 张卡（应等于 total=1558）-> OK
跨页同城同名重复 -> 0（OK，翻页不会看到重复卡）
```

### 验收 1 的独立核对（不信任接口自己的数）

用 SQL 按**完全相同的口径**独立算了一遍（`TRIM + LOWER + 二进制比较`）：

```sql
SELECT COUNT(DISTINCT BINARY CONCAT(LOWER(TRIM(source)),0x01,LOWER(TRIM(title)),0x01,
                                    LOWER(TRIM(company_name)),0x01,LOWER(TRIM(city)))) AS groups,
       COUNT(*) AS rows_cnt
  FROM job WHERE status=1;
-- groups=1558  rows_cnt=1583  ← 与接口的 total / rawTotal 逐字一致
```

> 注意别用 `COUNT(DISTINCT source,title,company_name,city)` 对账 —— 那条会算出 **1557**，
> 差 1。原因是库的 collation 是 `utf8mb4_0900_ai_ci`，它按 UCA 规则把**全角括号 `（）`
> 与半角 `()` 视为等价**，而 Java 的字符串比较不会。实测就是这两个岗位：
> `Java高级开发（J14928）`（id=1564，全角）与 `Java高级开发(J14928)`（id=1569，半角）。
> 这类差异的方向是「Java 更保守 → 多出一张卡」，不会误合并，所以**没有**做全角归一化。

### 性能

```
dedupe=true  (size=20)  n=12  p50=81ms   min=64ms   max=125ms
dedupe=false (size=20)  n=12  p50=17ms   min=14ms   max=22ms
```

多出的 ~64ms 是「取全量轻列 + 内存分组」的成本，换来的是分页正确（见 §三 决策 1）。
两条都远低于 300ms 的门槛；`dedupe=false` 仍走原 SQL，与改前同速。

---

## 三、四个必须知道的设计决定

### 决策 1：分页在聚合**之后**（否则跨页会重复）

如果按老办法「先切 20 行、再在页内合并」，同一组会跨页出现两次
（第 1 页 3 条、第 2 页 2 条），用户翻页会看到刚看过的岗位又出现一遍 —— 那正是本单要治的病。
所以流程固定为：

```
取全量候选（7 个轻列） → 聚合 → 按卡片切 20 张 → 只把这 20 张的代表行查成完整行 → decorate
```

验收 1c「翻完 78 页无重复」就是这条的证明。

**这样做的一个副作用**：`dedupe=true` 时每一次列表请求都要扫全量轻列（1519 行 × 7 列 ≈ 60KB），
比老路径的「只查 20 行」重。这就是 81ms vs 17ms 的来源。当前规模完全够用；
如果将来岗位涨到 10 万级，需要改成 SQL 侧窗口函数分页（那时再做，现在做是过度设计）。

### 决策 2：返回体从 `IPage` 换成新 VO，但字段名保持不变

`IPage` 只能装一个 `total`，而工单要求同时给 `total`（卡片数）和 `rawTotal`（行数）。
所以新增 `JobListPageVO`，字段 `records / total / current / size / pages` 与
`IPage` 序列化出来的 JSON **逐字相同**，只多 `rawTotal` 和 `dedupe`：

- 前端 `JobList.vue` 读 `res.data.records` / `res.data.total`，**不需要改**（分页组件直接用 `total`）；
- match-service 的 `JobPageDTO` 只声明了 `records` / `total`，未知字段被 Jackson 忽略。

少了 `orders / optimizeCountSql / searchCount / maxLimit / countId` 这几个字段 ——
它们没有任何消费方（是分页插件自己的开关）。

### 决策 3：match-service 显式传 `dedupe=false`（**这条最重要**）

`dedupe` 默认 true 是为求职端列表定的，但 match-service 也通过 Feign 调同一个端点拉推荐池：

```java
for (int pageNo = 1; pageNo <= 20; pageNo++) {
    jobFeignClient.searchOnSaleJobs(pageNo, ON_SALE_PAGE_SIZE, false);  // ← T117 加的第三个参数
    ...
    if (page.getTotal() != null && all.size() >= page.getTotal()) break;  // total 现在是卡片数
}
```

不显式关掉的话：推荐池会少掉被合并的同城岗位（**推荐覆盖面变小**），
且 `page.getTotal()` 语义从「行数」变成「卡片数」。所以这里显式传 `false`，
推荐看到的数据与 T117 之前**逐字一致**。要让推荐也去重，得单独评估（那会改变推荐结果集合）。

### 决策 4：聚合键做 `trim + toLowerCase` 归一

不归一的话，`Java开发工程师` / `java开发工程师` / `JAVA开发工程师` 在同一城市同一公司
会出 3 张卡 —— 用户眼里的重复就是它们。实测这类大小写差异有 **8 组**。
转小写对中文无影响，只影响英文部分，不会误合并。

顺带让口径与库的 `utf8mb4_0900_ai_ci` 对齐（不区分大小写），否则接口算出的卡片数与
SQL 对不上账（实测差 8 组）。

用 `Locale.ROOT` 而不是默认 locale：土耳其语环境下 `"I".toLowerCase()` 会变成 `"ı"`，
同一份数据在不同机器上会算出不同的分组 —— 这种 bug 只在服务器 locale 特殊时出现，极难排查。

---

## 四、验收 6 的如实说明：行数变了，但**不是我改的**

```
T117 开始（10:32）查询：job = 1523 行
T117 结束（11:00）查询：job = 1588 行   ← +65
```

看上去像"改了数据"，但证据如下：

```sql
SELECT NOW() server_now, MAX(created_at) max_created FROM job;
-- server_now = 2026-10-26 10:54:13   max_created = 2026-10-26 10:33:19

SELECT SUM(created_at >= '2026-10-26 10:35:00') new_rows,
       SUM(updated_at >= '2026-10-26 10:35:00' AND created_at < '2026-10-26 10:35:00') updated_old_rows
  FROM job;
-- new_rows = 0    updated_old_rows = 0     ← 我的操作窗口内零写入
```

- 那 65 行是 **10:33:19 的那一批采集**（id 1587~1651，全部 liepin `*运营*` 岗），
  发生在我记录基线（10:32）之后、正式动手（10:35）之前；
- 我的全部操作（10:35~11:00）时间窗内，`created_at` 和 `updated_at` **都没有落在里面**；
- `git status` 里**没有任何 SQL 文件**改动 —— T117 一条 DDL、一条 `UPDATE` 都没执行；
- `job` 表列数仍是 28 列（T116 加完 `source_job_id` 后的值），结构未变。

补充：`COUNT(*) = 1588` 而接口 `rawTotal = 1583`，差的 5 行是 `status=0`（已下架），
列表本来就只看 `status=1`，两者口径一致。

---

## 五、前端截图与 DOM 断言（`/seeker/jobs`）

截图在 `afterEnd/sql/` 下：

| 文件 | 内容 |
|---|---|
| `t117_1_card_hint.png` | 搜索「JAVA开发工程师」的列表页全貌（10 张卡） |
| `t117_2_card_with_hint.png` | **主图**：一张卡显示「同城还有 1 条相同岗位」并已展开；右边一张显示「另有 1 个城市也在招」 |
| `t117_3_expanded.png` | 展开区特写：「同城的其它 1 条 / 智联 广州从化 薪资面议 4天前发布」 |
| `t117_4_other_cities.png` | 点「另有 N 个城市也在招」之后：搜索框变成该岗位标题、筛选全部取消 |

DOM 断言（不是只看截图）：

```
展开前：cards=10
        hints=["另有 1 个城市也在招","另有 3 个城市也在招","同城还有 1 条相同岗位 ▾","另有 1 个城市也在招"]
        expanded=0
展开后：blocks=1  rows=["智联 | 广州从化 | 薪资面议 | 4天前发布"]  openHint 带 .agg-hint--open
点跨城：点击前 kw="JAVA开发工程师" → 点击后 kw="java开发工程师"，activeFilters=0，
        结果城市=长沙雨花区/广州天河区/长沙/长沙芙蓉/广州黄埔（多个城市都在招）
```

### 「另有 N 个城市也在招」的实现方式（与工单字面的差异）

工单写「点击跳到该岗位的按城市筛选视图」。**现有列表页没有这种视图**，新造一个页面属于本单之外。
所以用了一个零新增页面的实现：**清空所有筛选 → 把搜索框设成该岗位标题 → 重查**，
用户立刻能看到这条岗位在所有城市的挂出情况，再自己点城市收窄。

这也解释了为什么用 `resetFilterState()` 而不是 `clearAll()`：后者会先按空条件请求一次全量列表，
点一下会连发两个请求、中间还闪一次全量结果。

---

## 六、构建与验证方式的两个说明

### 6.1 `npm run build` 被安全删除保护拦下（不是代码问题）

```
✓ 2298 modules transformed.
error during build:
[safe-delete][SAFE_DELETE_BULK_CONFIRM_REQUIRED] {"count":62,"threshold":50,
  "targets":["...\frontEnd\dist\assets"],"targetCount":1}
```

vite 要清空 `dist/assets`（62 个文件 > 阈值 50），被运行环境的 safe-delete 拦了。
**没有去动你的 `dist/`**，改用 `npx vite build --outDir dist-t117` 验证构建能通过：

```
✓ built in 20.36s
dist-t117/assets/JobList-CkOHpeaj.js   24.32 kB │ gzip: 8.57 kB
```

验证完 `dist-t117` 已删除。**`npm run build` 本身仍会失败**（同一个安全拦截），
这是环境限制不是代码问题 —— 你本地手动跑 `npm run build` 时如果看到同样的报错，
原因就是这个，跟 T117 无关。

### 6.2 接口实测用的是"影子实例"，没碰生产

8083 上跑的是旧代码且不能重启。所以用
`--server.port=18083 --spring.cloud.nacos.discovery.enabled=false --register-enabled=false`
起了一个**不注册到 Nacos 的影子实例**（网关与 Feign 都不会路由到它），

- 前端临时用 `.env.t117` + `vite.config.t117.mjs` 把 `/api/job` 代理到 18083（同源，绕开 CORS）；
- 两个临时文件与 `dist-t117` 验证完已删除，`vite.config.js` **一个字都没动**
  （你那条未提交的 `experimentalMinChunkSize` 保持原样）；
- 影子实例与 dev server 均已停止。

---

## 七、改动清单（10 改 4 增，未 commit）

```
 M job-service/.../controller/JobController.java        返回类型 + 日志打 cards/rawTotal
 M job-service/.../dto/JobListItemVO.java              +groupCount / otherCities / otherCityCount / duplicates
 M job-service/.../dto/JobQueryRequest.java            +dedupe（Boolean，null=默认聚合）
 M job-service/.../mapper/JobMapper.java               +selectAggRows / selectListByIds
 M job-service/.../service/JobService.java             返回类型改 JobListPageVO
 M job-service/.../service/impl/JobServiceImpl.java    旧路径抽成 searchJobsLegacy + 新增 searchJobsDeduped
 M job-service/src/main/resources/mapper/JobMapper.xml jobListColumns 加 last_seen_at；+2 条 SQL
 M match-service/.../feign/JobFeignClient.java         +dedupe 参数（推荐池显式 false）
 M match-service/.../service/impl/MatchServiceImpl.java 传 false
 M frontEnd/src/views/seeker/JobList.vue              卡片小字 + 展开区 + 跨城跳转 + 样式
?? job-service/.../dto/JobListPageVO.java              新返回体（total + rawTotal）
?? job-service/.../dto/JobDuplicateVO.java             展开区用的轻量条目
?? job-service/.../util/JobListAggregator.java         聚合器（纯函数，12 个单测覆盖）
?? job-service/src/test/.../JobListAggregatorTest.java
```

### 新增的两条 SQL

```xml
<!-- 聚合用轻列：只取决定"哪些行合成一张卡"的 7 列 -->
<select id="selectAggRows">SELECT id, source, title, company_name, city, published_at, last_seen_at
  FROM job <include refid="jobMatchConditions"/> ORDER BY published_at DESC, id DESC</select>

<!-- 聚合分页切出 20 张卡后，按 id 补成完整列表行（IN 的返回顺序不保证，调用方重排） -->
<select id="selectListByIds">SELECT <include refid="jobListColumns"/> FROM job
  WHERE status = 1 AND id IN (...)</select>
```

`jobListColumns` 多取了一列 `last_seen_at` —— 对不聚合的老路径是多传约 20 字节/行，
返回的 JSON **不变**（VO 里没有这个字段），T91 瘦身与 T17 复验口径都不受影响。

---

## 八、已知局限（三条，都没超出工单范围去改）

1. **`city` 用的是原始值**（库里存「城市+下级地区」），所以
   「北京朝阳区」与「北京海淀区」**不会**被合并。这是刻意的保守：宁可少合并，不可错合并。
   要按一级城市归一需要先过 `CityCatalog`，那属于改变聚合口径，需要你确认。
2. **全角/半角括号不归一**（`（J14928）` vs `(J14928)`），见 §二 的说明，方向是"多出一张卡"。
3. **`dedupe=true` 每次列表请求都扫一遍轻列**（60KB / 1519 行）。
   到 10 万级岗位时需要改成 SQL 侧聚合，现在做属于过度设计。

---

## 九、回滚方式

### 9.1 代码回滚（`dedupe` 参数是软开关，先试它）
前端 `fetchJobs` 里传 `dedupe: false` 即可回到逐行行为，**不用改后端**。

### 9.2 彻底回滚
```bash
cd E:/TSG/final-project-training
for f in \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/controller/JobController.java \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/dto/JobListItemVO.java \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/dto/JobQueryRequest.java \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/mapper/JobMapper.java \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/service/JobService.java \
 afterEnd/job-service/src/main/java/com/smartrecruit/job/service/impl/JobServiceImpl.java \
 afterEnd/job-service/src/main/resources/mapper/JobMapper.xml \
 afterEnd/match-service/src/main/java/com/smartrecruit/match/feign/JobFeignClient.java \
 afterEnd/match-service/src/main/java/com/smartrecruit/match/service/impl/MatchServiceImpl.java \
 frontEnd/src/views/seeker/JobList.vue ; do cp "$f.bak-t117" "$f"; done
rm afterEnd/job-service/src/main/java/com/smartrecruit/job/util/JobListAggregator.java \
   afterEnd/job-service/src/main/java/com/smartrecruit/job/dto/JobListPageVO.java \
   afterEnd/job-service/src/main/java/com/smartrecruit/job/dto/JobDuplicateVO.java
```

**没有数据库回滚** —— T117 一条写 SQL 都没执行。

---

## 十、重启后请这样验（真实环境，1 分钟）

```bash
# 1) 聚合开着（默认）
curl -H "Authorization: Bearer <token>" \
  "http://localhost:8080/api/job/list?page=1&size=20"
# 期望：total < rawTotal，records 里 source+title+company+city 无重复

# 2) 回退开关
curl -H "Authorization: Bearer <token>" \
  "http://localhost:8080/api/job/list?page=1&size=20&dedupe=false"
# 期望：total == rawTotal

# 3) 推荐没受影响（match-service 内部走 dedupe=false）
curl -H "Authorization: Bearer <token>" "http://localhost:8080/api/match/recommend?limit=20"
# 期望：条数与 T117 之前一致（推荐池没被聚合）
```
