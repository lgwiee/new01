-- ============================================================================
-- T193：标注 → 核实 → 通知 全链路 / 后台通知发放  建表脚本
-- ----------------------------------------------------------------------------
-- 执行：mysql -uroot -p123456 -h127.0.0.1 smart_resume < t193_notification_chain.sql
--
-- 【为什么是 announcement 主表 + 展开成 notification 行，而不是 announcement_receipt】
--   1. notification 本来就是"某用户收到的一条消息"，带上 type=ADMIN_ANNOUNCEMENT、
--      biz_type=ANNOUNCEMENT、biz_id=announcement.id 之后，**这一行本身就是回执**；
--      再建 receipt 表只会让"已读 / 未读数 / 分页列表"出现第二套读写口径。
--   2. 现成的唯一索引 uk_notify_idem (user_id, type, biz_type, biz_id) 直接保证
--      "一条公告对同一个人只有一行"，重复发放天然幂等，不需要先查再插。
--   3. 撤回只 UPDATE announcement 一行 status；读取侧统一过滤失效/过期公告，
--      不用批量 UPDATE/DELETE 那 N 行，也不改 notification 的现有列定义语义。
--      ⇒ 旧的 5 种通知类型一条 SQL、一行代码都不用改，回归面最小。
--
-- 【link_url 为什么必须加】
--   工单 §B 要求结果通知能点跳 /seeker/jobs?open=<id>，§C 要求公告可带可选跳转。
--   原 notification 表没有任何存链接的列，前端只能按 type 硬编码目标页 —— 动态 jobId
--   和"管理员自己填的链接"都表达不了。加一个 nullable 列是最小的通用能力。
--
-- 【幂等】CREATE TABLE IF NOT EXISTS + information_schema 判列后再 ALTER（MySQL 8 不支持
--   ADD COLUMN IF NOT EXISTS，所以用 PREPARE 动态 SQL），整段可重复执行，不清数据。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1) 公告主表：一条公告 = 一次发放动作的档案（含范围、有效期、状态、撤回信息）
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `announcement` (
  `id`                  bigint       NOT NULL AUTO_INCREMENT COMMENT '公告ID（notification.biz_id 指向它）',
  `scope`               varchar(16)  NOT NULL                COMMENT '发放范围：ALL / ROLE / USERS',
  `scope_value`         varchar(500) NULL                    COMMENT 'ROLE=角色值；USERS=逗号分隔的用户id；ALL=NULL',
  `title`               varchar(120) NOT NULL                COMMENT '标题',
  `content`             varchar(500) NOT NULL                COMMENT '正文',
  `link_url`            varchar(255) NULL                    COMMENT '可选跳转（站内相对路径，如 /seeker/jobs?open=318）',
  `valid_from`          datetime     NULL                    COMMENT '生效开始；NULL=不限制',
  `valid_to`            datetime     NULL                    COMMENT '生效结束；NULL=不限制',
  `status`              varchar(16)  NOT NULL DEFAULT 'SCHEDULED' COMMENT 'SCHEDULED=定时只存不发 / SENT=已发出 / REVOKED=已撤回',
  `scheduled_at`        datetime     NULL                    COMMENT '预定的发送时刻；只记录，系统不起定时任务（工单：不要定时群发）',
  `recipient_count`     int          NOT NULL DEFAULT 0      COMMENT '发放时算出的接收人数（二次确认与对账用）',
  `delivered_count`     int          NOT NULL DEFAULT 0      COMMENT '实际写入 notification 的行数（幂等命中时会小于接收人数）',
  `created_by`          bigint       NOT NULL                COMMENT '发放管理员 sys_user.id（从 token 取）',
  `created_at`          datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `sent_at`             datetime     NULL,
  `revoked_at`          datetime     NULL,
  `revoked_by`          bigint       NULL,
  PRIMARY KEY (`id`) USING BTREE,
  KEY `idx_ann_status` (`status`) USING BTREE,
  KEY `idx_ann_created` (`created_at`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='管理端公告发放档案（T193 §C）';

-- ----------------------------------------------------------------------------
-- 2) notification 增加可选跳转列（幂等）
-- ----------------------------------------------------------------------------
SET @t193_col_exists := (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME   = 'notification'
    AND COLUMN_NAME  = 'link_url'
);
SET @t193_sql := IF(@t193_col_exists = 0,
  'ALTER TABLE `notification` ADD COLUMN `link_url` varchar(255) NULL COMMENT ''可选跳转链接（T193；NULL=不跳转）'' AFTER `biz_id`',
  'SELECT ''link_url 已存在，跳过'' AS msg');
PREPARE t193_stmt FROM @t193_sql;
EXECUTE t193_stmt;
DEALLOCATE PREPARE t193_stmt;

-- ----------------------------------------------------------------------------
-- 3) 前后校验（执行完看这三行）
-- ----------------------------------------------------------------------------
SELECT COUNT(*) AS announcement_table_exists
  FROM information_schema.TABLES
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'announcement';

SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
  FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'notification'
   AND COLUMN_NAME IN ('link_url', 'biz_id', 'type');

SELECT type, COUNT(*) AS rows_count
  FROM notification
 GROUP BY type
 ORDER BY type;
