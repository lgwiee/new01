-- ============================================================================
-- T103 回滚 —— 撤掉 jd_text / jd_source
-- ----------------------------------------------------------------------------
-- ⚠️ 执行顺序（反过来会出事）：
--   1) 先把 job-service / admin-service 的代码回滚到 T103 之前（或用 .bak-t103 覆盖）；
--   2) 再执行本脚本。
--   如果先 DROP COLUMN、后回滚代码，老代码里的 Job 实体还没有这两个字段，本来也不会写它们
--   —— 但新代码（实体有 @TableField("jd_text")）在列被删掉之后 insert 会报
--   `Unknown column 'jd_text'`，整个采集入库会全失败。所以"先代码、后库"。
--
-- 两种回滚力度，按需要选一种：
--   方案A（推荐，保守）：只置 NULL，保留空列。代码回滚后这两列没人读写，零副作用；
--                        想重新回填直接跑 t103_job_jd_text.sql 即可。
--   方案B（彻底）：DROP COLUMN。列删了，正向脚本重跑会重新 ADD。
--
-- 共同点：**description 不需要恢复** —— 本任务从头到尾没改过它（标签串原样留在原处），
-- 这就是"把 JD 拆出去"这个设计天然可回滚的原因。
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 方案A：把回填进去的 jd_text 清空（列保留）
--   只清 jd_source 是本次任务写的两类值，避免误伤将来"手工录入"的正文。
--   如果确认这两列只由 T103 写入过，也可以直接 `UPDATE job SET jd_text=NULL, jd_source=NULL;`
-- ---------------------------------------------------------------------------
UPDATE `job`
   SET `jd_text`   = NULL,
       `jd_source` = NULL
 WHERE `jd_source` IN ('raw_fallback', 'detail');

-- 校验：应为 0
-- SELECT COUNT(*) AS remaining FROM job WHERE jd_text IS NOT NULL;

-- ---------------------------------------------------------------------------
-- 方案B：彻底删列（幂等）
--   注意：列删掉后，实体里的 @TableField("jd_text") 会让 insert 失败 —— 必须先回滚代码。
-- ---------------------------------------------------------------------------
-- SET @has_jd_text := (
--     SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'jd_text');
-- SET @ddl := IF(@has_jd_text > 0, 'ALTER TABLE `job` DROP COLUMN `jd_text`', 'SELECT 1');
-- PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
--
-- SET @has_jd_source := (
--     SELECT COUNT(*) FROM information_schema.COLUMNS
--      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'jd_source');
-- SET @ddl := IF(@has_jd_source > 0, 'ALTER TABLE `job` DROP COLUMN `jd_source`', 'SELECT 1');
-- PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;
