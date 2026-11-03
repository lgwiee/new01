# T166 验收报告：JD 正文 HTML 标签清洗 + 采集端过期测试

> 执行日期：2026-11-03 16:2x ~ 16:5x（本机，未 commit）
> 改动面：`job-service` 1 个类 + 2 个新测试文件；采集端仅 `tests/test_platforms_cmd.py`
> 前端 / `jobListColumns` / `platforms.py` / 依赖清单：**零改动**

---

## 一、结论先说

| 项 | 目标 | 实测 | 结果 |
|---|---|---|---|
| 洗后 `jd_text LIKE '%<div>%'` | 0 | **0** | ✅ |
| 洗后任意 `jd_text` 含 HTML 标签 | 0 | **0**（144 → 0） | ✅ |
| 回填幂等（跑两次） | 第二次 updated=0 | 第一遍 **140**（另有 4 行在调试中被洗过）→ 第二遍 **0** | ✅ |
| 正文是否被吃掉 | 不许缩水 | 144/144 行**非空白字符逐字相同**，丢失 **0 行** | ✅ |
| `mvn -pl :job-service,:admin-service -am test` | 全绿 | job **225** 通过 / admin **75** 通过，BUILD SUCCESS | ✅ |
| `pytest tests/test_platforms_cmd.py -q` | 4 failed → 全绿 | **4 failed → 12 passed** | ✅ |
| 平台请求 | 0 次 | 0 次（见 §六） | ✅ |

**一句话**：脏数据已清干净，清洗口径落在后端提取层（一处），采集端那 4 条"平台一多就红"的断言改成从 registry 推导。

---

## 二、① JD 正文 HTML 标签

### 2.1 数据核对（改动前，只读 SQL）

```
在招 total                 1719
有 JD（非空）                904
jd_text 含 "<div>"          127   ← 工单数字，复现一致
   raw_fallback             112
   detail                    15
jd_text 含任意真标签          144   ← 比工单多发现 17 行（<ol>/<li>/<ul>，不是 div）
jd_text 含 HTML 实体          15
```

**多出来的 17 行**：工单按 `<div>` 统计，实际还有 17 行是 `<ol><li>…</li></ol>` 形态（智联富文本列表）。
本单一并按标签处理（清洗是通用的），所以备份与回填的目标集合是 **144 行**，其中包含工单说的那 127 行。

### 2.2 备份（先备份，再动手）

```sql
CREATE TABLE job_bak_t166 AS
SELECT id, jd_text FROM job
WHERE jd_text REGEXP '</?[a-zA-Z][a-zA-Z0-9]*[^<>]*>';
```

| 项 | 值 |
|---|---|
| `job_bak_t166` 行数 | **144** |
| 其中含 `<div>` | 127 |
| 原文字符总数 | 100,053 |

回滚一条命令即可：
```sql
UPDATE job j JOIN job_bak_t166 b ON b.id = j.id SET j.jd_text = b.jd_text;
```

### 2.3 清洗实现位置（工单要求：`jdFromRawText` / `applyJd` 共用那层）

`JobIngestServiceImpl`：

```
resolveJdText(item)                     ← detail 通道（采集端 description 字段）
  └─ prepareJdText(fromField)           ← ★ 共用层
jdFromRawText(rawText)                  ← raw_fallback 通道（智联/猎聘塞在 raw_text 里）
  └─ prepareJdText(jd)                  ← ★ 共用层
        └─ truncate(htmlToPlainText(raw), 16000)
```

- `prepareJdText` 是**唯一入口**，`htmlToPlainText` 是**唯一实现**（包级可见，一次性回填与单测调的是同一个函数）。
  `jdFromRawText` 同时被日常入库和 T165 的本地提取回填复用，所以"入库洗了、回填没洗"这种分叉结构上不存在。
- **先洗标签再截断**：反过来的话，16000 字的上限是拿"带标签的长度"去卡的，正文会被多切一截。
- 口径：块级标签 → 换行；其余标签剥掉；常见实体反转义；行内空白折叠；连续空行 ≤2。
- 额外做了一件事（工单未写，但不做会伤正文）：`<ol><li>` 的**条目边界保留成换行**。
  17 行是列表形态，只剥 `</li>` 会让"…负责质检。负责记录数据…"粘成一整段——标签删干净了，可读性反而更差。
