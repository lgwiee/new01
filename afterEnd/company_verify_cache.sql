-- =====================================================================
-- T29 工商主体核验缓存表
-- 依据：E:\Ai记忆\9-16\需求\T29-工商主体核验接入-需求.md §3.4
--
-- 设计要点（答辩会被问，先写在这）：
--  1. company_name 建 UNIQUE —— 这是"同一公司永不重复查"的物理保证，
--     不靠应用层记得去查缓存。并发下也只会有一条。
--  2. 只存"需要的字段 + 摘要"，不落完整原始响应：
--     天眼查一次登记响应几 KB，264 条全落盘会把这张表的体积撑到无意义。
--     raw_excerpt 是给人复核用的片段，不是备份。
--  3. status 是结论（已核验/查无此企业/状态异常/含劳务派遣牌照/无法核验），
--     不是"有没有查到"。UNKNOWN 与 NOT_FOUND 在这里也必须能分开 ——
--     前者是我们没查成（无凭证/超时/限流），后者是工商库里真没有这家。
--     混成一个值会把"我们的故障"记成"对方的可疑"。
--  4. 不存 token，不存请求头。凭证只活在 ~/.tyc/config.json 里，由 CLI 自己读。
-- =====================================================================

CREATE TABLE IF NOT EXISTS `company_verify_cache` (
  `id`                     BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `company_name`           VARCHAR(80)  NOT NULL                COMMENT '库内公司名（原样，核验的唯一锚点）',
  `matched_name`           VARCHAR(120) DEFAULT NULL            COMMENT '锚定到的工商全名',
  `credit_code`            VARCHAR(32)  DEFAULT NULL            COMMENT '统一社会信用代码',
  `reg_status`             VARCHAR(20)  DEFAULT NULL            COMMENT '登记状态：存续/注销/吊销/清算…',
  `staff_num_range`        VARCHAR(30)  DEFAULT NULL            COMMENT '工商参保人数区间，如 500-999人',
  `business_scope_excerpt` VARCHAR(500) DEFAULT NULL            COMMENT '经营范围摘要（用于判定劳务派遣/职业中介牌照）',
  `legal_person`           VARCHAR(40)  DEFAULT NULL            COMMENT '法定代表人',
  `established_at`         VARCHAR(20)  DEFAULT NULL            COMMENT '成立日期 yyyy-MM-dd',
  `reg_capital`            VARCHAR(40)  DEFAULT NULL            COMMENT '注册资本，原样保留单位',
  `status`                 VARCHAR(20)  NOT NULL                COMMENT '结论：UNCHECKED/VERIFIED/NOT_FOUND/ABNORMAL/STAFFING/UNKNOWN',
  `source`                 VARCHAR(20)  NOT NULL DEFAULT 'tyc-cli' COMMENT '数据来源',
  `candidate_count`        INT          DEFAULT NULL            COMMENT '锚定时命中的候选家数（>1 则结论标注"候选不唯一"）',
  `match_reason`           VARCHAR(255) DEFAULT NULL            COMMENT '选中该主体的理由，可独立复核',
  `staffing_terms`         VARCHAR(120) DEFAULT NULL            COMMENT '命中的牌照关键词，如 职业中介活动,劳务派遣服务',
  `note`                   VARCHAR(255) DEFAULT NULL            COMMENT '给用户看的一句话说明（含额度报错原文转述）',
  `raw_excerpt`            VARCHAR(500) DEFAULT NULL            COMMENT '原始响应摘录，仅供人工复核',
  `checked_at`             DATETIME     NOT NULL                COMMENT '核验时刻',
  `created_at`             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`             DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_company_name` (`company_name`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T29 工商主体核验缓存（同一公司只查一次）';
