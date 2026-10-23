-- ============================================================================
-- T108 回滚 —— 删除 crawl_task 的「带 JD 采集」两列
-- ----------------------------------------------------------------------------
-- 单独放一个文件，方便出问题时一条命令撤干净（不用去主 SQL 里翻注释）。
--
-- ⚠️ 回滚前先确认：旧版 admin-service（.bak）不认识这两列，
--    代码回退必须与列回退一起做，否则新代码 INSERT 时会因为列不存在而报错。
--
-- 执行：mysql -uroot -p smart_resume < afterEnd/sql/t108_crawl_task_with_detail_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

SET @col_exists := (
    SELECT COUNT(*)
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crawl_task'
       AND COLUMN_NAME = 'with_jd_count'
);
SET @ddl := IF(@col_exists = 1,
    'ALTER TABLE `crawl_task` DROP COLUMN `with_jd_count`',
    'SELECT ''with_jd_count 不存在，跳过'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @col_exists := (
    SELECT COUNT(*)
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crawl_task'
       AND COLUMN_NAME = 'with_detail'
);
SET @ddl := IF(@col_exists = 1,
    'ALTER TABLE `crawl_task` DROP COLUMN `with_detail`',
    'SELECT ''with_detail 不存在，跳过'' AS note');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
