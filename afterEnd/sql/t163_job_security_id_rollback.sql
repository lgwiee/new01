-- ============================================================================
-- T163 回滚 —— 删除 job.security_id
-- ----------------------------------------------------------------------------
-- 回滚会**丢数据**：security_id 只能从平台搜索结果里重新拿，删了就回到了
-- "补 JD 靠标题重搜、命中率 13%" 的状态。所以：
--   ① 只回结构（本脚本）：库里的值随列一起消失，但 job 表其余列一个字符都不动；
--      代码侧把 Job#securityId、JdBackfillTarget#securityId、runSecurityIdDetails
--      一并回退（见 .bak-t163/ 下的改前副本）。
--   ② 想留个底：删列前把值导出来
--        CREATE TABLE job_security_id_bak_t163 AS
--        SELECT id, source, security_id FROM job WHERE security_id IS NOT NULL;
--      这一步**默认注释掉**：本单的验收要求是"回滚脚本可执行"，
--      而不是"顺手在库里多留一张表"。需要时手工打开。
--
-- ⚠️ 顺序要求：先回代码，再跑本脚本。
--   反过来是"旧代码 + 多一列"：不报错（旧代码根本不读这列），但
--   新代码一旦再启动，insert 会带上一个不存在的列 → 整批入库全红。
--
-- 幂等：列不存在就只打印 skipped。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t163_job_security_id_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

SELECT '=== T163 回滚基线 ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(source = 'boss') AS boss_cnt
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 第 0 步（可选）：删列前先把值存一份
--   ⚠️ 只在确认要长期保留这批 security_id 时才打开 —— 它不会自动清理。
-- ---------------------------------------------------------------------------
-- CREATE TABLE IF NOT EXISTS `job_security_id_bak_t163` AS
-- SELECT id, source, security_id FROM `job` WHERE security_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- 第 1 步：删列
-- ---------------------------------------------------------------------------
SET @need := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'security_id');
SET @ddl := IF(@need > 0,
    'ALTER TABLE `job` DROP COLUMN `security_id`',
    'SELECT ''job.security_id 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 2 步：自检
--   期望：列查询 0 行；job 行数与回滚基线一致。
-- ---------------------------------------------------------------------------
SELECT '=== T163 回滚后结构（应为 0 行） ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME = 'security_id';

SELECT COUNT(*) AS job_total_after
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 第 3 步（可选）：备份表要不要留
--   job_bak_t163 是"加列之前"的整表快照，回滚之后再留着没有意义
--   （它与当前 job 表逐行相同），但也**不会自动删** —— 删不删由人决定：
--     DROP TABLE job_bak_t163;
-- ---------------------------------------------------------------------------
