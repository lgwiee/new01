-- ============================================================================
-- T149 —— 薪资结构化：job 表新增 salary_min_k / salary_max_k / salary_interval
-- ----------------------------------------------------------------------------
-- 为什么做（口径已更新，别引用 T145-C 的"只快 3.7ms ⇒ 不做"）：
--   T145-C 只量了查询耗时。真正的价值是 ① 摆脱 REGEXP_SUBSTR 脏 SQL
--   ② 数值列可加索引 ③ 跨平台写法统一（1-1.5万 / 8000-12000元 / 15-30K·14薪 /
--   200-300元/天 四种写法现在各写一套正则）。
--
-- 单位口径（三列怎么读）：
--   salary_min_k / salary_max_k 一律是 **K（千元）**，但**时间基由 salary_interval 决定**：
--     monthly → K/月      （15-30K → 15/30；1-1.5万 → 10/15；8000-12000元 → 8/12）
--     daily   → K/天      （200-300元/天 → 0.2/0.3，**不乘天数**折算成月薪）
--     hourly  → K/时      （50-80元/时 → 0.05/0.08，**不乘时长**）
--     yearly  → K/年      （年薪20-40万 → 200/400，**不除以 12**）
--   日/时/年**刻意不折算**：一乘就得假设"每月按几天算 / 一天按几小时算"，
--   那个假设一旦变了，历史数据全部要重算，而且没人能证明当时用的是哪个假设。
--   查询侧需要月薪等价值时自己乘，乘数写在查询里、看得见。
--
--   NULL = 面议 / 空串 / 解析失败（**不写 0**：0 会被读成"真实 0 薪"，
--   那是另一个意思，而且会让"5K以下"这一档混进一堆面议岗位）。
--
-- 幂等：MySQL 8 没有 ADD COLUMN IF NOT EXISTS，用 information_schema 判定 + PREPARE
--      （与 t116_job_source_id.sql 同一套写法）。重复执行只会打印 skipped。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t149_salary_struct.sql
-- 回滚：afterEnd/sql/t149_salary_struct_rollback.sql
-- 配套代码：com.smartrecruit.job.salary.SalaryParser（解析）、
--          SalaryBackfillRunnerTest（回填）、JobMapper.xml（筛选走这三列）
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（验收时拿它对"没丢数据"）
-- ---------------------------------------------------------------------------
SELECT '=== T149 基线（执行前） ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(salary_range IS NULL) AS salary_null,
       SUM(salary_range = '')    AS salary_empty,
       SUM(salary_range IS NOT NULL AND salary_range <> '') AS salary_nonempty
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 任务1：加三列
--   DECIMAL(10,2)：最大 99,999,999.99 K —— 年薪 20-40 万存成 200/400，
--   再大的写法（如"年薪 100-200 万"→ 1000/2000）也装得下，留足余量。
--   VARCHAR(16)：取值只有 monthly/daily/hourly/yearly 四个词，16 够且不会漂。
--   AFTER `salary_range`：三列是它的派生值，物理相邻便于人工核对。
-- ---------------------------------------------------------------------------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_min_k');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `job` ADD COLUMN `salary_min_k` DECIMAL(10,2) NULL COMMENT ''薪资下限，单位 K（时间基见 salary_interval；NULL=面议/空/解析失败）'' AFTER `salary_range`',
    'SELECT ''salary_min_k 已存在，跳过加列'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_max_k');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `job` ADD COLUMN `salary_max_k` DECIMAL(10,2) NULL COMMENT ''薪资上限，单位 K（时间基见 salary_interval；NULL=面议/空/解析失败）'' AFTER `salary_min_k`',
    'SELECT ''salary_max_k 已存在，跳过加列'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_interval');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `job` ADD COLUMN `salary_interval` VARCHAR(16) NULL COMMENT ''薪资时间基：monthly/daily/hourly/yearly；NULL=面议/空/解析失败'' AFTER `salary_max_k`',
    'SELECT ''salary_interval 已存在，跳过加列'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 任务2：索引 idx_salary_k (status, salary_min_k)
--   只为"按薪资下限筛"这一最常见场景（列表页 5 档都是 salary_min_k 的范围条件）。
--   status 放前面：列表查询恒定带 status = 1，等值前缀 + 范围后缀是最左前缀能用上的形态。
--
--   注意：**不建** (salary_min_k, salary_max_k) 联合索引 —— 区间重叠判定用不上
--   第二个字段的范围（MySQL 只能用第一段范围），白占空间。
-- ---------------------------------------------------------------------------
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_salary_k');
SET @ddl := IF(@has_idx = 0,
    'ALTER TABLE `job` ADD INDEX `idx_salary_k` (`status`, `salary_min_k`)',
    'SELECT ''idx_salary_k 已存在，跳过建索引'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：结构自检（三列 + 索引都在，且行数没变）
-- ---------------------------------------------------------------------------
SELECT '=== T149 结构自检 ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_COMMENT
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME IN ('salary_range', 'salary_min_k', 'salary_max_k', 'salary_interval')
 ORDER BY ORDINAL_POSITION;

SELECT INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_salary_k'
 ORDER BY SEQ_IN_INDEX;

SELECT COUNT(*) AS job_total_after FROM `job`;
