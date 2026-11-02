-- ============================================================================
-- T160 —— 薪资精度：job.salary_min_k / salary_max_k  DECIMAL(10,2) → DECIMAL(12,3)
-- ----------------------------------------------------------------------------
-- 为什么改（一句话：2 位小数装不下小额时薪）：
--   时薪/日薪一律按 K（千元）存，量纲是"元 ÷ 1000"，所以每一元只值 0.001K：
--     15.5元/时 → 0.0155  →  DECIMAL(10,2) 只能存 0.02   →  误差 29%
--     25元/时   → 0.025   →  存成 0.03                   →  误差 20%
--     125-145元/天 → 0.125/0.145 → 存成 0.13/0.15        →  误差 4%
--   3 位小数后：15.5元/时 → 0.016（误差 3.2%），25元/时 → 0.025（0 误差，
--   "元 ÷1000"的写法最多就 3 位小数，实际上 3 位对整数元写法是精确的）。
--
--   为什么不干脆用 4 位：4 位能把 0.0155 也装下，但"元 ÷ 1000"永远只产生 3 位小数，
--   第 4 位只有"半个元"这种写法才用得上（15.5元/时 的 5 就是半个元）。
--   工单拍板 3 位、并把 15.5 → 0.016 的四舍五入写进报告；本脚本按 3 位落地。
--
--   ⚠️ 精度提升不会改变任何<b>月薪</b>档的数值：月薪写法（15-30K / 1-1.5万 /
--   8000-12000元）最多一位小数（15.5K、1.5万），3 位只是补零（15.000）。
--   所以"开关关掉时与改前逐字一致"这条契约不受本脚本影响。
--
-- 本脚本只做结构变更（ALTER）。**数据回填不在这里做**：
--   daily/hourly 那 32 行的新精度值必须由 Java 端的 SalaryParser 重算，
--   写成 SQL 就是第二份正则，迟早与 Java 那份漂移（T149 已经踩过这个坑，
--   见 SalaryBackfillRunnerTest 的类注释）。回填入口：
--     mvn -o -pl :job-service test -Dtest=SalaryScale3BackfillT160Test -Dt160.backfill=run
--
-- 幂等：靠 information_schema 判 NUMERIC_PRECISION / NUMERIC_SCALE，
--      已经是 (12,3) 就只打印 skipped（写法与 t149_salary_struct.sql 一致）。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t160_salary_scale3.sql
-- 回滚：afterEnd/sql/t160_salary_scale3_rollback.sql
-- 前置：已按工单要求建好备份表 job_bak_t160（CREATE TABLE job_bak_t160 AS SELECT * FROM job）
-- 配套代码：SalaryParser#scale（3 位）、JobMapper.xml#salaryTierNumericOverlap（区间重叠）
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（执行前后各看一次，证明"只改了精度、没动行数"）
-- ---------------------------------------------------------------------------
SELECT '=== T160 基线（执行前） ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(salary_min_k IS NOT NULL) AS salary_parsed,
       SUM(salary_interval = 'daily')  AS daily_cnt,
       SUM(salary_interval = 'hourly') AS hourly_cnt
  FROM `job`;

SELECT COLUMN_NAME, COLUMN_TYPE, NUMERIC_PRECISION, NUMERIC_SCALE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME IN ('salary_min_k', 'salary_max_k');

-- ---------------------------------------------------------------------------
-- 第 1 步：ALTER 两列到 DECIMAL(12,3)
--   12 位总长：11 位整数 + 3 位小数 —— 最大 99,999,999.999 K。
--   年薪 20-40 万存成 200/400，再放大 5 个数量级也装得下，余量与原来 (10,2) 相同。
--   COMMENT 跟着改：列注释是"读库的人唯一的说明书"，留着旧精度就是留了个坑。
-- ---------------------------------------------------------------------------
SET @need := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'salary_min_k'
       AND (NUMERIC_PRECISION <> 12 OR NUMERIC_SCALE <> 3));
SET @ddl := IF(@need > 0,
    'ALTER TABLE `job` MODIFY COLUMN `salary_min_k` DECIMAL(12,3) NULL COMMENT ''薪资下限，单位 K（DECIMAL(12,3)；时间基见 salary_interval；NULL=面议/空/解析失败）''',
    'SELECT ''salary_min_k 已是 DECIMAL(12,3)，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @need := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'salary_max_k'
       AND (NUMERIC_PRECISION <> 12 OR NUMERIC_SCALE <> 3));
SET @ddl := IF(@need > 0,
    'ALTER TABLE `job` MODIFY COLUMN `salary_max_k` DECIMAL(12,3) NULL COMMENT ''薪资上限，单位 K（DECIMAL(12,3)；时间基见 salary_interval；NULL=面议/空/解析失败）''',
    'SELECT ''salary_max_k 已是 DECIMAL(12,3)，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 2 步：结构自检
--   期望：两列都是 decimal(12,3)，行数与基线一致（ALTER 不删行）。
-- ---------------------------------------------------------------------------
SELECT '=== T160 结构自检（执行后） ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE, NUMERIC_PRECISION, NUMERIC_SCALE, IS_NULLABLE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME IN ('salary_min_k', 'salary_max_k')
 ORDER BY ORDINAL_POSITION;

SELECT COUNT(*) AS job_total_after,
       SUM(salary_min_k IS NOT NULL) AS salary_parsed_after
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 第 3 步：32 条 daily/hourly 的**改前**快照
--   ⚠️ 这里看到的还是旧精度值（0.15 / 0.03 …），是 ALTER 保留原值的结果
--   （0.15 → 0.150，数值不变）。要变成新精度值必须跑 Java 回填：
--     mvn -o -pl :job-service test -Dtest=SalaryScale3BackfillT160Test -Dt160.backfill=run
--   回填只动 salary_min_k / salary_max_k 两列，且只对 salary_interval IN ('daily','hourly')。
-- ---------------------------------------------------------------------------
SELECT '=== 32 条 daily/hourly（回填前） ===' AS step;
SELECT id, salary_range, salary_min_k, salary_max_k, salary_interval
  FROM `job`
 WHERE salary_interval IN ('daily', 'hourly')
 ORDER BY salary_interval, id;

-- ---------------------------------------------------------------------------
-- 第 4 步：月薪档数值未受影响（ALTER 的补零是"显示变长"，不是"数值变大"）
--   期望：这一组数与 T149 报告里的完全一样；不一样说明有人趁着改精度动了口径。
-- ---------------------------------------------------------------------------
SELECT '=== 月薪档行数（改精度前后应完全一致） ===' AS step;
SELECT SUM(salary_interval = 'monthly' AND salary_min_k <  5) AS t_below5,
       SUM(salary_interval = 'monthly' AND salary_min_k >= 5  AND salary_min_k < 10) AS t_5_10,
       SUM(salary_interval = 'monthly' AND salary_min_k >= 10 AND salary_min_k < 15) AS t_10_15,
       SUM(salary_interval = 'monthly' AND salary_min_k >= 15 AND salary_min_k < 25) AS t_15_25,
       SUM(salary_interval = 'monthly' AND salary_min_k >= 25) AS t_above25
  FROM `job`
 WHERE status = 1;
