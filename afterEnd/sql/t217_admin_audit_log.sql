-- T217：D 级危险操作审计留痕表。
--
-- 字段严格照 docs/04-权限与审计.md §3，不自行增删级别定义或索引：
--   operator_id/operator_name/action/level/target_type/target_id/params/result/error_msg/ip/created_at
--   + 三个索引 idx_created / idx_action / idx_operator
--
-- 可重复执行（CREATE TABLE IF NOT EXISTS）；不碰任何业务表。
-- 回滚脚本：afterEnd/sql/t217_admin_audit_log_rollback.sql
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t217_admin_audit_log.sql

CREATE TABLE IF NOT EXISTS `admin_audit_log` (
  `id`            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `operator_id`   BIGINT       NOT NULL                 COMMENT '操作者 user_id',
  `operator_name` VARCHAR(64)  NOT NULL                 COMMENT '冗余用户名，改名后仍可追溯',
  `action`        VARCHAR(64)  NOT NULL                 COMMENT '语义化动作码，如 JOB_CONFIRM_OFFLINE',
  `level`         VARCHAR(8)   NOT NULL DEFAULT 'D'     COMMENT '权限级别，本表只记 D 级',
  `target_type`   VARCHAR(32)  NULL                     COMMENT 'JOB / USER / ANNOUNCEMENT / CRAWL_TASK / REPORT',
  `target_id`     VARCHAR(64)  NULL                     COMMENT '目标对象 id',
  `params`        VARCHAR(1000) NULL                    COMMENT '关键参数 JSON（已脱敏；不存密码/token/完整邮箱/完整手机号）',
  `result`        VARCHAR(16)  NOT NULL                 COMMENT 'SUCCESS / FAIL / PARTIAL',
  `error_msg`     VARCHAR(255) NULL                     COMMENT '失败原因；成功时为 NULL',
  `ip`            VARCHAR(64)  NULL                     COMMENT 'X-Forwarded-For 首段，取不到用 RemoteAddr',
  `created_at`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
  PRIMARY KEY (`id`),
  KEY `idx_created` (`created_at`),
  KEY `idx_action` (`action`),
  KEY `idx_operator` (`operator_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T217 D 级危险操作审计日志';

-- 验收口径：
--   SHOW COLUMNS FROM admin_audit_log;
--   SHOW INDEX FROM admin_audit_log;  -- 必须看到 PRIMARY / idx_created / idx_action / idx_operator
