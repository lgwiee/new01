-- 旧的核心快照缺少按平台记录采集任务的字段。
SET @ddl := IF(EXISTS (
    SELECT 1 FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = 'crawl_task' AND column_name = 'platform'
), 'DO 0',
   'ALTER TABLE crawl_task ADD COLUMN platform VARCHAR(20) NOT NULL DEFAULT ''zhipin'' AFTER city');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
