-- ============================================================================
-- T116 回滚 —— 把 (source, source_job_id) 这套判重键与软去重**完整撤掉**
-- ----------------------------------------------------------------------------
-- 回滚范围（按执行顺序逆序）：
--   1) 用户数据：application / match_record 的 job_id 还原成"原来指向的那一行"
--   2) 合并过的 job_skill 删掉（只删"由本次合并新增"的那些，保留行原有的不动）
--   3) 被软下线的行恢复上线（status / offline_at / offline_reason 还原）
--   4) 被摘下来的 source_job_id 还回去
--   5) 删唯一索引 uk_source_jobid、普通索引 idx_source_job、列 source_job_id
--   6) 删 5 张 T116 记账表
--
-- ★ 为什么"删列"是安全的：source_job_id 是**纯派生数据**（从 source_url 正则算出来的），
--   不承载任何原始信息。回滚后再执行一次 t116_job_source_id.sql 就能原样重建。
--
-- ★ 为什么必须先还原数据再删列：第 4 步用 t116_dedup_map.old 值把 ID 还回去，
--   列没了就没地方还了。
--
-- ★ 脚本开头用 CREATE TABLE IF NOT EXISTS 把记账表"补空"：
--   这样即使从没跑过 t116_job_dedup_soft.sql（表不存在），下面的 UPDATE/DELETE
--   也只会作用在空表上、0 行受影响，不会报 "table doesn't exist" 半路中断。
--   代价是这几张空表最后会被第 6 步删掉，没有副作用。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t116_job_source_id_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 0. 基线（回滚前）
-- ---------------------------------------------------------------------------
SELECT '=== 回滚前基线 ===' AS step;
SELECT 'job' AS tbl, COUNT(*) AS cnt FROM `job`
UNION ALL SELECT 'job(status=1)', COUNT(*) FROM `job` WHERE `status` = 1
UNION ALL SELECT 'job(offline_reason=dedup)', COUNT(*) FROM `job` WHERE `offline_reason` = 'dedup'
UNION ALL SELECT 'application', COUNT(*) FROM `application`
UNION ALL SELECT 'match_record', COUNT(*) FROM `match_record`
UNION ALL SELECT 'job_skill', COUNT(*) FROM `job_skill`;

