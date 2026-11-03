-- ============================================================================
-- T168 —— 采集额度账本按平台分开：crawl_daily_budget.platform
-- ----------------------------------------------------------------------------
-- 为什么加这一列（一句话：150 是 BOSS 的风控数，不该拿去卡猎聘/智联）：
--
--   改造前账本是「一个 user 一天一行」，不分平台：
--     id=464  user_id=54  budget_date=2026-11-03  list=37  detail=150(触顶)
--
--   而 150 的依据是 BOSS 详情 15~25s/条 ⇒ 150 条 ≈ 连续打 50~60 分钟（风控红线）。
--   另外两个平台根本不适用这把尺子：
--     · liepin —— httpx 直连，不受 BOSS 那套节奏约束；
--     · zhilian —— T165 起 JD 靠 raw_text 本地提取，**详情 0 成本**。
--
--   昨晚（2026-11-03）的实际后果就写在那行数字里：zhilian 本地提取白拿了约
--   100 条 JD、一页详情都没花，猎聘 10 条任务把 100 页列表 + 详情花光，
--   detail 触顶 150/150 之后 **BOSS 一条都跑不了** —— 三个平台共用一个池子，
--   一个平台的花法决定另一个平台能不能干活。
--
-- 改法：
--   · crawl_daily_budget 加 platform VARCHAR(16) NOT NULL DEFAULT 'boss'
--   · 唯一键 (user_id, budget_date) → (user_id, budget_date, platform)
--   · **存量行按 platform='boss' 平移**：DEFAULT 'boss' 会自动回填现有行，
--     而且这个语义是对的 —— 昨晚那 37/150 确实是 BOSS 花的（猎聘那部分本来就
--     记在同一行里，无法回溯拆分；按 boss 计是保守方向，不会放宽 BOSS 的红线）。
--   · crawl_page_reservation 同样加 platform：结算要按"这张单是哪个平台的"退差额，
--     否则一张猎聘预占单会把额度退回到 BOSS 那一行（账会越对越歪）。
--
-- 为什么是 VARCHAR(16) 而不是 TINYINT 枚举：
--   平台标识在代码里已经有唯一出处 Platforms（boss/liepin/zhilian），
--   数据库跟着存字符串，排查时 `WHERE platform='liepin'` 能直接读，
--   不必再对着 0/1/2 查一张映射表。16 够放 'zhilian'（7）+ 余量。
--
-- 幂等：列/索引存在则跳过（与 t163 同一写法），可重复执行。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t168_budget_per_platform.sql
-- 回滚：afterEnd/sql/t168_budget_per_platform_rollback.sql
-- 配套代码：CrawlBudgetProperties#platforms、CrawlBudgetServiceImpl（按 platform 预占/结算）、
--           CrawlDailyBudget#platform、CrawlPageReservation#platform
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（迁移前先记数字，报告里要对得上）
-- ---------------------------------------------------------------------------
SELECT '=== T168 迁移前基线 ===' AS step;
SELECT COUNT(*) AS budget_rows,
       MIN(budget_date) AS min_date,
       MAX(budget_date) AS max_date
  FROM crawl_daily_budget;
SELECT COUNT(*) AS reservation_rows FROM crawl_page_reservation;
-- 今天这几行就是"要平移成 boss"的存量
SELECT id, user_id, budget_date, list_pages_used, detail_pages_used
  FROM crawl_daily_budget
 ORDER BY budget_date DESC, id DESC
 LIMIT 10;

-- ---------------------------------------------------------------------------
-- 第 1 步：整表快照（回滚靠它把数值原样还回去）
--   AS SELECT * 会**只复制结构与数据，不复制索引**（含唯一键），
--   这正好：备份表不需要唯一键，而且旧唯一键 (user_id,budget_date) 在
--   "同一 user 同一天多平台"之后本来就不再成立。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS crawl_daily_budget_bak_t168 AS
SELECT * FROM crawl_daily_budget;

