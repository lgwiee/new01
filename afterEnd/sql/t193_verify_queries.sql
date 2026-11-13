-- ============================================================================
-- T193：DB 层口径校验（只读交付 / 零持久变更）
-- ----------------------------------------------------------------------------
-- 执行：mysql -uroot -p123456 -h127.0.0.1 smart_resume < t193_verify_queries.sql
--
-- 【它验证什么 / 不验证什么】
--   验证：annotation 表结构、uk_notify_idem 幂等、全员展开行数、
--         mapper 里三条"有效公告过滤"SQL 在真 MySQL 8 上的语法与结果、
--         撤回 / 过期后用户端三条读取路径同步失效、旧 5 种类型未读数不受影响。
--   不验证：Java 接口是否真的被调用（服务未重启前跑的是旧 class）。
--         ⇒ 这份输出只能标成【DB 层实测】，不能冒充"标注/发公告链路实测"。
--
-- 所有造数都在一个事务里，结尾 ROLLBACK：库里不会留下任何测试行，
-- 其它会话（正在跑的 6 个服务）因为隔离性根本看不到这些未提交的 INSERT。
-- ============================================================================
SET NAMES utf8mb4;

-- ---------- ① 旧 5 种类型回归：加过滤条件前后，每个用户的未读数必须逐人相同 ----------
-- 当前库里还没有 ADMIN_ANNOUNCEMENT 行，所以若这里出现任何一行，
-- 就说明过滤条件误伤了旧类型（工单验收 ⑤）。
SELECT '① 旧类型未读数差异（应为 0 行）' AS step;
SELECT user_id,
       SUM(CASE WHEN is_read = 0 THEN 1 ELSE 0 END) AS old_unread,
       SUM(CASE WHEN is_read = 0 AND (
            type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
              SELECT id FROM announcement WHERE status <> 'SENT'
                 OR (valid_from IS NOT NULL AND valid_from > NOW())
                 OR (valid_to IS NOT NULL AND valid_to < NOW()))
       ) THEN 1 ELSE 0 END) AS new_unread
  FROM notification
 GROUP BY user_id
HAVING old_unread <> new_unread;

START TRANSACTION;

-- ---------- ② 模拟一次「全员公告」发放，实测展开行数 ----------
-- 注意：这里是 INSERT ... SELECT（为了一次铺满 55 人），
-- `ON DUPLICATE KEY UPDATE id = id` 会因 SELECT 输出列与 notification.id 同名报 1052 ambiguous，
-- 所以本脚本写成 notification.id = notification.id。
-- 生产代码是 INSERT ... VALUES（见 NotificationMapper.insertAnnouncement），没有这个歧义。
INSERT INTO announcement (scope, title, content, link_url, status,
                          recipient_count, delivered_count, created_by)
VALUES ('ALL', 'T193 校验用公告', '这是一条事务内造的校验公告，脚本结束即回滚。',
        '/seeker/home', 'SENT', 0, 0, 54);
SET @aid := LAST_INSERT_ID();

INSERT INTO notification (user_id, type, title, content, biz_type, biz_id, link_url)
SELECT u.id AS uid, 'ADMIN_ANNOUNCEMENT', 'T193 校验用公告',
       '这是一条事务内造的校验公告，脚本结束即回滚。', 'ANNOUNCEMENT', @aid, '/seeker/home'
  FROM sys_user u
ON DUPLICATE KEY UPDATE notification.id = notification.id;

SELECT '② 全员公告展开行数 / 当前账号数（两个数应相等）' AS step;
SELECT (SELECT COUNT(*) FROM sys_user) AS sys_user_count,
       (SELECT COUNT(*) FROM notification
         WHERE type = 'ADMIN_ANNOUNCEMENT' AND biz_id = @aid) AS announcement_rows;

-- 幂等：再发一次同样的公告，新增行数必须是 0
INSERT INTO notification (user_id, type, title, content, biz_type, biz_id, link_url)
SELECT u.id AS uid, 'ADMIN_ANNOUNCEMENT', 'T193 校验用公告', '重复发放',
       'ANNOUNCEMENT', @aid, '/seeker/home'
  FROM sys_user u
ON DUPLICATE KEY UPDATE notification.id = notification.id;
SELECT '②b 重复发放新增行数（应为 0）' AS step, ROW_COUNT() AS newly_inserted;

-- ---------- ③ 用户端三条读取路径（复刻 NotificationMapper 的 SQL） ----------
SELECT '③ 已发出时：未读数 / 分组 / 列表 / 首页横幅' AS step;
SELECT COUNT(*) AS unread_for_user_54
  FROM notification WHERE user_id = 54 AND is_read = 0
   AND (type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
        SELECT id FROM announcement WHERE status <> 'SENT'
           OR (valid_from IS NOT NULL AND valid_from > NOW())
           OR (valid_to IS NOT NULL AND valid_to < NOW())));

SELECT biz_type AS bizType, COUNT(*) AS c
  FROM notification WHERE user_id = 54 AND is_read = 0
   AND (type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
        SELECT id FROM announcement WHERE status <> 'SENT'
           OR (valid_from IS NOT NULL AND valid_from > NOW())
           OR (valid_to IS NOT NULL AND valid_to < NOW())))
 GROUP BY biz_type;

