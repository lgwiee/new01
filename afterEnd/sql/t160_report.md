# T160 交付报告 —— 薪资"区间重叠判定" + 时薪/日薪精度（DECIMAL(12,3)）

执行时间：2026-11-02 09:5x　｜　库：`smart_resume` @ localhost:3306（MySQL 8.0.17）
工单：`E:\ds\_msg-t160-salary-semantics.md`

**约束核对**：真实平台请求 0 次 ｜ 前端未改（五档枚举不变）｜ 采集端未动 ｜ 未 commit ｜ 源码备份在 `afterEnd/.bak-t160/`

---

## 0. DDL 前备份（工单硬要求）

```
DROP TABLE IF EXISTS job_bak_t160;
CREATE TABLE job_bak_t160 AS SELECT * FROM job;

+----------+
| job_rows |
+----------+
|     1647 |
+----------+
+----------+
| bak_rows |
+----------+
|     1647 |
+----------+
```

备份表 1647 行 = 源表 1647 行。迁移脚本执行前后 `job` 行数都是 **1647**，`salary_min_k IS NOT NULL` 都是 **1614**（只改精度，没删没改行）。

---

## 1. 验收①：口径差异量化（salary=10-15K，同一查询、只切开关）

```
================ T160 验收1：salary=10-15K ================
开关关（按下限归桶）: 530 行  ids-md5(升序)=375e0243b40818f46b0877b0384ce306
开关开（区间重叠）  : 799 行  ids-md5(升序)=1bd7f8e91865d3c6d86b6c4c0fa06a9b
差额                : +269 行
多出来的 269 行全部满足 min<15 且 max>=10 → 它们确实可能给到 10-15K
```

### 工单记的 524 / 787 对不上，原因已查实

工单数字是 **2026-10-29 时点**的快照；这份库在 10-29 之后又入库了在招岗位：

```
SELECT '新增(>=2026-10-29)落在 10-15K 的条数' AS k, ...
+---------------------------------------------+-------------+-------------+----------+
| k                                           | numeric_hit | overlap_hit | new_rows |
+---------------------------------------------+-------------+-------------+----------+
| 新增(>=2026-10-29)落在 10-15K 的条数        |           6 |          12 |       20 |
+---------------------------------------------+-------------+-------------+----------+
```

`524 + 6 = 530`，`787 + 12 = 799`。差额 **100% 由新数据解释**，口径本身没有偏差。
（在招总数 1637，其中 10-29 及之后新增 20 条；这两条断言在
`SalaryTierT160Test#t160_1b` 里是"数据集仍是 1637 才断言 530/799，否则自动跳过并打印原因"，
免得以后爬虫每天入库把测试跑红。）

**逐条实证**：多出来的 269 行，每一行都回读库验证了 `min<15 且 (max>=10 或 max 为 NULL)`，
即"该岗位确实可能给到 10-15K"。这不是放宽容差，是重叠判定的定义。

---

## 2. 验收②：开关关时 numeric 与 legacy 逐条相同

```
================ T160 验收2：numeric vs legacy（开关关） ================
5K以下      numeric=48    legacy=48    md5 相同=true (b9c19028afa70caa1ace5540edade4aa)
5-10K     numeric=402   legacy=402   md5 相同=true (caa46c66952c3b5188067e97cf43ca30)
10-15K    numeric=530   legacy=530   md5 相同=true (375e0243b40818f46b0877b0384ce306)
15-25K    numeric=471   legacy=471   md5 相同=true (c159eaab5c41a0a617e41140ca1d3005)
25K以上     numeric=121   legacy=121   md5 相同=true (403a225a3ea4aa7867f7d8d5ea14d4c6)
```

五档**行数、集合、排序后 id 序列 MD5 全部一致**，T149 的等价性契约没被破。

### 光"行数一样"不够，还钉了 SQL 文本

