-- ============================================================================
-- T168 回滚 —— 撤销「额度账本按平台分开」
-- ----------------------------------------------------------------------------
-- ⚠️ 回滚会丢数据，而且丢的是"迁移之后新写进来的额度行"：
--   旧结构一个 (user, date) 只能有一行，装不下 boss/liepin/zhilian 三行，
--   所以回滚必须先把账本恢复成迁移前的快照（crawl_daily_budget_bak_t168），
--   而不是"把多平台的行合并回去"——合并等于凭空改写谁花了多少，比丢数据更糟。
--
--   代价换句话说：迁移后产生的、快照里没有的额度记录（比如今天新跑的三个平台）
--   会随回滚消失。**所以回滚之前先把当前的账本导一份**（脚本第 0 步打印了它，
--   但打印不等于留档，需要真留档就手工 CREATE TABLE ... AS SELECT）。
--
-- ⚠️ 顺序要求：先回代码，再跑本脚本。
--   反过来是"旧代码 + 多平台行"：旧代码的 selectForUpdate 是
--   `WHERE user_id=? AND budget_date=?`，一旦同一 user/date 有多行，
--   它拿到的不是"随便一行"，而是 **TooManyResultsException** ——
--   表现为所有采集提交 500。这不是可以"凑合跑"的状态。
--   （只回脚本不回代码时，若库里还留着多平台行，重启旧服务前务必先跑本脚本。）
--
-- ⚠️ 预占单表只回结构、保留数据：它的 platform 列被删掉后，行本身仍然完整
--   （user/date/reserved/used/status 都在），只是失去了"属于哪个平台"这一信息。
--
-- 幂等：列/索引不存在则跳过；快照表不存在则**拒绝改数据**（只打 skipped）。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t168_budget_per_platform_rollback.sql
-- 配套：代码回退见 .bak-t168/ 下的改前副本
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：回滚前先看一眼"要丢什么"
-- ---------------------------------------------------------------------------
SELECT '=== T168 回滚前：当前账本（按平台） ===' AS step;
SELECT platform, COUNT(*) AS rows_cnt,
       SUM(list_pages_used) AS list_used, SUM(detail_pages_used) AS detail_used
  FROM crawl_daily_budget
 GROUP BY platform;

SELECT '=== T168 回滚前：快照表 ===' AS step;
SELECT (SELECT COUNT(*) FROM information_schema.TABLES
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME = 'crawl_daily_budget_bak_t168') AS snapshot_exists,
       (SELECT COUNT(*) FROM crawl_daily_budget) AS current_rows;

-- ---------------------------------------------------------------------------
-- 第 1 步：账本数据回到迁移前快照（含原 id，auto_increment 会跟着 max(id) 走）
--   快照表不存在时**什么都不做** —— 宁可回滚失败，也不要"删完发现没得填"。
-- ---------------------------------------------------------------------------
SET @has_bak := (
    SELECT COUNT(*) FROM information_schema.TABLES
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget_bak_t168');

SET @ddl := IF(@has_bak > 0,
    'DELETE FROM `crawl_daily_budget`',
    'SELECT ''跳过数据恢复：快照表 crawl_daily_budget_bak_t168 不存在'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @ddl := IF(@has_bak > 0,
    'INSERT INTO `crawl_daily_budget` (`id`,`user_id`,`budget_date`,`list_pages_used`,`detail_pages_used`,`created_at`,`updated_at`) SELECT `id`,`user_id`,`budget_date`,`list_pages_used`,`detail_pages_used`,`created_at`,`updated_at` FROM `crawl_daily_budget_bak_t168`',
    'SELECT ''跳过数据恢复：快照表不存在'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 2 步：账本结构回到 (user_id, budget_date) 唯一
--   先删新唯一键 → 再删列 → 最后加回旧唯一键。
--   顺序不能换：带着 platform 列时加 uk_user_date 也能建（快照里每 user/date
--   只有一行），但一旦有残留多平台行就会撞唯一键，报错停在半路。
-- ---------------------------------------------------------------------------
SET @has_new_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND INDEX_NAME = 'uk_user_date_platform');
SET @ddl := IF(@has_new_uk > 0,
    'ALTER TABLE `crawl_daily_budget` DROP INDEX `uk_user_date_platform`',
    'SELECT ''uk_user_date_platform 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND COLUMN_NAME = 'platform');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `crawl_daily_budget` DROP COLUMN `platform`',
    'SELECT ''crawl_daily_budget.platform 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_old_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND INDEX_NAME = 'uk_user_date');
SET @ddl := IF(@has_old_uk = 0,
    'ALTER TABLE `crawl_daily_budget` ADD UNIQUE KEY `uk_user_date` (`user_id`,`budget_date`)',
    'SELECT ''uk_user_date 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：预占单只回结构（数据保留）
-- ---------------------------------------------------------------------------
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_page_reservation'
       AND INDEX_NAME = 'idx_user_date_platform');
SET @ddl := IF(@has_idx > 0,
    'ALTER TABLE `crawl_page_reservation` DROP INDEX `idx_user_date_platform`',
    'SELECT ''idx_user_date_platform 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_page_reservation'
       AND COLUMN_NAME = 'platform');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `crawl_page_reservation` DROP COLUMN `platform`',
    'SELECT ''crawl_page_reservation.platform 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 4 步：自检（期望 platform 列 0 行、唯一键回到 uk_user_date、行数等于快照）
-- ---------------------------------------------------------------------------
SELECT '=== T168 回滚后：platform 列（应为 0 行） ===' AS step;
SELECT TABLE_NAME, COLUMN_NAME
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE()
   AND TABLE_NAME IN ('crawl_daily_budget', 'crawl_page_reservation')
   AND COLUMN_NAME = 'platform';

SELECT '=== T168 回滚后：账本唯一键 ===' AS step;
SELECT INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
   AND NON_UNIQUE = 0
 ORDER BY INDEX_NAME, SEQ_IN_INDEX;

SELECT '=== T168 回滚后：行数（应等于快照） ===' AS step;
SELECT (SELECT COUNT(*) FROM crawl_daily_budget) AS budget_rows_after,
       (SELECT COUNT(*) FROM crawl_daily_budget_bak_t168) AS snapshot_rows;

SELECT '=== T168 回滚后：今天的账本 ===' AS step;
SELECT id, user_id, budget_date, list_pages_used, detail_pages_used
  FROM crawl_daily_budget
 ORDER BY budget_date DESC, id DESC
 LIMIT 10;

-- ---------------------------------------------------------------------------
-- 第 5 步（可选）：快照表要不要留
--   回滚完它就没有意义了（与当前表逐行相同），但**不会自动删**：
--     DROP TABLE crawl_daily_budget_bak_t168;
--     DROP TABLE crawl_page_reservation_bak_t168;
-- ---------------------------------------------------------------------------
