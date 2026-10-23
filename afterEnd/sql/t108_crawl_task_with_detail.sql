-- ============================================================================
-- T108 —— crawl_task 增加「带 JD 采集」两列
-- ----------------------------------------------------------------------------
-- 背景：采集端 GET /api/jobs/search 新增了 with_detail（BOSS 逐条取详情补 JD）。
--   管理端采集任务要能开这个开关，并且跑完之后要能回答两个问题：
--     ① 这次任务开没开带 JD？        → with_detail
--     ② 这次任务到底补到几条 JD？    → with_jd_count
--
-- 为什么必须有两列，不能只看 inserted：
--   带 JD 采集失败时（风控中介/连续 2 条失败/拿不到 security_id），
--   岗位本身仍然会入库，inserted 照样是 15，任务照样显示"成功" ——
--   但 JD 覆盖率一点没涨。只看 inserted 看不出任何异常，属于静默失败。
--
-- 列语义：
--   with_detail  = 0/1，本次任务是否开启 BOSS 详情补 JD（默认 0，旧数据也是 0）
--   with_jd_count = 本次**新增**岗位里 jd_text 非空的条数（重复跳过的不计）
--
-- 两个默认值都是 0，含义正确：T108 之前的所有历史任务确实既没开过这个开关，
-- 也不存在"本轮写入 JD"的统计口径。
--
-- 可重复执行：MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，这里先用 information_schema
-- 判断再动态执行，重复跑不会报 "Duplicate column name"。
--
-- 执行：mysql -uroot -p smart_resume < afterEnd/sql/t108_crawl_task_with_detail.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1) with_detail：本次任务是否开启「带 JD 采集」
-- ---------------------------------------------------------------------------
SET @col_exists := (
    SELECT COUNT(*)
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crawl_task'
       AND COLUMN_NAME = 'with_detail'
);

SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE `crawl_task` ADD COLUMN `with_detail` tinyint NOT NULL DEFAULT 0 COMMENT ''T108：是否开启带JD采集（BOSS详情补正文，0=否 1=是）'' AFTER `failed`',
    'SELECT ''with_detail 已存在，跳过'' AS note');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 2) with_jd_count：本轮新增岗位里带 JD 正文的条数
-- ---------------------------------------------------------------------------
SET @col_exists := (
    SELECT COUNT(*)
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME = 'crawl_task'
       AND COLUMN_NAME = 'with_jd_count'
);

SET @ddl := IF(@col_exists = 0,
    'ALTER TABLE `crawl_task` ADD COLUMN `with_jd_count` int NOT NULL DEFAULT 0 COMMENT ''T108：本轮新增岗位中 jd_text 非空的条数'' AFTER `with_detail`',
    'SELECT ''with_jd_count 已存在，跳过'' AS note');

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 自检（只读）
-- ---------------------------------------------------------------------------
-- SELECT id, platform, target_count, with_detail, with_jd_count, inserted, status
--   FROM crawl_task ORDER BY id DESC LIMIT 5;
-- 旧任务的 with_detail / with_jd_count 应全部为 0（它们确实没有这个概念）。

-- ---------------------------------------------------------------------------
-- 回滚 SQL
-- ---------------------------------------------------------------------------
-- 旧版 admin-service 不读这两列，回滚是安全的：
--   ALTER TABLE `crawl_task` DROP COLUMN `with_jd_count`;
--   ALTER TABLE `crawl_task` DROP COLUMN `with_detail`;
--
-- 注意：回滚会丢掉"哪些任务开过带 JD、各自补到几条"的历史。
-- 只想停用而不想丢数据时，不要回滚 —— 旧代码不读这两列，放着不影响。