- 不引入任何依赖（纯 `java.util.regex`），**不动前端**（仍是 `{{ job.jdText }}` + `pre-wrap`）。

### 2.4 抽 5 行 before / after

| id | 来源 | before 长度 | after 长度 | 保留 | before 首 40 字 | after 首 40 字 |
|---|---|---|---|---|---|---|
| 300 | raw_fallback | 666 | 642 | 96.4% | 优势亮点：国企员工，缴纳五险一金！开车出行必买、室内办公无需外出！内部晋升空间大 | 同左（这行本就干净，只折叠了排版空白） |
| 319 | raw_fallback | 141 | 80 | 56.7% | `扫地机器人一类<div>  试用期3000+提成 次月4500-10000</d` | `扫地机器人一类\n试用期3000+提成 次月4500-10000\n休一个15-` |
| 322 | raw_fallback | 270 | 194 | 71.9% | `工作职责：\n<ol>  <li>按照产品工艺文件及操作规范，完成零部件的加工测` | `工作职责：\n\n按照产品工艺文件及操作规范，完成零部件的加工测试等生产任务；\` |
| 337 | raw_fallback | 448 | 121 | 27.0% | `<div></div><div> <div></div> \n【工作内容】\n通` | `【工作内容】\n通过电话热线、在线交互方式解答客户疑问，为人身险等保险产品使用者` |
| 1105 | detail | 262 | 204 | 77.9% | `<div> <div>  职位描述 </div>参与财务、人力、IT、行政、法务` | `职位描述\n参与财务、人力、IT、行政、法务、采购方向独立系统建设\n任职要求\` |

**关于"长度"**：总字符 100,053 → 86,849（86.8%）。
单行最低的是 337（448 → 121，27%），原因是原文 448 字里有 **327 字是空的 `<div>` 脚手架**：

```
<div></div><div> <div></div> 【工作内容】 … <div> <div></div> <div>   <div>   </div> </div> …
```

它洗后是：`【工作内容】…【工作时间】…【薪资待遇】…`——一字不差。

所以"缩水"这件事不能只看长度，必须看不含空白的字符：
**144 行逐行比对（去掉标签、去掉全部空白后）→ 差异 0 行**。这才是"只删了标签、没吃正文"的证据。

### 2.5 回填与幂等

一次性回填：`T166JdHtmlBackfillTest`（手动触发，默认 skipped，`mvn test` 不会动库）

```
mvn -o -pl :job-service -am -Dtest=T166JdHtmlBackfillTest \
    -Dsurefire.failIfNoSpecifiedTests=false -Dt166.backfill=true test
