-- T217 回滚：只删本单新建的 admin_audit_log。
-- 可重复执行；不碰任何业务表。
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t217_admin_audit_log_rollback.sql

DROP TABLE IF EXISTS `admin_audit_log`;
