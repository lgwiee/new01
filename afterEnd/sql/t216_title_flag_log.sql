-- T216：采集入库标题规则命中日志。
--
-- 为什么单独建表（而不是给 spider_log 加 note）：
--   spider_log 是「一个 URL 抓过一次」的去重日志，url_hash 唯一；
--   把规则命中塞进它的 note/url 会把抓取日志改写成标记日志，语义和唯一键都脏。
--   规则命中是另一件事：一次采集任务里，同一条规则命中多少条标题，只记一条。
--
-- 本脚本可重复执行（IF NOT EXISTS），不会碰 job / spider_log / title_filter_rule。
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t216_title_flag_log.sql

CREATE TABLE IF NOT EXISTS `title_flag_log` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `task_id`       BIGINT       NULL     COMMENT '采集任务 id（手工造数时可为 NULL）',
  `rule_id`       BIGINT       NOT NULL COMMENT 'title_filter_rule.id',
  `pattern`       VARCHAR(64)  NOT NULL COMMENT '命中时的规则原文，规则删了也能追溯',
  `action`        VARCHAR(16)  NOT NULL DEFAULT 'flag' COMMENT 'flag | drop',
  `source_job_id` VARCHAR(128) NULL     COMMENT '采集端原始岗位 id（便于对账）',
  `job_id`        BIGINT       NULL     COMMENT '入库成功后的 job.id；被 drop 拦下时为 NULL',
  `title`         VARCHAR(255) NOT NULL COMMENT '第一条命中标题（聚合后只留一条样本）',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '首次命中时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_task_rule` (`task_id`, `rule_id`),
  KEY `idx_job` (`job_id`),
  KEY `idx_created` (`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='T216 标题规则命中日志（每任务每规则一条）';

-- 验收口径：
--   SHOW COLUMNS FROM title_flag_log;
--   SHOW INDEX FROM title_flag_log;  -- 必须看到 uk_task_rule (task_id, rule_id)
--   SELECT task_id, rule_id, COUNT(*) FROM title_flag_log GROUP BY task_id, rule_id HAVING COUNT(*) > 1;
--   -- 上面这条必须返回 0 行
