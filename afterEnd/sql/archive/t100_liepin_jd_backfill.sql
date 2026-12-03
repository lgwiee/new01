-- ============================================================================
-- T100 任务3 —— 猎聘 JD 从 raw_text 回填到 description（一次性存量修复）
-- ----------------------------------------------------------------------------
-- 背景（DB 实测）：
--   * source='liepin' 共 478 条，description 全部 < 80 字（最长 49 字）；
--   * 其中 89 条的 raw_text 里有 "jd" 字段（采集端把 JD 正文存在那里）；
--   * 数据质量面板的「有 JD」口径是 description 字符数 >= 80，于是猎聘一直是 0%。
--
-- 本脚本做三件事：
--   1) 建备份表，把将被覆盖的原 description 存下来（回滚用，不是可选项）；
--   2) UPDATE：description 过短 且 raw_text.jd 有正文 → 用 jd 填 description；
--   3) 自检查询（只读）。
--
-- ⚠️ 为什么先备份而不是直接"回滚=置 NULL"：
--   被覆盖的 description 不是纯空值，而是 30~49 字的结构化摘要
--   （`行业：…；规模：…；招聘者：…`）。置 NULL 虽然能让"有 JD"归零，
--   但会把这段摘要永久丢掉。备份表让回滚变成"精确还原"，而不是"恢复到更空的状态"。
--   备份表可以随时 DROP，代价只有 89 行。
--
-- 可重复执行：
--   * 建表用 IF NOT EXISTS；
--   * 备份只插没备份过的 job_id；
--   * UPDATE 的条件里有 `description < 80`，回填过的行自然不再命中。
--
-- 不动 raw_text：它是采集原始凭证，任何清洗都只写 description。
-- 执行：mysql -uroot -p smart_resume < afterEnd/sql/t100_liepin_jd_backfill.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1. 备份表
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `job_description_backup_t100` (
  `job_id`            bigint   NOT NULL COMMENT 'job.id',
  `old_description`   text     NULL     COMMENT '回填前的 description（可能是 30~49 字摘要，也可能是 NULL）',
  `old_chars`         int      NOT NULL DEFAULT 0 COMMENT '回填前 description 的字符数',
  `backed_up_at`      datetime NOT NULL COMMENT '备份时间',
  PRIMARY KEY (`job_id`)
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'T100 猎聘 JD 回填前的 description 备份（回滚用，可随时 DROP）';

-- ---------------------------------------------------------------------------
-- 2. 备份即将被覆盖的行（只备份一次）
-- ---------------------------------------------------------------------------
INSERT INTO `job_description_backup_t100` (`job_id`, `old_description`, `old_chars`, `backed_up_at`)
SELECT j.`id`,
       j.`description`,
       CHAR_LENGTH(COALESCE(j.`description`, '')),
       NOW()
FROM `job` j
LEFT JOIN `job_description_backup_t100` b ON b.`job_id` = j.`id`
WHERE b.`job_id` IS NULL
  AND j.`source` = 'liepin'
  AND j.`raw_text` IS NOT NULL
  AND JSON_VALID(j.`raw_text`) = 1
  AND CHAR_LENGTH(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(j.`raw_text`, '$.jd')), '')) >= 80
  AND (j.`description` IS NULL OR CHAR_LENGTH(j.`description`) < 80);
-- 期望第一次执行插入 89 行，重跑插入 0 行

-- ---------------------------------------------------------------------------
-- 3. 回填：raw_text.jd → description
--    截断到 16000 字符，与 JobIngestServiceImpl#MAX_DESCRIPTION_CHARS 保持一致
--    （description 是 TEXT = 65535 字节，utf8mb4 汉字最多 4 字节/字，16000 字符留足余量）。
-- ---------------------------------------------------------------------------
UPDATE `job`
SET `description` = LEFT(
        TRIM(CASE WHEN JSON_VALID(`raw_text`)
                  THEN JSON_UNQUOTE(JSON_EXTRACT(`raw_text`, '$.jd')) END),
        16000)
WHERE `source` = 'liepin'
  AND `raw_text` IS NOT NULL
  AND JSON_VALID(`raw_text`) = 1
  AND CHAR_LENGTH(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(`raw_text`, '$.jd')), '')) >= 80
  AND (`description` IS NULL OR CHAR_LENGTH(`description`) < 80);
-- 期望第一次执行受影响 89 行，重跑 0 行

-- ---------------------------------------------------------------------------
-- 4. 自检（只读）
-- ---------------------------------------------------------------------------
-- 4.1 回填后应 ≥ 89（验收要求）
-- SELECT COUNT(*) AS liepin_with_jd FROM `job`
--  WHERE `source`='liepin' AND CHAR_LENGTH(`description`) >= 80;
--
-- 4.2 仍有 jd 但没回填成功的（应为 0）
-- SELECT COUNT(*) AS still_missing FROM `job`
--  WHERE `source`='liepin' AND JSON_VALID(`raw_text`)=1
--    AND CHAR_LENGTH(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(`raw_text`,'$.jd')),'')) >= 80
--    AND (description IS NULL OR CHAR_LENGTH(description) < 80);
--
-- 4.3 description 是否被截断（超过 16000 字符的行应为 0）
-- SELECT COUNT(*) FROM `job` WHERE `source`='liepin' AND CHAR_LENGTH(`description`) > 16000;

-- ---------------------------------------------------------------------------
-- 5. 回滚 SQL（精确还原，不是置 NULL）
-- ---------------------------------------------------------------------------
-- 5.1 还原 description
-- UPDATE `job` j
--   JOIN `job_description_backup_t100` b ON b.`job_id` = j.`id`
--    SET j.`description` = b.`old_description`;
--
-- 5.2 确认全部还原后再删备份表（不删就留着，它只有 89 行，无副作用）
-- DROP TABLE IF EXISTS `job_description_backup_t100`;
--
-- 注意：回滚会把**回填之后**对 description 的手工修改一起覆盖掉。
-- 如果回填后又有新采集写入了这些岗位，回滚前先看清楚：
--   SELECT COUNT(*) FROM job j JOIN job_description_backup_t100 b
--     ON b.job_id=j.id WHERE j.updated_at > b.backed_up_at;
