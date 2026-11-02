-- ============================================================================
-- T160 回滚 —— 薪资精度 DECIMAL(12,3) → DECIMAL(10,2)
-- ----------------------------------------------------------------------------
-- 回滚会**丢精度**（这是精度的定义，不是 bug）：
--   0.025 → 0.03    0.016 → 0.02    0.125 → 0.13    0.055 → 0.06
--   MySQL 在 MODIFY COLUMN 缩小小数位时按 HALF_UP 四舍五入，
--   得到的就是"改精度之前库里的那个值" —— 所以只要没人重新跑过回填，
--   本脚本执行完的数据与 T160 之前逐行一致。
--
-- 三层回滚，按需要选：
--   ① 只回结构（本脚本第 1 步）：代码侧把 SalaryParser 的 scale 改回 2 即可。
--      数据看起来完全回到改前（上面那四个数是等价的）。
--   ② 回结构 + 从备份表捞回三列（本脚本第 2 步，默认注释掉）：
--      适用于"回填脚本跑过、想逐字节回到 T160 之前"。
--      备份表 job_bak_t160 是 DDL 之前按工单要求建的（CREATE TABLE … AS SELECT * FROM job），
--      它的两列是旧的 DECIMAL(10,2)。
--   ③ 回 Excel 级兜底：job_bak_t160 里还有整行快照，必要时可按 id 逐列比对。
--
-- ⚠️ 顺序要求：先回代码（SalaryParser#scale → 2 + 关掉 overlap 开关），再跑本脚本。
--   反过来也行，但中间那一刻是"新代码 + 旧精度"，入库的小额时薪会被 MySQL 悄悄四舍五入
--   到 2 位 —— 不报错、只是精度丢了。
--
-- 幂等：已经是 (10,2) 就只打印 skipped。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t160_salary_scale3_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

SELECT '=== T160 回滚基线 ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(salary_interval = 'daily')  AS daily_cnt,
       SUM(salary_interval = 'hourly') AS hourly_cnt
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 第 1 步：结构回到 DECIMAL(10,2)
--   COMMENT 一起回到 T149 的原文（别留下"DECIMAL(12,3)"这种骗人的说明书）。
-- ---------------------------------------------------------------------------
SET @need := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'salary_min_k'
       AND (NUMERIC_PRECISION <> 10 OR NUMERIC_SCALE <> 2));
SET @ddl := IF(@need > 0,
    'ALTER TABLE `job` MODIFY COLUMN `salary_min_k` DECIMAL(10,2) NULL COMMENT ''薪资下限，单位 K（时间基见 salary_interval；NULL=面议/空/解析失败）''',
    'SELECT ''salary_min_k 已是 DECIMAL(10,2)，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @need := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'salary_max_k'
       AND (NUMERIC_PRECISION <> 10 OR NUMERIC_SCALE <> 2));
SET @ddl := IF(@need > 0,
    'ALTER TABLE `job` MODIFY COLUMN `salary_max_k` DECIMAL(10,2) NULL COMMENT ''薪资上限，单位 K（时间基见 salary_interval；NULL=面议/空/解析失败）''',
    'SELECT ''salary_max_k 已是 DECIMAL(10,2)，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 2 步（可选）：从 job_bak_t160 捞回 daily/hourly 的三列
--   为什么默认注释掉：第 1 步的 ALTER 已经把值四舍五入回改前的样子，
--   逐行验证过等价（见交付报告）。只有当"回填把某些行算出了不同的数"
--   需要逐字节复原时才打开它 —— 打开前先确认备份表还在：
--     SELECT COUNT(*) FROM job_bak_t160;
-- ---------------------------------------------------------------------------
-- UPDATE `job` j
--   JOIN `job_bak_t160` b ON b.id = j.id
--    SET j.salary_min_k   = b.salary_min_k,
--        j.salary_max_k   = b.salary_max_k,
--        j.salary_interval = b.salary_interval
--  WHERE j.salary_interval IN ('daily', 'hourly');

-- ---------------------------------------------------------------------------
-- 第 3 步：自检
-- ---------------------------------------------------------------------------
SELECT '=== T160 回滚后结构 ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE, NUMERIC_PRECISION, NUMERIC_SCALE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME IN ('salary_min_k', 'salary_max_k')
 ORDER BY ORDINAL_POSITION;

SELECT '=== 32 条 daily/hourly（回滚后；应回到 0.15 / 0.03 这种两位小数） ===' AS step;
SELECT id, salary_range, salary_min_k, salary_max_k, salary_interval
  FROM `job`
 WHERE salary_interval IN ('daily', 'hourly')
 ORDER BY salary_interval, id;
