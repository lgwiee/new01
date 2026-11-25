-- ============================================================================
-- T116 —— 判重键从 md5(source_url) 换成 (source, 平台岗位ID)【第 1 步：加列 + 回填】
-- ----------------------------------------------------------------------------
-- 背景（DB 实测，2026-10-26）：
--   入库判重只看 `md5(source_url)`（JobIngestServiceImpl:151）。同一个岗位在不同 URL 下
--   （带 `?ka=search_list_1`、翻页参数、渠道参数、http/https、尾斜杠）会被当成新岗位再插一条。
--
--   存量重复（口径 source+title+company）：
--     合计   59 组 / 144 行      ← 工单写的 54/133 是加错了：36+21+2=59、90+50+4=144
--     liepin 36 组 /  90 行
--     zhilian 21 组 / 50 行
--     boss     2 组 /  4 行
--
--   ⚠️ 重要发现（决定了第 3 步的预期，别照着工单的预期验收）：
--      这 59 组**没有一组**是"URL 变体"造成的。全库 1509 行的 source_url 里
--      带查询参数的 = 0 条，distinct(source_url) = 1509 = 总行数（一个重复 URL 都没有）。
--      按本脚本抽出的平台 ID 分组后，重复组 = 0 —— 也就是说这 59 组是
--      **平台给了不同岗位 ID 的独立岗位**（同岗位多城市 / 猎头重复挂岗 / 企业重发），
--      其中 38 组跨城市、21 组同城同标题同公司但 ID 不同（明细见交付报告）。
--      ⇒ 第 3 步的软去重在本批存量上会是**空操作**，`source+title+company`
--        的重复组数不会从 59 掉下来。这是数据事实，不是脚本没跑对。
--
-- 本脚本做两件事（都可重复执行）：
--   任务1：加列 source_job_id + 索引 idx_source_job(source, source_job_id)
--   任务2：从 source_url 回填，并输出「抽取成功率」
--   ★ 回填之后**不要**加唯一索引 —— 先看第 3 步的重复统计变化，
--     唯一索引在 t116_job_dedup_soft.sql 的最后一步建。
--
-- 抽取规则（以 1509 条实测样本为准，不是抄文档）：
--   zhipin  : /job_detail/<id>.html      id 含 [0-9A-Za-z_~-]，长度 25~30
--             ↑ 只写 [0-9a-zA-Z] 会漏 183/375 条（实测样本里有 a_、N-、FFU~ 这类）
--   liepin  : /job/<纯数字>.shtml  或  /a/<纯数字>.shtml
--             ↑ 两种路径共用同一个数字 ID 空间（实测无任何数字同时出现在两种路径下）
--   zhilian : <host>.zhaopin.com/CC<企业号>J<岗位号>.htm   取整段 CC...J...
--
-- 为什么用 [.] 而不是 \. 写正则：MySQL 字符串字面量里 `'\.'` 的反斜杠会被吞掉
--   （非法转义序列 → 变成 `.`），正则里 `.` 是"任意字符"，边界判定会悄悄失效。
--   `[.]` 在两边都是"字面点"，没有这个问题。
-- 为什么每条都带 (?i)：与 Java 侧 SourceJobIdExtractor 的 CASE_INSENSITIVE 对齐，
--   否则大小写不同的 URL 会出现"脚本抽不出、Java 抽出"的两套结果。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t116_job_source_id.sql
-- 回滚：afterEnd/sql/t116_job_source_id_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（先记下来，后面验收"没丢数据"要拿它对）
-- ---------------------------------------------------------------------------
SELECT '=== 基线行数（执行前） ===' AS step;
SELECT 'job' AS tbl, COUNT(*) AS cnt FROM `job`
UNION ALL SELECT 'job(status=1)', COUNT(*) FROM `job` WHERE `status` = 1
UNION ALL SELECT 'application', COUNT(*) FROM `application`
UNION ALL SELECT 'match_record', COUNT(*) FROM `match_record`
UNION ALL SELECT 'job_skill', COUNT(*) FROM `job_skill`
UNION ALL SELECT 'job_offline_report', COUNT(*) FROM `job_offline_report`
UNION ALL SELECT 't19_expected_case', COUNT(*) FROM `t19_expected_case`;

SET @backup_count_sql := IF(EXISTS (
    SELECT 1 FROM information_schema.tables
     WHERE table_schema = DATABASE() AND table_name = 'job_description_backup_t100'
), 'SELECT ''job_description_backup_t100'' AS tbl, COUNT(*) AS cnt FROM job_description_backup_t100',
   'DO 0');