-- ---------------------------------------------------------------------------
-- 0.1 记账表补空（不存在就建空表，见文件头 ★）
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `t116_dedup_map` (
  `dropped_id` BIGINT NOT NULL, `kept_id` BIGINT NOT NULL,
  `source` VARCHAR(30) DEFAULT NULL, `source_job_id` VARCHAR(64) DEFAULT NULL,
  `old_status` TINYINT DEFAULT NULL, `old_offline_at` DATETIME DEFAULT NULL,
  `old_offline_reason` VARCHAR(200) DEFAULT NULL, `dropped_last_seen_at` DATETIME DEFAULT NULL,
  `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`dropped_id`), KEY `idx_kept` (`kept_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `t116_dedup_skill_moved` (
  `kept_id` BIGINT NOT NULL, `dropped_id` BIGINT NOT NULL,
  `skill_id` BIGINT NOT NULL, `weight` INT NOT NULL DEFAULT 1,
  PRIMARY KEY (`kept_id`, `skill_id`), KEY `idx_dropped` (`dropped_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `t116_dedup_app_moved` (
  `app_id` BIGINT NOT NULL, `dropped_id` BIGINT NOT NULL, PRIMARY KEY (`app_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `t116_dedup_match_moved` (
  `match_id` BIGINT NOT NULL, `dropped_id` BIGINT NOT NULL, PRIMARY KEY (`match_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `t116_dedup_match_conflict` (
  `dropped_match_id` BIGINT NOT NULL, `kept_match_id` BIGINT NOT NULL,
  PRIMARY KEY (`dropped_match_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- ---------------------------------------------------------------------------
-- 1. 用户数据还原（**最先做**：它是唯一"丢了就补不回来"的东西）
--    只还原"本次真的迁移过"的那几条（记账表里有），不碰其他行。
--    updated_at 显式赋原值，避免把"最后更新时间"刷成今天（S6 事故的老坑）。
-- ---------------------------------------------------------------------------
UPDATE `application` a
  JOIN `t116_dedup_app_moved` v ON v.`app_id` = a.`id`
   SET a.`job_id` = v.`dropped_id`,
       a.`updated_at` = a.`updated_at`;

UPDATE `match_record` r
  JOIN `t116_dedup_match_moved` v ON v.`match_id` = r.`id`
   SET r.`job_id` = v.`dropped_id`,
       r.`updated_at` = r.`updated_at`;

-- ---------------------------------------------------------------------------
-- 2. 删掉由合并新增的 job_skill（保留行原有的技能不在这里，不会被误删）
-- ---------------------------------------------------------------------------
DELETE js FROM `job_skill` js
  JOIN `t116_dedup_skill_moved` v
    ON v.`kept_id` = js.`job_id` AND v.`skill_id` = js.`skill_id`;

-- ---------------------------------------------------------------------------
-- 3. 被软下线的行恢复上线（只恢复"本次从 status=1 改成 0"的那些）
--    old_status=0 的行本来就已经下架，本次没动过它，不回滚。
-- ---------------------------------------------------------------------------
UPDATE `job` j
  JOIN `t116_dedup_map` m ON j.`id` = m.`dropped_id`
   SET j.`status` = m.`old_status`,
       j.`offline_at` = m.`old_offline_at`,
       j.`offline_reason` = m.`old_offline_reason`,
       j.`updated_at` = j.`updated_at`
 WHERE m.`old_status` = 1;

-- ---------------------------------------------------------------------------
-- 4. 把摘下线的 source_job_id 还回去（必须在删列之前）
-- ---------------------------------------------------------------------------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'source_job_id');
SET @sql := IF(@has_col = 1,
    'UPDATE `job` j JOIN `t116_dedup_map` m ON j.`id` = m.`dropped_id`
        SET j.`source_job_id` = m.`source_job_id`',
    'SELECT ''source_job_id 列不存在，跳过还原'' AS skipped');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 5. 删索引与列
-- ---------------------------------------------------------------------------
SET @has_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'uk_source_jobid');
SET @ddl := IF(@has_uk > 0,
    'ALTER TABLE `job` DROP INDEX `uk_source_jobid`',
    'SELECT ''uk_source_jobid 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_source_job');
SET @ddl := IF(@has_idx > 0,
    'ALTER TABLE `job` DROP INDEX `idx_source_job`',
    'SELECT ''idx_source_job 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'source_job_id');
SET @ddl := IF(@has_col > 0,
    'ALTER TABLE `job` DROP COLUMN `source_job_id`',
    'SELECT ''source_job_id 不存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 6. 删记账表（顺序：明细 → 冲突 → 映射）
-- ---------------------------------------------------------------------------
DROP TABLE IF EXISTS `t116_dedup_skill_moved`;
DROP TABLE IF EXISTS `t116_dedup_app_moved`;
DROP TABLE IF EXISTS `t116_dedup_match_moved`;
DROP TABLE IF EXISTS `t116_dedup_match_conflict`;
DROP TABLE IF EXISTS `t116_dedup_map`;

-- ---------------------------------------------------------------------------
-- 7. 回滚后自检（应与主脚本第 0 步的基线完全一致）
-- ---------------------------------------------------------------------------
SELECT '=== 回滚后基线（期望与 job 1509 / application 12 / match_record 14 一致）===' AS step;
SELECT 'job' AS tbl, COUNT(*) AS cnt FROM `job`
UNION ALL SELECT 'job(status=1)', COUNT(*) FROM `job` WHERE `status` = 1
UNION ALL SELECT 'application', COUNT(*) FROM `application`
UNION ALL SELECT 'match_record', COUNT(*) FROM `match_record`
UNION ALL SELECT 'job_skill', COUNT(*) FROM `job_skill`;

SELECT '=== 残留检查（两个都必须 0）===' AS step;
SELECT 'source_job_id 列' AS item, COUNT(*) AS cnt FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'source_job_id'
UNION ALL
SELECT 'uk_source_jobid 索引', COUNT(*) FROM information_schema.STATISTICS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'uk_source_jobid';