SELECT COUNT(*) AS announcement_tab_rows
  FROM notification WHERE user_id = 54
   AND (type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
        SELECT id FROM announcement WHERE status <> 'SENT'
           OR (valid_from IS NOT NULL AND valid_from > NOW())
           OR (valid_to IS NOT NULL AND valid_to < NOW())))
   AND biz_type IN ('ANNOUNCEMENT');

SELECT n.id, n.title, n.link_url AS linkUrl
  FROM notification n JOIN announcement a ON a.id = n.biz_id
 WHERE n.user_id = 54 AND n.type = 'ADMIN_ANNOUNCEMENT' AND n.is_read = 0
   AND a.status = 'SENT'
   AND (a.valid_from IS NULL OR a.valid_from <= NOW())
   AND (a.valid_to IS NULL OR a.valid_to >= NOW())
 ORDER BY n.id DESC LIMIT 10;

-- ---------- ④ 撤回：只改 announcement 一行，三条读取路径应同时不显示 ----------
UPDATE announcement SET status = 'REVOKED', revoked_at = NOW(), revoked_by = 54 WHERE id = @aid;
SELECT '④ 撤回后（三项都应为 0）' AS step;
SELECT
  (SELECT COUNT(*) FROM notification WHERE user_id = 54 AND is_read = 0
    AND (type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
         SELECT id FROM announcement WHERE status <> 'SENT'
            OR (valid_from IS NOT NULL AND valid_from > NOW())
            OR (valid_to IS NOT NULL AND valid_to < NOW())))
    AND type = 'ADMIN_ANNOUNCEMENT') AS unread_announcement_rows,
  (SELECT COUNT(*) FROM notification n JOIN announcement a ON a.id = n.biz_id
    WHERE n.user_id = 54 AND n.type = 'ADMIN_ANNOUNCEMENT' AND n.is_read = 0
      AND a.status = 'SENT'
      AND (a.valid_from IS NULL OR a.valid_from <= NOW())
      AND (a.valid_to IS NULL OR a.valid_to >= NOW())) AS banner_rows,
  (SELECT COUNT(*) FROM notification WHERE type = 'ADMIN_ANNOUNCEMENT' AND biz_id = @aid) AS rows_kept_for_history;

-- ---------- ⑤ 有效期过期：不撤回也应不显示 ----------
UPDATE announcement SET status = 'SENT', valid_to = DATE_SUB(NOW(), INTERVAL 1 DAY) WHERE id = @aid;
SELECT '⑤ 过期后（前两项应为 0）' AS step;
SELECT
  (SELECT COUNT(*) FROM notification WHERE user_id = 54 AND is_read = 0
    AND (type <> 'ADMIN_ANNOUNCEMENT' OR biz_id NOT IN (
         SELECT id FROM announcement WHERE status <> 'SENT'
            OR (valid_from IS NOT NULL AND valid_from > NOW())
            OR (valid_to IS NOT NULL AND valid_to < NOW())))
    AND type = 'ADMIN_ANNOUNCEMENT') AS unread_announcement_rows,
  (SELECT COUNT(*) FROM notification n JOIN announcement a ON a.id = n.biz_id
    WHERE n.user_id = 54 AND n.type = 'ADMIN_ANNOUNCEMENT' AND n.is_read = 0
      AND a.status = 'SENT'
      AND (a.valid_from IS NULL OR a.valid_from <= NOW())
      AND (a.valid_to IS NULL OR a.valid_to >= NOW())) AS banner_rows;

-- ⑥ 标注回执行的表结构可用性（不改任何业务数据，仍在同一事务里）
-- 这里是 INSERT ... VALUES，与生产 NotificationMapper.insertWithLink 逐字同形，
-- 所以 ② 里因 INSERT...SELECT 而必须写成 notification.id 的规避在这里不需要。
SELECT '⑥ 回执行可否写入（link_url 非空 + 唯一键不冲突）' AS step;
INSERT INTO notification (user_id, type, title, content, biz_type, biz_id, link_url)
VALUES (54, 'JOB_REPORT_RECEIVED', '岗位标注已收到',
        '已收到你的岗位标注（校验行）', 'JOB_REPORT', 31, '/seeker/jobs?open=318')
ON DUPLICATE KEY UPDATE id = id;
SELECT ROW_COUNT() AS receipt_rows_inserted,
       (SELECT link_url FROM notification
         WHERE user_id = 54 AND type = 'JOB_REPORT_RECEIVED'
           AND biz_type = 'JOB_REPORT' AND biz_id = 31) AS link_url_written;

ROLLBACK;

-- ---------- 收尾：确认库里没有留下校验数据 ----------
SELECT '收尾（都应为 0）' AS step;
SELECT (SELECT COUNT(*) FROM notification WHERE type = 'ADMIN_ANNOUNCEMENT') AS announcement_rows_left,
       (SELECT COUNT(*) FROM notification WHERE type = 'JOB_REPORT_RECEIVED') AS receipt_rows_left,
       (SELECT COUNT(*) FROM announcement) AS announcement_archives_left;
