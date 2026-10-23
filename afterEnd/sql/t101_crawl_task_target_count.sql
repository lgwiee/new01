-- ============================================================================
-- T101 —— crawl_task 增加「目标条数」列
-- ----------------------------------------------------------------------------
-- 背景：采集任务的入参从「页数」改成「条数」。
--   页数是"手段"，条数才是用户真正想要的量 —— 而且页数在不同平台的换算完全不同
--   （BOSS 每页 15 / 智联 20 / 猎聘 40），让用户自己算"我要 100 条该填几页"是在
--   把平台的实现细节摊给用户。
--
-- 列语义：
--   target_count = 这次任务**想要**的条数（用户输入的上限，1–100）
--   pages        = 由 target_count 换算出来的页数上限（保留原列，旧代码/旧前端仍在读）
--   fetched      = 实际抓到的条数（已有列）
--
-- 为什么默认 15：与本项目旧数据口径一致（旧逻辑每页 15 条、默认 1 页）。
-- 旧数据这一列会是 15，与新任务（默认 30）能一眼区分开。
--
-- 可重复执行：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，这里先用 information_schema
-- 判断再动态执行，重复跑不会报 "Duplicate column name"。
--
-- 执行：mysql -uroot -p smart_resume < afterEnd/sql/t101_crawl_task_target_count.sql
-- ============================================================================

SET NAMES utf8mb4;

SET @col_exists := (
    SELECT COUNT(*)
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crawl_task'
       AND COLUMN_NAME = 'target_count'
);

SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE `crawl_task` ADD COLUMN `target_count` int NOT NULL DEFAULT 15 COMMENT ''目标条数（T101：用户输入的上限，1-100；旧数据按每页15条回填）'' AFTER `pages`',
    'SELECT ''target_count 已存在，跳过'' AS note');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 自检（只读）
-- ---------------------------------------------------------------------------
-- SELECT id, platform, pages, target_count, fetched, status FROM crawl_task ORDER BY id DESC LIMIT 5;
-- 旧数据 target_count 应全部 = 15（默认值），pages 保持原值不动。

-- ---------------------------------------------------------------------------
-- 回滚 SQL
-- ---------------------------------------------------------------------------
-- user-service / admin-service 的旧版本代码不认识这一列，回滚是安全的：
--   ALTER TABLE `crawl_task` DROP COLUMN `target_count`;
--
-- 注意：回滚后"目标条数"信息就丢了（页面会退回只显示页数）。
-- 如果只想停用而保留数据，不要回滚 —— 旧代码不读这列，放着不影响。