CREATE TABLE IF NOT EXISTS crawl_page_reservation_bak_t168 AS
SELECT * FROM crawl_page_reservation;

SELECT '=== 快照行数（应等于上面基线） ===' AS step;
SELECT (SELECT COUNT(*) FROM crawl_daily_budget_bak_t168)    AS budget_bak_rows,
       (SELECT COUNT(*) FROM crawl_page_reservation_bak_t168) AS reservation_bak_rows;

-- ---------------------------------------------------------------------------
-- 第 2 步：账本加 platform 列
-- ---------------------------------------------------------------------------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND COLUMN_NAME = 'platform');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `crawl_daily_budget` ADD COLUMN `platform` VARCHAR(16) NOT NULL DEFAULT ''boss'' COMMENT ''平台：boss/liepin/zhilian（T168 起额度按平台分开）'' AFTER `budget_date`',
    'SELECT ''crawl_daily_budget.platform 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：唯一键 (user_id, budget_date) → (user_id, budget_date, platform)
--   先加新键再删旧键：反过来会有一段"没有任何唯一键"的窗口，
--   那期间并发预占会靠 ensureRow 的 ON DUPLICATE 兜不住，插出重复行。
-- ---------------------------------------------------------------------------
SET @has_new_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND INDEX_NAME = 'uk_user_date_platform');
SET @ddl := IF(@has_new_uk = 0,
    'ALTER TABLE `crawl_daily_budget` ADD UNIQUE KEY `uk_user_date_platform` (`user_id`,`budget_date`,`platform`)',
    'SELECT ''uk_user_date_platform 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_old_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
       AND INDEX_NAME = 'uk_user_date');
SET @ddl := IF(@has_old_uk > 0,
    'ALTER TABLE `crawl_daily_budget` DROP INDEX `uk_user_date`',
    'SELECT ''uk_user_date 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 4 步：预占单加 platform（结算按它退到对应平台的那一行）
-- ---------------------------------------------------------------------------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_page_reservation'
       AND COLUMN_NAME = 'platform');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `crawl_page_reservation` ADD COLUMN `platform` VARCHAR(16) NOT NULL DEFAULT ''boss'' COMMENT ''平台：结算时按它把差额退回对应平台的账本行'' AFTER `budget_date`',
    'SELECT ''crawl_page_reservation.platform 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_page_reservation'
       AND INDEX_NAME = 'idx_user_date_platform');
SET @ddl := IF(@has_idx = 0,
    'ALTER TABLE `crawl_page_reservation` ADD KEY `idx_user_date_platform` (`user_id`,`budget_date`,`platform`)',
    'SELECT ''idx_user_date_platform 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 5 步：自检
--   期望：① 两表都有 platform 列，NOT NULL，默认 boss；
--         ② crawl_daily_budget 唯一键只剩 uk_user_date_platform，列顺序
--            user_id / budget_date / platform；
--         ③ 存量行 platform 全是 boss，且行数与基线一致（没有新增/丢行）。
-- ---------------------------------------------------------------------------
SELECT '=== 迁移后：platform 列 ===' AS step;
SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE()
   AND TABLE_NAME IN ('crawl_daily_budget', 'crawl_page_reservation')
   AND COLUMN_NAME = 'platform';

SELECT '=== 迁移后：账本唯一键 ===' AS step;
SELECT INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME, NON_UNIQUE
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'crawl_daily_budget'
   AND NON_UNIQUE = 0
 ORDER BY INDEX_NAME, SEQ_IN_INDEX;

SELECT '=== 迁移后：存量行按 boss 平移 ===' AS step;
SELECT COUNT(*) AS budget_rows_total,
       SUM(platform = 'boss') AS platform_boss,
       SUM(platform = 'liepin') AS platform_liepin,
       SUM(platform = 'zhilian') AS platform_zhilian
  FROM crawl_daily_budget;

SELECT id, user_id, budget_date, platform, list_pages_used, detail_pages_used
  FROM crawl_daily_budget
 ORDER BY budget_date DESC, id DESC
 LIMIT 10;
