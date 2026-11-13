-- ============================================================================
-- T193 验收测试数据清理脚本（**只提供，未执行**，由 DSH 自己决定何时跑）
-- 全部按本轮实测的 id / biz_id 精确限定，幂等可重跑；不触碰任何业务数据。
--
-- 本轮 WorkBuddy 真写库的行（合计 61 行 notification + 1 标注 + 1 公告档案）：
--   · 标注链路 4 行：4541 / 4542 / 4543 / 4555（biz_type=JOB_REPORT, biz_id=33）
--   · 全员公告 55 行：4735–4789（type=ADMIN_ANNOUNCEMENT, biz_id=6）
--   · 旧类型回归反馈 2 行：4586 / 4587
-- ============================================================================

-- ① 公告展开的 55 行（撤回只改主表状态，这些行仍留在库里，需要显式删）
DELETE FROM notification
 WHERE type = 'ADMIN_ANNOUNCEMENT' AND biz_id = 6;          -- 预期 55 行，id 4735..4789

-- ② 标注链路 4 行
DELETE FROM notification
 WHERE biz_type = 'JOB_REPORT' AND biz_id = 33;             -- 预期 4 行：4541,4542,4543,4555

-- ③ 回归时提交反馈写给 2 位管理员的 2 行
DELETE FROM notification
 WHERE type = 'FEEDBACK_SUBMITTED' AND id IN (4586, 4587);  -- 预期 2 行

-- ④ 公告档案 / 标注记录
DELETE FROM announcement WHERE id = 6;                       -- 预期 1 行
DELETE FROM job_offline_report WHERE id = 33;                -- 预期 1 行

-- ⑤ 还原被「确认下架」改掉的岗位 2113（改前 status=1 / offline_at=NULL /
--    offline_reason=NULL / miss_count=0，updated_at 原值未留存，仅置成 NOW()）
UPDATE job
   SET status = 1, offline_at = NULL, offline_reason = NULL, miss_count = 0
 WHERE id = 2113 AND status = 0;

-- ⑥ 还原 demo1(5) 的标注统计行（改前 day=2026-10-24 / report_count=10 /
--    malicious_days=0 / banned_until=NULL；本轮 syncCount 把它刷成了 2026-11-09 / 1）
UPDATE user_report_stat
   SET day = '2026-10-24', report_count = 10, malicious_days = 0, banned_until = NULL
 WHERE user_id = 5;

-- ---------------------------------------------------------------------------
-- 可选：开工前就已存在的 T193 测试行（**非本轮**，疑似 DSH 独立复验，
-- 时间 11:08:50–11:10:32，公告 id=5 已 REVOKED）。要一起清才放开下面这段：
-- DELETE FROM notification WHERE type='ADMIN_ANNOUNCEMENT' AND biz_id=5;  -- 55 行 id 4475..4529
-- DELETE FROM notification WHERE biz_type='JOB_REPORT' AND biz_id=32;     -- 4 行 4471..4474
-- DELETE FROM announcement WHERE id=5;
-- DELETE FROM job_offline_report WHERE id=32;
-- UPDATE user_report_stat SET day='2026-11-09', report_count=1 WHERE user_id=70;  -- 若它也是测试数据
-- 注意：岗位 2114 已被 DSH 自己复原成 status=1（updated_at=11:10:32），无需再动。
-- ---------------------------------------------------------------------------

-- 清理后核对（应回到开工前 12 行旧通知 / 0 条公告档案）
-- SELECT type, COUNT(*) FROM notification GROUP BY type ORDER BY type;
-- SELECT COUNT(*) FROM announcement;
