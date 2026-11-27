-- ============================================================================
-- T230 回滚 —— 删掉 apply_queue 的来源维度与会话摘要
-- ----------------------------------------------------------------------------
-- 回滚会**丢数据**，两处，先看清楚再跑：
--   ① apply_queue.source 没了 → INBOUND 行与 SEARCH 行不再可区分。
--      它们的 job_url 若是合成键（inbound:…）还认得出来，真岗位链接的就跟
--      "我搜到的"混在一起了。想留个底：删列前先把 INBOUND 行导出来
--      （第 0 步，默认注释掉）。
--   ② apply_queue.inbound_summary 没了 → "对方说"的最后一句消失，采集端只给
--      "当前最后一句"，回滚再重跑也拿不回更早的那句。
--
-- ⚠️ 顺序要求：先回代码，再跑本脚本。
--   反过来是"新代码 + 少两列"：ApplyQueue 实体带 source / inboundSummary，
--   MyBatis-Plus 的 insert / updateById 会写不存在的列 → 检索入库与 INBOUND 同步
--   整批报 Unknown column，列表查询也一样。旧代码 + 多两列则不报错（旧代码不读它们）。
--
-- 索引顺序：必须先 DROP INDEX idx_user_source，再 DROP COLUMN source。
--   MySQL 对"删掉索引里的列"的处理是**把这一列从索引里摘掉**，不是删整个索引 ——
--   idx_user_source(user_id, source) 在删掉 source 之后会退化成只剩 user_id 的索引，
--   留下一个没人用、名字还对不上的索引。所以显式先删。
--
-- 幂等：列/索引不存在就只打印 skipped。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t230_apply_source_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

SELECT '=== T230 回滚基线 ===' AS step;
-- 基线统计不能写死列名：第二次回滚时 source / inbound_summary 已经不存在，
-- 直接 SELECT 它们会在第一步就报 Unknown column，后面的存在性检查根本没机会跑。
SET @has_source_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'source');
SET @has_summary_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'inbound_summary');
SELECT COUNT(*) AS apply_queue_total
  FROM `apply_queue`;
SET @baseline_sql := IF(@has_source_col > 0,
    'SELECT SUM(source = ''INBOUND'') AS inbound_cnt FROM `apply_queue`',
    'SELECT ''source 已不存在，跳过 INBOUND 计数'' AS skipped');
PREPARE stmt FROM @baseline_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @summary_sql := IF(@has_summary_col > 0,
    'SELECT SUM(inbound_summary IS NOT NULL) AS with_inbound_summary FROM `apply_queue`',
    'SELECT ''inbound_summary 已不存在，跳过摘要计数'' AS skipped');
PREPARE stmt FROM @summary_sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 0 步（可选）：删列前先把 INBOUND 行存一份
--   ⚠️ 列不存在时这条 SELECT 会报错 —— 只在"确实要回滚且想留底"时手工打开。
-- ---------------------------------------------------------------------------
-- CREATE TABLE IF NOT EXISTS `apply_queue_inbound_bak_t230` AS
-- SELECT * FROM `apply_queue` WHERE source = 'INBOUND';

-- ---------------------------------------------------------------------------
-- 第 1 步：删索引
-- ---------------------------------------------------------------------------
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND INDEX_NAME = 'idx_user_source');
SET @ddl := IF(@has_idx > 0,
    'ALTER TABLE `apply_queue` DROP INDEX `idx_user_source`',
    'SELECT ''apply_queue.idx_user_source 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 2 步：删列（先删 inbound_summary，再删 source）
-- ---------------------------------------------------------------------------
SET @has_summary := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'inbound_summary');
SET @ddl := IF(@has_summary > 0,
    'ALTER TABLE `apply_queue` DROP COLUMN `inbound_summary`',
    'SELECT ''apply_queue.inbound_summary 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_source := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'source');
SET @ddl := IF(@has_source > 0,
    'ALTER TABLE `apply_queue` DROP COLUMN `source`',
    'SELECT ''apply_queue.source 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：自检
--   期望：两列查询 0 行；索引查询 0 行；uk_user_url 仍在；行数与回滚基线一致
--   （回滚只回结构，不删行；行数变了说明有别的东西在写，先停下查清楚）。
-- ---------------------------------------------------------------------------
SELECT '=== T230 回滚后结构（前两个结果应为 0 行） ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
   AND COLUMN_NAME IN ('source', 'inbound_summary');

SELECT INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
   AND INDEX_NAME IN ('idx_user_source', 'uk_user_url')
 ORDER BY INDEX_NAME, SEQ_IN_INDEX;

SELECT '=== T230 回滚后行数 ===' AS step;
SELECT COUNT(*) AS apply_queue_total_after FROM `apply_queue`;

-- ---------------------------------------------------------------------------
-- 第 4 步（可选）：备份表要不要留
--   apply_queue_bak_t230 是"加列之前"的整表快照，回滚之后它就是**唯一的还原源**
--   （结构与数据都是改前样子）。确认不再需要时手工删：
--     DROP TABLE apply_queue_bak_t230;
-- ---------------------------------------------------------------------------
