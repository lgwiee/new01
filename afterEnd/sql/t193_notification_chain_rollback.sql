-- ============================================================================
-- T193 回滚脚本（DDL 部分）。执行前请确认：代码已回退到 .bak-t193/ 里的版本。
--
-- 顺序有讲究：先删本工单产生的通知行，再删公告档案，最后去列。
-- 反过来的话，announcement 表没了而 notification 里还留着 ADMIN_ANNOUNCEMENT 行，
-- 读取侧的"有效公告过滤"会把这些行全部判成无效 —— 表现是"通知悄悄少了一片"。
-- ============================================================================
SET NAMES utf8mb4;

DELETE FROM notification WHERE type = 'ADMIN_ANNOUNCEMENT';

DROP TABLE IF EXISTS `announcement`;

SET @t193_col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME   = 'notification'
    AND COLUMN_NAME  = 'link_url'
);
SET @t193_sql := IF(@t193_col_exists > 0,
  'ALTER TABLE `notification` DROP COLUMN `link_url`',
  'SELECT ''link_url 不存在，跳过'' AS msg');
PREPARE t193_stmt FROM @t193_sql;
EXECUTE t193_stmt;
DEALLOCATE PREPARE t193_stmt;

SELECT COUNT(*) AS announcement_rows_left
  FROM information_schema.TABLES
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'announcement';
