-- T221：透明投递队列「AI 找岗」的两张新表。
--
-- 契约来源：E:\ds\交付\T221-透明投递队列-设计.md §1。
--   apply_queue        —— 一条"AI 找到并打分、等用户逐条审阅"的岗位
--   apply_action_log   —— 检索/通过/跳过/生成招呼语/确认发送的操作留痕
--
-- 设计红线（与文档 §0 对齐）：
--   AI 只写这张队列表，**绝不**代替用户点发送；status 只有在用户明确确认后
--   才可能变成 SENT。本脚本不写任何业务数据。
--
-- 可重复执行（CREATE TABLE IF NOT EXISTS）；不碰任何现有表。
-- 回滚脚本：afterEnd/sql/t221_apply_queue_rollback.sql
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t221_apply_queue.sql

CREATE TABLE IF NOT EXISTS `apply_queue` (
  `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id`      BIGINT       NOT NULL                 COMMENT '归属用户 user_id（从 token 解析，不收请求体）',
  `job_url`      VARCHAR(512) NULL                     COMMENT '平台原始链接（BOSS 岗位详情页）',
  `job_id`       BIGINT       NULL                     COMMENT '命中我们库里的岗位时回填；未命中为 NULL',
  `title`        VARCHAR(128) NOT NULL                 COMMENT '岗位标题',
  `company`      VARCHAR(128) NULL                     COMMENT '公司名',
  `city`         VARCHAR(64)  NULL                     COMMENT '城市',
  `salary`       VARCHAR(64)  NULL                     COMMENT '薪资原文（如 10-15K）',
  `platform`     VARCHAR(16)  NOT NULL DEFAULT 'BOSS'  COMMENT '来源平台，当前只有 BOSS',
  `score`        INT          NOT NULL DEFAULT 0       COMMENT '0~100，排序用（技能40/薪资20/城市20/标题20）',
  `reason`       VARCHAR(500) NULL                     COMMENT '为什么推荐它（四分项文案 + 命中/缺失技能）',
  `hit_skills`   VARCHAR(255) NULL                     COMMENT '命中技能，逗号分隔',
  `miss_skills`  VARCHAR(255) NULL                     COMMENT '缺失技能，逗号分隔',
  `greeting`     VARCHAR(600) NULL                     COMMENT '起草的招呼语（用户可在行内改写，≤120字）',
  `status`       VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待审 / APPROVED已通过待发 / REJECTED跳过 / SENT已发送 / FAILED发送失败',
  `sent_at`      DATETIME     NULL                     COMMENT '真实发送成功时刻；只有 SENT 才有值',
  `fail_reason`  VARCHAR(255) NULL                     COMMENT '发送失败原因（人话）；只有 FAILED 才有值',
  `batch_id`     VARCHAR(40)  NULL                     COMMENT '同一轮检索的批次号，便于"这批找到 8 个"',
  `created_at`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入队时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_url` (`user_id`, `job_url`),
  KEY `idx_user_status` (`user_id`, `status`),
  KEY `idx_batch` (`batch_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T221 透明投递队列（AI 只检索打分，发送由用户逐条确认）';

CREATE TABLE IF NOT EXISTS `apply_action_log` (
  `id`         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '自增主键',
  `user_id`    BIGINT       NOT NULL                 COMMENT '操作者 user_id',
  `queue_id`   BIGINT       NULL                     COMMENT '关联的 apply_queue.id；检索动作整批记时为 NULL',
  `action`     VARCHAR(32)  NOT NULL                 COMMENT 'SEARCH / APPROVE / REJECT / DRAFT / GREETING_EDIT / SEND',
  `detail`     VARCHAR(500) NULL                     COMMENT '动作细节（批次号、状态迁移、失败原因等）',
  `created_at` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '写入时间',
  PRIMARY KEY (`id`),
  KEY `idx_user_action` (`user_id`, `action`),
  KEY `idx_queue` (`queue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T221 投递审阅操作留痕';

-- 验收口径：
--   SHOW COLUMNS FROM apply_queue;
--   SHOW INDEX FROM apply_queue;   -- 必须看到 uk_user_url / idx_user_status / idx_batch
--   SHOW COLUMNS FROM apply_action_log;
