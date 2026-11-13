-- ============================================================================
-- T201：标题标记规则表（可重复执行）
--
-- 【口径】本单只做「判定 + 标记 + 排序 + 可选筛选」，**不从结果里删任何记录**。
--   action 列保留 drop 这个取值，但初始 15 条规则全部是 flag，且代码里
--   没有任何「按规则删结果」的分支（连 drop 的判断都不写：
--   TitleFilterRuleMapper 只查 action='flag' 的启用规则）。
--   将来若真要启用 drop，属于另一张工单，必须先改口径再改代码。
--
-- 【幂等】CREATE TABLE IF NOT EXISTS + INSERT IGNORE（唯一键 uk_tfr_pattern）。
--   重复执行不会产生重复规则、不会覆盖管理员后来改过的 note / enabled。
--   跑法：mysql -uroot -p -D smart_resume < t201_title_filter_rule.sql
-- ============================================================================

CREATE TABLE IF NOT EXISTS `title_filter_rule` (
  `id`          BIGINT       NOT NULL AUTO_INCREMENT,
  `pattern`     VARCHAR(128) NOT NULL COMMENT 'contains 的匹配串，或 regex 的正则',
  `match_type`  VARCHAR(16)  NOT NULL DEFAULT 'contains' COMMENT 'contains | regex',
  `action`      VARCHAR(16)  NOT NULL DEFAULT 'flag' COMMENT 'flag=标记 | drop=保留取值，当前无启用规则',
  `enabled`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用 0=停用',
  `note`        VARCHAR(255) DEFAULT NULL COMMENT '规则说明 / 排查备注',
  `created_at`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tfr_pattern` (`pattern`, `match_type`),
  KEY `idx_tfr_enabled_action` (`enabled`, `action`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
  COMMENT='T201 标题标记规则（只标记，不删结果）';

-- 初始 15 条：与 T201 原工单列出的非技术词一致。
-- 全部 action='flag'：命中只在响应里写 filtered_reason='title_blacklist'，
-- 岗位照常出现在正常列表中（includeFiltered=true 时该字段才透出给管理端）。
INSERT IGNORE INTO `title_filter_rule` (`pattern`, `match_type`, `action`, `enabled`, `note`) VALUES
  ('销售', 'contains', 'flag', 1, 'T201 初始规则：销售类标题'),
  ('客服', 'contains', 'flag', 1, 'T201 初始规则：客服类标题'),
  ('导购', 'contains', 'flag', 1, 'T201 初始规则：导购类标题'),
  ('普工', 'contains', 'flag', 1, 'T201 初始规则：普工类标题'),
  ('司机', 'contains', 'flag', 1, 'T201 初始规则：司机类标题'),
  ('保安', 'contains', 'flag', 1, 'T201 初始规则：保安类标题'),
  ('文员', 'contains', 'flag', 1, 'T201 初始规则：文员类标题'),
  ('主播', 'contains', 'flag', 1, 'T201 初始规则：主播类标题'),
  ('店员', 'contains', 'flag', 1, 'T201 初始规则：店员类标题'),
  ('收银', 'contains', 'flag', 1, 'T201 初始规则：收银类标题'),
  ('传菜', 'contains', 'flag', 1, 'T201 初始规则：传菜类标题'),
  ('洗碗', 'contains', 'flag', 1, 'T201 初始规则：洗碗类标题'),
  ('保洁', 'contains', 'flag', 1, 'T201 初始规则：保洁类标题'),
  ('快递', 'contains', 'flag', 1, 'T201 初始规则：快递类标题'),
  ('仓管', 'contains', 'flag', 1, 'T201 初始规则：仓管类标题');

-- 对账用（不写入库，跑完手工看）：
--   SELECT action, enabled, COUNT(*) FROM title_filter_rule GROUP BY action, enabled;
--   期望只有 flag | 1 | 15 一行。
