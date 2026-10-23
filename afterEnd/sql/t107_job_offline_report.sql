-- ============================================================================
-- T107 —— 岗位下架标注（用户端标注 / 每日限量 / 恶意治理 / 管理端核实队列）
-- ----------------------------------------------------------------------------
-- 执行方式：
--   1) mysql -uroot -p123456 smart_resume < t107_job_offline_report.sql
--   2) Navicat / IDEA 打开本文件整段执行
--
-- 两条约束（本单铁律）：
--   * 只**新建**两张表，不动任何现有表结构；
--   * 全部带 IF NOT EXISTS ⇒ 可重复执行，不会清掉已有数据。
-- 回滚：同目录 t107_job_offline_report_rollback.sql（DROP 这两张表）。
--
-- 【为什么 job_offline_report 不加外键】
--   notification 表对 sys_user 有外键，但本表刻意不加：
--     ① job 表在采集/清理时会被整行删除（JobServiceImpl#deleteJob），加外键会让删除岗位
--        直接失败，等于用一条数据约束把运维动作锁死；
--     ② 岗位被删后，这份上报记录仍然有留存价值（"用户当时标了这条，后来岗位被删了"
--        是审计事实），加 ON DELETE CASCADE 反而把证据一起删了。
--   所以关联完整性由应用层保证：上报前先校验 job 存在（见 JobOfflineReportServiceImpl）。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 用户上报的岗位下架标注
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `job_offline_report` (
  `id`          bigint       NOT NULL AUTO_INCREMENT                       COMMENT '标注ID',
  `job_id`      bigint       NOT NULL                                      COMMENT '被标注的岗位（job.id）',
  `user_id`     bigint       NOT NULL                                      COMMENT '标注人（sys_user.id）—— 只从 token 取，绝不接受前端传入',
  `reason`      varchar(100) NULL     DEFAULT NULL                         COMMENT '用户可选填：页面打不开 / 已招满 / 职位取消 / 其它',
  `status`      tinyint      NOT NULL DEFAULT 0                            COMMENT '0=待核实 1=确认下架 2=驳回(未下架) 3=重复忽略',
  `reviewed_by` bigint       NULL     DEFAULT NULL                         COMMENT '核实人（管理员 id）',
  `reviewed_at` datetime     NULL     DEFAULT NULL                         COMMENT '核实时刻；恶意判定按它的 DATE() 算连续天数',
  `review_note` varchar(200) NULL     DEFAULT NULL                         COMMENT '核实备注；含 malicious 标记 = 本次驳回被判定为恶意',
  `created_at`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP            COMMENT '标注时刻（限额按 created_at >= CURDATE() 计）',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE KEY `uk_job_user` (`job_id`, `user_id`) USING BTREE               COMMENT '同一用户对同一岗位只能标一次（幂等键）',
  KEY `idx_status` (`status`, `created_at`) USING BTREE                    COMMENT '核实队列默认排序：按状态 + 时间',
  KEY `idx_user_created` (`user_id`, `created_at`) USING BTREE             COMMENT '每日限额计数走这条',
  KEY `idx_job` (`job_id`) USING BTREE                                     COMMENT '同岗位被标次数统计走这条',
  KEY `idx_user_reviewed` (`user_id`, `reviewed_at`) USING BTREE           COMMENT '恶意连续天数统计走这条'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC
  COMMENT='用户上报的岗位下架标注（T107）';

-- ----------------------------------------------------------------------------
-- 恶意标注治理的计数表
-- ----------------------------------------------------------------------------
-- 【为什么主键是 user_id 而不是 (user_id, day)】
--   每用户只需要一行"当前状态"：今天的已用条数 + 当前连续恶意天数 + 封禁截止时间。
--   用 (user_id, day) 做主键会每天多一行，读的时候还要"找今天那行"，多一次判空分支；
--   而连续恶意天数本身就是跨天的状态，天然属于"每用户一行"。
--   day 列记录这行的计数属于哪一天：day != CURDATE() 时把 report_count 归零并推进 day，
--   这就是"每日重置"的实现（不用定时任务，读的时候顺手做）。
CREATE TABLE IF NOT EXISTS `user_report_stat` (
  `user_id`        bigint   NOT NULL                                    COMMENT '用户（sys_user.id）',
  `day`            date     NOT NULL                                    COMMENT '本行 report_count 所属的统计日',
  `report_count`   int      NOT NULL DEFAULT 0                          COMMENT '当日上报数（day 变化时归零）',
  `malicious_days` int      NOT NULL DEFAULT 0                          COMMENT '最近一段连续被判恶意的自然日天数（断一天即清零）',
  `banned_until`   datetime NULL     DEFAULT NULL                       COMMENT '标注功能封禁截止；9999-12-31 = 永久（管理端可手工清除）',
  `updated_at`     datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '最后一次写入时刻',
  PRIMARY KEY (`user_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC
  COMMENT='用户标注行为统计（T107）';
