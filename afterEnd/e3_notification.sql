-- ============================================================================
-- T67 / §C —— E3 站内通知 建表脚本
-- ----------------------------------------------------------------------------
-- 需求出处：`E:\Ai记忆\10-08\需求\T67-B档三件-工单.md` §C
-- 用户拍板原文：「还要建通知表，毕竟主要还是学习」
--   ⇒ 目标不是"页面标黄"，而是把通知链路走通：**表 → 生成 → 未读 → 已读**。
--
-- 执行方式（二选一）：
--   1) mysql -uroot -p123456 smart_resume < e3_notification.sql
--   2) Navicat / IDEA 打开本文件整段执行
--
-- 说明：
--   * 只 **新建** 一张表，**不动任何现有表结构**（铁律 §D.2）。
--   * 库 = smart_resume（6 个服务共用同一个库）。
--   * CREATE TABLE IF NOT EXISTS ⇒ 可重复执行，不会清掉已有数据。
--   * 本表不灌种子数据：通知由**业务真的跑出来**
--     （详见 NotificationServiceImpl 的两个生成入口），这样"生成"这一环才有东西可验。
--
-- 【幂等键：为什么是唯一索引，而不是"先查再插"】
--   uk_notify_idem (user_id, type, biz_type, biz_id) 的含义是：
--   **同一个人、同一类事、同一条业务记录，只会有一条提醒**。
--   用 DB 的唯一约束来保证，而不是在 Java 里"先 SELECT 有没有、再 INSERT"：
--     · 定时扫描线程与用户的读请求是**并发的**，两个线程可能同时判断"还没有"，
--       然后各插一条 —— 这就是重复提醒的来源，也就是用户最烦的"刷屏"。
--       唯一索引把这件事交给数据库：谁先插谁成功，后一个被 ON DUPLICATE KEY 挡掉（影响行数 0），
--       不需要任何分布式锁，也不依赖"先查"这个可能失效的前提。
--     · biz_id 定为 **NOT NULL**：MySQL 的唯一索引对 NULL 不去重，允许 NULL 就等于允许重复，
--       幂等保证会当场失效。本项目的通知都来自具体业务行（application.id），所以 NOT NULL 是成立的。
--
-- 【为什么 content 存的是"生成那一刻的快照"】
--   生成后不再覆盖（见 NotificationMapper.insertIfAbsent 的 ON DUPLICATE KEY UPDATE id = id）。
--   所以一条提醒里写的"已 21 天"是**当时**的天数，之后天数继续涨，提醒文案不跟着变 ——
--   这是刻意的：提醒是"历史事件"，反复改写它等于让用户无法判断"我是不是又收到一条新的"。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 站内通知
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `notification` (
  `id`         bigint       NOT NULL AUTO_INCREMENT                COMMENT '通知ID',
  `user_id`    bigint       NOT NULL                               COMMENT '接收人（sys_user.id）—— 只从 token 取，绝不接受前端传入',
  `type`       varchar(32)  NOT NULL                               COMMENT '通知类型码，取值见 NotificationType（当前：APPLICATION_STALE）',
  `title`      varchar(120) NOT NULL                               COMMENT '标题（列表一行显示）',
  `content`    varchar(500) NOT NULL                               COMMENT '正文（生成时的快照，生成后不再改写）',
  `biz_type`   varchar(32)  NOT NULL                               COMMENT '业务域码，取值见 NotificationType.getBizType（当前：APPLICATION）',
  `biz_id`     bigint       NOT NULL                               COMMENT '业务主键（如 application.id）；NOT NULL 是幂等保证的前提，理由见文件头',
  `is_read`    tinyint(1)   NOT NULL DEFAULT 0                     COMMENT '0=未读 1=已读',
  `created_at` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP     COMMENT '生成时刻（未读列表按它倒序）',
  `read_at`    datetime     NULL     DEFAULT NULL                  COMMENT '标记已读的时刻；未读为 NULL —— 与 is_read 一起让"读到哪了"可追溯',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_notify_idem` (`user_id`,`type`,`biz_type`,`biz_id`) USING BTREE COMMENT '幂等键：同一人+同一类事+同一条业务记录只有一条提醒',
  KEY `idx_notify_user_read` (`user_id`,`is_read`) USING BTREE     COMMENT '未读数统计与"只看未读"走这条',
  KEY `idx_notify_user_created` (`user_id`,`created_at`) USING BTREE COMMENT '列表按时间倒序走这条',
  CONSTRAINT `fk_notify_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='站内通知（T67 §C）';
