-- ============================================================================
-- T116 —— 判重键换成 (source, 平台岗位ID)【第 3 步：存量软去重 + 建唯一索引】
-- ----------------------------------------------------------------------------
-- 前置：先执行完 t116_job_source_id.sql（加列 + 回填）。
--
-- 做什么：
--   同一 (source, source_job_id) 有多行时 → 保留一行，其余**不删除**，
--   只置 status=0 / offline_reason='dedup'（随时能回滚），并把引用迁到保留行：
--     · job_skill            → 合并（INSERT IGNORE 去重）
--     · application.job_id   → 重指向保留行（用户数据，不能丢）
--     · match_record.job_id  → 重指向保留行（有 uk(user_id,resume_id,job_id)，冲突行单列出来不迁）
--   最后才建唯一索引 uk_source_jobid(source, source_job_id)。
--
-- ⚠️ 本次执行的真实结果（2026-10-26，写在脚本里免得下一个人以为脚本没跑对）：
--   候选组 = 0 组。存量 1509 行里按 (source, source_job_id) 分组**没有任何重复**，
--   因为那 59 组 source+title+company 重复全是**平台 ID 不同的独立岗位**
--   （38 组跨城市、21 组同城）。所以本脚本这一趟是**空操作**：
--   0 组下线、0 条 application/match_record 迁移、0 条 skill 合并。
--   这不是失败 —— 它保证的是"以后真出现重复时，有脚本能处理且可回滚"。
--
-- 保留哪一行（工单规则 + 一处刻意的补充）：
--   工单：保留 last_seen_at 最新的一行。
--   实现：ORDER BY (status=1) DESC, last_seen_at DESC, id DESC。
--   多的第一项是**必须先看是否在招**：如果不看 status，会出现
--   "把一条在招的行下线、留一条已下架的行当代表"——最后这条岗位从列表上消失，
--   而它本该还在。若你要严格照工单（纯 last_seen_at），把第一项删掉即可。
--   last_seen_at 为 NULL 的排最后（NULL 在 MySQL 降序里本来就是最后，这里显式写
--   (last_seen_at IS NULL) 是为了让"NULL 最小"这个意图在 SQL 里可见）。
--
-- 为什么把被下线行的 source_job_id 置 NULL：
--   软删除不删行 ⇒ 被下线行仍然占着 (source, source_job_id) 这个组合，
--   **唯一索引会建不上**（Duplicate entry）。所以下线后把这个键让给保留行，
--   原值记在 t116_dedup_map.old_source_job_id 里，回滚时原样还回去。
--   这也是"软去重可回滚"能成立的前提。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t116_job_dedup_soft.sql
-- 回滚：afterEnd/sql/t116_job_source_id_rollback.sql
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 0. 映射表（回滚与报告的唯一依据）
--    没有它，回滚就不知道"哪几行是被下线的、它们的 job_id 原来指向谁"，
--    也就谈不上可回滚。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `t116_dedup_map` (
  `dropped_id`        BIGINT      NOT NULL COMMENT '被下线的 job.id',
  `kept_id`           BIGINT      NOT NULL COMMENT '保留的 job.id',
  `source`            VARCHAR(30)          DEFAULT NULL,
  `source_job_id`     VARCHAR(64)          DEFAULT NULL COMMENT '原值（下线时从 dropped 行上摘下来的）',
  `old_status`        TINYINT              DEFAULT NULL,
  `old_offline_at`    DATETIME             DEFAULT NULL,
  `old_offline_reason` VARCHAR(200)        DEFAULT NULL,
  `dropped_last_seen_at` DATETIME          DEFAULT NULL,
  `created_at`        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`dropped_id`),
  KEY `idx_kept` (`kept_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T116 软去重映射（回滚依据，勿手工清理）';

CREATE TABLE IF NOT EXISTS `t116_dedup_skill_moved` (
  `kept_id`    BIGINT NOT NULL,
  `dropped_id` BIGINT NOT NULL,
  `skill_id`   BIGINT NOT NULL,
  `weight`     INT    NOT NULL DEFAULT 1,
  PRIMARY KEY (`kept_id`, `skill_id`),
  KEY `idx_dropped` (`dropped_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T116 合并进保留行的 job_skill（回滚时按此删除）';

-- 用户数据的两张"迁过哪几条"的账。
-- 为什么要单独记：迁完之后 application 里既有"本来就指向保留行"的行、
-- 也有"从被下线行迁过来"的行，光看 job_id 分不出来 —— 回滚时全量反向迁
-- 会把原本属于保留行的用户数据错误地搬到被下线行上。
CREATE TABLE IF NOT EXISTS `t116_dedup_app_moved` (
  `app_id`     BIGINT NOT NULL COMMENT 'application.id',
  `dropped_id` BIGINT NOT NULL COMMENT '它原来指向的（已下线的）job.id',
  PRIMARY KEY (`app_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T116 已迁移的 application（回滚依据）';

CREATE TABLE IF NOT EXISTS `t116_dedup_match_moved` (
  `match_id`   BIGINT NOT NULL COMMENT 'match_record.id',
  `dropped_id` BIGINT NOT NULL COMMENT '它原来指向的（已下线的）job.id',
  PRIMARY KEY (`match_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T116 已迁移的 match_record（回滚依据）';

-- ---------------------------------------------------------------------------
-- 1. 候选组（执行前先看一眼，满足"报告里能对上账"）
-- ---------------------------------------------------------------------------
SELECT '=== 1. 候选重复组（source + source_job_id 相同且 >1 行）===' AS step;
SELECT `source`, `source_job_id`, COUNT(*) AS rows_cnt
  FROM `job`
 WHERE `source_job_id` IS NOT NULL
 GROUP BY `source`, `source_job_id`
HAVING COUNT(*) > 1
 ORDER BY rows_cnt DESC, `source`;

-- ---------------------------------------------------------------------------
-- 2. 记录映射：每组保留一行，其余进 map
--    窗口函数选保留行；derived table 而不是 CTE —— MySQL 有
--    `WITH ... SELECT/UPDATE/DELETE`，但 INSERT 里套 WITH 的写法在不同小版本上不稳，
--    派生表是各版本都认的写法。
-- ---------------------------------------------------------------------------
INSERT IGNORE INTO `t116_dedup_map`
       (`dropped_id`, `kept_id`, `source`, `source_job_id`,
        `old_status`, `old_offline_at`, `old_offline_reason`, `dropped_last_seen_at`)
SELECT r.`id`, r.`kept_id`, r.`source`, r.`source_job_id`,
       r.`status`, r.`offline_at`, r.`offline_reason`, r.`last_seen_at`
  FROM (
        SELECT `id`, `source`, `source_job_id`, `status`, `offline_at`, `offline_reason`, `last_seen_at`,
               COUNT(*) OVER (PARTITION BY `source`, `source_job_id`) AS grp_size,
               FIRST_VALUE(`id`) OVER (
                   PARTITION BY `source`, `source_job_id`
                   ORDER BY (`status` = 1) DESC,
                            (`last_seen_at` IS NULL) ASC,
                            `last_seen_at` DESC,
                            `id` DESC) AS kept_id
          FROM `job`
         WHERE `source_job_id` IS NOT NULL
       ) r
 WHERE r.grp_size > 1
   AND r.`id` <> r.kept_id;

-- ---------------------------------------------------------------------------
-- 3. job_skill 合并：被下线行的技能 → 保留行（保留行没有的才插）
--    先记账再插入：只有"真的要新增"的 pair 才进 t116_dedup_skill_moved，
--    回滚时按这张表删，不会误删保留行本来就有的技能。
-- ---------------------------------------------------------------------------
INSERT IGNORE INTO `t116_dedup_skill_moved` (`kept_id`, `dropped_id`, `skill_id`, `weight`)
SELECT m.`kept_id`, m.`dropped_id`, js.`skill_id`, js.`weight`
  FROM `t116_dedup_map` m
  JOIN `job_skill` js ON js.`job_id` = m.`dropped_id`
 WHERE NOT EXISTS (SELECT 1 FROM `job_skill` k
                    WHERE k.`job_id` = m.`kept_id` AND k.`skill_id` = js.`skill_id`);

-- uk_job_skill(job_id, skill_id) 兜底去重；INSERT IGNORE 让重跑无害
INSERT IGNORE INTO `job_skill` (`job_id`, `skill_id`, `weight`)
SELECT `kept_id`, `skill_id`, `weight` FROM `t116_dedup_skill_moved`;

-- ---------------------------------------------------------------------------
-- 4. application.job_id 重指向
--    application 只有普通索引 idx_app_user_job(user_id, job_id)，
--    没有唯一约束 ⇒ 重指向不会撞键，可以整批放心迁。
-- ---------------------------------------------------------------------------
SELECT '=== 4. 待迁移的用户数据（执行前）===' AS step;
SELECT 'application' AS tbl, COUNT(*) AS pending_rows
  FROM `application` a JOIN `t116_dedup_map` m ON a.`job_id` = m.`dropped_id`
UNION ALL
SELECT 'match_record(无冲突)', COUNT(*)
  FROM `match_record` r JOIN `t116_dedup_map` m ON r.`job_id` = m.`dropped_id`
 WHERE NOT EXISTS (SELECT 1 FROM `match_record` k
                    WHERE k.`user_id` = r.`user_id` AND k.`resume_id` = r.`resume_id`
                      AND k.`job_id` = m.`kept_id`);

-- 先记账（回滚的唯一依据），再迁
INSERT IGNORE INTO `t116_dedup_app_moved` (`app_id`, `dropped_id`)
SELECT a.`id`, a.`job_id`
  FROM `application` a JOIN `t116_dedup_map` m ON a.`job_id` = m.`dropped_id`;

UPDATE `application` a
  JOIN `t116_dedup_app_moved` v ON v.`app_id` = a.`id`
  JOIN `t116_dedup_map` m       ON m.`dropped_id` = v.`dropped_id`
   SET a.`job_id` = m.`kept_id`,
       a.`updated_at` = a.`updated_at`   -- 显式赋原值：别让 ON UPDATE 把时间刷成今天
 WHERE a.`job_id` = m.`dropped_id`;      -- 幂等：重跑时已经指向保留行，不再动

-- ---------------------------------------------------------------------------
-- 5. match_record.job_id 重指向（**带冲突检测**）
--    uk_user_resume_job(user_id, resume_id, job_id)：如果同一个用户对"保留行"和
--    "被下线行"各有一条匹配记录，直接迁就会撞唯一键，整条 UPDATE 报错回滚。
--    这种行**不动**，列出来让人看 —— 删掉它们等于替用户做了"哪条记录该留"的决定。
--
--    实现上先把冲突行落进一张表，再用 LEFT JOIN ... IS NULL 排除：
--    MySQL 不允许"UPDATE 一张表、同时在子查询里 SELECT 同一张表"（错误 1093），
--    所以不能用 WHERE NOT EXISTS (SELECT ... FROM match_record ...)。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `t116_dedup_match_conflict` (
  `dropped_match_id` BIGINT NOT NULL COMMENT '被下线行上的 match_record.id（不迁移）',
  `kept_match_id`    BIGINT NOT NULL COMMENT '已存在的、指向保留行的 match_record.id',
  PRIMARY KEY (`dropped_match_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T116 match_record 重指向冲突（需人工判断）';

INSERT IGNORE INTO `t116_dedup_match_conflict` (`dropped_match_id`, `kept_match_id`)
SELECT r.`id`, k.`id`
  FROM `match_record` r
  JOIN `t116_dedup_map` m ON r.`job_id` = m.`dropped_id`
  JOIN `match_record` k   ON k.`user_id` = r.`user_id`
                         AND k.`resume_id` = r.`resume_id`
                         AND k.`job_id` = m.`kept_id`;

SELECT '=== 5. match_record 冲突行（不迁移，需人工判断）===' AS step;
SELECT r.`id` AS dropped_match_id, c.`kept_match_id`,
       r.`user_id`, r.`resume_id`, r.`job_id` AS old_job_id, m.`kept_id` AS new_job_id,
       r.`match_score` AS dropped_score
  FROM `t116_dedup_match_conflict` c
  JOIN `match_record` r ON r.`id` = c.`dropped_match_id`
  JOIN `t116_dedup_map` m ON m.`dropped_id` = r.`job_id`;

-- 先记账（只记"还指向被下线行、且不冲突"的那些），再迁。
-- 顺序不能反：迁完之后 r.job_id = kept_id 的行里既有"本来就指向保留行"的，
-- 也有"刚迁过来"的，届时已无法区分。
INSERT IGNORE INTO `t116_dedup_match_moved` (`match_id`, `dropped_id`)
SELECT r.`id`, m.`dropped_id`
  FROM `match_record` r
  JOIN `t116_dedup_map` m ON r.`job_id` = m.`dropped_id`
  LEFT JOIN `t116_dedup_match_conflict` c ON c.`dropped_match_id` = r.`id`
 WHERE c.`dropped_match_id` IS NULL;

UPDATE `match_record` r
  JOIN `t116_dedup_match_moved` v ON v.`match_id` = r.`id`
  JOIN `t116_dedup_map` m         ON m.`dropped_id` = v.`dropped_id`
   SET r.`job_id` = m.`kept_id`,
       r.`updated_at` = r.`updated_at`   -- 显式赋原值：别让 ON UPDATE 把时间刷成今天
 WHERE r.`job_id` = m.`dropped_id`;

-- ---------------------------------------------------------------------------
-- 6. 下线被去重的行（只动还在招的行；已经下架的保持原状，不覆盖它的下架原因）
-- ---------------------------------------------------------------------------
UPDATE `job` j
  JOIN `t116_dedup_map` m ON j.`id` = m.`dropped_id`
   SET j.`status` = 0,
       j.`offline_reason` = 'dedup',
       j.`offline_at` = NOW(),
       j.`updated_at` = NOW()
 WHERE j.`status` = 1;

-- ---------------------------------------------------------------------------
-- 7. 让出唯一键：把已被下线行的 source_job_id 摘下来（原值已在 map 里）
--    ★ 这一步是唯一索引能建上的前提，见文件头说明。
--    ★ 只摘"真的下线了"的行：status 仍是 1 的（比如本来就没进 map）不动。
-- ---------------------------------------------------------------------------
UPDATE `job` j
  JOIN `t116_dedup_map` m ON j.`id` = m.`dropped_id`
   SET j.`source_job_id` = NULL,
       j.`updated_at` = j.`updated_at`
 WHERE j.`status` = 0;

-- ---------------------------------------------------------------------------
-- 8. 报告：每组保留了哪条、下线了哪几条
-- ---------------------------------------------------------------------------
SELECT '=== 8. 去重明细（空表 = 本批没有需要去重的行）===' AS step;
SELECT m.`source`, m.`source_job_id`,
       m.`kept_id`,
       GROUP_CONCAT(m.`dropped_id` ORDER BY m.`dropped_id`) AS dropped_ids,
       COUNT(*) AS dropped_cnt,
       MAX(k.`last_seen_at`) AS kept_last_seen_at,
       MAX(k.`status`)       AS kept_status
  FROM `t116_dedup_map` m
  LEFT JOIN `job` k ON k.`id` = m.`kept_id`
 GROUP BY m.`source`, m.`source_job_id`, m.`kept_id`
 ORDER BY dropped_cnt DESC;

SELECT '=== 8.1 迁移计数 ===' AS step;
SELECT '被下线的行' AS metric, COUNT(*) AS cnt FROM `t116_dedup_map`
UNION ALL SELECT 'application 已重指向', COUNT(*)
  FROM `application` a JOIN `t116_dedup_map` m ON a.`job_id` = m.`kept_id`
UNION ALL SELECT 'match_record 已重指向', COUNT(*)
  FROM `match_record` r JOIN `t116_dedup_map` m ON r.`job_id` = m.`kept_id`
UNION ALL SELECT 'job_skill 合并进保留行', COUNT(*) FROM `t116_dedup_skill_moved`;

-- ---------------------------------------------------------------------------
-- 9. 建唯一索引（**最后一步**）
--    source_job_id IS NULL 的行不参与唯一约束（MySQL 唯一索引对 NULL 天然放行），
--    所以"抽不出 ID 的源"不会被这条索引挡住。
--    如果这里报 Duplicate entry，说明第 7 步没生效（还有行占着同一个键），
--    先跑下面的自检 SQL 找出那几行再处理，不要 Drop 索引了事。
-- ---------------------------------------------------------------------------
SET @has_uk := (
    SELECT COUNT(*) FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job' AND INDEX_NAME = 'uk_source_jobid');
SET @ddl := IF(@has_uk = 0,
    'ALTER TABLE `job` ADD UNIQUE KEY `uk_source_jobid` (`source`, `source_job_id`)',
    'SELECT ''uk_source_jobid 已存在，跳过'' AS skipped');
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 10. 验收自检（与工单验收 1/2/3/5 一一对应）
-- ---------------------------------------------------------------------------
SELECT '=== A1 按平台ID的重复组（必须 0）===' AS step;
SELECT COUNT(*) AS dup_groups FROM (
    SELECT `source`, `source_job_id` FROM `job`
     WHERE `source_job_id` IS NOT NULL
     GROUP BY 1,2 HAVING COUNT(*) > 1) t;

SELECT '=== A2 source+title+company 重复组（工单口径）===' AS step;
SELECT COUNT(*) AS groups_cnt, SUM(c) AS rows_cnt FROM (
    SELECT `source`, `title`, `company_name`, COUNT(*) c
      FROM `job` GROUP BY 1,2,3 HAVING COUNT(*) > 1) t;

SELECT '=== A3 行数 vs 基线（job 1509 / application 12 / match_record 14，基线见主脚本第 0 步）===' AS step;
SELECT 'job' AS tbl, COUNT(*) AS cnt FROM `job`
UNION ALL SELECT 'job(status=1)', COUNT(*) FROM `job` WHERE `status` = 1
UNION ALL SELECT 'application', COUNT(*) FROM `application`
UNION ALL SELECT 'match_record', COUNT(*) FROM `match_record`
UNION ALL SELECT 'job_skill', COUNT(*) FROM `job_skill`;

SELECT '=== A4 仍指向已下线行的用户数据（必须 0）===' AS step;
SELECT 'application' AS tbl, COUNT(*) AS bad_rows
  FROM `application` a JOIN `job` j ON j.`id` = a.`job_id`
 WHERE j.`status` = 0 AND j.`offline_reason` = 'dedup'
UNION ALL
SELECT 'match_record', COUNT(*)
  FROM `match_record` r JOIN `job` j ON j.`id` = r.`job_id`
 WHERE j.`status` = 0 AND j.`offline_reason` = 'dedup';

SELECT '=== A5 唯一索引（期望 1 行）===' AS step;
SHOW INDEX FROM `job` WHERE Key_name = 'uk_source_jobid';