PREPARE stmt FROM @backup_count_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 任务1-1：加列 source_job_id
--   varchar(64)：最长的是 zhipin 的 base62 变体（实测 30 位）与 zhilian 的
--   CC462765780J40883164313（23 位），64 有充足余量。
--   NULL 是**正常值**：抽不出 ID 的行就留 NULL，判重退回 URL hash；
--   MySQL 唯一索引对 NULL 天然放行，所以后面建唯一索引不会挡住它们。
-- ---------------------------------------------------------------------------
SET @has_col := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND COLUMN_NAME = 'source_job_id');
SET @ddl := IF(@has_col = 0,
    'ALTER TABLE `job` ADD COLUMN `source_job_id` VARCHAR(64) NULL COMMENT ''平台岗位ID（T116，从source_url抽取；NULL=抽不出，退回URL判重）'' AFTER `source_url`',
    'SELECT ''source_job_id 已存在，跳过加列'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 任务1-2：建索引 idx_source_job(source, source_job_id)
--   顺序 (source, source_job_id) 而不是反过来：判重查询带 source（三种来源的 ID
--   空间互不相干，bare ID 会跨平台撞），source 是等值条件的必经前缀。
--   先建普通索引、暂不建唯一索引 —— 见文件头 ★。
-- ---------------------------------------------------------------------------
SET @has_idx := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'idx_source_job');
SET @ddl := IF(@has_idx = 0,
    'ALTER TABLE `job` ADD INDEX `idx_source_job` (`source`, `source_job_id`)',
    'SELECT ''idx_source_job 已存在，跳过建索引'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 任务2：从 source_url 回填 source_job_id
--
-- 三条 UPDATE 的共同点：
--   * WHERE source_job_id IS NULL → **只填空值**。重跑受影响 0 行，
--     也不会把人工修正过的 ID 覆盖掉；
--   * 先 SUBSTRING_INDEX(source_url,'?',1) 切掉查询串 —— T116 要治的就是
--     `?ka=search_list_1` 这类参数，容错交给切词，而不是让正则去兜；
--   * REGEXP_LIKE 兜一道：不匹配的行**不动**（保持 NULL），
--     而不是把整条 URL 当成 ID 写进去（那会让所有抽不出的行共享同一个"ID"，
--     是错误方向最坏的一类）。
-- ---------------------------------------------------------------------------

-- 2.1 BOSS 直聘：/job_detail/<id>.html
UPDATE `job`
   SET `source_job_id` = REGEXP_REPLACE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?zhipin[.]com/job_detail/([0-9A-Za-z_~-]{8,64})[.]html$',
           '$1')
 WHERE `source_job_id` IS NULL
   AND `source_url` IS NOT NULL
   AND REGEXP_LIKE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?zhipin[.]com/job_detail/([0-9A-Za-z_~-]{8,64})[.]html$');
-- 期望（2026-10-26 首次执行）受影响 375 行（boss 共 375 行，100%）

-- 2.2 猎聘：/job/<数字>.shtml 或 /a/<数字>.shtml
UPDATE `job`
   SET `source_job_id` = REGEXP_REPLACE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?liepin[.]com/(?:job|a)/([0-9]{4,20})[.]shtml$',
           '$1')
 WHERE `source_job_id` IS NULL
   AND `source_url` IS NOT NULL
   AND REGEXP_LIKE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?liepin[.]com/(?:job|a)/([0-9]{4,20})[.]shtml$');
-- 期望受影响 624 行（liepin 共 624 行，100%）

-- 2.3 智联：CC<企业号>J<岗位号>.htm
UPDATE `job`
   SET `source_job_id` = REGEXP_REPLACE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?zhaopin[.]com/(CC[0-9A-Za-z]*J[0-9A-Za-z]{1,40})[.]htm$',
           '$1')
 WHERE `source_job_id` IS NULL
   AND `source_url` IS NOT NULL
   AND REGEXP_LIKE(
           SUBSTRING_INDEX(`source_url`, '?', 1),
           '(?i)^https?://(?:[a-z0-9-]+[.])?zhaopin[.]com/(CC[0-9A-Za-z]*J[0-9A-Za-z]{1,40})[.]htm$');
-- 期望受影响 510 行（zhilian 共 510 行，100%）

-- ---------------------------------------------------------------------------
-- 任务2-自检：抽取成功率（验收要求 >95%，实测 100%）
-- ---------------------------------------------------------------------------
SELECT '=== 抽取成功率（按来源） ===' AS step;
SELECT `source`,
       COUNT(*)                                        AS total,
       SUM(`source_job_id` IS NOT NULL)                AS extracted,
       SUM(`source_job_id` IS NULL)                    AS missing,
       ROUND(SUM(`source_job_id` IS NOT NULL) * 100.0 / COUNT(*), 2) AS rate_pct
  FROM `job`
 GROUP BY `source`
 ORDER BY total DESC;

-- 抽不出的样本（正常应为空；不为空就是正则没覆盖到的新形态，按这里的样本改正则）
-- SELECT `id`, `source`, `source_url` FROM `job`
--  WHERE `source_job_id` IS NULL AND `source_url` IS NOT NULL LIMIT 20;

-- ---------------------------------------------------------------------------
-- 任务2-自检：重复统计的变化（回填前 vs 回填后）
-- ---------------------------------------------------------------------------
SELECT '=== 重复统计：source+title+company（工单口径，期望回填后仍是 59 组） ===' AS step;
SELECT COUNT(*) AS groups_cnt, SUM(c) AS rows_cnt
  FROM (SELECT `source`, `title`, `company_name`, COUNT(*) c
          FROM `job` GROUP BY 1,2,3 HAVING COUNT(*) > 1) t;

SELECT '=== 重复统计：source+source_job_id（判重键口径，**必须为 0 组**） ===' AS step;
SELECT COUNT(*) AS groups_cnt, COALESCE(SUM(c), 0) AS rows_cnt
  FROM (SELECT `source`, `source_job_id`, COUNT(*) c
          FROM `job`
         WHERE `source_job_id` IS NOT NULL
         GROUP BY 1,2 HAVING COUNT(*) > 1) t;

-- ---------------------------------------------------------------------------
-- 下一步
--   1) 确认上面 rate_pct 全部 100%、且 source_job_id 口径 0 组重复；
--   2) 执行 afterEnd/sql/t116_job_dedup_soft.sql（软去重 + 报告 + 建唯一索引）；
--   3) 再重启 job-service。
--   ★ 顺序不能反：先重启服务、后跑脚本 ⇒ 新代码查 source_job_id 列会报
--     "Unknown column"，每条采集记录都进 failed（入库全红）。
-- ---------------------------------------------------------------------------