```
================ T160 验收5：生成的 SQL ================
[开关关] SELECT COUNT(*) FROM job WHERE status = 1 AND salary_interval = 'monthly' AND salary_min_k >= 10 AND salary_min_k < 15
[开关开] SELECT COUNT(*) FROM job WHERE status = 1 AND salary_interval = 'monthly' AND salary_min_k < 15 AND (salary_max_k >= 10 OR salary_max_k IS NULL)
```

断言的是 `countSearchJobs` 实际执行的那条 SQL（`getBoundSql`）空白归一后**逐字相等**。
行数相同只能证明"这批数据上没差异"，文本相同才是"默认关 = 回到现状"的证明。

---

## 3. 验收③：时薪精度

```
COLUMN_NAME  COLUMN_TYPE
salary_min_k decimal(12,3)
salary_max_k decimal(12,3)

| id  | salary_range   | salary_min_k | salary_max_k | salary_interval |
|  94 | 200-350元/时   |        0.200 |        0.350 | hourly          |
```

`id=94` 的 `min = 0.200`、`max = 0.350`（且驱动读回来的 `BigDecimal.scale()` 就是 3）。

### 15.5 元/时 夹具（临时表，不碰 job 表）

```
================ T160 验收3b：15.5元/时 = 0.0155K ================
DECIMAL(10,2) → 0.02 （误差 29.0%）
DECIMAL(12,3) → 0.016 （误差 3.2%，**四舍五入**，不是 0.0155）
```

**落库值是 0.016，不是 0.0155**：3 位小数装不下第 4 位，`HALF_UP` 得 0.016。
Java 侧 `SalaryParser` 先 `setScale(3)` 收敛，所以 Java 拿到的数与库里存的是同一个数
（不留"日志里 0.0155、库里 0.016"这种差异）。

### 32 条 daily/hourly 回填：实际变了 4 行

```
| id  | salary_range   | old_min | new_min | old_max | new_max | salary_interval |
| 152 | 50-55元/时     |    0.05 |   0.050 |    0.06 |   0.055 | hourly          |
| 328 | 125-145元/天   |    0.13 |   0.125 |    0.15 |   0.145 | daily           |
| 333 | 25元/时        |    0.03 |   0.025 |    0.03 |   0.025 | hourly          |
| 935 | 138-183元/天   |    0.14 |   0.138 |    0.18 |   0.183 | daily           |
changed_rows = 4
```

- 其余 28 行数值不变（原文本来就是整元：200-350元/时 → 0.200/0.350），只是 scale 变 3 位。
- `id=152` 的**上限被纠正得更低**（0.06 → 0.055，-8.3%）：旧口径把 55 元/时四舍五入高了。
- `t160_salary_scale3.sql` 的 ALTER 只能"扩容"，找不回已经丢掉的精度，所以必须有这次重解析回填。

回填**幂等**（第二次执行）：

```
本脚本作用域    : 32 行（salary_interval IN ('daily','hourly')）
待更新 0 行 / 作用域 32 行；解析失败 0 行
已提交：0 行
幂等自检：再跑一次待更新 0 行（应为 0）
```

回填只写 `salary_min_k / salary_max_k` 两列；重解析出来的 `salary_interval` 若与原值不同会**抛异常拒绝写入**（时间基变了说明解析器退化了，不该被回填悄悄吞掉）。

---

## 4. 验收④：日薪/时薪不进月薪档（开关开）

```
五档（重叠口径）均无 daily/hourly 行 ✔
5K以下      48 行
5-10K     437 行
10-15K    799 行
15-25K    905 行
25K以上     512 行
```

五个档位**逐一**校验（不是只查 5K以下）：把每档的 id 集合回读 `salary_interval`，断言没有 `daily`/`hourly`。

---

## 5. 测试结果

```
[WARNING] Tests run: 179, Failures: 0, Errors: 0, Skipped: 2      ← job-service
[INFO]    Tests run: 68,  Failures: 0, Errors: 0, Skipped: 0      ← admin-service
job-service ....... SUCCESS
admin-service ..... SUCCESS
BUILD SUCCESS
```