```

实测输出：

```
[T166] 待洗脏行(含任意标签) = 140，备份表 job_bak_t166 = 144 行
[T166] 第一遍 updated = 140，剩余脏行 = 0
[T166] 第二遍 updated = 0，剩余脏行 = 0
```

（144 → 140 是因为第一次试跑在缩水闸上停过一次，已洗 4 行；护闸触发见 §2.6）

安全阀：备份表不存在 / 行数不足待洗行数 → 直接失败，不动库；逐行 `UPDATE … WHERE id=? AND jd_text=?`；
洗后为空、或洗后长度低于"正文本身（去标签后的非空白字符）"的 85% → 立即中止。

### 2.6 踩到的坑（如实记）

1. **缩水闸的分母写错了一次**：第一版按"原文长度"算比例，id=319 从 141 降到 80（56.7%）直接被判"吃掉正文"而中止。
   查了一下发现那 141 字里 55 字是 `<div></div>`，正文只占 77 字 —— **分母该是正文长度，不是原文长度**。
   改成"去标签后的非空白字符数"，闸门才对准了要防的东西。
2. **`<div>a</div><div>b</div>` 会多出空行**：每个标签各写一个 `\n` 就变成 `a\n\nb`；
   只在一侧写又会把 `扫地机器人一类<div>试用期…` 里标签前那半句并到下一段行首（真实数据两种形态都有）。
   最终用"行级/段落级两种内部标记 + 相邻标记串合并"解决，`<p>` 仍保留空行，`<div>/<li>` 只断一次。
3. **`1<2` / `年龄<35` / `模板 <T>` 不能当标签**：标签正则要求 `<` 后是字母，且单字母标签只认小写
   （`<b>` 是标签，`<T>` 是泛型写法）。实测正文里确实有这种半角尖括号（单测 T166-7 锁住）。
   回填用的是收紧前的版本，事后核对备份表里 `</?[A-Z](非字母数字|$)` 命中 **0 行**，
   所以这次收紧对已回填的 144 行没有任何影响（正文零丢失的结论不变）。
4. **`updated_at` 会被顺带刷新**：`job.updated_at` 是 `ON UPDATE CURRENT_TIMESTAMP`，所以这 144 行的
   `updated_at` 变成了回填时刻。查了一遍排序口径：列表走 `ORDER BY last_seen_at DESC, id DESC`，
   唯一按 `updated_at` 排的是 `selectProbeJob`（测试用的探针查询），**用户可见的排序不受影响**。
   如果 DSH 在意 `updated_at` 的原值，备份表里没有这一列 —— 需要的话只能整体回滚 jd_text（见 §七）。

---

## 三、② 采集端 `test_platforms_cmd.py` 4 条失败

### 3.1 改动前 / 改动后（同一条命令）

```
$ .venv/Scripts/python.exe -m pytest tests/test_platforms_cmd.py -q
改动前：4 failed, 8 passed in 0.95s
改动后：12 passed in 0.70s
```

改动前 4 条失败的具体原因（**都是"平台变多了"，不是功能坏了**）：

| 失败用例 | 断言 | 实际 |
|---|---|---|
| `test_platforms_outputs_local_capability_matrix` | legend 键集合 == 4 个 | 多了 `collector_only`（liepin 引入） |
| `test_platforms_json_payload_includes_status_legend` | 同上 | 同上 |
| `test_platforms_can_filter_by_capability_status_groups` | `count == 3` | `4` |
| `test_platforms_can_filter_by_blocked_capability` | `not_supported == ["qiancheng"]` | `["liepin", "qiancheng"]` |

### 3.2 怎么改的（只改测试文件，`platforms.py` 一行没动）

- 新增 `_candidate_platform_names(payload)`：**从 registry 推导**候选平台清单
  `[name for name in list_platforms() if name not in payload["data"]["aliases"]]`，别名（51job）自动排除。
  下次再加平台，这些断言自动跟着走，不会再红。
- `count == 3` → `count == len(_candidate_platform_names(payload))`。
- `status_groups` 的整表 hardcode → 两条**结构性**断言：
  ① 分组是候选平台的全划分（`sorted(flatten(groups)) == sorted(candidate_names)`）；
  ② 每个平台所在的分组与它自己那条能力的 raw 状态一一对得上（避免抄一份期望表）。
- legend 的 4 键相等 → **契约四态必须都在**（`CONTRACT_CAPABILITY_STATUSES ⊆ legend`）+ **legend 不许出现平台矩阵里没用到的状态**
  （`set(legend) ⊆ 实际出现过的状态`）。前者防"少一个语义"，后者防"留个没人维护的死条目"，都不写死个数。
- 仍然写死的只有**行为契约**：`zhilian/zhipin` 的写操作被低风险模式阻断、`qiancheng` 的写能力没接、`qiancheng` 是 placeholder。
  这些与"平台有几个"无关，本来就该写死。

### 3.3 "其余测试不受影响"的证明

只改了 `tests/test_platforms_cmd.py` 一个文件（`git status` 见 §五）。另外做了一次**全量收集**
（`pytest tests/ --collect-only`，不执行、不出网）：

```
1462 tests collected in 2.70s
```

没有导入级破坏。整套没有全跑：那 1462 条里有会发真实请求的用例，而采集端此刻正在跑自己的调度，
本单的硬约束是"平台请求 0 次"，所以不拿真实请求去换一份更好看的报表。

---

## 四、`mvn` 两模块

```
mvn -o -pl :job-service,:admin-service -am test
Reactor: afterEnd SUCCESS / common SUCCESS / job-service SUCCESS / admin-service SUCCESS
job-service : Tests run: 225, Failures: 0, Errors: 0, Skipped: 4
admin-service: Tests run: 75, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

