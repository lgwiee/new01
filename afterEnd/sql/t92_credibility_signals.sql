-- ============================================================================
-- T92 任务1：可信度信号入库预计算（job 表加三列）
-- ============================================================================
-- 为什么要加列
--   现在 job 表**没有任何可信度列**：credibility_level / employerType 全是
--   @TableField(exist = false) 的内存计算字段，每次请求都把全库在招岗位拉出来
--   逐条重跑 CredibilityEvaluator（实测 /api/job/credibility-stats 1142ms，
--   而同样的分布用 GROUP BY 只要 219ms —— 差的 900ms 全是重复评估）。
--   岗位数一涨就是线性变慢：892 条 1.1s，1 万条会到十几秒。
--
-- 加哪三列
--   1. credibility_level      入库时算好的等级（统计的等级分布直接读它）
--   2. credibility_signals    信号清单 JSON（统计的信号命中数直接反序列化它）
--   3. credibility_computed_at 计算时刻 —— 这是"缓存值有没有过期"的判据，
--      工商核验写进缓存之后，同一家公司的岗位等级会变，必须能发现（见下）
--
-- 关于 level 单独成列（工单只写了后两列，这里补一列并说明理由）
--   工单列的清单里只有 signals 和 computed_at，但验收要"等级分布也不再逐条重算"。
--   如果把 level 塞进 signals 的 JSON 里，统计等级分布就得解析 892 份 JSON，
--   优化做不干净。单独成列后：等级分布 = 内存里数一遍已查出来的字段，零额外成本。
--
-- ★ 一致性（本单最大的风险点，必须写清楚）
--   可信度评估吃两个输入：岗位自身文本 + 公司工商核验缓存（T29）。
--   后者是**可变**的：用户点一次"核验"，这家公司的所有岗位等级都可能变。
--   所以库里的值一律按"缓存"对待，读取时比对
--       company_verify_cache.checked_at  >  job.credibility_computed_at
--   成立就重新算一遍并回写（见 CredibilityPersistenceService）。
--   没有 computed_at 这一列就无法判断"这条是核验前算的还是之后算的"，
--   那才是真正会静默出错的地方。
--
-- ★ 本脚本只建列，不给现有岗位填任何值（保持 NULL）。
--   填值走一次性回填端点 POST /api/job/admin/backfill-credibility（admin-only，
--   幂等可重跑）。没回填时列表/详情/统计自动回退到实时计算，功能不受影响。
--
-- 幂等：用 information_schema 判存在，重复执行只是打印"已存在，跳过"。
-- 执行：mysql -uroot -p smart_resume < t92_credibility_signals.sql
-- ============================================================================

-- ---------- 1. 等级 ----------
SET @ddl_level := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD COLUMN `credibility_level` VARCHAR(8) NULL COMMENT ''可信度等级 L1-L5（入库/回填时算好，NULL=尚未计算）'' AFTER `updated_at`',
              'SELECT ''job.credibility_level 已存在，跳过'' AS skipped')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND COLUMN_NAME = 'credibility_level'
);
PREPARE stmt_level FROM @ddl_level;
EXECUTE stmt_level;
DEALLOCATE PREPARE stmt_level;

-- ---------- 2. 信号清单 ----------
SET @ddl_signals := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD COLUMN `credibility_signals` JSON NULL COMMENT ''命中信号清单 JSON（含 code/label/riskLevel/delta/evidence/matchedText）'' AFTER `credibility_level`',
              'SELECT ''job.credibility_signals 已存在，跳过'' AS skipped')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND COLUMN_NAME = 'credibility_signals'
);
PREPARE stmt_signals FROM @ddl_signals;
EXECUTE stmt_signals;
DEALLOCATE PREPARE stmt_signals;

-- ---------- 3. 计算时刻 ----------
SET @ddl_computed := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD COLUMN `credibility_computed_at` DATETIME NULL COMMENT ''本行 level/signals 的计算时刻；晚于核验缓存 checked_at 即判为过期'' AFTER `credibility_signals`',
              'SELECT ''job.credibility_computed_at 已存在，跳过'' AS skipped')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND COLUMN_NAME = 'credibility_computed_at'
);
PREPARE stmt_computed FROM @ddl_computed;
EXECUTE stmt_computed;
DEALLOCATE PREPARE stmt_computed;

-- ---------- 4. 等级索引（统计/筛选都要按它分组） ----------
SET @ddl_idx := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD INDEX `idx_job_cred_level` (`credibility_level`)',
              'SELECT ''idx_job_cred_level 已存在，跳过'' AS skipped')
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND INDEX_NAME = 'idx_job_cred_level'
);
PREPARE stmt_idx FROM @ddl_idx;
EXECUTE stmt_idx;
DEALLOCATE PREPARE stmt_idx;

-- ---------- 5. 自检：三列在不在 + 当前有多少条待回填 ----------
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'job'
  AND COLUMN_NAME IN ('credibility_level', 'credibility_signals', 'credibility_computed_at')
ORDER BY ORDINAL_POSITION;

SELECT COUNT(*) AS pending_backfill
FROM `job`
WHERE `credibility_signals` IS NULL;
