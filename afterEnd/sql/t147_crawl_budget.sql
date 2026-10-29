-- =============================================================================
-- T147 任务2：每日采集页数额度「预占 - 结算」
--
-- 背景：改造前只有「每小时任务数上限」，且是**事后判断** —— 并发提交必然超支，
--       超了也只是记一条日志。这里改成「先预占、后结算」：提交时就把额度扣掉，
--       跑完按实际页数退回差额；没上报的任务**不退**（宁可少干活，不可超支）。
--
-- 两个独立计数器（工单「决策已定」）：
--   list_pages   列表页   默认每日 60
--   detail_pages 详情页   默认每日 150
-- 不合成一个"页"：列表页与详情页的风控风险差一个量级（详情 15–25s 间隔是红线）。
--
-- 日期口径：budget_date 由**后端**按 Asia/Shanghai 计算后写入，不用 MySQL 的
--   CURDATE()（那取的是连接的 serverTimezone，配置一改就跨天）。
--
-- 幂等：全部 CREATE TABLE IF NOT EXISTS，可重复执行。
-- 回滚：见 t147_crawl_budget_rollback.sql（DROP 两张表；不影响既有业务表）。
-- =============================================================================

-- ---------------------------------------------------------------------------
-- 1) 每日额度账本：一行 = 一个 user 的一天
--    *_used 同时包含「已结算的」与「预占中的」—— 预占即扣减，结算时退回差额。
--    这样"剩余 = 限额 - used"永远成立，并发时不需要再算一遍预占总和。
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS crawl_daily_budget (
  id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  user_id           BIGINT          NOT NULL DEFAULT 0 COMMENT '0=系统/未识别身份的统一池',
  budget_date       DATE            NOT NULL COMMENT '额度归属日（Asia/Shanghai）',
  list_pages_used   INT             NOT NULL DEFAULT 0 COMMENT '列表页已用（含预占中）',
  detail_pages_used INT             NOT NULL DEFAULT 0 COMMENT '详情页已用（含预占中）',
  created_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_date (user_id, budget_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T147 每日采集页数额度账本';

-- ---------------------------------------------------------------------------
-- 2) 预占单：一次采集任务一张
--    status: 0=预占中  1=已结算  2=未上报（超时/掉线/取消，额度视为用掉）
--    task_ref: 业务侧任务标识（crawl_task id / backfill taskId），排障用，不参与判定
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS crawl_page_reservation (
  reservation_id        VARCHAR(40) NOT NULL COMMENT '预占单号（UUID32）',
  user_id               BIGINT      NOT NULL DEFAULT 0,
  budget_date           DATE        NOT NULL COMMENT '预占所属日；跨日不可复用',
  list_pages_reserved   INT         NOT NULL DEFAULT 0,
  detail_pages_reserved INT         NOT NULL DEFAULT 0,
  list_pages_used       INT         NOT NULL DEFAULT 0 COMMENT '结算时写入的实际值',
  detail_pages_used     INT         NOT NULL DEFAULT 0,
  status                TINYINT     NOT NULL DEFAULT 0 COMMENT '0=预占中 1=已结算 2=未上报',
  purpose               VARCHAR(40) NOT NULL DEFAULT '' COMMENT 'backfill / crawl',
  task_ref              VARCHAR(64) NOT NULL DEFAULT '' COMMENT 'crawl_task id 或回填 taskId',
  created_at            DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  finished_at           DATETIME    NULL,
  PRIMARY KEY (reservation_id),
  KEY idx_user_date (user_id, budget_date),
  KEY idx_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T147 采集页数预占单';

-- ---------------------------------------------------------------------------
-- 3) 自检（执行后应看到两张表）
-- ---------------------------------------------------------------------------
-- SHOW TABLES LIKE 'crawl_%';
