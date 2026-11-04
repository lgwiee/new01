-- ============================================================================
-- T169 —— 回滚：去掉 A/B/C/D 选项两列
-- ----------------------------------------------------------------------------
-- 本单只做了"加列"，没有改任何既有列，所以回滚 = 删这两列。
-- 备份表 interview_question_bak_t169 默认**保留**（DROP 是不可逆的，
-- 确认业务无问题后再手工执行文件末尾那句）。
--
-- 执行：mysql -uroot -p123456 smart_resume < t169_question_options_rollback.sql
-- 幂等：列不存在时自动跳过。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 删 correct_option（幂等）
-- ----------------------------------------------------------------------------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME   = 'interview_question'
     AND COLUMN_NAME  = 'correct_option'
);
SET @ddl := IF(@col_exists = 1,
  'ALTER TABLE `interview_question` DROP COLUMN `correct_option`',
  'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ----------------------------------------------------------------------------
-- 2. 删 options_json（幂等）
-- ----------------------------------------------------------------------------
SET @col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
   WHERE TABLE_SCHEMA = DATABASE()
     AND TABLE_NAME   = 'interview_question'
     AND COLUMN_NAME  = 'options_json'
);
SET @ddl := IF(@col_exists = 1,
  'ALTER TABLE `interview_question` DROP COLUMN `options_json`',
  'DO 0');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ----------------------------------------------------------------------------
-- 3. 自检
-- ----------------------------------------------------------------------------
SELECT
  (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'interview_question'
      AND COLUMN_NAME IN ('options_json','correct_option')) AS t169_cols_left,
  (SELECT COUNT(*) FROM `interview_question`)                AS live_rows,
  (SELECT COUNT(*) FROM `interview_question_bak_t169`)       AS bak_rows;

SHOW COLUMNS FROM `interview_question`;

-- ----------------------------------------------------------------------------
-- 4. （可选，确认无误后手工执行）连备份表一起清掉
-- ----------------------------------------------------------------------------
-- DROP TABLE IF EXISTS `interview_question_bak_t169`;
