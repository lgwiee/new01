-- ============================================================================
-- T230 —— apply_queue 加「来源」维度 + 会话摘要
-- ----------------------------------------------------------------------------
-- 背景（用户当场提的两个问题）：
--   ① 「这种主动找过来的工作怎么办？」—— 系统原来只处理"我搜到的"岗位，
--      BOSS 上先来找我的（滕女士 / 凌女士 / 石女士）没有入口；
--   ② 「都没有，怎么来的 65 分」—— 手工登记的验收行（id=20/21）没走打分器，
--      前端却按"已评分"渲染成 0 分 + 四条 0 进度条。
--
-- 本脚本只动结构，不写任何业务数据：
--   apply_queue.source           VARCHAR(16) NOT NULL DEFAULT 'SEARCH'
--       SEARCH   我搜到的（检索 / 从岗位库加入）—— 存量行回填这个值
--       INBOUND  对方找来的（POST /api/apply/inbound/sync 落库）
--       IMPORT   预留，本单没有写入方
--   apply_queue.inbound_summary  VARCHAR(255) NULL
--       「对方说」的最后一句，存成 "滕女士：方便发一份你的简历过来吗"。
--       采集端的会话条目不带会话 id，也不单独给对方姓名 —— 姓名与最后一句
--       是同一行列表文本拆出来的，放一列便于按首个「：」还原；只有 INBOUND 行有值。
--   KEY idx_user_source (user_id, source)
--       列表按来源过滤（GET /api/apply/queue?source=INBOUND）与分组角标计数用。
--
-- 为什么 SOURCE 是 NOT NULL DEFAULT 'SEARCH' 而不是 NULL：
--   存量 14 行全都是"我搜到的 / 手工登记的"，NULL 会让"来源未知"与"我搜到的"
--   无法区分，列表分组也会漏行。DEFAULT 让 ALTER 自动回填，不需要再跑 UPDATE。
--
-- 为什么 VARCHAR(16)：与同表 status/platform 的口径一致，三个值最长 7 字符。
--
-- ⚠️ "未评分"没有单独的列（有意为之）：
--   判据是 reason 不以 '技能=' 开头，或 hit_skills 与 miss_skills 都为空
--   （单一真源 ApplyQueueScorer#isScored）。不另加布尔列，是为了不给"标记与
--   实际数据不一致"留口子 —— 标记能手工改，数据本身不会。
--
-- 幂等：列/索引不存在 → 建；已存在 → 打印 skipped。可反复执行。
-- 库版本实测 MySQL 8.0.17 —— 不支持 ADD COLUMN IF NOT EXISTS（那是 MariaDB 语法），
-- 所以沿用 T163 的 information_schema + PREPARE 写法。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t230_apply_source.sql
-- 回滚：afterEnd/sql/t230_apply_source_rollback.sql
-- 配套代码：ApplyQueue#source / #inboundSummary、ApplyInboundController、
--           ApplyQueueServiceImpl#syncInbound / #list、ApplyQueueScorer#isScored
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（执行前后各看一次，证明"只加了两列一索引、没动行数"）
-- ---------------------------------------------------------------------------
SELECT '=== T230 基线（执行前） ===' AS step;
SELECT COUNT(*) AS apply_queue_total,
       SUM(status = 'PENDING')  AS pending_cnt,
       SUM(status = 'SENT')     AS sent_cnt,
       SUM(reason NOT LIKE '技能=%' OR (hit_skills IS NULL AND miss_skills IS NULL)) AS unscored_cnt
  FROM `apply_queue`;

SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
   AND COLUMN_NAME IN ('source', 'inbound_summary');

-- ---------------------------------------------------------------------------
-- 第 1 步：备份整表（先备份，再改结构）
--   CREATE TABLE … AS SELECT * 是**快照**不是可替换的副本（不带回索引/自增），
--   回滚要数据时按 id 逐列捞回。IF NOT EXISTS：重跑不会把备份覆盖成"已加列之后"的样子。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `apply_queue_bak_t230` AS SELECT * FROM `apply_queue`;