- job-service 的 4 条 skipped：3 条是原有的（`SalaryTierT160Test` / `SalaryBackfillRunnerTest` / `SalaryScale3BackfillT160Test`），
  1 条是本次的一次性回填 `T166JdHtmlBackfillTest` —— 它默认 skipped 是设计，避免 `mvn test` 顺手改库。
- 新增单测 `JdHtmlCleanT166Test` **8 条全绿**：div/多行标签/`<ol><li>`/实体/幂等/不吃正文/不误伤 `1<2`/提取链真的接了。

---

## 五、硬约束核对

| 约束 | 状态 |
|---|---|
| 不改前端 | ✅ `frontEnd/` 零改动（`git status` 无 frontEnd 条目） |
| 不引依赖 | ✅ 只用 `java.util.regex`；`pom.xml` / `package.json` 未动 |
| 不动 `jobListColumns` | ✅ 未触碰 |
| 不重启 8083/8085 | ✅ 全程只 `mvn compile/test`，没有 start/restart，也没有 kill 任何进程 |
| 不 commit | ✅ 未 commit |
| 备份 `.bak-t166/` | ✅ `afterEnd/.bak-t166/job-service/JobIngestServiceImpl.java`、`boss-agent-cli/.bak-t166/test_platforms_cmd.py` |
| 采集端只改测试文件 | ✅ `git diff --stat` 里只有 `tests/test_platforms_cmd.py` 是本次改的（其余 11 个文件是本单之前的未提交改动，未触碰） |
| 主仓只改 job-service | ✅ 只 `JobIngestServiceImpl.java` + 2 个新增测试 |

主仓 `git status`：
```
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/service/impl/JobIngestServiceImpl.java
?? afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/JdHtmlCleanT166Test.java
?? afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/T166JdHtmlBackfillTest.java
```

---

## 六、平台请求 0 次的证据

- **Java 侧**：`JdHtmlCleanT166Test` 全程 mock `BossApiClient`，T166-8 显式断言
  `response.getDetailCalls() == 0`；没有任何用例走网络。回填走 JDBC 直连 MySQL，连 `JobIngestService` 都不实例化。
- **采集端**：`pytest` 全部是 `CliRunner` 本地调用，`platforms` 命令本身不创建任何 client
  （`platform_capabilities` 的注释原话：local-only metadata without creating clients）。
- 全程没有调用采集端 HTTP 接口，没有触发任何平台的搜索/详情。

---

## 七、回滚

```sql
-- 数据
UPDATE job j JOIN job_bak_t166 b ON b.id = j.id SET j.jd_text = b.jd_text;
-- 备份表确认后可按需 DROP TABLE job_bak_t166;
```
```bash
# 代码
cp afterEnd/.bak-t166/job-service/JobIngestServiceImpl.java \
   afterEnd/job-service/src/main/java/com/smartrecruit/job/service/impl/
rm afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/JdHtmlCleanT166Test.java
rm afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/T166JdHtmlBackfillTest.java
cp boss-agent-cli/.bak-t166/test_platforms_cmd.py boss-agent-cli/tests/
```

---

## 八、留给 DSH 的（不自己动）

1. **8083 还跑着旧代码**：清洗只在"新进程"里生效。本单说了不重启，所以现在**入库路径仍是旧逻辑**；
   DSH 重启 job-service 之后，新采集进来的 JD 才会自动洗干净（历史 144 行已经洗完，不需要再跑回填）。
2. `job_bak_t166` 保留着（144 行），确认没问题后可自行 `DROP`。
3. 采集端那 11 个文件的未提交改动与本单无关，我没有碰，也没有替它们做任何决定。