2 个 skipped 都是**写库型脚本**，默认不跑（`@EnabledIfSystemProperty`，与 T149 同一套做法）：

- `SalaryBackfillRunnerTest`（T149 回填，`-Dt149.backfill=run` 才跑）
- `SalaryScale3BackfillT160Test`（T160 回填，`-Dt160.backfill=run` 才跑）

### 新增用例

| 类 | 用例 | 覆盖验收项 |
|---|---|---|
| `SalaryTierT160Test#t160_1` | 开关关/开行数 + 两侧 id 序列 MD5 + 多出行逐条验 `min<15 且 max>=10` | ① |
| `SalaryTierT160Test#t160_1b` | 基线 530/799（数据集变了自动跳过） | ① |
| `SalaryTierT160Test#t160_2` | 五档 numeric vs legacy 行数/集合/MD5 全等 | ② |
| `SalaryTierT160Test#t160_3` | `id=94` min=0.200 / max=0.350 / scale=3 | ③ |
| `SalaryTierT160Test#t160_3b` | 临时表：`0.0155` 在 (10,2) → 0.02、(12,3) → 0.016 | ③ |
| `SalaryTierT160Test#t160_4` | 五档（重叠）无 daily/hourly | ④ |
| `SalaryTierT160Test#t160_5` | 开关关时生成的 SQL 文本逐字不变 | ② |
| `SalaryParserTest#t160_1..6` | 15.5元/时→0.016、200-350元/时、150-200元/天、**1.5万/月→15**（CAST 丢小数回归）、scale 恒为 3 | ③ |

> 关键实现细节：`SalaryTierT160Test` 里的 SQL **不是手抄的**，而是直接加载
> `src/main/resources/mapper/JobMapper.xml` 走 MyBatis 解析（`XMLMapperBuilder`）。
> 手抄一份 SQL 等于在测"我自己写的第二份口径"，线上改坏了它照样绿。
>
> 另：mapper 的 `jobListColumns` 里**不含** `salary_min_k/max_k`（T91/T92 瘦身过列表列），
> 所以实体上这三列恒为 null；校验一律用 JDBC 按 id 回读，不从实体取。

### 有一处旧断言被修正（不是放宽，是变准了）

`SalaryParserTest` 里 `25元/时` 原期望 **0.03**，改后为 **0.025**。
25×0.001 = 0.025 本来就装得下 3 位小数；旧值 0.03 是 2 位小数的四舍五入产物（误差 20%）。
这条属于"精度提升后旧期望值本身是错的"，已在用例里写明来历。

---

## 6. 迁移 / 回滚脚本（且做了 DDL 往返验证）

| 文件 | 作用 |
|---|---|
| `afterEnd/sql/t160_salary_scale3.sql` | `(10,2)` → `(12,3)`，幂等（`information_schema` 判精度），自带基线/自检/月薪档行数 |
| `afterEnd/sql/t160_salary_scale3_rollback.sql` | `(12,3)` → `(10,2)`，幂等；附"从 `job_bak_t160` 捞回三列"的可选段（默认注释） |
| `job-service/src/test/.../SalaryScale3BackfillT160Test.java` | 32 条回填（`-Dt160.backfill=run`） |

**往返实测**（证明两个脚本都真能跑，不是交付一份没执行过的 SQL）：

1. 跑回滚 → `decimal(10,2)`，32 行回到 `0.13 / 0.15 / 0.03` 这类两位值；
2. 再跑迁移 → `decimal(12,3)`，行数 1647、可解析 1614、月薪档 48/402/530/471/121 全部不变；
3. 再跑回填 → `待更新 4 行` → 提交 → 幂等自检 0 行；
4. 最终状态与迁移-回填一次到位的结果**完全一致**（`id=94` 仍是 0.200）。

回滚会丢精度的行是上面那 4 条（`0.025→0.03`、`0.016→0.02` 之类），这是"缩小小数位"的定义决定的，
脚本头部已逐条写明；要逐字节复原就走脚本里第 2 步（从 `job_bak_t160` 捞回）。