SELECT '=== T230 备份表行数（必须与上面的 apply_queue_total 相同） ===' AS step;
SELECT (SELECT COUNT(*) FROM `apply_queue`)          AS apply_queue_total_now,
       (SELECT COUNT(*) FROM `apply_queue_bak_t230`) AS apply_queue_bak_total;

-- ---------------------------------------------------------------------------
-- 第 2 步：加列（幂等，三种情形）
--   ① 两列都没有              → 一条 ALTER 同时加两列
--   ② 只缺其中一列（半途失败）→ 只补缺的那列
--   ③ 都已存在                → skipped
-- source 放在 platform 之后（"从哪来"与"哪个平台"是一组线索）；
-- inbound_summary 放在 reason 之后（都是"解释这一行为什么在这"的文案）。
-- ---------------------------------------------------------------------------
SET @has_source := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'source');
SET @has_summary := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND COLUMN_NAME = 'inbound_summary');

SET @ddl := CASE
    WHEN @has_source = 0 AND @has_summary = 0 THEN
        'ALTER TABLE `apply_queue` ADD COLUMN `source` VARCHAR(16) NOT NULL DEFAULT ''SEARCH'' COMMENT ''来源：SEARCH 我搜到的 / INBOUND 对方找来的 / IMPORT 预留；T230'' AFTER `platform`, ADD COLUMN `inbound_summary` VARCHAR(255) NULL COMMENT ''对方最后一句，存成 "姓名：内容"；仅 source=INBOUND 有值；T230'' AFTER `reason`'
    WHEN @has_source = 0 THEN
        'ALTER TABLE `apply_queue` ADD COLUMN `source` VARCHAR(16) NOT NULL DEFAULT ''SEARCH'' COMMENT ''来源：SEARCH 我搜到的 / INBOUND 对方找来的 / IMPORT 预留；T230'' AFTER `platform`'
    WHEN @has_summary = 0 THEN
        'ALTER TABLE `apply_queue` ADD COLUMN `inbound_summary` VARCHAR(255) NULL COMMENT ''对方最后一句，存成 "姓名：内容"；仅 source=INBOUND 有值；T230'' AFTER `reason`'
    ELSE 'SELECT ''apply_queue.source / inbound_summary 已存在，跳过'' AS skipped'
END;
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：加索引（幂等）
--   放在加列之后 —— 索引引用 source，列不存在时建索引会直接报错。
-- ---------------------------------------------------------------------------
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
       AND INDEX_NAME = 'idx_user_source');
SET @ddl := IF(@has_idx = 0,
    'ALTER TABLE `apply_queue` ADD INDEX `idx_user_source` (`user_id`, `source`)',
    'SELECT ''apply_queue.idx_user_source 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 4 步：结构自检
--   期望：两列都在、source 为 NOT NULL DEFAULT 'SEARCH'、索引在、行数与基线一致。
-- ---------------------------------------------------------------------------
SELECT '=== T230 结构自检（执行后） ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
   AND COLUMN_NAME IN ('source', 'inbound_summary')
 ORDER BY ORDINAL_POSITION;

SELECT INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME
  FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'apply_queue'
   AND INDEX_NAME IN ('idx_user_source', 'uk_user_url')
 ORDER BY INDEX_NAME, SEQ_IN_INDEX;

-- ---------------------------------------------------------------------------
-- 第 5 步：数据自检
--   存量行必须全部是 SEARCH（DEFAULT 回填）；INBOUND 此时为 0（脚本不写业务数据）。
--   unscored_cnt 应与基线一致（手工登记的 id=20/21 + 搜索到但无技能的 id=8）。
-- ---------------------------------------------------------------------------
SELECT '=== T230 数据自检（执行后） ===' AS step;
SELECT source, COUNT(*) AS cnt,
       SUM(reason NOT LIKE '技能=%' OR (hit_skills IS NULL AND miss_skills IS NULL)) AS unscored_cnt,
       SUM(inbound_summary IS NOT NULL) AS with_inbound_summary
  FROM `apply_queue`
 GROUP BY source;
