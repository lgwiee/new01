-- ============================================================================
-- T16/P3 岗位筛选：给 job 表补「行业」「公司规模」两列
-- ============================================================================
-- 为什么单独出一个脚本：
--   用户要的筛选维度是「行业 - 城市 - 学历 - 公司规模」，但 job 表只有 city /
--   education_required，**没有 industry 和 company_scale** —— 采集端当初根本没抓这两项。
--   这不是前端或筛选接口能补的，缺的是数据。
--
-- 这个脚本只做三件事里的第一件：
--   1. 【本次】建列            <- 就是本文件
--   2. 【采集端】入库时把这两项填进去   （BossJobItem / JobIngestServiceImpl，属于采集任务）
--   3. 【必须】重新采集一次，数据才会真的有值（**绝不发起采集请求**，等另行安排）
--
-- ★ 重要：脚本**不会**给现有 43 条岗位填任何值。它们会保持 NULL。
--   给真实岗位编一个行业/规模，会让"行业筛选"这个功能看起来能用、实际返回假结果，
--   比暂时没这个筛选更糟。
--
-- ★ 本次不改筛选接口的返回：industry / companyScale 现在恒为 NULL，
--   加到 filter-options 里只会返回空数组 —— 那是把"35 项噪声"换成"一片空白"，
--   同样是臃肿。等第 3 步做完、列里真有值了，再在 FilterOptionsResponse 里加两个 List。
--
-- 幂等：用 information_schema 判存在，重复执行只是打印"已存在，跳过"。
-- 执行：mysql -uroot -p smart_resume < job_industry_scale.sql
-- ============================================================================

-- ---------- 1. 行业 ----------
SET @ddl_industry := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD COLUMN `industry` VARCHAR(50) NULL COMMENT ''行业（BOSS 职位详情里的"行业"），采集端尚未抓取，现有行为 NULL'' AFTER `education_required`',
              'SELECT ''job.industry 已存在，跳过'' AS skipped')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND COLUMN_NAME = 'industry'
);
PREPARE stmt_industry FROM @ddl_industry;
EXECUTE stmt_industry;
DEALLOCATE PREPARE stmt_industry;

-- ---------- 2. 公司规模 ----------
SET @ddl_scale := (
    SELECT IF(COUNT(*) = 0,
              'ALTER TABLE `job` ADD COLUMN `company_scale` VARCHAR(30) NULL COMMENT ''公司规模（形如 0-20人 / 100-499人），采集端尚未抓取，现有行为 NULL'' AFTER `industry`',
              'SELECT ''job.company_scale 已存在，跳过'' AS skipped')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'job'
      AND COLUMN_NAME = 'company_scale'
);
PREPARE stmt_scale FROM @ddl_scale;
EXECUTE stmt_scale;
DEALLOCATE PREPARE stmt_scale;

-- ---------- 3. 自检：列在不在、数据是不是全 NULL ----------
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_COMMENT
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'job'
  AND COLUMN_NAME IN ('industry', 'company_scale')
ORDER BY ORDINAL_POSITION;

SELECT COUNT(*)                                        AS total_rows,
       SUM(industry IS NOT NULL)                       AS industry_filled,
       SUM(company_scale IS NOT NULL)                  AS company_scale_filled
FROM `job`;
