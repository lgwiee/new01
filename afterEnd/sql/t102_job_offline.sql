-- ============================================================================
-- T102 —— 岗位下架闭环：字段 + 索引
-- ----------------------------------------------------------------------------
-- 现状（改造前）：
--   * job.status 列早就存在，列表/匹配/统计全部 WHERE status=1；
--   * 但只有"人工上下线"（PUT /api/job/{id}/status），没有任何**自动**下架；
--   * 也没有任何列记录"为什么下架、什么时候下架、最后一次看到它是什么时候"。
--     结果：1321 条全是 status=1，无法区分"在招"与"早就 404 了"。
--
-- 四个字段的分工（别混）：
--   last_seen_at    最近一次被**成功看到**的时间。两个来源：采集入库时（列表出现）
--                   与采集器上报"详情页还在"时。它是"新鲜度"的判据，不是采集时间。
--   miss_count      连续未命中次数。详情 404 / 页面提示"已下线" 时 +1；成功看到时清零。
--                   做成计数而不是布尔，是为了避免"一次偶发 404 就下架"——
--                   平台抽风、网络超时都会造成单次 404。
--   offline_at      真正下架的时间（NULL = 当前在招）。
--   offline_reason  下架原因，取值只有三种：
--                     detail_404     —— 详情页连续 3 次打不开
--                     not_in_list_7d —— 7 天没在任何列表里出现
--                     manual         —— 管理员手动下架
--
--   ⚠️ 约束：任何 status=0 的行**都必须**有 offline_reason（应用层保证）。
--      静默置 0 是不允许的 —— 一条"不知道为什么下架"的岗位，运营没法判断要不要恢复。
--      但有一个历史例外：T78 的用户投稿在审核前就是 status=0，它们是"待审"而不是"下架"，
--      offline_reason 允许为 NULL（前端用 source=user_submit + reason 为空来区分）。
--
-- 索引 idx_status_seen(status, last_seen_at)：每日扫描的谓词就是
--   WHERE status = 1 AND (last_seen_at IS NULL OR last_seen_at < ?)
-- 正好走这个联合索引的前缀 + 范围。
--
-- 可重复执行：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，用 information_schema 判断后动态执行。
-- 执行：mysql -uroot -p smart_resume < afterEnd/sql/t102_job_offline.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1. 四个字段（逐个判断，重复执行安全）
-- ---------------------------------------------------------------------------
SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'last_seen_at');
SET @ddl := IF(@c = 0,
    'ALTER TABLE `job` ADD COLUMN `last_seen_at` datetime NULL DEFAULT NULL COMMENT ''最近一次被成功看到的时间（采集入库/详情探活）'' AFTER `status`',
    'SELECT ''last_seen_at 已存在'' AS note');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'miss_count');
SET @ddl := IF(@c = 0,
    'ALTER TABLE `job` ADD COLUMN `miss_count` int NOT NULL DEFAULT 0 COMMENT ''连续未命中次数（详情404/页面显示已下线）；成功看到即清零'' AFTER `last_seen_at`',
    'SELECT ''miss_count 已存在'' AS note');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'offline_at');
SET @ddl := IF(@c = 0,
    'ALTER TABLE `job` ADD COLUMN `offline_at` datetime NULL DEFAULT NULL COMMENT ''下架时间；NULL=在招'' AFTER `miss_count`',
    'SELECT ''offline_at 已存在'' AS note');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @c := (SELECT COUNT(*) FROM information_schema.COLUMNS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'offline_reason');
SET @ddl := IF(@c = 0,
    'ALTER TABLE `job` ADD COLUMN `offline_reason` varchar(200) NULL DEFAULT NULL COMMENT ''下架原因：detail_404 / not_in_list_7d / manual'' AFTER `offline_at`',
    'SELECT ''offline_reason 已存在'' AS note');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- ---------------------------------------------------------------------------
-- 2. 索引（每日扫描用）
-- ---------------------------------------------------------------------------
SET @c := (SELECT COUNT(*) FROM information_schema.STATISTICS
            WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_status_seen');
SET @ddl := IF(@c = 0,
    'ALTER TABLE `job` ADD INDEX `idx_status_seen` (`status`, `last_seen_at`)',
    'SELECT ''idx_status_seen 已存在'' AS note');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

-- ---------------------------------------------------------------------------
-- 3. 存量初始化：把在招岗位的 last_seen_at 设为「现在」
--    ⚠️ 这里踩过一次坑，别改回 created_at（2026-10-22 实测）：
--       最初写的是 `last_seen_at = created_at`，本意是"最后一次确认它存在就是采集那一刻"，
--       听起来诚实，但存量数据大多是几天前采的 —— 脚本跑完立刻执行一次扫描，
--       321 条岗位被一次性判成"7 天没出现"并全部下架（在线 1407 → 1086）。
--       规则没错，错的是"刚上线就拿历史时间当判据"。
--    正确语义：last_seen_at 记的是**我们确认它还在**的时间。存量数据我们确实
--       很久没确认过了，那就从今天开始计时，给采集链路 7 天时间去重新确认它们。
--    只填 NULL，所以可重复执行 —— 重跑不会把已经开始计时的行又重置回今天。
-- ---------------------------------------------------------------------------
UPDATE `job`
   SET `last_seen_at` = NOW()
 WHERE `status` = 1
   AND `last_seen_at` IS NULL;

-- ---------------------------------------------------------------------------
-- 4. 自检（只读）
-- ---------------------------------------------------------------------------
-- 4.1 字段与索引
-- SHOW COLUMNS FROM job LIKE 'last_seen%'; SHOW COLUMNS FROM job LIKE 'miss%';
-- SHOW COLUMNS FROM job LIKE 'offline%'; SHOW INDEX FROM job WHERE Key_name='idx_status_seen';
-- 4.2 口径自检：status=0 且 offline_reason 为空的行，应该只有"用户投稿待审"
-- SELECT source, COUNT(*) FROM job WHERE status=0 AND offline_reason IS NULL GROUP BY source;
-- 4.3 候选池：即将被每日扫描下架的数量（上线首日应为 0）
-- SELECT COUNT(*) FROM job WHERE status=1 AND last_seen_at < DATE_SUB(NOW(), INTERVAL 7 DAY);

-- ---------------------------------------------------------------------------
-- 5. 回滚 SQL
-- ---------------------------------------------------------------------------
-- 回滚前先想清楚：这些列一旦删掉，"为什么下架"就永久丢失。
-- 如果只是想停用自动下架，**不要删列** —— 关掉 admin-service 的定时任务即可
-- （app.job.offline-sweep.enabled=false）。
--
-- 真要回滚：
--   DROP INDEX `idx_status_seen` ON `job`;
--   ALTER TABLE `job` DROP COLUMN `offline_reason`;
--   ALTER TABLE `job` DROP COLUMN `offline_at`;
--   ALTER TABLE `job` DROP COLUMN `miss_count`;
--   ALTER TABLE `job` DROP COLUMN `last_seen_at`;
--
-- 注意：旧代码不认识这些列，删掉后老版本照常跑（它们从来没读过）。
