-- ============================================================================
-- T103 —— 把 job.description 的一列两用拆开：新增 jd_text / jd_source，并回填存量
-- ----------------------------------------------------------------------------
-- 背景（DB 实测，2026-10-23）：
--   `job.description` 被两个用途抢用：
--     1) T19 可信度引擎解析的结构化标签串（`行业：…；规模：…；招聘者：…`）；
--     2) T100 把 `raw_text.jd` 回填进去的 JD 正文。
--   后果是数据质量面板按 `description 长度 ≥ 80` 判「有 JD」时，
--   把**长标签串**误算成 JD：修前实测 boss 121 条、zhilian 56 条长标签串被计入，
--   而它们一个字 JD 正文都没有。
--
-- 本脚本做两件事（DDL + 回填），都是可重复执行的：
--   任务1：加列 jd_text / jd_source（幂等，靠 information_schema 判断，MySQL 8 没有
--          `ADD COLUMN IF NOT EXISTS`，所以用 PREPARE 拼 DDL）；
--   任务3：回填 jd_text —— 先 raw_text.jd（最可信的 JD 原文），
--          再从 description 里捡"像 JD 且不是标签串"的（通用兜底，本次实测 0 条）。
--
-- ⚠️ 三条不可越的线：
--   1) **标签串一个字节都不写进 jd_text**。判定条件是"不以 行业：/规模：/融资阶段：/
--      招聘者：/职位： 开头"（标签串有字段缺失时不一定以"行业："起头，只挡"行业："
--      会把 `规模：…；招聘者：…` 漏进 jd_text）；
--   2) **description 一个字都不改**。T19 的 JobDescriptionParser 还在解析它，
--      改动会静默改变全站可信度（不报错，只是等级变了）。回滚也不必恢复它；
--   3) 只填空值（`jd_text IS NULL`），不覆盖已有内容 —— 重跑受影响 0 行，
--      也让"回填之后手工写的 jd_text"不会被一次重跑抹掉。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t103_job_jd_text.sql
-- 回滚：afterEnd/sql/t103_job_jd_text_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 任务1：加列
-- ---------------------------------------------------------------------------
-- 1.1 jd_text：JD 正文。用 MEDIUMTEXT 而不是 TEXT —— 实测最长 raw_text.jd 4551 字符，
--     但采集端换源后正文可能长得多，TEXT 的 64KB 上限迟早会撞（撞了就是入库失败，
--     不是静默截断，所以宁可给足）。
SET @has_jd_text := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'jd_text');
SET @ddl := IF(@has_jd_text = 0,
    'ALTER TABLE `job` ADD COLUMN `jd_text` MEDIUMTEXT NULL COMMENT ''JD 正文（岗位职责/任职要求原文）''',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 1.2 jd_source：正文来源，取值 detail / detail_list / manual / raw_fallback。
--     留 20 字符，够放 detail_list；不设枚举约束 —— 采集端换源时新增取值不该要改 DDL。
SET @has_jd_source := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'jd_source');
SET @ddl := IF(@has_jd_source = 0,
    'ALTER TABLE `job` ADD COLUMN `jd_source` VARCHAR(20) NULL COMMENT ''JD 来源：detail_list / detail / manual / raw_fallback''',
    'SELECT 1');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 任务3-1：raw_text.jd → jd_text（优先，最接近"平台原文"）
--   只认长度 ≥ 80 的 jd：低于 80 的更可能是采集端塞进来的占位/摘要，
--   与「有 JD」的判定口径（≥ jdMinLength=80）保持一致。
--   不截断：MEDIUMTEXT 装得下，截断反而让"jd_text 与 raw_text.jd 一致"这条验收失败。
-- ---------------------------------------------------------------------------
UPDATE `job`
   SET `jd_text`   = TRIM(JSON_UNQUOTE(JSON_EXTRACT(`raw_text`, '$.jd'))),
       `jd_source` = 'raw_fallback'
 WHERE `jd_text` IS NULL
   AND `raw_text` IS NOT NULL
   AND JSON_VALID(`raw_text`) = 1
   AND CHAR_LENGTH(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(`raw_text`, '$.jd')), '')) >= 80;
-- 期望（2026-10-23 首次执行）受影响 125 行，全部是 source='liepin'

-- ---------------------------------------------------------------------------
-- 任务3-2：description 里"像 JD 且不是标签串"的 → jd_text（通用兜底）
--   本次实测预期受影响 0 行：liepin 的长 description 全部来自 raw_text.jd
--   （任务3-1 已覆盖），boss/zhilian 的长 description 全是长标签串（必须留在原处）。
--   保留这一步是为了换源之后（新的采集端把 JD 写进 description）不用再改脚本。
-- ---------------------------------------------------------------------------
UPDATE `job`
   SET `jd_text`   = TRIM(`description`),
       `jd_source` = 'detail'
 WHERE `jd_text` IS NULL
   AND `description` IS NOT NULL
   AND CHAR_LENGTH(`description`) >= 80
   -- 不是标签串（五类标签前缀一个都不沾）
   AND `description` NOT LIKE '行业：%'
   AND `description` NOT LIKE '规模：%'
   AND `description` NOT LIKE '融资阶段：%'
   AND `description` NOT LIKE '招聘者：%'
   AND `description` NOT LIKE '职位：%'
   -- 且真的像 JD（含四类 JD 标志词之一）
   AND (`description` LIKE '%岗位职责%'
     OR `description` LIKE '%任职要求%'
     OR `description` LIKE '%工作职责%'
     OR `description` LIKE '%职位描述%');

-- ---------------------------------------------------------------------------
-- 自检（只读，取消注释即可跑）
-- ---------------------------------------------------------------------------
-- 4.1 按来源看 jd_text 覆盖（与 /api/admin/data-quality 的 withJd 同口径）
-- SELECT source,
--        COUNT(*) AS jobs,
--        SUM(jd_text IS NOT NULL AND CHAR_LENGTH(jd_text) >= 80) AS with_jd,
--        ROUND(SUM(jd_text IS NOT NULL AND CHAR_LENGTH(jd_text) >= 80) * 100 / COUNT(*), 1) AS jd_rate
--   FROM job WHERE status = 1 GROUP BY source;
--
-- 4.2 标签串误入 jd_text 的（必须为 0）
-- SELECT COUNT(*) AS tag_leaked FROM job
--  WHERE jd_text LIKE '行业：%' OR jd_text LIKE '规模：%' OR jd_text LIKE '招聘者：%';
--
-- 4.3 jd_text 与 raw_text.jd 不一致的（必须为 0）
-- SELECT COUNT(*) AS mismatch FROM job
--  WHERE jd_source = 'raw_fallback'
--    AND jd_text <> TRIM(JSON_UNQUOTE(JSON_EXTRACT(raw_text, '$.jd')));
--
-- 4.4 raw_text.jd 仍有正文但没回填的（必须为 0）
-- SELECT COUNT(*) AS still_missing FROM job
--  WHERE jd_text IS NULL AND raw_text IS NOT NULL AND JSON_VALID(raw_text) = 1
--    AND CHAR_LENGTH(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(raw_text, '$.jd')), '')) >= 80;