---

## 7. 开关与回退手册

| 开关 | 默认 | 位置 | 关掉的含义 |
|---|---|---|---|
| `job.filter.salary-overlap.enabled` | **false** | `JobServiceImpl#salaryOverlapFilterEnabled` | 回到"按下限归桶"，SQL 文本逐字不变（验收 5 已钉） |
| `job.filter.salary-numeric.enabled` | true（T149） | `JobServiceImpl#salaryNumericFilterEnabled` | 回到 REGEXP 老路（与 numeric 结果等价） |

两个开关都**没写进 yaml**，全靠 `@Value` 默认值 —— 与 T149 的处理一致（生产行为由代码默认值定，
配置项只在需要临时切换时加）。要开重叠判定：`-Djob.filter.salary-overlap.enabled=true`
或 yaml 里加一行。

XML 里的三选一优先级：`salaryOverlap` → `salaryNumeric` → `legacy`。
overlap 排最前是因为它读的就是 T149 那两列（同一前提），只开它也能用；两个都开时它优先。

---

## 8. 改动清单

```
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/entity/Job.java          （注释：12,3 与精度说明）
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/mapper/JobMapper.java    （6 个方法加 @Param salaryOverlap）
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/salary/SalaryParser.java （scale 2 → 3）
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/service/impl/JobServiceImpl.java （开关 + 10 处调用点）
 M afterEnd/job-service/src/main/resources/mapper/JobMapper.xml                     （新片段 + 三选一）
 M afterEnd/job-service/src/test/java/com/smartrecruit/job/salary/SalaryParserTest.java     （精度用例 + 修正 25元/时）
 M afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/T146ListOptTest.java（补第 13 个参数）
?? afterEnd/job-service/src/test/java/com/smartrecruit/job/mapper/SalaryTierT160Test.java  （新）
?? afterEnd/job-service/src/test/java/com/smartrecruit/job/salary/SalaryScale3BackfillT160Test.java（新）
?? afterEnd/sql/t160_salary_scale3.sql / _rollback.sql                             （新）
```

备份：`afterEnd/.bak-t160/job-service/`（7 个待改文件的原样副本）。

---

## 9. 需要你拍板的两件事（本单未处理）

1. **库里多出两个不是本单产物的迁移脚本**：
   `afterEnd/sql/t160_salary_precision.sql`、`afterEnd/sql/t160_salary_precision_rollback.sql`
   （mtime 09:58，内容与我的 `t160_salary_scale3*.sql` 做同一件事，但引用了不存在的
   `SalaryPrecisionBackfillT160Test`）。**不是我创建的**，我没有删、没有改。
   建议删掉，避免以后有人随手跑了另一份；要删我可以做，等你一句话。
2. **`DECIMAL(12,4)` 的取舍**：工单说"更倾向 4 位就写报告说明"。我按 3 位落地（工单默认），
   代价是"X.5 元/时"这类写法仍有 3.2% 误差（0.0155 → 0.016）。若要 0 误差得 4 位，
   但那会牵动 `SalaryParser` 的 scale、全部用例与一次新迁移 —— 现在库里 32 条 daily/hourly
   里没有一条是"半个元"的写法（最接近的是 125/145 这种整元），所以 3 位是够的。

---

## 10. 报告未覆盖 / 已知限制

- 重叠判定下**同一岗位会同时出现在相邻两档**（8-13K 既进 5-10K 也进 10-15K）。这是语义本身的
  结果，不是缺陷；但"五个档位行数相加 > 在招总数"以后是正常现象（现在 48+437+799+905+512 ≫ 1637）。
- 前端五档枚举、分页、去重聚合**一行没动**；重叠判定只在开关打开时生效，默认仍是旧口径。
- 未做 HTTP 层验收（服务进程归 DSH 重启，本单按约束只碰 DB 与 Java）。要看接口层结果时，
  起服务后 `curl 'localhost:8080/job-service/api/job/search?salary=10-15K'` 对比 total 即可。
