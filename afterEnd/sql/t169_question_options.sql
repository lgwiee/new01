-- ============================================================================
-- T169 —— 面试题库加 A/B/C/D 选项（选择题模式）
-- ----------------------------------------------------------------------------
-- 只加两列，不动任何现有列，也不改 answer / analysis 原文。
--
--   options_json   TEXT     NULL   A/B/C/D 选项，JSON 数组：[{"key":"A","text":"..."},...]
--   correct_option CHAR(1)  NULL   正确选项 key（A/B/C/D）
--
-- 语义约定（服务端 QuestionOptions 解析时同样按这套判定）：
--   * options_json 为 NULL / 空串 → 这题只有问答形态，前端回退到翻卡模式（必须允许）
--   * 有值但解析失败 / 不是 4 项 / key 不齐 / correct_option 非法 → 一律当作"无选项"，
--     **不报 500**（坏数据不该让整个详情接口挂掉）
--
-- 执行方式（二选一）：
--   mysql -uroot -p123456 smart_resume < t169_question_options.sql
--   Navicat / IDEA 打开本文件整段执行
--
-- 幂等：重复执行安全。
--   · 备份表用 CREATE TABLE IF NOT EXISTS —— 第二次跑不会把"已加列后的数据"覆盖进备份
--   · 加列前查 information_schema，已存在就跳过（MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS，
--     只能用 information_schema + PREPARE 动态 SQL 实现）
--
-- 回滚：t169_question_options_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 备份原表（T169 要求：先备份再改结构）
--    备份里是**加列之前**的 47 行原始数据，列与旧表完全一致。
--    用 IF NOT EXISTS 而不是 DROP + CREATE：重复执行时保留第一次的干净快照，
--    避免第二次跑把"已加列"的表结构一起备份进去。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `interview_question_bak_t169` AS
SELECT * FROM `interview_question`;

-- ----------------------------------------------------------------------------
-- 2. 加列 options_json（幂等）
-- ----------------------------------------------------------------------------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME   = 'interview_question'
     AND COLUMN_NAME  = 'options_json'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE `interview_question` ADD COLUMN `options_json` TEXT NULL COMMENT ''A/B/C/D 选项，JSON 数组：[{"key":"A","text":"..."},...]；NULL=只有问答形态'' AFTER `tags`',
  'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ----------------------------------------------------------------------------
-- 3. 加列 correct_option（幂等）
-- ----------------------------------------------------------------------------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME   = 'interview_question'
     AND COLUMN_NAME  = 'correct_option'
);
SET @ddl := IF(@col_exists = 0,
  'ALTER TABLE `interview_question` ADD COLUMN `correct_option` CHAR(1) NULL COMMENT ''正确选项 key（A/B/C/D），NULL=无选项'' AFTER `options_json`',
  'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ----------------------------------------------------------------------------
-- 4. 自检：打印表结构 + 迁移前后条数
-- ----------------------------------------------------------------------------
SELECT
  (SELECT COUNT(*) FROM `interview_question_bak_t169`)                    AS bak_rows,
  (SELECT COUNT(*) FROM `interview_question`)                             AS live_rows,
  (SELECT COUNT(*) FROM `interview_question` WHERE `options_json` IS NULL) AS null_options;

SHOW COLUMNS FROM `interview_question`;
