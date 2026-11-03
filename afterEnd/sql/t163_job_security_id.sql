-- ============================================================================
-- T163 —— 把 BOSS 的 security_id 存下来：job.security_id VARCHAR(512) NULL
-- ----------------------------------------------------------------------------
-- 为什么加这一列（一句话：补 JD 的命中率被"能不能搜到"卡死在 13%）：
--
--   补 JD 现在的流程是「拿标题/公司去重搜 → 在结果里找到这一条 → 取它的
--   security_id → 调详情」。所以能不能补上，取决于"平台还搜不搜得到它"：
--
--     今天补 JD 三批（每批 20 条）：updated 4 / 1 / 0，notFound 15 / 18 / 19
--     四轮纯列表采集"命中已有僵尸岗"数：1 / 2 / 3 / 3（每页 15 条）
--     → 约 13% 命中率，其余全是"搜不到"，不是"详情失败"
--
--   而 security_id 本来就在采集端返回里，只是没存：
--     · 采集端 /api/jobs/search 的每个 item 都带它（api_server.py:343
--       `item.get("security_id")`）；
--     · Java 侧 BossJobItem 也已经映射（`@JsonProperty("security_id") securityId`）；
--     · **job 表没有这一列** → 入库时丢掉 → 事后只能重搜。
--
--   存下来之后：目标行有 security_id 就直接 fetchDetail，一次性把 13% → 接近
--   100%（对有 security_id 的行）。
--
-- 为什么是 varchar(512) 而不是工单原写的 255（**实测推翻了"约 200 字符"这个前提**）：
--   采集端本地缓存（~/.boss-agent/cache/boss_agent.db 的 search_cache，19 个
--   搜索响应）里有 270 条真实 item，逐个量 security_id：
--
--     min 224 · 中位 328 · max 332 · **>255 的占 244/270 = 90.4%**
--     ≤255: 26/270    ≤300: 56/270    ≤384: 270/270    ≤512: 270/270
--
--   api_server.py:181 那句"约 200 字符"是早期样本的结论，已经不准了。
--   若照 255 建列，本机 sql_mode 含 STRICT_TRANS_TABLES：
--     · 不截断 → 90% 的 boss 行入库直接 ERROR 1406（Data too long），整条记录 failed；
--     · 截断   → 得到一个"看起来对但错"的键，详情可能拉到别的岗位或 404，
--                还会把"键错了"伪装成"岗位没了"（污染 notFound 口径）。
--   两者都比"列宽一点"贵得多，所以取 512（实测上限 332 的 1.54 倍，够几轮格式变化）。
--   **本列不建索引**（只按 id 回查，从不按它过滤），宽一点没有查询代价。
--
-- 为什么不截断（DSH 2026-11-03 拍板）：超过 512 字符就**存 NULL + WARN**
--   （日志带 source_url/title 与长度）。截断得到的是错键，而错键是静默错误 ——
--   这条规则由 JobIngestServiceImpl#securityIdOf 实现，单测钉住（333 存得进、
--   >512 存 NULL 且打 WARN）。
--
-- 为什么要 NULL 而不是 NOT NULL DEFAULT ''：
--   只有 source='boss' 有值。liepin / zhilian 本来就不返回这个字段，
--   给它们写 '' 等于用"空串"冒充"平台给了但我们没拿到"，事后无法区分
--   "没有"与"采集端漏了"。NULL 才是"这个平台没有这个东西"。
--   **不要拿 source_job_id 或 source_url 里那串 job_id 兜底填进来** ——
--   采集端的详情接口只认 security_id，塞错了只会让"直连"全部失败，
--   而且是静默失败（返回 notFound，看起来像岗位没了）。
--
-- 幂等：列不存在 → ADD；存在但宽度不是 512 → MODIFY；已是 512 → 打印 skipped。
--
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 smart_resume < afterEnd/sql/t163_job_security_id.sql
-- 回滚：afterEnd/sql/t163_job_security_id_rollback.sql
-- 配套代码：Job#securityId、JobIngestServiceImpl#convertToJob（只对 boss 写）、
--           JdBackfillTarget#securityId + JobIngestServiceImpl#runSecurityIdDetails
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 第 0 步：基线（执行前后各看一次，证明"只加了一列、没动行数"）
-- ---------------------------------------------------------------------------
SELECT '=== T163 基线（执行前） ===' AS step;
SELECT COUNT(*) AS job_total,
       SUM(source = 'boss')    AS boss_cnt,
       SUM(source = 'liepin')  AS liepin_cnt,
       SUM(source = 'zhilian') AS zhilian_cnt
  FROM `job`;

SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME = 'security_id';

-- ---------------------------------------------------------------------------
-- 第 1 步：备份整表（工单要求：先备份，再改结构）
--   CREATE TABLE … AS SELECT * 不带回原表的索引/自增/字符集细节，
--   它是**快照**不是可替换的副本 —— 回滚时按 id 逐列比对或整列捞回，
--   不要拿它当 job 表用（没有 uk_source_jobid，会重复插入）。
--   IF NOT EXISTS：重跑本脚本不会把备份覆盖成"已经加过列之后"的样子
--   （那样就失去了"改前快照"的意义）。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `job_bak_t163` AS SELECT * FROM `job`;

SELECT '=== T163 备份表行数（必须与上面的 job_total 相同） ===' AS step;
SELECT (SELECT COUNT(*) FROM `job`)           AS job_total_now,
       (SELECT COUNT(*) FROM `job_bak_t163`)  AS job_bak_total;

-- ---------------------------------------------------------------------------
-- 第 2 步：加列 / 校准宽度（幂等）
--   AFTER source_job_id：两列都是"平台引用键"，放一起看代码找列更快；
--   放表尾也行，但列顺序本身就是给读库的人的线索。
--   三种情形：
--     ① 没有这一列            → ADD VARCHAR(512)
--     ② 有但宽度不是 512（如先按工单建过 255） → MODIFY 到 512（列内数据保留）
--     ③ 已经是 512            → 只打印 skipped
-- ---------------------------------------------------------------------------
SET @exists := (
    SELECT COUNT(*) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'security_id');
SET @width := (
    SELECT IFNULL(MAX(CHARACTER_MAXIMUM_LENGTH), 0) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
       AND COLUMN_NAME = 'security_id');

SET @ddl := CASE
    WHEN @exists = 0 THEN
        'ALTER TABLE `job` ADD COLUMN `security_id` VARCHAR(512) NULL COMMENT ''BOSS 搜索项加密 id（实测 min224/median328/max332），仅 source=boss 有值；T163 起用于补 JD 直连详情'' AFTER `source_job_id`'
    WHEN @width <> 512 THEN
        'ALTER TABLE `job` MODIFY COLUMN `security_id` VARCHAR(512) NULL COMMENT ''BOSS 搜索项加密 id（实测 min224/median328/max332），仅 source=boss 有值；T163 起用于补 JD 直连详情'''
    ELSE 'SELECT ''job.security_id 已是 varchar(512)，跳过'' AS skipped'
END;
PREPARE stmt FROM @ddl; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------------
-- 第 3 步：结构自检
--   期望：varchar(512)、IS_NULLABLE=YES、行数与基线一致（ALTER 不删行）。
-- ---------------------------------------------------------------------------
SELECT '=== T163 结构自检（执行后） ===' AS step;
SELECT COLUMN_NAME, COLUMN_TYPE, CHARACTER_MAXIMUM_LENGTH AS max_len, IS_NULLABLE, COLUMN_COMMENT
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'job'
   AND COLUMN_NAME = 'security_id';

SELECT COUNT(*) AS job_total_after,
       SUM(security_id IS NOT NULL AND security_id <> '') AS with_security_id
  FROM `job`;

-- ---------------------------------------------------------------------------
-- 第 4 步：怎么"回填"存量行
--   ⚠️ 这里**没有** UPDATE 语句，也不该有：security_id 只能从平台的搜索结果里拿，
--   写 SQL 去凑（比如拆 source_url）就是拿错的值冒充，会让直连全部静默失败。
--   存量行的唯一回填途径是**下一次采集**：
--     · 新插入的行 → 入库时直接写（JobIngestServiceImpl#convertToJob）；
--     · 命中的老行 → 判重命中时补写（fillSecurityIdIfAbsent，只在原值为空时写）。
--   所以本脚本跑完，boss 行仍然全是 NULL —— 这是预期结果，不是漏了一步。
-- ---------------------------------------------------------------------------
SELECT '=== 各来源的 security_id 覆盖（脚本刚跑完时应全为 0） ===' AS step;
SELECT source,
       COUNT(*) AS total,
       SUM(security_id IS NOT NULL AND security_id <> '') AS with_security_id
  FROM `job`
 GROUP BY source
 ORDER BY source;
