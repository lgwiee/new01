-- ============================================================================
-- T149 回滚 —— 删除 job.salary_min_k / salary_max_k / salary_interval 与 idx_salary_k
-- ----------------------------------------------------------------------------
-- 什么时候用：T149 的数值筛选出问题、要退回 REGEXP 分支时。
--
-- ★ 两步走，不要直接删列：
--   1) 先把 job-service 的开关关掉（job.filter.salary-numeric.enabled=false，
--      或直接用 T149 之前的 job-service 包），确认功能恢复 —— 这时三列还在，
--      代码也不读它们，是安全的中间态；
--   2) 再执行本脚本删列。
--   反过来的顺序（先删列、后停代码）会出现 Unknown column，列表页直接 500 ——
--   T116 加 source_job_id 时记过同一个坑。
--
-- 删列后**不需要**回填任何东西：salary_range 原文一直是唯一真相，从没被改过。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t149_salary_struct_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

SELECT '=== T149 回滚前基线 ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(salary_min_k IS NOT NULL) AS with_min_k
  FROM `job`;

-- 索引先删（列被删时 MySQL 会连带删掉只含该列的索引，但 idx_salary_k 还含 status，
-- 显式删除让每一步都可单独核对，失败也能定位在哪一步）。
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_salary_k');
SET @ddl := IF(@has_idx > 0,
    'ALTER TABLE `job` DROP INDEX `idx_salary_k`',
    'SELECT ''idx_salary_k 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_min_k');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `job` DROP COLUMN `salary_min_k`',
    'SELECT ''salary_min_k 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_max_k');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `job` DROP COLUMN `salary_max_k`',
    'SELECT ''salary_max_k 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'salary_interval');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `job` DROP COLUMN `salary_interval`',
    'SELECT ''salary_interval 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SELECT '=== T149 回滚后自检（应为 0 列 / 0 索引 / 行数不变） ===' AS step;
SELECT COUNT(*) AS cols_left
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME IN ('salary_min_k', 'salary_max_k', 'salary_interval');

SELECT COUNT(*) AS idx_left
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_salary_k';

SELECT COUNT(*) AS job_total_after FROM `job`;
